#pragma once
#include <cstdint>

// 解码后的 RAW 句柄，由原生层持有。
struct RawHandle {
    void* impl = nullptr;              // LibRaw 实例（opaque）
    void* memImage = nullptr;          // libraw_processed_image_t*（opaque）
    int width = 0;
    int height = 0;
    uint16_t* rgb16 = nullptr;         // width*height*3，16bit 显示编码 RGB（sRGB 伽马）
};

extern "C" {

// 打开并解码 RAW，返回句柄（>0），失败返回 0；输出宽高到 out_w/out_h。
long raw_open(const char* path, int half_size, int* out_w, int* out_h);

void raw_close(long handle);

// 调色出片到 8bit RGB888（长度 width*height*3）。
// lut 为 size^3*3 的 float 数组（值域 [0,1]），可为空。返回 0 成功。
int raw_develop(long handle, float exposure, float wb_r, float wb_g, float wb_b,
                float contrast, const float* lut, int lut_size, uint8_t* out_rgb8);

}
