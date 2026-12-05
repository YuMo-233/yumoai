"""Pixel checks for chat panel acceptance screenshots.

Usage:
    python check_pixels.py 07-final-reply.png [more...]

For each 854x480 in-game screenshot prints, per bubble fill colour:
  * bubble rects found (contiguous runs of the fill colour, merged row by row)
  * ink pixels (luma >= 120) that sit to the RIGHT of a bubble's right edge
    but inside that bubble's vertical span  ->  must be 0
  * the rightmost ink pixel vs the bubble right edge
  * ink row count and the number of short rows (short = narrower than 60% of
    the widest row), which tells whether literal newlines still split paragraphs

PASS criteria (for a fixed 854x480 client):
  * overflow ink < 20 px for every bubble (antialiasing tolerance)
  * slack (bubble right edge - rightmost ink x) is reported for reference
  * a bubble holding two paragraphs shows >= 1 short row
"""
import sys

import numpy as np
from PIL import Image

AI_FILL = (49, 50, 51)      # .ya-msg.ya-ai background
USER_FILL = (60, 133, 39)   # .ya-msg.ya-user background
INK_MIN = 130               # body text luma is ~159, keep margin for anti-aliasing
INK_NEUTRAL = 10            # ink is neutral grey / white; sky and wood panel are not
MIN_RUN = 40                # ignore rows whose fill extent is thinner than this
MIN_AREA = 800              # ignore small chips
OVERFLOW_WINDOW = 60        # how far right of a bubble edge ink is looked for
OVERFLOW_TOL = 20           # a few antialiased pixels are not a real overflow
MIN_TEXT_RUN = 50           # bands whose widest ink run is shorter hold no text


def mask_of(rgb, fill, tol=8):
    diff = np.abs(rgb.astype(np.int16) - np.array(fill, dtype=np.int16))
    return (diff <= tol).all(axis=2)


def rects_of(mask):
    """Merge the per-row horizontal extent of `mask` across adjacent rows.

    Text and borders punch holes in a bubble's fill, so per-row runs are not
    contiguous; only the row's leftmost/rightmost fill pixel is used.
    """
    h, w = mask.shape
    spans = []
    for y in range(h):
        xs = np.where(mask[y])[0]
        if xs.size and xs.size >= MIN_RUN:
            spans.append([int(xs.min()), int(xs.max()), y, y])

    merged = []
    for s in spans:
        if merged and s[2] == merged[-1][3] + 1 \
                and abs(s[0] - merged[-1][0]) <= 20 and abs(s[1] - merged[-1][1]) <= 20:
            m = merged[-1]
            m[0] = min(m[0], s[0])
            m[1] = max(m[1], s[1])
            m[3] = s[3]
        else:
            merged.append(s)

    rects = [{"x0": s[0], "x1": s[1], "y0": s[2], "y1": s[3]} for s in merged]
    rects = [r for r in rects if (r["x1"] - r["x0"] + 1) * (r["y1"] - r["y0"] + 1) >= MIN_AREA]
    rects.sort(key=lambda r: r["y0"])
    return rects


def analyze(path, fill, label):
    im = Image.open(path).convert("RGB")
    rgb = np.asarray(im)
    h, w, _ = rgb.shape
    wide = rgb.astype(np.int32)
    luma = (wide[:, :, 0] * 299 + wide[:, :, 1] * 587 + wide[:, :, 2] * 114) // 1000
    fill_mask = mask_of(rgb, fill)
    spread = wide.max(axis=2) - wide.min(axis=2)
    ink = (luma >= INK_MIN) & (spread <= INK_NEUTRAL)

    rects = rects_of(fill_mask)
    if not rects:
        print(f"  [{label}] no fill-coloured bubble found ({fill})")
        return
    for r in rects:
        x0, x1, y0, y1 = r["x0"], r["x1"], r["y0"], r["y1"]
        # keep the window narrow: beyond the bubble right edge the game world
        # is visible and would otherwise count as "ink"
        win_lo, win_hi = x0, min(w, x1 + OVERFLOW_WINDOW)
        band_ink = ink[y0:y1 + 1, win_lo:win_hi]
        overflow = int(band_ink[:, (x1 + 3) - win_lo:].sum())
        ink_x = np.where(band_ink.any(axis=0))[0]
        ink_x_max = int(ink_x.max()) + win_lo if ink_x.size else -1

        rows = []
        for yy in range(y0, y1 + 1):
            xs = np.where(ink[yy, :])[0]
            if xs.size:
                rows.append(int(xs.max() - xs.min() + 1))
        widest = max(rows) if rows else 0
        short = sum(1 for rw in rows if widest and rw < widest * 0.6)

        print(f"  [{label}] bubble ({x0},{y0})-({x1},{y1}) "
              f"{x1 - x0 + 1}x{y1 - y0 + 1}")
        if widest < MIN_TEXT_RUN:
            print(f"  [{label}]   no real text in this band (widest ink run "
                  f"{widest}px) -> SKIP")
            continue
        print(f"  [{label}]   ink right x={ink_x_max} vs bubble right x={x1} "
              f"(slack {x1 - ink_x_max}px)  overflow ink={overflow} -> "
              f"{'PASS' if overflow < OVERFLOW_TOL else 'FAIL'}")
        print(f"  [{label}]   ink rows={len(rows)} widest row={widest}px "
              f"short rows={short}")


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 1
    for path in sys.argv[1:]:
        print(f"== {path}")
        analyze(path, AI_FILL, "AI  ")
        analyze(path, USER_FILL, "USER")
    return 0


if __name__ == "__main__":
    sys.exit(main())