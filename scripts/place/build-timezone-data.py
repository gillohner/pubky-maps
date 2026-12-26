#!/usr/bin/env python3
"""Builds bundled worldwide offline timezone boundaries from timezone-boundary-builder.

Outputs into androidApp/src/main/assets/place/timezones.tsv.gz:
  - Z\t<iana_tzid>
  - P\t<west>,<south>,<east>,<north>\t<lon,lat;...>
  - H\t<lon,lat;...>

Zones are ordered smallest-area-first so enclaves (e.g. Vatican, Monaco) match before their
surrounding polygon even when tiny holes simplify away.

Usage:
  python3 scripts/place/build-timezone-data.py [--zip /path/to/timezones.geojson.zip]
"""
from __future__ import annotations

import argparse
import gzip
import io
import json
import pathlib
import tempfile
import urllib.request
import zipfile

TBB_RELEASE = "2026f"
TBB_URL = (
    f"https://github.com/evansiroky/timezone-boundary-builder/releases/download/"
    f"{TBB_RELEASE}/timezones.geojson.zip"
)
SIMPLIFY_TOLERANCE_DEG = 0.02
FINE_TOLERANCE_DEG = 0.002
FINE_AREA_THRESHOLD_DEG2 = 0.1
MIN_RING_AREA_DEG2 = 1e-4
FINE_MIN_RING_AREA_DEG2 = 1e-6


def douglas_peucker(pts: list[list[float]], tol: float) -> list[list[float]]:
    if len(pts) <= 4:
        return pts
    tol2 = tol * tol
    keep = [False] * len(pts)
    keep[0] = True
    keep[-1] = True
    stack = [(0, len(pts) - 1)]
    while stack:
        a, b = stack.pop()
        if b <= a + 1:
            continue
        ax, ay = pts[a]
        bx, by = pts[b]
        dx = bx - ax
        dy = by - ay
        len2 = dx * dx + dy * dy
        best_d2 = -1.0
        best_i = -1
        for i in range(a + 1, b):
            px, py = pts[i]
            if len2 == 0.0:
                d2 = (px - ax) ** 2 + (py - ay) ** 2
            else:
                t = ((px - ax) * dx + (py - ay) * dy) / len2
                if t < 0.0:
                    t = 0.0
                elif t > 1.0:
                    t = 1.0
                cx = ax + t * dx
                cy = ay + t * dy
                d2 = (px - cx) ** 2 + (py - cy) ** 2
            if d2 > best_d2:
                best_d2 = d2
                best_i = i
        if best_d2 > tol2 and best_i != -1:
            keep[best_i] = True
            stack.append((a, best_i))
            stack.append((best_i, b))
    return [pts[i] for i, k in enumerate(keep) if k]


def dedupe_rounded(pts: list[list[float]], decimals: int) -> list[tuple[float, float]]:
    out: list[tuple[float, float]] = []
    for x, y in pts:
        rx = round(x, decimals)
        ry = round(y, decimals)
        if not out or out[-1] != (rx, ry):
            out.append((rx, ry))
    if len(out) > 1 and out[0] == out[-1]:
        out.pop()
    return out


def simplify_ring(
    ring: list[list[float]],
    tol: float,
    decimals: int = 2,
    allow_tiny: bool = False,
) -> tuple[list[tuple[float, float]], float] | None:
    pts = ring[:-1] if len(ring) > 1 and ring[0] == ring[-1] else list(ring)
    if len(pts) < 3:
        return None
    if allow_tiny:
        for dec in (3, 4, 5):
            rounded = dedupe_rounded(pts, dec)
            area = ring_area(rounded) if len(rounded) >= 3 else 0.0
            if len(rounded) >= 3 and area > 0.0:
                return rounded, area
        return None
    simplified = douglas_peucker(pts + [pts[0]], tol)
    if len(simplified) >= 2 and simplified[0] == simplified[-1]:
        simplified = simplified[:-1]
    if len(simplified) < 3:
        return None
    rounded = dedupe_rounded(simplified, decimals)
    if len(rounded) < 3:
        return None
    area = ring_area(rounded)
    if area <= 0.0:
        return None
    return rounded, area


def ring_area(pts: list[tuple[float, float]]) -> float:
    total = 0.0
    n = len(pts)
    for i in range(n):
        x1, y1 = pts[i]
        x2, y2 = pts[(i + 1) % n]
        total += x1 * y2 - x2 * y1
    return abs(total) * 0.5


def format_coord(v: float) -> str:
    s = f"{v:.5f}".rstrip("0").rstrip(".")
    return "0" if s == "-0" else s


def write_gzip_utf8(path: pathlib.Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    buf = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buf, mtime=0) as gz:
        gz.write(content.encode("utf-8"))
    path.write_bytes(buf.getvalue())


def build(zip_path: pathlib.Path, out_path: pathlib.Path) -> None:
    with zipfile.ZipFile(zip_path) as zf:
        geojson_name = next(name for name in zf.namelist() if name.endswith(".json") or name.endswith(".geojson"))
        data = json.loads(zf.read(geojson_name))

    zone_entries: list[tuple[float, str, list[tuple[float, float, float, float, list[tuple[float, float]], list[list[tuple[float, float]]]]]]] = []
    for feat in data["features"]:
        tzid = feat["properties"]["tzid"]
        geom = feat["geometry"]
        polys = [geom["coordinates"]] if geom["type"] == "Polygon" else geom["coordinates"]

        raw_area = sum(ring_area([(p[0], p[1]) for p in poly[0]]) for poly in polys if len(poly[0]) >= 3)
        fine = raw_area < FINE_AREA_THRESHOLD_DEG2
        tol = FINE_TOLERANCE_DEG if fine else SIMPLIFY_TOLERANCE_DEG
        decimals = 4 if raw_area < 0.01 else (3 if fine else 2)
        min_area = FINE_MIN_RING_AREA_DEG2 if fine else MIN_RING_AREA_DEG2

        candidates: list[tuple[float, list[tuple[float, float]], list[list[tuple[float, float]]]]] = []
        tiny_fallback: list[tuple[float, list[tuple[float, float]], list[list[tuple[float, float]]]]] = []
        for poly in polys:
            poly_area = ring_area([(p[0], p[1]) for p in poly[0]]) if len(poly[0]) >= 3 else 0.0
            poly_fine = fine or poly_area < FINE_AREA_THRESHOLD_DEG2
            p_tol = FINE_TOLERANCE_DEG if poly_fine else tol
            p_dec = 4 if poly_area < 0.01 else (3 if poly_fine else decimals)
            res = simplify_ring(poly[0], p_tol, decimals=p_dec, allow_tiny=False)
            if res is None:
                tiny = simplify_ring(poly[0], p_tol, allow_tiny=True)
                if tiny is not None:
                    tiny_fallback.append((tiny[1], tiny[0], []))
                continue
            outer, area = res
            holes: list[list[tuple[float, float]]] = []
            for h in poly[1:]:
                hres = simplify_ring(h, p_tol, decimals=p_dec, allow_tiny=False)
                if hres is not None and hres[1] >= min_area:
                    holes.append(hres[0])
            candidates.append((area, outer, holes))

        kept = [c for c in candidates if c[0] >= min_area]
        if not kept:
            pool = candidates if candidates else tiny_fallback
            if pool:
                kept = [max(pool, key=lambda c: c[0])]
        if not kept:
            raise ValueError(f"Zone {tzid} produced no valid polygons")

        total_area = sum(c[0] for c in kept)
        formatted_polys = []
        for _, outer, holes in kept:
            xs = [p[0] for p in outer]
            ys = [p[1] for p in outer]
            formatted_polys.append((min(xs), min(ys), max(xs), max(ys), outer, holes))
        zone_entries.append((total_area, tzid, formatted_polys))

    zone_entries.sort(key=lambda item: (item[0], item[1]))

    lines: list[str] = []
    total_polys = 0
    for _, tzid, polys in zone_entries:
        lines.append(f"Z\t{tzid}")
        for w, s, e, n, outer, holes in polys:
            total_polys += 1
            bounds = f"{format_coord(w)},{format_coord(s)},{format_coord(e)},{format_coord(n)}"
            outer_str = ";".join(f"{format_coord(x)},{format_coord(y)}" for x, y in outer)
            lines.append(f"P\t{bounds}\t{outer_str}")
            for h in holes:
                lines.append("H\t" + ";".join(f"{format_coord(x)},{format_coord(y)}" for x, y in h))

    write_gzip_utf8(out_path, "\n".join(lines) + "\n")
    print(f"Wrote {len(zone_entries)} zones, {total_polys} polygons to {out_path} ({out_path.stat().st_size} bytes)")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--zip", type=pathlib.Path, help="Path to timezones.geojson.zip")
    parser.add_argument(
        "--out",
        type=pathlib.Path,
        default=pathlib.Path("androidApp/src/main/assets/place/timezones.tsv.gz"),
    )
    args = parser.parse_args()

    if args.zip is not None:
        build(args.zip, args.out)
    else:
        with tempfile.TemporaryDirectory() as tmp:
            zip_path = pathlib.Path(tmp) / "timezones.geojson.zip"
            print(f"Downloading {TBB_URL}...")
            urllib.request.urlretrieve(TBB_URL, zip_path)
            build(zip_path, args.out)


if __name__ == "__main__":
    main()
