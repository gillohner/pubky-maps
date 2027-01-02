#!/usr/bin/env python3
"""Builds bundled Swiss canton polygons from swisstopo swissBOUNDARIES3D.

Outputs into androidApp/src/main/assets/place/ch-cantons.tsv.gz:
  - C\t<canton_code>
  - P\t<west>,<south>,<east>,<north>\t<lon,lat;...>
  - H\t<lon,lat;...>

Polygons are ordered smallest-area-first so enclaves and exclaves (such as Basel-Stadt,
Engelberg, and Büsingen's surroundings) match before surrounding cantons.

Usage:
  python3 scripts/place/build-swiss-cantons.py [--out androidApp/src/main/assets/place/ch-cantons.tsv.gz]
"""
from __future__ import annotations

import argparse
import gzip
import io
import json
import pathlib
import urllib.request

FEATURE_URL = (
    "https://api3.geo.admin.ch/rest/services/ech/MapServer/"
    "ch.swisstopo.swissboundaries3d-kanton-flaeche.fill/{fid}?geometryFormat=geojson&sr=4326"
)
CANTON_COUNT = 26
SIMPLIFY_TOLERANCE_DEG = 0.003
FINE_TOLERANCE_DEG = 0.001
FINE_AREA_THRESHOLD_DEG2 = 0.05
MIN_RING_AREA_DEG2 = 1e-6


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
        ax, ay = pts[a][:2]
        bx, by = pts[b][:2]
        dx = bx - ax
        dy = by - ay
        len2 = dx * dx + dy * dy
        best_d2 = -1.0
        best_i = -1
        for i in range(a + 1, b):
            px, py = pts[i][:2]
            if len2 == 0.0:
                d2 = (px - ax) ** 2 + (py - ay) ** 2
            else:
                t = ((px - ax) * dx + (py - ay) * dy) / len2
                t = max(0.0, min(1.0, t))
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


def ring_area(pts: list[tuple[float, float]]) -> float:
    total = 0.0
    n = len(pts)
    for i in range(n):
        x1, y1 = pts[i]
        x2, y2 = pts[(i + 1) % n]
        total += x1 * y2 - x2 * y1
    return abs(total) * 0.5


def dedupe_rounded(pts: list[list[float]], decimals: int) -> list[tuple[float, float]]:
    out: list[tuple[float, float]] = []
    for p in pts:
        rx = round(p[0], decimals)
        ry = round(p[1], decimals)
        if not out or out[-1] != (rx, ry):
            out.append((rx, ry))
    if len(out) > 1 and out[0] == out[-1]:
        out.pop()
    return out


def simplify_ring(
    ring: list[list[float]],
    tol: float,
    decimals: int = 3,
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


def format_coord(v: float) -> str:
    s = f"{v:.5f}".rstrip("0").rstrip(".")
    return "0" if s == "-0" else s


def write_gzip_utf8(path: pathlib.Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    buf = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buf, mtime=0) as gz:
        gz.write(content.encode("utf-8"))
    path.write_bytes(buf.getvalue())


def fetch_canton(fid: int) -> dict:
    url = FEATURE_URL.format(fid=fid)
    req = urllib.request.Request(url, headers={"User-Agent": "PubkyMaps-Builder/1.0"})
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read())["feature"]


def build_from_features(features: list[dict], out_path: pathlib.Path) -> None:
    entries: list[tuple[float, str, float, float, float, float, list[tuple[float, float]], list[list[tuple[float, float]]]]] = []
    codes: set[str] = set()
    for feat in features:
        ak = str(feat["properties"]["ak"]).strip().upper()
        if len(ak) != 2:
            raise ValueError(f"Unexpected canton code: {ak!r}")
        codes.add(ak)
        geom = feat["geometry"]
        polys = [geom["coordinates"]] if geom["type"] == "Polygon" else geom["coordinates"]
        for poly in polys:
            raw_area = ring_area([(p[0], p[1]) for p in poly[0]]) if len(poly[0]) >= 3 else 0.0
            fine = raw_area < FINE_AREA_THRESHOLD_DEG2
            tol = FINE_TOLERANCE_DEG if fine else SIMPLIFY_TOLERANCE_DEG
            dec = 4 if raw_area < 0.005 else 3
            res = simplify_ring(poly[0], tol, decimals=dec, allow_tiny=False)
            if res is None:
                res = simplify_ring(poly[0], tol, allow_tiny=True)
            if res is None or res[1] < MIN_RING_AREA_DEG2:
                continue
            outer, area = res
            holes: list[list[tuple[float, float]]] = []
            for h in poly[1:]:
                h_raw_area = ring_area([(p[0], p[1]) for p in h]) if len(h) >= 3 else 0.0
                h_tol = FINE_TOLERANCE_DEG if h_raw_area < FINE_AREA_THRESHOLD_DEG2 else tol
                h_dec = 4 if h_raw_area < 0.005 else 3
                hres = simplify_ring(h, h_tol, decimals=h_dec, allow_tiny=False)
                if hres is None:
                    hres = simplify_ring(h, h_tol, allow_tiny=True)
                if hres is not None and hres[1] >= MIN_RING_AREA_DEG2:
                    holes.append(hres[0])
            xs = [p[0] for p in outer]
            ys = [p[1] for p in outer]
            entries.append((area, ak, min(xs), min(ys), max(xs), max(ys), outer, holes))

    if len(codes) != CANTON_COUNT:
        raise ValueError(f"Expected {CANTON_COUNT} cantons, got {len(codes)}: {sorted(codes)}")

    entries.sort(key=lambda item: (item[0], item[1]))
    lines: list[str] = []
    for _, ak, w, s, e, n, outer, holes in entries:
        lines.append(f"C\t{ak}")
        bounds = f"{format_coord(w)},{format_coord(s)},{format_coord(e)},{format_coord(n)}"
        outer_str = ";".join(f"{format_coord(x)},{format_coord(y)}" for x, y in outer)
        lines.append(f"P\t{bounds}\t{outer_str}")
        for h in holes:
            lines.append("H\t" + ";".join(f"{format_coord(x)},{format_coord(y)}" for x, y in h))

    write_gzip_utf8(out_path, "\n".join(lines) + "\n")
    print(f"Wrote {len(codes)} cantons, {len(entries)} polygons to {out_path} ({out_path.stat().st_size} bytes)")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--out",
        type=pathlib.Path,
        default=pathlib.Path("androidApp/src/main/assets/place/ch-cantons.tsv.gz"),
    )
    args = parser.parse_args()
    features = [fetch_canton(fid) for fid in range(1, CANTON_COUNT + 1)]
    build_from_features(features, args.out)


if __name__ == "__main__":
    main()
