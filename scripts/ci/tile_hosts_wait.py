#!/usr/bin/env python3
"""Waits until the default map tile hosts resolve on a running emulator and keep resolving.

Shared by `emulator-smoke.sh` and `benchmark-run.sh` so neither starts the app on a boot whose
phone has no DNS. When `--boot-again-without-network` is set and `$GITHUB_OUTPUT` is present, a
timeout writes `network=missing` to `$GITHUB_OUTPUT`, prints a `::warning::` naming the missing
network and Wi-Fi state, and exits 3 so the caller can save `logcat.txt` and finish 0 for the
workflow to run once more on a new boot; otherwise a timeout prints `::error::` and exits 1.

Usage: tile_hosts_wait.py [--env-prefix PREFIX] [--boot-again-without-network] [--boot-again-note TEXT]
"""
import argparse
import math
import os
import subprocess
import sys
import time

HOSTS = ("tiles.openfreemap.org", "tiles.versatiles.org")
BOOT_AGAIN_OUTPUT = "network=missing"
BOOT_AGAIN_EXIT = 3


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


def main():
    parser = argparse.ArgumentParser(description="Wait until the default map tile hosts resolve on the emulator.")
    parser.add_argument("--env-prefix", default="DNS", help="Prefix for *_WAIT_S, *_SETTLE_S, *_POLL_S env vars.")
    parser.add_argument(
        "--boot-again-without-network",
        action="store_true",
        help="Write network=missing to $GITHUB_OUTPUT and exit 3 on timeout when $GITHUB_OUTPUT is set.",
    )
    parser.add_argument(
        "--boot-again-note",
        default="the step runs once more on a new boot",
        help="Suffix added to the warning when booting again without network.",
    )
    args = parser.parse_args()

    wait_s = read_seconds(f"{args.env_prefix}_WAIT_S", "120")
    settle_s = read_seconds(f"{args.env_prefix}_SETTLE_S", "10")
    poll_s = read_seconds(f"{args.env_prefix}_POLL_S", "2")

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
            message = f"{problem}, missed checks: {misses} (Wi-Fi: {wifi_state()}): no network, cannot reach the map tile hosts"
            output = os.environ.get("GITHUB_OUTPUT") if args.boot_again_without_network else None
            if output:
                with open(output, "a", encoding="utf-8") as outputs:
                    outputs.write(BOOT_AGAIN_OUTPUT + "\n")
                print(f"::warning::{message}; {args.boot_again_note}", flush=True)
                sys.exit(BOOT_AGAIN_EXIT)
            print(f"::error::{message}", flush=True)
            sys.exit(1)
        time.sleep(poll_s)


if __name__ == "__main__":
    main()
