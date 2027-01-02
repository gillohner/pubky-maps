#!/usr/bin/env python3
"""Serves two tiny map styles (light.json, dark.json) for the emulator offline-maps test, so it needs
no public network. The light style is served already expired (max-age=0, as OpenFreeMap's is a day
after it was fetched), the dark one `must-revalidate` too (MapLibre holds it back until the server
says it is unchanged), so each map load asks for them again and, with the server gone, the app must
keep the cached copies. Both styles take their vector source from source.json (a TileJSON that the
map must check again at every load, as OpenFreeMap's does after an hour), whose tile addresses carry the
current release of the map data: GET /release/<n> moves them, as a map server does with each release.
Every tile is one water polygon over the whole tile, so a drawn map is the styles' water colour and a
missing tile the background colour, and a grid of points labelled as the city "Fixture Town"
(OpenMapTiles' place layer, drawn as dots in the water colour), for the name of a downloaded area;
every zoom 14 tile also holds a point of interest named "Fixture Bakery" (OpenMapTiles' poi layer, an
id of its own per tile), for search in the offline area. POST /overpass answers an Overpass query for
the area's place details as Overpass does (CSV of the query's columns, then its end line): every
bakery in the query's box is open 24/7 and has a phone number. Each tile answers after a short wait, so
parallel requests overlap; every request is logged as one JSON line (path, User-Agent, how many tile
requests were open at once, an Overpass query).

Usage: offline_fixture_server.py <port> <request log>
"""
import json
import math
import re
import struct
import sys
import threading
import time
import urllib.parse
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

WATER = {"/light.json": ("#f2efe9", "#3c78d8"), "/dark.json": ("#2b2d31", "#1c4587")}
STYLE_CACHE = {"/light.json": "max-age=0", "/dark.json": "max-age=0, must-revalidate"}


def style(background: str, water: str, port: int) -> dict:
    return {
        "version": 8,
        "sources": {"fixture": {"type": "vector", "url": f"http://127.0.0.1:{port}/source.json"}},
        "layers": [
            {"id": "background", "type": "background", "paint": {"background-color": background}},
            {"id": "water", "type": "fill", "source": "fixture", "source-layer": "water", "paint": {"fill-color": water}},
            # Dots, not text: a label needs glyphs, and the app finds the places in either.
            {
                "id": "place",
                "type": "circle",
                "source": "fixture",
                "source-layer": "place",
                "paint": {"circle-color": water, "circle-radius": 3},
            },
        ],
    }


def varint(value: int) -> bytes:
    out = bytearray()
    while True:
        byte = value & 0x7F
        value >>= 7
        if value:
            out.append(byte | 0x80)
        else:
            out.append(byte)
            return bytes(out)


def field(number: int, payload: bytes) -> bytes:
    """A length-delimited protobuf field."""
    return varint(number << 3 | 2) + varint(len(payload)) + payload


def zigzag(value: int) -> int:
    return (value << 1) ^ (value >> 31)


def water_tile() -> bytes:
    """A Mapbox Vector Tile with layer "water": one square a little larger than the tile."""
    edge, size = -64, 4096 + 128
    geometry = [
        1 | 1 << 3, zigzag(edge), zigzag(edge),  # MoveTo
        2 | 3 << 3, zigzag(size), zigzag(0), zigzag(0), zigzag(size), zigzag(-size), zigzag(0),  # LineTo x3
        7 | 1 << 3,  # ClosePath
    ]
    feature = varint(1 << 3) + varint(1) + varint(3 << 3) + varint(3) + field(4, b"".join(varint(v) for v in geometry))
    layer = varint(15 << 3) + varint(2) + field(1, b"water") + field(2, feature) + varint(5 << 3) + varint(4096)
    return field(3, layer)


def place_layer() -> bytes:
    """OpenMapTiles' place layer: a city named "Fixture Town" at each of 8 x 8 points over the tile, so
    a few of them are in the frame at every zoom the area picker shows. Each is a feature of its own,
    as a town's label is."""
    keys = [b"name", b"class"]
    values = [b"Fixture Town", b"city"]
    step = 4096 // 8
    features = b""
    for row in range(8):
        for column in range(8):
            geometry = [1 | 1 << 3, zigzag(step // 2 + column * step), zigzag(step // 2 + row * step)]
            features += field(
                2,
                varint(1 << 3) + varint(1 + row * 8 + column)
                + field(2, b"".join(varint(v) for v in (0, 0, 1, 1)))
                + varint(3 << 3) + varint(1)
                + field(4, b"".join(varint(v) for v in geometry)),
            )
    layer = varint(15 << 3) + varint(2) + field(1, b"place") + features
    layer += b"".join(field(3, key) for key in keys) + b"".join(field(4, field(1, value)) for value in values)
    return field(3, layer + varint(5 << 3) + varint(4096))


def bakery_layer(x: int, y: int) -> bytes:
    """OpenMapTiles' poi layer with one bakery in the middle of tile 14/x/y (OSM node id x*100000+y)."""
    keys = [b"name", b"class", b"subclass"]
    values = [b"Fixture Bakery", b"shop", b"bakery"]
    geometry = [1 | 1 << 3, zigzag(2048), zigzag(2048)]
    feature = (
        varint(1 << 3) + varint((x * 100000 + y) * 10 + 1)
        + field(2, b"".join(varint(v) for v in (0, 0, 1, 1, 2, 2)))
        + varint(3 << 3) + varint(1)
        + field(4, b"".join(varint(v) for v in geometry))
    )
    layer = varint(15 << 3) + varint(2) + field(1, b"poi") + field(2, feature)
    layer += b"".join(field(3, key) for key in keys) + b"".join(field(4, field(1, value)) for value in values)
    return field(3, layer + varint(5 << 3) + varint(4096))


def solid_png(width: int, height: int, rgb: tuple[int, int, int]) -> bytes:
    """A minimal RGB PNG tile for the Satellite fixture in frame-timing runs."""
    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    row = b"\x00" + bytes(rgb) * width
    raw = zlib.compress(row * height)
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", raw) + chunk(b"IEND", b"")


TILE = water_tile() + place_layer()
SAT_TILE = solid_png(256, 256, (54, 78, 52))

BAKERY_HOURS = "24/7"
BAKERY_PHONE = "+41 44 000 00 00"


def tile_of(lat: float, lon: float) -> tuple[int, int]:
    """The zoom 14 tile at a point."""
    if not (math.isfinite(lat) and math.isfinite(lon) and -90.0 <= lat <= 90.0 and -180.0 <= lon <= 180.0):
        raise ValueError(f"coordinates out of range: ({lat}, {lon})")
    clamped_lat = max(-85.05112878, min(85.05112878, lat))
    n = 2**14
    x = int((lon + 180) / 360 * n)
    y = int((1 - math.asinh(math.tan(math.radians(clamped_lat))) / math.pi) / 2 * n)
    return x, y


def bakery_point(x: int, y: int) -> tuple[float, float]:
    """The point (lat, lon) of the bakery of zoom 14 tile x/y: the tile's middle."""
    n = 2**14
    lon = (x + 0.5) / n * 360 - 180
    lat = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * (y + 0.5) / n))))
    return lat, lon


def overpass_answer(query: str) -> bytes:
    """The bakeries in the query's box (as Overpass, only those whose point is inside it, not every one
    of a tile the box touches), open 24/7 with a phone, as CSV of the query's columns (type, id, then
    OSM tags), and the line its `make end; out;` gives."""
    columns = re.search(r"\[out:csv\(([^;]*);", query).group(1).split(",")
    south, west, north, east = map(float, re.search(r"\[bbox:([^\]]*)\]", query).group(1).split(","))
    (west_x, north_y), (east_x, south_y) = tile_of(north, west), tile_of(south, east)
    if east_x >= west_x and south_y >= north_y and (east_x - west_x + 1) * (south_y - north_y + 1) > 100_000:
        raise ValueError("bbox spans too many tiles")
    rows = []
    for x in range(west_x, east_x + 1):
        for y in range(north_y, south_y + 1):
            lat, lon = bakery_point(x, y)
            if not (south <= lat <= north and west <= lon <= east):
                continue
            tags = {
                "::type": "node",
                "::id": str(x * 100000 + y),
                '"opening_hours"': BAKERY_HOURS,
                '"phone"': BAKERY_PHONE,
                '"payment:lightning"': "yes",
            }
            rows.append("\t".join(tags.get(column, "") for column in columns))
    rows.append("\t".join(["end", "1"] + [""] * (len(columns) - 2)))
    return ("\n".join(rows) + "\n").encode()


class FixtureServer(ThreadingHTTPServer):
    """HTTP/1.1 multi-threaded fixture server with ample backlog and silent client-disconnect handling."""

    daemon_threads = True
    request_queue_size = 64

    def __init__(self, server_address: tuple[str, int], handler_class: type[BaseHTTPRequestHandler], log_path: str) -> None:
        self.log_path = log_path
        self.state_lock = threading.Lock()
        self.log_lock = threading.Lock()
        self.open_tiles = 0
        self.release = 1
        super().__init__(server_address, handler_class)
        self.port = self.server_address[1]

    def handle_error(self, request, client_address) -> None:
        _, exc, _ = sys.exc_info()
        if isinstance(exc, ConnectionError):
            return
        super().handle_error(request, client_address)


class Handler(BaseHTTPRequestHandler):
    # Keep HTTP/1.1 connections open so adb reverse does not tear down an unread response on adbd's
    # 1 s close-flush timeout while the emulator app pauses in GC or SwiftShader.
    protocol_version = "HTTP/1.1"

    def log_line(self, extra: dict) -> None:
        line = json.dumps({"path": self.path, "ua": self.headers.get("User-Agent", ""), **extra}) + "\n"
        with self.server.log_lock:
            with open(self.server.log_path, "a", encoding="utf-8") as log:
                log.write(line)

    def send(self, status: int, body: bytes, content_type: str, max_age: int = 86400, cache: str = "") -> None:
        try:
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", cache or f"max-age={max_age}")
            if self.close_connection:
                self.send_header("Connection", "close")
            self.end_headers()
            if body:
                self.wfile.write(body)
            self.wfile.flush()
        except ConnectionError:
            self.close_connection = True

    def do_GET(self):  # noqa: N802 (http.server's name)
        srv: FixtureServer = self.server
        if self.path in WATER:
            self.log_line({})
            self.send(
                200,
                json.dumps(style(*WATER[self.path], srv.port)).encode(),
                "application/json",
                cache=STYLE_CACHE[self.path],
            )
        elif self.path == "/source.json":
            with srv.state_lock:
                rel = srv.release
            self.log_line({"release": rel})
            tilejson = {
                "tilejson": "3.0.0",
                "tiles": [f"http://127.0.0.1:{srv.port}/tiles/{rel}/{{z}}/{{x}}/{{y}}.pbf"],
                "minzoom": 0,
                "maxzoom": 14,
            }
            self.send(200, json.dumps(tilejson).encode(), "application/json", max_age=0)
        elif self.path.startswith("/release/"):
            with srv.state_lock:
                srv.release = int(self.path.rsplit("/", 1)[1])
            self.send(200, b"", "text/plain")
        elif self.path.startswith("/tiles/"):
            with srv.state_lock:
                srv.open_tiles += 1
                at_once = srv.open_tiles
            try:
                self.log_line({"open": at_once})
                time.sleep(0.3)
            finally:
                with srv.state_lock:
                    srv.open_tiles -= 1
            parts = self.path.split("?")[0].removesuffix(".pbf").split("/")
            body = TILE
            if len(parts) == 6 and parts[3] == "14":
                body = TILE + bakery_layer(int(parts[4]), int(parts[5]))
            self.send(200, body, "application/x-protobuf")
        elif self.path.startswith("/sat/"):
            self.log_line({})
            self.send(200, SAT_TILE, "image/png")
        else:
            self.log_line({})
            self.send(404, b"", "text/plain")

    def do_POST(self):  # noqa: N802 (http.server's name)
        if self.headers.get_all("Transfer-Encoding"):
            self.close_connection = True
            self.send(400, b"", "text/plain", cache="no-store")
            return
        cl_values = self.headers.get_all("Content-Length") or []
        if not cl_values:
            self.close_connection = True
            self.send(411, b"", "text/plain", cache="no-store")
            return
        raw_length = cl_values[0].strip()
        if len(cl_values) != 1 or not raw_length.isascii() or not raw_length.isdigit():
            self.close_connection = True
            self.send(400, b"", "text/plain", cache="no-store")
            return
        length = int(raw_length)
        raw_body = self.rfile.read(length) if length else b""
        if len(raw_body) != length:
            self.close_connection = True
            return
        try:
            body = raw_body.decode("utf-8")
        except UnicodeDecodeError:
            self.close_connection = True
            self.send(400, b"", "text/plain", cache="no-store")
            return
        if self.path == "/overpass":
            query = urllib.parse.parse_qs(body).get("data", [""])[0]
            try:
                answer = overpass_answer(query)
            except (AttributeError, ValueError):
                self.send(400, b"", "text/plain", cache="no-store")
                return
            self.log_line({"query": query})
            self.send(200, answer, "text/csv", max_age=0)
        else:
            self.log_line({})
            self.send(404, b"", "text/plain")

    def log_message(self, *args):
        pass


def main(argv: list[str] | None = None) -> None:
    args = sys.argv[1:] if argv is None else argv
    port = int(args[0])
    log_path = args[1]
    with FixtureServer(("127.0.0.1", port), Handler, log_path) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()
