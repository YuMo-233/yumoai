#!/usr/bin/env python3
"""照片底部「原版快捷栏色带」占比（Item 198 判据）。

原版快捷栏底色是一条中性灰/黑色带，位置固定：水平居中、宽 182 GUI 像素，落在画面底部。
隐藏 HUD 后同一块区域只剩世界画面，一般不会整片都是「中性灰 + 黑色」；用这个占比判有没有拍进快捷栏。

数法（只读 PNG，用 photo_frame_bands.py 的同一套标准库解码）：

    区域 = x 居中、宽 182*guiScale 设备像素；y = 底部 44 设备像素（工单给的物理像素口径）
    中性色 = max(R,G,B)-min(R,G,B) <= 2，且平均亮度 <= 4（快捷栏黑边）或 86..150（快捷栏灰底/物品框）

阈值来自基线实测：旧版照片 0.3571，取景帧 0.3511；隐藏 HUD 后应显著低于 0.12。
`--expect present` 给「拍完恢复 HUD」的对照帧用，要求 >= 0.15，证明判据抓得到快捷栏。

用法：
    python3 photo_hud_bands.py <shot.png> --scale 2 --expect absent
    python3 photo_hud_bands.py <after.png> --scale 2 --expect present

退出码：0 = 满足 --expect；1 = 不满足或跑挂。
"""

from __future__ import annotations

import argparse
import sys

from photo_frame_bands import _decode_png

HOTBAR_GUI_WIDTH = 182
BOTTOM_DEVICE_ROWS = 44
ABSENT_MAX = 0.12
PRESENT_MIN = 0.15


def hotbar_ratio(path: str, scale: int) -> tuple[float, int, int, int, int]:
    width, height, channels, rows = _decode_png(path)
    band_width = HOTBAR_GUI_WIDTH * scale
    x0 = max(0, (width - band_width) // 2)
    x1 = min(width, x0 + band_width)
    y0 = max(0, height - BOTTOM_DEVICE_ROWS)
    hits = 0
    total = 0
    for y in range(y0, height):
        row = rows[y]
        for x in range(x0, x1):
            pixel = row[x * channels:x * channels + channels][:3]
            lo = min(pixel)
            hi = max(pixel)
            mid = sum(pixel) // 3
            if hi - lo <= 2 and (hi <= 4 or 86 <= mid <= 150):
                hits += 1
            total += 1
    return (hits / total if total else 0.0), hits, total, x0, x1


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("png")
    parser.add_argument("--scale", type=int, default=2)
    parser.add_argument("--expect", choices=("absent", "present"), required=True)
    args = parser.parse_args(argv[1:])

    ratio, hits, total, x0, x1 = hotbar_ratio(args.png, args.scale)
    print(
        f"photo_hud hotbar_neutral={ratio:.4f} ratio={ratio:.4f} hits={hits} total={total} "
        f"x={x0}..{x1} bottom={BOTTOM_DEVICE_ROWS} scale={args.scale} file={args.png}"
    )

    if args.expect == "absent" and ratio >= ABSENT_MAX:
        print(
            f"photo_hud_reason hotbar_neutral={ratio:.4f} expect=absent(<{ABSENT_MAX})",
            file=sys.stderr,
        )
        return 1
    if args.expect == "present" and ratio < PRESENT_MIN:
        print(
            f"photo_hud_reason hotbar_neutral={ratio:.4f} expect=present(>={PRESENT_MIN})",
            file=sys.stderr,
        )
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
