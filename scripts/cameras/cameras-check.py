#!/usr/bin/env python3
"""Self-tests for scripts/cameras/build-cameras.py."""
from __future__ import annotations

import datetime as dt
import gzip
import importlib.util
import io
import math
import pathlib
import random
import re
import sys
import tempfile
import types
import unittest
from unittest import mock

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent.parent
BUNDLED_CAMERAS_PATH = ROOT / "androidApp/src/main/assets/routing/cameras.tsv.gz"
SPEC = importlib.util.spec_from_file_location("build_cameras", HERE / "build-cameras.py")
assert SPEC and SPEC.loader
build_cameras = importlib.util.module_from_spec(SPEC)
sys.modules["build_cameras"] = build_cameras
SPEC.loader.exec_module(build_cameras)

MIN_BUNDLED_GZ_BYTES = 500_000
MAX_BUNDLED_GZ_BYTES = 5_000_000
MIN_BUNDLED_RAW_BYTES = 1_000_000
MAX_BUNDLED_RAW_BYTES = 16 * 1024 * 1024
MIN_BUNDLED_SHOW_CAMERAS = 40_000
MIN_BUNDLED_HIDE_CAMERAS = 700
MIN_BUNDLED_DANGER_ZONE_CAMERAS = 4_000
MIN_BUNDLED_NO_WARNINGS_CAMERAS = 3_000
MIN_BUNDLED_LIECHTENSTEIN_CAMERAS = 5
MIN_BUNDLED_CH_LI_CORE_HIDE = 600
MIN_BUNDLED_FR_METRO_DANGER = 4_000
MIN_BUNDLED_DE_CORE_NO_WARNINGS = 1_000
VALID_BUNDLED_KINDS = frozenset({"speed", "red_light", "speed_and_red_light", "average_speed"})
VALID_BUNDLED_RULES = frozenset({"", "h", "z", "w", "x"})
BUNDLED_BORDERS_PATH = ROOT / "androidApp/src/main/assets/routing/camera-borders.tsv.gz"
MIN_BUNDLED_BORDERS_GZ_BYTES = 20_000
MAX_BUNDLED_BORDERS_GZ_BYTES = 300_000
MIN_BUNDLED_BORDERS_RAW_BYTES = 50_000
MAX_BUNDLED_BORDERS_RAW_BYTES = 2 * 1024 * 1024


def _read_gzip_bounded(path: pathlib.Path, max_raw_bytes: int) -> bytes:
    chunks: list[bytes] = []
    total = 0
    with gzip.GzipFile(filename=path, mode="rb") as gz:
        while total <= max_raw_bytes:
            chunk = gz.read(min(65536, max_raw_bytes + 1 - total))
            if not chunk:
                break
            chunks.append(chunk)
            total += len(chunk)
    if total > max_raw_bytes:
        raise RuntimeError(f"{path} uncompressed size exceeded {max_raw_bytes} bytes")
    return b"".join(chunks)


def check_bundled_cameras(
    path: pathlib.Path,
    *,
    min_gz_bytes: int = MIN_BUNDLED_GZ_BYTES,
    max_gz_bytes: int = MAX_BUNDLED_GZ_BYTES,
    min_raw_bytes: int = MIN_BUNDLED_RAW_BYTES,
    max_raw_bytes: int = MAX_BUNDLED_RAW_BYTES,
    min_total: int = build_cameras.MIN_TOTAL_CAMERAS,
    min_relations: int = build_cameras.MIN_TOTAL_RELATIONS,
    min_show: int = MIN_BUNDLED_SHOW_CAMERAS,
    min_hide: int = MIN_BUNDLED_HIDE_CAMERAS,
    min_danger_zone: int = MIN_BUNDLED_DANGER_ZONE_CAMERAS,
    min_no_warnings: int = MIN_BUNDLED_NO_WARNINGS_CAMERAS,
    check_boxes: bool = True,
) -> str:
    """Validates the committed gzipped cameras TSV (size, header, row count, rules per country)."""
    if not path.is_file():
        raise RuntimeError(f"Missing bundled cameras dataset: {path}")
    gz_size = path.stat().st_size
    if gz_size < min_gz_bytes or gz_size > max_gz_bytes:
        raise RuntimeError(
            f"Bundled cameras compressed size {gz_size} B outside [{min_gz_bytes}, {max_gz_bytes}]"
        )
    raw_bytes = _read_gzip_bounded(path, max_raw_bytes)
    if len(raw_bytes) < min_raw_bytes:
        raise RuntimeError(
            f"Bundled cameras raw size {len(raw_bytes)} B below minimum {min_raw_bytes}"
        )
    if not raw_bytes.endswith(b"\n"):
        raise RuntimeError(f"Bundled cameras TSV missing trailing newline: {path}")
    text = raw_bytes.decode("utf-8")
    lines = text[:-1].split("\n")
    if len(lines) < 2:
        raise RuntimeError(f"Bundled cameras TSV has no data rows: {path}")

    header = lines[0].split("\t")
    if len(header) != 3 or header[0] != "#":
        raise RuntimeError(f"Unexpected bundled cameras header: {lines[0]!r}")
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", header[1]):
        raise RuntimeError(f"Invalid bundled cameras header date {header[1]!r}")
    try:
        dt.date.fromisoformat(header[1])
    except ValueError as exc:
        raise RuntimeError(f"Invalid bundled cameras header date {header[1]!r}") from exc
    try:
        declared_count = int(header[2])
    except ValueError as exc:
        raise RuntimeError(f"Invalid bundled cameras header count {header[2]!r}") from exc

    actual_count = len(lines) - 1
    if actual_count != declared_count:
        raise RuntimeError(
            f"Bundled cameras header count {declared_count} != actual rows {actual_count}"
        )
    if actual_count < min_total:
        raise RuntimeError(f"Expected >= {min_total} bundled cameras, got {actual_count}")

    relations_count = 0
    rule_counts = {"": 0, "h": 0, "z": 0, "w": 0, "x": 0}
    anchor_counts = [0] * len(build_cameras.ANCHOR_BOXES)
    li_hide = 0
    ch_li_hide = 0
    fr_danger = 0
    de_no_warnings = 0

    for idx, line in enumerate(lines[1:], start=2):
        cols = line.split("\t")
        if len(cols) != 10:
            raise RuntimeError(f"Line {idx}: expected 10 columns, got {len(cols)}")
        tag, cam_id, lat_s, lon_s, kind, _maxspeed, _direction, end_lat_s, end_lon_s, rule = cols
        if tag != "C" or not cam_id:
            raise RuntimeError(f"Line {idx}: invalid camera prefix/id {tag!r}/{cam_id!r}")
        if kind not in VALID_BUNDLED_KINDS:
            raise RuntimeError(f"Line {idx}: invalid camera kind {kind!r}")
        if rule not in VALID_BUNDLED_RULES:
            raise RuntimeError(f"Line {idx}: invalid camera rule {rule!r}")
        try:
            lat = float(lat_s)
            lon = float(lon_s)
        except ValueError as exc:
            raise RuntimeError(f"Line {idx}: invalid coordinates {lat_s!r}, {lon_s!r}") from exc
        if not (math.isfinite(lat) and math.isfinite(lon)) or not (-90.0 <= lat <= 90.0 and -180.0 <= lon <= 180.0):
            raise RuntimeError(f"Line {idx}: out-of-range coordinates {lat}, {lon}")
        if abs(lat) < 1e-6 and abs(lon) < 1e-6:
            raise RuntimeError(f"Line {idx}: null-island coordinates")
        if bool(end_lat_s) != bool(end_lon_s):
            raise RuntimeError(f"Line {idx}: unpaired end coordinates")
        if end_lat_s:
            try:
                end_lat = float(end_lat_s)
                end_lon = float(end_lon_s)
            except ValueError as exc:
                raise RuntimeError(f"Line {idx}: invalid end coordinates") from exc
            if not (math.isfinite(end_lat) and math.isfinite(end_lon)) or not (
                -90.0 <= end_lat <= 90.0 and -180.0 <= end_lon <= 180.0
            ):
                raise RuntimeError(f"Line {idx}: out-of-range end coordinates {end_lat}, {end_lon}")

        if cam_id.startswith("r:"):
            relations_count += 1
        rule_counts[rule] += 1
        if check_boxes:
            for box_idx, (_, south, west, north, east, _) in enumerate(build_cameras.ANCHOR_BOXES):
                if south <= lat <= north and west <= lon <= east:
                    anchor_counts[box_idx] += 1
            if rule == "h":
                if 47.04 <= lat <= 47.28 and 9.46 <= lon <= 9.64:
                    li_hide += 1
                if 45.80 <= lat <= 47.85 and 5.95 <= lon <= 10.50:
                    ch_li_hide += 1
            elif rule == "z":
                if 41.30 <= lat <= 51.10 and -5.20 <= lon <= 9.60:
                    fr_danger += 1
            elif rule == "w" and 50.00 <= lat <= 54.00 and 6.50 <= lon <= 14.00:
                de_no_warnings += 1

    if relations_count < min_relations:
        raise RuntimeError(f"Expected >= {min_relations} relation cameras, got {relations_count}")
    if rule_counts[""] < min_show:
        raise RuntimeError(f"Expected >= {min_show} shown cameras, got {rule_counts['']}")
    if rule_counts["h"] < min_hide:
        raise RuntimeError(f"Expected >= {min_hide} hidden (CH+LI) cameras, got {rule_counts['h']}")
    if rule_counts["z"] < min_danger_zone:
        raise RuntimeError(
            f"Expected >= {min_danger_zone} danger-zone (FR) cameras, got {rule_counts['z']}"
        )
    if rule_counts["w"] < min_no_warnings:
        raise RuntimeError(
            f"Expected >= {min_no_warnings} no-warnings (DE) cameras, got {rule_counts['w']}"
        )
    if check_boxes:
        for box_idx, (name, _, _, _, _, min_box_count) in enumerate(build_cameras.ANCHOR_BOXES):
            if anchor_counts[box_idx] < min_box_count:
                raise RuntimeError(
                    f"Anchor check failed for {name}: expected >= {min_box_count}, got {anchor_counts[box_idx]}"
                )
        if li_hide < MIN_BUNDLED_LIECHTENSTEIN_CAMERAS:
            raise RuntimeError(
                f"Expected >= {MIN_BUNDLED_LIECHTENSTEIN_CAMERAS} hidden cameras in LI, got {li_hide}"
            )
        if ch_li_hide < MIN_BUNDLED_CH_LI_CORE_HIDE:
            raise RuntimeError(
                f"Expected >= {MIN_BUNDLED_CH_LI_CORE_HIDE} hidden cameras in CH+LI, got {ch_li_hide}"
            )
        if fr_danger < MIN_BUNDLED_FR_METRO_DANGER:
            raise RuntimeError(
                f"Expected >= {MIN_BUNDLED_FR_METRO_DANGER} danger-zone cameras in FR, got {fr_danger}"
            )
        if de_no_warnings < MIN_BUNDLED_DE_CORE_NO_WARNINGS:
            raise RuntimeError(
                f"Expected >= {MIN_BUNDLED_DE_CORE_NO_WARNINGS} no-warnings cameras in DE, got {de_no_warnings}"
            )

    return (
        f"Bundled cameras OK ({path}): date={header[1]}, rows={actual_count}, "
        f"relations={relations_count}, rules(show={rule_counts['']}, hide={rule_counts['h']}, "
        f"danger_zone={rule_counts['z']}, no_warnings={rule_counts['w']}, "
        f"danger_zone_no_warnings={rule_counts['x']}), "
        f"size={gz_size} B gz / {len(raw_bytes)} B raw"
    )


def check_bundled_borders(
    path: pathlib.Path,
    *,
    min_gz_bytes: int = MIN_BUNDLED_BORDERS_GZ_BYTES,
    max_gz_bytes: int = MAX_BUNDLED_BORDERS_GZ_BYTES,
    min_raw_bytes: int = MIN_BUNDLED_BORDERS_RAW_BYTES,
    max_raw_bytes: int = MAX_BUNDLED_BORDERS_RAW_BYTES,
) -> str:
    """Validates the committed gzipped simplified camera-rule country borders TSV."""
    if not path.is_file():
        raise RuntimeError(f"Missing bundled camera borders dataset: {path}")
    gz_size = path.stat().st_size
    if gz_size < min_gz_bytes or gz_size > max_gz_bytes:
        raise RuntimeError(
            f"Bundled camera borders compressed size {gz_size} B outside [{min_gz_bytes}, {max_gz_bytes}]"
        )
    raw_bytes = _read_gzip_bounded(path, max_raw_bytes)
    if len(raw_bytes) < min_raw_bytes:
        raise RuntimeError(
            f"Bundled camera borders raw size {len(raw_bytes)} B below minimum {min_raw_bytes}"
        )
    if not raw_bytes.endswith(b"\n"):
        raise RuntimeError(f"Bundled camera borders TSV missing trailing newline: {path}")
    lines = raw_bytes.decode("utf-8")[:-1].split("\n")
    if len(lines) < 5:
        raise RuntimeError(f"Bundled camera borders TSV has too few rows: {path}")
    header = lines[0].split("\t")
    if len(header) != 3 or header[0] != "#" or not re.fullmatch(r"\d{4}-\d{2}-\d{2}", header[1]):
        raise RuntimeError(f"Unexpected bundled camera borders header: {lines[0]!r}")
    dt.date.fromisoformat(header[1])
    pad_meters = int(header[2])
    if pad_meters <= 0 or pad_meters > 2_000:
        raise RuntimeError(f"Invalid border pad meters in header: {pad_meters}")

    poly_counts = {"CH": 0, "LI": 0, "DE": 0, "FR": 0}
    has_outer = False
    for idx, line in enumerate(lines[1:], start=2):
        cols = line.split("\t")
        tag = cols[0]
        if tag == "B":
            if len(cols) != 3 or cols[1] not in poly_counts:
                raise RuntimeError(f"Line {idx}: invalid border header {line!r}")
            bounds = [float(v) for v in cols[2].split(",")]
            if len(bounds) != 4 or not all(math.isfinite(v) for v in bounds):
                raise RuntimeError(f"Line {idx}: invalid bounds {cols[2]!r}")
            poly_counts[cols[1]] += 1
            has_outer = False
        elif tag in ("O", "H"):
            if len(cols) != 2 or not cols[1]:
                raise RuntimeError(f"Line {idx}: empty ring {line!r}")
            pairs = cols[1].split(";")
            if len(pairs) < 3:
                raise RuntimeError(f"Line {idx}: ring with < 3 points")
            if tag == "O":
                has_outer = True
            elif not has_outer:
                raise RuntimeError(f"Line {idx}: hole before outer ring")
        else:
            raise RuntimeError(f"Line {idx}: unexpected tag {tag!r}")

    for iso, count in poly_counts.items():
        if count < 1:
            raise RuntimeError(f"Missing simplified border polygons for {iso}")
    return f"Bundled camera borders OK ({path}): date={header[1]}, pad={pad_meters} m, polys={poly_counts}, size={gz_size} B gz"


SAMPLE_NODES_TSV = "\n".join(
    [
        "?n\t?geom\t?maxspeed\t?dir\t?enf",
        "<https://www.openstreetmap.org/node/1001>\tPOINT(8.30000 47.05000)\t\t\"0\"\t",
        "<https://www.openstreetmap.org/node/1002>\tPOINT(8.31000 47.05500)\t\"50\"\t\"N;S\"\t",
        "<https://www.openstreetmap.org/node/1003>\tPOINT(-0.12000 51.50000)\t\"30 mph\"\t\"both\"\t\"maxspeed\"",
        "<https://www.openstreetmap.org/node/1004>\tPOINT(13.40000 52.52000)\t\"60\"\t\"forward\"\t\"maxweight\"",
        "<https://www.openstreetmap.org/node/1005>\tPOINT(0.0 0.0)\t\"50\"\t\"90\"\t",
        "<https://www.openstreetmap.org/node/1006>\tPOINT(139.65000 35.67600)\t\"RU:urban\"\t\"360\"\t",
    ]
)

SAMPLE_RELS_TSV = "\n".join(
    [
        "?r\t?enf\t?maxspeed\t?rdir\t?role\t?m\t?mgeom\t?mdir\t?mpos",
        # Relation 2001 covers device node 1001, uses force node on road, bearing ~90 deg (W->E)
        "<https://www.openstreetmap.org/relation/2001>\t\"maxspeed\"\t\"80\"\t\t\"from\"\t<https://www.openstreetmap.org/node/3001>\tPOINT(8.29900 47.05010)\t\t0",
        "<https://www.openstreetmap.org/relation/2001>\t\"maxspeed\"\t\"80\"\t\t\"force\"\t<https://www.openstreetmap.org/node/3002>\tPOINT(8.30010 47.05010)\t\t1",
        "<https://www.openstreetmap.org/relation/2001>\t\"maxspeed\"\t\"80\"\t\t\"to\"\t<https://www.openstreetmap.org/node/3003>\tPOINT(8.30100 47.05010)\t\t2",
        "<https://www.openstreetmap.org/relation/2001>\t\"maxspeed\"\t\"80\"\t\t\"device\"\t<https://www.openstreetmap.org/node/1001>\tPOINT(8.30000 47.05000)\t\"0\"\t3",
        # Relation 2002 shares device 1001 in opposite direction (E->W ~270 deg) -> both travel bearings kept
        "<https://www.openstreetmap.org/relation/2002>\t\"maxspeed\"\t\"80\"\t\t\"from\"\t<https://www.openstreetmap.org/node/3004>\tPOINT(8.30100 47.05010)\t\t0",
        "<https://www.openstreetmap.org/relation/2002>\t\"maxspeed\"\t\"80\"\t\t\"force\"\t<https://www.openstreetmap.org/node/3002>\tPOINT(8.30010 47.05010)\t\t1",
        "<https://www.openstreetmap.org/relation/2002>\t\"maxspeed\"\t\"80\"\t\t\"to\"\t<https://www.openstreetmap.org/node/3005>\tPOINT(8.29900 47.05010)\t\t2",
        "<https://www.openstreetmap.org/relation/2002>\t\"maxspeed\"\t\"80\"\t\t\"device\"\t<https://www.openstreetmap.org/node/1001>\tPOINT(8.30000 47.05000)\t\t3",
        # Relation 2003 average_speed with >50 m span (from/to)
        "<https://www.openstreetmap.org/relation/2003>\t\"average_speed\"\t\"120\"\t\t\"from\"\t<https://www.openstreetmap.org/node/3010>\tPOINT(2.35000 48.85000)\t\t0",
        "<https://www.openstreetmap.org/relation/2003>\t\"average_speed\"\t\"120\"\t\t\"to\"\t<https://www.openstreetmap.org/node/3011>\tPOINT(2.35000 48.86000)\t\t1",
        # Relation 2004 combined speed + red light from linestring from->to
        "<https://www.openstreetmap.org/relation/2004>\t\"maxspeed;traffic_signals\"\t\t\t\"from\"\t<https://www.openstreetmap.org/way/4001>\tLINESTRING(10.00000 50.00000, 10.00000 50.00100)\t\t0",
        "<https://www.openstreetmap.org/relation/2004>\t\"maxspeed;traffic_signals\"\t\t\t\"device\"\t<https://www.openstreetmap.org/node/3012>\tPOINT(10.00000 50.00100)\t\t1",
        "<https://www.openstreetmap.org/relation/2004>\t\"maxspeed;traffic_signals\"\t\t\t\"to\"\t<https://www.openstreetmap.org/way/4002>\tLINESTRING(10.00000 50.00100, 10.00000 50.00200)\t\t2",
        # Relation 2005 toll enforcement must be skipped
        "<https://www.openstreetmap.org/relation/2005>\t\"toll\"\t\t\t\"device\"\t<https://www.openstreetmap.org/node/3020>\tPOINT(11.00000 49.00000)\t\t0",
    ]
)


class BuildCamerasTests(unittest.TestCase):
    def test_unquote_tsv_cell_and_unicode_line_preservation(self) -> None:
        self.assertEqual(
            "POINT(8.3 47.05)",
            build_cameras.unquote_tsv_cell('"POINT(8.3 47.05)"^^<http://www.opengis.net/ont/geosparql#wktLiteral>'),
        )
        # An embedded ^^< inside quotes without trailing <...> suffix is preserved.
        self.assertEqual('a^^<b c', build_cameras.unquote_tsv_cell('"a^^<b\\tc"'))
        self.assertEqual('x "y" z', build_cameras.unquote_tsv_cell('"x \\"y\\"\\rz"'))

        # Unicode line separator \u2028 inside an OSM tag must not split a TSV row.
        tsv = "?n\t?geom\t?maxspeed\t?dir\t?enf\n<https://www.openstreetmap.org/node/10>\tPOINT(8.3 47.05)\t\"50\"\t\"90\"\t\"note\u2028line\"\n"
        nodes = build_cameras.parse_nodes_tsv(tsv)
        self.assertEqual(1, len(nodes))
        self.assertEqual("n:0" if False else "n:90", nodes["10"].direction)

    def test_headers_fail_loudly(self) -> None:
        with self.assertRaises(RuntimeError):
            build_cameras.parse_nodes_tsv("bad\theader\n")
        with self.assertRaises(RuntimeError):
            build_cameras.parse_relations_tsv("bad\theader\n")

    def test_classify_enforcement(self) -> None:
        self.assertEqual("speed", build_cameras.classify_enforcement("maxspeed"))
        self.assertEqual("red_light", build_cameras.classify_enforcement("traffic_signals"))
        self.assertEqual("red_light", build_cameras.classify_enforcement("red_light_camera"))
        self.assertEqual("average_speed", build_cameras.classify_enforcement("average_speed"))
        self.assertEqual("speed_and_red_light", build_cameras.classify_enforcement("maxspeed;traffic_signals"))
        self.assertEqual("speed_and_red_light", build_cameras.classify_enforcement("maxspeed;traffic_signals;access"))
        self.assertIsNone(build_cameras.classify_enforcement("toll"))
        self.assertIsNone(build_cameras.classify_enforcement("maxweight"))
        self.assertEqual("speed", build_cameras.classify_enforcement("", fallback="speed"))

    def test_parse_direction_tag(self) -> None:
        self.assertEqual("n:0", build_cameras.parse_direction_tag("360"))
        self.assertEqual("n:45", build_cameras.parse_direction_tag("NE"))
        self.assertEqual("n:0,180", build_cameras.parse_direction_tag("N;S"))
        self.assertEqual("n:90,270", build_cameras.parse_direction_tag("90;270;90"))
        self.assertEqual("", build_cameras.parse_direction_tag("both"))
        self.assertEqual("", build_cameras.parse_direction_tag("forward"))
        self.assertEqual("", build_cameras.parse_direction_tag("all"))
        self.assertEqual("", build_cameras.parse_direction_tag("NaN"))
        self.assertEqual("", build_cameras.parse_direction_tag("inf"))
        self.assertEqual("", build_cameras.parse_direction_tag("90;backward"))
        self.assertEqual("", build_cameras.parse_direction_tag("90;180-270"))
        self.assertEqual("", build_cameras.parse_direction_tag("90;NaN"))

    def test_normalize_maxspeed(self) -> None:
        self.assertEqual("50", build_cameras.normalize_maxspeed('"50"'))
        self.assertEqual("70", build_cameras.normalize_maxspeed("70 km/h"))
        self.assertEqual("30 mph", build_cameras.normalize_maxspeed("30mph"))
        self.assertEqual("60", build_cameras.normalize_maxspeed("RU:urban"))
        self.assertEqual("50", build_cameras.normalize_maxspeed("DE:urban"))
        self.assertEqual("", build_cameras.normalize_maxspeed("ES:urban"))
        self.assertEqual("50", build_cameras.normalize_maxspeed(";50;"))
        self.assertEqual("", build_cameras.normalize_maxspeed("50;none"))
        self.assertEqual("", build_cameras.normalize_maxspeed("50;70"))
        self.assertEqual("50", build_cameras.normalize_maxspeed("50;50"))
        self.assertEqual("", build_cameras.normalize_maxspeed("signals"))
        self.assertEqual("", build_cameras.normalize_maxspeed("999"))

    def test_parse_wkt_endpoints_and_bearing(self) -> None:
        ep = build_cameras.parse_wkt_endpoints("LINESTRING(10.0 50.0, 10.0 50.002)")
        self.assertIsNotNone(ep)
        start, mid, end = ep
        self.assertAlmostEqual(50.0, start[0], places=5)
        self.assertAlmostEqual(50.001, mid[0], places=4)
        self.assertAlmostEqual(50.002, end[0], places=5)
        self.assertEqual(0, build_cameras.bearing_deg(start[0], start[1], end[0], end[1]))
        self.assertEqual(90, build_cameras.bearing_deg(0.0, 0.0, 0.0, 0.01))
        self.assertIsNone(build_cameras.parse_wkt_point("POINT(0 0)"))
        self.assertIsNone(build_cameras.parse_wkt_point("POINT(200 10)"))
        sci_pt = build_cameras.parse_wkt_point("POINT(5e-05 51.5)")
        self.assertIsNotNone(sci_pt)
        self.assertAlmostEqual(51.5, sci_pt[0], places=5)
        self.assertAlmostEqual(0.00005, sci_pt[1], places=6)
        self.assertIsNone(build_cameras.parse_wkt_endpoints("LINESTRING(NaN 50.0, 10.0 Inf)"))

    def test_merge_nodes_and_relations_covers_nodes_and_keeps_dual_directions(self) -> None:
        nodes = build_cameras.parse_nodes_tsv(SAMPLE_NODES_TSV)
        rels = build_cameras.parse_relations_tsv(SAMPLE_RELS_TSV)
        records = build_cameras.merge_nodes_and_relations(nodes, rels)

        by_id = {r.camera_id: r for r in records}
        self.assertNotIn("n:1001", by_id)
        self.assertNotIn("n:1004", by_id)
        self.assertNotIn("n:1005", by_id)
        self.assertNotIn("r:2005", by_id)

        r2001 = by_id["r:2001"]
        r2002 = by_id["r:2002"]
        self.assertAlmostEqual(47.05010, r2001.lat, places=5)
        self.assertAlmostEqual(8.30010, r2001.lon, places=5)
        self.assertEqual("t:90", r2001.direction)
        self.assertEqual("t:270", r2002.direction)
        self.assertEqual("80", r2001.maxspeed)

        r2003 = by_id["r:2003"]
        self.assertEqual("average_speed", r2003.kind)
        self.assertEqual("t:0", r2003.direction)
        self.assertAlmostEqual(48.86000, r2003.end_lat, places=5)
        self.assertAlmostEqual(2.35000, r2003.end_lon, places=5)

        r2004 = by_id["r:2004"]
        self.assertEqual("speed_and_red_light", r2004.kind)
        self.assertEqual("t:0", r2004.direction)

        n1002 = by_id["n:1002"]
        self.assertEqual("n:0,180", n1002.direction)
        n1003 = by_id["n:1003"]
        self.assertEqual("30 mph", n1003.maxspeed)
        self.assertEqual("", n1003.direction)
        n1006 = by_id["n:1006"]
        self.assertEqual("60", n1006.maxspeed)
        self.assertEqual("n:0", n1006.direction)

    def test_average_speed_order_and_short_span_and_failed_relation(self) -> None:
        nodes = {
            "5001": build_cameras.CameraNode("5001", 48.0, 2.0, "90", "n:90", ""),
        }
        rels = {
            # Unordered average_speed without from/to: deterministic coords, no invented t:<deg> bearing
            "6001": (
                "average_speed",
                "110",
                "",
                [
                    build_cameras.RelationMember("device", "7002", "node", "POINT(2.05000 48.05000)", "", pos=None),
                    build_cameras.RelationMember("device", "7001", "node", "POINT(2.00000 48.00000)", "", pos=None),
                ],
            ),
            # Ordered average_speed with member_pos without from/to must NOT invent t:<deg>
            "6002": (
                "average_speed",
                "110",
                "",
                [
                    build_cameras.RelationMember("device", "7004", "node", "POINT(3.00000 48.02000)", "", pos=1),
                    build_cameras.RelationMember("device", "7003", "node", "POINT(3.00000 48.00000)", "", pos=0),
                ],
            ),
            # average_speed with from but no to picks farthest device even if start device is last in member_pos
            "6005": (
                "average_speed",
                "110",
                "n:0",
                [
                    build_cameras.RelationMember("from", "7010", "node", "POINT(5.00000 48.00000)", "", pos=0),
                    build_cameras.RelationMember("device", "7011", "node", "POINT(5.00000 48.03000)", "", pos=1),
                    build_cameras.RelationMember("device", "7012", "node", "POINT(5.00000 48.00005)", "", pos=2),
                ],
            ),
            # Short (< 50 m) average_speed omits end_lat/end_lon
            "6003": (
                "average_speed",
                "50",
                "",
                [
                    build_cameras.RelationMember("from", "7005", "node", "POINT(4.00000 48.00000)", "", pos=0),
                    build_cameras.RelationMember("to", "7006", "node", "POINT(4.00010 48.00010)", "", pos=1),
                ],
            ),
            # Relation without valid geometry skips and leaves device 5001 uncovered
            "6004": (
                "maxspeed",
                "90",
                "",
                [
                    build_cameras.RelationMember("device", "5001", "node", "INVALID", "", pos=0),
                ],
            ),
        }
        records = build_cameras.merge_nodes_and_relations(nodes, rels)
        by_id = {r.camera_id: r for r in records}
        self.assertEqual("", by_id["r:6001"].direction)
        self.assertIsNotNone(by_id["r:6001"].end_lat)
        self.assertEqual("", by_id["r:6002"].direction)
        self.assertAlmostEqual(48.02000, by_id["r:6002"].end_lat, places=5)
        self.assertEqual("n:0", by_id["r:6005"].direction)
        self.assertAlmostEqual(48.03000, by_id["r:6005"].end_lat, places=5)
        self.assertIsNone(by_id["r:6003"].end_lat)
        self.assertIn("n:5001", by_id)

        # Dedupe tie-breaker prefers relation over node at exact same location/kind/direction
        dup_nodes = {"8001": build_cameras.CameraNode("8001", 47.10000, 8.10000, "", "n:90", "")}
        dup_rels = {
            "8002": (
                "maxspeed",
                "50",
                "n:90",
                [build_cameras.RelationMember("device", "8003", "node", "POINT(8.10000 47.10000)", "", pos=0)],
            )
        }
        deduped = build_cameras.merge_nodes_and_relations(dup_nodes, dup_rels)
        self.assertEqual(1, len(deduped))
        self.assertEqual("r:8002", deduped[0].camera_id)

    def test_validate_cameras_passes_on_valid_world_distribution_and_checks_emitted_relations(self) -> None:
        # Build synthetic dataset meeting all anchor boxes, country rules, border cities, and total >= 50,000
        records: list[build_cameras.CameraRecord] = []
        boxes = [
            (47.0, 8.0, 12_000, True, ""),       # Central Europe (relations)
            (52.0, -1.0, 5_000, False, ""),      # UK
            (40.0, -75.0, 10_000, False, ""),    # North America
            (-23.0, -46.0, 10_000, False, ""),   # South America
            (35.0, 139.0, 10_000, False, ""),    # Asia
            (-33.0, 151.0, 2_000, False, ""),    # Oceania
            (0.0, 36.0, 2_000, False, ""),       # Africa
        ]
        idx = 0
        for lat, lon, count, is_rel, rule in boxes:
            for _ in range(count):
                prefix = "r" if is_rel else "n"
                records.append(
                    build_cameras.CameraRecord(
                        camera_id=f"{prefix}:{idx}",
                        lat=lat,
                        lon=lon,
                        kind="speed",
                        maxspeed="50",
                        direction="t:0" if is_rel else "",
                        rule=rule,
                    )
                )
                idx += 1
        border_seeds = [
            (47.55, 7.59, "h", 700),    # Basel + CH quota
            (47.59, 7.56, "z", 2),      # Basel FR Saint-Louis
            (47.59, 7.62, "w", 4),      # Basel DE Weil
            (46.20, 6.14, "h", 50),     # Geneva CH
            (46.19, 6.23, "z", 4),      # Geneva FR Annemasse
            (45.84, 9.01, "h", 2),      # Chiasso CH
            (45.81, 9.04, "", 2),       # Chiasso IT Como
            (47.64, 9.18, "h", 4),      # Kreuzlingen CH
            (47.67, 9.17, "w", 3_000),  # Kreuzlingen DE Konstanz + DE quota
            (47.14, 9.52, "h", 6),      # Liechtenstein
            (48.57, 7.75, "z", 4_000),  # Strasbourg + FR quota
            (48.57, 7.81, "w", 1),      # Strasbourg DE Kehl
            (50.63, 3.06, "z", 15),     # Lille FR
        ]
        for lat, lon, rule, count in border_seeds:
            for _ in range(count):
                records.append(
                    build_cameras.CameraRecord(
                        camera_id=f"n:{idx}",
                        lat=lat,
                        lon=lon,
                        kind="speed",
                        maxspeed="50",
                        direction="",
                        rule=rule,
                    )
                )
                idx += 1
        build_cameras.validate_cameras(records)

        # Dropping hidden CH/LI cameras fails loudly.
        without_hide = [
            build_cameras.CameraRecord(
                camera_id=r.camera_id,
                lat=r.lat,
                lon=r.lon,
                kind=r.kind,
                maxspeed=r.maxspeed,
                direction=r.direction,
                rule="",
            )
            for r in records
        ]
        with self.assertRaises(RuntimeError):
            build_cameras.validate_cameras(without_hide)

        # Dropping emitted relation count below 10,000 must fail even when total >= 50,000
        only_nodes = [
            build_cameras.CameraRecord(
                camera_id=f"n:{r.camera_id}",
                lat=r.lat,
                lon=r.lon,
                kind=r.kind,
                maxspeed=r.maxspeed,
                direction="",
            )
            for r in records
        ]
        with self.assertRaises(RuntimeError):
            build_cameras.validate_cameras(only_nodes)

    def test_cli_builds_deterministic_gzip_from_local_tsv_inputs(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = pathlib.Path(tmp)
            nodes_path = tmp_dir / "nodes.tsv"
            rels_path = tmp_dir / "rels.tsv"
            out_a = tmp_dir / "a.tsv.gz"
            out_b = tmp_dir / "b.tsv.gz"
            nodes_path.write_text(SAMPLE_NODES_TSV, encoding="utf-8")
            rels_path.write_text(SAMPLE_RELS_TSV, encoding="utf-8")

            rc_a = build_cameras.main(
                [
                    "--nodes-tsv",
                    str(nodes_path),
                    "--rels-tsv",
                    str(rels_path),
                    "--date",
                    "2026-12-30",
                    "--skip-validate",
                    "--out",
                    str(out_a),
                ]
            )
            rc_b = build_cameras.main(
                [
                    "--nodes-tsv",
                    str(nodes_path),
                    "--rels-tsv",
                    str(rels_path),
                    "--date",
                    "2026-12-30",
                    "--skip-validate",
                    "--out",
                    str(out_b),
                ]
            )
            self.assertEqual(0, rc_a)
            self.assertEqual(0, rc_b)
            self.assertEqual(out_a.read_bytes(), out_b.read_bytes())

            text = gzip.decompress(out_a.read_bytes()).decode("utf-8")
            lines = text.splitlines()
            self.assertEqual("#\t2026-12-30\t7", lines[0])
            self.assertEqual(8, len(lines))

    def test_covered_from_to_nodes_and_inherited_maxspeed(self) -> None:
        nodes = {
            "9001": build_cameras.CameraNode("9001", 48.10000, 2.10000, "110", "", "average_speed"),
            "9002": build_cameras.CameraNode("9002", 48.12000, 2.10000, "", "", "average_speed"),
            "9003": build_cameras.CameraNode("9003", 48.20000, 2.20000, "70", "n:90", "maxspeed"),
        }
        rels = {
            "9100": (
                "average_speed",
                "",
                "",
                [
                    build_cameras.RelationMember("from", "9001", "node", "POINT(2.10000 48.10000)", "", pos=0),
                    build_cameras.RelationMember("to", "9002", "node", "POINT(2.10000 48.12000)", "", pos=1),
                ],
            ),
            # Fallback to `from` without force/device covers 9003 and inherits maxspeed=70
            "9101": (
                "maxspeed",
                "",
                "",
                [
                    build_cameras.RelationMember("from", "9003", "node", "POINT(2.20000 48.20000)", "", pos=0),
                    build_cameras.RelationMember("to", "9004", "node", "POINT(2.20100 48.20000)", "", pos=1),
                ],
            ),
        }
        records = build_cameras.merge_nodes_and_relations(nodes, rels)
        by_id = {r.camera_id: r for r in records}
        self.assertNotIn("n:9001", by_id)
        self.assertNotIn("n:9002", by_id)
        self.assertNotIn("n:9003", by_id)
        self.assertEqual("110", by_id["r:9100"].maxspeed)
        self.assertEqual("70", by_id["r:9101"].maxspeed)

    def test_average_speed_only_covers_used_from_and_to_nodes(self) -> None:
        nodes = {
            "4010": build_cameras.CameraNode("4010", 48.59800, 2.59800, "50", "", "speed"),
            "9010": build_cameras.CameraNode("9010", 48.30000, 2.30000, "", "", "average_speed"),
            "9011": build_cameras.CameraNode("9011", 48.30050, 2.30100, "90", "", "average_speed"),
            "9012": build_cameras.CameraNode("9012", 48.32000, 2.30000, "", "", "average_speed"),
            "9013": build_cameras.CameraNode("9013", 48.32050, 2.30100, "70", "", "average_speed"),
            "9020": build_cameras.CameraNode("9020", 48.40000, 2.40000, "", "", "average_speed"),
            "9021": build_cameras.CameraNode("9021", 48.40010, 2.40000, "50", "", "average_speed"),
            "9030": build_cameras.CameraNode("9030", 48.50000, 2.50000, "130", "", "average_speed"),
            "9031": build_cameras.CameraNode("9031", 48.50020, 2.50000, "", "", "average_speed"),
            "9032": build_cameras.CameraNode("9032", 48.52000, 2.50000, "", "", "average_speed"),
            "9033": build_cameras.CameraNode("9033", 48.52040, 2.50000, "120", "", "average_speed"),
            "9034": build_cameras.CameraNode("9034", 48.51000, 2.50100, "140", "", "average_speed"),
            "9040": build_cameras.CameraNode("9040", 48.60000, 2.60000, "", "", "average_speed"),
            "9041": build_cameras.CameraNode("9041", 48.62000, 2.60000, "", "", "average_speed"),
            "9042": build_cameras.CameraNode("9042", 48.62050, 2.60100, "100", "", "average_speed"),
            "9050": build_cameras.CameraNode("9050", 48.70000, 2.70000, "", "", "maxspeed"),
            "9051": build_cameras.CameraNode("9051", 48.70030, 2.70030, "60", "", "maxspeed"),
            "9052": build_cameras.CameraNode("9052", 48.70100, 2.70000, "80", "", "maxspeed"),
            "9060": build_cameras.CameraNode("9060", 48.80000, 2.80000, "50", "n:90", "average_speed"),
            "9061": build_cameras.CameraNode("9061", 48.80040, 2.80040, "70", "n:180", "average_speed"),
        }
        rels = {
            # Multiple `from` and `to` cameras: only the emitted first `from` (9010) and `to` (9012) are covered.
            "9102": (
                "average_speed",
                "",
                "",
                [
                    build_cameras.RelationMember("from", "9010", "node", "POINT(2.30000 48.30000)", "", pos=0),
                    build_cameras.RelationMember("from", "9011", "node", "POINT(2.30100 48.30050)", "", pos=1),
                    build_cameras.RelationMember("to", "9012", "node", "POINT(2.30000 48.32000)", "", pos=2),
                    build_cameras.RelationMember("to", "9013", "node", "POINT(2.30100 48.32050)", "", pos=3),
                ],
            ),
            # Short (< 50 m) average_speed emits no end_lat/end_lon, so `to` node 9021 is not covered.
            "9103": (
                "average_speed",
                "",
                "",
                [
                    build_cameras.RelationMember("from", "9020", "node", "POINT(2.40000 48.40000)", "", pos=0),
                    build_cameras.RelationMember("to", "9021", "node", "POINT(2.40000 48.40010)", "", pos=1),
                ],
            ),
            # Unparseable `from` (9030), `to` (9033), and `device` (9034) members are skipped and stay uncovered without lending maxspeed.
            "9104": (
                "average_speed",
                "",
                "",
                [
                    build_cameras.RelationMember("from", "9030", "node", "INVALID", "", pos=0),
                    build_cameras.RelationMember("from", "9031", "node", "POINT(2.50000 48.50020)", "", pos=1),
                    build_cameras.RelationMember("device", "9034", "node", "INVALID", "", pos=2),
                    build_cameras.RelationMember("to", "9033", "node", "INVALID", "", pos=3),
                    build_cameras.RelationMember("to", "9032", "node", "POINT(2.50000 48.52000)", "", pos=4),
                ],
            ),
            # Way `from` (4010, leaving node 4010 untouched), device pole 9040, and two `to` cameras: only device (9040) and used `to` (9041) are covered.
            "9105": (
                "average_speed",
                "",
                "",
                [
                    build_cameras.RelationMember("from", "4010", "way", "LINESTRING(2.60000 48.59900, 2.60000 48.60000)", "", pos=0),
                    build_cameras.RelationMember("device", "9040", "node", "POINT(2.60000 48.60000)", "", pos=1),
                    build_cameras.RelationMember("to", "9041", "node", "POINT(2.60000 48.62000)", "", pos=2),
                    build_cameras.RelationMember("to", "9042", "node", "POINT(2.60100 48.62050)", "", pos=3),
                ],
            ),
            # Non-average-speed fallback without force/device covers only the used `from` node 9050.
            "9106": (
                "maxspeed",
                "",
                "",
                [
                    build_cameras.RelationMember("from", "9050", "node", "POINT(2.70000 48.70000)", "", pos=0),
                    build_cameras.RelationMember("from", "9051", "node", "POINT(2.70030 48.70030)", "", pos=1),
                    build_cameras.RelationMember("to", "9052", "node", "POINT(2.70000 48.70100)", "", pos=2),
                ],
            ),
            # Single-end average_speed without `to` inherits direction and maxspeed from the covered `from` node 9060 only.
            "9108": (
                "average_speed",
                "",
                "",
                [
                    build_cameras.RelationMember("from", "9060", "node", "POINT(2.80000 48.80000)", "", pos=0),
                    build_cameras.RelationMember("from", "9061", "node", "POINT(2.80040 48.80040)", "", pos=1),
                ],
            ),
        }
        records = build_cameras.merge_nodes_and_relations(nodes, rels)
        by_id = {r.camera_id: r for r in records}

        self.assertNotIn("n:9010", by_id)
        self.assertNotIn("n:9012", by_id)
        self.assertIn("n:9011", by_id)
        self.assertIn("n:9013", by_id)
        self.assertEqual("", by_id["r:9102"].maxspeed)
        self.assertEqual("90", by_id["n:9011"].maxspeed)
        self.assertEqual("70", by_id["n:9013"].maxspeed)

        self.assertNotIn("n:9020", by_id)
        self.assertIn("n:9021", by_id)
        self.assertIsNone(by_id["r:9103"].end_lat)
        self.assertEqual("", by_id["r:9103"].maxspeed)
        self.assertEqual("50", by_id["n:9021"].maxspeed)

        self.assertIn("n:9030", by_id)
        self.assertIn("n:9033", by_id)
        self.assertIn("n:9034", by_id)
        self.assertNotIn("n:9031", by_id)
        self.assertNotIn("n:9032", by_id)
        self.assertAlmostEqual(48.50020, by_id["r:9104"].lat, places=5)
        self.assertEqual("", by_id["r:9104"].maxspeed)

        self.assertIn("n:4010", by_id)
        self.assertNotIn("n:9040", by_id)
        self.assertNotIn("n:9041", by_id)
        self.assertIn("n:9042", by_id)
        self.assertEqual("", by_id["r:9105"].maxspeed)

        self.assertNotIn("n:9050", by_id)
        self.assertIn("n:9051", by_id)
        self.assertIn("n:9052", by_id)
        self.assertEqual("", by_id["r:9106"].maxspeed)

        self.assertNotIn("n:9060", by_id)
        self.assertIn("n:9061", by_id)
        self.assertEqual("50", by_id["r:9108"].maxspeed)
        self.assertEqual("n:90", by_id["r:9108"].direction)
        self.assertEqual("70", by_id["n:9061"].maxspeed)
        self.assertEqual("n:180", by_id["n:9061"].direction)

    def test_shared_start_gantry_sections_and_shuffled_row_determinism(self) -> None:
        nodes_rows = [
            '<https://www.openstreetmap.org/node/100>\tPOINT(1.00000 45.00000)\t"50"\t"90"\t"maxspeed"',
            '<https://www.openstreetmap.org/node/101>\tPOINT(1.00000 45.00000)\t"70"\t"90"\t"maxspeed"',
        ]
        rels_rows = [
            # Two average_speed sections sharing the same start gantry (1.1, 45.1) and direction (t:0) -> different end points kept
            '<https://www.openstreetmap.org/relation/200>\t"average_speed"\t"110"\t\t"from"\t<https://www.openstreetmap.org/node/300>\tPOINT(1.10000 45.10000)\t\t0',
            '<https://www.openstreetmap.org/relation/200>\t"average_speed"\t"110"\t\t"to"\t<https://www.openstreetmap.org/node/301>\tPOINT(1.10000 45.12000)\t\t1',
            '<https://www.openstreetmap.org/relation/201>\t"average_speed"\t"110"\t\t"from"\t<https://www.openstreetmap.org/node/300>\tPOINT(1.10000 45.10000)\t\t0',
            '<https://www.openstreetmap.org/relation/201>\t"average_speed"\t"110"\t\t"to"\t<https://www.openstreetmap.org/node/302>\tPOINT(1.10000 45.14000)\t\t1',
            # Two equal-rank speed relations at exact same point/kind/direction -> deterministic tie-break
            '<https://www.openstreetmap.org/relation/202>\t"maxspeed"\t"50"\t\t"device"\t<https://www.openstreetmap.org/node/303>\tPOINT(1.20000 45.20000)\t\t0',
            '<https://www.openstreetmap.org/relation/203>\t"maxspeed"\t"80"\t\t"device"\t<https://www.openstreetmap.org/node/304>\tPOINT(1.20000 45.20000)\t\t0',
        ]
        ref_tsv = None
        rng = random.Random(42)
        for _ in range(5):
            n_copy = list(nodes_rows)
            r_copy = list(rels_rows)
            rng.shuffle(n_copy)
            rng.shuffle(r_copy)
            n_tsv = "\n".join(["?n\t?geom\t?maxspeed\t?dir\t?enf"] + n_copy) + "\n"
            r_tsv = "\n".join(["?r\t?enf\t?maxspeed\t?rdir\t?role\t?m\t?mgeom\t?mdir\t?mpos"] + r_copy) + "\n"
            recs = build_cameras.merge_nodes_and_relations(
                build_cameras.parse_nodes_tsv(n_tsv),
                build_cameras.parse_relations_tsv(r_tsv),
            )
            by_id = {r.camera_id: r for r in recs}
            self.assertIn("r:200", by_id)
            self.assertIn("r:201", by_id)
            tsv = build_cameras.serialize_cameras_tsv(recs, "2026-12-30")
            if ref_tsv is None:
                ref_tsv = tsv
            else:
                self.assertEqual(ref_tsv, tsv)

    def test_fetch_and_parse_reject_truncated_and_invalid_responses(self) -> None:
        with self.assertRaises(RuntimeError):
            build_cameras.parse_nodes_tsv("?n\t?geom\t?maxspeed\t?dir\t?enf\n<https://www.openstreetmap.org/node/1>\tPOINT(1 2)\n")
        with self.assertRaises(RuntimeError):
            build_cameras.parse_relations_tsv("?r\t?enf\t?maxspeed\t?rdir\t?role\t?m\t?mgeom\t?mdir\t?mpos\n<https://www.openstreetmap.org/relation/1>\t\"maxspeed\"\n")

        class FakeResponse:
            def __init__(self, chunks: list[bytes], headers: dict[str, str], length: int | None) -> None:
                self._chunks = list(chunks)
                self.headers = headers
                self.length = length

            def read(self, amt: int = -1) -> bytes:
                if not self._chunks:
                    return b""
                return self._chunks.pop(0)

            def __enter__(self) -> "FakeResponse":
                return self

            def __exit__(self, *args: object) -> None:
                return None

        good_body = b"?n\t?geom\t?maxspeed\t?dir\t?enf\n"
        with mock.patch.object(
            build_cameras.urllib.request,
            "urlopen",
            return_value=FakeResponse([good_body[:10], good_body[10:]], {"Content-Length": str(len(good_body))}, 0),
        ):
            self.assertEqual(good_body.decode("utf-8"), build_cameras.fetch_qlever_tsv("SELECT 1"))

        # Short read vs Content-Length
        with mock.patch.object(
            build_cameras.urllib.request,
            "urlopen",
            return_value=FakeResponse([good_body[:10]], {"Content-Length": str(len(good_body))}, len(good_body) - 10),
        ):
            with self.assertRaises(RuntimeError):
                build_cameras.fetch_qlever_tsv("SELECT 1")

        # Missing trailing newline (chunked / no Content-Length)
        with mock.patch.object(
            build_cameras.urllib.request,
            "urlopen",
            return_value=FakeResponse([b"?n\t?geom\t?maxspeed\t?dir\t?enf\n<row>"], {}, None),
        ):
            with self.assertRaises(RuntimeError):
                build_cameras.fetch_qlever_tsv("SELECT 1")

        # Invalid UTF-8 rejected strictly
        with mock.patch.object(
            build_cameras.urllib.request,
            "urlopen",
            return_value=FakeResponse([b"?n\t\xff\n"], {}, 0),
        ):
            with self.assertRaises(UnicodeDecodeError):
                build_cameras.fetch_qlever_tsv("SELECT 1")

        # Default date is UTC; invalid explicit --date values fail loudly.
        with tempfile.TemporaryDirectory() as tmp:
            out_path = pathlib.Path(tmp) / "out.tsv.gz"
            nodes_path = pathlib.Path(tmp) / "n.tsv"
            rels_path = pathlib.Path(tmp) / "r.tsv"
            nodes_path.write_text(SAMPLE_NODES_TSV, encoding="utf-8")
            rels_path.write_text(SAMPLE_RELS_TSV, encoding="utf-8")
            fake_utc = dt.datetime(2026, 12, 31, 0, 5, tzinfo=dt.timezone.utc)
            fake_local = dt.datetime(2026, 12, 30, 19, 5)
            fake_datetime = mock.Mock(wraps=dt.datetime)
            fake_datetime.now = mock.Mock(
                side_effect=lambda tz=None: fake_utc if tz == dt.timezone.utc else fake_local
            )
            fake_dt = types.SimpleNamespace(datetime=fake_datetime, date=dt.date, timezone=dt.timezone)
            with mock.patch.object(build_cameras, "dt", fake_dt):
                build_cameras.main(
                    ["--nodes-tsv", str(nodes_path), "--rels-tsv", str(rels_path), "--skip-validate", "--out", str(out_path)]
                )
                fake_datetime.now.assert_called_once_with(dt.timezone.utc)
                header = gzip.decompress(out_path.read_bytes()).decode("utf-8").splitlines()[0]
                self.assertEqual("#\t2026-12-31\t7", header)
                fake_datetime.now.reset_mock()
                build_cameras.main(
                    [
                        "--nodes-tsv",
                        str(nodes_path),
                        "--rels-tsv",
                        str(rels_path),
                        "--date",
                        "2026-12-30",
                        "--skip-validate",
                        "--out",
                        str(out_path),
                    ]
                )
                fake_datetime.now.assert_not_called()
            explicit_header = gzip.decompress(out_path.read_bytes()).decode("utf-8").splitlines()[0]
            self.assertEqual("#\t2026-12-30\t7", explicit_header)

            for bad_date in ("", "  ", "20261230", "2026-02-30", "2026-12-30\nbad"):
                with self.assertRaises(RuntimeError, msg=bad_date):
                    build_cameras.main(
                        [
                            "--nodes-tsv",
                            str(nodes_path),
                            "--rels-tsv",
                            str(rels_path),
                            "--date",
                            bad_date,
                            "--skip-validate",
                            "--out",
                            str(out_path),
                        ]
                    )

    def test_check_bundled_cameras_validates_size_rows_and_country_rules(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = pathlib.Path(tmp)
            rows = [
                "C\tr:1\t47.37000\t8.54000\tspeed\t50\tt:0\t\t\th",
                "C\tr:2\t47.14000\t9.52000\tspeed\t50\tt:0\t\t\th",
                "C\tn:3\t48.85000\t2.35000\tspeed\t50\tn:0\t\t\tz",
                "C\tn:4\t52.52000\t13.40000\tspeed\t50\tn:0\t\t\tw",
                "C\tn:5\t48.20000\t16.37000\tspeed\t50\tn:0\t\t\t",
            ]
            good = tmp_dir / "good.tsv.gz"
            good.write_bytes(
                gzip.compress(("#\t2026-12-30\t5\n" + "\n".join(rows) + "\n").encode("utf-8"), mtime=0)
            )
            summary = check_bundled_cameras(
                good,
                min_gz_bytes=1,
                min_raw_bytes=1,
                min_total=5,
                min_relations=2,
                min_show=1,
                min_hide=2,
                min_danger_zone=1,
                min_no_warnings=1,
                check_boxes=False,
            )
            self.assertIn("rows=5", summary)
            self.assertIn("hide=2", summary)
            self.assertIn("no_warnings=1", summary)

            # Real size and row-count defaults reject tiny datasets.
            with self.assertRaises(RuntimeError):
                check_bundled_cameras(good)

            # Missing rule column (9 columns instead of 10) fails.
            nine_col = tmp_dir / "nine.tsv.gz"
            nine_col.write_bytes(
                gzip.compress(
                    ("#\t2026-12-30\t1\nC\tr:1\t47.37000\t8.54000\tspeed\t50\tt:0\t\t\n").encode("utf-8"),
                    mtime=0,
                )
            )
            with self.assertRaises(RuntimeError):
                check_bundled_cameras(
                    nine_col,
                    min_gz_bytes=1,
                    min_raw_bytes=1,
                    min_total=1,
                    min_relations=1,
                    min_show=0,
                    min_hide=0,
                    min_danger_zone=0,
                    min_no_warnings=0,
                    check_boxes=False,
                )

            # Missing CH/LI hide rules fails.
            with self.assertRaises(RuntimeError):
                check_bundled_cameras(
                    good,
                    min_gz_bytes=1,
                    min_raw_bytes=1,
                    min_total=5,
                    min_relations=2,
                    min_show=1,
                    min_hide=3,
                    min_danger_zone=1,
                    min_no_warnings=1,
                    check_boxes=False,
                )

            # Header count mismatch fails.
            bad_count = tmp_dir / "bad_count.tsv.gz"
            bad_count.write_bytes(
                gzip.compress(("#\t2026-12-30\t99\n" + "\n".join(rows) + "\n").encode("utf-8"), mtime=0)
            )
            with self.assertRaises(RuntimeError):
                check_bundled_cameras(
                    bad_count,
                    min_gz_bytes=1,
                    min_raw_bytes=1,
                    min_total=5,
                    min_relations=2,
                    min_show=1,
                    min_hide=2,
                    min_danger_zone=1,
                    min_no_warnings=1,
                    check_boxes=False,
                )

            # Uncompressed size exceeding cap fails loudly.
            with self.assertRaises(RuntimeError):
                check_bundled_cameras(
                    good,
                    min_gz_bytes=1,
                    min_raw_bytes=1,
                    max_raw_bytes=20,
                    min_total=5,
                    min_relations=2,
                    min_show=1,
                    min_hide=2,
                    min_danger_zone=1,
                    min_no_warnings=1,
                    check_boxes=False,
                )

            # Non-hyphenated ISO date, missing trailing newline, invalid rule, and unpaired end coords fail.
            for bad_name, bad_payload in (
                ("compact_date.tsv.gz", f"#\t20261230\t5\n" + "\n".join(rows) + "\n"),
                ("no_nl.tsv.gz", "#\t2026-12-30\t5\n" + "\n".join(rows)),
                ("bad_rule.tsv.gz", "#\t2026-12-30\t1\nC\tr:1\t47.37\t8.54\tspeed\t50\tt:0\t\t\tk\n"),
                ("unpaired_end.tsv.gz", "#\t2026-12-30\t1\nC\tr:1\t47.37\t8.54\taverage_speed\t50\tt:0\t47.38\t\th\n"),
            ):
                bad_path = tmp_dir / bad_name
                bad_path.write_bytes(gzip.compress(bad_payload.encode("utf-8"), mtime=0))
                with self.assertRaises(RuntimeError, msg=bad_name):
                    check_bundled_cameras(
                        bad_path,
                        min_gz_bytes=1,
                        min_raw_bytes=1,
                        min_total=1,
                        min_relations=1,
                        min_show=0,
                        min_hide=0,
                        min_danger_zone=0,
                        min_no_warnings=0,
                        check_boxes=False,
                    )

            # Size bounds (max_gz_bytes, min_raw_bytes) fail when violated.
            with self.assertRaises(RuntimeError):
                check_bundled_cameras(
                    good,
                    min_gz_bytes=1,
                    max_gz_bytes=10,
                    min_raw_bytes=1,
                    min_total=5,
                    min_relations=2,
                    min_show=1,
                    min_hide=2,
                    min_danger_zone=1,
                    min_no_warnings=1,
                    check_boxes=False,
                )
            with self.assertRaises(RuntimeError):
                check_bundled_cameras(
                    good,
                    min_gz_bytes=1,
                    min_raw_bytes=10_000,
                    min_total=5,
                    min_relations=2,
                    min_show=1,
                    min_hide=2,
                    min_danger_zone=1,
                    min_no_warnings=1,
                    check_boxes=False,
                )

    def test_check_bundled_cameras_country_and_anchor_boxes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = pathlib.Path(tmp)
            rows: list[str] = []
            idx = 0
            for _, south, west, north, east, min_box_count in build_cameras.ANCHOR_BOXES:
                lat = (south + north) / 2.0
                lon = (west + east) / 2.0
                for _ in range(min_box_count):
                    rows.append(f"C\tr:{idx}\t{lat:.5f}\t{lon:.5f}\tspeed\t50\tt:0\t\t\t")
                    idx += 1
            for _ in range(MIN_BUNDLED_LIECHTENSTEIN_CAMERAS):
                rows.append(f"C\tr:{idx}\t47.14000\t9.52000\tspeed\t50\tt:0\t\t\th")
                idx += 1
            for _ in range(MIN_BUNDLED_CH_LI_CORE_HIDE):
                rows.append(f"C\tr:{idx}\t47.37000\t8.54000\tspeed\t50\tt:0\t\t\th")
                idx += 1
            for _ in range(MIN_BUNDLED_FR_METRO_DANGER):
                rows.append(f"C\tn:{idx}\t48.85000\t2.35000\tspeed\t50\tn:0\t\t\tz")
                idx += 1
            for _ in range(MIN_BUNDLED_DE_CORE_NO_WARNINGS):
                rows.append(f"C\tn:{idx}\t52.52000\t13.40000\tspeed\t50\tn:0\t\t\tw")
                idx += 1

            path = tmp_dir / "world.tsv.gz"
            payload = (f"#\t2026-12-30\t{len(rows)}\n" + "\n".join(rows) + "\n").encode("utf-8")
            path.write_bytes(gzip.compress(payload, mtime=0))
            summary = check_bundled_cameras(
                path,
                min_gz_bytes=1,
                min_raw_bytes=1,
                min_total=len(rows),
                min_relations=100,
                min_show=MIN_BUNDLED_DE_CORE_NO_WARNINGS,
                min_hide=MIN_BUNDLED_CH_LI_CORE_HIDE,
                min_danger_zone=MIN_BUNDLED_FR_METRO_DANGER,
                min_no_warnings=MIN_BUNDLED_DE_CORE_NO_WARNINGS,
                check_boxes=True,
            )
            self.assertIn(f"rows={len(rows)}", summary)

            # Dropping Liechtenstein hidden cameras fails check_boxes=True.
            no_li_rows = [r for r in rows if "\t47.14000\t9.52000\t" not in r]
            no_li = tmp_dir / "no_li.tsv.gz"
            no_li.write_bytes(
                gzip.compress(
                    (f"#\t2026-12-30\t{len(no_li_rows)}\n" + "\n".join(no_li_rows) + "\n").encode("utf-8"),
                    mtime=0,
                )
            )
            with self.assertRaises(RuntimeError):
                check_bundled_cameras(
                    no_li,
                    min_gz_bytes=1,
                    min_raw_bytes=1,
                    min_total=len(no_li_rows),
                    min_relations=100,
                    min_show=MIN_BUNDLED_DE_CORE_NO_WARNINGS,
                    min_hide=MIN_BUNDLED_CH_LI_CORE_HIDE,
                    min_danger_zone=MIN_BUNDLED_FR_METRO_DANGER,
                    min_no_warnings=MIN_BUNDLED_DE_CORE_NO_WARNINGS,
                    check_boxes=True,
                )

    def test_bundled_cameras_dataset_is_present_and_valid(self) -> None:
        check_bundled_cameras(BUNDLED_CAMERAS_PATH)
        check_bundled_borders(BUNDLED_BORDERS_PATH)

    def test_boundaries_rules_holes_and_section_stricter_end(self) -> None:
        # Synthetic CH square (46..48, 6..10) with an enclave hole (47.65..47.75, 8.65..8.75),
        # LI square (47.0..47.3, 9.45..9.65), FR multipolygon ((48..51, 2..8)) + island ((-21.5..-20.5, 55..56)),
        # and DE square (50..54, 8..14).
        boundaries_tsv = "\n".join(
            [
                "?r\t?iso\t?wkt",
                '<https://www.openstreetmap.org/relation/51701>\t"CH"\t"POLYGON((6.0 46.0, 10.0 46.0, 10.0 48.0, 6.0 48.0, 6.0 46.0),(8.65 47.65, 8.75 47.65, 8.75 47.75, 8.65 47.75, 8.65 47.65))"^^<http://www.opengis.net/ont/geosparql#wktLiteral>',
                '<https://www.openstreetmap.org/relation/1155955>\t"LI"\t"POLYGON((9.45 47.0, 9.65 47.0, 9.65 47.3, 9.45 47.3, 9.45 47.0))"',
                '<https://www.openstreetmap.org/relation/2202162>\t"FR"\t"MULTIPOLYGON(((2.0 48.0, 8.0 48.0, 8.0 51.0, 2.0 51.0, 2.0 48.0)),((55.0 -21.5, 56.0 -21.5, 56.0 -20.5, 55.0 -20.5, 55.0 -21.5)))"',
                '<https://www.openstreetmap.org/relation/51477>\t"DE"\t"POLYGON((8.0 50.0, 14.0 50.0, 14.0 54.0, 8.0 54.0, 8.0 50.0))"',
            ]
        ) + "\n"
        boundaries = build_cameras.parse_boundaries_tsv(boundaries_tsv)
        build_cameras.validate_boundaries(boundaries)

        self.assertEqual("h", build_cameras.rule_for_point(47.55, 7.59, boundaries))   # CH
        self.assertEqual("", build_cameras.rule_for_point(47.70, 8.70, boundaries))    # Enclave hole inside CH
        self.assertEqual("h", build_cameras.rule_for_point(47.14, 9.52, boundaries))   # LI
        self.assertEqual("z", build_cameras.rule_for_point(48.57, 7.75, boundaries))   # FR mainland
        self.assertEqual("z", build_cameras.rule_for_point(-20.88, 55.45, boundaries)) # FR overseas
        self.assertEqual("w", build_cameras.rule_for_point(52.52, 13.40, boundaries))  # DE
        self.assertEqual("", build_cameras.rule_for_point(48.20, 16.37, boundaries))   # AT

        # Missing DE must fail validate_boundaries.
        with self.assertRaises(RuntimeError):
            build_cameras.validate_boundaries({"CH": boundaries["CH"], "LI": boundaries["LI"], "FR": boundaries["FR"]})

        # Cross-border average_speed section takes stricter rule of its two ends:
        # Show -> Hide => Hide, Show -> DangerZone => DangerZone, Show -> NoWarnings => NoWarnings,
        # FR <-> DE => x (danger zone without exact spot, never warned in Germany).
        records = [
            build_cameras.CameraRecord("n:1", 47.70, 8.70, "speed", "50", ""),
            build_cameras.CameraRecord("r:2", 45.50, 7.50, "average_speed", "110", "t:0", end_lat=46.50, end_lon=7.50),
            build_cameras.CameraRecord("r:3", 47.90, 5.50, "average_speed", "110", "t:0", end_lat=48.10, end_lon=5.50),
            build_cameras.CameraRecord("r:4", 48.20, 5.90, "average_speed", "110", "t:90", end_lat=47.50, end_lon=6.50),
            build_cameras.CameraRecord("r:5", 49.50, 10.00, "average_speed", "110", "t:0", end_lat=50.50, end_lon=10.00),
            build_cameras.CameraRecord("r:6", 50.50, 7.50, "average_speed", "110", "t:90", end_lat=50.50, end_lon=8.50),
            build_cameras.CameraRecord("r:7", 50.50, 8.50, "average_speed", "110", "t:270", end_lat=50.50, end_lon=7.50),
        ]
        ruled = build_cameras.apply_country_rules(records, boundaries)
        self.assertEqual(["", "h", "z", "h", "w", "x", "x"], [r.rule for r in ruled])

        # Overlapping FR + DE boundary polygon point must emit "x", never "z".
        overlap_tsv = (
            "?r\t?iso\t?wkt\n"
            '<https://www.openstreetmap.org/relation/2202162>\t"FR"\t"POLYGON((7.0 48.0, 8.0 48.0, 8.0 49.0, 7.0 49.0, 7.0 48.0))"\n'
            '<https://www.openstreetmap.org/relation/51477>\t"DE"\t"POLYGON((7.5 48.0, 8.5 48.0, 8.5 49.0, 7.5 49.0, 7.5 48.0))"\n'
        )
        overlap_bounds = build_cameras.parse_boundaries_tsv(overlap_tsv)
        self.assertEqual("x", build_cameras.rule_for_point(48.5, 7.75, overlap_bounds))

        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = pathlib.Path(tmp)
            nodes_path = tmp_dir / "n.tsv"
            rels_path = tmp_dir / "r.tsv"
            bounds_path = tmp_dir / "b.tsv"
            out_path = tmp_dir / "out.tsv.gz"
            nodes_path.write_text(
                "?n\t?geom\t?maxspeed\t?dir\t?enf\n"
                "<https://www.openstreetmap.org/node/1>\tPOINT(7.59000 47.55000)\t\"50\"\t\t\"maxspeed\"\n"
                "<https://www.openstreetmap.org/node/2>\tPOINT(9.52000 47.14000)\t\"50\"\t\t\"maxspeed\"\n"
                "<https://www.openstreetmap.org/node/3>\tPOINT(7.75000 48.57000)\t\"50\"\t\t\"maxspeed\"\n"
                "<https://www.openstreetmap.org/node/4>\tPOINT(13.40000 52.52000)\t\"50\"\t\t\"maxspeed\"\n"
                "<https://www.openstreetmap.org/node/5>\tPOINT(16.37000 48.20000)\t\"50\"\t\t\"maxspeed\"\n",
                encoding="utf-8",
            )
            rels_path.write_text("?r\t?enf\t?maxspeed\t?rdir\t?role\t?m\t?mgeom\t?mdir\t?mpos\n", encoding="utf-8")
            bounds_path.write_text(boundaries_tsv, encoding="utf-8")
            borders_out = tmp_dir / "borders.tsv.gz"
            rc = build_cameras.main(
                [
                    "--nodes-tsv",
                    str(nodes_path),
                    "--rels-tsv",
                    str(rels_path),
                    "--boundaries-tsv",
                    str(bounds_path),
                    "--borders-out",
                    str(borders_out),
                    "--date",
                    "2026-12-30",
                    "--skip-validate",
                    "--out",
                    str(out_path),
                ]
            )
            self.assertEqual(0, rc)
            rows = gzip.decompress(out_path.read_bytes()).decode("utf-8").splitlines()[1:]
            self.assertEqual(["h", "h", "", "z", "w"], [row.split("\t")[9] for row in rows])
            check_bundled_borders(borders_out, min_gz_bytes=1, min_raw_bytes=1)


def main(argv: list[str] | None = None) -> int:
    args = sys.argv[1:] if argv is None else argv
    if args and args[0] == "--check-bundled":
        target = pathlib.Path(args[1]) if len(args) >= 2 else BUNDLED_CAMERAS_PATH
        print(check_bundled_cameras(target))
        if len(args) < 2:
            print(check_bundled_borders(BUNDLED_BORDERS_PATH))
        return 0
    unittest.main(argv=[sys.argv[0], *args])
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
