#include "raw_decoder.h"
#include "lut_engine.h"
#include <libraw/libraw.h>
#include <cmath>

namespace {
inline RawHandle* as_handle(long h) { return reinterpret_cast<RawHandle*>(h); }

inline float clamp01(float x) {
    return x < 0.0f ? 0.0f : (x > 1.0f ? 1.0f : x);
}
}

long raw_open(const char* path, int half_size, int* out_w, int* out_h) {
    auto* h = new RawHandle();
    auto* raw = new LibRaw();
    h->impl = raw;

    // 解码参数：
    //  - half_size：预览用 1/4 分辨率
    //  - use_camera_wb：保留相机自动白平衡，App 在此基础上相对调节
    //  - output_color=1 + output_bps=16：16bit sRGB 输出
    //  - no_auto_bright=1：不做自动提亮，得到稳定的“平调”起点（类似线性配置）
    raw->imgdata.params.half_size = half_size ? 1 : 0;
    raw->imgdata.params.use_camera_wb = 1;
    raw->imgdata.params.output_color = 1;
    raw->imgdata.params.output_bps = 16;
    raw->imgdata.params.no_auto_bright = 1;

    if (raw->open_file(path) != LIBRAW_SUCCESS) { delete raw; delete h; return 0; }
    if (raw->unpack() != LIBRAW_SUCCESS) { raw->recycle(); delete raw; delete h; return 0; }
    if (raw->dcraw_process() != LIBRAW_SUCCESS) { raw->recycle(); delete raw; delete h; return 0; }

    int err = 0;
    libraw_processed_image_t* img = raw->dcraw_make_mem_image(&err);
    if (!img || err != LIBRAW_SUCCESS) {
        raw->recycle(); delete raw; delete h; return 0;
    }

    h->width = img->width;
    h->height = img->height;
    h->rgb16 = reinterpret_cast<uint16_t*>(img->data);  // 16bit RGB（小端）
    h->memImage = img;

    if (out_w) *out_w = h->width;
    if (out_h) *out_h = h->height;
    return reinterpret_cast<long>(h);
}

void raw_close(long handle) {
    auto* h = as_handle(handle);
    if (!h) return;
    auto* raw = static_cast<LibRaw*>(h->impl);
    if (raw) {
        if (h->memImage) {
            LibRaw::dcraw_clear_mem(static_cast<libraw_processed_image_t*>(h->memImage));
        }
        raw->recycle();
        delete raw;
    }
    delete h;
}

int raw_develop(long handle, float exposure, float wb_r, float wb_g, float wb_b,
                float contrast, const float* lut, int lut_size, uint8_t* out_rgb8) {
    auto* h = as_handle(handle);
    if (!h || !h->rgb16 || !out_rgb8) return -1;

    const int n = h->width * h->height;
    const uint16_t* src = h->rgb16;

    // 说明：LibRaw 输出已是 sRGB 伽马编码。为简化管线，曝光/白平衡在显示域近似
    // 处理（严格做法应先转线性）。这是 v0.1 的取舍，见 README。
    const float expFactor = std::exp2(exposure);
    const float c = 1.0f + contrast;

    for (int i = 0; i < n; ++i) {
        float r = src[i * 3 + 0] / 65535.0f;
        float g = src[i * 3 + 1] / 65535.0f;
        float b = src[i * 3 + 2] / 65535.0f;

        r *= wb_r * expFactor;
        g *= wb_g * expFactor;
        b *= wb_b * expFactor;

        // 对比度：绕中灰 0.5 缩放
        r = (r - 0.5f) * c + 0.5f;
        g = (g - 0.5f) * c + 0.5f;
        b = (b - 0.5f) * c + 0.5f;

        if (lut && lut_size > 1) {
            apply_lut(r, g, b, lut, lut_size, r, g, b);
        }

        out_rgb8[i * 3 + 0] = (uint8_t)std::lround(clamp01(r) * 255.0f);
        out_rgb8[i * 3 + 1] = (uint8_t)std::lround(clamp01(g) * 255.0f);
        out_rgb8[i * 3 + 2] = (uint8_t)std::lround(clamp01(b) * 255.0f);
    }
    return 0;
}
