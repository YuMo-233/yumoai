#!/usr/bin/env python3
"""照片上「取景框带」的白像素占比（G189-07 断言 7 用）。

为什么要有这个：断言 5 只读 PNG 头（尺寸 / 字节数），断言 6 只看证据帧，照片本身从来没被当成
像素看过 —— 而照片是这个功能唯一的产物。`PhotoOverlay.render` 在 `hidingOverlay` 这一帧直接
return，照片里不该有框；但「代码顺序看起来对」不算数，所以在照片上数一遍。

数法：取景框是四角折线（`MARGIN=16`、`CORNER=30`、`THICK=3`，GUI 像素，见 PhotoOverlay）。
每个角两条带，共 8 条带，按 guiScale 换算成设备像素后统计「接近纯白」的像素占比：

    接近纯白 = min(R,G,B) >= 240

为什么 240 之外还数一遍 230：取景框颜色是 `0xE6FFFFFF`（alpha 230/255），压到背景上后
`min(R,G,B)` 只有 230 + 0.098*背景min —— 对着天空（背景 min≈95）合成出来就是 239，**刚
好擦着 240 这条线**，所以证据帧里带 240 算只有 0.70、0.12（不是「框没画」）。230 这条线才
是「这一带被框压过」的稳妥判据，所以对照（证据帧）用 230 数，主判据（照片）按工单数 240。

为什么这样判：世界里有雪会白，但一条 60x6 设备像素的带不可能整条都是雪；框画上去的话这条
带基本全白（>0.9）。「照片里 8 条带的占比都很低」才是「框没拍进去」；证据帧同几条带应该
很高，用 `--expect present` 跑一次当对照，证明这条判据真能抓到框。

中心十字（光标处那条十字，`CROSS_RADIUS=10`）只查照片中心 ±10 设备像素那一小块：十字正中
就在那儿，框和十字只要被拍进去，这一小块必然白。

用法：
    python3 photo_frame_bands.py <shot.png> --size 854x480 --scale 2 --expect absent
    python3 photo_frame_bands.py <viewfinder.png> --size 854x480 --scale 2 --expect present

输出（先逐带一行、最后一行汇总）：
    photo_bands band=tl_h r240=0.1222 r230=0.9000 mean=240.9 n=360
    photo_bands max240=.. min240=.. max230=.. min230=.. center240=.. center230=.. size=854x480
                scale=2 file=<path>

退出码：0 = 满足 --expect；1 = 不满足或跑挂。

只用标准库（zlib 解 8bit 非隔行 PNG），与 scaffold 的 png_stats.py、本目录的 outline_edges.py
同一套解码思路 —— 云端 runner 只有 setup-python 3.12，没有 Pillow（scaffold 自己的 png_stats.py
注释也写了「不想为看一眼图再装第三方包」）。
"""

from __future__ import annotations

import argparse
import struct
import sys
import zlib

WHITE = 240   # 工单给的「接近纯白」线
WHITE_LO = 230  # 带 alpha 的取景框（0xE6FFFFFF）压过背景后落在这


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


def _ratio(rows, ch, width, height, x0: int, y0: int, x1: int, y1: int):
    """窗口内 240/230 两条线的占比 + 最小通道的均值（看清底色有多亮）。"""
    x0, y0 = max(0, x0), max(0, y0)
    x1, y1 = min(width, x1), min(height, y1)
    if x1 <= x0 or y1 <= y0:
        return 0.0, 0.0, 0.0
    hi = lo = 0
    msum = 0
    total = 0
    for py in range(y0, y1):
        row = rows[py]
        for px in range(x0, x1):
            i = px * ch
            m = min(row[i], row[i + 1], row[i + 2])
            msum += m
            if m >= WHITE:
                hi += 1
            if m >= WHITE_LO:
                lo += 1
            total += 1
    return hi / total, lo / total, msum / total


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("png")
    ap.add_argument("--size", required=True, help="设备像素宽高，如 854x480")
    ap.add_argument("--scale", type=int, default=2, help="guiScale：GUI 像素 → 设备像素")
    ap.add_argument("--margin", type=int, default=16, help="取景框到边缘的距离（GUI px）")
    ap.add_argument("--corner", type=int, default=30, help="折线边长（GUI px）")
    ap.add_argument("--thick", type=int, default=3, help="折线线宽（GUI px）")
    ap.add_argument("--center-window", type=int, default=10, help="中心检测半窗（设备 px）")
    ap.add_argument("--expect", choices=("absent", "present"), default="absent")
    args = ap.parse_args(argv[1:])

    want_w, want_h = (int(v) for v in args.size.lower().split("x"))
    width, height, ch, rows = _decode_png(args.png)
    if (width, height) != (want_w, want_h):
        print(f"photo_bands error=size size={width}x{height} want={want_w}x{want_h}")
        return 1

    s, m, a, t = args.scale, args.margin, args.corner, args.thick
    left, top = m * s, m * s
    right, bottom = width - m * s, height - m * s
    arm, thick = a * s, t * s

    wins = {
        "tl_h": (left, top, left + arm, top + thick),
        "tl_v": (left, top, left + thick, top + arm),
        "tr_h": (right - arm, top, right, top + thick),
        "tr_v": (right - thick, top, right, top + arm),
        "br_h": (right - arm, bottom - thick, right, bottom),
        "br_v": (right - thick, bottom - arm, right, bottom),
        "bl_h": (left, bottom - thick, left + arm, bottom),
        "bl_v": (left, bottom - arm, left + thick, bottom),
    }
    bands = {}
    ms = []
    samples = 0
    for name, (x0, y0, x1, y1) in wins.items():
        hi, lo, mm = _ratio(rows, ch, width, height, x0, y0, x1, y1)
        bands[name] = (hi, lo)
        ms.append(mm)
        samples += (x1 - x0) * (y1 - y0)
        print(f"photo_bands band={name} r240={hi:.4f} r230={lo:.4f} mean={mm:.1f} n={n(x1, x0, y1, y0)}")

    worst_hi = max(bands, key=lambda k: bands[k][0])
    worst_lo = max(bands, key=lambda k: bands[k][1])
    min_hi = min(bands, key=lambda k: bands[k][0])
    min_lo = min(bands, key=lambda k: bands[k][1])

    cw = args.center_window
    cx, cy = width // 2, height // 2
    c_hi, c_lo, _cmm = _ratio(rows, ch, width, height, cx - cw, cy - cw, cx + cw, cy + cw)

    print(
        "photo_bands max240={:.4f} worst240={} min240={:.4f} max230={:.4f} min230={:.4f}@{} "
        "center240={:.4f} center230={:.4f} meanmin={:.1f} size={}x{} scale={} "
        "samples={} samples_center={} file={}".format(
            bands[worst_hi][0], worst_hi, bands[min_hi][0],
            bands[worst_lo][1], bands[min_lo][1], min_lo,
            c_hi, c_lo, sum(ms) / len(ms), width, height, s,
            samples, (2 * cw) ** 2, args.png,
        )
    )

    if args.expect == "present":
        bad = [(k, v[1]) for k, v in bands.items() if v[1] <= 0.9]
    else:
        bad = [(k, v[0]) for k, v in bands.items() if v[0] >= 0.5]
        if c_hi >= 0.05:
            bad.append(("center", c_hi))
    if bad:
        print(
            "photo_bands_reason "
            + " ".join(f"{k}={v:.4f}" for k, v in bad)
            + f" expect={'present(每带 r230>0.9)' if args.expect == 'present' else 'absent(每带 r240<0.5)'}",
            file=sys.stderr,
        )
        return 1
    return 0


def n(x1: int, x0: int, y1: int, y0: int) -> int:
    return max(0, x1 - x0) * max(0, y1 - y0)


if __name__ == "__main__":
    sys.exit(main(sys.argv))
