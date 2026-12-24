#!/usr/bin/env python3
"""Checks scripts/ci/regions_fixture.py `fetch()`:
- retries transient failures (dropped connection, 5xx, 429) up to 3 times and keeps the file
  once its size and SHA-256 match;
- fails after the retries when a server never answers or refuses every connection, naming the URL,
  with no leftover target or temporary file;
- fails without retrying on wrong bytes ("is not the pinned file") and on non-retryable 4xx, keeping
  any existing target untouched and leaving no temporary file;
- skips downloading when the target already matches size and SHA-256.

CI: android.yml, build job.

Usage: regions-fixture-check.py
"""
import contextlib
import hashlib
import http.server
import importlib.util
import io
import socket
import sys
import tempfile
import threading
from pathlib import Path

spec = importlib.util.spec_from_file_location("regions_fixture", Path(__file__).with_name("regions_fixture.py"))
regions_fixture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(regions_fixture)
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


PAYLOAD = b"pinned region bytes\n" * 64
PAYLOAD_SIZE = len(PAYLOAD)
PAYLOAD_SHA = hashlib.sha256(PAYLOAD).hexdigest()


class FixtureServer:
    """Local HTTP server that answers requests according to a scripted list of outcomes."""

    def __init__(self, outcomes):
        self.outcomes = list(outcomes)
        self.calls = 0
        self.release = threading.Event()
        parent = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                parent.calls += 1
                idx = min(parent.calls - 1, len(parent.outcomes) - 1)
                outcome = parent.outcomes[idx]
                if outcome == "drop":
                    self.connection.shutdown(socket.SHUT_RDWR)
                    self.connection.close()
                    return
                if outcome == "truncated":
                    self.send_response(200)
                    self.send_header("Content-Length", str(PAYLOAD_SIZE))
                    self.end_headers()
                    self.wfile.write(PAYLOAD[:64])
                    self.wfile.flush()
                    self.close_connection = True
                    return
                if outcome == "hang":
                    parent.release.wait(timeout=5)
                    return
                if isinstance(outcome, int):
                    body = b"error\n"
                    self.send_response(outcome)
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                    return
                self.send_response(200)
                self.send_header("Content-Length", str(len(outcome)))
                self.end_headers()
                self.wfile.write(outcome)

            def log_message(self, *args):
                pass

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}/file.bin"

    def close(self):
        self.release.set()
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=5)


def run_fetch(url, target, *, size=PAYLOAD_SIZE, sha=PAYLOAD_SHA, timeout=0.2, pause=0.01):
    stderr = io.StringIO()
    try:
        with contextlib.redirect_stderr(stderr):
            regions_fixture.fetch(url, size, sha, target, timeout=timeout, pause=pause)
        return None, stderr.getvalue()
    except SystemExit as err:
        return str(err.code), stderr.getvalue()


def entries_in(folder: Path):
    return sorted(p.name for p in folder.iterdir())


expect(regions_fixture.RETRIES == 3, f"RETRIES should be 3, got {regions_fixture.RETRIES}")
expect(0 < regions_fixture.TIMEOUT <= 60, f"TIMEOUT should be <= 60 s, got {regions_fixture.TIMEOUT}")
expect(regions_fixture.PAUSE_SECONDS > 0, f"PAUSE_SECONDS should be > 0, got {regions_fixture.PAUSE_SECONDS}")

with tempfile.TemporaryDirectory() as tmp_dir:
    root = Path(tmp_dir)

    # 1. Dropped connection twice then 200 -> passes.
    srv = FixtureServer(["drop", "drop", PAYLOAD])
    try:
        target = root / "drop" / "file.bin"
        err, _ = run_fetch(srv.url, target)
        expect(err is None, f"drop x2 then 200 failed: {err}")
        expect(srv.calls == 3, f"drop x2 then 200 calls: {srv.calls}")
        expect(target.exists() and target.read_bytes() == PAYLOAD, "drop x2 then 200 file bytes")
        expect(entries_in(target.parent) == ["file.bin"], f"drop x2 temp files left: {entries_in(target.parent)}")
    finally:
        srv.close()

    # 2. HTTP 503 twice then 200 -> passes.
    srv = FixtureServer([503, 503, PAYLOAD])
    try:
        target = root / "s503" / "file.bin"
        err, _ = run_fetch(srv.url, target)
        expect(err is None, f"503 x2 then 200 failed: {err}")
        expect(srv.calls == 3, f"503 x2 then 200 calls: {srv.calls}")
        expect(target.exists() and target.read_bytes() == PAYLOAD, "503 x2 then 200 file bytes")
    finally:
        srv.close()

    # 3. HTTP 429 twice then 200 -> passes.
    srv = FixtureServer([429, 429, PAYLOAD])
    try:
        target = root / "s429" / "file.bin"
        err, _ = run_fetch(srv.url, target)
        expect(err is None, f"429 x2 then 200 failed: {err}")
        expect(srv.calls == 3, f"429 x2 then 200 calls: {srv.calls}")
        expect(target.exists() and target.read_bytes() == PAYLOAD, "429 x2 then 200 file bytes")
    finally:
        srv.close()

    # 4. Truncated Content-Length body twice then 200 -> passes.
    srv = FixtureServer(["truncated", "truncated", PAYLOAD])
    try:
        target = root / "truncated" / "file.bin"
        err, _ = run_fetch(srv.url, target)
        expect(err is None, f"truncated x2 then 200 failed: {err}")
        expect(srv.calls == 3, f"truncated x2 then 200 calls: {srv.calls}")
        expect(target.exists() and target.read_bytes() == PAYLOAD, "truncated x2 then 200 file bytes")
    finally:
        srv.close()

    # 5. Server that never answers (hangs past timeout) -> fails after 4 tries, names URL, no leftover.
    srv = FixtureServer(["hang"])
    try:
        target = root / "hang" / "file.bin"
        err, _ = run_fetch(srv.url, target, timeout=0.15, pause=0.01)
        expect(err is not None and srv.url in err, f"hang error should name URL: {err}")
        expect(srv.calls == 4, f"hang calls should be 4, got {srv.calls}")
        expect(not target.exists(), "hang should leave no target")
        expect(entries_in(target.parent) == [], f"hang temp files left: {entries_in(target.parent)}")
    finally:
        srv.close()

    # 5. Unbound port (connection refused) -> fails, names URL, no leftover.
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        closed_port = s.getsockname()[1]
    closed_url = f"http://127.0.0.1:{closed_port}/file.bin"
    target = root / "refused" / "file.bin"
    err, stderr = run_fetch(closed_url, target, timeout=0.2, pause=0.01)
    expect(err is not None and closed_url in err, f"refused error should name URL: {err}")
    expect(stderr.count("retrying in") == 3, f"refused should retry 3 times, got stderr: {stderr!r}")
    expect(not target.exists(), "refused should leave no target")
    expect(entries_in(target.parent) == [], f"refused temp files left: {entries_in(target.parent)}")

    # 7. Wrong bytes (wrong size, and same size with wrong hash) -> fail without a retry.
    for label, bad_bytes in (("wrong-size", b"wrong bytes\n"), ("wrong-hash", b"x" * PAYLOAD_SIZE)):
        srv = FixtureServer([bad_bytes, PAYLOAD])
        try:
            target = root / label / "file.bin"
            target.parent.mkdir(parents=True)
            target.write_bytes(b"existing")
            err, _ = run_fetch(srv.url, target)
            expect(err == f"regions_fixture: {srv.url} is not the pinned file", f"{label} error: {err}")
            expect(srv.calls == 1, f"{label} should not retry, got {srv.calls} calls")
            expect(target.read_bytes() == b"existing", f"{label} overwrote existing file")
            expect(entries_in(target.parent) == ["file.bin"], f"{label} temp files left: {entries_in(target.parent)}")
        finally:
            srv.close()

    # 7. Non-retryable 404 -> fails without a retry, names URL.
    srv = FixtureServer([404, PAYLOAD])
    try:
        target = root / "s404" / "file.bin"
        err, _ = run_fetch(srv.url, target)
        expect(err is not None and srv.url in err, f"404 error should name URL: {err}")
        expect(srv.calls == 1, f"404 should not retry, got {srv.calls} calls")
        expect(not target.exists(), "404 should leave no target")
    finally:
        srv.close()

    # 8. Existing valid target -> skipped without asking the server.
    srv = FixtureServer([PAYLOAD])
    try:
        target = root / "cached" / "file.bin"
        target.parent.mkdir(parents=True)
        target.write_bytes(PAYLOAD)
        err, _ = run_fetch(srv.url, target)
        expect(err is None, f"cached target failed: {err}")
        expect(srv.calls == 0, f"cached target still asked server: {srv.calls}")
    finally:
        srv.close()

if failures:
    for failure in failures:
        print(f"::error::regions-fixture-check: {failure}")
    sys.exit(1)
print("regions-fixture-check: ok")
