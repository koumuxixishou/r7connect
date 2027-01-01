#include "jpeg_encoder.h"
#include <turbojpeg.h>
#include <cstdlib>
#include <cstring>

int jpeg_encode_rgb888(const uint8_t* rgb, int w, int h, int quality, uint8_t** out) {
    if (!rgb || !out) return -1;
    tjhandle tj = tjInitCompress();
    if (!tj) return -1;

    unsigned char* jpegBuf = nullptr;
    unsigned long jpegSize = 0;

    // TJSAMP_444：4:4:4 采样，避免色度抽样带来的画质损失（对齐“不损失画质”诉求）。
    int rc = tjCompress2(tj, rgb, w, 0, h, TJPF_RGB,
                         &jpegBuf, &jpegSize, TJSAMP_444, quality, TJFLAG_FASTDCT);
    tjDestroy(tj);
    if (rc != 0 || !jpegBuf || jpegSize == 0) {
        if (jpegBuf) tjFree(jpegBuf);
        return -1;
    }

    *out = (uint8_t*)malloc(jpegSize);
    if (!*out) { tjFree(jpegBuf); return -1; }
    memcpy(*out, jpegBuf, jpegSize);
    tjFree(jpegBuf);
    return (int)jpegSize;
}
