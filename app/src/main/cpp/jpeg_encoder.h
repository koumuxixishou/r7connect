#pragma once
#include <cstdint>

// 将 RGB888 编码为 JPEG（quality 1..100，TJSAMP_444 无色度抽样）。
// *out 为 malloc 分配的缓冲区，需调用方 free()。返回字节数，失败返回 -1。
int jpeg_encode_rgb888(const uint8_t* rgb, int w, int h, int quality, uint8_t** out);
