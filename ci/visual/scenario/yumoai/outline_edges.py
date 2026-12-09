#!/usr/bin/env python3
"""输入条焦点圈的四条边像素统计（G-AICORE-67 用）。

为什么要有这个：focus 圈是 `outline`，AUI 用「四条直边 + 四个圆角」的三角形网格画出来
（`Graph.addComplexRoundedBorderVertices`）。带宽缩到 1px 时，直边带在设备像素上还剩
2*scale 行，理论上不会整条丢；但「理论上」不算数，所以在截图上数一遍。

数法：以探针给的胶囊矩形（GUI 坐标，border-box）为准，把四条边各取一条带
（外侧带 outline 宽 + 内侧带 border 宽），跳过两端的圆角区，数命中强调色的设备像素。
输出每边命中数，任一边为 0 就是「边丢了」。

用法：
    python3 outline_edges.py <shot.png> --rect x,y,w,h --scale 2 --color '#5aa9ff'

输出（一行）：
    outline_edges top=<n> right=<n> bottom=<n> left=<n> samples=<n> scale=<s>

只用标准库（zlib 解 8bit 非隔行 PNG），与 scaffold 的 png_stats.py 同一套解码思路。
"""

from __future__ import annotations

import argparse
import struct
import sys
import zlib


def _decode_png(path: str):
    with open(path, "rb") as fh:
        data = fh.read()
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(f"{path}: 不是 PNG")
    pos = 8
    width = height = bit_depth = color_type = interlace = None
    idat = bytearray()
    while pos + 8 <= len(data):
        (length,) = struct.unpack(">I", data[pos:pos + 4])
        ctype = data[pos + 4:pos + 8]
        body = data[pos + 8:pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            width, height, bit_depth, color_type, _c, _f, interlace = struct.unpack(">IIBBBBB", body)
        elif ctype == b"IDAT":
            idat += body
        elif ctype == b"IEND":
            break
    if width is None:
        raise ValueError(f"{path}: 缺 IHDR")
    if bit_depth != 8:
        raise ValueError(f"{path}: 只支持 8 bit（实得 {bit_depth}）")
    if interlace != 0:
        raise ValueError(f"{path}: 只支持非隔行（实得 {interlace}）")
    if color_type == 2:
        channels = 3
    elif color_type == 6:
        channels = 4
    else:
        raise ValueError(f"{path}: 只支持 RGB/RGBA（实得 {color_type}）")

    raw = zlib.decompress(bytes(idat))
    stride = width * channels
    rows: list[bytearray] = []
    prev = bytearray(stride)
    off = 0
    for _ in range(height):
        ftype = raw[off]
        off += 1
        line = bytearray(raw[off:off + stride])
        off += stride
        if ftype == 0:
            pass
        elif ftype == 1:
            for i in range(channels, stride):
                line[i] = (line[i] + line[i - channels]) & 0xFF
        elif ftype == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 0xFF
        elif ftype == 3:
            for i in range(stride):
                left = line[i - channels] if i >= channels else 0
                line[i] = (line[i] + ((left + prev[i]) >> 1)) & 0xFF
        elif ftype == 4:
            for i in range(stride):
                a = line[i - channels] if i >= channels else 0
                b = prev[i]
                c = prev[i - channels] if i >= channels else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pred = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pred) & 0xFF
        else:
            raise ValueError(f"{path}: 未知行过滤类型 {ftype}")
        prev = line
        rows.append(line)
    return width, height, channels, rows


def _parse_hex(text: str) -> tuple[int, int, int]:
    t = text.strip().lstrip("#")
    if len(t) == 8:  # AARRGGBB
        t = t[2:]
    if len(t) != 6:
        raise ValueError(f"颜色要 #RRGGBB：{text}")
    return int(t[0:2], 16), int(t[2:4], 16), int(t[4:6], 16)


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("png")
    ap.add_argument("--rect", required=True, help="x,y,w,h（GUI 坐标，border-box）")
    ap.add_argument("--scale", type=int, default=2, help="guiScale：GUI 像素 → 设备像素")
    ap.add_argument("--color", default="#5aa9ff")
    ap.add_argument("--tolerance", type=int, default=14)
    ap.add_argument("--band", type=int, default=1, help="每侧带的总宽（CSS px）：外侧 outline + 内侧 border")
    ap.add_argument("--corner", type=float, default=14.0, help="两端跳过的圆角长度（CSS px）")
    args = ap.parse_args(argv[1:])

    x, y, w, h = (float(v) for v in args.rect.split(","))
    tr, tg, tb = _parse_hex(args.color)
    s = args.scale
    width, height, ch, rows = _decode_png(args.png)

    x0, y0 = int(round(x * s)), int(round(y * s))
    x1, y1 = int(round((x + w) * s)), int(round((y + h) * s))
    band = max(1, int(round(args.band * s)))
    corner = int(round(args.corner * s))

    def hit(px: int, py: int) -> bool:
        if px < 0 or py < 0 or px >= width or py >= height:
            return False
        i = px * ch
        return abs(rows[py][i] - tr) <= args.tolerance \
            and abs(rows[py][i + 1] - tg) <= args.tolerance \
            and abs(rows[py][i + 2] - tb) <= args.tolerance

    # 四条边各取一条带：上/下取 y 方向 [边-band, 边+band)，左/右取 x 方向同理。
    # 带沿整条边长铺满（含两端的圆角区）：胶囊是「药丸」形，圆角半径 14.5 已经把 29px 高的
    # 左右两条直边吃光，直边长度为 0，只数直边的话左右两边恒为 0，判不出「边有没有丢」。
    counts = {"top": 0, "right": 0, "bottom": 0, "left": 0}
    for px in range(x0, x1):
        for py in range(y0 - band, y0 + band):
            counts["top"] += hit(px, py)
        for py in range(y1 - band, y1 + band):
            counts["bottom"] += hit(px, py)
    for py in range(y0, y1):
        for px in range(x0 - band, x0 + band):
            counts["left"] += hit(px, py)
        for px in range(x1 - band, x1 + band):
            counts["right"] += hit(px, py)

    straight_v = max(0, (y1 - y0) - 2 * corner)
    samples = 2 * (x1 - x0) * 2 * band + 2 * (y1 - y0) * 2 * band
    print(
        f"outline_edges top={counts['top']} right={counts['right']} "
        f"bottom={counts['bottom']} left={counts['left']} samples={int(samples)} "
        f"scale={s} straightV={straight_v}"
    )
    return 0 if all(v > 0 for v in counts.values()) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
