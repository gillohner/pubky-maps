#!/usr/bin/env python3
"""Checks the parts of the region-pack emulator test that need no network or phone:

- scripts/ci/region_pack.py: a VersaTiles style's two tile sets become the pack's two files in both
  variants of the test's style (the app's address for the provider variant, pmtiles://file:// and
  file:// for the native one), other sources and the layers stay, and a source that is no VersaTiles
  tile set is refused; a region's polygon and box come from Geofabrik's polygons; the glyph ranges from
  U+3000 to U+D7FF are left out; the middle of a zoom 8 tile is found.
- scripts/ci/png_same.py: two screenshots that differ in a quarter of the region agree on three
  quarters of it, a small difference in colour counts as the same, and sizes that differ fail.

CI: android.yml, build job.

Usage: region-pack-check.py
"""
import importlib.util
import struct
import sys
import tempfile
import zlib
from pathlib import Path


def load(name):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(f"{name}.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


region_pack = load("region_pack")
png_same = load("png_same")
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


STYLE = {
    "version": 8,
    "sources": {
        "versatiles-shortbread": {
            "type": "vector",
            "tiles": ["https://tiles.versatiles.org/tiles/osm-vector/{z}/{x}/{y}"],
            "minzoom": 0,
            "maxzoom": 14,
            "bounds": [-180, -90, 180, 90],
            "attribution": "OSM",
            "vector_layers": [{"id": "streets"}],
        },
        "versatiles-landcover": {
            "type": "vector",
            "tiles": ["https://tiles.versatiles.org/tiles/landcover-vector/{z}/{x}/{y}"],
            "minzoom": 0,
            "maxzoom": 10,
            "attribution": "OSM, ESA",
        },
        "hillshade": {"type": "raster", "tiles": ["https://example.org/{z}/{x}/{y}.png"]},
    },
    "glyphs": "https://tiles.versatiles.org/assets/glyphs/{fontstack}/{range}.pbf",
    "sprite": [{"id": "base", "url": "https://tiles.versatiles.org/assets/sprites/base"}],
    "layers": [
        {"id": "background", "type": "background"},
        {"id": "street", "type": "line", "source": "versatiles-shortbread", "source-layer": "streets"},
        {"id": "label", "type": "symbol", "source": "versatiles-shortbread", "source-layer": "place_labels",
         "layout": {"text-font": ["noto_sans_regular"]}},
        {"id": "label-bold", "type": "symbol", "source": "versatiles-shortbread", "source-layer": "place_labels",
         "layout": {"text-font": ["noto_sans_bold"]}},
    ],
}

expect(region_pack.tilesets_of(STYLE) == {"versatiles-shortbread": ("osm-vector", 14), "versatiles-landcover": ("landcover-vector", 10)},
       f"the style's tile sets: {region_pack.tilesets_of(STYLE)}")
expect(region_pack.fonts_of(STYLE) == {"noto_sans_regular", "noto_sans_bold"}, "the style's fonts")

provider = region_pack.probe_style(STYLE, "provider", "liechtenstein")
expect(provider["sources"]["versatiles-shortbread"] == {
    "type": "vector", "attribution": "OSM", "minzoom": 0, "maxzoom": 14,
    "tiles": ["https://region-probe.invalid/tiles/liechtenstein-osm-vector/{z}/{x}/{y}"]}, "provider: the OSM tiles' source")
expect(provider["sources"]["versatiles-landcover"]["tiles"] == ["https://region-probe.invalid/tiles/liechtenstein-landcover-vector/{z}/{x}/{y}"]
       and provider["sources"]["versatiles-landcover"]["maxzoom"] == 10, "provider: the land cover's source")
expect(provider["glyphs"] == "https://region-probe.invalid/glyphs/{fontstack}/{range}.pbf", "provider: the fonts")
expect(provider["sprite"] == [{"id": "base", "url": "https://region-probe.invalid/sprites/base"}], "provider: the sprite")

native = region_pack.probe_style(STYLE, "native", "liechtenstein")
folder = "/data/user/0/to.pubky.maps/files/region-probe"
expect(native["sources"]["versatiles-shortbread"] == {
    "type": "vector", "attribution": "OSM", "url": f"pmtiles://file://{folder}/liechtenstein-osm-vector.pmtiles"}, "native: the OSM tiles' source")
expect(native["sources"]["versatiles-landcover"]["url"] == f"pmtiles://file://{folder}/liechtenstein-landcover-vector.pmtiles",
       "native: the land cover's source")
expect(native["glyphs"] == f"file://{folder}/glyphs/{{fontstack}}/{{range}}.pbf", "native: the fonts")
expect(native["sprite"] == [{"id": "base", "url": f"file://{folder}/sprites/base"}], "native: the sprite")
for variant in (provider, native):
    expect(variant["layers"] == STYLE["layers"] and variant["sources"]["hillshade"] == STYLE["sources"]["hillshade"],
           "the layers and the other sources stay as they are")
expect(STYLE["glyphs"].startswith("https://tiles.versatiles.org/"), "the style given is not changed")
expect(region_pack.probe_style({**STYLE, "sprite": "https://tiles.versatiles.org/assets/sprites/base"}, "native", "x")["sprite"]
       == f"file://{folder}/sprites/base", "a sprite given as one address")

other = {**STYLE, "sources": {"own": {"type": "vector", "tiles": ["https://tiles.example.org/{z}/{x}/{y}.pbf"], "maxzoom": 14}}}
try:
    region_pack.probe_style(other, "provider", "liechtenstein")
    expect(False, "a source that is no VersaTiles tile set is refused")
except ValueError:
    pass

INDEX = {"features": [
    {"properties": {"id": "liechtenstein", "name": "Liechtenstein", "parent": "europe"},
     "geometry": {"type": "MultiPolygon", "coordinates": [[[[9.47, 47.05], [9.64, 47.05], [9.64, 47.27], [9.47, 47.27], [9.47, 47.05]]]]}},
    {"properties": {"id": "square", "name": "Square"},
     "geometry": {"type": "Polygon", "coordinates": [[[1.0, 2.0], [3.0, 2.0], [3.0, 5.0], [1.0, 2.0]]]}},
]}
feature = region_pack.region_of(INDEX, "liechtenstein")
expect(feature["type"] == "Feature" and feature["properties"] == {"id": "liechtenstein", "name": "Liechtenstein"}, "the region's feature")
expect(region_pack.bbox_of(feature["geometry"]) == (9.47, 47.05, 9.64, 47.27), "the box of a MultiPolygon")
expect(region_pack.bbox_of(region_pack.region_of(INDEX, "square")["geometry"]) == (1.0, 2.0, 3.0, 5.0), "the box of a Polygon")
try:
    region_pack.region_of(INDEX, "atlantis")
    expect(False, "a region the index does not have ends the script")
except SystemExit:
    pass

for name, kept in (("0-255.pbf", True), ("1024-1279.pbf", True), ("12032-12287.pbf", True), ("12288-12543.pbf", False),
                   ("44032-44287.pbf", False), ("55040-55295.pbf", False), ("55296-55551.pbf", True), ("65280-65535.pbf", True),
                   ("font.json", False), ("0-255.txt", False)):
    expect(region_pack.keeps_range(name) == kept, f"glyph file {name}: kept must be {kept}")

# Vaduz lies in the zoom 8 tile 134/89 and in the zoom 14 tile 8625/5753.
expect(region_pack.tile_of(9.522, 47.1392, 8) == (134, 89), f"Vaduz' zoom 8 tile: {region_pack.tile_of(9.522, 47.1392, 8)}")
expect(region_pack.tile_of(9.5215, 47.141, 14) == (8625, 5753), "Vaduz' zoom 14 tile")
lat, lon = region_pack.tile_centre(8, 134, 89)
expect(abs(lon - 9.140625) < 1e-9 and 47.5 < lat < 47.53, f"the middle of the zoom 8 tile: {lat}, {lon}")
expect(region_pack.tile_of(lon, lat, 8) == (134, 89), "the middle of a tile lies in it")
expect(region_pack.tile_of(180.0, -89.9, 3) == (7, 7) and region_pack.tile_of(-180.0, 89.9, 3) == (0, 0), "the world's corners stay in the grid")


def write_png(path, width, height, pixel):
    raw = b"".join(b"\x00" + b"".join(bytes(pixel(x, y)) for x in range(width)) for y in range(height))

    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body) & 0xFFFFFFFF)

    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
                     + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


with tempfile.TemporaryDirectory() as tmp:
    folder = Path(tmp)
    grey, red = (200, 200, 200), (230, 40, 40)
    write_png(folder / "a.png", 80, 80, lambda x, y: grey)
    write_png(folder / "same.png", 80, 80, lambda x, y: (208, 195, 200))
    write_png(folder / "quarter.png", 80, 80, lambda x, y: red if x < 40 and y < 40 else grey)
    write_png(folder / "edge.png", 80, 80, lambda x, y: red if x < 8 else grey)
    write_png(folder / "small.png", 40, 80, lambda x, y: grey)
    whole = [0.0, 0.0, 1.0, 1.0]
    expect(png_same.same(folder / "a.png", folder / "a.png", whole) == 1.0, "a file agrees with itself")
    expect(png_same.same(folder / "a.png", folder / "same.png", whole) == 1.0, "8 off in a channel is the same")
    expect(png_same.same(folder / "a.png", folder / "quarter.png", whole) == 0.75, "a quarter that differs")
    expect(png_same.same(folder / "a.png", folder / "quarter.png", [0.5, 0.0, 1.0, 1.0]) == 1.0, "the region leaves the quarter out")
    expect(png_same.same(folder / "a.png", folder / "edge.png", [0.1, 0.2, 0.9, 0.8]) == 1.0, "outside the region nothing counts")
    try:
        png_same.same(folder / "a.png", folder / "small.png", whole)
        expect(False, "two sizes fail")
    except ValueError:
        pass

if failures:
    sys.exit("region-pack-check: " + "; ".join(failures))
print("region-pack-check: ok")
