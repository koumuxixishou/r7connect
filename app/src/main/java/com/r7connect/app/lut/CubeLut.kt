package com.r7connect.app.lut

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

/**
 * .cube 3D LUT 解析器。
 *
 * 支持 Adobe/Resolve 常见格式：
 *   TITLE "xxx"
 *   LUT_3D_SIZE 33          (或 LUT_1D_SIZE，此处只支持 3D)
 *   DOMAIN_MIN 0.0 0.0 0.0
 *   DOMAIN_MAX 1.0 1.0 1.0
 *   0.000000 0.000000 0.000000
 *   ...
 *
 * 数据行顺序：红通道变化最快（r + g*N + b*N^2），与原生层 trilinear 插值约定一致。
 */
class CubeLut(
    val title: String?,
    val size: Int,
    /** 展平后的 RGB 三元组数组，长度 = size^3 * 3，值域 [0,1]。 */
    val data: FloatArray,
) {
    companion object {
        fun parse(input: InputStream): CubeLut {
            val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
            var title: String? = null
            var size = -1
            var domainMin = 0f
            var domainMax = 1f
            val values = ArrayList<Float>(1 shl 20)

            reader.forEachLine { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachLine
                val parts = line.split(Regex("\\s+"))
                when {
                    line.startsWith("TITLE") -> title = line.substringAfter('"').substringBefore('"')
                    line.startsWith("LUT_3D_SIZE") -> size = parts.getOrNull(1)?.toIntOrNull() ?: -1
                    line.startsWith("LUT_1D_SIZE") ->
                        throw IllegalArgumentException("暂不支持 1D LUT，请提供 3D LUT")
                    line.startsWith("DOMAIN_MIN") ->
                        domainMin = parts.getOrNull(1)?.toFloatOrNull() ?: 0f
                    line.startsWith("DOMAIN_MAX") ->
                        domainMax = parts.getOrNull(1)?.toFloatOrNull() ?: 1f
                    // 数据行：3 或 4 个数字（第 4 个忽略）
                    else -> {
                        val f = parts.take(3).map { it.toFloatOrNull() ?: 0f }
                        if (f.size == 3) values.addAll(f)
                    }
                }
            }

            if (size <= 1) throw IllegalArgumentException("缺少有效的 LUT_3D_SIZE")
            val expected = size * size * size * 3
            if (values.size < expected) {
                throw IllegalArgumentException(
                    "LUT 数据不完整：期望 $expected 个值，实际 ${values.size}"
                )
            }

            // 归一化到 domain 范围
            val domainSpan = domainMax - domainMin
            val norm = FloatArray(expected)
            for (i in 0 until expected) {
                val v = values[i]
                norm[i] = if (domainSpan <= 0f) v else (v - domainMin) / domainSpan
            }
            return CubeLut(title, size, norm)
        }
    }
}
