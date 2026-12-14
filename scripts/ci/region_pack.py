#!/usr/bin/env python3
"""Cuts one small region pack and puts it, with a map style that draws it, into a folder the
region-pack emulator test pushes to the phone (scripts/ci/emulator-region-pack.sh).

The pack is cut the way the region pipeline cuts every pack, only smaller:

1. The region's polygon comes from Geofabrik's index of extracts (index-v1.json).
2. `versatiles convert --bbox` reads the tiles in the polygon's bounding box out of VersaTiles'
   planet file over HTTP range requests (a few MB for Liechtenstein, never the 66 GB file) and
   writes them as PMTiles with gzip tiles: MapLibre's PMTiles reader takes gzip only, and the
   planet file's tiles are brotli.
3. `pmtiles extract --region` keeps the tiles that touch the polygon. They stay whole, so a tile
   that two neighbouring packs hold is the same in both.

The style is VersaTiles Colorful. It draws from two tile sets, and the pack is one file of each:
`osm-vector` (OpenStreetMap in the Shortbread schema, zoom 0-14) and `landcover-vector` (land cover,
zoom 0-10). The folder gets the style in two variants:

- provider.json: tiles, fonts and sprite at https://region-probe.invalid/, which the debug app
  answers from the folder, the tiles through its own PMTiles reader (RegionPackProbe.kt);
- native.json: the pack's files as `pmtiles://file://` sources and the fonts and sprite as `file://`
  addresses, all read by MapLibre itself.

Fonts: the two Noto Sans weights the style names, without the ranges from U+3000 on (CJK and Hangul
are 86 % of the 79 MB and no label of the test needs them).

Every download is public and needs no key; the tools and the fonts are pinned by SHA-256.

Usage: region_pack.py <work dir> <out dir> [region id, default liechtenstein]
Writes <out dir>/region-probe/ and <out dir>/region-probe.json (the pack's sizes, tiles and bounds).
region-pack-check.py checks the style variants and the polygon handling.
"""
import gzip
import hashlib
import json
import math
import re
import shutil
import subprocess
import sys
import tarfile
import time
import urllib.request
from pathlib import Path

ORIGIN = "https://region-probe.invalid/"
# Where the debug app's files folder is on the phone, for the native variant's file:// addresses.
PHONE_FOLDER = "/data/user/0/to.pubky.maps/files/region-probe"
# A tile set's planet file, and the address a VersaTiles style asks its tiles at.
PLANET = "https://download.versatiles.org/{tileset}/{tileset}.versatiles"
TILES = re.compile(r"https://tiles\.versatiles\.org/tiles/([a-z0-9-]+)/\{z\}/\{x\}/\{y\}")
GEOFABRIK_INDEX = "https://download.geofabrik.de/index-v1.json"
# The same polygons as the region packs' pipeline publishes them (Geofabrik's, unchanged), pinned:
# taken when a runner cannot reach download.geofabrik.de, which happens for hours at a time.
BOUNDARIES = (
    "https://github.com/gillohner/pubky-maps-regions/releases/download/2026-12-13-europe/boundaries-europe.geojson.gz",
    "2dbbe5b8c36a00bf966995278e0087a99c8bb54ed59a72b65e644957055a9565",
)
STYLE = "https://tiles.versatiles.org/assets/styles/colorful/style.json"
SPRITES = "https://tiles.versatiles.org/assets/sprites/"
SPRITE_FILES = ("base.json", "base.png", "base@2x.json", "base@2x.png")
FONTS = ("noto_sans_regular", "noto_sans_bold")
# The first code point of the glyph ranges left out: CJK symbols, kana, ideographs, Hangul.
FIRST_RANGE_LEFT_OUT = 0x3000
FIRST_RANGE_KEPT_AGAIN = 0xD800
AGENT = "pubky-maps-ci (+https://github.com/gillohner/pubky-maps)"

DOWNLOADS = {
    "versatiles": (
        "https://github.com/versatiles-org/versatiles-rs/releases/download/v5.17.1/versatiles-linux-musl-x86_64.tar.gz",
        "0c6187536fa9342057cac564f3c3c3faa572e71e05c92e7b1ac0c792e93127a8",
    ),
    "pmtiles": (
        "https://github.com/protomaps/go-pmtiles/releases/download/v1.31.2/go-pmtiles_1.31.2_Linux_x86_64.tar.gz",
        "3ed7dbf4ec2e6dfe5e25b6f70d1ffc932729f93c86db353bf514dd71010a312f",
    ),
    "fonts": (
        "https://github.com/versatiles-org/versatiles-fonts/releases/download/v3.2.0/noto_sans.tar.gz",
        "738b174c6fd15a5b894eb1482b252740cf637cea384c8d27703cdf917091c382",
    ),
}


def fetch(url: str, to: Path, sha256: str | None = None, tries: int = 4) -> Path:
    """Downloads url to the file, up to `tries` tries; with sha256, a file that differs is refused."""
    for attempt in range(tries):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": AGENT})
            with urllib.request.urlopen(request, timeout=120) as response, to.open("wb") as out:
                shutil.copyfileobj(response, out)
            break
        except OSError as error:
            if attempt == tries - 1:
                sys.exit(f"region_pack: could not download {url}: {error}")
            time.sleep(5 * (attempt + 1))
    if sha256 is not None:
        found = hashlib.sha256(to.read_bytes()).hexdigest()
        if found != sha256:
            sys.exit(f"region_pack: {url} has SHA-256 {found}, expected {sha256}")
    return to


def unpacked(name: str, work: Path) -> Path:
    """The folder with the pinned download's files, each archive in a folder of its own."""
    url, sha256 = DOWNLOADS[name]
    folder = work / name
    if not (folder / ".done").exists():
        shutil.rmtree(folder, ignore_errors=True)
        folder.mkdir(parents=True)
        archive = fetch(url, work / f"{name}.tar.gz", sha256)
        with tarfile.open(archive) as tar:
            tar.extractall(folder, filter="data")
        (folder / ".done").touch()
    return folder


def region_of(index: dict, region: str) -> dict:
    """The GeoJSON feature of a region of Geofabrik's index."""
    for feature in index["features"]:
        if feature["properties"]["id"] == region:
            return {"type": "Feature", "properties": {"id": region, "name": feature["properties"]["name"]}, "geometry": feature["geometry"]}
    sys.exit(f"region_pack: Geofabrik's index has no region {region!r}")


def bbox_of(geometry: dict) -> tuple[float, float, float, float]:
    """West, south, east, north of a Polygon or MultiPolygon."""
    polygons = geometry["coordinates"] if geometry["type"] == "MultiPolygon" else [geometry["coordinates"]]
    points = [point for polygon in polygons for ring in polygon for point in ring]
    lons, lats = [p[0] for p in points], [p[1] for p in points]
    return min(lons), min(lats), max(lons), max(lats)


def tile_of(lon: float, lat: float, zoom: int) -> tuple[int, int]:
    n = 1 << zoom
    x = int((lon + 180.0) / 360.0 * n)
    y = int((1.0 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2.0 * n)
    return min(max(x, 0), n - 1), min(max(y, 0), n - 1)


def tile_centre(zoom: int, x: int, y: int) -> tuple[float, float]:
    """Latitude and longitude of the middle of a tile."""
    n = 1 << zoom
    lon = (x + 0.5) / n * 360.0 - 180.0
    lat = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * (y + 0.5) / n))))
    return lat, lon


def tilesets_of(style: dict) -> dict[str, tuple[str, int]]:
    """Each vector source of a VersaTiles style: its name -> the tile set it draws and its highest zoom."""
    found = {}
    for name, source in style["sources"].items():
        if source.get("type") != "vector":
            continue
        match = TILES.fullmatch(source.get("tiles", [""])[0])
        if match is None:
            raise ValueError(f"the style's source {name} is not a VersaTiles tile set: {source.get('tiles')}")
        found[name] = (match.group(1), int(source["maxzoom"]))
    return found


def pack_name(region: str, tileset: str) -> str:
    return f"{region}-{tileset}"


def probe_style(style: dict, variant: str, region: str) -> dict:
    """The style with its tile sets, fonts and sprite on the phone, read as the variant says."""
    if variant not in ("provider", "native"):
        raise ValueError(variant)
    result = json.loads(json.dumps(style))
    base = ORIGIN if variant == "provider" else f"file://{PHONE_FOLDER}/"
    for name, (tileset, max_zoom) in tilesets_of(style).items():
        source = result["sources"][name]
        kept = {key: source[key] for key in ("type", "attribution") if key in source}
        pack = pack_name(region, tileset)
        if variant == "provider":
            result["sources"][name] = {**kept, "tiles": [f"{ORIGIN}tiles/{pack}/{{z}}/{{x}}/{{y}}"], "minzoom": 0, "maxzoom": max_zoom}
        else:
            result["sources"][name] = {**kept, "url": f"pmtiles://file://{PHONE_FOLDER}/{pack}.pmtiles"}
    result["glyphs"] = f"{base}glyphs/{{fontstack}}/{{range}}.pbf"
    sprite = result.get("sprite")
    if isinstance(sprite, list):
        result["sprite"] = [{**entry, "url": f"{base}sprites/{entry['url'].rstrip('/').rsplit('/', 1)[-1]}"} for entry in sprite]
    elif isinstance(sprite, str):
        result["sprite"] = f"{base}sprites/{sprite.rstrip('/').rsplit('/', 1)[-1]}"
    return result


def fonts_of(style: dict) -> set[str]:
    fonts = set()
    for layer in style["layers"]:
        stack = layer.get("layout", {}).get("text-font")
        if isinstance(stack, list) and all(isinstance(name, str) for name in stack):
            fonts.update(stack)
    return fonts


def keeps_range(file_name: str) -> bool:
    """Whether a glyph file (`<first>-<last>.pbf`) is one the test's folder holds."""
    first = file_name.split("-", 1)[0]
    if not file_name.endswith(".pbf") or not first.isdigit():
        return False
    return not FIRST_RANGE_LEFT_OUT <= int(first) < FIRST_RANGE_KEPT_AGAIN


def run(*command: str) -> str:
    done = subprocess.run(command, capture_output=True, text=True)
    if done.returncode != 0:
        sys.exit(f"region_pack: {' '.join(command)} failed:\n{done.stdout[-2000:]}\n{done.stderr[-2000:]}")
    return done.stdout + done.stderr


def main() -> None:
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    work, out = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
    region = sys.argv[3] if len(sys.argv) > 3 else "liechtenstein"
    work.mkdir(parents=True, exist_ok=True)
    probe = out / "region-probe"
    shutil.rmtree(probe, ignore_errors=True)
    for folder in ("style", "sprites", "glyphs"):
        (probe / folder).mkdir(parents=True)

    versatiles = unpacked("versatiles", work) / "versatiles"
    pmtiles = unpacked("pmtiles", work) / "pmtiles"

    try:
        index = json.loads(fetch(GEOFABRIK_INDEX, work / "index-v1.json", tries=2).read_text(encoding="utf-8"))
    except SystemExit as error:
        print(f"{error}; taking the polygon from the region packs' pinned boundaries file", file=sys.stderr)
        boundaries = fetch(BOUNDARIES[0], work / "boundaries.geojson.gz", BOUNDARIES[1])
        index = json.loads(gzip.decompress(boundaries.read_bytes()))
    feature = region_of(index, region)
    polygon = work / f"{region}.geojson"
    polygon.write_text(json.dumps(feature), encoding="utf-8")
    west, south, east, north = bbox_of(feature["geometry"])

    style = json.loads(fetch(STYLE, work / "style.json").read_text(encoding="utf-8"))
    packs = {}
    started = time.time()
    for tileset, max_zoom in sorted(set(tilesets_of(style).values())):
        box = work / f"{pack_name(region, tileset)}-bbox.pmtiles"
        box.unlink(missing_ok=True)
        run(str(versatiles), "-q", "convert", "--bbox", f"{west},{south},{east},{north}", "--min-zoom", "0",
            "--max-zoom", str(max_zoom), "--compress", "gzip", PLANET.format(tileset=tileset), str(box))
        pack = probe / f"{pack_name(region, tileset)}.pmtiles"
        run(str(pmtiles), "extract", str(box), str(pack), f"--region={polygon}")
        shown = run(str(pmtiles), "show", str(pack))
        facts = {line.split(":", 1)[0].strip(): line.split(":", 1)[1].strip() for line in shown.splitlines() if ":" in line}
        if facts.get("tile compression") != "gzip" or facts.get("internal compression") != "gzip":
            sys.exit(f"region_pack: {pack.name} is not gzip:\n{shown}")
        packs[tileset] = {
            "file": pack.name,
            "bytes": pack.stat().st_size,
            "bbox_cut_bytes": box.stat().st_size,
            "tiles": int(facts.get("addressed tiles count", "0")),
            "max_zoom": max_zoom,
        }
    cut_seconds = round(time.time() - started, 1)

    for variant in ("provider", "native"):
        (probe / "style" / f"{variant}.json").write_text(json.dumps(probe_style(style, variant, region)), encoding="utf-8")
    for name in SPRITE_FILES:
        fetch(SPRITES + name, probe / "sprites" / name)
    fonts = fonts_of(style)
    if not fonts <= set(FONTS):
        sys.exit(f"region_pack: the style names fonts the test has no glyphs for: {sorted(fonts - set(FONTS))}")
    glyphs = unpacked("fonts", work)
    for font in sorted(fonts):
        (probe / "glyphs" / font).mkdir()
        for file in sorted((glyphs / font).iterdir()):
            if keeps_range(file.name):
                shutil.copyfile(file, probe / "glyphs" / font / file.name)

    # A place with streets and houses for the close zooms (Vaduz, Städtle), and for zoom 8 the middle
    # of the one zoom-8 tile the pack has there, so that tile fills the screen's width.
    place = (47.1392, 9.5220) if region == "liechtenstein" else ((south + north) / 2, (west + east) / 2)
    report = {
        "region": region,
        "name": feature["properties"]["name"],
        "bbox": [west, south, east, north],
        "packs": packs,
        "cut_seconds": cut_seconds,
        "probe_bytes": sum(f.stat().st_size for f in probe.rglob("*") if f.is_file()),
        "place": {"lat": place[0], "lon": place[1]},
        "zoom8_centre": dict(zip(("lat", "lon"), tile_centre(8, *tile_of(place[1], place[0], 8)))),
    }
    (out / "region-probe.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    for tileset, facts in packs.items():
        print(f"region_pack: {region} {tileset}: {facts['tiles']} tiles to zoom {facts['max_zoom']}, {facts['bytes']} bytes "
              f"(bounding box cut {facts['bbox_cut_bytes']})")
    print(f"region_pack: cut in {cut_seconds} s; folder {report['probe_bytes']} bytes")


if __name__ == "__main__":
    main()
