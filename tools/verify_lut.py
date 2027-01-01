#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
验证 lut_engine.cpp 的三线性插值算法与 .cube 索引约定（红通道变化最快）一致。

这是 C++ 代码的 1:1 逻辑移植，用于在无 C++ 编译器的环境下验证核心算法正确性。
运行：python tools/verify_lut.py
"""


def apply_lut(r, g, b, lut, size):
    """与 lut_engine.cpp 的 apply_lut 逐行对应。"""
    if not lut or size <= 1:
        return (r, g, b)
    x = r * (size - 1)
    y = g * (size - 1)
    z = b * (size - 1)
    r0, g0, b0 = int(x), int(y), int(z)
    r1 = min(r0 + 1, size - 1)
    g1 = min(g0 + 1, size - 1)
    b1 = min(b0 + 1, size - 1)
    dx, dy, dz = x - r0, y - g0, z - b0

    def at(rr, gg, bb, c):
        idx = ((bb * size + gg) * size + rr) * 3 + c
        return lut[idx]

    def lerp(a, b, t):
        return a + (b - a) * t

    out = []
    for c in range(3):
        c000, c100 = at(r0, g0, b0, c), at(r1, g0, b0, c)
        c010, c110 = at(r0, g1, b0, c), at(r1, g1, b0, c)
        c001, c101 = at(r0, g0, b1, c), at(r1, g0, b1, c)
        c011, c111 = at(r0, g1, b1, c), at(r1, g1, b1, c)
        c00, c10 = lerp(c000, c100, dx), lerp(c010, c110, dx)
        c01, c11 = lerp(c001, c101, dx), lerp(c011, c111, dx)
        c0, c1 = lerp(c00, c10, dy), lerp(c01, c11, dy)
        out.append(lerp(c0, c1, dz))
    return tuple(out)


def build_lut(size, corner_fn):
    """corner_fn(r, g, b) -> (R, G, B)，红通道最快（idx = ((b*N+g)*N+r)*3+c）。"""
    lut = [0.0] * (size * size * size * 3)
    for b in range(size):
        for g in range(size):
            for r in range(size):
                rgb = corner_fn(r, g, b)
                idx = ((b * size + g) * size + r) * 3
                lut[idx], lut[idx + 1], lut[idx + 2] = rgb
    return lut


def close(a, b, eps=1e-4):
    return all(abs(x - y) < eps for x, y in zip(a, b))


def main():
    fails = 0

    # 测试 1：单位 LUT（每个角点映射到自身）→ 三线性插值结果应等于输入本身
    identity = build_lut(2, lambda r, g, b: (r, g, b))
    got = apply_lut(0.3, 0.5, 0.7, identity, 2)
    ok = close(got, (0.3, 0.5, 0.7))
    print(f"[{'PASS' if ok else 'FAIL'}] identity LUT: {got}")
    fails += 0 if ok else 1

    # 测试 2：全红 LUT（所有角点 → (1,0,0)）→ 任意输入都应为 (1,0,0)
    red = build_lut(2, lambda r, g, b: (1.0, 0.0, 0.0))
    got = apply_lut(0.2, 0.7, 0.9, red, 2)
    ok = close(got, (1.0, 0.0, 0.0))
    print(f"[{'PASS' if ok else 'FAIL'}] all-red LUT: {got}")
    fails += 0 if ok else 1

    # 测试 3：红最快索引约定——仅 (r=1,g=0,b=0) 角点为 (1,1,1)，其余为 0。
    # 输入 (0.9,0.1,0.1) 对该角点的三线性权重 ≈ 0.9*0.9*0.9 = 0.729。
    def only_r1(r, g, b):
        return (1.0, 1.0, 1.0) if (r, g, b) == (1, 0, 0) else (0.0, 0.0, 0.0)
    lut = build_lut(2, only_r1)
    got = apply_lut(0.9, 0.1, 0.1, lut, 2)
    expect = 0.9 * 0.9 * 0.9
    ok = close(got, (expect, expect, expect))
    print(f"[{'PASS' if ok else 'FAIL'}] red-fastest index: got={got} expect≈{expect:.4f}")
    fails += 0 if ok else 1

    # 测试 4：33 级 LUT 的角点/边界（内点应落在角点凸组合内，且不越界）
    n = 33
    ramp = build_lut(n, lambda r, g, b: (r / (n - 1), g / (n - 1), b / (n - 1)))
    got = apply_lut(0.123, 0.456, 0.789, ramp, n)
    ok = all(0.0 <= v <= 1.0 for v in got) and close(got, (0.123, 0.456, 0.789), eps=1e-3)
    print(f"[{'PASS' if ok else 'FAIL'}] 33^3 ramp LUT: {tuple(round(v, 4) for v in got)}")
    fails += 0 if ok else 1

    print("\n结果:", "全部通过 (OK)" if fails == 0 else f"{fails} 项失败 (FAIL)")
    return 1 if fails else 0


if __name__ == "__main__":
    raise SystemExit(main())
