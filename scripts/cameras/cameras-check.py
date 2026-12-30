#!/usr/bin/env python3
"""Self-tests for scripts/cameras/build-cameras.py."""
from __future__ import annotations

import datetime as dt
import gzip
import importlib.util
import io
import pathlib
import random
import sys
import tempfile
import unittest
from unittest import mock

HERE = pathlib.Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("build_cameras", HERE / "build-cameras.py")
assert SPEC and SPEC.loader
build_cameras = importlib.util.module_from_spec(SPEC)
sys.modules["build_cameras"] = build_cameras
SPEC.loader.exec_module(build_cameras)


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
        # Build synthetic dataset meeting all anchor boxes and total >= 50,000
        records: list[build_cameras.CameraRecord] = []
        boxes = [
            (47.0, 8.0, 12_000, True),    # Central Europe (relations)
            (52.0, -1.0, 5_000, False),   # UK
            (40.0, -75.0, 10_000, False), # North America
            (-23.0, -46.0, 10_000, False),# South America
            (35.0, 139.0, 10_000, False), # Asia
            (-33.0, 151.0, 2_000, False), # Oceania
            (0.0, 36.0, 2_000, False),    # Africa
        ]
        idx = 0
        for lat, lon, count, is_rel in boxes:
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
                    )
                )
                idx += 1
        build_cameras.validate_cameras(records)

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

        # Default date is UTC
        with tempfile.TemporaryDirectory() as tmp:
            out_path = pathlib.Path(tmp) / "out.tsv.gz"
            nodes_path = pathlib.Path(tmp) / "n.tsv"
            rels_path = pathlib.Path(tmp) / "r.tsv"
            nodes_path.write_text(SAMPLE_NODES_TSV, encoding="utf-8")
            rels_path.write_text(SAMPLE_RELS_TSV, encoding="utf-8")
            fake_utc = dt.datetime(2026, 12, 31, 0, 5, tzinfo=dt.timezone.utc)
            with mock.patch.object(build_cameras.dt, "datetime") as mock_dt:
                mock_dt.now.return_value = fake_utc
                mock_dt.timezone = dt.timezone
                build_cameras.main(
                    ["--nodes-tsv", str(nodes_path), "--rels-tsv", str(rels_path), "--skip-validate", "--out", str(out_path)]
                )
            header = gzip.decompress(out_path.read_bytes()).decode("utf-8").splitlines()[0]
            self.assertEqual("#\t2026-12-31\t7", header)


if __name__ == "__main__":
    unittest.main()
