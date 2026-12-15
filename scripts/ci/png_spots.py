#!/usr/bin/env python3
"""Spots of one colour in a region of a PNG screenshot (the map's marks of a category search), without
third-party modules: the pixels within 12 of the colour in each channel, joined where they touch (also
diagonally), and kept when a spot holds at least <min pixels>. Two marks that overlap are one spot.
Several colours, separated by commas, are the shades one colour is drawn in: a pixel near any of them counts.

Usage: png_spots.py <file.png> <left> <top> <right> <bottom> <#rrggbb>[,<#rrggbb>...] <min pixels>   (fractions of width and height)
Prints: "<spots>" and then one line "<x> <y> <pixels>" per spot (its centre, in pixels of the whole PNG), largest first.
"""

import importlib.util
import sys
from pathlib import Path

spec = importlib.util.spec_from_file_location("png_stats", Path(__file__).with_name("png_stats.py"))
png_stats = importlib.util.module_from_spec(spec)
spec.loader.exec_module(png_stats)


def spots(path, box, colour, min_pixels):
    """The spots of [colour] (or of any of its shades, comma-separated) in [box] (left, top, right, bottom as fractions): (pixels, x, y), largest first."""
    width, height, bpp, rows = png_stats.read_png(path)
    left, top, right, bottom = int(box[0] * width), int(box[1] * height), int(box[2] * width), int(box[3] * height)
    shades = [bytes.fromhex(shade.strip().lstrip("#")) for shade in colour.split(",")]
    near = set()
    for y in range(top, bottom):
        row = rows[y]
        for x in range(left, right):
            px = row[x * bpp : x * bpp + 3]
            if any(all(abs(a - b) <= 12 for a, b in zip(px, want)) for want in shades):
                near.add((x, y))
    found = []
    while near:
        start = near.pop()
        todo, xs, ys = [start], 0, 0
        count = 0
        while todo:
            x, y = todo.pop()
            count += 1
            xs += x
            ys += y
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1):
                    n = (x + dx, y + dy)
                    if n in near:
                        near.remove(n)
                        todo.append(n)
        if count >= min_pixels:
            found.append((count, xs // count, ys // count))
    return sorted(found, reverse=True)


def main():
    box = [float(v) for v in sys.argv[2:6]]
    found = spots(sys.argv[1], box, sys.argv[6], int(sys.argv[7]))
    print(len(found))
    for count, x, y in found:
        print(x, y, count)


if __name__ == "__main__":
    main()
