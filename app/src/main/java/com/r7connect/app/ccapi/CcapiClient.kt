package com.r7connect.app.ccapi

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 佳能 CCAPI（Camera Control API）客户端。
 *
 * 协议要点（对齐官方 1.4.0f 样例与社区实现 canon-autosync / eos-link）：
 *  - 相机屏幕显示 `http://<IP>:8080/ccapi`
 *  - 能力发现：GET /ccapi（AVF 机型 404 时回落 /ccapi/ver100/topurlfordev）
 *  - 文件列表：GET /ccapi/verXXX/contents/sd1/<DIR>?kind=list&page=N
 *  - 下载：    GET /ccapi/verXXX/contents/sd1/<DIR>/<FILE>?kind=source
 *  - 缩略图：  GET /ccapi/verXXX/contents/sd1/<DIR>/<FILE>?kind=thumbnail
 *  - 相机单请求处理：并发请求会返回 502/503/504/429，需串行 + 退避。
 *
 * 注意：官方 SDK 需在 Canon Developer Program 注册获取；本实现基于公开协议与社区参考。
 */
class CcapiClient(
    private val host: String,
    private val port: Int = 8080,
    private val useHttps: Boolean = false,
) {
    private val scheme = if (useHttps) "https" else "http"
    val baseUrl: String get() = "$scheme://$host:$port"

    /** 能力发现后得到的 contents 前缀，例如 "/ccapi/ver100"。 */
    @Volatile
    var contentsPrefix: String = "/ccapi/ver100"
        private set

    val http: OkHttpClient = buildClient()

    private fun buildClient(): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
        if (useHttps) {
            // 相机使用自签名证书时需全局信任（仅限连接自己的相机，切勿用于公网）。
            b.sslSocketFactory(trustAllSsl(), trustAllManager())
                .hostnameVerifier { _, _ -> true }
        }
        return b.build()
    }

    // ---- 能力发现 ----

    /** 解析相机支持的 CCAPI 版本，得到 contents 前缀。 */
    suspend fun resolveApi() = withContext(Dispatchers.IO) {
        val root = getRaw("/ccapi", allow404 = true)
        val prefix = extractContentsPrefix(root)
            ?: extractContentsPrefix(getRaw("/ccapi/ver100/topurlfordev", allow404 = true))
            ?: "/ccapi/ver100"
        contentsPrefix = prefix
        prefix
    }

    /** 从能力响应文本里找出最高版本的 /ccapi/verXXX 前缀。 */
    private fun extractContentsPrefix(body: String?): String? {
        if (body.isNullOrBlank()) return null
        val re = Regex("\"(/ccapi/ver\\d+)\"")
        val versions = re.findAll(body).map { it.groupValues[1] }.toList()
        if (versions.isEmpty()) return null
        // 取数字版本号最大者
        return versions.maxByOrNull { v ->
            v.substringAfterLast("ver").toIntOrNull() ?: 0
        }
    }

    // ---- 状态 ----

    suspend fun deviceStatus(): JSONObject = withContext(Dispatchers.IO) {
        JSONObject(getRaw("$contentsPrefix/devicestatus") ?: "{}")
    }

    // ---- 文件列表 ----

    data class CameraFile(
        val name: String,
        val path: String,          // 相对 sd1 的路径，例如 "100CANON/IMG_0001.CR3"
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val isRaw: Boolean,
    )

    /** 列出 sd1 根下的目录与文件。 */
    suspend fun listRoot(): List<CameraFile> = listDir("")

    /** 列出 sd1/<dir> 下的条目（kind=list，按官方 100/页自动分页 + 去重）。 */
    suspend fun listDir(dir: String): List<CameraFile> = withContext(Dispatchers.IO) {
        val dirNorm = if (dir.isBlank()) "" else dir.trim('/') + "/"
        val seen = HashSet<String>()
        val all = mutableListOf<CameraFile>()
        var page = 1
        while (page <= 50) {
            val url = "$contentsPrefix/contents/sd1/$dirNorm?kind=list&page=$page"
            val body = getRaw(url) ?: break
            val batch = parseList(JSONObject(body), dirNorm)
            for (f in batch) if (seen.add(f.path)) all += f
            if (batch.size < 100) break // 不满一页即最后一页
            page++
        }
        all
    }

    /** 递归收集全部文件（RAW / JPG），忽略子目录嵌套一层即可（佳能目录为 100CANON/ 等）。 */
    suspend fun listAll(): List<CameraFile> = withContext(Dispatchers.IO) {
        val out = mutableListOf<CameraFile>()
        val root = listDir("")
        for (entry in root) {
            if (entry.isDirectory) {
                out += listDir(entry.path.trimEnd('/'))
            } else {
                out += entry
            }
        }
        out
    }

    private fun parseList(json: JSONObject, dirPrefix: String): List<CameraFile> {
        val result = mutableListOf<CameraFile>()
        val dirs = json.optJSONArray("dirs")
        if (dirs != null) {
            for (i in 0 until dirs.length()) {
                val o = dirs.optJSONObject(i) ?: continue
                val name = o.optString("name").ifBlank { basename(o.optString("path")) }
                if (name.isBlank() || name == "." || name == "..") continue
                result += CameraFile(name, dirPrefix + name + "/", true, 0, false)
            }
        }
        val files = json.optJSONArray("files")
        if (files != null) {
            for (i in 0 until files.length()) {
                val o = files.optJSONObject(i) ?: continue
                val name = o.optString("name").ifBlank { basename(o.optString("path")) }
                if (name.isBlank()) continue
                val size = o.optLong("size", 0L)
                // format 字段为 "RAW" 时最可靠，其次按扩展名判断
                val fmt = o.optString("format", "")
                val raw = fmt.equals("RAW", ignoreCase = true) ||
                    name.endsWith(".CR3", ignoreCase = true) ||
                    name.endsWith(".CR2", ignoreCase = true)
                // 相机若返回 path 字段（如 "sd1/100CANON/IMG.CR3"），归一化为相对 sd1 的路径
                val path = o.optString("path").ifBlank { dirPrefix + name }
                    .removePrefix("sd1/").removePrefix("sd/")
                result += CameraFile(name, path, false, size, raw)
            }
        }
        return result
    }

    private fun basename(path: String): String = path.substringAfterLast('/')

    // ---- 下载 ----

    /** 下载文件到本地，返回实际写入字节数；校验 Content-Length。 */
    suspend fun downloadFile(
        path: String,
        out: File,
        onProgress: ((downloaded: Long, total: Long) -> Unit)? = null,
    ): Long = withContext(Dispatchers.IO) {
        val url = "$contentsPrefix/contents/sd1/${path.trimStart('/')}?kind=source"
        val req = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val err = resp.body?.string()
                throw IOException("下载失败 HTTP ${resp.code}: $err")
            }
            val total = resp.header("Content-Length")?.toLongOrNull() ?: -1L
            val body = resp.body ?: throw IOException("空响应")
            var downloaded = 0L
            out.parentFile?.mkdirs()
            FileOutputStream(out).use { fos ->
                body.byteStream().use { ins ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        fos.write(buf, 0, n)
                        downloaded += n
                        onProgress?.invoke(downloaded, total)
                    }
                }
            }
            if (total > 0 && downloaded != total) {
                throw IOException("下载不完整：期望 $total 字节，实际 $downloaded 字节")
            }
            downloaded
        }
    }

    /** 取缩略图（kind=thumbnail，160x120 内嵌小图）。 */
    suspend fun getThumbnail(path: String): ByteArray = withContext(Dispatchers.IO) {
        val url = "$contentsPrefix/contents/sd1/${path.trimStart('/')}?kind=thumbnail"
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("缩略图 HTTP ${resp.code}")
            resp.body?.bytes() ?: ByteArray(0)
        }
    }

    // ---- 基础 HTTP ----

    private fun getRaw(path: String, allow404: Boolean = false): String? {
        val req = Request.Builder()
            .url(if (path.startsWith("http")) path else baseUrl + path)
            .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 404 && allow404) return null
            if (!resp.isSuccessful) {
                val err = resp.body?.string()
                throw IOException("HTTP ${resp.code}: $err")
            }
            return resp.body?.string()
        }
    }

    private fun trustAllManager(): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }

    private fun trustAllSsl(): SSLSocketFactory {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(trustAllManager()), SecureRandom())
        return ctx.socketFactory
    }

    /** 关闭连接池。 */
    fun close() {
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }
}
