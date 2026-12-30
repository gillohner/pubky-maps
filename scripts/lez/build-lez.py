#!/usr/bin/env python3
"""Builds the compact offline low emission zone and urban-toll dataset (`lez.tsv.gz`).

Official sources come first for rules (and official geometries where provided):
  1. Germany UBA (`https://gis.uba.de/website/umweltzonen/index.php`) active/repealed status and
     diesel/petrol passage bans (`München`, `Stuttgart`, `Darmstadt` street sections), matched onto
     OpenStreetMap polygons.
  2. France `Base nationale consolidée des Zones à Faibles Émissions` (`aires.geojson` +
     `zfe_ids.csv`, ODbL) via data.gouv.fr, with OpenStreetMap filling uncovered areas (Grand Paris).
  3. Netherlands NDW (`https://opendata.ndw.nu/emissiezones.xml.gz`, CC0 1.0) active `m`/`m1`
     milieuzones and `n1` zero-emission van zones, with OpenStreetMap filling uncovered areas.
  4. OpenStreetMap (`boundary=low_emission_zone` and `type=toll` via Overpass, ODbL) worldwide.

Outputs `androidApp/src/main/assets/routing/lez.tsv.gz`:
  #\t<checked_date>
  Z\t<id>\t<country>\t<name>\t<kind>\t<flags>\t<diesel_min>\t<petrol_min>\t<other_min>\t<sticker>\t<weight_min_t>\t<charge>\t<hours>\t<valid_from>\t<valid_to>\t<source>\t<checked_date>\t<url>\t<rule_note>\t<exemptions>
  P\t<west>,<south>,<east>,<north>\t<lon,lat;...>
  H\t<lon,lat;...>

Fails loudly (non-zero exit) if any official source changes shape or drops expected anchor zones.
"""
from __future__ import annotations

import argparse
import csv
import datetime as dt
import gzip
import html
import io
import json
import math
import pathlib
import re
import sys
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field

USER_AGENT = "PubkyMaps-Build/1.0 (+https://github.com/gillohner/pubky-maps)"
UBA_URL = "https://gis.uba.de/website/umweltzonen/index.php"
FR_DATASET_API_URL = (
    "https://www.data.gouv.fr/api/1/datasets/"
    "base-nationale-consolidee-des-zones-a-faibles-emissions/"
)
FR_ZFE_IDS_URL = (
    "https://raw.githubusercontent.com/etalab/transport-site/master/"
    "apps/transport/priv/zfe_ids.csv"
)
NDW_URL = "https://opendata.ndw.nu/emissiezones.xml.gz"
OVERPASS_URLS = (
    "https://overpass-api.de/api/interpreter",
    "https://overpass.private.coffee/api/interpreter",
)

OVERPASS_LEZ_QUERY = """[out:json][timeout:90];
(
  way["boundary"="low_emission_zone"];
  relation["boundary"="low_emission_zone"];
  relation["type"="toll"];
);
out geom;"""

OVERPASS_DARMSTADT_QUERY = """[out:json][timeout:30];
way["highway"]["motorcar:conditional"~"emissions"](49.855,8.635,49.885,8.675);
out geom;"""

SIMPLIFY_TOLERANCE_DEG = 0.0005
FINE_TOLERANCE_DEG = 0.0001
FINE_AREA_THRESHOLD_DEG2 = 0.002
MIN_RING_AREA_DEG2 = 1e-8
STREET_BUFFER_DEG = 0.00018

MAX_PAYLOAD_BYTES = 64 * 1024 * 1024

FR_SIREN_FALLBACK_NAMES: dict[str, str] = {
    "1": "ZFE Grand Annecy",
    "2": "ZFE Grand Annecy",
    "3": "ZFE Grand Annecy",
    "4": "ZFE Grand Annecy",
    "200040715": "ZFE Grenoble-Alpes Métropole",
    "2000234140": "ZFE Métropole Rouen Normandie",
}

NDW_NS = {
    "cz": "http://datex2.eu/schema/3/controlledZone",
    "com": "http://datex2.eu/schema/3/common",
    "tro": "http://datex2.eu/schema/3/trafficRegulation",
    "loc": "http://datex2.eu/schema/3/locationReferencing",
    "comx": "http://datex2.eu/schema/3/commonExtension",
}


@dataclass
class RingPolygon:
    west: float
    south: float
    east: float
    north: float
    outer: list[tuple[float, float]]
    holes: list[list[tuple[float, float]]] = field(default_factory=list)


@dataclass
class ZoneRecord:
    zone_id: str
    country: str
    name: str
    kind: str  # "lez" or "toll"
    flags: set[str]  # "unknown", "van_only", "zero_emission", "charge_non_compliant", "permit_non_compliant"
    diesel_min_euro: int | None
    petrol_min_euro: int | None
    other_min_euro: int | None
    sticker: str  # "", "de_green", "crit_air:0".."crit_air:5", "crit_air:vp=...,vul=...,pl=..."
    weight_min_tonnes: float | None
    charge: str
    hours: str
    valid_from: str
    valid_to: str
    source: str
    checked_date: str
    url: str
    rule_note: str
    polygons: list[RingPolygon]
    exemptions: list[tuple[int, str, str]] = field(default_factory=list)


def http_get(url: str, data: bytes | None = None, timeout: int = 60) -> bytes:
    req = urllib.request.Request(url, data=data, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read(MAX_PAYLOAD_BYTES + 1)
    if len(raw) > MAX_PAYLOAD_BYTES:
        raise RuntimeError(f"Payload from {url} exceeded {MAX_PAYLOAD_BYTES} bytes")
    return raw


def clean_tsv(text: str | None) -> str:
    if not text:
        return ""
    return re.sub(r"[\t\r\n]+", " ", text).strip()


def clean_http_url(text: str | None) -> str:
    if not text:
        return ""
    for part in str(text).split(";"):
        cand = clean_tsv(part)
        if not cand or any(ch.isspace() for ch in cand):
            continue
        parsed = urllib.parse.urlparse(cand)
        if parsed.scheme in ("http", "https") and parsed.netloc and "@" not in parsed.netloc:
            return cand
    return ""


def fold_name(text: str) -> str:
    s = text.lower().strip()
    for src, dst in (
        ("ä", "ae"),
        ("ö", "oe"),
        ("ü", "ue"),
        ("ß", "ss"),
        ("é", "e"),
        ("è", "e"),
        ("ê", "e"),
        ("à", "a"),
        ("ç", "c"),
        ("ô", "o"),
        ("î", "i"),
    ):
        s = s.replace(src, dst)
    return re.sub(r"[^a-z0-9]+", " ", s).strip()


def ring_area(pts: list[tuple[float, float]]) -> float:
    total = 0.0
    n = len(pts)
    for i in range(n):
        x1, y1 = pts[i]
        x2, y2 = pts[(i + 1) % n]
        total += x1 * y2 - x2 * y1
    return abs(total) * 0.5


def ring_area_km2(pts: list[tuple[float, float]]) -> float:
    if len(pts) < 3:
        return 0.0
    lat0 = sum(y for _, y in pts) / len(pts)
    kx = 111.32 * max(0.1, math.cos(math.radians(lat0)))
    ky = 110.57
    total = 0.0
    n = len(pts)
    for i in range(n):
        x1, y1 = pts[i][0] * kx, pts[i][1] * ky
        x2, y2 = pts[(i + 1) % n][0] * kx, pts[(i + 1) % n][1] * ky
        total += x1 * y2 - x2 * y1
    return abs(total) * 0.5


def polygon_area_km2(polys: list[RingPolygon]) -> float:
    total = 0.0
    for p in polys:
        total += ring_area_km2(p.outer)
        for h in p.holes:
            total -= ring_area_km2(h)
    return max(0.0, total)


def douglas_peucker(pts: list[tuple[float, float]], tol: float) -> list[tuple[float, float]]:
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
                t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / len2))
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


def simplify_ring(
    raw_pts: list[tuple[float, float]],
    tol: float = SIMPLIFY_TOLERANCE_DEG,
) -> list[tuple[float, float]] | None:
    if len(raw_pts) < 3:
        return None
    pts = raw_pts[:-1] if len(raw_pts) > 1 and raw_pts[0] == raw_pts[-1] else list(raw_pts)
    if len(pts) < 3:
        return None
    xs = [p[0] for p in pts]
    ys = [p[1] for p in pts]
    bbox_area = (max(xs) - min(xs)) * (max(ys) - min(ys))
    eff_tol = FINE_TOLERANCE_DEG if bbox_area < FINE_AREA_THRESHOLD_DEG2 else tol
    decimals = 5 if bbox_area < FINE_AREA_THRESHOLD_DEG2 else 4
    simplified = douglas_peucker(pts + [pts[0]], eff_tol)
    if len(simplified) >= 2 and simplified[0] == simplified[-1]:
        simplified = simplified[:-1]
    deduped: list[tuple[float, float]] = []
    for x, y in simplified:
        rx = round(x, decimals)
        ry = round(y, decimals)
        if not deduped or deduped[-1] != (rx, ry):
            deduped.append((rx, ry))
    if len(deduped) > 1 and deduped[0] == deduped[-1]:
        deduped.pop()
    if len(deduped) < 3 or ring_area(deduped) < MIN_RING_AREA_DEG2:
        return None
    return deduped


def point_in_ring(lon: float, lat: float, ring: list[tuple[float, float]]) -> bool:
    inside = False
    n = len(ring)
    j = n - 1
    for i in range(n):
        xi, yi = ring[i]
        xj, yj = ring[j]
        if (yi > lat) != (yj > lat) and lon < (xj - xi) * (lat - yi) / (yj - yi) + xi:
            inside = not inside
        j = i
    return inside


def build_ring_polygon(
    outer_pts: list[tuple[float, float]],
    hole_pts_list: list[list[tuple[float, float]]],
) -> RingPolygon | None:
    outer = simplify_ring(outer_pts)
    if outer is None:
        return None
    holes: list[list[tuple[float, float]]] = []
    for h_pts in hole_pts_list:
        h = simplify_ring(h_pts)
        if h is not None:
            holes.append(h)
    xs = [p[0] for p in outer]
    ys = [p[1] for p in outer]
    return RingPolygon(
        west=min(xs),
        south=min(ys),
        east=max(xs),
        north=max(ys),
        outer=outer,
        holes=holes,
    )


def assemble_rings(segments: list[list[tuple[float, float]]]) -> list[list[tuple[float, float]]]:
    """Stitches OSM open way segments into closed rings, keeping already-closed segments."""
    closed: list[list[tuple[float, float]]] = []
    open_segs: list[list[tuple[float, float]]] = []

    def pt_key(pt: tuple[float, float]) -> tuple[int, int]:
        return (round(pt[0] * 1_000_000), round(pt[1] * 1_000_000))

    for seg in segments:
        if len(seg) < 2:
            continue
        if len(seg) >= 4 and pt_key(seg[0]) == pt_key(seg[-1]):
            closed.append(seg)
        else:
            open_segs.append(list(seg))

    while open_segs:
        cur = open_segs.pop(0)
        changed = True
        while changed:
            changed = False
            if len(cur) >= 4 and pt_key(cur[0]) == pt_key(cur[-1]):
                break
            start_k = pt_key(cur[0])
            end_k = pt_key(cur[-1])
            for idx, cand in enumerate(open_segs):
                cs, ce = pt_key(cand[0]), pt_key(cand[-1])
                if end_k == cs:
                    cur.extend(cand[1:])
                elif end_k == ce:
                    cur.extend(reversed(cand[:-1]))
                elif start_k == ce:
                    cur = cand[:-1] + cur
                elif start_k == cs:
                    cur = list(reversed(cand[1:])) + cur
                else:
                    continue
                open_segs.pop(idx)
                changed = True
                break
        if len(cur) >= 4 and pt_key(cur[0]) == pt_key(cur[-1]):
            closed.append(cur)
    return closed


def buffer_polyline(pts: list[tuple[float, float]], half_width: float = STREET_BUFFER_DEG) -> RingPolygon | None:
    if len(pts) < 2:
        return None
    left_side: list[tuple[float, float]] = []
    right_side: list[tuple[float, float]] = []
    for i, (x, y) in enumerate(pts):
        if i == 0:
            dx, dy = pts[1][0] - x, pts[1][1] - y
        elif i == len(pts) - 1:
            dx, dy = x - pts[-2][0], y - pts[-2][1]
        else:
            dx, dy = pts[i + 1][0] - pts[i - 1][0], pts[i + 1][1] - pts[i - 1][1]
        cos_lat = max(0.2, math.cos(math.radians(y)))
        nx = -dy
        ny = dx * cos_lat
        length = math.hypot(nx / cos_lat, ny)
        if length < 1e-12:
            ux, uy = 0.0, half_width
        else:
            ux = (nx / cos_lat / length) * (half_width / cos_lat)
            uy = (ny / length) * half_width
        left_side.append((round(x + ux, 5), round(y + uy, 5)))
        right_side.append((round(x - ux, 5), round(y - uy, 5)))
    ring = left_side + list(reversed(right_side))
    return build_ring_polygon(ring, [])


@dataclass
class UbaData:
    active_cities: dict[str, str]  # folded city -> official url
    repealed_cities: set[str]  # folded city
    munich_diesel_min: int
    munich_url: str
    stuttgart_diesel_min: int
    stuttgart_inner_diesel_min: int | None
    stuttgart_url: str
    darmstadt_diesel_min: int
    darmstadt_petrol_min: int
    darmstadt_url: str


def parse_uba_html(raw_html: str) -> UbaData:
    trs = re.findall(r"<tr[^>]*>.*?</tr>", raw_html, re.S)
    active: dict[str, str] = {}
    repealed: set[str] = set()
    munich_diesel_min: int | None = None
    munich_url = ""
    stuttgart_diesel_min: int | None = None
    stuttgart_inner_diesel_min: int | None = None
    stuttgart_url = ""
    darmstadt_diesel_min: int | None = None
    darmstadt_petrol_min: int | None = None
    darmstadt_url = ""

    for tr in trs:
        cells = [
            re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]+>", " ", c))).strip()
            for c in re.findall(r"<t[dh][^>]*>(.*?)</t[dh]>", tr, re.S)
        ]
        if len(cells) < 5:
            continue
        hrefs = re.findall(r'href=["\']([^"\']+)["\']', tr)
        link = next((html.unescape(h) for h in hrefs if h.startswith("http")), "")
        city_cell = cells[2] if len(cells) > 2 else ""
        status_cell = cells[3].lower() if len(cells) > 3 else ""
        rule_cell = cells[4] if len(cells) > 4 else ""

        if status_cell == "aktiv":
            # Strip parenthetical municipality list ("Ludwigsburg und Umgebung (...)")
            base_city = re.sub(r"\s*\([^)]*\)", "", city_cell).strip()
            key = fold_name(base_city)
            active[key] = link
            if "frankfurt a m" in key:
                active["frankfurt am main"] = link
            if "ruhrgebiet" in key:
                for sub in re.findall(r"\(([^)]+)\)", city_cell):
                    for part in sub.split(","):
                        active[fold_name(part)] = link
        elif status_cell == "aufgehoben":
            base_city = re.sub(r"\s*\([^)]*\)", "", city_cell).strip()
            key = fold_name(base_city)
            repealed.add(key)
            for part in re.split(r"[/,]", base_city):
                p = fold_name(part)
                if p:
                    repealed.add(p)
        elif "durchfahrtsbeschraenkung" in fold_name(status_cell):
            fc = fold_name(city_cell)
            if "muenchen" in fc:
                m = re.search(r"ab\s+Euro\s*([1-6])", rule_cell, re.I)
                if m:
                    munich_diesel_min = int(m.group(1))
                munich_url = link or munich_url
            elif "stuttgart" in fc:
                m_bis = re.search(r"bis\s+Euro\s*([1-6])", rule_cell, re.I)
                if m_bis:
                    lvl = int(m_bis.group(1)) + 1
                    if "kleinen" in fc:
                        stuttgart_inner_diesel_min = lvl
                    else:
                        stuttgart_diesel_min = lvl
                stuttgart_url = link or stuttgart_url
            elif "darmstadt" in fc:
                m_d = re.search(r"Diesel[^\d]*bis\s+Euro\s*([1-6])", rule_cell, re.I)
                if m_d:
                    darmstadt_diesel_min = max(darmstadt_diesel_min or 0, int(m_d.group(1)) + 1)
                m_p = re.search(r"Ottomotoren\s+bis\s+Euro\s*([1-6])", rule_cell, re.I)
                if m_p:
                    darmstadt_petrol_min = max(darmstadt_petrol_min or 0, int(m_p.group(1)) + 1)
                darmstadt_url = link or darmstadt_url

    if len(active) < 20 or len(repealed) < 10:
        raise RuntimeError(
            f"UBA table structure changed unexpectedly: active={len(active)}, repealed={len(repealed)}"
        )
    for req_city in ("berlin", "muenchen", "stuttgart"):
        if req_city not in active:
            raise RuntimeError(f"UBA missing expected active city '{req_city}'")
    if munich_diesel_min is None or stuttgart_diesel_min is None or darmstadt_diesel_min is None:
        raise RuntimeError(
            f"UBA missing diesel ban rules: mu={munich_diesel_min}, st={stuttgart_diesel_min}, da={darmstadt_diesel_min}"
        )
    return UbaData(
        active_cities=active,
        repealed_cities=repealed - set(active.keys()),
        munich_diesel_min=munich_diesel_min,
        munich_url=munich_url or UBA_URL,
        stuttgart_diesel_min=stuttgart_diesel_min,
        stuttgart_inner_diesel_min=stuttgart_inner_diesel_min,
        stuttgart_url=stuttgart_url or UBA_URL,
        darmstadt_diesel_min=darmstadt_diesel_min,
        darmstadt_petrol_min=darmstadt_petrol_min or 3,
        darmstadt_url=darmstadt_url or UBA_URL,
    )


def _fr_critair_level(raw: str | None) -> int | None:
    """Converts BNZFE's banned Crit'Air threshold (e.g. V4 = 4+ banned) to highest allowed level (0..5)."""
    if not raw:
        return None
    s = raw.strip().upper()
    if s == "NC":
        return 5
    if s == "EL":
        return 0
    m = re.match(r"^V([1-5])$", s)
    if m:
        return int(m.group(1)) - 1
    return None


def _geojson_geom_to_polygons(geom: dict) -> list[RingPolygon]:
    gtype = geom.get("type")
    coords = geom.get("coordinates") or []
    poly_coords_list = []
    if gtype == "Polygon":
        poly_coords_list = [coords]
    elif gtype == "MultiPolygon":
        poly_coords_list = coords
    out: list[RingPolygon] = []
    for poly_coords in poly_coords_list:
        if not poly_coords:
            continue
        outer = [(float(p[0]), float(p[1])) for p in poly_coords[0]]
        holes = [[(float(p[0]), float(p[1])) for p in ring] for ring in poly_coords[1:]]
        built = build_ring_polygon(outer, holes)
        if built is not None:
            out.append(built)
    return out


def parse_fr_aires(aires_json: dict, zfe_ids_csv: str, checked_date: str) -> list[ZoneRecord]:
    features = aires_json.get("features")
    if not isinstance(features, list) or len(features) < 5:
        raise RuntimeError(f"France aires.geojson unexpected feature count: {len(features or [])}")
    siren_names: dict[str, str] = {}
    for row in csv.DictReader(io.StringIO(zfe_ids_csv), delimiter=";"):
        siren = (row.get("siren") or "").strip()
        epci = (row.get("epci_principal") or "").strip()
        if siren and epci:
            siren_names[siren] = epci

    # Group multiple phases of the same EPCI/zone so we pick the active phase as of checked_date
    # (never pre-activating future phases like Strasbourg 2027-01-01 or Dijon expired 2025-12-31).
    by_siren: dict[str, list[dict]] = {}
    for feat in features:
        props = feat.get("properties") or {}
        zid = str(props.get("id") or "").strip()
        if not zid:
            continue
        siren = zid.split("-")[0]
        by_siren.setdefault(siren, []).append(feat)

    zones: list[ZoneRecord] = []
    for siren, feats in by_siren.items():
        # Keep the latest active phase (d1 <= checked_date) plus every non-expired future phase (d1 > checked_date)
        # so scheduled tightenings (e.g. Strasbourg / Saint-Étienne 2027-01-01) work offline by route date.
        active_cands: list[tuple[str, str, dict]] = []
        future_cands: list[tuple[str, str, dict]] = []
        for feat in feats:
            p = feat.get("properties") or {}
            zid = str(p.get("id") or "")
            d1 = str(p.get("date_debut") or "")[:10]
            d2 = str(p.get("date_fin") or "")[:10]
            if d2 == "2999-12-31":
                d2 = ""
            if d2 and d2 < checked_date:
                continue
            vp = _fr_critair_level(p.get("vp_critair"))
            vul = _fr_critair_level(p.get("vul_critair"))
            pl = _fr_critair_level(p.get("pl_critair"))
            if vp is None and vul is None and pl is None:
                continue
            if not d1 or d1 <= checked_date:
                active_cands.append((d1, zid, feat))
            else:
                future_cands.append((d1, zid, feat))

        if not active_cands and not future_cands:
            continue
        active_cands.sort(key=lambda x: (x[0], x[1]))
        future_cands.sort(key=lambda x: (x[0], x[1]))
        chosen_feats = ([active_cands[-1][2]] if active_cands else []) + [f for _, _, f in future_cands]

        def _fmt_crit(val: int | None) -> str:
            return "-" if val is None else str(val)

        def _crit_phrase(val: int) -> str:
            return f"Crit'Air {val} or better" if val < 5 else "Crit'Air sticker"

        for idx, feat in enumerate(chosen_feats):
            p = feat.get("properties") or {}
            zid = str(p.get("id"))
            polys = _geojson_geom_to_polygons(feat.get("geometry") or {})
            if not polys:
                continue
            vp = _fr_critair_level(p.get("vp_critair"))
            vul = _fr_critair_level(p.get("vul_critair"))
            pl = _fr_critair_level(p.get("pl_critair"))
            if vp is None and vul is None and pl is None:
                continue
            if vp is not None and vp == vul == pl:
                sticker = f"crit_air:{vp}"
                rule_note = (
                    f"Crit'Air {vp} or better required"
                    if vp < 5
                    else "Crit'Air sticker required (unclassified vehicles restricted)"
                )
            else:
                sticker = f"crit_air:vp={_fmt_crit(vp)},vul={_fmt_crit(vul)},pl={_fmt_crit(pl)}"
                if vp is None and vul is not None and vul == pl:
                    rule_note = (
                        f"Vans & over 3.5 t: Crit'Air {vul} or better required"
                        if vul < 5
                        else "Vans & over 3.5 t: Crit'Air sticker required (unclassified vehicles restricted)"
                    )
                else:
                    parts: list[str] = []
                    if vp is not None:
                        parts.append(f"Cars <= 3.5 t: {_crit_phrase(vp)}")
                    if vul is not None:
                        parts.append(f"Vans <= 3.5 t: {_crit_phrase(vul)}")
                    if pl is not None:
                        parts.append(f"Over 3.5 t: {_crit_phrase(pl)}")
                    rule_note = "; ".join(parts)

            hours_raw = (p.get("vp_horaires") or p.get("vul_horaires") or p.get("pl_horaires") or "").strip()
            if hours_raw in ("None", "NC"):
                hours_raw = ""
            elif hours_raw == "Mo-Su : 00:00-00:00":
                hours_raw = "24/7"
            name = siren_names.get(siren) or FR_SIREN_FALLBACK_NAMES.get(siren) or f"ZFE {zid}"
            url = clean_http_url(p.get("url_site_information") or p.get("url_site") or p.get("url_arrete"))
            d1 = str(p.get("date_debut") or "")[:10]
            d2 = str(p.get("date_fin") or "")[:10]
            if d2 == "2999-12-31":
                d2 = ""
            if idx + 1 < len(chosen_feats):
                next_d1 = str((chosen_feats[idx + 1].get("properties") or {}).get("date_debut") or "")[:10]
                if next_d1 and (not d2 or d2 >= next_d1):
                    d2 = (dt.date.fromisoformat(next_d1) - dt.timedelta(days=1)).isoformat()
            zones.append(
                ZoneRecord(
                    zone_id=f"fr:{zid}",
                    country="FR",
                    name=clean_tsv(name),
                    kind="lez",
                    flags=set(),
                    diesel_min_euro=None,
                    petrol_min_euro=None,
                    other_min_euro=None,
                    sticker=sticker,
                    weight_min_tonnes=None,
                    charge="",
                    hours=clean_tsv(hours_raw),
                    valid_from=d1,
                    valid_to=d2,
                    source="transport.data.gouv.fr",
                    checked_date=checked_date,
                    url=url,
                    rule_note=rule_note,
                    polygons=polys,
                )
            )
    return zones


def _parse_gml_poslist(pos_text: str) -> list[tuple[float, float]]:
    nums = [float(x) for x in pos_text.strip().split()]
    # DATEX II / GML WGS84 posList uses lat lon pairs
    pts: list[tuple[float, float]] = []
    for i in range(0, len(nums) - 1, 2):
        lat, lon = nums[i], nums[i + 1]
        pts.append((lon, lat))
    return pts


def _extract_ndw_euro(el: ET.Element) -> int | None:
    ext = el.attrib.get("_extendedValue")
    txt = (ext or el.text or "").strip().lower()
    m = re.search(r"euro\s*([1-6])", txt)
    return int(m.group(1)) if m else None


def parse_ndw_xml(raw_xml: bytes, checked_date: str) -> list[ZoneRecord]:
    root = ET.fromstring(raw_xml)
    regs = root.findall(".//cz:urbanVehicleAccessRegulation", NDW_NS)
    if len(regs) < 20:
        raise RuntimeError(f"NDW XML unexpected zone count: {len(regs)}")

    zones: list[ZoneRecord] = []
    has_amsterdam = False
    for r in regs:
        rid = r.attrib.get("id", "").strip()
        status = (r.findtext("./cz:status", default="", namespaces=NDW_NS) or "").strip().lower()
        if status and status != "active":
            continue
        name = clean_tsv(r.findtext(".//cz:name//com:value", default="", namespaces=NDW_NS))
        if not name or name.isdigit():
            # e.g. '494890' Venlo fallback name from URL host or skip unnamed numeric stub
            url_tmp = clean_tsv(r.findtext("./cz:urlForFurtherInformation", default="", namespaces=NDW_NS))
            if "venlo" in url_tmp.lower():
                name = "ZE Venlo"
            else:
                name = f"Milieuzone {rid[-6:]}"
        url = clean_http_url(r.findtext("./cz:urlForFurtherInformation", default="", namespaces=NDW_NS))
        if not url:
            raw_u = clean_tsv(r.findtext("./cz:urlForFurtherInformation", default="", namespaces=NDW_NS))
            if raw_u.startswith("www."):
                url = clean_http_url(f"https://{raw_u}")

        # Overall validity dates
        start_el = r.find(
            "./cz:trafficRegulationOrder/tro:trafficRegulation/tro:condition/tro:conditions"
            "/tro:validityByOrder/com:validityTimeSpecification/com:overallStartTime",
            NDW_NS,
        )
        end_el = r.find(
            "./cz:trafficRegulationOrder/tro:trafficRegulation/tro:condition/tro:conditions"
            "/tro:validityByOrder/com:validityTimeSpecification/com:overallEndTime",
            NDW_NS,
        )
        d1 = (start_el.text or "")[:10] if start_el is not None and start_el.text else ""
        d2 = (end_el.text or "")[:10] if end_el is not None and end_el.text else ""
        if d2.startswith("2999") or d2.startswith("2099"):
            d2 = ""
        if d2 and d2 < checked_date:
            continue

        # Parse polygons
        polys: list[RingPolygon] = []
        for gml_poly in r.findall(".//loc:gmlPolygon", NDW_NS):
            ext_el = gml_poly.find("./loc:exterior/loc:posList", NDW_NS)
            if ext_el is None or not ext_el.text:
                continue
            outer = _parse_gml_poslist(ext_el.text)
            holes = [
                _parse_gml_poslist(h.text)
                for h in gml_poly.findall("./loc:interior/loc:posList", NDW_NS)
                if h.text
            ]
            built = build_ring_polygon(outer, holes)
            if built is not None:
                polys.append(built)
        if not polys:
            continue

        # Parse restriction & exemptions for M1 (car/motorhome) vs N1 (van) vs N2/N3 (>3.5 t)
        restriction_cats = {
            (e.text or "").strip().lower()
            for vc in r.findall(
                "./cz:trafficRegulationOrder/tro:trafficRegulation/tro:condition/tro:conditions",
                NDW_NS,
            )
            if "restriction" in vc.attrib.get("id", "").lower() or "VC_CS" in vc.attrib.get("id", "")
            for e in vc.findall(".//comx:euVehicleCategory", NDW_NS)
        }
        all_fuels = {(e.text or "").strip().lower() for e in r.findall(".//com:fuelType", NDW_NS)}
        is_ze = "battery" in all_fuels or "hydrogen" in all_fuels or name.lower().startswith("ze ") or name.lower().startswith("zes ")

        m_exemptions: list[tuple[int, str, str]] = []
        n1_exemptions: list[tuple[int, str, str]] = []
        n23_exemptions: list[tuple[int, str, str]] = []
        for cs in r.findall(".//tro:conditions", NDW_NS):
            if "VCECVAC" not in cs.attrib.get("id", ""):
                continue
            cats = {(e.text or "").strip().lower() for e in cs.findall(".//comx:euVehicleCategory", NDW_NS)}
            euros = [v for e in cs.findall(".//com:emissionClassificationEuro", NDW_NS) if (v := _extract_ndw_euro(e)) is not None]
            # Ship optional transitional validity window so exemptions expire on the phone after build date.
            vac_start = cs.findtext(".//com:overallStartTime", default="", namespaces=NDW_NS)[:10]
            vac_end = cs.findtext(".//com:overallEndTime", default="", namespaces=NDW_NS)[:10]
            if vac_end.startswith("2999") or vac_end.startswith("2099"):
                vac_end = ""
            if vac_end and vac_end < checked_date:
                continue
            if not euros:
                continue
            min_e = min(euros)
            entry = (min_e, vac_start, vac_end)
            if "m" in cats or "m1" in cats:
                m_exemptions.append(entry)
            if "n1" in cats:
                n1_exemptions.append(entry)
            if "n2" in cats or "n3" in cats:
                n23_exemptions.append(entry)

        def _merge_exemptions(raw: list[tuple[int, str, str]]) -> list[tuple[int, str, str]]:
            by_euro: dict[int, tuple[str, str]] = {}
            for euro_lvl, vf, vt in raw:
                if euro_lvl not in by_euro:
                    by_euro[euro_lvl] = (vf, vt)
                else:
                    prev_vf, prev_vt = by_euro[euro_lvl]
                    new_vf = min(prev_vf, vf) if (prev_vf and vf) else (prev_vf or vf)
                    new_vt = "" if (not prev_vt or not vt) else max(prev_vt, vt)
                    by_euro[euro_lvl] = (new_vf, new_vt)
            return [(e, vf, vt) for e, (vf, vt) in sorted(by_euro.items())]

        flags: set[str] = set()
        diesel_min: int | None = None
        weight_min: float | None = None
        exemptions: list[tuple[int, str, str]] = []
        rule_note = ""

        if m_exemptions and not is_ze:
            # Passenger cars / motorhomes + light vans diesel milieuzone
            merged_m = _merge_exemptions(m_exemptions)
            diesel_min = merged_m[0][0]
            if any(vf or vt for _, vf, vt in merged_m):
                exemptions = merged_m
            if "amsterdam" in name.lower():
                has_amsterdam = True
            rule_note = f"Diesel Euro {diesel_min} or better required"
        elif is_ze or (restriction_cats and not ({"m", "m1"} & restriction_cats)):
            # Commercial van / HGV zero-emission or heavy-diesel zone
            if "n1" in restriction_cats:
                flags.add("van_only")
                if is_ze:
                    flags.add("zero_emission")
                    merged_n1 = _merge_exemptions(n1_exemptions)
                    if merged_n1:
                        exemptions = merged_n1
                        diesel_min = merged_n1[0][0]
                        parts = [
                            f"Euro {e}+ until {vt}" if vt else f"Euro {e}+"
                            for e, _, vt in merged_n1
                        ]
                        rule_note = f"Zero-emission vans ({', '.join(parts)})"
                    else:
                        rule_note = "Zero-emission vans only"
                elif n1_exemptions:
                    merged_n1 = _merge_exemptions(n1_exemptions)
                    diesel_min = merged_n1[0][0]
                    if any(vf or vt for _, vf, vt in merged_n1):
                        exemptions = merged_n1
                    rule_note = f"Vans diesel Euro {diesel_min}+"
            elif n23_exemptions:
                weight_min = 3.5
                merged_n23 = _merge_exemptions(n23_exemptions)
                diesel_min = merged_n23[0][0]
                if any(vf or vt for _, vf, vt in merged_n23):
                    exemptions = merged_n23
                rule_note = f"Over 3.5 t diesel Euro {diesel_min} or better required"
            else:
                continue
        else:
            continue

        zones.append(
            ZoneRecord(
                zone_id=f"nl:{rid}",
                country="NL",
                name=name,
                kind="lez",
                flags=flags,
                diesel_min_euro=diesel_min,
                petrol_min_euro=None,
                other_min_euro=None,
                sticker="",
                weight_min_tonnes=weight_min,
                charge="",
                hours="24/7",
                valid_from=d1,
                valid_to=d2,
                source="NDW",
                checked_date=checked_date,
                url=url,
                rule_note=rule_note,
                polygons=polys,
                exemptions=exemptions,
            )
        )

    if not has_amsterdam:
        raise RuntimeError("NDW missing expected Milieuzone Amsterdam M1 entry")
    return zones


@dataclass
class EuroConditionalRules:
    no_diesel_min: int | None = None
    no_petrol_min: int | None = None
    no_other_min: int | None = None
    no_weight_min: float | None = None
    zero_emission: bool = False
    permit_diesel_min: int | None = None
    permit_petrol_min: int | None = None
    permit_other_min: int | None = None
    permit_weight_min: float | None = None


def _split_conditional_clauses(expr: str) -> list[tuple[str, str]]:
    """Splits top-level '<value> @ (<condition>); ...' clauses without splitting ';' inside parens."""
    segments: list[str] = []
    depth = 0
    start = 0
    for idx, ch in enumerate(expr):
        if ch == "(":
            depth += 1
        elif ch == ")" and depth > 0:
            depth -= 1
        elif ch == ";" and depth == 0:
            seg = expr[start:idx].strip()
            if seg:
                segments.append(seg)
            start = idx + 1
    tail = expr[start:].strip()
    if tail:
        segments.append(tail)

    out: list[tuple[str, str]] = []
    for seg in segments:
        if "@" in seg:
            val, cond = seg.split("@", 1)
            out.append((val.strip().lower(), cond.strip()))
        else:
            out.append(("", seg.strip()))
    return out


def _extract_clause_euro(cond: str) -> tuple[int | None, int | None, int | None, float | None, bool]:
    diesel_min: int | None = None
    petrol_min: int | None = None
    other_min: int | None = None
    weight_min: float | None = None
    zero_emission = "zero_emission" in cond.lower() or "zero_emmision" in cond.lower()

    w_m = re.search(r"weight\s*>\s*([0-9]+(?:\.[0-9]+)?)", cond, re.I)
    if w_m:
        weight_min = float(w_m.group(1))

    for clause in re.split(r";|\)\s*\bOR\b\s*\(", cond, flags=re.I):
        c = clause.strip()
        euro_matches = list(re.finditer(r"emissions\s*(<=|<)\s*euro_([1-6])", c, re.I))
        if not euro_matches:
            continue
        for em in euro_matches:
            op = em.group(1)
            val = int(em.group(2))
            req = val + 1 if op == "<=" else val
            prefix = c[: em.start()]
            and_parts = re.split(r"\bAND\b", prefix, flags=re.I)
            fuel_scope = and_parts[-2] if len(and_parts) >= 2 else prefix
            low_scope = fuel_scope.lower()
            has_diesel = "diesel" in low_scope
            has_petrol = "petrol" in low_scope or "gasoline" in low_scope
            if has_diesel and not has_petrol:
                diesel_min = max(diesel_min or 0, req)
            elif has_petrol and not has_diesel:
                petrol_min = max(petrol_min or 0, req)
            elif has_diesel and has_petrol:
                diesel_min = max(diesel_min or 0, req)
                petrol_min = max(petrol_min or 0, req)
            else:
                other_min = max(other_min or 0, req)

    return diesel_min, petrol_min, other_min, weight_min, zero_emission


def _max_opt(a: int | None, b: int | None) -> int | None:
    if a is None:
        return b
    if b is None:
        return a
    return max(a, b)


def _parse_euro_rules(expr: str, default_value: str = "no") -> EuroConditionalRules:
    """Parses OSM conditional access expressions keeping 'no', 'permit', and 'yes' clauses distinct."""
    res = EuroConditionalRules()
    for val, cond in _split_conditional_clauses(expr):
        eff = val or default_value
        if eff in ("yes", "destination", "designated", "official", "private"):
            continue
        d, p, o, w, ze = _extract_clause_euro(cond)
        if eff == "permit":
            res.permit_diesel_min = _max_opt(res.permit_diesel_min, d)
            res.permit_petrol_min = _max_opt(res.permit_petrol_min, p)
            res.permit_other_min = _max_opt(res.permit_other_min, o)
            if w is not None:
                res.permit_weight_min = max(res.permit_weight_min or 0.0, w)
        else:
            res.no_diesel_min = _max_opt(res.no_diesel_min, d)
            res.no_petrol_min = _max_opt(res.no_petrol_min, p)
            res.no_other_min = _max_opt(res.no_other_min, o)
            if w is not None:
                res.no_weight_min = max(res.no_weight_min or 0.0, w)
            res.zero_emission = res.zero_emission or ze
    return res


def _parse_euro_expr(expr: str) -> tuple[int | None, int | None, int | None, float | None, bool]:
    """Parses OSM conditional expression -> (diesel_min, petrol_min, other_min, weight_min_t, zero_emission) for bans."""
    r = _parse_euro_rules(expr)
    return r.no_diesel_min, r.no_petrol_min, r.no_other_min, r.no_weight_min, r.zero_emission


def _infer_country(lat: float, lon: float, tags: dict) -> str:
    name = (tags.get("name") or "").lower()
    if 49.5 <= lat <= 51.5 and 2.5 <= lon <= 6.4 and (
        "brux" in name or "brussel" in name or "antwerp" in name or "gent" in name
    ):
        return "BE"
    if 50.7 <= lat <= 53.6 and 3.3 <= lon <= 7.3 and "milieuzone" in name:
        return "NL"
    if 47.2 <= lat <= 55.1 and 5.8 <= lon <= 15.1 and (
        "umweltzone" in name or "stuttgart" in name or tags.get("access") == "green_sticker_germany"
    ):
        return "DE"
    if 41.3 <= lat <= 51.1 and -5.2 <= lon <= 9.6 and (
        "paris" in name or "zfe" in name or "faibles emissions" in fold_name(name) or "crit" in str(tags).lower()
    ):
        return "FR"
    if 35.4 <= lat <= 47.1 and 6.6 <= lon <= 18.6 and (
        "area b" in name or "area c" in name or "fascia" in name or "ztl" in name or "milano" in str(tags).lower()
    ):
        return "IT"
    if 49.9 <= lat <= 59.0 and -6.5 <= lon <= 1.8:
        return "GB"
    if 36.0 <= lat <= 43.8 and -9.3 <= lon <= 4.3:
        return "ES"
    if 49.0 <= lat <= 54.9 and 14.1 <= lon <= 24.2:
        return "PL"
    if 13.5 <= lat <= 14.0 and 100.3 <= lon <= 100.9:
        return "TH"
    return ""


def parse_overpass_zones(
    overpass_json: dict,
    uba: UbaData,
    checked_date: str,
    darmstadt_json: dict | None = None,
) -> list[ZoneRecord]:
    elems = overpass_json.get("elements") or []
    rel_map: dict[int, dict] = {
        e["id"]: e for e in elems if e.get("type") == "relation"
    }
    used_way_ids: set[int] = set()
    candidates: list[tuple[str, dict, list[RingPolygon]]] = []

    def relation_rings(rel: dict, seen: set[int]) -> tuple[list[list[tuple[float, float]]], list[list[tuple[float, float]]]]:
        if rel["id"] in seen:
            return [], []
        seen.add(rel["id"])
        outer_segs: list[list[tuple[float, float]]] = []
        inner_segs: list[list[tuple[float, float]]] = []
        for m in rel.get("members") or []:
            role = m.get("role", "outer")
            if m.get("type") == "way":
                wid = m.get("ref")
                if isinstance(wid, int):
                    used_way_ids.add(wid)
                pts = [(float(p["lon"]), float(p["lat"])) for p in (m.get("geometry") or [])]
                if len(pts) >= 2:
                    if role == "inner":
                        inner_segs.append(pts)
                    else:
                        outer_segs.append(pts)
            elif m.get("type") == "relation":
                sub = rel_map.get(m.get("ref"))
                if sub is not None:
                    so, si = relation_rings(sub, seen)
                    if role == "inner":
                        inner_segs.extend(so)
                    else:
                        outer_segs.extend(so)
                        inner_segs.extend(si)
        return assemble_rings(outer_segs), assemble_rings(inner_segs)

    for e in elems:
        if e.get("type") != "relation":
            continue
        outer_rings, inner_rings = relation_rings(e, set())
        polys: list[RingPolygon] = []
        for o_ring in outer_rings:
            holes = [
                h_ring
                for h_ring in inner_rings
                if point_in_ring(h_ring[0][0], h_ring[0][1], o_ring)
            ]
            built = build_ring_polygon(o_ring, holes)
            if built is not None:
                polys.append(built)
        if polys:
            candidates.append((f"osm:r{e['id']}", e.get("tags") or {}, polys))

    for e in elems:
        if e.get("type") != "way" or e["id"] in used_way_ids:
            continue
        raw_pts = [(float(p["lon"]), float(p["lat"])) for p in (e.get("geometry") or [])]
        if len(raw_pts) < 4 or raw_pts[0] != raw_pts[-1]:
            continue
        built = build_ring_polygon(raw_pts, [])
        if built is not None:
            candidates.append((f"osm:w{e['id']}", e.get("tags") or {}, [built]))

    zones: list[ZoneRecord] = []
    for zid, tags, polys in candidates:
        name = clean_tsv(tags.get("name:en") or tags.get("name") or tags.get("short_name"))
        # Drop non-vehicle / radio-quiet / bus-only / moped-only / unnamed toll plaza stubs
        desc = (tags.get("description") or "").lower()
        if "electromagnetic" in desc or "electromagnetic" in name.lower():
            continue
        if tags.get("type") == "toll" and not name:
            continue
        if tags.get("motor_vehicle") == "no" and tags.get("bus") in ("yes", "private") and "motor_vehicle:conditional" not in tags:
            continue
        if (tags.get("moped:conditional") or tags.get("mofa:conditional")) and not (
            tags.get("motor_vehicle:conditional") or tags.get("motorcar:conditional")
        ):
            continue
        if tags.get("toll:motor_vehicle") == "no" and tags.get("toll:hgv") == "yes":
            continue
        if not name:
            continue

        lat_c = (polys[0].south + polys[0].north) * 0.5
        lon_c = (polys[0].west + polys[0].east) * 0.5
        country = _infer_country(lat_c, lon_c, tags)
        folded = fold_name(name)
        is_toll = tags.get("type") == "toll"
        if is_toll:
            # Drop car parks, toll plazas, and tiny toll-gate polygons (keep city congestion zones).
            is_parking_or_plaza = (
                tags.get("amenity") == "parking"
                or "parking" in tags
                or tags.get("barrier") == "toll_booth"
                or tags.get("highway") == "toll_gantry"
                or "toll plaza" in folded
                or "overnight charge" in folded
                or "parking" in folded
            )
            if is_parking_or_plaza or polygon_area_km2(polys) < 0.5:
                continue
        kind = "toll" if is_toll else "lez"
        flags: set[str] = set()
        diesel_min: int | None = None
        petrol_min: int | None = None
        other_min: int | None = None
        weight_min: float | None = None
        sticker = ""
        # Never ship prices from OpenStreetMap (often stale, e.g. London £15 vs £18).
        charge = ""
        hours = clean_tsv(tags.get("opening_hours"))
        url = clean_http_url(tags.get("website") or tags.get("contact:website") or tags.get("url"))
        source = "OpenStreetMap"
        rule_note = ""

        # Parse conditional expression if present, keeping 'no' bans apart from 'permit' pass rules.
        mv_cond = (
            tags.get("motor_vehicle:conditional")
            or tags.get("motorcar:conditional")
            or tags.get("vehicle:conditional")
            or ""
        )
        if mv_cond:
            rules = _parse_euro_rules(mv_cond)
            has_no = any(
                x is not None
                for x in (rules.no_diesel_min, rules.no_petrol_min, rules.no_other_min)
            ) or rules.zero_emission
            has_permit = any(
                x is not None
                for x in (rules.permit_diesel_min, rules.permit_petrol_min, rules.permit_other_min)
            )
            if has_no:
                diesel_min = rules.no_diesel_min
                petrol_min = rules.no_petrol_min
                other_min = rules.no_other_min
                weight_min = rules.no_weight_min
                if rules.zero_emission:
                    flags.add("zero_emission")
            elif has_permit:
                diesel_min = rules.permit_diesel_min
                petrol_min = rules.permit_petrol_min
                other_min = rules.permit_other_min
                weight_min = rules.permit_weight_min
                flags.add("permit_non_compliant")

        charge_cond = tags.get("charge:motor_vehicle:conditional") or ""
        if charge_cond:
            cr = _parse_euro_rules(charge_cond, default_value="charge")
            diesel_min = diesel_min or cr.no_diesel_min
            petrol_min = petrol_min or cr.no_petrol_min
            other_min = other_min or cr.no_other_min
            weight_min = weight_min or cr.no_weight_min
            flags.add("charge_non_compliant")

        # Extract hours from fee:conditional / toll:motorcar:conditional / motor_vehicle:conditional
        if not hours:
            for k in ("fee:conditional", "toll:motorcar:conditional", "motor_vehicle:conditional", "fee"):
                v = tags.get(k) or ""
                m_h = re.search(r"@\s*\(([^)]+)\)", v)
                cand = m_h.group(1) if m_h else (v if re.search(r"\d{1,2}:\d{2}", v) else "")
                if cand and ("Mo" in cand or "Sa" in cand or "0" in cand) and "fuel=" not in cand and "emissions" not in cand:
                    hours = clean_tsv(cand)
                    break

        if tags.get("access") == "green_sticker_germany":
            sticker = "de_green"

        # HGV-only zone (e.g. LKW-Fahrverbot Stuttgart)
        is_hgv_only = bool(tags.get("hgv") and not mv_cond and not sticker and not is_toll)
        if is_hgv_only:
            weight_min = 3.5
            rule_note = "Over 3.5 t: HGV restrictions apply"

        # France OSM Crit'Air fallback (e.g. Grand Paris)
        note_tag = tags.get("access:note") or ""
        m_crit = re.search(r"crit'air\s*>=\s*([0-5])", note_tag, re.I)
        if m_crit and not sticker:
            sticker = f"crit_air:{m_crit.group(1)}"
        elif country == "FR" and "paris" in folded and not sticker:
            sticker = "crit_air:2"

        # Germany UBA authoritative overlay & repealed filtering
        if country == "DE" and not is_hgv_only:
            raw_names = [
                n for n in (tags.get("name"), tags.get("name:en"), tags.get("name:de"), tags.get("short_name")) if n
            ]
            city_keys: list[str] = []
            for raw_n in raw_names:
                k = fold_name(raw_n)
                for prefix in ("umweltzone", "low emission zone", "environmental zone"):
                    k = k.replace(prefix, "").strip()
                if k:
                    city_keys.append(k)
            if not city_keys and 48.3 <= lat_c <= 48.42 and 10.8 <= lon_c <= 11.0:
                city_keys = ["augsburg"]
                name = "Umweltzone Augsburg"

            def _match_uba_city(u_city: str, candidate: str) -> bool:
                if not u_city or not candidate:
                    return False
                if u_city == candidate:
                    return True
                u_words = u_city.split()
                c_words = candidate.split()
                return u_words[0] == c_words[0] and len(u_words[0]) >= 4

            matched_uba_url = next(
                (uba.active_cities[k] for k in city_keys if k in uba.active_cities),
                None,
            )
            if not matched_uba_url:
                for ck in city_keys:
                    for u_city, u_url in uba.active_cities.items():
                        if _match_uba_city(u_city, ck):
                            matched_uba_url = u_url
                            break
                    if matched_uba_url:
                        break
            if not matched_uba_url and city_keys and any(
                _match_uba_city(rep, ck) for rep in uba.repealed_cities for ck in city_keys
            ):
                continue
            if matched_uba_url:
                sticker = sticker or "de_green"
                url = url or clean_http_url(matched_uba_url)
                source = "Umweltbundesamt + OpenStreetMap"
            if "muenchen" in folded or "munich" in folded:
                diesel_min = max(diesel_min or 0, uba.munich_diesel_min)
                sticker = "de_green"
                url = clean_http_url(uba.munich_url) or url
                source = "Umweltbundesamt + OpenStreetMap"
                rule_note = f"Green sticker required; diesel Euro {diesel_min} or better"
            elif "stuttgart" in folded and "lkw" not in folded:
                diesel_min = max(diesel_min or 0, uba.stuttgart_diesel_min)
                sticker = "de_green"
                url = clean_http_url(uba.stuttgart_url) or url
                source = "Umweltbundesamt + OpenStreetMap"
                inner_txt = (
                    f" (inner zone Euro {uba.stuttgart_inner_diesel_min}+)"
                    if uba.stuttgart_inner_diesel_min
                    else ""
                )
                rule_note = f"Green sticker required; diesel Euro {diesel_min}+{inner_txt}"

        if not rule_note:
            parts: list[str] = []
            if sticker == "de_green":
                parts.append("Green sticker required")
            elif sticker.startswith("crit_air:"):
                cnum = sticker.split(":")[1]
                parts.append(f"Crit'Air {cnum} or better required")
            if diesel_min is not None:
                parts.append(f"diesel Euro {diesel_min}+")
            if petrol_min is not None:
                parts.append(f"petrol Euro {petrol_min}+")
            if other_min is not None:
                parts.append(f"Euro {other_min}+")
            if is_toll:
                parts.append("Charge applies")
            elif "charge_non_compliant" in flags:
                parts.append("Charge applies if non-compliant")
            joined_parts = "; ".join(parts)
            if "permit_non_compliant" in flags and joined_parts:
                rule_note = f"Pass needed if not compliant ({joined_parts})"
            else:
                rule_note = joined_parts

        has_rule = bool(
            diesel_min is not None
            or petrol_min is not None
            or other_min is not None
            or sticker
            or is_toll
            or "charge_non_compliant" in flags
            or "zero_emission" in flags
        )
        if not has_rule:
            flags.add("unknown")

        zones.append(
            ZoneRecord(
                zone_id=zid,
                country=country,
                name=name,
                kind=kind,
                flags=flags,
                diesel_min_euro=diesel_min,
                petrol_min_euro=petrol_min,
                other_min_euro=other_min,
                sticker=sticker,
                weight_min_tonnes=weight_min,
                charge=charge,
                hours=hours or ("24/7" if source.startswith("Umweltbundesamt") else ""),
                valid_from="",
                valid_to="",
                source=source,
                checked_date=checked_date,
                url=url,
                rule_note=rule_note,
                polygons=polys,
            )
        )

    # Darmstadt street sections from UBA + OSM
    if darmstadt_json:
        by_street: dict[str, list[RingPolygon]] = {}
        for e in darmstadt_json.get("elements") or []:
            t = e.get("tags") or {}
            if "emissions" not in (t.get("motorcar:conditional") or ""):
                continue
            sname = clean_tsv(t.get("name"))
            pts = [(float(p["lon"]), float(p["lat"])) for p in (e.get("geometry") or [])]
            buf = buffer_polyline(pts)
            if sname and buf is not None:
                by_street.setdefault(sname, []).append(buf)
        for sname, polys in sorted(by_street.items()):
            zones.append(
                ZoneRecord(
                    zone_id=f"de:uba-darmstadt-{fold_name(sname)}",
                    country="DE",
                    name=f"Darmstadt {sname}",
                    kind="lez",
                    flags=set(),
                    diesel_min_euro=uba.darmstadt_diesel_min,
                    petrol_min_euro=uba.darmstadt_petrol_min,
                    other_min_euro=None,
                    sticker="",
                    weight_min_tonnes=None,
                    charge="",
                    hours="24/7",
                    valid_from="",
                    valid_to="",
                    source="Umweltbundesamt + OpenStreetMap",
                    checked_date=checked_date,
                    url=clean_tsv(uba.darmstadt_url),
                    rule_note=f"Diesel Euro {uba.darmstadt_diesel_min}+; petrol Euro {uba.darmstadt_petrol_min}+",
                    polygons=polys,
                )
            )
    return zones


def merge_official_and_osm(
    osm_zones: list[ZoneRecord],
    fr_zones: list[ZoneRecord],
    nl_zones: list[ZoneRecord],
) -> list[ZoneRecord]:
    # Deduplicate OSM zones covered by official French aires.geojson or Dutch NDW.
    fr_names = {fold_name(z.name) for z in fr_zones}
    nl_names = {fold_name(z.name) for z in nl_zones}

    kept_osm: list[ZoneRecord] = []
    has_grand_paris = any(z.zone_id == "osm:r9979634" for z in osm_zones)
    for z in osm_zones:
        # Ville de Paris ZCR is fully inside Grand Paris ZFE with the same Crit'Air >= 2 rule.
        if z.zone_id == "osm:r9975922" and has_grand_paris:
            continue
        fz = fold_name(z.name)
        if z.country == "FR":
            # Keep Grand Paris / Ville de Paris which are absent from aires.geojson
            is_covered = any(
                city in fz and any(city in fn for fn in fr_names)
                for city in ("lyon", "marseille", "strasbourg", "montpellier", "reims", "toulouse", "rouen", "bordeaux", "rennes", "nantes", "annemasse", "grenoble", "nancy", "clermont", "nice", "lille")
            )
            if is_covered:
                continue
        if z.country == "NL":
            is_covered = any(
                city in fz and any(city in nn for nn in nl_names)
                for city in ("amsterdam", "utrecht", "den haag", "s gravenhage", "rotterdam", "maastricht", "eindhoven", "arnhem", "haarlem", "delft", "leiden", "tilburg", "breda", "nijmegen")
            )
            if is_covered:
                continue
        kept_osm.append(z)

    merged = fr_zones + nl_zones + kept_osm
    # Validate key anchor cities so schema drift fails loudly
    merged_names = " | ".join(fold_name(z.name) for z in merged)
    for anchor in ("muenchen", "stuttgart", "berlin", "frankfurt", "amsterdam", "bruxelles", "antwerpen", "paris", "london"):
        if anchor not in merged_names:
            raise RuntimeError(f"Merged LEZ dataset missing expected anchor '{anchor}'")
    if len(merged) < 100:
        raise RuntimeError(f"Merged LEZ dataset too small ({len(merged)} zones)")
    # Sort smallest bbox area first for deterministic output
    merged.sort(key=lambda z: (z.country, z.name, z.zone_id))
    return merged


def format_coord(v: float) -> str:
    s = f"{v:.5f}".rstrip("0").rstrip(".")
    return "0" if s == "-0" else s


def serialize_lez_tsv(zones: list[ZoneRecord], checked_date: str) -> str:
    lines = [f"#\t{checked_date}"]
    for z in zones:
        flags_str = ",".join(sorted(z.flags))
        exemptions_str = ",".join(f"{e}:{vf}:{vt}" for e, vf, vt in z.exemptions)
        lines.append(
            "\t".join(
                [
                    "Z",
                    z.zone_id,
                    z.country,
                    z.name,
                    z.kind,
                    flags_str,
                    "" if z.diesel_min_euro is None else str(z.diesel_min_euro),
                    "" if z.petrol_min_euro is None else str(z.petrol_min_euro),
                    "" if z.other_min_euro is None else str(z.other_min_euro),
                    z.sticker,
                    "" if z.weight_min_tonnes is None else str(z.weight_min_tonnes),
                    z.charge,
                    z.hours,
                    z.valid_from,
                    z.valid_to,
                    z.source,
                    z.checked_date,
                    z.url,
                    z.rule_note,
                    exemptions_str,
                ]
            )
        )
        for p in z.polygons:
            bounds = ",".join(format_coord(x) for x in (p.west, p.south, p.east, p.north))
            outer = ";".join(f"{format_coord(lon)},{format_coord(lat)}" for lon, lat in p.outer)
            lines.append(f"P\t{bounds}\t{outer}")
            for h in p.holes:
                hole = ";".join(f"{format_coord(lon)},{format_coord(lat)}" for lon, lat in h)
                lines.append(f"H\t{hole}")
    return "\n".join(lines) + "\n"


def write_gzip_utf8(path: pathlib.Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    buf = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buf, mtime=0) as gz:
        gz.write(content.encode("utf-8"))
    path.write_bytes(buf.getvalue())


def fetch_overpass(query: str) -> dict:
    body = urllib.parse.urlencode({"data": query}).encode("utf-8")
    last_err: Exception | None = None
    for url in OVERPASS_URLS:
        try:
            return json.loads(http_get(url, data=body, timeout=110))
        except Exception as exc:
            last_err = exc
    raise RuntimeError(f"All Overpass endpoints failed: {last_err}")


def fetch_fr_live() -> tuple[dict, str]:
    meta = json.loads(http_get(FR_DATASET_API_URL, timeout=30))
    aires_url = next(
        (r["url"] for r in meta.get("resources", []) if r.get("title") == "aires.geojson"),
        None,
    )
    if not aires_url:
        raise RuntimeError("data.gouv.fr BNZFE dataset missing aires.geojson resource")
    aires_json = json.loads(http_get(aires_url, timeout=60))
    zfe_csv = http_get(FR_ZFE_IDS_URL, timeout=30).decode("utf-8")
    return aires_json, zfe_csv


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--out",
        type=pathlib.Path,
        default=pathlib.Path("androidApp/src/main/assets/routing/lez.tsv.gz"),
    )
    parser.add_argument("--date", default=dt.date.today().isoformat())
    parser.add_argument("--uba", type=pathlib.Path)
    parser.add_argument("--fr-aires", type=pathlib.Path)
    parser.add_argument("--fr-ids", type=pathlib.Path)
    parser.add_argument("--ndw", type=pathlib.Path)
    parser.add_argument("--overpass", type=pathlib.Path)
    parser.add_argument("--darmstadt", type=pathlib.Path)
    args = parser.parse_args(argv)

    uba_html = (
        args.uba.read_text("utf-8")
        if args.uba
        else http_get(UBA_URL, timeout=30).decode("utf-8", "replace")
    )
    uba = parse_uba_html(uba_html)

    if args.fr_aires and args.fr_ids:
        aires_json = json.loads(args.fr_aires.read_text("utf-8"))
        zfe_csv = args.fr_ids.read_text("utf-8")
    else:
        aires_json, zfe_csv = fetch_fr_live()
    fr_zones = parse_fr_aires(aires_json, zfe_csv, args.date)

    ndw_gz = args.ndw.read_bytes() if args.ndw else http_get(NDW_URL, timeout=60)
    ndw_xml = gzip.decompress(ndw_gz)
    nl_zones = parse_ndw_xml(ndw_xml, args.date)

    overpass_json = (
        json.loads(args.overpass.read_text("utf-8"))
        if args.overpass
        else fetch_overpass(OVERPASS_LEZ_QUERY)
    )
    darmstadt_json = (
        json.loads(args.darmstadt.read_text("utf-8"))
        if args.darmstadt
        else fetch_overpass(OVERPASS_DARMSTADT_QUERY)
    )
    osm_zones = parse_overpass_zones(overpass_json, uba, args.date, darmstadt_json)

    merged = merge_official_and_osm(osm_zones, fr_zones, nl_zones)
    tsv = serialize_lez_tsv(merged, args.date)
    write_gzip_utf8(args.out, tsv)
    print(
        f"Wrote {len(merged)} LEZ/urban-toll zones ({args.out.stat().st_size} bytes gz, "
        f"{len(tsv.encode('utf-8'))} bytes raw) to {args.out}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
