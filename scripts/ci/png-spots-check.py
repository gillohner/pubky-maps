#!/usr/bin/env python3
"""Checks scripts/ci/png_spots.py on PNGs it writes: three red discs on a grey map, one of them over the
region's edge and one a speck below the size asked, give two spots at the discs' centres; a red of
another shade and an empty region give none; with two shades asked for, a mark in each counts.
CI: android.yml, build job.

Usage: png-spots-check.py
"""
import importlib.util
import struct
import sys
import tempfile
import zlib
from pathlib import Path

spec = importlib.util.spec_from_file_location("png_spots", Path(__file__).with_name("png_spots.py"))
png_spots = importlib.util.module_from_spec(spec)
spec.loader.exec_module(png_spots)
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


def write_png(path, width, height, pixel):
    raw = b"".join(b"\x00" + b"".join(bytes(pixel(x, y)) for x in range(width)) for y in range(height))

    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body) & 0xFFFFFFFF)

    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)))
        f.write(chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


RED = (0xD9, 0x30, 0x25)
GREY = (0xE0, 0xE0, 0xE0)


def disc(cx, cy, r, colour):
    return lambda x, y: (x - cx) ** 2 + (y - cy) ** 2 <= r * r, colour


def map_with(*marks):
    def pixel(x, y):
        for inside, colour in marks:
            if inside(x, y):
                return colour
        return GREY

    return pixel


with tempfile.TemporaryDirectory() as tmp:
    shot = Path(tmp) / "map.png"
    # Two marks, a speck of 4 pixels and a darker red (another shade, 30 off in red).
    write_png(shot, 200, 100, map_with(disc(40, 50, 10, RED), disc(120, 30, 8, RED), disc(170, 80, 1, RED), disc(80, 80, 6, (0xBB, 0x30, 0x25))))
    found = png_spots.spots(str(shot), (0, 0, 1, 1), "#d93025", 20)
    expect(len(found) == 2, f"two spots expected, found {found}")
    expect(found and found[0][1:] == (40, 50), f"the largest spot is not at the first disc: {found}")
    expect(len(found) > 1 and found[1][1:] == (120, 30), f"the second spot is not at the second disc: {found}")
    # The region's box cuts the first disc away.
    found = png_spots.spots(str(shot), (0.4, 0, 1, 1), "#d93025", 20)
    expect([f[1:] for f in found] == [(120, 30)], f"only the second disc is in the right part: {found}")
    found = png_spots.spots(str(shot), (0, 0, 0.1, 0.1), "#d93025", 1)
    expect(found == [], f"an empty corner has spots: {found}")
    # Several shades of one colour: a mark drawn at 90 % and one in full both count, another red does not.
    dim = (0xC3, 0x2B, 0x21)
    write_png(shot, 200, 100, map_with(disc(40, 50, 10, RED), disc(120, 30, 8, dim), disc(80, 80, 6, (0xA0, 0x30, 0x25))))
    found = png_spots.spots(str(shot), (0, 0, 1, 1), "#c32b21,#d93025", 20)
    expect([f[1:] for f in found] == [(40, 50), (120, 30)], f"a mark in each shade expected: {found}")
    found = png_spots.spots(str(shot), (0, 0, 1, 1), "#c32b21", 20)
    expect([f[1:] for f in found] == [(120, 30)], f"one shade alone finds only its mark: {found}")
    # Two discs that touch are one spot.
    write_png(shot, 100, 60, map_with(disc(30, 30, 10, RED), disc(48, 30, 10, RED)))
    found = png_spots.spots(str(shot), (0, 0, 1, 1), "#d93025", 20)
    expect(len(found) == 1, f"touching discs are not one spot: {found}")

if failures:
    for f in failures:
        print("png_spots check failed:", f)
    sys.exit(1)
print("png_spots checks passed")
