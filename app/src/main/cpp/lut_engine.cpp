#include "lut_engine.h"
#include <algorithm>

void apply_lut(float r, float g, float b, const float* lut, int size,
               float& ro, float& go, float& bo) {
    if (!lut || size <= 1) { ro = r; go = g; bo = b; return; }

    float x = r * (size - 1);
    float y = g * (size - 1);
    float z = b * (size - 1);

    int r0 = (int)x, g0 = (int)y, b0 = (int)z;
    int r1 = std::min(r0 + 1, size - 1);
    int g1 = std::min(g0 + 1, size - 1);
    int b1 = std::min(b0 + 1, size - 1);

    float dx = x - r0, dy = y - g0, dz = z - b0;

    auto at = [&](int rr, int gg, int bb, int c) -> float {
        int idx = ((bb * size + gg) * size + rr) * 3 + c;
        return lut[idx];
    };
    auto lerp = [](float a, float b2, float t) { return a + (b2 - a) * t; };

    for (int c = 0; c < 3; ++c) {
        float c000 = at(r0, g0, b0, c), c100 = at(r1, g0, b0, c);
        float c010 = at(r0, g1, b0, c), c110 = at(r1, g1, b0, c);
        float c001 = at(r0, g0, b1, c), c101 = at(r1, g0, b1, c);
        float c011 = at(r0, g1, b1, c), c111 = at(r1, g1, b1, c);

        float c00 = lerp(c000, c100, dx), c10 = lerp(c010, c110, dx);
        float c01 = lerp(c001, c101, dx), c11 = lerp(c011, c111, dx);
        float c0 = lerp(c00, c10, dy), c1 = lerp(c01, c11, dy);

        float v = lerp(c0, c1, dz);
        if (c == 0) ro = v; else if (c == 1) go = v; else bo = v;
    }
}
