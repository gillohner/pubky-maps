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

Outputs gzipped TSV:
  #\t<checked_date>\t<count>
  C\t<id>\t<lat>\t<lon>\t<kind>\t<maxspeed>\t<dir>\t<end_lat>\t<end_lon>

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
ANCHOR_BOXES: tuple[tuple[str, float, float, float, float, int], ...] = (
    ("Central Europe", 45.0, 5.0, 55.0, 15.0, 1_000),
    ("UK & Ireland", 50.0, -8.0, 58.0, 2.0, 500),
    ("North America", 25.0, -125.0, 50.0, -65.0, 500),
    ("South America", -38.0, -72.0, -5.0, -34.0, 500),
    ("Asia", 10.0, 50.0, 46.0, 146.0, 500),
    ("Oceania", -45.0, 110.0, -10.0, 180.0, 200),
    ("Africa", -35.0, -18.0, 37.0, 52.0, 20),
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
        to_anc = to_pair[1] if to_pair is not None else None
        force_ancs = _all_anchors(members, "force")
        device_ancs = _all_anchors(members, "device")
        section_ancs = _all_anchors(members, "section")

        device_nodes = [m for m in members if m.role in ("device", "force") and m.member_kind == "node"]
        inherited_speed = rel_maxspeed
        inherited_dir = rel_dir
        for m in device_nodes:
            if not inherited_dir and m.direction:
                inherited_dir = m.direction
            node = nodes.get(m.member_id)
            if node is not None:
                if not inherited_speed and node.maxspeed:
                    inherited_speed = node.maxspeed
                if not inherited_dir and node.direction:
                    inherited_dir = node.direction

        start_pt: tuple[float, float] | None = None
        end_pt: tuple[float, float] | None = None
        travel_bearing: int | None = None
        extra_covered_nodes: list[RelationMember] = []

        if kind == "average_speed":
            if from_anc is not None:
                start_pt = from_anc[1]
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
            if to_anc is not None:
                end_candidate = to_anc[1]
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
                if from_anc and to_anc:
                    travel_bearing = bearing_deg(start_pt[0], start_pt[1], end_pt[0], end_pt[1])
            elif from_anc and to_anc and haversine_meters(from_anc[1][0], from_anc[1][1], to_anc[1][0], to_anc[1][1]) >= 3.0:
                travel_bearing = bearing_deg(from_anc[1][0], from_anc[1][1], to_anc[1][0], to_anc[1][1])

            extra_covered_nodes = [m for m in members if m.role in ("from", "to") and m.member_kind == "node"]
            for m in extra_covered_nodes:
                node = nodes.get(m.member_id)
                if node is not None and not inherited_speed and node.maxspeed:
                    inherited_speed = node.maxspeed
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
                if not inherited_dir and from_member.direction:
                    inherited_dir = from_member.direction
                node = nodes.get(from_member.member_id)
                if node is not None:
                    if not inherited_speed and node.maxspeed:
                        inherited_speed = node.maxspeed
                    if not inherited_dir and node.direction:
                        inherited_dir = node.direction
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


def validate_cameras(records: list[CameraRecord]) -> None:
    if len(records) < MIN_TOTAL_CAMERAS:
        raise RuntimeError(f"Expected >= {MIN_TOTAL_CAMERAS} cameras worldwide, got {len(records)}")
    emitted_relations = sum(1 for r in records if r.camera_id.startswith("r:"))
    if emitted_relations < MIN_TOTAL_RELATIONS:
        raise RuntimeError(f"Expected >= {MIN_TOTAL_RELATIONS} emitted relation cameras, got {emitted_relations}")
    for name, south, west, north, east, min_count in ANCHOR_BOXES:
        cnt = sum(1 for r in records if south <= r.lat <= north and west <= r.lon <= east)
        if cnt < min_count:
            raise RuntimeError(f"Anchor check failed for {name}: expected >= {min_count}, got {cnt}")


def serialize_cameras_tsv(records: list[CameraRecord], checked_date: str) -> str:
    lines = [f"#\t{checked_date}\t{len(records)}"]
    for rec in records:
        end_lat = f"{rec.end_lat:.5f}" if rec.end_lat is not None else ""
        end_lon = f"{rec.end_lon:.5f}" if rec.end_lon is not None else ""
        lines.append(
            f"C\t{rec.camera_id}\t{rec.lat:.5f}\t{rec.lon:.5f}\t{rec.kind}\t"
            f"{rec.maxspeed}\t{rec.direction}\t{end_lat}\t{end_lon}"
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
    parser.add_argument("--date", default=dt.datetime.now(dt.timezone.utc).date().isoformat())
    parser.add_argument("--nodes-tsv", type=pathlib.Path)
    parser.add_argument("--rels-tsv", type=pathlib.Path)
    parser.add_argument("--skip-validate", action="store_true")
    args = parser.parse_args(argv)

    nodes_tsv = args.nodes_tsv.read_text("utf-8") if args.nodes_tsv else fetch_qlever_tsv(NODES_SPARQL)
    rels_tsv = args.rels_tsv.read_text("utf-8") if args.rels_tsv else fetch_qlever_tsv(RELS_SPARQL)

    nodes = parse_nodes_tsv(nodes_tsv)
    rels = parse_relations_tsv(rels_tsv)
    records = merge_nodes_and_relations(nodes, rels)
    if not args.skip_validate:
        validate_cameras(records)

    tsv = serialize_cameras_tsv(records, args.date)
    write_gzip_utf8(args.out, tsv)
    print(
        f"Wrote {len(records)} fixed cameras from {len(nodes)} nodes and {len(rels)} relations "
        f"({args.out.stat().st_size} bytes gz, {len(tsv.encode('utf-8'))} bytes raw) to {args.out}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
