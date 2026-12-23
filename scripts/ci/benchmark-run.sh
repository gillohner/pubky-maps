#!/usr/bin/env bash
# Waits until the default map tile hosts resolve on the running emulator and keep resolving, runs a
# Gradle benchmark or Baseline Profile generator command with other apps' error dialogs hidden, and
# reports a failure or an ANR of the app with its last log lines.
# Usage: benchmark-run.sh <out dir> <failure message> <command...>
set -euo pipefail

if [ "$#" -lt 3 ]; then
    echo "Usage: $0 <out dir> <failure message> <command...>" >&2
    exit 2
fi

out=$1
failure_msg=$2
shift 2
pkg=to.pubky.maps
here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=anr-lib.sh
source "$here/anr-lib.sh"

mkdir -p "$out"

wait_for_tile_hosts() {
    python3 -I - <<'PY'
import math
import os
import subprocess
import sys
import time

HOSTS = ("tiles.openfreemap.org", "tiles.versatiles.org")


def read_seconds(name, default):
    raw = os.environ.get(name, default)
    try:
        value = float(raw)
    except ValueError:
        print(f"::error::{name} must be a non-negative finite number, got {raw!r}", flush=True)
        sys.exit(2)
    if not math.isfinite(value) or value < 0:
        print(f"::error::{name} must be a non-negative finite number, got {raw!r}", flush=True)
        sys.exit(2)
    return value


wait_s = read_seconds("BENCHMARK_DNS_WAIT_S", "120")
settle_s = read_seconds("BENCHMARK_DNS_SETTLE_S", "10")
poll_s = read_seconds("BENCHMARK_DNS_POLL_S", "2")


def adb_text(*args):
    try:
        done = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=30)
        return (done.stdout or "") + (done.stderr or ""), done.returncode, None
    except Exception as exc:
        return "", 1, str(exc)


def resolves(host):
    out, _, _ = adb_text("shell", f"ping -c 1 -W 2 {host}")
    if "unknown host" in out:
        return False
    return f"PING {host}" in out


def wifi_state():
    out, rc, err = adb_text("shell", "cmd wifi status")
    if err:
        return f"cmd wifi status failed: {err}"
    if rc != 0:
        msg = out.strip()
        return f"cmd wifi status failed (exit {rc}): {msg}" if msg else f"cmd wifi status failed (exit {rc})"
    lines = [line.strip() for line in out.splitlines() if line.strip()]
    said = [line for line in lines if line.startswith("Wifi is ")]
    return "; ".join(said or lines[:1]) or "cmd wifi status said nothing"


started = time.monotonic()
deadline = started + wait_s
up_since = None
was_up = False
misses = 0

while True:
    missing = [host for host in HOSTS if not resolves(host)]
    checked = time.monotonic()
    if missing:
        up_since = None
        misses += 1
    elif up_since is None:
        up_since = checked
        was_up = True
    if up_since is not None and checked - up_since >= settle_s:
        elapsed = checked - started
        print(
            f"the phone's network is up: {', '.join(HOSTS)} kept resolving for {settle_s:g} s, "
            f"after a wait of {elapsed:.1f} s, missed checks: {misses} (Wi-Fi: {wifi_state()})",
            file=sys.stderr,
            flush=True,
        )
        sys.exit(0)
    if missing and checked >= deadline:
        names = ", ".join(missing)
        verb = "does" if len(missing) == 1 else "do"
        if was_up:
            problem = f"the phone's network did not stay up for {settle_s:g} s in {wait_s:g} s ({names} {verb} not resolve)"
        else:
            problem = f"{names} {verb} not resolve on the phone after {wait_s:g} s"
        print(
            f"::error::{problem}, missed checks: {misses} (Wi-Fi: {wifi_state()}): "
            "no network, cannot reach the map tile hosts",
            flush=True,
        )
        sys.exit(1)
    time.sleep(poll_s)
PY
}

if ! wait_for_tile_hosts; then
    adb logcat -d > "$out/logcat.txt" 2> /dev/null || true
    exit 1
fi
prepare_benchmark_log
status=0
"$@" || status=$?
finish_benchmark_log "$out/logcat.txt" "$pkg" "$status" "$failure_msg"
