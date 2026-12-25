#!/usr/bin/env python3
"""Serves recorded Photon and Pinakes answers on 127.0.0.1 for the emulator search test, so the
test needs no public network. A query from the fixture set (queries.json) gets its recorded answer,
any other query an empty one; other routes (the place page's card reads) a 404, as for a link
Pinakes does not know. The wheelchair access and vegan layers' Overpass queries (a POST to /api/interpreter)
for Zürich's grid cell (546, 3031) get ovp.dresel.systems' recorded answers
(../overpass/wheelchair-zurich-cell-full.tsv and ../overpass/vegan-zurich-cell.tsv); one for any other cell an answer that holds no map
there (no street), which the app takes as "nothing there" once no server of its list has the cell.
Every request is logged as one JSON line (path, q, uri, bbox, User-Agent; the Overpass query's bbox).

Usage: search_fixture_server.py <port> <fixture dir> <request log>
"""
import json
import re
import sys
import unicodedata
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

port = int(sys.argv[1])
fixtures = sys.argv[2]
log_path = sys.argv[3]


def fold(text: str) -> str:
    return " ".join(text.casefold().split())


with open(f"{fixtures}/queries.json", encoding="utf-8") as f:
    SLUGS = {fold(case["query"]): case["fixture"] for case in json.load(f)["queries"]}

EMPTY = {"/api": {"type": "FeatureCollection", "features": []}, "/v1/search": {"items": [], "cursor": None, "reach_truncated": False}}
FILES = {"/api": "photon", "/v1/search": "pinakes"}
OPEN_METEO_FIXTURE = "../place/open-meteo-zurich.json"
FORAGING_FINDS = {
    "items": [
        {
            "id": "foraging-grid-1",
            "uri": "geo:47.36,8.55",
            "status": "ok",
            "type": "Place",
            "type_path": ["Thing", "Place"],
            "name": None,
            "point": {"lat": 47.36, "lon": 8.55},
            "collections": 0,
        },
        {
            "id": "foraging-exact-1",
            "uri": "https://www.openstreetmap.org/node/999001",
            "status": "ok",
            "type": "Place",
            "type_path": ["Thing", "Place"],
            "name": "Exact Mushroom Patch",
            "point": {"lat": 47.358, "lon": 8.552},
            "collections": 0,
        },
    ],
    "cursor": None,
    "reach_truncated": False,
}
WHEELCHAIR_CELL = "[bbox:47.359375,8.531250,47.375000,8.546875]"
FORAGING_FOREST_CELL = "[bbox:47.343750,8.546875,47.359375,8.562500]"
TRAIL_CONDITIONS_CELL = "[bbox:47.343750,8.484375,47.359375,8.500000]"
NO_MAP_WHEELCHAIR = "probe\t1\t\t\t0\t\t\nend\t2\t\t\t\t\t\n"
NO_MAP_VEGAN = "probe\t1\t\t\t0\t\nend\t2\t\t\t\t\n"
NO_MAP_FOREST = "probe\t1\t\t\t0\t\nend\t2\t\t\t\t\n"
NO_MAP_TRAILS = json.dumps({"elements": [{"type": "probe", "id": 1, "tags": {"name": "0"}}, {"type": "end", "id": 2}]})


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):  # noqa: N802 (http.server's name)
        url = urlparse(self.path)
        # None for requests without text (the place page's card and area requests).
        q = parse_qs(url.query).get("q", [None])[0]
        with open(log_path, "a", encoding="utf-8") as log:
            uri = parse_qs(url.query).get("uri", [None])[0]
            bbox = parse_qs(url.query).get("bbox", [None])[0]
            tags = parse_qs(url.query).get("tags", [None])[0]
            line = {"path": url.path, "q": q, "uri": uri, "bbox": bbox, "tags": tags, "ua": self.headers.get("User-Agent", "")}
            log.write(json.dumps(line) + "\n")
        if url.path == "/v1/forecast":
            lats = parse_qs(url.query).get("latitude", [""])[0].split(",")
            with open(f"{fixtures}/{OPEN_METEO_FIXTURE}", "rb") as f:
                one = json.loads(f.read().decode("utf-8"))
            payload = one if len(lats) <= 1 else [one for _ in lats]
            body = json.dumps(payload).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if url.path == "/reverse":
            with open(f"{fixtures}/zuerich.photon.json", "rb") as f:
                body = f.read()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if url.path not in FILES:
            self.send_error(404)
            return
        slug = SLUGS.get(fold(unicodedata.normalize("NFC", q))) if q is not None else None
        if slug:
            with open(f"{fixtures}/{slug}.{FILES[url.path]}.json", "rb") as f:
                body = f.read()
        elif url.path == "/v1/search" and tags and "foraging" in tags.split(","):
            body = json.dumps(FORAGING_FINDS).encode("utf-8")
        else:
            body = json.dumps(EMPTY[url.path]).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):  # noqa: N802 (http.server's name)
        url = urlparse(self.path)
        length = int(self.headers.get("Content-Length", "0"))
        query = parse_qs(self.rfile.read(length).decode("utf-8")).get("data", [""])[0]
        bbox = re.search(r"\[bbox:([^\]]*)\]", query)
        vegan = "diet:vegan" in query
        forest = "leaf_type" in query
        trails = "sac_scale" in query
        with open(log_path, "a", encoding="utf-8") as log:
            line = {
                "path": url.path,
                "q": None,
                "uri": None,
                "bbox": bbox and bbox.group(1),
                "ua": self.headers.get("User-Agent", ""),
                "leaf_type": forest,
                "sac_scale": trails,
            }
            log.write(json.dumps(line) + "\n")
        if url.path != "/api/interpreter":
            self.send_error(404)
            return
        content_type = "text/csv; charset=utf-8"
        if trails:
            content_type = "application/json; charset=utf-8"
            if TRAIL_CONDITIONS_CELL in query:
                with open(f"{fixtures}/../overpass/trails-uetliberg-cell.json", "rb") as f:
                    body = f.read()
            else:
                body = NO_MAP_TRAILS.encode("utf-8")
        elif forest:
            if FORAGING_FOREST_CELL in query:
                with open(f"{fixtures}/../overpass/forest-zurich-cell.tsv", "rb") as f:
                    body = f.read()
            else:
                body = NO_MAP_FOREST.encode()
        elif WHEELCHAIR_CELL in query:
            fixture = "vegan-zurich-cell.tsv" if vegan else "wheelchair-zurich-cell-full.tsv"
            with open(f"{fixtures}/../overpass/{fixture}", "rb") as f:
                body = f.read()
        else:
            body = (NO_MAP_VEGAN if vegan else NO_MAP_WHEELCHAIR).encode()
        self.send_response(200)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass


ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()
