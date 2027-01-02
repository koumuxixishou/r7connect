package com.r7connect.app

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.r7connect.app.ccapi.CameraDiscovery
import com.r7connect.app.ccapi.CcapiClient
import com.r7connect.app.databinding.ActivityMainBinding
import com.r7connect.app.lut.CubeLut
import com.r7connect.app.raw.RawEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.pow
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val engine = RawEngine()

    private var client: CcapiClient? = null
    private var files: List<CcapiClient.CameraFile> = emptyList()
    private var lut: CubeLut? = null

    // 当前选中 CR3 的本地文件与预览句柄
    private var localRawPath: String? = null
    private var previewHandle: Long = 0L
    private var previewW = 0
    private var previewH = 0
    private var renderJob: Job? = null
    private var heartbeatJob: Job? = null

    private val fileAdapter = FileAdapter { file -> onFileClick(file) }

    companion object {
        private const val APP_VER = "0.1.6"
    }

    private val openLutLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) loadLut(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.rvFiles.layoutManager = LinearLayoutManager(this)
        binding.rvFiles.adapter = fileAdapter

        binding.btnConnect.setOnClickListener { connect(binding.etIp.text?.toString().orEmpty()) }
        binding.btnDiscover.setOnClickListener { discover() }
        binding.btnLoadLut.setOnClickListener {
            openLutLauncher.launch(arrayOf("*/*"))
        }
        binding.btnClearLut.setOnClickListener {
            lut = null
            binding.tvLutName.text = "当前 LUT：无"
            scheduleRender()
        }
        binding.btnExport.setOnClickListener { export() }

        setupSlider(binding.sbExposure, binding.tvExposure, "曝光") { v -> "%.1f EV".format((v - 100) / 10f) }
        setupSlider(binding.sbContrast, binding.tvContrast, "对比度") { v -> ((v - 100) / 100f).toString() }
        setupSlider(binding.sbWbTemp, binding.tvWb, "白平衡（蓝-黄）") { v -> ((v - 100) / 100f).toString() }
        setupSlider(binding.sbWbTint, binding.tvWbTint, "色调（绿-品红）") { v -> ((v - 100) / 100f).toString() }
    }

    private fun setupSlider(
        bar: SeekBar,
        label: TextView,
        prefix: String,
        format: (Int) -> String,
    ) {
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                label.text = "$prefix：${format(progress)}"
                if (fromUser) scheduleRender()
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {}
        })
    }

    // ---- 连接 ----

    private fun connect(host: String) {
        if (host.isBlank()) {
            toast("请输入相机 IP")
            return
        }
        lifecycleScope.launch {
            setStatus("正在连接 $host ...")
            runCatching {
                val c = CcapiClient(host.trim())
                c.resolveApi()
                client = c
                c
            }.onSuccess { c ->
                setStatus("已连接：${c.baseUrl}（${c.contentsPrefix}，存储=${c.storages}，v$APP_VER）")
                startHeartbeat(c)
                refreshFiles(c)
            }.onFailure { e ->
                setStatus("连接失败：${friendlyError(e)}")
                toast("连接失败：${friendlyError(e)}")
            }
        }
    }

    private fun discover() {
        lifecycleScope.launch {
            setStatus("正在自动查找相机 ...")
            val ip = withContext(Dispatchers.IO) { CameraDiscovery.discover() }
            if (ip == null) {
                setStatus("未找到相机，请确认已连接相机 WiFi")
                toast("未找到相机")
            } else {
                setStatus("找到相机：$ip，正在连接 ...")
                binding.etIp.setText(ip)
                connect(ip)
            }
        }
    }

    private suspend fun refreshFiles(c: CcapiClient) {
        setStatus("正在读取文件列表 ...")
        val result = runCatching {
            try {
                c.listAll()
            } catch (e: IOException) {
                delay(1500)
                c.listAll()
            }
        }
        result.onSuccess { list ->
            files = list.filter { !it.isDirectory }
            fileAdapter.submit(files)
            setStatus("共 ${files.size} 个文件（v$APP_VER），正在读取日期/大小 ...")
            loadMetadata(c)
        }.onFailure { e ->
            setStatus("读取列表失败：${friendlyError(e)}")
        }
    }

    /** 超时类错误转成可操作的中文提示。 */
    private fun friendlyError(e: Throwable): String {
        val m = e.message ?: "未知错误"
        val l = m.lowercase()
        return if (l.contains("failed to connect") || l.contains("timed out") ||
            l.contains("timeout") || l.contains("failed to host")
        ) {
            "相机无响应（连接超时）。请确认：① 相机仍停在 Camera Control API 界面且没休眠（建议把相机的自动关机设为关闭/最长）；② 手机还连着相机 WiFi；③ 在相机上重新点一次「连接」再试。"
        } else m
    }

    /** 定期轻量请求，尝试让相机保持唤醒（防止 CCAPI 中途休眠断线）。 */
    private fun startHeartbeat(c: CcapiClient) {
        heartbeatJob?.cancel()
        heartbeatJob = lifecycleScope.launch {
            while (isActive) {
                delay(20_000)
                runCatching { c.deviceStatus() }
            }
        }
    }

    /** 后台逐个读取文件信息（日期/大小），并刷新分组列表。 */
    private suspend fun loadMetadata(c: CcapiClient) {
        var done = 0
        for (f in files) {
            if (f.sizeBytes > 0 && f.dateTime != null) {
                done++
                continue
            }
            val meta = runCatching { c.fileInfo(f.path) }.getOrNull()
            if (meta != null) {
                if (meta.sizeBytes > 0) f.sizeBytes = meta.sizeBytes
                if (meta.dateTime != null) f.dateTime = meta.dateTime
            }
            done++
            if (done % 5 == 0 || done == files.size) {
                fileAdapter.submit(files)
                setStatus("已读取 $done/${files.size} 个文件信息（v$APP_VER）")
            }
        }
        fileAdapter.submit(files)
        setStatus("共 ${files.size} 个文件（v$APP_VER）")
    }

    // ---- 文件选择 ----

    private fun onFileClick(file: CcapiClient.CameraFile) {
        val isJpg = file.name.endsWith(".JPG", true) || file.name.endsWith(".JPEG", true)
        if (!file.isRaw && !isJpg) {
            toast("暂不支持该类型：${file.name}")
            return
        }
        val c = client ?: run { toast("请先连接相机"); return }
        lifecycleScope.launch {
            setStatus("正在下载 ${file.name} ...")
            val dir = File(cacheDir, if (isJpg) "img" else "raw")
            dir.mkdirs()
            val local = File(dir, file.name)
            runCatching {
                c.downloadFile(file.path, local) { done, total ->
                    if (total > 0 && done % (1024 * 1024 * 2L) < 64 * 1024) {
                        setStatus("下载 ${file.name}：${done / 1024 / 1024}MB / ${total / 1024 / 1024}MB")
                    }
                }
            }.onSuccess { bytes ->
                if (isJpg) {
                    val bmp = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(local.absolutePath) }
                    if (bmp != null) {
                        binding.ivPreview.setImageBitmap(bmp)
                        binding.ivPreview.isVisible = true
                        localRawPath = null
                        setStatus("已加载 ${file.name}（JPG ${bytes / 1024} KB）")
                    } else {
                        setStatus("JPG 解码失败：${file.name}")
                    }
                } else {
                    setStatus("下载完成（${bytes / 1024 / 1024}MB），正在解码 ...")
                    decodePreview(local)
                }
            }.onFailure { e ->
                setStatus("下载失败：${friendlyError(e)}")
            }
        }
    }

    private suspend fun decodePreview(local: File) = withContext(Dispatchers.IO) {
        releasePreview()
        runCatching {
            val h = engine.open(local.absolutePath, halfSize = true)
            if (h == 0L) throw IllegalArgumentException("RAW 解码失败（可能是 HDR/HEIF 变体）")
            val size = engine.getSize(h)
            previewHandle = h
            previewW = size[0]
            previewH = size[1]
            localRawPath = local.absolutePath
        }.onFailure { e ->
            withContext(Dispatchers.Main) {
                setStatus("解码失败：${e.message}")
                toast("解码失败：${e.message}")
            }
        }
        scheduleRender()
    }

    // ---- 渲染 ----

    private fun scheduleRender() {
        renderJob?.cancel()
        renderJob = lifecycleScope.launch {
            delay(120) // 防抖
            renderPreview()
        }
    }

    private suspend fun renderPreview() {
        if (previewHandle == 0L) return
        // 在主线程读取 UI 状态（SeekBar 进度），避免跨线程访问 View
        val exp = exposureEv()
        val con = contrast()
        val (wbR, wbB) = wbGains()
        val currentLut = lut
        val h = previewHandle
        val w = previewW
        val ht = previewH
        val rgb = withContext(Dispatchers.IO) {
            runCatching { engine.develop(h, exp, wbR, 1.0f, wbB, con, currentLut) }.getOrNull()
        } ?: return
        val bmp = withContext(Dispatchers.IO) { rgbToBitmap(rgb, w, ht) }
        binding.ivPreview.setImageBitmap(bmp)
        binding.ivPreview.isVisible = true
    }

    private fun exposureEv(): Float = (binding.sbExposure.progress - 100) / 10f
    private fun contrast(): Float = (binding.sbContrast.progress - 100) / 100f

    /** 相对白平衡增益：蓝-黄 映射到 R/B 通道。 */
    private fun wbGains(): Pair<Float, Float> {
        val temp = (binding.sbWbTemp.progress - 100) / 100f // -1..1
        val tint = (binding.sbWbTint.progress - 100) / 100f
        val wbR = 2f.pow(-temp) * 2f.pow(tint)
        val wbB = 2f.pow(temp) * 2f.pow(-tint)
        return wbR to wbB
    }

    private fun rgbToBitmap(rgb: ByteArray, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        var p = 0
        for (i in pixels.indices) {
            val r = rgb[p].toInt() and 0xFF
            val g = rgb[p + 1].toInt() and 0xFF
            val b = rgb[p + 2].toInt() and 0xFF
            p += 3
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }

    // ---- LUT ----

    private fun loadLut(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val stream = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("无法读取 LUT 文件")
                stream.use { CubeLut.parse(it) }
            }.onSuccess { parsed ->
                lut = parsed
                withContext(Dispatchers.Main) {
                    binding.tvLutName.text = "当前 LUT：${parsed.title ?: "未命名"}（${parsed.size}^3）"
                    scheduleRender()
                }
            }.onFailure { e ->
                withContext(Dispatchers.Main) { toast("LUT 加载失败：${e.message}") }
            }
        }
    }

    // ---- 导出 ----

    private fun export() {
        val rawPath = localRawPath ?: run { toast("请先选择并下载 RAW 文件"); return }
        // 在主线程读取 UI 状态
        val exp = exposureEv()
        val con = contrast()
        val (wbR, wbB) = wbGains()
        val currentLut = lut
        lifecycleScope.launch(Dispatchers.IO) {
            setStatus("正在全分辨率调色出片 ...")
            runCatching {
                val full = engine.open(rawPath, halfSize = false)
                if (full == 0L) throw IllegalArgumentException("RAW 解码失败")
                try {
                    val size = engine.getSize(full)
                    val rgb = engine.develop(full, exp, wbR, 1.0f, wbB, con, currentLut)
                    val jpeg = engine.encodeJpeg(rgb, size[0], size[1], 95)
                    saveToGallery(jpeg, rawPath.substringAfterLast('/').replaceAfterLast('.', "jpg"))
                    size[0] to size[1]
                } finally {
                    engine.close(full)
                }
            }.onSuccess { (w, h) ->
                setStatus("已导出 ${w}x${h} JPEG 到 相册/R7Connect")
                toast("导出完成")
            }.onFailure { e ->
                setStatus("导出失败：${e.message}")
                toast("导出失败：${e.message}")
            }
        }
    }

    private fun saveToGallery(bytes: ByteArray, fileName: String) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/R7Connect")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val collection = if (Build.VERSION.SDK_INT >= 29) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val uri = contentResolver.insert(collection, values)
            ?: throw IllegalStateException("无法创建相册条目")
        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            ?: throw IllegalStateException("无法写入相册")
        if (Build.VERSION.SDK_INT >= 29) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        }
    }

    // ---- 工具 ----

    private fun setStatus(text: String) {
        runOnUiThread { binding.tvStatus.text = text }
    }

    private fun toast(text: String) {
        runOnUiThread { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }
    }

    private fun releasePreview() {
        if (previewHandle != 0L) {
            engine.close(previewHandle)
            previewHandle = 0L
        }
    }

    override fun onDestroy() {
        heartbeatJob?.cancel()
        releasePreview()
        client?.close()
        super.onDestroy()
    }

    // ---- 文件列表适配器 ----

    private class FileAdapter(
        private val onClick: (CcapiClient.CameraFile) -> Unit,
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private data class Row(val header: String? = null, val file: CcapiClient.CameraFile? = null)

        private var rows: List<Row> = emptyList()
        private val collapsed = mutableSetOf<String>()
        private var all: List<CcapiClient.CameraFile> = emptyList()

        fun submit(list: List<CcapiClient.CameraFile>) {
            all = list
            rebuild()
        }

        private fun dateKey(f: CcapiClient.CameraFile): String {
            val d = f.dateTime?.take(10)?.ifBlank { null }
            if (d != null) return d
            // 没有日期时按所在文件夹分组（path 形如 card1/102EOSR7/xxx）
            val seg = f.path.split('/')
            val folder = if (seg.size >= 3) seg[seg.size - 2] else null
            return if (folder != null) "📁 $folder" else "未知日期"
        }

        private fun rebuild() {
            val sorted = all.sortedWith(
                compareByDescending<CcapiClient.CameraFile> { it.dateTime ?: "" }
                    .thenByDescending { it.name }
            )
            val out = mutableListOf<Row>()
            var last: String? = null
            for (f in sorted) {
                val key = dateKey(f)
                if (key != last) {
                    out += Row(header = key)
                    last = key
                }
                if (key !in collapsed) out += Row(file = f)
            }
            rows = out
            notifyDataSetChanged()
        }

        private fun toggle(key: String) {
            if (!collapsed.add(key)) collapsed.remove(key)
            rebuild()
        }

        override fun getItemViewType(position: Int): Int =
            if (rows[position].header != null) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            return if (viewType == 0) {
                HeaderVH(inf.inflate(android.R.layout.simple_list_item_1, parent, false))
            } else {
                FileVH(inf.inflate(android.R.layout.simple_list_item_2, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val row = rows[position]
            val header = row.header
            if (header != null) {
                val h = holder as HeaderVH
                val arrow = if (header in collapsed) "▸" else "▾"
                val count = all.count { dateKey(it) == header }
                h.tv.text = "$arrow $header（$count）"
                h.itemView.setOnClickListener { toggle(header) }
            } else {
                val f = row.file!!
                val vh = holder as FileVH
                vh.name.text = f.name
                val size = if (f.sizeBytes > 0) "${f.sizeBytes / 1024} KB" else "—"
                val kind = if (f.isRaw) "RAW" else "JPG"
                vh.desc.text = "$kind · $size"
                vh.itemView.setOnClickListener { onClick(f) }
            }
        }

        override fun getItemCount(): Int = rows.size

        class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
            val tv: TextView = v.findViewById(android.R.id.text1)
        }

        class FileVH(v: View) : RecyclerView.ViewHolder(v) {
            val name: TextView = v.findViewById(android.R.id.text1)
            val desc: TextView = v.findViewById(android.R.id.text2)
        }
    }
}
