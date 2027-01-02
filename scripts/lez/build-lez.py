#!/usr/bin/env python3
"""Builds the compact offline low emission zone and urban-toll dataset (`lez.tsv.gz`).

Official sources come first for rules (and official geometries where provided):
  1. Germany UBA (`https://gis.uba.de/website/umweltzonen/index.php`) active/repealed status and
     diesel/petrol passage bans (`München`, `Stuttgart`, `Stuttgart` inner zone, `Darmstadt` street
     sections), matched onto OpenStreetMap polygons.
  2. France `Base nationale consolidée des Zones à Faibles Émissions` (`aires.geojson` +
     `zfe_ids.csv`, ODbL) via data.gouv.fr, with OpenStreetMap filling uncovered areas (Grand Paris).
  3. Netherlands NDW (`https://opendata.ndw.nu/emissiezones.xml.gz`, CC0 1.0) active `m`/`m1`
     milieuzones and `n1` zero-emission van zones, with OpenStreetMap filling uncovered areas.
  4. Spain `Atlas ZBE` (`https://datos.atlaszbe.es/v1/zonas.json`, ODbL 1.0, aggregating DGT NAP
     CC BY 4.0, MITECO, and municipal ordinances) DGT label rules, schedules, and boundaries.
  5. UK London Datastore (`LondonWideUltraLowEmissionZone.geojson`, UK OGL v2) for London ULEZ.
  6. OpenStreetMap (`boundary=low_emission_zone` and `type=toll` via Overpass, ODbL) worldwide.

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
import errno
import gzip
import hashlib
import html
import io
import json
import math
import os
import pathlib
import re
import sys
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from collections import Counter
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
ES_ATLAS_URL = "https://datos.atlaszbe.es/v1/zonas.json"
UK_ULEZ_URL = (
    "https://data.london.gov.uk/download/vd455/"
    "0cab9a8b-ca8a-47b0-aaf8-0e77a9041a19/LondonWideUltraLowEmissionZone.geojson"
)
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

OVERPASS_STUTTGART_INNER_QUERY = """[out:json][timeout:30];
(
  relation(1107850);
  relation(1107840);
  relation(1107908);
  relation(1107879);
  relation(1107770);
  relation(1107864);
  relation(1107785);
  relation(1107897);
);
out geom;"""

SIMPLIFY_TOLERANCE_DEG = 0.0005
FINE_TOLERANCE_DEG = 0.0001
CUT_TOLERANCE_DEG = 0.00002
FINE_AREA_THRESHOLD_DEG2 = 0.002
MIN_RING_AREA_DEG2 = 1e-8
STREET_BUFFER_DEG = 0.00018
DEFAULT_MOTORWAY_HALF_WIDTH_M = 9.0
DEFAULT_LINK_HALF_WIDTH_M = 6.0
FREE_MOTORWAY_CAP_SIMPLIFY_DEG = 0.00002
DEFAULT_CUTS_PATH = pathlib.Path(__file__).resolve().parent / "excluded-motorway-cuts.tsv"
DEFAULT_BUNDLED_LEZ_PATH = (
    pathlib.Path(__file__).resolve().parents[2]
    / "androidApp/src/main/assets/routing/lez.tsv.gz"
)
CORE_ANCHOR_ZONE_IDS: tuple[str, ...] = (
    "osm:r14980",
    "osm:r4016166",
    "osm:r271888",
    "de:stuttgart-kleine-umweltzone",
    "osm:r7538499",
    "osm:r7926895",
    "osm:r7966961",
    "osm:r7966939",
    "osm:r9626436",
    "osm:r9979634",
    "osm:r3937563",
    "gb:london-ulez",
    "osm:r9633879",
    "osm:r18957600",
    "osm:r17792822",
)
ANCHOR_CITY_NAMES: tuple[str, ...] = (
    "muenchen",
    "stuttgart",
    "berlin",
    "frankfurt",
    "amsterdam",
    "bruxelles",
    "antwerpen",
    "paris",
    "london",
    "madrid",
    "barcelona",
)
# UBA repealed at most 4 cities on one day (2023-03-01, 2023-05-01, 2024-01-01, 2024-06-04) and 8 within two months
# (March-May 2023); 6 lets one such day and a few more pass before the bundled file is refreshed.
MAX_UBA_REPEALED_DE_PER_RUN = 6

MAX_PAYLOAD_BYTES = 64 * 1024 * 1024


@dataclass(frozen=True)
class ExcludedMotorwaysRule:
    """Official exclusion of roads (`highway=motorway`/`trunk`/`primary` and free-to-free links) inside a zone shape."""

    official_url: str
    quote: str
    quote_date: str
    note: str
    refs: tuple[str, ...] = ()
    highway_types: tuple[str, ...] = ("motorway", "motorway_link")

    def matches_ref(self, ref_token: str) -> bool:
        norm = re.sub(r"\s+", "", ref_token).upper()
        return bool(norm) and norm in self.refs


# Reviewed per-zone table of roads that official sources explicitly exclude from a zone even where
# the zone polygon crosses them. Every row carries the official URL, the verbatim quote in the
# original language, and the date read. Unproven zones stay untouched.
EXCLUDED_MOTORWAYS_BY_ZONE: tuple[tuple[str, ExcludedMotorwaysRule], ...] = (
    (
        "osm:r14980",
        ExcludedMotorwaysRule(
            refs=("A100",),
            official_url="https://www.berlin.de/sen/uvk/umwelt/luft/luftreinhaltung/umweltzone/gebiet/",
            quote=(
                "Dies sind insbesondere der südliche Teil der Stadtautobahn mit den zugehörigen "
                "Zufahrten sowie die Elsenbrücke über die Spree mit zuführenden Straßen."
            ),
            quote_date="2026-12-31",
            note="Berlin: southern Stadtautobahn A 100 inside the S-Bahnring is free.",
        ),
    ),
    (
        "fr:243300316-",
        ExcludedMotorwaysRule(
            refs=("A630",),
            official_url="https://sedeplacer.bordeaux-metropole.fr/en-voiture/zfe-ce-quil-faut-savoir",
            quote=(
                "Cette zone correspond à l’intra-rocade. La rocade est en dehors du périmètre "
                "et reste accessible à tous."
            ),
            quote_date="2026-12-31",
            note="Bordeaux: A 630 rocade is outside the ZFE perimeter.",
        ),
    ),
    (
        "fr:244200770-",
        ExcludedMotorwaysRule(
            refs=("M201", "N88", "A47", "A72"),
            highway_types=("motorway", "motorway_link", "trunk", "trunk_link", "primary"),
            official_url="https://www.saint-etienne-metropole.fr/preserver-recycler/qualite-de-lair/zone-faibles-emissions-mobilite",
            quote=(
                "À noter : les grands axes que sont la M 201, la N 88, l’A 47 et l’A72 "
                "ne sont pas inclus dans cette ZFE."
            ),
            quote_date="2026-12-31",
            note="Saint-Étienne: M 201, N 88, A 47, and A 72 are excluded from the ZFE.",
        ),
    ),
    (
        "osm:r9979634",
        ExcludedMotorwaysRule(
            refs=("A86",),
            official_url="https://www.paris.fr/pages/la-zone-a-faibles-emissions-zfe-pour-lutter-contre-la-pollution-de-l-air-16799",
            quote="Son périmètre est délimité par l'autoroute A86 (A86 exclue).",
            quote_date="2026-12-31",
            note="Grand Paris: A 86 perimeter motorway is excluded.",
        ),
    ),
    (
        "osm:r3937563",
        ExcludedMotorwaysRule(
            refs=("M25",),
            official_url="https://tfl.gov.uk/modes/driving/low-emission-zone/about-the-lez",
            quote=(
                "All roads within Greater London, those at Heathrow and parts of the M1 and M4 "
                "are included. However, the M25 is not included (even where it passes within the "
                "GLA boundary)."
            ),
            quote_date="2026-12-31",
            note="London LEZ: M25 is excluded; M1 and M4 inside GLA stay included.",
        ),
    ),
    (
        "gb:london-ulez",
        ExcludedMotorwaysRule(
            refs=("M25",),
            official_url="https://tfl.gov.uk/modes/driving/ultra-low-emission-zone/ulez-where-and-when",
            quote=(
                "The zone operates across all London boroughs and the City of London. "
                "The M25 is not in the zone."
            ),
            quote_date="2026-12-31",
            note="London ULEZ: M25 is excluded; London boroughs and City of London stay included.",
        ),
    ),
)


def _zone_matches_key(zone_id: str, key: str) -> bool:
    return zone_id.startswith(key) if key.endswith("-") else zone_id == key


def excluded_motorways_match(zone_id: str) -> tuple[str, ExcludedMotorwaysRule] | None:
    for prefix, rule in EXCLUDED_MOTORWAYS_BY_ZONE:
        if _zone_matches_key(zone_id, prefix):
            return prefix, rule
    return None


def excluded_motorways_rule_for(zone_id: str) -> ExcludedMotorwaysRule | None:
    matched = excluded_motorways_match(zone_id)
    return None if matched is None else matched[1]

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
    # "unknown", "van_only", "zero_emission", "charge_non_compliant", "permit_non_compliant", and
    # "weight_min_inclusive" (the weight minimum counts itself, as Atlas ZBE's `mmaMinimaKg` does).
    flags: set[str]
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
    # Heaviest vehicle the zone's rules apply to, inclusive (London ULEZ: up to and including 3.5 t).
    weight_max_tonnes: float | None = None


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


_UBA_REPEAL_DATE = re.compile(r"(\d{1,2})\.(\d{1,2})\.(\d{4})\.?")


def _uba_repeal_in_force(cell: str, checked_date: str) -> bool:
    """True only when the trimmed `Aufhebung` cell is a single valid `D.M.YYYY` / `DD.MM.YYYY` date that is `checked_date` or earlier."""
    m = _UBA_REPEAL_DATE.fullmatch(cell.strip())
    if m is None:
        return False
    d, mo, y = m.groups()
    try:
        day = dt.date(int(y), int(mo), int(d)).isoformat()
    except ValueError:
        return False
    return day <= checked_date


def parse_uba_html(raw_html: str, checked_date: str) -> UbaData:
    """Reads UBA's zone table; a city counts as repealed only once its `Aufhebung` date has come (`checked_date`)."""
    trs = re.findall(r"<tr[^>]*>.*?</tr>", raw_html, re.S)
    active: dict[str, str] = {}
    active_raw: set[str] = set()
    repealed: set[str] = set()
    aufhebung_col: int | None = None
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
        if fold_name(cells[3]) == "status":
            # The header row: the repeal date's column is found by its name, never guessed.
            aufhebung_col = next((i for i, c in enumerate(cells) if fold_name(c) == "aufhebung"), None)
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
            active_raw.add(fold_name(city_cell))
            if "frankfurt a m" in key:
                active["frankfurt am main"] = link
            if "ruhrgebiet" in key:
                for sub in re.findall(r"\(([^)]+)\)", city_cell):
                    for part in sub.split(","):
                        active[fold_name(part)] = link
        elif status_cell == "aufgehoben":
            if aufhebung_col is None or aufhebung_col >= len(cells):
                raise RuntimeError(f"UBA table changed: repealed row '{city_cell}' but no column headed 'Aufhebung'")
            # The whole city cell, so "Halle (Westf.)" never stands for "Halle (Saale)".
            if _uba_repeal_in_force(cells[aufhebung_col], checked_date):
                repealed.add(fold_name(city_cell))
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
        repealed_cities=repealed - set(active.keys()) - active_raw,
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


# transport.data.gouv.fr marks an open-ended ZFE phase with `date_fin` 2999-12-31; the last calendar day means the same.
FR_OPEN_END_DATES = frozenset({"2999-12-31", "9999-12-31"})


def _fr_phase_dates(props: dict, zone_id: str) -> tuple[str, str]:
    """Returns a French ZFE phase's checked (`date_debut`, `date_fin`), `date_fin` empty when open-ended."""
    d1 = _safe_iso_date(props.get("date_debut"), zone_id=zone_id, field_name="date_debut", source="France ZFE")
    d2 = _safe_iso_date(props.get("date_fin"), zone_id=zone_id, field_name="date_fin", source="France ZFE")
    return d1, ("" if d2 in FR_OPEN_END_DATES else d2)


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
        phase_dates: dict[int, tuple[str, str]] = {}
        for feat in feats:
            p = feat.get("properties") or {}
            zid = str(p.get("id") or "")
            d1, d2 = _fr_phase_dates(p, zid)
            phase_dates[id(feat)] = (d1, d2)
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
            d1, d2 = phase_dates[id(feat)]
            if idx + 1 < len(chosen_feats):
                # A later chosen phase is a future one, so its start is a checked date after checked_date.
                next_d1 = phase_dates[id(chosen_feats[idx + 1])][0]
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
    if 36.9 <= lat <= 42.2 and -9.6 <= lon <= -6.2 and (
        "lisboa" in name or "zona 1" in name or "zona 2" in name or "portugal" in str(tags).lower()
    ):
        return "PT"
    if (36.0 <= lat <= 43.8 and -9.3 <= lon <= 4.3) or (27.6 <= lat <= 29.5 and -18.2 <= lon <= -13.4):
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

        # Germany UBA authoritative overlay. A zone UBA lists as repealed stays while OpenStreetMap has it;
        # the repeal list only excuses a zone OpenStreetMap no longer has (validate_merged_coverage).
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

            # An active city without a link is "" and still active, so only None means no match.
            matched_uba_url = next(
                (uba.active_cities[k] for k in city_keys if k in uba.active_cities),
                None,
            )
            if matched_uba_url is None:
                for ck in city_keys:
                    for u_city, u_url in uba.active_cities.items():
                        if _match_uba_city(u_city, ck):
                            matched_uba_url = u_url
                            break
                    if matched_uba_url is not None:
                        break
            if matched_uba_url is not None:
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
                    f" (outer zone; inner zone Euro {uba.stuttgart_inner_diesel_min}+)"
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


def _osgb36_to_wgs84(easting: float, northing: float) -> tuple[float, float]:
    """Converts British National Grid (EPSG:27700) coordinates to WGS84 (lon, lat)."""
    a = 6377563.396
    b = 6356256.909
    f0 = 0.9996012717
    lat0 = math.radians(49.0)
    lon0 = math.radians(-2.0)
    n0 = -100000.0
    e0 = 400000.0
    e2 = 1.0 - (b * b) / (a * a)
    n = (a - b) / (a + b)
    n2 = n * n
    n3 = n2 * n

    lat = lat0
    m_arc = 0.0
    for _ in range(12):
        lat = (northing - n0 - m_arc) / (a * f0) + lat
        ma = (1.0 + n + 1.25 * n2 + 1.25 * n3) * (lat - lat0)
        mb = (3.0 * n + 3.0 * n2 + 2.625 * n3) * math.sin(lat - lat0) * math.cos(lat + lat0)
        mc = (1.875 * n2 + 1.875 * n3) * math.sin(2.0 * (lat - lat0)) * math.cos(2.0 * (lat + lat0))
        md = (35.0 / 24.0) * n3 * math.sin(3.0 * (lat - lat0)) * math.cos(3.0 * (lat + lat0))
        m_arc = b * f0 * (ma - mb + mc - md)
        if abs(northing - n0 - m_arc) < 1e-5:
            break

    cos_lat = math.cos(lat)
    sin_lat = math.sin(lat)
    nu = a * f0 / math.sqrt(1.0 - e2 * sin_lat * sin_lat)
    rho = a * f0 * (1.0 - e2) / ((1.0 - e2 * sin_lat * sin_lat) ** 1.5)
    eta2 = nu / rho - 1.0
    tan_lat = math.tan(lat)
    tan2 = tan_lat * tan_lat
    tan4 = tan2 * tan2
    tan6 = tan4 * tan2
    sec_lat = 1.0 / cos_lat
    nu3 = nu * nu * nu
    nu5 = nu3 * nu * nu
    nu7 = nu5 * nu * nu

    vii = tan_lat / (2.0 * rho * nu)
    viii = tan_lat / (24.0 * rho * nu3) * (5.0 + 3.0 * tan2 + eta2 - 9.0 * tan2 * eta2)
    ix = tan_lat / (720.0 * rho * nu5) * (61.0 + 90.0 * tan2 + 45.0 * tan4)
    x = sec_lat / nu
    xi = sec_lat / (6.0 * nu3) * (nu / rho + 2.0 * tan2)
    xii = sec_lat / (120.0 * nu5) * (5.0 + 28.0 * tan2 + 24.0 * tan4)
    xiia = sec_lat / (5040.0 * nu7) * (61.0 + 662.0 * tan2 + 1320.0 * tan4 + 720.0 * tan6)

    de = easting - e0
    de2 = de * de
    de3 = de2 * de
    de4 = de3 * de
    de5 = de4 * de
    de6 = de5 * de
    de7 = de6 * de

    lat_osgb = lat - vii * de2 + viii * de4 - ix * de6
    lon_osgb = lon0 + x * de - xi * de3 + xii * de5 - xiia * de7

    sin_lo, cos_lo = math.sin(lat_osgb), math.cos(lat_osgb)
    nu_osgb = a / math.sqrt(1.0 - e2 * sin_lo * sin_lo)
    x1 = nu_osgb * cos_lo * math.cos(lon_osgb)
    y1 = nu_osgb * cos_lo * math.sin(lon_osgb)
    z1 = (1.0 - e2) * nu_osgb * sin_lo

    tx, ty, tz = 446.448, -125.157, 542.060
    s = -20.4894e-6
    rx = math.radians(0.1502 / 3600.0)
    ry = math.radians(0.2470 / 3600.0)
    rz = math.radians(0.8421 / 3600.0)

    x2 = tx + (1.0 + s) * x1 - rz * y1 + ry * z1
    y2 = ty + rz * x1 + (1.0 + s) * y1 - rx * z1
    z2 = tz - ry * x1 + rx * y1 + (1.0 + s) * z1

    a_w = 6378137.0
    b_w = 6356752.314140
    e2_w = 1.0 - (b_w * b_w) / (a_w * a_w)
    p = math.hypot(x2, y2)
    lat_w = math.atan2(z2, p * (1.0 - e2_w))
    for _ in range(8):
        nu_w = a_w / math.sqrt(1.0 - e2_w * math.sin(lat_w) ** 2)
        lat_w = math.atan2(z2 + e2_w * nu_w * math.sin(lat_w), p)
    lon_w = math.atan2(y2, x2)
    return (math.degrees(lon_w), math.degrees(lat_w))


def parse_uk_ulez(ulez_geojson: dict, checked_date: str) -> ZoneRecord:
    if not isinstance(ulez_geojson, dict):
        raise RuntimeError("UK ULEZ GeoJSON root must be an object")
    features = ulez_geojson.get("features")
    if not isinstance(features, list) or not features:
        raise RuntimeError("UK ULEZ GeoJSON missing features")
    crs_name = str(((ulez_geojson.get("crs") or {}).get("properties") or {}).get("name") or "")
    is_osgb = "27700" in crs_name
    polys: list[RingPolygon] = []
    for feat in features:
        geom = feat.get("geometry") or {}
        gtype = geom.get("type")
        coords = geom.get("coordinates") or []
        poly_coords_list = [coords] if gtype == "Polygon" else (coords if gtype == "MultiPolygon" else [])
        for poly_coords in poly_coords_list:
            if not poly_coords:
                continue
            conv = (lambda p: _osgb36_to_wgs84(float(p[0]), float(p[1]))) if is_osgb else (lambda p: (float(p[0]), float(p[1])))
            outer = [conv(p) for p in poly_coords[0]]
            holes = [[conv(p) for p in ring] for ring in poly_coords[1:]]
            built = build_ring_polygon(outer, holes)
            if built is not None:
                if holes:
                    polys.append(built)
                else:
                    for cleaned in _subtract_raw_single_pass([built], [], intermediate=True):
                        for cyc in _split_simple_cycles(cleaned.outer):
                            simple = build_ring_polygon(cyc, [])
                            if simple is not None and ring_area(simple.outer) >= MIN_RING_AREA_DEG2:
                                polys.append(simple)
    if not polys:
        raise RuntimeError("UK ULEZ GeoJSON produced zero valid polygons")
    if not any(
        point_in_ring(-0.128, 51.508, p.outer)
        and not any(point_in_ring(-0.128, 51.508, h) for h in p.holes)
        for p in polys
    ):
        raise RuntimeError("UK ULEZ boundary failed London Trafalgar Square anchor check")
    return ZoneRecord(
        zone_id="gb:london-ulez",
        country="GB",
        name="London Ultra Low Emission Zone (ULEZ)",
        kind="lez",
        flags={"charge_non_compliant"},
        diesel_min_euro=6,
        petrol_min_euro=4,
        other_min_euro=None,
        sticker="",
        weight_min_tonnes=None,
        charge="",
        hours="24/7; Dec 25 off",
        valid_from="",
        valid_to="",
        source="London Datastore",
        checked_date=checked_date,
        url="https://tfl.gov.uk/modes/driving/ultra-low-emission-zone",
        rule_note="Up to 3.5 t: diesel Euro 6+; petrol Euro 4+; daily charge applies if non-compliant (except Christmas Day)",
        polygons=polys,
        # TfL: "Lorries, vans or specialist heavy vehicles (all over 3.5 tonnes) ... do not need to pay
        # the ULEZ charge." They fall under the London LEZ, which stays its own zone.
        weight_max_tonnes=3.5,
    )


def parse_stuttgart_inner_zone(
    stuttgart_json: dict,
    uba: UbaData,
    checked_date: str,
) -> ZoneRecord | None:
    rels = [e for e in (stuttgart_json.get("elements") or []) if e.get("type") == "relation"]
    if len(rels) < 8:
        return None
    way_counts: dict[int, int] = {}
    way_geom: dict[int, list[tuple[float, float]]] = {}
    for rel in rels:
        for m in rel.get("members") or []:
            if m.get("type") == "way" and m.get("role", "outer") != "inner":
                wid = m.get("ref")
                pts = [(float(p["lon"]), float(p["lat"])) for p in (m.get("geometry") or [])]
                if isinstance(wid, int) and len(pts) >= 2:
                    way_counts[wid] = way_counts.get(wid, 0) + 1
                    way_geom[wid] = pts
    outer_segs = [way_geom[wid] for wid, cnt in way_counts.items() if cnt == 1]
    rings = assemble_rings(outer_segs)
    if not rings:
        return None
    # Largest ring is the inner-zone perimeter; enclosed rings (e.g. Botnang) become holes.
    rings_sorted = sorted(rings, key=lambda r: abs(ring_area(r)), reverse=True)
    outer_ring = rings_sorted[0]
    holes = [
        h for h in rings_sorted[1:] if h and point_in_ring(h[0][0], h[0][1], outer_ring)
    ]
    built = build_ring_polygon(outer_ring, holes)
    if built is None or not point_in_ring(9.180, 48.778, built.outer):
        return None
    if uba.stuttgart_inner_diesel_min is None:
        raise RuntimeError("UBA missing Stuttgart inner-zone diesel ban rule")
    diesel_min = uba.stuttgart_inner_diesel_min
    return ZoneRecord(
        zone_id="de:stuttgart-kleine-umweltzone",
        country="DE",
        name="Kleine Umweltzone Stuttgart",
        kind="lez",
        flags=set(),
        diesel_min_euro=diesel_min,
        petrol_min_euro=None,
        other_min_euro=None,
        sticker="de_green",
        weight_min_tonnes=None,
        charge="",
        hours="24/7",
        valid_from="",
        valid_to="",
        source="Umweltbundesamt + OpenStreetMap",
        checked_date=checked_date,
        url=clean_http_url(uba.stuttgart_url),
        rule_note=f"Green sticker required; diesel Euro {diesel_min}+ (Stuttgart inner zone)",
        polygons=[built],
    )


def _format_atlas_horario(horario: dict | None) -> str:
    if not isinstance(horario, dict):
        return ""
    dias = str(horario.get("dias") or "").strip().upper()
    day_prefix = {"L-D": "Mo-Su", "L-S": "Mo-Sa", "L-V": "Mo-Fr"}.get(dias)
    if not day_prefix:
        return ""
    tramos = horario.get("tramos") or []
    spans: list[str] = []
    for t in tramos:
        d = str(t.get("desde") or "").strip()
        h = str(t.get("hasta") or "").strip()
        if re.match(r"^\d{2}:\d{2}$", d) and re.match(r"^\d{2}:\d{2}$", h):
            spans.append(f"{d}-{h}")
    if not spans:
        return ""
    festivos = horario.get("festivos")
    if day_prefix == "Mo-Su" and spans == ["00:00-24:00"] and festivos is not False:
        return "24/7"
    out = f"{day_prefix} {','.join(spans)}"
    if festivos is False:
        out += "; PH off"
    return out


LAST_ISO_DATE = dt.date.max.isoformat()


def _safe_iso_date(raw: object, *, zone_id: str = "", field_name: str = "", source: str = "Spain Atlas ZBE") -> str:
    """Parses an optional source date (Atlas `desde`/`hasta`, French `date_debut`/`date_fin`) to YYYY-MM-DD.

    Fails loudly on a non-empty malformed value, naming the source, zone and field, so the weekly build
    stops instead of shipping a date the app cannot compare.
    """
    if raw is None:
        return ""
    who = f"zone '{zone_id}' " if zone_id else ""
    what = f"'{field_name}' " if field_name else ""
    if isinstance(raw, bool):
        raise RuntimeError(f"{source} {who}has malformed {what}date: {raw!r}")
    text = str(raw).strip()
    if not text:
        return ""
    head = text[:10]
    if not re.match(
        r"^\d{4}-\d{2}-\d{2}(?:$|[Zz]$|[Tt ]\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:[Zz]|[+-]\d{2}:?\d{2})?$)",
        text,
    ):
        raise RuntimeError(f"{source} {who}has malformed {what}date: {text!r}")
    try:
        dt.date.fromisoformat(head)
        return head
    except ValueError as exc:
        raise RuntimeError(f"{source} {who}has malformed {what}date: {text!r}") from exc


def _es_rule_weight_tonnes(rule: dict) -> float | None:
    veh = rule.get("vehiculos")
    if isinstance(veh, dict):
        kg = veh.get("mmaMinimaKg")
        if not isinstance(kg, bool) and isinstance(kg, (int, float)) and kg > 0:
            return round(kg / 1000.0, 2)
    return None


def _es_rule_applies_to_scope(rule: dict) -> tuple[bool, bool]:
    """Returns (applies, van_only) for passenger/light-van rules (skipping bus/truck-only without turismo)."""
    veh = rule.get("vehiculos")
    if not isinstance(veh, dict):
        return True, False
    tipos = {str(t).strip().lower() for t in (veh.get("tipos") or []) if t}
    if not tipos:
        return True, False
    if "turismo" in tipos:
        return True, False
    if "furgoneta" in tipos:
        return True, True
    return False, False


def _es_strictest_label_rank(labels: set[str]) -> int:
    # Higher number = stricter restriction (requires cleaner label).
    if "ECO" in labels:
        return 4  # DGT 0 only
    if "C" in labels:
        return 3  # DGT ECO or 0
    if "B" in labels:
        return 2  # DGT C or better
    if "A" in labels:
        return 1  # DGT B or better
    return 0


def _es_rule_valid_on(rule: dict, day: str, *, zone_id: str = "") -> bool:
    """True when an Atlas rule's `desde`/`hasta` dates (both optional, inclusive) hold `day`."""
    d1 = _safe_iso_date(rule.get("desde"), zone_id=zone_id, field_name="desde")
    d2 = _safe_iso_date(rule.get("hasta"), zone_id=zone_id, field_name="hasta")
    return (not d1 or d1 <= day) and (not d2 or d2 >= day)


def parse_es_atlas(
    atlas_json: dict,
    checked_date: str,
) -> tuple[list[ZoneRecord], list[list[RingPolygon]]]:
    """Returns the zones and the shapes of the Atlas zones in force today (for OSM deduplication)."""
    if not isinstance(atlas_json, dict):
        raise RuntimeError("Spain Atlas ZBE JSON root must be an object")
    raw_zonas = atlas_json.get("zonas")
    if not isinstance(raw_zonas, list) or len(raw_zonas) < 20:
        raise RuntimeError(f"Spain Atlas ZBE unexpected zone count: {len(raw_zonas or [])}")

    in_force_shapes: list[list[RingPolygon]] = []
    zones: list[ZoneRecord] = []

    for z in raw_zonas:
        zid = clean_tsv(str(z.get("id") or ""))
        name = clean_tsv(z.get("nombre") or z.get("municipio") or zid)
        if not zid or not name:
            continue
        polys = _geojson_geom_to_polygons(z.get("geometria") or {})
        if not polys:
            continue
        estado = str(z.get("estado") or "").strip().lower()
        sancion = str(z.get("estadoSancion") or "").strip().lower()
        zone_ref = f"es:{zid}"
        reglas = z.get("reglas") or []
        if estado in ("suspendida", "inactiva") or sancion == "sin_restricciones":
            continue

        url = clean_http_url(z.get("urlOficial")) or "https://atlaszbe.es"
        if estado == "sin_verificar" or sancion == "sin_verificar":
            zones.append(
                ZoneRecord(
                    zone_id=zone_ref,
                    country="ES",
                    name=name,
                    kind="lez",
                    flags={"unknown"},
                    diesel_min_euro=None,
                    petrol_min_euro=None,
                    other_min_euro=None,
                    sticker="",
                    weight_min_tonnes=None,
                    charge="",
                    hours="",
                    valid_from="",
                    valid_to="",
                    source="Atlas ZBE + DGT",
                    checked_date=checked_date,
                    url=url,
                    rule_note="Check local rules",
                    polygons=polys,
                )
            )
            continue

        # Evaluate every rule's dates upfront (without short-circuiting) so malformed `desde`/`hasta`
        # never slip past later rules on an active or scheduled zone.
        rule_valid_flags = [_es_rule_valid_on(r, checked_date, zone_id=zone_ref) for r in reglas]
        # In force today: active and fining, warning or episode-only, with at least one rule valid
        # today (a status can run ahead of its rules' dates). Future ("programada") entries never
        # replace an OSM zone.
        if (
            estado == "activa"
            and sancion in ("sanciona", "aviso", "solo_episodios")
            and any(rule_valid_flags)
        ):
            in_force_shapes.append(polys)

        perm_rules = []
        for r in reglas:
            if r.get("condicion") != "siempre":
                continue
            d2 = _safe_iso_date(r.get("hasta"), zone_id=zone_ref, field_name="hasta")
            if d2 and d2 < checked_date:
                continue
            applies, van_only = _es_rule_applies_to_scope(r)
            if not applies:
                continue
            perm_rules.append((r, _es_rule_weight_tonnes(r), van_only))

        if not perm_rules:
            note = (
                "Active only during air pollution episodes"
                if sancion == "solo_episodios"
                else "Check local rules"
            )
            zones.append(
                ZoneRecord(
                    zone_id=f"es:{zid}",
                    country="ES",
                    name=name,
                    kind="lez",
                    flags={"unknown"},
                    diesel_min_euro=None,
                    petrol_min_euro=None,
                    other_min_euro=None,
                    sticker="",
                    weight_min_tonnes=None,
                    charge="",
                    hours="",
                    valid_from="",
                    valid_to="",
                    source="Atlas ZBE + DGT",
                    checked_date=checked_date,
                    url=url,
                    rule_note=note,
                    polygons=polys,
                )
            )
            continue

        # Group rules by (weight_min_tonnes, van_only) so heavy-truck or van-only rules stay isolated.
        by_scope: dict[tuple[float | None, bool], list[dict]] = {}
        for r, w_min, v_only in perm_rules:
            by_scope.setdefault((w_min, v_only), []).append(r)

        multi_scope = len(by_scope) > 1
        for scope_idx, ((weight_min, van_only), scope_rules) in enumerate(sorted(by_scope.items(), key=lambda x: (x[0][0] or 0.0, x[0][1]))):
            cutpoint_set: set[str] = set()
            has_active_now = False
            for r in scope_rules:
                d1 = _safe_iso_date(r.get("desde"), zone_id=zone_ref, field_name="desde")
                d2 = _safe_iso_date(r.get("hasta"), zone_id=zone_ref, field_name="hasta")
                if not d1 or d1 <= checked_date:
                    has_active_now = True
                elif d1 > checked_date:
                    cutpoint_set.add(d1)
                # The last calendar day (9999-12-31) has no next day: such a rule never ends.
                if d2 and checked_date <= d2 < LAST_ISO_DATE:
                    next_day = (dt.date.fromisoformat(d2) + dt.timedelta(days=1)).isoformat()
                    cutpoint_set.add(next_day)
            if has_active_now:
                cutpoint_set.add(checked_date)
            cutpoints = sorted(cutpoint_set)

            phase_records: list[ZoneRecord] = []
            parking_records: list[ZoneRecord] = []
            for idx, start_iso in enumerate(cutpoints):
                active_here = []
                for r in scope_rules:
                    d1 = _safe_iso_date(r.get("desde"), zone_id=zone_ref, field_name="desde")
                    d2 = _safe_iso_date(r.get("hasta"), zone_id=zone_ref, field_name="hasta")
                    if d1 and d1 > start_iso:
                        continue
                    if d2 and d2 < start_iso:
                        continue
                    active_here.append(r)
                if not active_here:
                    continue

                phase_valid_from = start_iso if start_iso > checked_date else ""
                if not phase_valid_from:
                    active_starts = [_safe_iso_date(r.get("desde"), zone_id=zone_ref, field_name="desde") for r in active_here]
                    non_empty_starts = [s for s in active_starts if s]
                    if len(non_empty_starts) == len(active_here):
                        phase_valid_from = min(non_empty_starts)
                phase_valid_to = ""
                if idx + 1 < len(cutpoints):
                    phase_valid_to = (dt.date.fromisoformat(cutpoints[idx + 1]) - dt.timedelta(days=1)).isoformat()

                banned_labels: set[str] = set()
                park_labels: set[str] = set()
                cond_labels: set[str] = set()
                auth_only = False
                ban_hours_set: set[str] = set()
                other_hours_set: set[str] = set()
                for r in active_here:
                    acc = str(r.get("acceso") or "").strip().lower()
                    ets = {str(x).strip().upper() for x in (r.get("etiquetas") or []) if x}
                    h_fmt = _format_atlas_horario(r.get("horario"))
                    if acc == "prohibido":
                        banned_labels |= ets
                        ban_hours_set.add(h_fmt)
                    elif acc == "solo_aparcamiento":
                        park_labels |= ets
                        other_hours_set.add(h_fmt)
                    elif acc == "condicionado":
                        cond_labels |= ets
                        other_hours_set.add(h_fmt)
                    elif acc == "solo_autorizados":
                        auth_only = True
                        other_hours_set.add(h_fmt)
                ban_hours = next(iter(ban_hours_set)) if len(ban_hours_set) == 1 else ""
                other_hours = next(iter(other_hours_set)) if len(other_hours_set) == 1 else ""

                flags: set[str] = set()
                if van_only:
                    flags.add("van_only")
                diesel_min: int | None = None
                petrol_min: int | None = None
                sticker = ""
                rule_note = ""

                ban_rank = _es_strictest_label_rank(banned_labels)
                soft_rank = _es_strictest_label_rank(park_labels | cond_labels)
                # Labels of rules with one schedule are joined (the strictest wins); rules of the
                # record's deciding kind with different schedules are not (none in Atlas on 2026-12-31).
                mixed_hours = len(ban_hours_set) > 1 if ban_rank > 0 else len(other_hours_set) > 1
                # A ban keeps its own schedule, also when it has none (never a parking rule's hours).
                hours_cand = ban_hours if ban_rank > 0 else other_hours
                if mixed_hours:
                    # One record holds one schedule; rules with different hours cannot be judged
                    # together, so the zone says Check instead of a wrong ban or "outside active hours".
                    flags.add("unknown")
                    hours_cand = ""
                    rule_note = "Rules with different hours - check local rules"
                elif ban_rank == 4:
                    # The rule is about the DGT label, not the engine: a plug-in hybrid with the 0 label
                    # enters, so no `zero_emission` flag; the app decides by the label set in My vehicle.
                    sticker = "es_dgt:0"
                    rule_note = "DGT 0 label required"
                elif ban_rank == 3:
                    flags.add("unknown")
                    sticker = "es_dgt:ECO"
                    rule_note = "DGT ECO or 0 label required"
                elif ban_rank == 2:
                    diesel_min, petrol_min = 6, 4
                    sticker = "es_dgt:C"
                    rule_note = "DGT C or better required (diesel Euro 6+, petrol Euro 4+)"
                elif ban_rank == 1:
                    diesel_min, petrol_min = 4, 3
                    sticker = "es_dgt:B"
                    rule_note = "DGT B or better required (diesel Euro 4+, petrol Euro 3+)"
                elif soft_rank >= 1:
                    flags.add("permit_non_compliant")
                    if soft_rank >= 3:
                        flags.discard("permit_non_compliant")
                        flags.add("unknown")
                        sticker = "es_dgt:ECO" if soft_rank == 3 else "es_dgt:0"
                        rule_note = "DGT ECO/0 or local permit/parking required"
                    elif soft_rank == 2:
                        diesel_min, petrol_min = 6, 4
                        sticker = "es_dgt:C"
                        rule_note = "DGT C+ or public garage parking / day-pass required"
                    else:
                        diesel_min, petrol_min = 4, 3
                        sticker = "es_dgt:B"
                        rule_note = "DGT B+ or public garage parking / day-pass required"
                elif auth_only:
                    flags.add("unknown")
                    rule_note = "Authorized vehicles only — check local permit rules"
                else:
                    flags.add("unknown")
                    rule_note = "Check local rules"

                if weight_min is not None:
                    # Atlas ZBE's minimum counts itself: Manlleu's source text reads "vehículos de
                    # 12 toneladas o más" for `mmaMinimaKg: 12000`.
                    flags.add("weight_min_inclusive")
                    rule_note = f"{weight_min:g} t or more: {rule_note}"
                if sancion == "aviso":
                    # Warnings only, no fines: never a ban. Also on a record that says Check (`unknown`),
                    # as the app reads a set DGT label before `unknown` in ECO zones.
                    flags.add("permit_non_compliant")
                    rule_note += " (warning phase)"

                scope_suffix = f"-s{scope_idx + 1}" if multi_scope else ""
                phase_records.append(
                    ZoneRecord(
                        zone_id=f"es:{zid}{scope_suffix}",
                        country="ES",
                        name=name,
                        kind="lez",
                        flags=flags,
                        diesel_min_euro=diesel_min,
                        petrol_min_euro=petrol_min,
                        other_min_euro=None,
                        sticker=sticker,
                        weight_min_tonnes=weight_min,
                        charge="",
                        hours=hours_cand,
                        valid_from=phase_valid_from,
                        valid_to=phase_valid_to,
                        source="Atlas ZBE + DGT",
                        checked_date=checked_date,
                        url=url,
                        rule_note=rule_note,
                        polygons=polys,
                    )
                )

                # Emit a companion Check record when stricter labels (e.g. B or C/B in Madrid Centro / Bilbao) are parking-only.
                if ban_rank > 0 and soft_rank > ban_rank and not mixed_hours:
                    pk_flags: set[str] = {"van_only"} if van_only else set()
                    if weight_min is not None:
                        pk_flags.add("weight_min_inclusive")
                    pk_mixed = len(other_hours_set) > 1
                    pk_d: int | None = None
                    pk_p: int | None = None
                    if pk_mixed:
                        pk_flags.add("unknown")
                        pk_sticker = ""
                        pk_note = "Garage-parking rules with different hours - check local rules"
                    elif soft_rank >= 3:
                        pk_flags.add("unknown")
                        pk_sticker = "es_dgt:ECO" if soft_rank == 3 else "es_dgt:0"
                        pk_note = "DGT C/B allowed only to park in public garages (ECO/0 free)"
                    else:
                        pk_flags.add("permit_non_compliant")
                        pk_d, pk_p = 6, 4
                        pk_sticker = "es_dgt:C"
                        pk_note = "DGT B allowed only to park in public garages"
                    parking_records.append(
                        ZoneRecord(
                            zone_id=f"es:{zid}{scope_suffix}-park",
                            country="ES",
                            name=f"{name} (garage parking)",
                            kind="lez",
                            flags=pk_flags,
                            diesel_min_euro=pk_d,
                            petrol_min_euro=pk_p,
                            other_min_euro=None,
                            sticker=pk_sticker,
                            weight_min_tonnes=weight_min,
                            charge="",
                            hours="" if pk_mixed else (other_hours or hours_cand),
                            valid_from=phase_valid_from,
                            valid_to=phase_valid_to,
                            source="Atlas ZBE + DGT",
                            checked_date=checked_date,
                            url=url,
                            rule_note=pk_note,
                            polygons=polys,
                        )
                    )

            def _dedup_phase_list(recs: list[ZoneRecord], base_id: str) -> None:
                deduped: list[ZoneRecord] = []
                for pr in recs:
                    if deduped:
                        prev = deduped[-1]
                        same_rules = (
                            prev.flags == pr.flags
                            and prev.diesel_min_euro == pr.diesel_min_euro
                            and prev.petrol_min_euro == pr.petrol_min_euro
                            and prev.sticker == pr.sticker
                            and prev.weight_min_tonnes == pr.weight_min_tonnes
                            and prev.hours == pr.hours
                            and prev.rule_note == pr.rule_note
                            and prev.valid_to
                            and pr.valid_from
                            and (dt.date.fromisoformat(prev.valid_to) + dt.timedelta(days=1)).isoformat() == pr.valid_from
                        )
                        if same_rules:
                            prev.valid_to = pr.valid_to
                            continue
                    deduped.append(pr)
                if len(deduped) == 1:
                    deduped[0].zone_id = base_id
                    zones.append(deduped[0])
                else:
                    for p_idx, pr in enumerate(deduped):
                        pr.zone_id = f"{base_id}#{p_idx + 1}"
                        zones.append(pr)

            _dedup_phase_list(phase_records, f"es:{zid}{scope_suffix}")
            if parking_records:
                _dedup_phase_list(parking_records, f"es:{zid}{scope_suffix}-park")

    return zones, in_force_shapes


def _in_polygons(lon: float, lat: float, polys: list[RingPolygon]) -> bool:
    return any(
        p.west <= lon <= p.east
        and p.south <= lat <= p.north
        and point_in_ring(lon, lat, p.outer)
        and not any(point_in_ring(lon, lat, h) for h in p.holes)
        for p in polys
    )


# Share of an OSM zone's area that in-force Atlas zones must cover for the OSM zone to be the same place.
ES_OSM_COVERED_SHARE = 0.9


def covered_share(polys: list[RingPolygon], cover: list[list[RingPolygon]], steps: int = 24) -> float:
    """Share of grid points inside `polys` that also lie inside any shape of `cover` (0 when no grid
    point falls inside `polys`, or nothing in `cover` is near)."""
    west = min(p.west for p in polys)
    south = min(p.south for p in polys)
    east = max(p.east for p in polys)
    north = max(p.north for p in polys)
    near = [
        c
        for c in cover
        if not (max(p.east for p in c) < west or min(p.west for p in c) > east or max(p.north for p in c) < south or min(p.south for p in c) > north)
    ]
    if not near:
        return 0.0
    inside = 0
    covered = 0
    for i in range(steps):
        lon = west + (east - west) * (i + 0.5) / steps
        for j in range(steps):
            lat = south + (north - south) * (j + 0.5) / steps
            if not _in_polygons(lon, lat, polys):
                continue
            inside += 1
            if any(_in_polygons(lon, lat, c) for c in near):
                covered += 1
    # No grid point inside a thin or scattered shape: its coverage is not proven, so the OSM zone stays.
    if inside == 0:
        return 0.0
    return covered / inside


def load_reference_zone_coverage(
    path: pathlib.Path,
    *,
    as_of_date: str = "",
) -> tuple[dict[str, str], dict[str, int], dict[str, str]]:
    """Loads `{zone_id: country}`, per-country counts and `{zone_id: name}` from a reference LEZ TSV/TSV.GZ.

    Rows expired before `as_of_date` are skipped.
    """
    if not path.exists():
        raise RuntimeError(f"Missing reference LEZ dataset: {path}")
    if path.is_dir():
        raise RuntimeError(f"Reference LEZ dataset is a directory, not a file: {path}")
    raw = path.read_bytes()
    text = gzip.decompress(raw).decode("utf-8") if path.suffix == ".gz" else raw.decode("utf-8")
    zone_countries: dict[str, str] = {}
    country_counts: dict[str, int] = {}
    zone_names: dict[str, str] = {}
    seen_any_zone = False
    for line in text.splitlines():
        if not line.startswith("Z\t"):
            continue
        cols = line.split("\t")
        if len(cols) < 3 or not cols[1]:
            raise RuntimeError(f"Malformed reference LEZ row in {path}: {line!r}")
        seen_any_zone = True
        valid_to = cols[14].strip() if len(cols) > 14 else ""
        if as_of_date and valid_to and valid_to < as_of_date:
            continue
        zid, country = cols[1], cols[2]
        zone_countries[zid] = country
        country_counts[country] = country_counts.get(country, 0) + 1
        zone_names[zid] = cols[3] if len(cols) > 3 else ""
    if not seen_any_zone or not zone_countries:
        raise RuntimeError(f"Reference LEZ dataset {path} contains no active zones")
    return zone_countries, country_counts, zone_names


def _uba_repealed_name_key(zone_name: str) -> str:
    """A reference zone's folded name with a leading `Umweltzone` cut off, nothing else (`Umweltzone Halle (Saale)` -> `halle saale`)."""
    return fold_name(zone_name).removeprefix("umweltzone ")


def validate_merged_coverage(
    merged: list[ZoneRecord],
    *,
    reference_path: pathlib.Path | None = DEFAULT_BUNDLED_LEZ_PATH,
    superseded_osm_ids: set[str] | None = None,
    uba: UbaData | None = None,
    checked_date: str = "",
    allow_mass_uba_repeals: bool = False,
) -> None:
    """Validates anchor cities, per-country zone floors, and reference `osm:*` ID retention."""
    merged_names = " | ".join(fold_name(z.name) for z in merged)
    for anchor in ANCHOR_CITY_NAMES:
        if anchor not in merged_names:
            raise RuntimeError(f"Merged LEZ dataset missing expected anchor '{anchor}'")
    if len(merged) < 100:
        raise RuntimeError(f"Merged LEZ dataset too small ({len(merged)} zones)")
    if reference_path is None:
        return

    as_of_date = checked_date or next((z.checked_date for z in merged if z.checked_date), "")
    ref_zone_countries, ref_country_counts, ref_zone_names = load_reference_zone_coverage(
        reference_path, as_of_date=as_of_date
    )
    merged_ids = {z.zone_id for z in merged}
    # A German zone that OpenStreetMap no longer has counts as superseded only when its whole name is a
    # city UBA has repealed: an exact match, so "Halle (Westf.)" never excuses "Halle (Saale)".
    repealed_ref_ids = {
        zid
        for zid, country in ref_zone_countries.items()
        if uba is not None
        and zid.startswith("osm:")
        and country == "DE"
        and zid not in merged_ids
        and _uba_repealed_name_key(ref_zone_names[zid]) in uba.repealed_cities
    }
    # Repealed UBA zones have no replacement zone (unlike FR/NL/ES/GB deduplication), so exclude
    # them from both the reference country/total baselines and missing osm:* retention checks,
    # capped per run unless explicitly overridden.
    if len(repealed_ref_ids) > MAX_UBA_REPEALED_DE_PER_RUN and not allow_mass_uba_repeals:
        preview = ", ".join(sorted(repealed_ref_ids)[:10])
        more = f" (+{len(repealed_ref_ids) - 10} more)" if len(repealed_ref_ids) > 10 else ""
        raise RuntimeError(
            f"UBA repealed {len(repealed_ref_ids)} German reference zones "
            f"(max allowed {MAX_UBA_REPEALED_DE_PER_RUN} without --allow-mass-uba-repeals): {preview}{more}"
        )

    effective_ref_total = max(0, len(ref_zone_countries) - len(repealed_ref_ids))
    if effective_ref_total > 0:
        min_total = max(100 if effective_ref_total >= 100 else 1, math.floor(effective_ref_total * 0.85))
        if len(merged) < min_total:
            raise RuntimeError(
                f"Merged LEZ dataset too small vs reference {reference_path.name}: got {len(merged)}, expected >= {min_total}"
            )

    for anchor_id in CORE_ANCHOR_ZONE_IDS:
        if anchor_id in ref_zone_countries and anchor_id not in merged_ids:
            raise RuntimeError(f"Merged LEZ dataset missing expected anchor zone ID '{anchor_id}'")

    repealed_by_country = Counter(ref_zone_countries[zid] for zid in repealed_ref_ids)
    merged_country_counts = Counter(z.country for z in merged)
    for country, ref_count in sorted(ref_country_counts.items()):
        effective_ref_count = ref_count - repealed_by_country.get(country, 0)
        if effective_ref_count <= 0:
            continue
        allowed_drop = min(effective_ref_count - 1, max(1, math.floor(effective_ref_count * 0.15)))
        min_country = max(1, effective_ref_count - allowed_drop)
        actual_count = merged_country_counts.get(country, 0)
        if actual_count < min_country:
            label = country or "<global>"
            raise RuntimeError(
                f"Merged LEZ coverage too low for {label}: got {actual_count}, expected >= {min_country} (reference {effective_ref_count})"
            )

    superseded = superseded_osm_ids or set()
    ref_osm_ids = {zid for zid in ref_zone_countries if zid.startswith("osm:")} - repealed_ref_ids
    if ref_osm_ids:
        missing_osm = sorted(ref_osm_ids - merged_ids - superseded)
        max_missing_osm = min(4, max(1, len(ref_osm_ids) // 20))
        if len(missing_osm) > max_missing_osm:
            preview = ", ".join(missing_osm[:10])
            more = f" (+{len(missing_osm) - 10} more)" if len(missing_osm) > 10 else ""
            raise RuntimeError(
                f"Merged LEZ dataset missing {len(missing_osm)}/{len(ref_osm_ids)} reference osm:* zone IDs "
                f"(max allowed {max_missing_osm}): {preview}{more}"
            )


def merge_official_and_osm(
    osm_zones: list[ZoneRecord],
    fr_zones: list[ZoneRecord],
    nl_zones: list[ZoneRecord],
    es_zones: list[ZoneRecord] | None = None,
    es_in_force_shapes: list[list[RingPolygon]] | None = None,
    extra_zones: list[ZoneRecord] | None = None,
    *,
    reference_path: pathlib.Path | None = DEFAULT_BUNDLED_LEZ_PATH,
    uba: UbaData | None = None,
    checked_date: str = "",
    allow_mass_uba_repeals: bool = False,
) -> list[ZoneRecord]:
    # Deduplicate OSM zones covered by official French aires.geojson, Dutch NDW, or Spanish Atlas ZBE.
    fr_names = {fold_name(z.name) for z in fr_zones}
    nl_names = {fold_name(z.name) for z in nl_zones}
    es_shapes = es_in_force_shapes or []
    extra = extra_zones or []
    has_uk_ulez = any(z.zone_id == "gb:london-ulez" for z in extra)

    kept_osm: list[ZoneRecord] = []
    superseded_osm_ids: set[str] = set()
    has_grand_paris = any(z.zone_id == "osm:r9979634" for z in osm_zones)
    for z in osm_zones:
        # Ville de Paris ZCR is fully inside Grand Paris ZFE with the same Crit'Air >= 2 rule.
        if z.zone_id == "osm:r9975922" and has_grand_paris:
            superseded_osm_ids.add(z.zone_id)
            continue
        fz = fold_name(z.name)
        if z.country == "FR":
            # Keep Grand Paris / Ville de Paris which are absent from aires.geojson
            is_covered = any(
                city in fz and any(city in fn for fn in fr_names)
                for city in ("lyon", "marseille", "strasbourg", "montpellier", "reims", "toulouse", "rouen", "bordeaux", "rennes", "nantes", "annemasse", "grenoble", "nancy", "clermont", "nice", "lille")
            )
            if is_covered:
                superseded_osm_ids.add(z.zone_id)
                continue
        if z.country == "NL":
            is_covered = any(
                city in fz and any(city in nn for nn in nl_names)
                for city in ("amsterdam", "utrecht", "den haag", "s gravenhage", "rotterdam", "maastricht", "eindhoven", "arnhem", "haarlem", "delft", "leiden", "tilburg", "breda", "nijmegen")
            )
            if is_covered:
                superseded_osm_ids.add(z.zone_id)
                continue
        # A Spanish OSM zone goes only when Atlas zones in force today cover the same place.
        if z.country == "ES" and es_shapes and covered_share(z.polygons, es_shapes) >= ES_OSM_COVERED_SHARE:
            superseded_osm_ids.add(z.zone_id)
            continue
        if has_uk_ulez and z.country == "GB" and ("ultra low emission" in fz or "ulez" in fz):
            superseded_osm_ids.add(z.zone_id)
            continue
        kept_osm.append(z)

    merged = fr_zones + nl_zones + (es_zones or []) + extra + kept_osm
    validate_merged_coverage(
        merged,
        reference_path=reference_path,
        superseded_osm_ids=superseded_osm_ids,
        uba=uba,
        checked_date=checked_date,
        allow_mass_uba_repeals=allow_mass_uba_repeals,
    )
    # Sort deterministically for repeatable output
    merged.sort(key=lambda z: (z.country, z.name, z.zone_id))
    return merged


def _signed_ring_area(ring: list[tuple[float, float]]) -> float:
    total = 0.0
    n = len(ring)
    for i in range(n):
        x1, y1 = ring[i]
        x2, y2 = ring[(i + 1) % n]
        total += x1 * y2 - x2 * y1
    return 0.5 * total


def _ensure_ccw(ring: list[tuple[float, float]]) -> list[tuple[float, float]]:
    return list(ring) if _signed_ring_area(ring) >= 0.0 else list(reversed(ring))


def _ensure_cw(ring: list[tuple[float, float]]) -> list[tuple[float, float]]:
    return list(ring) if _signed_ring_area(ring) <= 0.0 else list(reversed(ring))


def _bboxes_overlap(
    b1: tuple[float, float, float, float],
    b2: tuple[float, float, float, float],
    pad: float = 1e-9,
) -> bool:
    return not (
        b1[2] + pad < b2[0]
        or b2[2] + pad < b1[0]
        or b1[3] + pad < b2[1]
        or b2[3] + pad < b1[1]
    )


def _simplify_open_line(
    pts: list[tuple[float, float]],
    tol: float = FREE_MOTORWAY_CAP_SIMPLIFY_DEG,
) -> list[tuple[float, float]]:
    if len(pts) <= 2:
        return list(pts)
    return douglas_peucker(pts, tol)


def _chain_way_polylines(way_pts_list: list[list[tuple[float, float]]]) -> list[list[tuple[float, float]]]:
    open_lines = [list(pts) for pts in way_pts_list if len(pts) >= 2]
    if not open_lines:
        return []

    def pk(pt: tuple[float, float]) -> tuple[int, int]:
        return (round(pt[0] * 1_000_000), round(pt[1] * 1_000_000))

    by_end: dict[tuple[int, int], list[tuple[int, int]]] = {}
    for idx, line in enumerate(open_lines):
        by_end.setdefault(pk(line[0]), []).append((idx, 0))
        by_end.setdefault(pk(line[-1]), []).append((idx, 1))

    used = [False] * len(open_lines)
    merged: list[list[tuple[float, float]]] = []
    for idx in range(len(open_lines)):
        if used[idx]:
            continue
        used[idx] = True
        cur = list(open_lines[idx])
        for side in (1, 0):
            while True:
                end_pt = cur[-1] if side == 1 else cur[0]
                cands = [(j, end) for j, end in by_end.get(pk(end_pt), ()) if not used[j]]
                if not cands:
                    break
                j, end = cands[0]
                used[j] = True
                seg = open_lines[j]
                if side == 1:
                    cur.extend(seg[1:] if end == 0 else list(reversed(seg[:-1])))
                else:
                    cur = (seg[:-1] if end == 1 else list(reversed(seg[1:]))) + cur
        merged.append(cur)
    return merged


def _segment_capsules(
    pts: list[tuple[float, float]],
    radius_m: float = DEFAULT_MOTORWAY_HALF_WIDTH_M,
) -> list[list[tuple[float, float]]]:
    spts = _simplify_open_line(pts)
    caps: list[list[tuple[float, float]]] = []
    for a, b in zip(spts, spts[1:]):
        cos_lat = max(0.2, math.cos(math.radians(0.5 * (a[1] + b[1]))))
        dx_m = (b[0] - a[0]) * 111_320.0 * cos_lat
        dy_m = (b[1] - a[1]) * 111_320.0
        length = math.hypot(dx_m, dy_m)
        if length < 1e-3:
            continue
        ux, uy = dx_m / length, dy_m / length
        nx, ny = -uy, ux

        def off(p: tuple[float, float], ax_m: float, ay_m: float) -> tuple[float, float]:
            return (p[0] + ax_m / (111_320.0 * cos_lat), p[1] + ay_m / 111_320.0)

        caps.append(
            [
                off(a, -ux * radius_m, -uy * radius_m),
                off(a, -nx * radius_m, -ny * radius_m),
                off(b, -nx * radius_m, -ny * radius_m),
                off(b, ux * radius_m, uy * radius_m),
                off(b, nx * radius_m, ny * radius_m),
                off(a, nx * radius_m, ny * radius_m),
            ]
        )
    return caps


def _pt_seg_dist(px: float, py: float, a: tuple[float, float], b: tuple[float, float]) -> float:
    dx, dy = b[0] - a[0], b[1] - a[1]
    l2 = dx * dx + dy * dy
    if l2 == 0.0:
        return math.hypot(px - a[0], py - a[1])
    t = max(0.0, min(1.0, ((px - a[0]) * dx + (py - a[1]) * dy) / l2))
    return math.hypot(px - (a[0] + t * dx), py - (a[1] + t * dy))


def _simplify_cut_ring(
    raw_pts: list[tuple[float, float]],
    tol: float = CUT_TOLERANCE_DEG,
    decimals: int | None = 5,
) -> list[tuple[float, float]] | None:
    if len(raw_pts) < 3:
        return None
    pts = raw_pts[:-1] if len(raw_pts) > 1 and raw_pts[0] == raw_pts[-1] else list(raw_pts)
    if len(pts) < 3:
        return None
    simplified = douglas_peucker(pts + [pts[0]], tol) if tol > 0.0 else pts
    if len(simplified) >= 2 and simplified[0] == simplified[-1]:
        simplified = simplified[:-1]
    deduped: list[tuple[float, float]] = []
    for x, y in simplified:
        rx = round(x, decimals) if decimals is not None else x
        ry = round(y, decimals) if decimals is not None else y
        if not deduped or deduped[-1] != (rx, ry):
            deduped.append((rx, ry))
    if len(deduped) > 1 and deduped[0] == deduped[-1]:
        deduped.pop()
    if len(deduped) < 3 or ring_area(deduped) < MIN_RING_AREA_DEG2:
        return None
    return deduped


def _split_simple_cycles(ring: list[tuple[float, float]]) -> list[list[tuple[float, float]]]:
    """Splits a figure-8 ring at repeated vertices into simple cycles."""
    out: list[list[tuple[float, float]]] = []
    stack: list[tuple[float, float]] = []
    pos: dict[tuple[float, float], int] = {}
    for pt in ring:
        if pt in pos:
            idx = pos[pt]
            cyc = stack[idx:]
            if len(cyc) >= 3:
                out.append(cyc)
            for dropped in stack[idx + 1 :]:
                pos.pop(dropped, None)
            stack = stack[: idx + 1]
        else:
            pos[pt] = len(stack)
            stack.append(pt)
    if len(stack) >= 3:
        out.append(stack)
    return out


def _subtract_raw_single_pass(
    subj_polys: list[RingPolygon],
    relevant: list[tuple[tuple[float, float, float, float], list[tuple[float, float]]]],
    intermediate: bool = False,
) -> list[RingPolygon]:
    """Subtracts pre-filtered CCW cutter rings from subj_polys in one planar arrangement."""
    cell = 0.005
    c_grid: dict[tuple[int, int], list[int]] = {}
    for c_idx, (cb, _) in enumerate(relevant):
        for gx in range(math.floor(cb[0] / cell), math.floor(cb[2] / cell) + 1):
            for gy in range(math.floor(cb[1] / cell), math.floor(cb[3] / cell) + 1):
                c_grid.setdefault((gx, gy), []).append(c_idx)

    raw_segs: list[tuple[tuple[float, float], tuple[float, float]]] = []
    for p in subj_polys:
        r = _ensure_ccw(p.outer)
        for i in range(len(r)):
            raw_segs.append((r[i], r[(i + 1) % len(r)]))
        for h in p.holes:
            rh = _ensure_cw(h)
            for i in range(len(rh)):
                raw_segs.append((rh[i], rh[(i + 1) % len(rh)]))
    for _, cr in relevant:
        for i in range(len(cr)):
            raw_segs.append((cr[i], cr[(i + 1) % len(cr)]))

    s_bboxes = [
        (min(a[0], b[0]), min(a[1], b[1]), max(a[0], b[0]), max(a[1], b[1]))
        for a, b in raw_segs
    ]
    splits: list[list[tuple[float, tuple[float, float]]]] = [[] for _ in raw_segs]
    seg_grid: dict[tuple[int, int], list[int]] = {}
    for idx, (sw, ss, se, sn) in enumerate(s_bboxes):
        for gx in range(math.floor(sw / cell), math.floor(se / cell) + 1):
            for gy in range(math.floor(ss / cell), math.floor(sn / cell) + 1):
                seg_grid.setdefault((gx, gy), []).append(idx)

    seen_pairs: set[tuple[int, int]] = set()
    for idxs in seg_grid.values():
        m = len(idxs)
        if m < 2:
            continue
        for i_pos in range(m):
            i = idxs[i_pos]
            bi = s_bboxes[i]
            a1, a2 = raw_segs[i]
            ax, ay = a2[0] - a1[0], a2[1] - a1[1]
            al2 = ax * ax + ay * ay
            for j_pos in range(i_pos + 1, m):
                j = idxs[j_pos]
                pair = (i, j) if i < j else (j, i)
                if pair in seen_pairs:
                    continue
                seen_pairs.add(pair)
                if not _bboxes_overlap(bi, s_bboxes[j], 1e-9):
                    continue
                b1, b2 = raw_segs[j]
                bx, by = b2[0] - b1[0], b2[1] - b1[1]
                bl2 = bx * bx + by * by
                den = ax * by - ay * bx
                if abs(den) <= 1e-18:
                    if al2 > 0.0:
                        la = math.sqrt(al2)
                        for pt in (b1, b2):
                            if abs((pt[0] - a1[0]) * ay - (pt[1] - a1[1]) * ax) <= 1e-10 * la:
                                t = ((pt[0] - a1[0]) * ax + (pt[1] - a1[1]) * ay) / al2
                                if 0.0 < t < 1.0:
                                    splits[i].append((t, pt))
                    if bl2 > 0.0:
                        lb = math.sqrt(bl2)
                        for pt in (a1, a2):
                            if abs((pt[0] - b1[0]) * by - (pt[1] - b1[1]) * bx) <= 1e-10 * lb:
                                u = ((pt[0] - b1[0]) * bx + (pt[1] - b1[1]) * by) / bl2
                                if 0.0 < u < 1.0:
                                    splits[j].append((u, pt))
                    continue
                dx, dy = b1[0] - a1[0], b1[1] - a1[1]
                t = (dx * by - dy * bx) / den
                u = (dx * ay - dy * ax) / den
                if -1e-10 <= t <= 1.0 + 1e-10 and -1e-10 <= u <= 1.0 + 1e-10:
                    t = max(0.0, min(1.0, t))
                    u = max(0.0, min(1.0, u))
                    cand = (a1[0] + t * ax, a1[1] + t * ay)
                    pt = cand
                    for anchor in (a1, a2, b1, b2):
                        if abs(cand[0] - anchor[0]) <= 1e-10 and abs(cand[1] - anchor[1]) <= 1e-10:
                            pt = anchor
                            break
                    splits[i].append((t, pt))
                    splits[j].append((u, pt))

    def in_subject(x: float, y: float) -> bool:
        for p in subj_polys:
            if not (p.west <= x <= p.east and p.south <= y <= p.north):
                continue
            if point_in_ring(x, y, p.outer) and not any(point_in_ring(x, y, h) for h in p.holes):
                return True
        return False

    def in_diff(x: float, y: float) -> bool:
        if not in_subject(x, y):
            return False
        for c_idx in c_grid.get((math.floor(x / cell), math.floor(y / cell)), ()):
            cb, cr = relevant[c_idx]
            if cb[0] <= x <= cb[2] and cb[1] <= y <= cb[3] and point_in_ring(x, y, cr):
                return False
        return True

    directed: list[tuple[tuple[float, float], tuple[float, float]]] = []
    seen_edges: set[tuple[tuple[float, float], tuple[float, float]]] = set()
    for idx, (p0, p1) in enumerate(raw_segs):
        pts_list = [(0.0, p0)] + sorted(splits[idx], key=lambda item: item[0]) + [(1.0, p1)]
        clean = [pts_list[0][1]]
        for _, pt in pts_list[1:]:
            if pt != clean[-1]:
                clean.append(pt)
        for k in range(len(clean) - 1):
            a, b = clean[k], clean[k + 1]
            ek = (a, b) if a < b else (b, a)
            if ek in seen_edges:
                continue
            seen_edges.add(ek)
            dx, dy = b[0] - a[0], b[1] - a[1]
            length = math.hypot(dx, dy)
            if length < 1e-10:
                continue
            mx, my = (a[0] + b[0]) * 0.5, (a[1] + b[1]) * 0.5
            d_min = 1e-6
            for j in seg_grid.get((math.floor(mx / cell), math.floor(my / cell)), ()):
                if j == idx:
                    continue
                ja, jb = raw_segs[j]
                if max(ja[0], jb[0]) + 1e-5 < mx or min(ja[0], jb[0]) - 1e-5 > mx:
                    continue
                if max(ja[1], jb[1]) + 1e-5 < my or min(ja[1], jb[1]) - 1e-5 > my:
                    continue
                d = _pt_seg_dist(mx, my, ja, jb)
                if 1e-11 < d < d_min:
                    d_min = d
            eps = max(1e-11, min(1e-7, 0.1 * length, 0.25 * d_min))
            nx, ny = (-dy / length) * eps, (dx / length) * eps
            in_l = in_diff(mx + nx, my + ny)
            in_r = in_diff(mx - nx, my - ny)
            if in_l and not in_r:
                directed.append((a, b))
            elif in_r and not in_l:
                directed.append((b, a))

    out_edges: dict[tuple[float, float], list[tuple[int, tuple[float, float]]]] = {}
    for e_idx, (a, b) in enumerate(directed):
        out_edges.setdefault(a, []).append((e_idx, b))

    used = [False] * len(directed)
    loops: list[list[tuple[float, float]]] = []
    dropped_open = 0
    for start_idx, (start_a, start_b) in enumerate(directed):
        if used[start_idx]:
            continue
        used[start_idx] = True
        ring = [start_a, start_b]
        prev_pt = start_a
        cur_pt = start_b
        closed = True
        while cur_pt != start_a:
            cands = [c for c in out_edges.get(cur_pt, ()) if not used[c[0]]]
            if not cands:
                closed = False
                dropped_open += 1
                break
            if len(cands) == 1:
                nxt = cands[0]
            else:
                in_ang = math.atan2(cur_pt[1] - prev_pt[1], cur_pt[0] - prev_pt[0])

                def _left_turn(cand: tuple[int, tuple[float, float]]) -> float:
                    out_ang = math.atan2(cand[1][1] - cur_pt[1], cand[1][0] - cur_pt[0])
                    return (in_ang + math.pi - out_ang) % (2.0 * math.pi)

                nxt = min(cands, key=_left_turn)
            used[nxt[0]] = True
            prev_pt = cur_pt
            cur_pt = nxt[1]
            if cur_pt != start_a:
                ring.append(cur_pt)
        if closed and len(ring) >= 3:
            loops.append(ring)

    if dropped_open > 0:
        raise RuntimeError(f"Polygon difference left {dropped_open} open edge chain(s)")

    tol = 0.0 if intermediate else CUT_TOLERANCE_DEG
    decimals = 7 if intermediate else 5
    outers: list[tuple[float, list[tuple[float, float]]]] = []
    holes: list[list[tuple[float, float]]] = []
    for raw_lp in loops:
        for lp in _split_simple_cycles(raw_lp):
            area = _signed_ring_area(lp)
            cleaned = _simplify_cut_ring(lp, tol=tol, decimals=decimals)
            if cleaned is None:
                continue
            if area > 0.0:
                outers.append((area, cleaned))
            else:
                holes.append(cleaned)

    outers.sort(key=lambda item: item[0])
    built: list[RingPolygon] = []
    for _, outer in outers:
        xs = [pt[0] for pt in outer]
        ys = [pt[1] for pt in outer]
        built.append(
            RingPolygon(
                west=min(xs),
                south=min(ys),
                east=max(xs),
                north=max(ys),
                outer=outer,
                holes=[],
            )
        )
    for h_ring in holes:
        hx, hy = h_ring[0]
        for poly in built:
            if (
                poly.west <= hx <= poly.east
                and poly.south <= hy <= poly.north
                and point_in_ring(hx, hy, poly.outer)
            ):
                poly.holes.append(h_ring)
                break
    return built


def _subtract_adaptive(
    polys: list[RingPolygon],
    batch: list[tuple[tuple[float, float, float, float], list[tuple[float, float]]]],
) -> list[RingPolygon]:
    if not polys or not batch:
        return polys
    try:
        return _subtract_raw_single_pass(polys, batch, intermediate=True)
    except RuntimeError:
        if len(batch) <= 1:
            raise
        mid = len(batch) // 2
        left = _subtract_adaptive(polys, batch[:mid])
        return _subtract_adaptive(left, batch[mid:])


def subtract_cutters_from_polygons(
    subj_polys: list[RingPolygon],
    cutter_rings: list[list[tuple[float, float]]],
) -> list[RingPolygon]:
    """Subtracts union(cutter_rings) from subj_polys per outer polygon via an exact planar arrangement."""
    if not subj_polys or not cutter_rings:
        return subj_polys
    parsed_cutters: list[tuple[tuple[float, float, float, float], list[tuple[float, float]]]] = []
    for cr in cutter_rings:
        if len(cr) < 3:
            continue
        xs = [pt[0] for pt in cr]
        ys = [pt[1] for pt in cr]
        parsed_cutters.append(((min(xs), min(ys), max(xs), max(ys)), _ensure_ccw(cr)))
    if not parsed_cutters:
        return subj_polys

    out: list[RingPolygon] = []
    for p in subj_polys:
        pb = (p.west, p.south, p.east, p.north)
        rel = [item for item in parsed_cutters if _bboxes_overlap(item[0], pb, 1e-6)]
        if not rel:
            out.append(p)
            continue
        if len(rel) <= 50:
            try:
                out.extend(_subtract_raw_single_pass([p], rel, intermediate=False))
                continue
            except RuntimeError:
                pass
        cur = [p]
        for k in range(0, len(rel), 50):
            cur = _subtract_adaptive(cur, rel[k : k + 50])
        for cp in cur:
            so = _simplify_cut_ring(cp.outer, tol=CUT_TOLERANCE_DEG, decimals=5)
            if so is None:
                continue
            sh = [
                h2
                for h in cp.holes
                if (h2 := _simplify_cut_ring(h, tol=CUT_TOLERANCE_DEG, decimals=5)) is not None
            ]
            xs = [pt[0] for pt in so]
            ys = [pt[1] for pt in so]
            out.append(
                RingPolygon(
                    west=min(xs),
                    south=min(ys),
                    east=max(xs),
                    north=max(ys),
                    outer=so,
                    holes=sh,
                )
            )
    return out


def motorway_half_width_m(highway: str, lanes_raw: str | None = None, width_raw: str | None = None) -> float:
    """Computes a narrow per-road half-width (in metres) from OSM width/lanes or road class."""
    is_link = highway.endswith("_link")
    if width_raw:
        m = re.match(r"^\s*(\d+(?:\.\d+)?)", width_raw)
        if m:
            w = float(m.group(1))
            if is_link:
                return max(5.5, min(10.0, 0.5 * w + 2.5))
            return max(6.5, min(16.0, 0.5 * w + 3.5))
    if lanes_raw:
        try:
            lanes = float(lanes_raw.split(";")[0])
            if lanes > 0:
                if is_link:
                    return max(5.5, min(9.0, lanes * 1.625 + 2.5))
                return max(7.0, min(14.0, lanes * 1.75 + 3.5))
        except ValueError:
            pass
    return DEFAULT_LINK_HALF_WIDTH_M if is_link else DEFAULT_MOTORWAY_HALF_WIDTH_M


@dataclass
class MotorwayWay:
    way_id: int
    highway: str
    way_refs: tuple[str, ...]
    rel_refs: tuple[str, ...]
    half_width_m: float
    pts: list[tuple[float, float]]
    bbox: tuple[float, float, float, float]


def parse_motorway_network(motorways_json: dict) -> list[MotorwayWay]:
    elems = motorways_json.get("elements") or []
    way_rel_refs: dict[int, set[str]] = {}
    for el in elems:
        if el.get("type") != "relation":
            continue
        tags = el.get("tags") or {}
        if tags.get("route") != "road":
            continue
        raw_ref = clean_tsv(tags.get("ref"))
        if not raw_ref:
            continue
        tokens = [t.strip() for t in raw_ref.split(";") if t.strip()]
        if not tokens:
            continue
        for m in el.get("members") or []:
            if m.get("type") == "way" and isinstance(m.get("ref"), int):
                way_rel_refs.setdefault(m["ref"], set()).update(tokens)

    ways: list[MotorwayWay] = []
    for el in elems:
        if el.get("type") != "way":
            continue
        tags = el.get("tags") or {}
        hw = tags.get("highway") or ""
        if hw not in ("motorway", "motorway_link", "trunk", "trunk_link", "primary"):
            continue
        pts = [(float(p["lon"]), float(p["lat"])) for p in (el.get("geometry") or [])]
        if len(pts) < 2:
            continue
        wid = int(el["id"])
        raw_ref = clean_tsv(tags.get("ref"))
        way_refs = tuple(t.strip() for t in raw_ref.split(";") if t.strip())
        rel_refs = tuple(sorted(way_rel_refs.get(wid, ())))
        xs = [pt[0] for pt in pts]
        ys = [pt[1] for pt in pts]
        ways.append(
            MotorwayWay(
                way_id=wid,
                highway=hw,
                way_refs=way_refs,
                rel_refs=rel_refs,
                half_width_m=motorway_half_width_m(hw, tags.get("lanes"), tags.get("width")),
                pts=pts,
                bbox=(min(xs), min(ys), max(xs), max(ys)),
            )
        )
    return ways


def select_excluded_road_lines(
    rule: ExcludedMotorwaysRule,
    polys: list[RingPolygon],
    network: list[MotorwayWay],
) -> list[tuple[float, list[tuple[float, float]]]]:
    """Selects excluded roads and free-to-free slip roads, returning (half_width_m, polyline) pairs."""
    z_boxes = [(p.west - 0.002, p.south - 0.002, p.east + 0.002, p.north + 0.002) for p in polys]
    local_ways = [
        w
        for w in network
        if w.highway in rule.highway_types and any(_bboxes_overlap(w.bbox, zb, 0.0) for zb in z_boxes)
    ]
    if not local_ways:
        return []

    def way_state(w: MotorwayWay) -> str:
        if w.way_refs:
            return "match" if any(rule.matches_ref(r) for r in w.way_refs) else "conflict"
        if w.rel_refs:
            return "match" if any(rule.matches_ref(r) for r in w.rel_refs) else "conflict"
        return "empty"

    states = [way_state(w) for w in local_ways]

    def pt_key(pt: tuple[float, float]) -> tuple[int, int]:
        return (round(pt[0] * 1_000_000), round(pt[1] * 1_000_000))

    adj: dict[tuple[int, int], list[int]] = {}
    for idx, w in enumerate(local_ways):
        for end_pt in (w.pts[0], w.pts[-1]):
            adj.setdefault(pt_key(end_pt), []).append(idx)

    matched_main: set[int] = {
        idx
        for idx, st in enumerate(states)
        if st == "match" and not local_ways[idx].highway.endswith("_link")
    }
    queue = list(matched_main)
    while queue:
        cur = queue.pop()
        w = local_ways[cur]
        for end_pt in (w.pts[0], w.pts[-1]):
            for nb in adj.get(pt_key(end_pt), ()):
                if nb not in matched_main and states[nb] == "empty" and local_ways[nb].highway == w.highway:
                    matched_main.add(nb)
                    queue.append(nb)

    # Only cut slip roads (*_link) whose BOTH ends connect into the excluded network (free-to-free),
    # never slip roads terminating on a city street or non-excluded motorway.
    cand_links: set[int] = {
        idx
        for idx, w in enumerate(local_ways)
        if w.highway.endswith("_link") and states[idx] != "conflict"
    }
    valid_links = set(cand_links)
    changed = True
    while changed:
        changed = False
        allowed = matched_main | valid_links
        for idx in list(valid_links):
            w = local_ways[idx]
            s_ok = any(nb in allowed and nb != idx for nb in adj.get(pt_key(w.pts[0]), ()))
            e_ok = any(nb in allowed and nb != idx for nb in adj.get(pt_key(w.pts[-1]), ()))
            if not (s_ok and e_ok):
                valid_links.remove(idx)
                changed = True

    kept_links: set[int] = set()
    lq = list(matched_main)
    seen = set(matched_main)
    while lq:
        cur = lq.pop()
        w = local_ways[cur]
        for end_pt in (w.pts[0], w.pts[-1]):
            for nb in adj.get(pt_key(end_pt), ()):
                if nb in valid_links and nb not in seen:
                    seen.add(nb)
                    kept_links.add(nb)
                    lq.append(nb)

    by_width: dict[float, list[list[tuple[float, float]]]] = {}
    for idx in sorted(matched_main | kept_links):
        by_width.setdefault(round(local_ways[idx].half_width_m, 1), []).append(local_ways[idx].pts)
    out: list[tuple[float, list[tuple[float, float]]]] = []
    for rad, lines in sorted(by_width.items()):
        for ch in _chain_way_polylines(lines):
            out.append((rad, ch))
    return out


def zone_polygons_sha256(polys: list[RingPolygon]) -> str:
    """Returns a deterministic SHA-256 hex digest of unique formatted zone polygon geometries."""
    encoded_polys: set[str] = set()
    for p in polys:
        outer_s = ";".join(f"{format_coord(lon)},{format_coord(lat)}" for lon, lat in p.outer)
        holes_s = sorted(
            ";".join(f"{format_coord(lon)},{format_coord(lat)}" for lon, lat in h)
            for h in p.holes
        )
        encoded_polys.add(f"{outer_s}|{'/'.join(holes_s)}")
    return hashlib.sha256("\n".join(sorted(encoded_polys)).encode("utf-8")).hexdigest()


def parse_excluded_cuts_table(
    text: str,
) -> tuple[dict[str, list[tuple[float, list[tuple[float, float]]]]], dict[str, str]]:
    """Parses checked-in excluded motorway cuts together with optional pre-cut source-shape hashes."""
    sources: dict[str, tuple[str, str, str, str]] = {}
    cuts_by_prefix: dict[str, list[tuple[float, list[tuple[float, float]]]]] = {}
    known_prefixes = {prefix for prefix, _ in EXCLUDED_MOTORWAYS_BY_ZONE}
    for lineno, raw_line in enumerate(text.splitlines(), 1):
        if not raw_line.strip() or raw_line.startswith("#"):
            continue
        f = raw_line.split("\t")
        kind = f[0]
        if kind == "S":
            if len(f) < 5 or len(f) > 6:
                raise RuntimeError(f"excluded-motorway-cuts.tsv line {lineno}: malformed S row")
            prefix, url, qdate, quote = f[1], f[2], f[3], f[4]
            shape_hash = f[5].strip() if len(f) == 6 else ""
            if prefix not in known_prefixes:
                raise RuntimeError(f"excluded-motorway-cuts.tsv line {lineno}: unknown prefix {prefix}")
            if prefix in sources:
                raise RuntimeError(f"excluded-motorway-cuts.tsv line {lineno}: duplicate S row for {prefix}")
            if not re.match(r"^https://", url) or not re.match(r"^\d{4}-\d{2}-\d{2}$", qdate) or not quote.strip():
                raise RuntimeError(f"excluded-motorway-cuts.tsv line {lineno}: missing url/date/quote")
            if shape_hash and not re.fullmatch(r"[0-9a-f]{64}", shape_hash):
                raise RuntimeError(
                    f"excluded-motorway-cuts.tsv line {lineno}: invalid source shape hash {shape_hash!r}"
                )
            sources[prefix] = (url, qdate, quote, shape_hash)
        elif kind == "W":
            if len(f) < 4:
                raise RuntimeError(f"excluded-motorway-cuts.tsv line {lineno}: malformed W row")
            prefix = f[1]
            if prefix not in known_prefixes:
                raise RuntimeError(f"excluded-motorway-cuts.tsv line {lineno}: unknown prefix {prefix}")
            rad = float(f[2])
            if not (4.0 <= rad <= 25.0):
                raise RuntimeError(f"excluded-motorway-cuts.tsv line {lineno}: invalid half-width {rad}")
            pts = [tuple(map(float, p.split(","))) for p in f[3].split(";") if p]
            if len(pts) < 2:
                raise RuntimeError(f"excluded-motorway-cuts.tsv line {lineno}: < 2 points")
            cuts_by_prefix.setdefault(prefix, []).append((rad, pts))
        else:
            raise RuntimeError(f"excluded-motorway-cuts.tsv line {lineno}: unknown record kind {kind!r}")

    source_hashes: dict[str, str] = {}
    for prefix, rule in EXCLUDED_MOTORWAYS_BY_ZONE:
        if prefix not in sources:
            raise RuntimeError(f"excluded-motorway-cuts.tsv missing S source row for {prefix}")
        url, qdate, quote, shape_hash = sources[prefix]
        if url != rule.official_url or qdate != rule.quote_date or quote != rule.quote:
            raise RuntimeError(f"excluded-motorway-cuts.tsv source/quote mismatch for {prefix}")
        if not cuts_by_prefix.get(prefix):
            raise RuntimeError(f"excluded-motorway-cuts.tsv missing W cut lines for {prefix}")
        if shape_hash:
            source_hashes[prefix] = shape_hash
    return cuts_by_prefix, source_hashes


def parse_excluded_cuts_tsv(text: str) -> dict[str, list[tuple[float, list[tuple[float, float]]]]]:
    """Parses and validates checked-in excluded motorway cut corridors."""
    cuts_by_prefix, _ = parse_excluded_cuts_table(text)
    return cuts_by_prefix


def check_excluded_cut_source_shapes(
    zones: list[ZoneRecord],
    source_hashes: dict[str, str],
    *,
    strict: bool = False,
) -> list[str]:
    """Warns (or fails with `strict=True`) when a cut zone's live pre-cut source shape changed."""
    polys_by_prefix: dict[str, list[RingPolygon]] = {}
    for z in zones:
        matched = excluded_motorways_match(z.zone_id)
        if matched is None or not z.polygons:
            continue
        prefix, _ = matched
        polys_by_prefix.setdefault(prefix, []).extend(z.polygons)

    warnings: list[str] = []
    for prefix, _ in EXCLUDED_MOTORWAYS_BY_ZONE:
        polys = polys_by_prefix.get(prefix) or []
        if not polys:
            continue
        actual_hash = zone_polygons_sha256(polys)
        expected_hash = source_hashes.get(prefix, "")
        if not expected_hash:
            msg = (
                f"excluded-motorway-cuts.tsv has no source shape hash for {prefix} "
                f"(live {actual_hash[:12]}); run build-lez.py --write-cuts to record it"
            )
            print(f"::warning::{msg}", flush=True)
            warnings.append(msg)
            if strict:
                raise RuntimeError(msg)
        elif actual_hash != expected_hash:
            msg = (
                f"Source shape changed for excluded-motorways zone {prefix} "
                f"(cuts table {expected_hash[:12]} != live {actual_hash[:12]}); "
                "run build-lez.py --write-cuts to refresh motorway cuts"
            )
            print(f"::warning::{msg}", flush=True)
            warnings.append(msg)
            if strict:
                raise RuntimeError(msg)
    return warnings


def _cut_zone_with_road_lines(
    zone: ZoneRecord,
    road_lines: list[tuple[float, list[tuple[float, float]]]],
) -> None:
    if not road_lines or not zone.polygons:
        return
    cutters: list[list[tuple[float, float]]] = []
    for rad, line in road_lines:
        cutters.extend(_segment_capsules(line, rad))
    if not cutters:
        return
    area_before = polygon_area_km2(zone.polygons)
    cut_polys = subtract_cutters_from_polygons(zone.polygons, cutters)
    if not cut_polys:
        raise RuntimeError(f"Motorway cut emptied zone {zone.zone_id}")
    area_after = polygon_area_km2(cut_polys)
    if area_before > 0.0 and area_after < 0.90 * area_before:
        raise RuntimeError(
            f"Motorway cut reduced {zone.zone_id} area too much: {area_before:.3f} -> {area_after:.3f} km2"
        )
    zone.polygons = cut_polys


def apply_excluded_motorways(
    zones: list[ZoneRecord],
    cuts_by_prefix: dict[str, list[tuple[float, list[tuple[float, float]]]]],
) -> list[ZoneRecord]:
    """Cuts officially excluded road corridors out of matching zones in place with area validation."""
    if not cuts_by_prefix:
        return zones
    for z in zones:
        matched = excluded_motorways_match(z.zone_id)
        if matched is None or not z.polygons:
            continue
        prefix, _ = matched
        _cut_zone_with_road_lines(z, cuts_by_prefix.get(prefix) or [])
    return zones


def apply_excluded_motorways_from_network(zones: list[ZoneRecord], motorways_json: dict) -> list[ZoneRecord]:
    """Selects and cuts excluded roads directly from an OSM/Overpass JSON network."""
    network = parse_motorway_network(motorways_json)
    if not network:
        return zones
    for z in zones:
        rule = excluded_motorways_rule_for(z.zone_id)
        if rule is None or not z.polygons:
            continue
        _cut_zone_with_road_lines(z, select_excluded_road_lines(rule, z.polygons, network))
    return zones


def serialize_excluded_cuts_tsv(
    zones: list[ZoneRecord],
    motorways_json: dict,
    checked_date: str,
    source_note: str = "OSM Overpass/QLever + official LEZ pages",
) -> str:
    """Builds `excluded-motorway-cuts.tsv` rows from official zone boundaries and OSM road JSON."""
    network = parse_motorway_network(motorways_json)
    polys_by_prefix: dict[str, list[RingPolygon]] = {}
    rules_by_prefix = dict(EXCLUDED_MOTORWAYS_BY_ZONE)
    for z in zones:
        matched = excluded_motorways_match(z.zone_id)
        if matched is None or not z.polygons:
            continue
        prefix, _ = matched
        polys_by_prefix.setdefault(prefix, []).extend(z.polygons)

    lines = [f"#\t{checked_date}\t{source_note}"]
    for prefix, rule in EXCLUDED_MOTORWAYS_BY_ZONE:
        polys = polys_by_prefix.get(prefix) or []
        shape_hash = zone_polygons_sha256(polys) if polys else ""
        if shape_hash:
            lines.append(f"S\t{prefix}\t{rule.official_url}\t{rule.quote_date}\t{rule.quote}\t{shape_hash}")
        else:
            lines.append(f"S\t{prefix}\t{rule.official_url}\t{rule.quote_date}\t{rule.quote}")
    for prefix, _ in EXCLUDED_MOTORWAYS_BY_ZONE:
        polys = polys_by_prefix.get(prefix) or []
        if not polys:
            continue
        for rad, pts in select_excluded_road_lines(rules_by_prefix[prefix], polys, network):
            pts_str = ";".join(f"{format_coord(lon)},{format_coord(lat)}" for lon, lat in pts)
            lines.append(f"W\t{prefix}\t{rad:.1f}\t{pts_str}")
    return "\n".join(lines) + "\n"


def _zone_contains(zone: ZoneRecord, lon: float, lat: float) -> bool:
    return any(
        p.west <= lon <= p.east
        and p.south <= lat <= p.north
        and point_in_ring(lon, lat, p.outer)
        and not any(point_in_ring(lon, lat, h) for h in p.holes)
        for p in zone.polygons
    )


def validate_built_zones(zones: list[ZoneRecord]) -> None:
    """Validates expected motorway exclusions and adjacent city streets before publishing."""
    checks: list[tuple[str, list[tuple[float, float]], list[tuple[float, float]]]] = [
        (
            "osm:r14980",
            # A 100 Schmargendorf & AS Kaiserdamm must be outside
            [(13.3092, 52.4824), (13.2848, 52.5100)],
            # Berlin center + parallel streets right beside A 100 (Kalkhorster Str, Rudolstädter Str, Wexstr) stay inside
            [(13.4132, 52.5219), (13.3077, 52.4848), (13.3065, 52.4848), (13.3380, 52.4795)],
        ),
        (
            "fr:243300316-",
            [(-0.662115, 44.8564)],
            [(-0.5792, 44.8378)],
        ),
        (
            "fr:244200770-",
            [(4.412355, 45.455285)],
            [(4.3872, 45.4397)],
        ),
        (
            "osm:r9979634",
            [(2.35587, 48.92249)],
            [(2.3522, 48.8566)],
        ),
        (
            "osm:r3937563",
            [(-0.495215, 51.474425)],
            [(-0.1276, 51.5074), (-0.4200, 51.4905)],
        ),
        (
            "gb:london-ulez",
            [(-0.495215, 51.474425), (-0.49607, 51.48860)],
            [(-0.1276, 51.5074), (-0.4200, 51.4905), (-0.4900, 51.4720)],
        ),
    ]
    for key, outside_pts, inside_pts in checks:
        matching = [z for z in zones if _zone_matches_key(z.zone_id, key)]
        if not matching:
            raise RuntimeError(f"Built LEZ dataset missing expected cut zone '{key}'")
        for z in matching:
            for lon, lat in outside_pts:
                if _zone_contains(z, lon, lat):
                    raise RuntimeError(f"Zone '{z.zone_id}' failed cut validation: ({lon}, {lat}) is still inside")
            for lon, lat in inside_pts:
                if not _zone_contains(z, lon, lat):
                    raise RuntimeError(f"Zone '{z.zone_id}' failed interior validation: ({lon}, {lat}) fell outside")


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
                    "" if z.weight_max_tonnes is None else str(z.weight_max_tonnes),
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


def validate_overpass_response(data: object) -> dict:
    """Rejects incomplete, remarked, timed-out, or empty Overpass JSON responses."""
    if not isinstance(data, dict):
        raise RuntimeError("Overpass response is not a JSON object")
    remark = str(data.get("remark") or "").strip()
    if remark:
        raise RuntimeError(f"Overpass returned incomplete response remark: {remark}")
    elems = data.get("elements")
    if not isinstance(elems, list) or not elems:
        raise RuntimeError("Overpass returned no elements")
    return data


def fetch_overpass(query: str) -> dict:
    body = urllib.parse.urlencode({"data": query}).encode("utf-8")
    last_err: Exception | None = None
    for url in OVERPASS_URLS:
        try:
            data = json.loads(http_get(url, data=body, timeout=110))
            return validate_overpass_response(data)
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


def _checked_date(raw: str | None) -> str:
    """The build's --date as YYYY-MM-DD; UTC today when it is not given.

    Phases are compared with it as strings, so a date in any other form (2026/12/31 sorts after every ISO
    date) would count every phase as in force or none: it is read as a date and written back as YYYY-MM-DD.
    """
    if raw is None:
        return dt.datetime.now(dt.timezone.utc).date().isoformat()
    try:
        return dt.date.fromisoformat(raw).isoformat()
    except ValueError as exc:
        raise RuntimeError(f"Invalid --date {raw!r}: expected YYYY-MM-DD") from exc


INPUT_FILE_OPTIONS = (
    "uba",
    "fr_aires",
    "fr_ids",
    "ndw",
    "overpass",
    "darmstadt",
    "motorways",
    "stuttgart_inner",
    "es_atlas",
    "uk_ulez",
)


def _stat_error(path: pathlib.Path) -> OSError | None:
    try:
        os.stat(path)
        return None
    except OSError as exc:
        return exc


def _check_eloop(flag: str, path: pathlib.Path) -> None:
    err = _stat_error(path)
    if err is not None and err.errno == errno.ELOOP:
        kind = "is" if path.is_symlink() else "lies below"
        raise RuntimeError(f"{flag} {kind} a symlink loop: {path}")


def _check_input_file(flag: str, missing: str, path: pathlib.Path) -> None:
    """Refuses an input path that names no readable file: symlink loops, folders, missing paths, and unreadable files."""
    _check_eloop(flag, path)
    err = _stat_error(path)
    if err is not None and err.errno in (errno.EACCES, errno.EPERM):
        raise RuntimeError(f"{flag} is not readable: {path}")
    if path.is_dir():
        raise RuntimeError(f"{flag} is a folder, not a file: {path}")
    if not path.exists():
        raise RuntimeError(f"{missing}: {path}")
    if not os.access(path, os.R_OK):
        raise RuntimeError(f"{flag} is not readable: {path}")


def _check_output_file(option: str, path: pathlib.Path) -> None:
    """Refuses an output path that can never be written.

    That is a symlink loop (or a path below one), a folder, a file that is not writable, a broken link whose
    target's folder is missing or not writable (writing through the link creates the target, but not its folder),
    a path below a file or a broken link, or a new path whose nearest existing folder is not writable (the writer
    creates the missing folders in it).
    """
    flag = f"--{option.replace('_', '-')}"
    _check_eloop(flag, path)
    if path.is_dir():
        raise RuntimeError(f"{flag} is a folder, not a file: {path}")
    if path.is_symlink() and not path.exists():
        if os.readlink(path).endswith(os.sep):
            raise RuntimeError(f"{flag} is a broken link into a folder that does not exist: {path}")
        folder = path.resolve().parent
        if not folder.is_dir():
            raise RuntimeError(f"{flag} is a broken link into a folder that does not exist: {path}")
        if not os.access(folder, os.W_OK | os.X_OK):
            raise RuntimeError(f"{flag} lies in a folder that is not writable: {folder}")
        return
    if path.exists():
        if not os.access(path, os.W_OK):
            raise RuntimeError(f"{flag} is not writable: {path}")
        return
    for parent in path.parents:
        if parent.is_symlink() and not parent.exists():
            raise RuntimeError(f"{flag} lies below a broken link: {path}")
        if parent.exists():
            if not parent.is_dir():
                raise RuntimeError(f"{flag} lies below a file, not a folder: {path}")
            if not os.access(parent, os.W_OK | os.X_OK):
                raise RuntimeError(f"{flag} lies in a folder that is not writable: {parent}")
            return


def _check_output_does_not_alias_input(
    output_flag: str,
    output_path: pathlib.Path,
    inputs: list[tuple[str, pathlib.Path]],
) -> None:
    if not output_path.exists():
        return
    for input_flag, input_path in inputs:
        if input_path.exists() and os.path.samefile(output_path, input_path):
            raise RuntimeError(f"{output_flag} cannot point to input {input_flag}: {output_path}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--out",
        type=pathlib.Path,
        default=pathlib.Path("androidApp/src/main/assets/routing/lez.tsv.gz"),
    )
    parser.add_argument("--date", help="Day the phases are read for, YYYY-MM-DD (default: today, UTC).")
    parser.add_argument("--uba", type=pathlib.Path)
    parser.add_argument("--fr-aires", type=pathlib.Path)
    parser.add_argument("--fr-ids", type=pathlib.Path)
    parser.add_argument("--ndw", type=pathlib.Path)
    parser.add_argument("--overpass", type=pathlib.Path)
    parser.add_argument("--darmstadt", type=pathlib.Path)
    parser.add_argument("--cuts", type=pathlib.Path, default=DEFAULT_CUTS_PATH)
    parser.add_argument("--motorways", type=pathlib.Path)
    parser.add_argument("--write-cuts", type=pathlib.Path)
    parser.add_argument("--stuttgart-inner", type=pathlib.Path)
    parser.add_argument("--es-atlas", type=pathlib.Path)
    parser.add_argument("--uk-ulez", type=pathlib.Path)
    parser.add_argument(
        "--reference-lez",
        default=str(DEFAULT_BUNDLED_LEZ_PATH),
        help="Reference LEZ dataset for completeness checks, or 'none' for minimal synthetic builds.",
    )
    parser.add_argument(
        "--strict-cut-shapes",
        action="store_true",
        help="Fail instead of warning when a cut zone's source polygon differs from excluded-motorway-cuts.tsv.",
    )
    parser.add_argument(
        "--allow-mass-uba-repeals",
        action="store_true",
        help=f"Allow UBA repeals to remove more than {MAX_UBA_REPEALED_DE_PER_RUN} German reference zones in one run.",
    )
    args = parser.parse_args(argv)
    # The inputs are checked before any source is fetched, so a wrong one fails at once and offline
    # instead of after minutes of downloads (or, for --date, not at all). A pipe or device still counts as a file.
    args.date = _checked_date(args.date)
    ref_arg = str(args.reference_lez).strip()
    if not ref_arg:
        raise RuntimeError("Empty --reference-lez path; pass 'none' to disable reference checks")
    reference_path = None if ref_arg.lower() == "none" else pathlib.Path(ref_arg)
    if reference_path is not None:
        _check_input_file("--reference-lez", "Missing reference LEZ dataset", reference_path)
    if bool(args.fr_aires) != bool(args.fr_ids):
        raise RuntimeError("Pass --fr-aires and --fr-ids together, or neither to fetch the live French data")
    checked_inputs: list[tuple[str, pathlib.Path]] = []
    for option in INPUT_FILE_OPTIONS:
        path = getattr(args, option)
        if path is not None:
            flag = f"--{option.replace('_', '-')}"
            _check_input_file(flag, f"Missing {flag} file", path)
            checked_inputs.append((flag, path))
    # --write-cuts writes the cuts table instead of the dataset, so --out is checked only when it is written.
    if args.write_cuts:
        _check_output_file("write_cuts", args.write_cuts)
        write_cuts_inputs = list(checked_inputs)
        if reference_path is not None:
            write_cuts_inputs.append(("--reference-lez", reference_path))
        _check_output_does_not_alias_input("--write-cuts", args.write_cuts, write_cuts_inputs)
    else:
        _check_output_file("out", args.out)
        _check_input_file("--cuts", "Missing checked-in motorway cuts file", args.cuts)
        _check_output_does_not_alias_input("--out", args.out, [("--cuts", args.cuts), *checked_inputs])

    source_hashes: dict[str, str] = {}
    if args.write_cuts:
        if not args.motorways:
            raise RuntimeError("--write-cuts requires --motorways <osm-json>")
        motorways_json = validate_overpass_response(json.loads(args.motorways.read_text("utf-8")))
        cuts_by_prefix = None
    else:
        cuts_by_prefix, source_hashes = parse_excluded_cuts_table(args.cuts.read_text("utf-8"))

    uba_html = (
        args.uba.read_text("utf-8")
        if args.uba
        else http_get(UBA_URL, timeout=30).decode("utf-8", "replace")
    )
    uba = parse_uba_html(uba_html, args.date)

    if args.fr_aires and args.fr_ids:
        aires_json = json.loads(args.fr_aires.read_text("utf-8"))
        zfe_csv = args.fr_ids.read_text("utf-8")
    else:
        aires_json, zfe_csv = fetch_fr_live()
    fr_zones = parse_fr_aires(aires_json, zfe_csv, args.date)

    ndw_gz = args.ndw.read_bytes() if args.ndw else http_get(NDW_URL, timeout=60)
    ndw_xml = gzip.decompress(ndw_gz)
    nl_zones = parse_ndw_xml(ndw_xml, args.date)

    es_atlas_json = (
        json.loads(args.es_atlas.read_text("utf-8"))
        if args.es_atlas
        else json.loads(http_get(ES_ATLAS_URL, timeout=45).decode("utf-8"))
    )
    es_zones, es_in_force_shapes = parse_es_atlas(es_atlas_json, args.date)

    uk_ulez_json = (
        json.loads(args.uk_ulez.read_text("utf-8"))
        if args.uk_ulez
        else json.loads(http_get(UK_ULEZ_URL, timeout=45).decode("utf-8"))
    )
    extra_zones: list[ZoneRecord] = [parse_uk_ulez(uk_ulez_json, args.date)]

    overpass_json = (
        validate_overpass_response(json.loads(args.overpass.read_text("utf-8")))
        if args.overpass
        else fetch_overpass(OVERPASS_LEZ_QUERY)
    )
    darmstadt_json = (
        validate_overpass_response(json.loads(args.darmstadt.read_text("utf-8")))
        if args.darmstadt
        else fetch_overpass(OVERPASS_DARMSTADT_QUERY)
    )
    stuttgart_inner_json = (
        validate_overpass_response(json.loads(args.stuttgart_inner.read_text("utf-8")))
        if args.stuttgart_inner
        else fetch_overpass(OVERPASS_STUTTGART_INNER_QUERY)
    )
    stuttgart_inner = parse_stuttgart_inner_zone(stuttgart_inner_json, uba, args.date)
    if stuttgart_inner is None:
        raise RuntimeError("Failed to build Stuttgart inner zone polygon")
    extra_zones.append(stuttgart_inner)

    osm_zones = parse_overpass_zones(overpass_json, uba, args.date, darmstadt_json)

    merged = merge_official_and_osm(
        osm_zones,
        fr_zones,
        nl_zones,
        es_zones=es_zones,
        es_in_force_shapes=es_in_force_shapes,
        extra_zones=extra_zones,
        reference_path=reference_path,
        uba=uba,
        checked_date=args.date,
        allow_mass_uba_repeals=args.allow_mass_uba_repeals,
    )
    if args.write_cuts:
        cuts_tsv = serialize_excluded_cuts_tsv(merged, motorways_json, args.date)
        cuts_by_prefix = parse_excluded_cuts_tsv(cuts_tsv)
        merged = apply_excluded_motorways(merged, cuts_by_prefix)
        validate_built_zones(merged)
        args.write_cuts.parent.mkdir(parents=True, exist_ok=True)
        args.write_cuts.write_text(cuts_tsv, encoding="utf-8")
        print(f"Wrote excluded motorway cuts table to {args.write_cuts}")
        return 0
    assert cuts_by_prefix is not None
    check_excluded_cut_source_shapes(merged, source_hashes, strict=args.strict_cut_shapes)
    merged = apply_excluded_motorways(merged, cuts_by_prefix)
    validate_built_zones(merged)
    tsv = serialize_lez_tsv(merged, args.date)
    write_gzip_utf8(args.out, tsv)
    print(
        f"Wrote {len(merged)} LEZ/urban-toll zones ({args.out.stat().st_size} bytes gz, "
        f"{len(tsv.encode('utf-8'))} bytes raw) to {args.out}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
