#pragma once

// 对单个像素应用 3D LUT（三线性插值）。
// lut 为 size^3*3 的 float 数组（值域 [0,1]），索引顺序：红通道变化最快
// （idx = ((b*size + g)*size + r)*3 + c），与 .cube 文件的行序一致。
void apply_lut(float r, float g, float b, const float* lut, int size,
               float& ro, float& go, float& bo);
