#!/usr/bin/env python3
"""Builds the compact offline fixed enforcement cameras dataset (`cameras.tsv.gz`).

Reads worldwide OpenStreetMap fixed speed, red-light, and average-speed cameras from QLever's
keyless OSM Planet SPARQL endpoint (`highway=speed_camera` nodes and `type=enforcement` relations,
ODbL 1.0):
  1. `type=enforcement` relations (`maxspeed`, `traffic_signals`, `average_speed`,
     `red_light_camera`, and combined speed+red-light tags) provide exact carriageway travel
     bearings (`t:<deg>`) from `from` -> `force`/`device` -> `to`, road-snapped `force` points,
     average-speed end coordinates, and relation-level speed limits.
  2. `highway=speed_camera` nodes not already covered by an included enforcement relation
     provide standalone cameras with parsed compass `direction` tags (`n:<deg>[,<deg>]`) and
     `maxspeed`.
  3. Exact OpenStreetMap country boundaries (`admin_level=2`, `ISO3166-1` in `CH`, `LI`, `FR`, `DE`)
     write each camera's country rule (`h` = hide in Switzerland/Liechtenstein, `z` = danger zone
     in France, `w` = no live warnings while driving in Germany, empty = show elsewhere) directly
     into the TSV, taking the stricter rule across both ends of an average-speed section.

Outputs gzipped TSV:
  #\t<checked_date>\t<count>
  C\t<id>\t<lat>\t<lon>\t<kind>\t<maxspeed>\t<dir>\t<end_lat>\t<end_lon>\t<rule>

Fails loudly (non-zero exit) if QLever returns unexpectedly few emitted cameras/relations or drops
major-continent anchor coverage.
"""
from __future__ import annotations

import argparse
import datetime as dt
import gzip
import math
import pathlib
import re
import sys
import urllib.parse
import urllib.request
from dataclasses import dataclass

USER_AGENT = "PubkyMaps-Build/1.0 (+https://github.com/gillohner/pubky-maps)"
QLEVER_OSM_PLANET_URL = "https://qlever.dev/api/osm-planet"
MAX_PAYLOAD_BYTES = 64 * 1024 * 1024

NODES_SPARQL = """PREFIX osmkey: <https://www.openstreetmap.org/wiki/Key:>
PREFIX geo: <http://www.opengis.net/ont/geosparql#>
SELECT ?n ?geom ?maxspeed ?dir ?enf WHERE {
  ?n osmkey:highway "speed_camera" .
  ?n geo:hasGeometry/geo:asWKT ?geom .
  OPTIONAL { ?n osmkey:maxspeed ?maxspeed . }
  OPTIONAL { ?n osmkey:direction ?dir . }
  OPTIONAL { ?n osmkey:enforcement ?enf . }
}"""

RELS_SPARQL = """PREFIX osmkey: <https://www.openstreetmap.org/wiki/Key:>
PREFIX osmrel: <https://www.openstreetmap.org/relation/>
PREFIX geo: <http://www.opengis.net/ont/geosparql#>
SELECT ?r ?enf ?maxspeed ?rdir ?role ?m ?mgeom ?mdir ?mpos WHERE {
  ?r osmkey:type "enforcement" .
  ?r osmkey:enforcement ?enf .
  FILTER(
    CONTAINS(?enf, "maxspeed") ||
    CONTAINS(?enf, "traffic_signals") ||
    CONTAINS(?enf, "average_speed") ||
    CONTAINS(?enf, "red_light") ||
    ?enf = "speed"
  )
  OPTIONAL { ?r osmkey:maxspeed ?maxspeed . }
  OPTIONAL { ?r osmkey:direction ?rdir . }
  ?r osmrel:member ?mem .
  ?mem osmrel:member_role ?role .
  ?mem osmrel:member_id ?m .
  OPTIONAL { ?mem osmrel:member_pos ?mpos . }
  OPTIONAL { ?m geo:hasGeometry/geo:asWKT ?mgeom . }
  OPTIONAL { ?m osmkey:direction ?mdir . }
}"""

BOUNDARIES_SPARQL = """PREFIX osmkey: <https://www.openstreetmap.org/wiki/Key:>
PREFIX geo: <http://www.opengis.net/ont/geosparql#>
SELECT ?r ?iso ?wkt WHERE {
  ?r osmkey:boundary "administrative" .
  ?r osmkey:admin_level 2 .
  ?r osmkey:ISO3166-1 ?iso .
  FILTER(?iso IN ("CH", "LI", "FR", "DE"))
  ?r geo:hasGeometry/geo:asWKT ?wkt .
}"""

RULE_SHOW = ""
RULE_NO_WARNINGS = "w"
RULE_DANGER_ZONE = "z"
RULE_DANGER_ZONE_NO_WARNINGS = "x"
RULE_HIDE = "h"
_BOUNDARY_STRIP_DEG = 0.02
BORDER_SIMPLIFY_TOLERANCE_DEG = 0.002
BORDER_PAD_METERS = 250

CARDINAL_DIRECTIONS: dict[str, int] = {
    "n": 0,
    "north": 0,
    "nne": 23,
    "ne": 45,
    "ene": 68,
    "e": 90,
    "east": 90,
    "ese": 113,
    "se": 135,
    "sse": 158,
    "s": 180,
    "south": 180,
    "ssw": 203,
    "sw": 225,
    "wsw": 248,
    "w": 270,
    "west": 270,
    "wnw": 293,
    "nw": 315,
    "nnw": 338,
}

NATIONAL_MAXSPEEDS: dict[str, str] = {
    "at:urban": "50",
    "ch:urban": "50",
    "de:urban": "50",
    "fr:urban": "50",
    "it:urban": "50",
    "nl:urban": "50",
    "ru:urban": "60",
    "ru:rural": "90",
    "ru:motorway": "110",
}

OSM_ID_RE = re.compile(r"/(node|way|relation)/(\d+)>?$")
FLOAT_TOKEN_RE = r"[-+]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][-+]?\d+)?"
WKT_POINT_RE = re.compile(rf"^POINT\s*\(\s*({FLOAT_TOKEN_RE})\s+({FLOAT_TOKEN_RE})\s*\)$", re.I)
WKT_LINESTRING_RE = re.compile(r"^LINESTRING\s*\((.+)\)$", re.I)
DATATYPE_SUFFIX_RE = re.compile(r"\^\^<[^>]+>$")
NUM_SPEED_RE = re.compile(r"^(\d{1,3})(?:\s*(?:km/h|kmh|kph))?$", re.I)
MPH_SPEED_RE = re.compile(r"^(\d{1,3})\s*mph$", re.I)

MIN_TOTAL_CAMERAS = 50_000
MIN_TOTAL_RELATIONS = 10_000
MIN_HIDE_CAMERAS = 700
MIN_LIECHTENSTEIN_CAMERAS = 5
MIN_DANGER_ZONE_CAMERAS = 4_000
MIN_NO_WARNINGS_CAMERAS = 3_000
ANCHOR_BOXES: tuple[tuple[str, float, float, float, float, int], ...] = (
    ("Central Europe", 45.0, 5.0, 55.0, 15.0, 1_000),
    ("UK & Ireland", 50.0, -8.0, 58.0, 2.0, 500),
    ("North America", 25.0, -125.0, 50.0, -65.0, 500),
    ("South America", -38.0, -72.0, -5.0, -34.0, 500),
    ("Asia", 10.0, 50.0, 46.0, 146.0, 500),
    ("Oceania", -45.0, 110.0, -10.0, 180.0, 200),
    ("Africa", -35.0, -18.0, 37.0, 52.0, 20),
)
BORDER_POINT_CHECKS: tuple[tuple[str, float, float, str], ...] = (
    ("Basel (CH)", 47.5596, 7.5886, RULE_HIDE),
    ("Weil am Rhein (DE)", 47.5920, 7.6190, RULE_NO_WARNINGS),
    ("Saint-Louis (FR)", 47.5860, 7.5600, RULE_DANGER_ZONE),
    ("Geneva (CH)", 46.2044, 6.1432, RULE_HIDE),
    ("Annemasse (FR)", 46.1930, 6.2340, RULE_DANGER_ZONE),
    ("Chiasso (CH)", 45.8340, 9.0310, RULE_HIDE),
    ("Como (IT)", 45.8080, 9.0850, RULE_SHOW),
    ("Kreuzlingen (CH)", 47.6480, 9.1750, RULE_HIDE),
    ("Konstanz (DE)", 47.6630, 9.1750, RULE_NO_WARNINGS),
    ("Büsingen (DE enclave)", 47.6970, 8.6900, RULE_NO_WARNINGS),
    ("Campione d'Italia (IT enclave)", 45.9680, 8.9720, RULE_SHOW),
    ("Vaduz (LI)", 47.1410, 9.5210, RULE_HIDE),
    ("Feldkirch (AT)", 47.2370, 9.5980, RULE_SHOW),
    ("Strasbourg (FR)", 48.5730, 7.7520, RULE_DANGER_ZONE),
    ("Kehl (DE)", 48.5720, 7.8120, RULE_NO_WARNINGS),
    ("Lille (FR)", 50.6290, 3.0570, RULE_DANGER_ZONE),
    ("Kortrijk (BE)", 50.8280, 3.2650, RULE_SHOW),
    ("Cayenne (GF)", 4.9370, -52.3330, RULE_DANGER_ZONE),
    ("Saint-Denis (RE)", -20.8820, 55.4480, RULE_DANGER_ZONE),
)
BORDER_CAMERA_BOXES: tuple[tuple[str, float, float, float, float, str, int], ...] = (
    ("Basel (CH)", 47.50, 7.50, 47.62, 7.70, RULE_HIDE, 20),
    ("Basel (FR Saint-Louis)", 47.50, 7.50, 47.62, 7.70, RULE_DANGER_ZONE, 2),
    ("Basel (DE Weil)", 47.50, 7.50, 47.62, 7.70, RULE_NO_WARNINGS, 4),
    ("Geneva (CH)", 46.15, 6.05, 46.27, 6.26, RULE_HIDE, 50),
    ("Geneva (FR Annemasse)", 46.15, 6.05, 46.27, 6.26, RULE_DANGER_ZONE, 4),
    ("Chiasso (CH)", 45.80, 8.98, 45.87, 9.08, RULE_HIDE, 2),
    ("Chiasso (IT Como)", 45.80, 8.98, 45.87, 9.08, RULE_SHOW, 2),
    ("Kreuzlingen (CH)", 47.62, 9.13, 47.68, 9.22, RULE_HIDE, 4),
    ("Kreuzlingen (DE Konstanz)", 47.62, 9.13, 47.68, 9.22, RULE_NO_WARNINGS, 10),
    ("Strasbourg (FR)", 48.52, 7.68, 48.63, 7.83, RULE_DANGER_ZONE, 5),
    ("Strasbourg (DE Kehl)", 48.52, 7.68, 48.63, 7.83, RULE_NO_WARNINGS, 1),
    ("Lille (FR)", 50.58, 2.98, 50.70, 3.16, RULE_DANGER_ZONE, 15),
    ("Liechtenstein (LI)", 47.04, 9.46, 47.28, 9.64, RULE_HIDE, MIN_LIECHTENSTEIN_CAMERAS),
)


@dataclass(frozen=True)
class CameraNode:
    node_id: str
    lat: float
    lon: float
    maxspeed: str
    direction: str
    enforcement: str


@dataclass(frozen=True)
class RelationMember:
    role: str
    member_id: str
    member_kind: str
    geom_wkt: str
    direction: str
    pos: int | None = None


@dataclass(frozen=True)
class CameraRecord:
    camera_id: str
    lat: float
    lon: float
    kind: str  # "speed", "red_light", "speed_and_red_light", "average_speed"
    maxspeed: str
    direction: str  # "", "t:<deg>", or "n:<deg1>[,<deg2>]"
    end_lat: float | None = None
    end_lon: float | None = None
    rule: str = RULE_SHOW


@dataclass(frozen=True)
class IndexedRing:
    min_lon: float
    min_lat: float
    max_lon: float
    max_lat: float
    strips: dict[int, tuple[tuple[float, float, float, float], ...]]

    def contains(self, lon: float, lat: float) -> bool:
        if not (self.min_lon <= lon <= self.max_lon and self.min_lat <= lat <= self.max_lat):
            return False
        segs = self.strips.get(math.floor(lat / _BOUNDARY_STRIP_DEG))
        if not segs:
            return False
        inside = False
        for xi, yi, xj, yj in segs:
            if (yi > lat) != (yj > lat) and lon < (xj - xi) * (lat - yi) / (yj - yi) + xi:
                inside = not inside
        return inside


@dataclass(frozen=True)
class IndexedPolygon:
    outer: IndexedRing
    holes: tuple[IndexedRing, ...]

    def contains(self, lon: float, lat: float) -> bool:
        if not self.outer.contains(lon, lat):
            return False
        return not any(hole.contains(lon, lat) for hole in self.holes)


def unquote_tsv_cell(raw: str) -> str:
    s = DATATYPE_SUFFIX_RE.sub("", raw.strip()).strip()
    if len(s) >= 2 and s[0] == '"' and s[-1] == '"':
        s = s[1:-1]
    s = s.replace('\\"', '"').replace("\\t", " ").replace("\\n", " ").replace("\\r", " ")
    return re.sub(r"[\t\r\n]+", " ", s).strip()


def extract_osm_ref(raw: str) -> tuple[str, str] | None:
    s = raw.strip()
    m = OSM_ID_RE.search(s)
    if not m:
        return None
    return m.group(1), m.group(2)


def is_valid_point(lat: float, lon: float) -> bool:
    if not (math.isfinite(lat) and math.isfinite(lon)):
        return False
    if lat < -90.0 or lat > 90.0 or lon < -180.0 or lon > 180.0:
        return False
    if abs(lat) < 1e-6 and abs(lon) < 1e-6:
        return False
    return True


def parse_wkt_point(raw: str) -> tuple[float, float] | None:
    text = unquote_tsv_cell(raw)
    m = WKT_POINT_RE.match(text)
    if not m:
        return None
    lon = float(m.group(1))
    lat = float(m.group(2))
    return (lat, lon) if is_valid_point(lat, lon) else None


def haversine_meters(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    r = 6_371_000.0
    p1 = math.radians(lat1)
    p2 = math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2.0) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2.0) ** 2
    return 2.0 * r * math.asin(min(1.0, math.sqrt(a)))


def bearing_deg(lat1: float, lon1: float, lat2: float, lon2: float) -> int:
    p1 = math.radians(lat1)
    p2 = math.radians(lat2)
    dl = math.radians(lon2 - lon1)
    y = math.sin(dl) * math.cos(p2)
    x = math.cos(p1) * math.sin(p2) - math.sin(p1) * math.cos(p2) * math.cos(dl)
    return round(math.degrees(math.atan2(y, x))) % 360


def parse_wkt_endpoints(raw: str) -> tuple[tuple[float, float], tuple[float, float], tuple[float, float]] | None:
    """Returns `(start, midpoint, end)` for a POINT or LINESTRING WKT."""
    pt = parse_wkt_point(raw)
    if pt is not None:
        return pt, pt, pt
    text = unquote_tsv_cell(raw)
    m = WKT_LINESTRING_RE.match(text)
    if not m:
        return None
    pts: list[tuple[float, float]] = []
    for chunk in m.group(1).split(","):
        parts = chunk.strip().split()
        if len(parts) < 2:
            continue
        try:
            lon = float(parts[0])
            lat = float(parts[1])
        except ValueError:
            continue
        if is_valid_point(lat, lon):
            pts.append((lat, lon))
    if not pts:
        return None
    if len(pts) == 1:
        return pts[0], pts[0], pts[0]
    seg_lens = [haversine_meters(pts[i][0], pts[i][1], pts[i + 1][0], pts[i + 1][1]) for i in range(len(pts) - 1)]
    total = sum(seg_lens)
    if total <= 0.0:
        return pts[0], pts[len(pts) // 2], pts[-1]
    half = total / 2.0
    acc = 0.0
    mid = pts[len(pts) // 2]
    for i, seg in enumerate(seg_lens):
        if acc + seg >= half and seg > 0.0:
            t = (half - acc) / seg
            mid = (
                pts[i][0] + t * (pts[i + 1][0] - pts[i][0]),
                pts[i][1] + t * (pts[i + 1][1] - pts[i][1]),
            )
            break
        acc += seg
    return pts[0], mid, pts[-1]


def classify_enforcement(raw: str, fallback: str | None = None) -> str | None:
    cleaned = unquote_tsv_cell(raw).lower()
    if not cleaned:
        return fallback
    tokens = {tok.strip() for tok in re.split(r"[;,|]+", cleaned) if tok.strip()}
    if not tokens:
        return fallback
    has_avg = "average_speed" in tokens
    has_speed = any(tok in ("maxspeed", "speed", "speed_camera") for tok in tokens)
    has_red = any(tok in ("traffic_signals", "red_light_camera", "red_light") for tok in tokens)
    if has_avg:
        return "average_speed"
    if has_speed and has_red:
        return "speed_and_red_light"
    if has_red:
        return "red_light"
    if has_speed:
        return "speed"
    return None


def parse_direction_tag(raw: str) -> str:
    cleaned = unquote_tsv_cell(raw).lower()
    if not cleaned:
        return ""
    tokens = [tok.strip() for tok in re.split(r"[;,|]+", cleaned) if tok.strip()]
    if not tokens:
        return ""
    degs: list[int] = []
    for tok in tokens:
        if tok in ("both", "all", "forward", "backward", "clockwise", "anticlockwise", "none"):
            return ""
        if tok in CARDINAL_DIRECTIONS:
            deg = CARDINAL_DIRECTIONS[tok]
            if deg not in degs:
                degs.append(deg)
            continue
        try:
            val = float(tok)
        except ValueError:
            return ""
        if not (math.isfinite(val) and -360.0 <= val <= 360.0):
            return ""
        deg = round(val) % 360
        if deg not in degs:
            degs.append(deg)
    if not degs:
        return ""
    return "n:" + ",".join(str(d) for d in degs)


def normalize_maxspeed(raw: str) -> str:
    cleaned = unquote_tsv_cell(raw)
    if not cleaned:
        return ""
    lower = cleaned.lower()
    if lower in ("none", "signals", "variable", "unknown"):
        return ""
    if lower in NATIONAL_MAXSPEEDS:
        return NATIONAL_MAXSPEEDS[lower]
    if ";" in cleaned or "|" in cleaned:
        parts = [p.strip() for p in re.split(r"[;|]+", cleaned) if p.strip()]
        if not parts:
            return ""
        if len(parts) == 1:
            return normalize_maxspeed(parts[0])
        normalized_parts = [normalize_maxspeed(p) for p in parts]
        if any(not p for p in normalized_parts):
            return ""
        return normalized_parts[0] if len(set(normalized_parts)) == 1 else ""
    m_mph = MPH_SPEED_RE.match(cleaned)
    if m_mph:
        val = int(m_mph.group(1))
        return f"{val} mph" if 5 <= val <= 120 else ""
    m_kmh = NUM_SPEED_RE.match(cleaned)
    if m_kmh:
        val = int(m_kmh.group(1))
        return str(val) if 5 <= val <= 250 else ""
    return ""


def _parse_member_pos(raw: str) -> int | None:
    text = unquote_tsv_cell(raw)
    if not text:
        return None
    try:
        return int(text)
    except ValueError:
        return None


def _split_tsv_lines(tsv_text: str) -> list[str]:
    return [line.rstrip("\r") for line in tsv_text.split("\n")]


def _pick_deterministic(a: str, b: str) -> str:
    if not a:
        return b
    if not b:
        return a
    return min(a, b)


def parse_nodes_tsv(tsv_text: str) -> dict[str, CameraNode]:
    nodes: dict[str, CameraNode] = {}
    lines = _split_tsv_lines(tsv_text)
    if not lines or not lines[0].startswith("?n\t"):
        raise RuntimeError("Unexpected QLever nodes TSV header")
    for line in lines[1:]:
        if not line.strip():
            continue
        cols = line.split("\t")
        if len(cols) < 5:
            raise RuntimeError(f"Truncated QLever nodes TSV row (expected 5 columns, got {len(cols)})")
        ref = extract_osm_ref(cols[0])
        if ref is None or ref[0] != "node":
            continue
        pt = parse_wkt_point(cols[1])
        if pt is None:
            continue
        node_id = ref[1]
        maxspeed = normalize_maxspeed(cols[2])
        direction = parse_direction_tag(cols[3])
        enforcement = unquote_tsv_cell(cols[4])
        prev = nodes.get(node_id)
        if prev is None:
            nodes[node_id] = CameraNode(
                node_id=node_id,
                lat=pt[0],
                lon=pt[1],
                maxspeed=maxspeed,
                direction=direction,
                enforcement=enforcement,
            )
        else:
            nodes[node_id] = CameraNode(
                node_id=node_id,
                lat=prev.lat,
                lon=prev.lon,
                maxspeed=_pick_deterministic(prev.maxspeed, maxspeed),
                direction=_pick_deterministic(prev.direction, direction),
                enforcement=_pick_deterministic(prev.enforcement, enforcement),
            )
    return nodes


def parse_relations_tsv(tsv_text: str) -> dict[str, tuple[str, str, str, list[RelationMember]]]:
    rels: dict[str, tuple[str, str, str, list[RelationMember]]] = {}
    lines = _split_tsv_lines(tsv_text)
    if not lines or not lines[0].startswith("?r\t"):
        raise RuntimeError("Unexpected QLever relations TSV header")
    for line in lines[1:]:
        if not line.strip():
            continue
        cols = line.split("\t")
        if len(cols) < 9:
            raise RuntimeError(f"Truncated QLever relations TSV row (expected 9 columns, got {len(cols)})")
        r_ref = extract_osm_ref(cols[0])
        m_ref = extract_osm_ref(cols[5])
        if r_ref is None or r_ref[0] != "relation" or m_ref is None:
            continue
        rel_id = r_ref[1]
        enf = unquote_tsv_cell(cols[1])
        maxspeed = normalize_maxspeed(cols[2])
        rdir = parse_direction_tag(cols[3])
        role = unquote_tsv_cell(cols[4]).lower()
        m_kind, m_id = m_ref
        member = RelationMember(
            role=role,
            member_id=m_id,
            member_kind=m_kind,
            geom_wkt=cols[6],
            direction=parse_direction_tag(cols[7]),
            pos=_parse_member_pos(cols[8]),
        )
        if rel_id not in rels:
            rels[rel_id] = (enf, maxspeed, rdir, [member])
        else:
            prev_enf, prev_ms, prev_rdir, members = rels[rel_id]
            members.append(member)
            rels[rel_id] = (
                _pick_deterministic(prev_enf, enf),
                _pick_deterministic(prev_ms, maxspeed),
                _pick_deterministic(prev_rdir, rdir),
                members,
            )
    return rels


def _ordered_members(members: list[RelationMember]) -> tuple[list[RelationMember], bool]:
    has_positions = all(m.pos is not None for m in members)
    if has_positions:
        return (
            sorted(
                members,
                key=lambda m: (m.pos if m.pos is not None else 0, m.role, m.member_kind, m.member_id, m.geom_wkt, m.direction),
            ),
            True,
        )
    return (
        sorted(members, key=lambda m: (m.role, m.member_kind, m.member_id, m.geom_wkt, m.direction)),
        False,
    )


def _first_anchor_member(
    members: list[RelationMember],
    role: str,
) -> tuple[RelationMember, tuple[tuple[float, float], tuple[float, float], tuple[float, float]]] | None:
    for m in members:
        if m.role == role:
            parsed = parse_wkt_endpoints(m.geom_wkt)
            if parsed is not None:
                return m, parsed
    return None


def _all_anchors(
    members: list[RelationMember],
    role: str,
) -> list[tuple[tuple[float, float], tuple[float, float], tuple[float, float]]]:
    out = []
    for m in members:
        if m.role == role:
            parsed = parse_wkt_endpoints(m.geom_wkt)
            if parsed is not None:
                out.append(parsed)
    return out


def _record_rank(rec: CameraRecord) -> tuple[int, int, int, str]:
    return (
        1 if rec.camera_id.startswith("r:") else 0,
        1 if rec.maxspeed else 0,
        1 if rec.end_lat is not None else 0,
        rec.camera_id,
    )


def _checked_date(raw: str | None) -> str:
    if raw is None:
        return dt.datetime.now(dt.timezone.utc).date().isoformat()
    if not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", raw):
        raise RuntimeError(f"Invalid --date {raw!r}: expected YYYY-MM-DD")
    try:
        return dt.date.fromisoformat(raw).isoformat()
    except ValueError as exc:
        raise RuntimeError(f"Invalid --date {raw!r}: expected YYYY-MM-DD") from exc


def merge_nodes_and_relations(
    nodes: dict[str, CameraNode],
    rels: dict[str, tuple[str, str, str, list[RelationMember]]],
) -> list[CameraRecord]:
    records: list[CameraRecord] = []
    covered_node_ids: set[str] = set()

    for rel_id, (enf, rel_maxspeed, rel_dir, raw_members) in sorted(rels.items(), key=lambda kv: (int(kv[0]), kv[0])):
        kind = classify_enforcement(enf)
        if kind is None:
            continue

        members, has_member_order = _ordered_members(raw_members)
        from_pair = _first_anchor_member(members, "from")
        from_member = from_pair[0] if from_pair is not None else None
        from_anc = from_pair[1] if from_pair is not None else None
        to_pair = _first_anchor_member(members, "to")
        to_member = to_pair[0] if to_pair is not None else None
        to_anc = to_pair[1] if to_pair is not None else None
        force_ancs = _all_anchors(members, "force")
        device_ancs = _all_anchors(members, "device")
        section_ancs = _all_anchors(members, "section")

        device_nodes = [
            m
            for m in members
            if m.role in ("device", "force") and m.member_kind == "node" and parse_wkt_endpoints(m.geom_wkt) is not None
        ]
        inherited_speed = rel_maxspeed
        inherited_dir = rel_dir

        def _inherit_member_tags(member_list: list[RelationMember], inherit_direction: bool) -> None:
            nonlocal inherited_speed, inherited_dir
            for m in member_list:
                if inherit_direction and not inherited_dir and m.direction:
                    inherited_dir = m.direction
                node = nodes.get(m.member_id)
                if node is not None:
                    if not inherited_speed and node.maxspeed:
                        inherited_speed = node.maxspeed
                    if inherit_direction and not inherited_dir and node.direction:
                        inherited_dir = node.direction

        _inherit_member_tags(device_nodes, inherit_direction=True)

        start_pt: tuple[float, float] | None = None
        end_pt: tuple[float, float] | None = None
        travel_bearing: int | None = None
        extra_covered_nodes: list[RelationMember] = []

        if kind == "average_speed":
            used_from_member: RelationMember | None = None
            used_to_member: RelationMember | None = None
            if from_anc is not None:
                start_pt = from_anc[1]
                used_from_member = from_member
            elif has_member_order and device_ancs:
                start_pt = device_ancs[0][1]
            elif force_ancs:
                start_pt = force_ancs[0][1]
            elif device_ancs:
                ordered_devices = sorted(device_ancs, key=lambda a: (a[1][0], a[1][1]))
                start_pt = ordered_devices[0][1]
            elif has_member_order and section_ancs:
                start_pt = section_ancs[0][0]
            elif section_ancs:
                ordered_sections = sorted(section_ancs, key=lambda a: (a[0][0], a[0][1]))
                start_pt = ordered_sections[0][0]

            if start_pt is None:
                continue

            end_candidate: tuple[float, float] | None = None
            candidate_to_member: RelationMember | None = None
            if to_anc is not None:
                end_candidate = to_anc[1]
                candidate_to_member = to_member
            elif from_anc is not None and device_ancs:
                end_candidate = max(
                    (a[1] for a in device_ancs),
                    key=lambda pt: (haversine_meters(start_pt[0], start_pt[1], pt[0], pt[1]), pt[0], pt[1]),
                )
            elif has_member_order and len(device_ancs) >= 2:
                end_candidate = device_ancs[-1][1]
            elif not has_member_order and len(device_ancs) >= 2:
                ordered_devices = sorted(device_ancs, key=lambda a: (a[1][0], a[1][1]))
                end_candidate = ordered_devices[-1][1]
            elif has_member_order and section_ancs:
                end_candidate = section_ancs[-1][2]

            if end_candidate is not None and haversine_meters(start_pt[0], start_pt[1], end_candidate[0], end_candidate[1]) >= 50.0:
                end_pt = end_candidate
                used_to_member = candidate_to_member
                if from_anc and to_anc:
                    travel_bearing = bearing_deg(start_pt[0], start_pt[1], end_pt[0], end_pt[1])
            elif from_anc and to_anc and haversine_meters(from_anc[1][0], from_anc[1][1], to_anc[1][0], to_anc[1][1]) >= 3.0:
                travel_bearing = bearing_deg(from_anc[1][0], from_anc[1][1], to_anc[1][0], to_anc[1][1])

            # Cover only the `from`/`to` camera nodes actually emitted in this relation record so extra
            # `from`/`to` nodes (or an unemitted `< 50 m` `to` node) stay standalone cameras and never lend tags.
            used_from_nodes = (
                [used_from_member] if used_from_member is not None and used_from_member.member_kind == "node" else []
            )
            used_to_nodes = (
                [used_to_member] if used_to_member is not None and used_to_member.member_kind == "node" else []
            )
            _inherit_member_tags(used_from_nodes, inherit_direction=True)
            _inherit_member_tags(used_to_nodes, inherit_direction=False)
            extra_covered_nodes = used_from_nodes + used_to_nodes
        else:
            start_pt = (
                force_ancs[0][1]
                if force_ancs
                else (device_ancs[0][1] if device_ancs else (from_anc[1] if from_anc else None))
            )
            if start_pt is None:
                continue
            if not force_ancs and not device_ancs and from_member is not None and from_member.member_kind == "node":
                extra_covered_nodes = [from_member]
                _inherit_member_tags(extra_covered_nodes, inherit_direction=True)
            if from_anc and to_anc and haversine_meters(from_anc[1][0], from_anc[1][1], to_anc[1][0], to_anc[1][1]) >= 3.0:
                travel_bearing = bearing_deg(from_anc[1][0], from_anc[1][1], to_anc[1][0], to_anc[1][1])
            elif from_anc and haversine_meters(from_anc[1][0], from_anc[1][1], start_pt[0], start_pt[1]) >= 3.0:
                travel_bearing = bearing_deg(from_anc[1][0], from_anc[1][1], start_pt[0], start_pt[1])
            elif to_anc and haversine_meters(start_pt[0], start_pt[1], to_anc[1][0], to_anc[1][1]) >= 3.0:
                travel_bearing = bearing_deg(start_pt[0], start_pt[1], to_anc[1][0], to_anc[1][1])

        for m in device_nodes:
            covered_node_ids.add(m.member_id)
        for m in extra_covered_nodes:
            covered_node_ids.add(m.member_id)

        direction = f"t:{travel_bearing}" if travel_bearing is not None else inherited_dir
        records.append(
            CameraRecord(
                camera_id=f"r:{rel_id}",
                lat=start_pt[0],
                lon=start_pt[1],
                kind=kind,
                maxspeed=inherited_speed,
                direction=direction,
                end_lat=end_pt[0] if end_pt else None,
                end_lon=end_pt[1] if end_pt else None,
            )
        )

    for node_id, node in sorted(nodes.items(), key=lambda kv: (int(kv[0]), kv[0])):
        if node_id in covered_node_ids:
            continue
        kind = classify_enforcement(node.enforcement, fallback="speed")
        if kind is None:
            continue
        records.append(
            CameraRecord(
                camera_id=f"n:{node_id}",
                lat=node.lat,
                lon=node.lon,
                kind=kind,
                maxspeed=node.maxspeed,
                direction=node.direction,
            )
        )

    deduped: dict[tuple[str, str, str, str, str, str], CameraRecord] = {}
    for rec in records:
        end_lat_key = f"{rec.end_lat:.5f}" if rec.end_lat is not None else ""
        end_lon_key = f"{rec.end_lon:.5f}" if rec.end_lon is not None else ""
        key = (f"{rec.lat:.5f}", f"{rec.lon:.5f}", rec.kind, rec.direction, end_lat_key, end_lon_key)
        prev = deduped.get(key)
        if prev is None or _record_rank(rec) > _record_rank(prev):
            deduped[key] = rec

    return sorted(
        deduped.values(),
        key=lambda r: (
            round(r.lat, 5),
            round(r.lon, 5),
            r.kind,
            r.direction,
            round(r.end_lat, 5) if r.end_lat is not None else -999.0,
            round(r.end_lon, 5) if r.end_lon is not None else -999.0,
            r.camera_id,
        ),
    )


def validate_cameras(
    records: list[CameraRecord],
    boundaries: dict[str, list[IndexedPolygon]] | None = None,
) -> None:
    if len(records) < MIN_TOTAL_CAMERAS:
        raise RuntimeError(f"Expected >= {MIN_TOTAL_CAMERAS} cameras worldwide, got {len(records)}")
    emitted_relations = sum(1 for r in records if r.camera_id.startswith("r:"))
    if emitted_relations < MIN_TOTAL_RELATIONS:
        raise RuntimeError(f"Expected >= {MIN_TOTAL_RELATIONS} emitted relation cameras, got {emitted_relations}")
    for name, south, west, north, east, min_count in ANCHOR_BOXES:
        cnt = sum(1 for r in records if south <= r.lat <= north and west <= r.lon <= east)
        if cnt < min_count:
            raise RuntimeError(f"Anchor check failed for {name}: expected >= {min_count}, got {cnt}")
    hide_count = sum(1 for r in records if r.rule == RULE_HIDE)
    if hide_count < MIN_HIDE_CAMERAS:
        raise RuntimeError(f"Expected >= {MIN_HIDE_CAMERAS} hidden cameras (CH+LI), got {hide_count}")
    danger_count = sum(1 for r in records if r.rule == RULE_DANGER_ZONE)
    if danger_count < MIN_DANGER_ZONE_CAMERAS:
        raise RuntimeError(f"Expected >= {MIN_DANGER_ZONE_CAMERAS} danger-zone cameras (FR), got {danger_count}")
    no_warnings_count = sum(1 for r in records if r.rule == RULE_NO_WARNINGS)
    if no_warnings_count < MIN_NO_WARNINGS_CAMERAS:
        raise RuntimeError(
            f"Expected >= {MIN_NO_WARNINGS_CAMERAS} no-warnings cameras (DE), got {no_warnings_count}"
        )
    if boundaries is not None:
        for name, lat, lon, expected_rule in BORDER_POINT_CHECKS:
            got = rule_for_point(lat, lon, boundaries)
            if got != expected_rule:
                raise RuntimeError(f"Border point check failed for {name}: expected {expected_rule!r}, got {got!r}")
    for name, south, west, north, east, expected_rule, min_count in BORDER_CAMERA_BOXES:
        cnt = sum(
            1 for r in records if r.rule == expected_rule and south <= r.lat <= north and west <= r.lon <= east
        )
        if cnt < min_count:
            raise RuntimeError(
                f"Border camera check failed for {name} ({expected_rule!r}): expected >= {min_count}, got {cnt}"
            )


def _split_top_paren_groups(text: str) -> list[str]:
    groups: list[str] = []
    depth = 0
    start: int | None = None
    for idx, ch in enumerate(text):
        if ch == "(":
            if depth == 0:
                start = idx
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0 and start is not None:
                groups.append(text[start + 1 : idx])
                start = None
    return groups


def _parse_ring_points(raw: str) -> list[tuple[float, float]]:
    pts: list[tuple[float, float]] = []
    for chunk in raw.split(","):
        parts = chunk.strip().split()
        if len(parts) < 2:
            continue
        try:
            lon = float(parts[0])
            lat = float(parts[1])
        except ValueError:
            continue
        if not (math.isfinite(lat) and math.isfinite(lon)):
            continue
        pts.append((lon, lat))
    return pts


def _build_indexed_ring_from_pts(pts: list[tuple[float, float]]) -> IndexedRing | None:
    if len(pts) < 3:
        return None
    min_lon = min_lat = float("inf")
    max_lon = max_lat = float("-inf")
    for lon, lat in pts:
        if lon < min_lon:
            min_lon = lon
        if lon > max_lon:
            max_lon = lon
        if lat < min_lat:
            min_lat = lat
        if lat > max_lat:
            max_lat = lat
    strips_mut: dict[int, list[tuple[float, float, float, float]]] = {}
    n = len(pts)
    for i in range(n):
        x1, y1 = pts[i]
        x2, y2 = pts[(i + 1) % n]
        if y1 == y2:
            continue
        lo, hi = (y1, y2) if y1 < y2 else (y2, y1)
        b0 = math.floor(lo / _BOUNDARY_STRIP_DEG)
        b1 = math.floor(hi / _BOUNDARY_STRIP_DEG)
        seg = (x1, y1, x2, y2)
        for b in range(b0, b1 + 1):
            strips_mut.setdefault(b, []).append(seg)
    strips = {b: tuple(segs) for b, segs in strips_mut.items()}
    return IndexedRing(min_lon, min_lat, max_lon, max_lat, strips)


def parse_wkt_ring_polygons(
    raw: str,
) -> list[tuple[list[tuple[float, float]], list[list[tuple[float, float]]]]]:
    text = unquote_tsv_cell(raw)
    upper = text.upper()
    if upper.startswith("POLYGON"):
        open_idx = text.find("(")
        close_idx = text.rfind(")")
        if open_idx < 0 or close_idx <= open_idx:
            return []
        rings = [
            pts
            for g in _split_top_paren_groups(text[open_idx + 1 : close_idx])
            if len(pts := _parse_ring_points(g)) >= 3
        ]
        return [(rings[0], rings[1:])] if rings else []
    if upper.startswith("MULTIPOLYGON"):
        open_idx = text.find("(")
        close_idx = text.rfind(")")
        if open_idx < 0 or close_idx <= open_idx:
            return []
        polys: list[tuple[list[tuple[float, float]], list[list[tuple[float, float]]]]] = []
        for poly_group in _split_top_paren_groups(text[open_idx + 1 : close_idx]):
            rings = [
                pts
                for g in _split_top_paren_groups(poly_group)
                if len(pts := _parse_ring_points(g)) >= 3
            ]
            if rings:
                polys.append((rings[0], rings[1:]))
        return polys
    if upper.startswith("GEOMETRYCOLLECTION"):
        open_idx = text.find("(")
        close_idx = text.rfind(")")
        if open_idx < 0 or close_idx <= open_idx:
            return []
        inner = text[open_idx + 1 : close_idx]
        polys = []
        # Split top-level geometries outside parentheses.
        depth = 0
        start = 0
        for idx, ch in enumerate(inner):
            if ch == "(":
                depth += 1
            elif ch == ")":
                depth -= 1
            elif ch == "," and depth == 0:
                polys.extend(parse_wkt_ring_polygons(inner[start:idx]))
                start = idx + 1
        polys.extend(parse_wkt_ring_polygons(inner[start:]))
        return polys
    return []


def parse_wkt_polygons(raw: str) -> list[IndexedPolygon]:
    out: list[IndexedPolygon] = []
    for outer_pts, hole_pts_list in parse_wkt_ring_polygons(raw):
        outer = _build_indexed_ring_from_pts(outer_pts)
        if outer is None:
            continue
        holes = tuple(h for h_pts in hole_pts_list if (h := _build_indexed_ring_from_pts(h_pts)) is not None)
        out.append(IndexedPolygon(outer, holes))
    return out


def parse_boundaries_tsv(tsv_text: str) -> dict[str, list[IndexedPolygon]]:
    lines = _split_tsv_lines(tsv_text)
    if not lines or not lines[0].startswith("?r\t?iso\t?wkt"):
        raise RuntimeError("Unexpected QLever boundaries TSV header")
    by_iso: dict[str, list[IndexedPolygon]] = {}
    for line in lines[1:]:
        if not line.strip():
            continue
        cols = line.split("\t", 2)
        if len(cols) < 3:
            raise RuntimeError(f"Truncated QLever boundaries TSV row (expected 3 columns, got {len(cols)})")
        iso = unquote_tsv_cell(cols[1]).upper()
        if not iso:
            continue
        polys = parse_wkt_polygons(cols[2])
        if polys:
            by_iso.setdefault(iso, []).extend(polys)
    return by_iso


def parse_boundaries_rings_tsv(
    tsv_text: str,
) -> dict[str, list[tuple[list[tuple[float, float]], list[list[tuple[float, float]]]]]]:
    lines = _split_tsv_lines(tsv_text)
    if not lines or not lines[0].startswith("?r\t?iso\t?wkt"):
        raise RuntimeError("Unexpected QLever boundaries TSV header")
    by_iso: dict[str, list[tuple[list[tuple[float, float]], list[list[tuple[float, float]]]]]] = {}
    for line in lines[1:]:
        if not line.strip():
            continue
        cols = line.split("\t", 2)
        if len(cols) < 3:
            raise RuntimeError(f"Truncated QLever boundaries TSV row (expected 3 columns, got {len(cols)})")
        iso = unquote_tsv_cell(cols[1]).upper()
        if not iso:
            continue
        polys = parse_wkt_ring_polygons(cols[2])
        if polys:
            by_iso.setdefault(iso, []).extend(polys)
    return by_iso


def _douglas_peucker(pts: list[tuple[float, float]], tol: float) -> list[tuple[float, float]]:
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


def simplify_border_ring(
    raw_pts: list[tuple[float, float]],
    tol: float = BORDER_SIMPLIFY_TOLERANCE_DEG,
) -> list[tuple[float, float]] | None:
    if len(raw_pts) < 3:
        return None
    pts = raw_pts[:-1] if len(raw_pts) > 1 and raw_pts[0] == raw_pts[-1] else list(raw_pts)
    if len(pts) < 3:
        return None
    simplified = _douglas_peucker(pts + [pts[0]], tol)
    if len(simplified) >= 2 and simplified[0] == simplified[-1]:
        simplified = simplified[:-1]
    deduped: list[tuple[float, float]] = []
    for x, y in simplified:
        rx = round(x, 4)
        ry = round(y, 4)
        if not deduped or deduped[-1] != (rx, ry):
            deduped.append((rx, ry))
    if len(deduped) > 1 and deduped[0] == deduped[-1]:
        deduped.pop()
    if len(deduped) < 3:
        return None
    return deduped


def serialize_borders_tsv(
    boundaries_rings: dict[str, list[tuple[list[tuple[float, float]], list[list[tuple[float, float]]]]]],
    checked_date: str,
    tol: float = BORDER_SIMPLIFY_TOLERANCE_DEG,
    pad_meters: int = BORDER_PAD_METERS,
) -> str:
    lines = [f"#\t{checked_date}\t{pad_meters}"]
    for iso in ("CH", "LI", "DE", "FR"):
        for outer_pts, hole_pts_list in boundaries_rings.get(iso, ()):
            outer = simplify_border_ring(outer_pts, tol=tol)
            if outer is None:
                continue
            xs = [p[0] for p in outer]
            ys = [p[1] for p in outer]
            lines.append(f"B\t{iso}\t{min(xs):.4f},{min(ys):.4f},{max(xs):.4f},{max(ys):.4f}")
            lines.append("O\t" + ";".join(f"{x:.4f},{y:.4f}" for x, y in outer))
            for h_pts in hole_pts_list:
                hole = simplify_border_ring(h_pts, tol=tol)
                if hole is not None:
                    lines.append("H\t" + ";".join(f"{x:.4f},{y:.4f}" for x, y in hole))
    return "\n".join(lines) + "\n"


def validate_boundaries(boundaries: dict[str, list[IndexedPolygon]]) -> None:
    for iso in ("CH", "LI", "FR", "DE"):
        if not boundaries.get(iso):
            raise RuntimeError(f"Missing QLever country boundary polygons for {iso}")


def _in_country(lat: float, lon: float, polys: list[IndexedPolygon]) -> bool:
    return any(poly.contains(lon, lat) for poly in polys)


def rule_for_point(lat: float, lon: float, boundaries: dict[str, list[IndexedPolygon]]) -> str:
    if _in_country(lat, lon, boundaries.get("CH", ())) or _in_country(lat, lon, boundaries.get("LI", ())):
        return RULE_HIDE
    in_fr = _in_country(lat, lon, boundaries.get("FR", ()))
    in_de = _in_country(lat, lon, boundaries.get("DE", ()))
    if in_fr and in_de:
        return RULE_DANGER_ZONE_NO_WARNINGS
    if in_fr:
        return RULE_DANGER_ZONE
    if in_de:
        return RULE_NO_WARNINGS
    return RULE_SHOW


def combine_rules(a: str, b: str) -> str:
    if RULE_HIDE in (a, b):
        return RULE_HIDE
    if RULE_DANGER_ZONE_NO_WARNINGS in (a, b):
        return RULE_DANGER_ZONE_NO_WARNINGS
    if (a == RULE_NO_WARNINGS and b == RULE_DANGER_ZONE) or (a == RULE_DANGER_ZONE and b == RULE_NO_WARNINGS):
        return RULE_DANGER_ZONE_NO_WARNINGS
    return a or b


stricter_rule = combine_rules


def apply_country_rules(
    records: list[CameraRecord],
    boundaries: dict[str, list[IndexedPolygon]],
) -> list[CameraRecord]:
    if not boundaries:
        return records
    out: list[CameraRecord] = []
    for rec in records:
        rule = rule_for_point(rec.lat, rec.lon, boundaries)
        if rec.end_lat is not None and rec.end_lon is not None:
            rule = combine_rules(rule, rule_for_point(rec.end_lat, rec.end_lon, boundaries))
        out.append(
            CameraRecord(
                camera_id=rec.camera_id,
                lat=rec.lat,
                lon=rec.lon,
                kind=rec.kind,
                maxspeed=rec.maxspeed,
                direction=rec.direction,
                end_lat=rec.end_lat,
                end_lon=rec.end_lon,
                rule=rule,
            )
        )
    return out


def serialize_cameras_tsv(records: list[CameraRecord], checked_date: str) -> str:
    lines = [f"#\t{checked_date}\t{len(records)}"]
    for rec in records:
        end_lat = f"{rec.end_lat:.5f}" if rec.end_lat is not None else ""
        end_lon = f"{rec.end_lon:.5f}" if rec.end_lon is not None else ""
        lines.append(
            f"C\t{rec.camera_id}\t{rec.lat:.5f}\t{rec.lon:.5f}\t{rec.kind}\t"
            f"{rec.maxspeed}\t{rec.direction}\t{end_lat}\t{end_lon}\t{rec.rule}"
        )
    return "\n".join(lines) + "\n"


def write_gzip_utf8(out_path: pathlib.Path, content: str) -> None:
    out_path.parent.mkdir(parents=True, exist_ok=True)
    compressed = gzip.compress(content.encode("utf-8"), compresslevel=9, mtime=0)
    tmp = out_path.with_suffix(out_path.suffix + ".tmp")
    tmp.write_bytes(compressed)
    tmp.replace(out_path)


def fetch_qlever_tsv(sparql: str, timeout: int = 120) -> str:
    url = f"{QLEVER_OSM_PLANET_URL}?{urllib.parse.urlencode({'query': sparql})}"
    req = urllib.request.Request(
        url,
        headers={
            "Accept": "text/tab-separated-values",
            "User-Agent": USER_AGENT,
        },
    )
    chunks: list[bytes] = []
    total = 0
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        content_length_hdr = resp.headers.get("Content-Length") if resp.headers else None
        expected_length: int | None = None
        if content_length_hdr is not None:
            try:
                expected_length = int(content_length_hdr.strip())
            except ValueError as exc:
                raise RuntimeError(f"Invalid QLever Content-Length: {content_length_hdr!r}") from exc
            if expected_length < 0:
                raise RuntimeError(f"Invalid QLever Content-Length: {expected_length}")
            if expected_length > MAX_PAYLOAD_BYTES:
                raise RuntimeError(f"QLever payload exceeded {MAX_PAYLOAD_BYTES} bytes")
        while True:
            remaining = (MAX_PAYLOAD_BYTES + 1) - total
            if remaining <= 0:
                break
            chunk = resp.read(min(65536, remaining))
            if not chunk:
                break
            chunks.append(chunk)
            total += len(chunk)
        if total > MAX_PAYLOAD_BYTES:
            raise RuntimeError(f"QLever payload exceeded {MAX_PAYLOAD_BYTES} bytes")
        raw = b"".join(chunks)
        if expected_length is not None and len(raw) != expected_length:
            raise RuntimeError(f"Truncated QLever TSV response: got {len(raw)} of {expected_length} bytes")
        remaining_len = getattr(resp, "length", None)
        if remaining_len not in (None, 0):
            raise RuntimeError(f"Truncated QLever TSV response: {remaining_len} unread bytes remaining")
    if not raw.endswith(b"\n"):
        raise RuntimeError("Truncated QLever TSV response: missing trailing newline")
    return raw.decode("utf-8")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--out",
        type=pathlib.Path,
        default=pathlib.Path("androidApp/src/main/assets/routing/cameras.tsv.gz"),
    )
    parser.add_argument("--borders-out", type=pathlib.Path)
    parser.add_argument("--date")
    parser.add_argument("--nodes-tsv", type=pathlib.Path)
    parser.add_argument("--rels-tsv", type=pathlib.Path)
    parser.add_argument("--boundaries-tsv", type=pathlib.Path)
    parser.add_argument("--skip-validate", action="store_true")
    args = parser.parse_args(argv)
    checked_date = _checked_date(args.date)

    nodes_tsv = args.nodes_tsv.read_text("utf-8") if args.nodes_tsv else fetch_qlever_tsv(NODES_SPARQL)
    rels_tsv = args.rels_tsv.read_text("utf-8") if args.rels_tsv else fetch_qlever_tsv(RELS_SPARQL)
    boundaries_tsv: str | None = None
    if args.boundaries_tsv is not None:
        boundaries_tsv = args.boundaries_tsv.read_text("utf-8")
    elif args.nodes_tsv is None and args.rels_tsv is None:
        boundaries_tsv = fetch_qlever_tsv(BOUNDARIES_SPARQL)
    boundaries: dict[str, list[IndexedPolygon]] | None = None
    if boundaries_tsv is not None:
        boundaries = parse_boundaries_tsv(boundaries_tsv)
        validate_boundaries(boundaries)

    nodes = parse_nodes_tsv(nodes_tsv)
    rels = parse_relations_tsv(rels_tsv)
    records = merge_nodes_and_relations(nodes, rels)
    if boundaries is not None:
        records = apply_country_rules(records, boundaries)
    if not args.skip_validate:
        validate_cameras(records, boundaries=boundaries)

    tsv = serialize_cameras_tsv(records, checked_date)
    write_gzip_utf8(args.out, tsv)
    print(
        f"Wrote {len(records)} fixed cameras from {len(nodes)} nodes and {len(rels)} relations "
        f"({args.out.stat().st_size} bytes gz, {len(tsv.encode('utf-8'))} bytes raw) to {args.out}"
    )
    borders_out = args.borders_out
    if borders_out is None and args.nodes_tsv is None and args.rels_tsv is None and args.boundaries_tsv is None:
        borders_out = args.out.parent / "camera-borders.tsv.gz"
    if borders_out is not None and boundaries_tsv is not None:
        rings = parse_boundaries_rings_tsv(boundaries_tsv)
        borders_tsv = serialize_borders_tsv(rings, checked_date)
        write_gzip_utf8(borders_out, borders_tsv)
        print(
            f"Wrote simplified country borders ({borders_out.stat().st_size} bytes gz, "
            f"{len(borders_tsv.encode('utf-8'))} bytes raw) to {borders_out}"
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
