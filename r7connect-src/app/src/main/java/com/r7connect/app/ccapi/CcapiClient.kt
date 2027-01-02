package com.r7connect.app.ccapi

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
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

    /** contents 根路径，例如 /ccapi/ver110/contents */
    @Volatile
    var contentsRoot: String = "/ccapi/ver100/contents"
        private set

    /** 存储名列表，例如 ["sd"] 或 ["sd", "cf"] */
    @Volatile
    var storages: List<String> = listOf("sd", "cf")
        private set

    /** 最近一次列表响应片段，用于出错时显示诊断信息 */
    @Volatile
    private var lastRawSnippet: String = ""

    val http: OkHttpClient = buildClient()

    private fun buildClient(): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            // 相机 CCAPI 会主动关闭 keep-alive 连接；允许重试 + 关闭连接复用，
            // 否则第二个请求容易报 "unexpected end of stream"
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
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
        val root = runCatching { getRaw("/ccapi", allow404 = true) }.getOrNull()
        val prefix = extractContentsPrefix(root) ?: probeVersion()
        contentsPrefix = prefix
        contentsRoot = "$prefix/contents"
        storages = runCatching { fetchStorages(prefix) }.getOrNull().orEmpty()
            .ifEmpty { listOf("sd", "cf") }
        prefix
    }

    /** 能力 JSON 拉取失败时的兜底：逐个版本探测 /contents。 */
    private fun probeVersion(): String {
        for (v in listOf("ver150", "ver140", "ver130", "ver120", "ver110", "ver100")) {
            val p = "/ccapi/$v"
            val body = runCatching { getRaw("$p/contents", allow404 = true) }.getOrNull()
            if (!body.isNullOrBlank()) return p
        }
        return "/ccapi/ver100"
    }

    /** 调用 /contents 获取存储名（sd / cf / cfex 等）。 */
    private fun fetchStorages(prefix: String): List<String> {
        val body = getRaw("$prefix/contents", allow404 = true) ?: return emptyList()
        val urls = mutableListOf<String>()
        try {
            collectContentsUrls(JSONObject(body), urls)
        } catch (e: Exception) {
            Regex("[^\"\\s]+/contents/[A-Za-z0-9_]+").findAll(body).forEach { urls += it.value }
        }
        return urls.mapNotNull { p ->
            val idx = p.indexOf("/contents/")
            if (idx < 0) null else p.substring(idx + "/contents/".length).trim('/').ifBlank { null }
        }.distinct()
    }

    private fun collectContentsUrls(v: Any?, out: MutableList<String>) {
        when (v) {
            is String -> if (v.contains("/contents/")) out += v
            is JSONArray -> for (i in 0 until v.length()) collectContentsUrls(v.opt(i), out)
            is JSONObject -> {
                val keys = v.keys()
                while (keys.hasNext()) collectContentsUrls(v.opt(keys.next()), out)
            }
        }
    }

    /** 从能力 JSON 中找出支持 /contents 的最高版本前缀。 */
    private fun extractContentsPrefix(body: String?): String? {
        if (body.isNullOrBlank()) return null
        return try {
            val json = JSONObject(body)
            var bestPrefix: String? = null
            var bestVer = -1
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val m = Regex("ver(\\d+)").find(key) ?: continue
                val ver = m.groupValues[1].toIntOrNull() ?: continue
                val arr = json.optJSONArray(key) ?: continue
                var hasContents = false
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i)?.optString("path") ?: continue
                    if (p.contains("/contents")) { hasContents = true; break }
                }
                if (hasContents && ver > bestVer) {
                    bestVer = ver
                    bestPrefix = "/ccapi/${m.groupValues[0]}"
                }
            }
            bestPrefix
        } catch (e: Exception) {
            null
        }
    }

    // ---- 状态 ----

    suspend fun deviceStatus(): JSONObject = withContext(Dispatchers.IO) {
        JSONObject(getRaw("$contentsPrefix/devicestatus") ?: "{}")
    }

    // ---- 文件列表 ----

    data class CameraFile(
        val name: String,
        val path: String,          // 「存储/目录/文件名」相对 contents 根
        val isDirectory: Boolean,
        var sizeBytes: Long,
        var isRaw: Boolean,
        var dateTime: String? = null,
    )

    data class FileMeta(val sizeBytes: Long, val dateTime: String?)

    /** 列出某个存储目录（路径相对 contents 根，例如 "sd/" 或 "sd/100CANON/"）。 */
    suspend fun listDir(dir: String): List<CameraFile> = withContext(Dispatchers.IO) {
        val dirNoSlash = dir.trim('/')
        val dirPrefix = if (dirNoSlash.isBlank()) "" else "$dirNoSlash/"
        val seen = HashSet<String>()
        val all = mutableListOf<CameraFile>()
        var page = 1
        while (page <= 50) {
            val url = if (dirNoSlash.isBlank()) "$contentsRoot?kind=list&page=$page"
                      else "$contentsRoot/$dirNoSlash?kind=list&page=$page"
            val body = getRaw(url) ?: break
            lastRawSnippet = body.take(400)
            val batch = parseAny(body, dirPrefix)
            for (f in batch) if (seen.add(f.path)) all += f
            if (batch.size < 100) break // 不满一页即最后一页
            page++
        }
        all
    }

    /** 收集所有存储里的文件（RAW / JPG），目录只展开一层。 */
    suspend fun listAll(): List<CameraFile> = withContext(Dispatchers.IO) {
        val out = mutableListOf<CameraFile>()
        val errors = mutableListOf<String>()
        for (storage in storages) {
            val sdir = "$storage/"
            try {
                val root = listDir(sdir)
                for (entry in root) {
                    if (entry.isDirectory) {
                        out += listDir("$sdir${entry.name}/")
                    } else {
                        out += entry
                    }
                }
            } catch (e: Exception) {
                errors += "$storage→${e.message}"
            }
        }
        if (out.isEmpty()) {
            throw IOException(
                "未找到文件（存储=${storages.joinToString(",")}；" +
                    "${errors.joinToString("；").ifBlank { "相机返回空列表" }}；" +
                    "原始=${lastRawSnippet.replace('\n', ' ').take(160)}）"
            )
        }
        out.distinctBy { it.path }
    }

    private fun parseAny(body: String, dirPrefix: String): List<CameraFile> {
        val t = body.trimStart()
        return if (t.startsWith("[")) parseEntries(JSONArray(t), dirPrefix)
               else parseList(JSONObject(t), dirPrefix)
    }

    private fun parseList(json: JSONObject, dirPrefix: String): List<CameraFile> {
        val result = mutableListOf<CameraFile>()
        val dirs = json.optJSONArray("dirs")
            ?: json.optJSONArray("directories")
            ?: json.optJSONArray("folders")
        if (dirs != null) {
            for (i in 0 until dirs.length()) {
                val o = dirs.optJSONObject(i) ?: continue
                val name = o.optString("name").ifBlank { basename(o.optString("path")) }
                if (name.isBlank() || name == "." || name == "..") continue
                result += CameraFile(name, dirPrefix + name + "/", true, 0, false)
            }
        }
        val files = json.optJSONArray("files") ?: json.optJSONArray("photos")
        if (files != null) {
            for (i in 0 until files.length()) {
                val o = files.optJSONObject(i) ?: continue
                val name = o.optString("name").ifBlank { basename(o.optString("path")) }
                if (name.isBlank()) continue
                val size = o.optLong("size", 0L)
                val fmt = o.optString("format", "").ifBlank { o.optString("fileType", "") }
                val raw = fmt.equals("RAW", ignoreCase = true) ||
                    name.endsWith(".CR3", ignoreCase = true) ||
                    name.endsWith(".CR2", ignoreCase = true)
                result += CameraFile(name, dirPrefix + name, false, size, raw)
            }
        }

        // 其它可能的结构：contents / items / entries / list / data
        if (result.isEmpty()) {
            val arr = json.optJSONArray("contents")
                ?: json.optJSONArray("items")
                ?: json.optJSONArray("entries")
                ?: json.optJSONArray("list")
                ?: json.optJSONArray("data")
            if (arr != null) result += parseEntries(arr, dirPrefix)
        }

        // 相机的目录列表可能返回 {"path": ["/ccapi/ver130/contents/card1/102EOSR7", ...]}
        val pathArr = json.optJSONArray("path")
        if (pathArr != null) result += parseStringArray(pathArr, dirPrefix)

        // 兜底：任意字符串数组
        if (result.isEmpty()) {
            val keys = json.keys()
            while (keys.hasNext()) {
                val arr = json.optJSONArray(keys.next()) ?: continue
                val got = parseStringArray(arr, dirPrefix)
                if (got.isNotEmpty()) { result += got; break }
            }
        }
        return result
    }

    /** 解析路径/文件名数组（字符串条目）。无扩展名的视为目录。 */
    private fun parseStringArray(arr: JSONArray, dirPrefix: String): List<CameraFile> {
        val out = mutableListOf<CameraFile>()
        for (i in 0 until arr.length()) {
            val p = arr.optString(i)
            if (p.isBlank()) continue
            val name = basename(p)
            if (name.isBlank()) continue
            val isDir = p.endsWith("/") || !name.contains('.')
            if (isDir) {
                out += CameraFile(name, dirPrefix + name + "/", true, 0, false)
            } else {
                out += CameraFile(
                    name, dirPrefix + name, false, 0,
                    name.endsWith(".CR3", true) || name.endsWith(".CR2", true)
                )
            }
        }
        return out
    }

    private fun parseEntries(arr: JSONArray, dirPrefix: String): List<CameraFile> {
        val result = mutableListOf<CameraFile>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").ifBlank { basename(o.optString("path")) }
            if (name.isBlank() || name == "." || name == "..") continue
            val type = o.optString("type").ifBlank { o.optString("kind") }
                .ifBlank { o.optString("fileType") }
            val isDir = o.optBoolean("isdir", false) || o.optBoolean("isDirectory", false) ||
                type.equals("directory", ignoreCase = true) ||
                type.equals("dir", ignoreCase = true) ||
                type.equals("folder", ignoreCase = true)
            if (isDir) {
                result += CameraFile(name, dirPrefix + name + "/", true, 0, false)
            } else {
                val size = o.optLong("size", 0L)
                val raw = o.optString("format", "").equals("RAW", ignoreCase = true) ||
                    type.equals("RAW", ignoreCase = true) ||
                    name.endsWith(".CR3", ignoreCase = true) ||
                    name.endsWith(".CR2", ignoreCase = true)
                result += CameraFile(name, dirPrefix + name, false, size, raw)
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
        val url = "${baseUrl}${contentsRoot}/${path.trimStart('/')}?kind=source"
        var lastError: IOException? = null
        repeat(3) { attempt ->
            try {
                return@withContext downloadOnce(url, out, onProgress)
            } catch (e: IOException) {
                lastError = e
                if (attempt < 2) Thread.sleep(300L)
            }
        }
        throw lastError ?: IOException("下载失败")
    }

    private fun downloadOnce(
        url: String,
        out: File,
        onProgress: ((downloaded: Long, total: Long) -> Unit)?,
    ): Long {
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
            return downloaded
        }
    }

    /** 取缩略图（kind=thumbnail，160x120 内嵌小图）。 */
    suspend fun getThumbnail(path: String): ByteArray = withContext(Dispatchers.IO) {
        val url = "${baseUrl}${contentsRoot}/${path.trimStart('/')}?kind=thumbnail"
        http.newCall(Request.Builder().url(url).header("Accept-Encoding", "identity").build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("缩略图 HTTP ${resp.code}")
            resp.body?.bytes() ?: ByteArray(0)
        }
    }

    /** 读取单个文件信息（大小 / 拍摄时间），失败返回 null。 */
    suspend fun fileInfo(path: String): FileMeta? = withContext(Dispatchers.IO) {
        val url = "${baseUrl}${contentsRoot}/${path.trimStart('/')}?kind=info"
        val body = runCatching { getRaw(url, allow404 = true) }.getOrNull()
            ?: return@withContext null
        try {
            val json = JSONObject(body)
            val size = json.optLong("filesize", json.optLong("size", 0L))
            val dt = json.optString("dateTime")
                .ifBlank { json.optString("datetime") }
                .ifBlank { null }
            FileMeta(size, dt)
        } catch (e: Exception) {
            null
        }
    }

    // ---- 基础 HTTP ----

    private fun getRaw(path: String, allow404: Boolean = false): String? {
        val url = if (path.startsWith("http")) path else baseUrl + path
        var lastError: IOException? = null
        repeat(3) { attempt ->
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept-Encoding", "identity")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.code == 404 && allow404) return null
                    if (!resp.isSuccessful) {
                        val err = resp.body?.string()
                        throw IOException("HTTP ${resp.code}: $err")
                    }
                    return resp.body?.string()
                }
            } catch (e: IOException) {
                lastError = e
                if (attempt < 2) Thread.sleep(200L)
            }
        }
        throw lastError ?: IOException("请求失败")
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
