#!/usr/bin/env python3
"""Checks scripts/ci/offline_fixture_server.py, StartSteps.kt's map-drawn timeout, and
.github/workflows/android.yml wiring:

- Handler speaks HTTP/1.1 with keep-alive across sequential requests (styles, TileJSON, vector
  tiles, satellite PNGs, Overpass POST) on one TCP connection, so adb reverse never closes an
  in-flight response before the emulator finishes reading;
- a slow reader pausing past adbd's 1 s flush window after the server receives the request still
  reads the full tile and reuses the open connection;
- FixtureServer uses daemon_threads = True and request_queue_size >= 64, handles 12 concurrent
  tile requests without drops, and resets open_tiles to 0;
- a client disconnecting during the 0.3 s tile wait leaves open_tiles at 0 and no traceback on
  stderr;
- StartSteps.kt gives MAP_DRAWN_WAIT_MS at least 90 s (90_000L);
- android.yml runs offline-fixture-server-check.py in the build job.

CI: android.yml, build job.

Usage: offline-fixture-server-check.py
"""
import concurrent.futures
import contextlib
import http.client
import importlib.util
import io
import json
import re
import socket
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
SERVER_SCRIPT = HERE / "offline_fixture_server.py"
START_STEPS = ROOT / "baselineprofile/src/main/kotlin/to/pubky/maps/baselineprofile/StartSteps.kt"
ANDROID_YML = ROOT / ".github/workflows/android.yml"
failures: list[str] = []


def expect(cond: bool, what: str) -> None:
    if not cond:
        failures.append(what)


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def read_http_response(sock: socket.socket) -> tuple[bytes, bytes]:
    buf = bytearray()
    while b"\r\n\r\n" not in buf:
        chunk = sock.recv(4096)
        if not chunk:
            break
        buf.extend(chunk)
    header_end = buf.find(b"\r\n\r\n")
    if header_end < 0:
        return bytes(buf), b""
    head = bytes(buf[:header_end])
    rest = bytearray(buf[header_end + 4 :])
    length = 0
    for line in head.split(b"\r\n")[1:]:
        name, _, val = line.partition(b":")
        if name.strip().lower() == b"content-length":
            length = int(val.strip())
    while len(rest) < length:
        chunk = sock.recv(4096)
        if not chunk:
            break
        rest.extend(chunk)
    return head, bytes(rest[:length])


def wait_for_log_count(log_path: Path, count: int, timeout: float = 3.0) -> list[dict]:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if log_path.exists():
            lines = [json.loads(line) for line in log_path.read_text(encoding="utf-8").splitlines() if line.strip()]
            if len(lines) >= count:
                return lines
        time.sleep(0.02)
    return []


# 1. Static checks: StartSteps MAP_DRAWN_WAIT_MS >= 90_000L and android.yml wiring.
start_steps_text = START_STEPS.read_text(encoding="utf-8")
wait_match = re.search(r"const\s+val\s+MAP_DRAWN_WAIT_MS\s*=\s*([0-9_]+)L", start_steps_text)
expect(
    wait_match is not None and int(wait_match.group(1).replace("_", "")) >= 90_000,
    f"StartSteps.kt MAP_DRAWN_WAIT_MS should be >= 90_000L, found {wait_match.group(1) if wait_match else 'missing'}",
)

yml_text = ANDROID_YML.read_text(encoding="utf-8")
build_tools_match = re.search(r"- name: release and CI tools\n(.*?)(?=\n      - name:|\Z)", yml_text, re.DOTALL)
expect(
    build_tools_match is not None and "python3 -I scripts/ci/offline-fixture-server-check.py" in build_tools_match.group(1),
    "android.yml build job (release and CI tools) does not run scripts/ci/offline-fixture-server-check.py",
)

# 2. Import check: FixtureServer backlog and daemon_threads, no top-level serve on import.
import_probe = subprocess.run(
    [
        sys.executable,
        "-I",
        "-c",
        (
            "import sys; sys.path.insert(0, %r); import offline_fixture_server as s; "
            "assert s.FixtureServer.daemon_threads is True; "
            "assert s.FixtureServer.request_queue_size >= 64; "
            "assert s.Handler.protocol_version == 'HTTP/1.1'"
        )
        % str(HERE),
    ],
    capture_output=True,
    text=True,
    timeout=3,
    check=False,
)
expect(
    import_probe.returncode == 0,
    f"offline_fixture_server module check failed (code {import_probe.returncode}): {import_probe.stderr.strip()}",
)

# 3. Live subprocess HTTP/1.1 keep-alive, slow-reader, burst concurrency, and disconnect checks.
with tempfile.TemporaryDirectory() as tmp:
    tmp_path = Path(tmp)
    log_path = tmp_path / "requests.jsonl"
    port = free_port()
    proc = subprocess.Popen(
        [sys.executable, "-I", str(SERVER_SCRIPT), str(port), str(log_path)],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )
    try:
        ready = False
        for _ in range(40):
            try:
                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=2)
                conn.request("GET", "/light.json")
                r = conn.getresponse()
                r.read()
                conn.close()
                if r.status == 200:
                    ready = True
                    break
            except OSError:
                time.sleep(0.05)
        expect(ready, "offline_fixture_server.py did not become ready")

        if ready:
            log_path.write_text("", encoding="utf-8")

            # Keep-alive across all endpoint types on one connection.
            conn = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
            conn.request("GET", "/light.json")
            r1 = conn.getresponse()
            light_json = json.loads(r1.read().decode("utf-8"))
            fd1 = conn.sock.fileno() if conn.sock else -1
            expect(r1.status == 200 and r1.version == 11, f"/light.json HTTP/1.1 expected, got status={r1.status} version={r1.version}")
            expect(
                light_json["sources"]["fixture"]["url"] == f"http://127.0.0.1:{port}/source.json",
                f"unexpected /light.json source URL: {light_json}",
            )

            conn.request("GET", "/source.json")
            r2 = conn.getresponse()
            source_json = json.loads(r2.read().decode("utf-8"))
            fd2 = conn.sock.fileno() if conn.sock else -1
            expect(
                r2.status == 200 and r2.version == 11 and fd1 == fd2 and fd1 >= 0,
                f"/source.json closed keep-alive socket (version={r2.version}, fd1={fd1}, fd2={fd2})",
            )
            expect(
                source_json["tiles"] == [f"http://127.0.0.1:{port}/tiles/1/{{z}}/{{x}}/{{y}}.pbf"],
                f"unexpected TileJSON tiles: {source_json}",
            )

            conn.request("GET", "/tiles/1/14/8581/5737.pbf")
            r3 = conn.getresponse()
            tile_body = r3.read()
            fd3 = conn.sock.fileno() if conn.sock else -1
            expect(
                r3.status == 200 and r3.version == 11 and fd3 == fd1 and b"Fixture Bakery" in tile_body,
                f"tile response failed keep-alive or missing Fixture Bakery (status={r3.status}, version={r3.version}, fd={fd3}/{fd1})",
            )

            conn.request("GET", "/sat/sample.png")
            r4 = conn.getresponse()
            sat_body = r4.read()
            fd4 = conn.sock.fileno() if conn.sock else -1
            expect(
                r4.status == 200 and r4.version == 11 and fd4 == fd1 and sat_body.startswith(b"\x89PNG"),
                f"/sat response failed keep-alive or PNG check (status={r4.status}, version={r4.version}, fd={fd4}/{fd1})",
            )

            overpass_query = (
                'data=[out:csv(::type,::id,"opening_hours","phone")][bbox:47.36,8.53,47.38,8.56];out;make end;out;'
            )
            conn.request("POST", "/overpass", body=overpass_query, headers={"Content-Type": "application/x-www-form-urlencoded"})
            r5 = conn.getresponse()
            ovp_body = r5.read().decode("utf-8")
            fd5 = conn.sock.fileno() if conn.sock else -1
            expect(
                r5.status == 200 and r5.version == 11 and fd5 == fd1 and "24/7" in ovp_body and "end\t1" in ovp_body,
                f"/overpass failed keep-alive or body (status={r5.status}, version={r5.version}, fd={fd5}/{fd1})",
            )

            # Empty-body responses (/release/<n> and 404s) keep HTTP/1.1 keep-alive aligned.
            conn.request("GET", "/release/2")
            r6 = conn.getresponse()
            r6_body = r6.read()
            fd6 = conn.sock.fileno() if conn.sock else -1
            expect(
                r6.status == 200 and r6.version == 11 and r6_body == b"" and fd6 == fd1,
                f"/release/2 failed keep-alive (status={r6.status}, version={r6.version}, len={len(r6_body)}, fd={fd6}/{fd1})",
            )
            conn.request("GET", "/missing")
            r7 = conn.getresponse()
            r7_body = r7.read()
            fd7 = conn.sock.fileno() if conn.sock else -1
            expect(
                r7.status == 404 and r7.version == 11 and r7_body == b"" and fd7 == fd1,
                f"GET /missing 404 failed keep-alive (status={r7.status}, version={r7.version}, fd={fd7}/{fd1})",
            )
            conn.request("POST", "/missing", body="unused=1", headers={"Content-Type": "application/x-www-form-urlencoded"})
            r8 = conn.getresponse()
            r8_body = r8.read()
            fd8 = conn.sock.fileno() if conn.sock else -1
            expect(
                r8.status == 404 and r8.version == 11 and r8_body == b"" and fd8 == fd1,
                f"POST /missing 404 failed keep-alive (status={r8.status}, version={r8.version}, fd={fd8}/{fd1})",
            )
            conn.request("GET", "/source.json")
            r9 = conn.getresponse()
            source_rel2 = json.loads(r9.read().decode("utf-8"))
            fd9 = conn.sock.fileno() if conn.sock else -1
            expect(
                r9.status == 200 and fd9 == fd1 and source_rel2["tiles"] == [f"http://127.0.0.1:{port}/tiles/2/{{z}}/{{x}}/{{y}}.pbf"],
                f"/source.json after /release/2 mismatch: {source_rel2} fd={fd9}/{fd1}",
            )
            conn.close()

            # Slow reader simulating adbd / GC pause past 1 s after request arrives.
            before_slow = len([l for l in log_path.read_text(encoding="utf-8").splitlines() if l.strip()])
            with socket.create_connection(("127.0.0.1", port), timeout=5) as raw:
                raw.sendall(b"GET /tiles/1/14/8581/5737.pbf HTTP/1.1\r\nHost: 127.0.0.1\r\nUser-Agent: MapLibreNative/1.0\r\n\r\n")
                logged = wait_for_log_count(log_path, before_slow + 1)
                expect(bool(logged), "slow-reader request was not logged")
                time.sleep(1.5)
                head, body = read_http_response(raw)
                expect(
                    head.startswith(b"HTTP/1.1 200") and b"Fixture Bakery" in body,
                    f"slow reader got incomplete/non-1.1 response: head={head[:80]!r} body_len={len(body)}",
                )
                raw.sendall(b"GET /dark.json HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
                head2, body2 = read_http_response(raw)
                expect(
                    head2.startswith(b"HTTP/1.1 200") and b"#1c4587" in body2,
                    f"slow-reader socket was closed prematurely by server: head2={head2[:80]!r}",
                )

            # Burst of 12 concurrent tile requests (> default TCPServer backlog 5).
            def fetch_tile(idx: int) -> tuple[int, int]:
                c = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
                try:
                    c.request("GET", f"/tiles/1/14/8580/{5730 + idx}.pbf")
                    resp = c.getresponse()
                    data = resp.read()
                    return resp.status, len(data)
                finally:
                    c.close()

            with concurrent.futures.ThreadPoolExecutor(max_workers=12) as pool:
                results = list(pool.map(fetch_tile, range(12)))
            expect(
                all(status == 200 and size > 0 for status, size in results),
                f"concurrent 12-tile burst failed: {results}",
            )

            # Client disconnecting mid-sleep must still decrement open_tiles cleanly.
            before_abort = len([l for l in log_path.read_text(encoding="utf-8").splitlines() if l.strip()])
            abort_sock = socket.create_connection(("127.0.0.1", port), timeout=5)
            abort_sock.sendall(b"GET /tiles/1/14/8581/5737.pbf HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            abort_logged = wait_for_log_count(log_path, before_abort + 1)
            expect(bool(abort_logged), "aborted tile request was not logged")
            abort_sock.close()
            time.sleep(0.5)

            before_after_abort = len([l for l in log_path.read_text(encoding="utf-8").splitlines() if l.strip()])
            c_after = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
            c_after.request("GET", "/tiles/1/14/8581/5737.pbf")
            r_after = c_after.getresponse()
            r_after.read()
            c_after.close()
            rows_after = wait_for_log_count(log_path, before_after_abort + 1)
            expect(
                r_after.status == 200 and bool(rows_after) and rows_after[-1].get("open") == 1,
                f"open_tiles leaked after client disconnect: {rows_after[-1] if rows_after else 'missing'}",
            )

            # POST with missing, invalid, or chunked length closes the keep-alive connection cleanly.
            bad_posts = [
                (
                    "missing Content-Length",
                    b"POST /overpass HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n",
                    b"HTTP/1.1 411",
                ),
                (
                    "Transfer-Encoding: chunked",
                    (
                        b"POST /overpass HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                        b"Transfer-Encoding: chunked\r\n\r\n5\r\ndata=\r\n0\r\n\r\n"
                    ),
                    b"HTTP/1.1 400",
                ),
                (
                    "negative Content-Length",
                    b"POST /overpass HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: -5\r\n\r\n",
                    b"HTTP/1.1 400",
                ),
                (
                    "non-numeric Content-Length",
                    b"POST /overpass HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: abc\r\n\r\n",
                    b"HTTP/1.1 400",
                ),
                (
                    "duplicate Content-Length",
                    b"POST /overpass HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 0\r\nContent-Length: 0\r\n\r\n",
                    b"HTTP/1.1 400",
                ),
                (
                    "missing Content-Length on /missing",
                    b"POST /missing HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n",
                    b"HTTP/1.1 411",
                ),
                (
                    "invalid UTF-8 POST body",
                    b"POST /overpass HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 2\r\n\r\n\xff\xfe",
                    b"HTTP/1.1 400",
                ),
            ]
            before_bad_posts = len([l for l in log_path.read_text(encoding="utf-8").splitlines() if l.strip()])
            for label, payload, expected_prefix in bad_posts:
                with socket.create_connection(("127.0.0.1", port), timeout=5) as bad_sock:
                    bad_sock.sendall(payload)
                    head, _ = read_http_response(bad_sock)
                    eof = bad_sock.recv(4096)
                    expect(
                        head.startswith(expected_prefix) and b"\r\nConnection: close" in head and eof == b"",
                        f"POST with {label} did not close connection cleanly: head={head!r} eof={eof!r}",
                    )
            # Truncated POST body closes cleanly without traceback.
            with socket.create_connection(("127.0.0.1", port), timeout=5) as trunc_sock:
                trunc_sock.sendall(b"POST /overpass HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 10\r\n\r\nabc")
                trunc_sock.shutdown(socket.SHUT_WR)
                eof = trunc_sock.recv(4096)
                expect(eof == b"", f"truncated POST body did not close cleanly: {eof!r}")
            after_bad_posts = len([l for l in log_path.read_text(encoding="utf-8").splitlines() if l.strip()])
            expect(
                after_bad_posts == before_bad_posts,
                f"unframed/truncated POST requests logged unexpected entries: {before_bad_posts} -> {after_bad_posts}",
            )
            # Framed malformed /overpass queries return 400 without logging or dropping keep-alive.
            c_bad_query = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
            c_bad_query.request("GET", "/light.json")
            r_init = c_bad_query.getresponse()
            r_init.read()
            bad_query_addr = c_bad_query.sock.getsockname() if c_bad_query.sock else None
            expect(r_init.status == 200 and bad_query_addr is not None, "initial GET /light.json before 400 check failed")
            before_bad_queries = len([l for l in log_path.read_text(encoding="utf-8").splitlines() if l.strip()])
            for label, body_q in (
                ("empty body", ""),
                ("bad bbox", "data=[out:csv(::type,::id;false)][bbox:bad];out;"),
                ("nan bbox", "data=[out:csv(::type,::id;false)][bbox:nan,0,1,1];out;"),
                ("inf bbox", "data=[out:csv(::type,::id;false)][bbox:0,inf,1,1];out;"),
                ("-inf bbox", "data=[out:csv(::type,::id;false)][bbox:0,-inf,1,1];out;"),
                ("1e308 lon bbox", "data=[out:csv(::type,::id;false)][bbox:0,0,1,1e308];out;"),
                ("1e308 lat bbox", "data=[out:csv(::type,::id;false)][bbox:0,0,1e308,1];out;"),
                ("out-of-range bbox", "data=[out:csv(::type,::id;false)][bbox:-91,0,1,181];out;"),
                ("huge world bbox", "data=[out:csv(::type,::id;false)][bbox:-90,-180,90,180];out;"),
                ("oversized regional bbox", "data=[out:csv(::type,::id;false)][bbox:0,0,50,50];out;"),
            ):
                try:
                    c_bad_query.request(
                        "POST",
                        "/overpass",
                        body=body_q,
                        headers={"Content-Type": "application/x-www-form-urlencoded"},
                    )
                    r_bad = c_bad_query.getresponse()
                    r_bad.read()
                    conn_hdr = (r_bad.getheader("Connection") or "").lower()
                    cur_addr = c_bad_query.sock.getsockname() if c_bad_query.sock else None
                    expect(
                        r_bad.status == 400 and r_bad.version == 11 and conn_hdr != "close" and cur_addr == bad_query_addr,
                        f"framed /overpass with {label} did not stay open with 400: "
                        f"status={r_bad.status} ver={r_bad.version} conn={conn_hdr!r} addr={cur_addr} vs {bad_query_addr}",
                    )
                except (http.client.HTTPException, OSError) as exc:
                    expect(False, f"framed /overpass with {label} failed on socket: {exc}")
                    c_bad_query.close()
                    c_bad_query = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
                    c_bad_query.request("GET", "/light.json")
                    c_bad_query.getresponse().read()
                    bad_query_addr = c_bad_query.sock.getsockname() if c_bad_query.sock else None
            after_bad_queries = len([l for l in log_path.read_text(encoding="utf-8").splitlines() if l.strip()])
            expect(
                after_bad_queries == before_bad_queries,
                f"rejected POST queries logged unexpected entries: {before_bad_queries} -> {after_bad_queries}",
            )
            for label, body_ok in (
                ("near-pole bbox", "data=[out:csv(::type,::id;false)][bbox:88,0,90,1];out;make end;out;"),
                ("antimeridian bbox", "data=[out:csv(::type,::id;false)][bbox:-10,179.9,-9.9,-179.9];out;make end;out;"),
            ):
                c_bad_query.request(
                    "POST",
                    "/overpass",
                    body=body_ok,
                    headers={"Content-Type": "application/x-www-form-urlencoded"},
                )
                r_edge = c_bad_query.getresponse()
                edge_body = r_edge.read().decode("utf-8")
                cur_addr = c_bad_query.sock.getsockname() if c_bad_query.sock else None
                expect(
                    r_edge.status == 200 and "end\t1" in edge_body and cur_addr == bad_query_addr,
                    f"valid /overpass with {label} failed: status={r_edge.status} addr={cur_addr} body={edge_body!r}",
                )
            c_bad_query.request("GET", "/light.json")
            r_after_bad = c_bad_query.getresponse()
            r_after_bad.read()
            after_addr = c_bad_query.sock.getsockname() if c_bad_query.sock else None
            c_bad_query.close()
            expect(
                r_after_bad.status == 200 and after_addr == bad_query_addr,
                f"keep-alive broke after 400 /overpass: status={r_after_bad.status} addr={after_addr} vs {bad_query_addr}",
            )
            c_post_ok = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
            c_post_ok.request("GET", "/light.json")
            r_post_ok = c_post_ok.getresponse()
            r_post_ok.read()
            c_post_ok.close()
            expect(r_post_ok.status == 200, f"server unhealthy after rejected POSTs: status={r_post_ok.status}")
    finally:
        proc.terminate()
        try:
            _, stderr_text = proc.communicate(timeout=5)
        except subprocess.TimeoutExpired:
            proc.kill()
            _, stderr_text = proc.communicate(timeout=5)
    expect(
        "Traceback" not in stderr_text,
        f"offline_fixture_server.py logged an unhandled traceback on stderr:\n{stderr_text}",
    )

    # 4. In-process FixtureServer test: interrupting tile sleep still restores open_tiles to 0 via try/finally.
    spec = importlib.util.spec_from_file_location("offline_fixture_server", SERVER_SCRIPT)
    srv_mod = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(srv_mod)
    for bad_label, coords in (
        ("nan lat", (float("nan"), 0.0)),
        ("inf lon", (0.0, float("inf"))),
        ("1e308 lon", (0.0, 1e308)),
        ("1e308 lat", (1e308, 0.0)),
        ("lat < -90", (-91.0, 0.0)),
        ("lon > 180", (0.0, 181.0)),
    ):
        try:
            srv_mod.tile_of(*coords)
        except ValueError:
            pass
        except Exception as exc:
            expect(False, f"tile_of({bad_label}) raised {type(exc).__name__} instead of ValueError: {exc}")
        else:
            expect(False, f"tile_of({bad_label}) did not raise ValueError")
    expect(srv_mod.tile_of(-90.0, -180.0) == (0, 16384), f"tile_of(-90, -180) unexpected: {srv_mod.tile_of(-90.0, -180.0)}")
    expect(srv_mod.tile_of(90.0, 180.0) == (16384, 0), f"tile_of(90, 180) unexpected: {srv_mod.tile_of(90.0, 180.0)}")
    inproc_log = tmp_path / "inproc.jsonl"
    with contextlib.redirect_stderr(io.StringIO()), srv_mod.FixtureServer(("127.0.0.1", 0), srv_mod.Handler, str(inproc_log)) as inproc_srv:
        thread = threading.Thread(target=inproc_srv.serve_forever, daemon=True)
        thread.start()
        orig_sleep = srv_mod.time.sleep

        def boom(_seconds: float) -> None:
            raise RuntimeError("injected sleep failure")

        try:
            srv_mod.time.sleep = boom
            c_boom = http.client.HTTPConnection("127.0.0.1", inproc_srv.port, timeout=5)
            try:
                c_boom.request("GET", "/tiles/1/14/8581/5737.pbf")
                try:
                    c_boom.getresponse()
                except (http.client.HTTPException, OSError):
                    pass
            finally:
                c_boom.close()
        finally:
            srv_mod.time.sleep = orig_sleep
            inproc_srv.shutdown()
            thread.join(timeout=5)
        expect(inproc_srv.open_tiles == 0, f"open_tiles leaked after sleep exception: {inproc_srv.open_tiles}")

if failures:
    for failure in failures:
        print(f"FAIL: {failure}", file=sys.stderr)
    sys.exit(1)
print("offline-fixture-server-check.py: ok")
