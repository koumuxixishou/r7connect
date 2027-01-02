package com.r7connect.app.raw

import com.r7connect.app.lut.CubeLut

/**
 * 原生层（LibRaw + libjpeg-turbo + 3D LUT）的 JNI 封装。
 *
 * 管线：CR3 --LibRaw--> 16bit 线性 RGB --曝光/白平衡/对比度--> 伽马编码
 *       --3D LUT--> 8bit RGB --libjpeg-turbo--> JPEG
 */
class RawEngine {

    companion object {
        init {
            System.loadLibrary("r7native")
        }
    }

    /** 打开并解码 RAW。halfSize=true 输出约 1/4 分辨率，用于快速预览。失败返回 0。 */
    external fun open(path: String, halfSize: Boolean): Long

    /** 返回 intArrayOf(width, height)。 */
    external fun getSize(handle: Long): IntArray

    /**
     * 调色出片：返回 8bit RGB888（width*height*3）。
     *  - exposure：EV（0 为中性）
     *  - wbR/wbG/wbB：相对白平衡增益（1.0 为中性，在相机自动白平衡基础上叠加）
     *  - contrast：-1..1（0 中性）
     *  - lut：展平 LUT（size^3 * 3，值域 [0,1]）；null 表示不套 LUT
     */
    external fun develop(
        handle: Long,
        exposure: Float,
        wbR: Float,
        wbG: Float,
        wbB: Float,
        contrast: Float,
        lut: FloatArray?,
        lutSize: Int,
    ): ByteArray

    external fun close(handle: Long)

    /** 将 8bit RGB888 编码为 JPEG 字节（quality 1..100）。 */
    external fun encodeJpeg(rgb: ByteArray, width: Int, height: Int, quality: Int): ByteArray

    /** 便捷：带 CubeLut 的调色。 */
    fun develop(
        handle: Long,
        exposure: Float,
        wbR: Float,
        wbG: Float,
        wbB: Float,
        contrast: Float,
        lut: CubeLut?,
    ): ByteArray = develop(handle, exposure, wbR, wbG, wbB, contrast, lut?.data, lut?.size ?: 0)
}
