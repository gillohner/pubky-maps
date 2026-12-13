#!/usr/bin/env python3
"""How much of a region two PNG screenshots of the same size show alike, without third-party
modules: the share of its pixels (every second one each way) that differ by at most 12 in each
channel. The region-pack test compares the map as the app's own reader and as MapLibre's draw it.

Usage: png_same.py <a.png> <b.png> <left> <top> <right> <bottom>   (fractions of width and height)
Prints: "<share>", 0.000 to 1.000; fails when the two differ in size.
"""

import importlib.util
import sys
from pathlib import Path

spec = importlib.util.spec_from_file_location("png_stats", Path(__file__).with_name("png_stats.py"))
png_stats = importlib.util.module_from_spec(spec)
spec.loader.exec_module(png_stats)


def same(first, second, box):
    """The share of the pixels of [box] (left, top, right, bottom as fractions) alike in both files."""
    width, height, bpp_a, rows_a = png_stats.read_png(first)
    width_b, height_b, bpp_b, rows_b = png_stats.read_png(second)
    if (width, height) != (width_b, height_b):
        raise ValueError(f"{first} is {width}x{height}, {second} is {width_b}x{height_b}")
    alike = total = 0
    for y in range(int(box[1] * height), int(box[3] * height), 2):
        row_a, row_b = rows_a[y], rows_b[y]
        for x in range(int(box[0] * width), int(box[2] * width), 2):
            a = row_a[x * bpp_a : x * bpp_a + 3]
            b = row_b[x * bpp_b : x * bpp_b + 3]
            total += 1
            alike += all(abs(p - q) <= 12 for p, q in zip(a, b))
    return alike / total if total else 0.0


def main():
    try:
        print(f"{same(sys.argv[1], sys.argv[2], [float(v) for v in sys.argv[3:7]]):.3f}")
    except ValueError as error:
        sys.exit(f"png_same: {error}")


if __name__ == "__main__":
    main()
