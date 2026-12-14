#!/usr/bin/env python3
"""Writes the map style the app draws downloaded regions with (androidApp/src/main/assets/regions/).

The regions' tiles are OpenMapTiles (Planetiler builds of each region's OpenStreetMap extract), the
schema of OpenFreeMap, the app's first online style. So the regions are drawn with OpenFreeMap's
Liberty (light) and Dark styles, their sprite and the Noto Sans glyphs they name, fetched here and
pinned by SHA-256, and rewritten so that every source, the sprite and the glyphs are files on the
phone (https://regions.pubky-maps.invalid/, which the app answers itself and which never resolves):

- `openmaptiles`: the downloaded regions' tiles, zoom 0 to 14, `volatile` (MapLibre keeps none of
  them in its map cache, so a replaced pack is never hidden by the old one's tiles);
- `world`: the world pack, Shortbread schema, zoom 0 to 6, drawn under the regions with a few layers
  of its own (ocean, water, boundaries, capitals and cities);
- the raster relief (`ne2_shaded`) and its layer are left out: they are online only.

Glyphs: only the ranges of the scripts of Europe's names (Latin, Greek, Cyrillic, Armenian, Hebrew,
Arabic letters, Georgian, punctuation and symbols); Chinese, Japanese, Korean and Arabic
presentation forms are left out (the app answers a range it has not as empty).

Usage: regions_style.py <output folder>   (network; checks every file against PINS)
       regions_style.py --check <folder>  (no network; checks the folder against the pins of what it wrote)
"""

import hashlib
import json
import sys
import urllib.parse
import urllib.request
from pathlib import Path

ORIGIN = "https://regions.pubky-maps.invalid/"
OFM = "https://tiles.openfreemap.org"
STYLES = {"liberty": f"{OFM}/styles/liberty", "dark": f"{OFM}/styles/dark"}
SPRITE = f"{OFM}/sprites/ofm_f384/ofm"
FONTS = ["Noto Sans Regular", "Noto Sans Bold", "Noto Sans Italic"]
# The 256-codepoint glyph ranges kept, by their first codepoint / 256.
RANGES = list(range(0, 8)) + [0x10, 0x1C, 0x1D, 0x1E, 0x1F, 0x20, 0x21, 0x22, 0x25, 0x26, 0x2C, 0x2D, 0xA6, 0xA7, 0xFF]

# SHA-256 of every fetched file, so the bundled style changes only with this file.
PINS = {
    "styles/liberty": "408245464e76791801a64393c403433d09e8110eb9516040f8dc2b62584eee2a",
    "styles/dark": "c90dbfd0e428f7ea40740c29e789167c24f79e91327761960e08c44ca8f7795e",
    "sprites/ofm.json": "73e75e58d8c7bb62cc25d9d150660500552f4d04f6eac5efa4e236076773c356",
    "sprites/ofm.png": "8996a519d218dc5f98015267709dae272a77bb74ef0ecc5a0992dcf276c1be4c",
    "sprites/ofm@2x.json": "82a4aaeed2c5ce6e98553915754dbe394ee66fd9a2aacc4318d25cdd74e8730b",
    "sprites/ofm@2x.png": "3793faf7dc47960636e4b6b1039978fa6925e6c90a7cb49ef23b37e153635c9b",
}
# The glyph files' pins are in fonts.sha256 beside this script (one "<sha256>  <font>/<range>.pbf" a line).
FONT_PINS = Path(__file__).with_name("fonts.sha256")

# The world pack's own layers, under the regions' layers (light, dark).
WORLD_COLOURS = {
    "liberty": {"water": "rgb(158,189,255)", "boundary": "hsl(248,1%,41%)", "text": "#333", "halo": "#fff"},
    "dark": {"water": "rgb(27,27,29)", "boundary": "hsl(0,0%,30%)", "text": "hsl(0,0%,65%)", "halo": "rgb(12,12,12)"},
}


def fetch(url: str) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": "PubkyMaps-build (style for offline regions)"})
    with urllib.request.urlopen(request, timeout=60) as answer:
        return answer.read()


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def pinned(name: str, url: str, pins: dict) -> bytes:
    data = fetch(url)
    if sha256(data) != pins[name]:
        sys.exit(f"regions_style: {url} changed (sha256 {sha256(data)}, pinned {pins[name]}); look at it and pin it again")
    return data


def world_layers(colours: dict) -> list:
    # No maxzoom: beyond zoom 6 the world's tiles are drawn larger, so the sea and the borders stay
    # around the regions at every zoom (the regions' own layers draw over them).
    source = {"source": "world"}
    return [
        {"id": "world-ocean", "type": "fill", "source-layer": "ocean", "paint": {"fill-color": colours["water"]}, **source},
        {"id": "world-water", "type": "fill", "source-layer": "water_polygons", "paint": {"fill-color": colours["water"]}, **source},
        {
            "id": "world-boundaries",
            "type": "line",
            "source-layer": "boundaries",
            "filter": ["all", ["<=", ["get", "admin_level"], 2], ["!=", ["get", "maritime"], True]],
            "paint": {"line-color": colours["boundary"], "line-width": ["interpolate", ["linear"], ["zoom"], 2, 0.6, 6, 1.2]},
            **source,
        },
    ]


def world_labels(colours: dict) -> list:
    return [
        {
            "id": "world-places",
            "type": "symbol",
            "source": "world",
            "source-layer": "place_labels",
            "maxzoom": 7,
            "filter": ["match", ["get", "kind"], ["capital", "state_capital", "city"], True, False],
            "layout": {
                "text-field": ["coalesce", ["get", "name_en"], ["get", "name"]],
                "text-font": ["Noto Sans Regular"],
                "text-size": ["interpolate", ["linear"], ["zoom"], 4, 10, 7, 13],
            },
            "paint": {"text-color": colours["text"], "text-halo-color": colours["halo"], "text-halo-width": 1.2},
        }
    ]


def rewrite(style: dict, name: str) -> dict:
    tiles = style["sources"]["openmaptiles"]
    style["sources"] = {
        "openmaptiles": {
            "type": "vector",
            "tiles": [ORIGIN + "tiles/{z}/{x}/{y}"],
            "minzoom": 0,
            "maxzoom": 14,
            "volatile": True,
            "attribution": tiles.get("attribution", ""),
        },
        "world": {"type": "vector", "tiles": [ORIGIN + "world/{z}/{x}/{y}"], "minzoom": 0, "maxzoom": 6, "volatile": True},
    }
    style["sprite"] = ORIGIN + "sprites/ofm"
    style["glyphs"] = ORIGIN + "fonts/{fontstack}/{range}.pbf"
    layers = [layer for layer in style["layers"] if layer.get("source") in (None, "openmaptiles")]
    colours = WORLD_COLOURS[name]
    # The world's areas and lines right above the background, its labels under the regions' first label.
    first_symbol = next(i for i, layer in enumerate(layers) if layer["type"] == "symbol")
    layers = layers[:1] + world_layers(colours) + layers[1:first_symbol] + world_labels(colours) + layers[first_symbol:]
    style["layers"] = layers
    style["name"] = f"Pubky Maps regions ({name})"
    style.setdefault("metadata", {})
    if isinstance(style["metadata"], dict):
        style["metadata"]["pubkymaps:regions"] = True
    return style


def font_pins() -> dict:
    pins = {}
    for line in FONT_PINS.read_text().splitlines():
        if line.strip():
            digest, name = line.split("  ", 1)
            pins[name] = digest
    return pins


def write(out: Path) -> None:
    out.mkdir(parents=True, exist_ok=True)
    for name, url in STYLES.items():
        style = rewrite(json.loads(pinned(f"styles/{name}", url, PINS)), name)
        (out / "style").mkdir(exist_ok=True)
        (out / "style" / f"{name}.json").write_text(json.dumps(style, separators=(",", ":"), ensure_ascii=False))
    (out / "sprites").mkdir(exist_ok=True)
    for suffix in ("ofm.json", "ofm.png", "ofm@2x.json", "ofm@2x.png"):
        (out / "sprites" / suffix).write_bytes(pinned(f"sprites/{suffix}", f"{OFM}/sprites/ofm_f384/{suffix}", PINS))
    pins = font_pins()
    for font in FONTS:
        (out / "fonts" / font).mkdir(parents=True, exist_ok=True)
        for r in RANGES:
            file = f"{r * 256}-{r * 256 + 255}.pbf"
            url = f"{OFM}/fonts/{urllib.parse.quote(font)}/{file}"
            (out / "fonts" / font / file).write_bytes(pinned(f"{font}/{file}", url, pins))
    check(out)


def check(out: Path) -> None:
    """The folder holds exactly the files this script writes, the fetched ones as pinned."""
    pins = font_pins()
    expected = {f"style/{n}.json" for n in STYLES} | {f"sprites/{s}" for s in ("ofm.json", "ofm.png", "ofm@2x.json", "ofm@2x.png")}
    expected |= {f"fonts/{font}/{r * 256}-{r * 256 + 255}.pbf" for font in FONTS for r in RANGES}
    found = {str(p.relative_to(out)) for p in out.rglob("*") if p.is_file()}
    if found != expected:
        sys.exit(f"regions_style: unexpected files {sorted(found - expected)[:5]}, missing {sorted(expected - found)[:5]}")
    for name in found:
        data = (out / name).read_bytes()
        if name.startswith("sprites/") and sha256(data) != PINS[name]:
            sys.exit(f"regions_style: {name} is not the pinned file")
        if name.startswith("fonts/") and sha256(data) != pins[name.removeprefix("fonts/")]:
            sys.exit(f"regions_style: {name} is not the pinned file")
    for name in STYLES:
        style = json.loads((out / "style" / f"{name}.json").read_text())
        urls = json.dumps(style["sources"]) + style["sprite"] + style["glyphs"]
        if "openfreemap" in urls or any(not t.startswith(ORIGIN) for s in style["sources"].values() for t in s["tiles"]):
            sys.exit(f"regions_style: style/{name}.json names a server")
    print(f"regions_style: {len(found)} files ok")


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--check":
        check(Path(sys.argv[2]))
    elif len(sys.argv) == 2:
        write(Path(sys.argv[1]))
    else:
        sys.exit(__doc__)
