#!/usr/bin/env python3
"""Checks scripts/ci/emulator-smoke.sh, scripts/ci/emulator-suite.sh and the shared tile-host DNS
wait (scripts/ci/tile_hosts_wait.py) against a fake adb, plus .github/workflows/android.yml's
emulator-smoke new-boot wiring.

With --boot-again-without-network and GITHUB_OUTPUT set, a boot whose phone never resolves the tile
hosts saves logcat.txt, writes network=missing to GITHUB_OUTPUT, warns naming the missing network and
Wi-Fi state, and exits 0 without installing or starting the app. Without --boot-again-without-network
(or without GITHUB_OUTPUT), it fails naming the missing network. A boot that resolves on the third try
logs the wait and proceeds to install and start the app. Both emulator-smoke.sh and benchmark-run.sh
use tile_hosts_wait.py (no duplicate copy).

android.yml's emulator-smoke job runs scripts/ci/emulator-suite.sh as one line on each boot so
android-emulator-runner's per-line `sh -c` execution keeps `set -euo pipefail` and the early exit
on network=missing across the suite.

CI: android.yml, build job.

Usage: emulator-smoke-check.py
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
SMOKE = HERE / "emulator-smoke.sh"
SUITE = HERE / "emulator-suite.sh"
BENCHMARK_RUN = HERE / "benchmark-run.sh"
ANDROID_YML = ROOT / ".github/workflows/android.yml"
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


FAKE_ADB = r"""#!/usr/bin/env bash
state="$FAKE_ADB_STATE"
echo "$*" >> "$state/calls"
if [ -e "$state/adb_fail" ]; then exit 1; fi
case "$*" in
    "shell settings get global hide_error_dialogs") echo "1" ;;
    "logcat -d") cat "$state/logcat" ;;
    "shell cmd wifi status")
        if [ -e "$state/wifi_status" ]; then
            cat "$state/wifi_status"
        else
            printf 'Wifi is enabled\nWifi is connected to "AndroidWifi"\n'
        fi
        ;;
    "shell ping -c 1 -W 2 "*)
        args="$*"
        host="${args##* }"
        count=$(( $(cat "$state/pings_$host" 2>/dev/null || echo 0) + 1 ))
        echo "$count" > "$state/pings_$host"
        if [ -e "$state/dns_never" ]; then
            echo "ping: unknown host $host" >&2
            exit 2
        fi
        if [ -e "$state/resolve_after" ] && [ "$count" -le "$(cat "$state/resolve_after")" ]; then
            echo "ping: unknown host $host" >&2
            exit 2
        fi
        echo "PING $host (127.0.0.1): 56 data bytes"
        ;;
    "shell am start "*)
        if [ -e "$state/stop_at_start" ]; then
            echo "Error: fake stop after DNS wait"
        fi
        ;;
esac
exit 0
"""


def run_smoke(
    extra_args=(),
    logcat="sample logcat line\n",
    dns_never=False,
    resolve_after=None,
    stop_at_start=False,
    wifi_status=None,
    github_output=None,
    wait_s="1",
    settle_s="0",
    poll_s="0",
):
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        (tmp / "bin").mkdir()
        adb = tmp / "bin" / "adb"
        adb.write_text(FAKE_ADB)
        adb.chmod(0o755)
        apk = tmp / "app.apk"
        apk.write_text("")
        state = tmp / "state"
        state.mkdir()
        (state / "calls").write_text("")
        (state / "logcat").write_text(logcat)
        if dns_never:
            (state / "dns_never").write_text("1")
        if resolve_after is not None:
            (state / "resolve_after").write_text(str(resolve_after))
        if stop_at_start:
            (state / "stop_at_start").write_text("1")
        if wifi_status is not None:
            (state / "wifi_status").write_text(wifi_status)
        out = tmp / "out"
        env = {
            **os.environ,
            "PATH": f"{tmp / 'bin'}:{os.environ['PATH']}",
            "FAKE_ADB_STATE": str(state),
            "SMOKE_DNS_WAIT_S": str(wait_s),
            "SMOKE_DNS_SETTLE_S": str(settle_s),
            "SMOKE_DNS_POLL_S": str(poll_s),
        }
        output_file = None
        if github_output is not None:
            output_file = tmp / "github_output.txt"
            output_file.write_text(github_output)
            env["GITHUB_OUTPUT"] = str(output_file)
        else:
            env.pop("GITHUB_OUTPUT", None)
        done = subprocess.run(
            ["bash", str(SMOKE), str(apk), str(out), *extra_args],
            capture_output=True,
            text=True,
            env=env,
            timeout=30,
        )
        calls = (state / "calls").read_text().splitlines()
        logcat_text = (out / "logcat.txt").read_text() if (out / "logcat.txt").exists() else None
        output_text = output_file.read_text() if output_file is not None and output_file.exists() else None
        return done.returncode, done.stdout, done.stderr, calls, logcat_text, output_text


# Bad CLI usage exits 2 before running adb.
bad = subprocess.run(["bash", str(SMOKE), "only-one"], capture_output=True, text=True, timeout=10)
expect(bad.returncode == 2, f"missing args exited {bad.returncode}, expected 2")
bad_flag = subprocess.run(["bash", str(SMOKE), "app.apk", "out", "--unknown"], capture_output=True, text=True, timeout=10)
expect(bad_flag.returncode == 2, f"unknown arg exited {bad_flag.returncode}, expected 2")

# Never resolves with --boot-again-without-network and GITHUB_OUTPUT: exits 0, sets network=missing,
# warns naming the missing network and Wi-Fi state, saves logcat.txt, and never installs/starts the app.
code, out, err, calls, logcat_text, output_text = run_smoke(
    extra_args=("--boot-again-without-network",),
    dns_never=True,
    wifi_status="Wifi is enabled\nWifi is not connected\n",
    github_output="earlier=1\n",
    wait_s="0.05",
    settle_s="0",
    poll_s="0.01",
)
expect(code == 0, f"never-resolves with boot-again exited {code}, expected 0: {out!r} {err!r}")
expect(output_text == "earlier=1\nnetwork=missing\n", f"GITHUB_OUTPUT wrong: {output_text!r}")
expect(
    "::warning::tiles.openfreemap.org, tiles.versatiles.org do not resolve on the phone after 0.05 s" in out
    and "Wi-Fi: Wifi is enabled; Wifi is not connected" in out
    and "no network, cannot reach the map tile hosts" in out
    and "the smoke test runs once more on a new boot" in out,
    f"never-resolves warning wrong: {out!r}",
)
expect(logcat_text is not None and "sample logcat line" in logcat_text, "never-resolves did not save logcat.txt")
expect(
    not any(c.startswith("install ") or c.startswith("shell am start") for c in calls),
    f"never-resolves still installed/started app: {calls}",
)

# Never resolves without --boot-again-without-network (the new boot, or release.yml): fails naming
# the missing network, does not write network=missing, saves logcat.txt, and never installs/starts.
code, out, err, calls, logcat_text, output_text = run_smoke(
    dns_never=True,
    wifi_status="Wifi is disabled\n",
    github_output="",
    wait_s="0.05",
    settle_s="0",
    poll_s="0.01",
)
expect(code == 1, f"never-resolves without flag exited {code}, expected 1")
expect(output_text == "", f"without flag wrote GITHUB_OUTPUT: {output_text!r}")
expect(
    "::error::tiles.openfreemap.org, tiles.versatiles.org do not resolve on the phone after 0.05 s" in out
    and "Wi-Fi: Wifi is disabled" in out
    and "no network, cannot reach the map tile hosts" in out,
    f"never-resolves error wrong: {out!r}",
)
expect(logcat_text is not None and "sample logcat line" in logcat_text, "never-resolves without flag missing logcat.txt")
expect(
    not any(c.startswith("install ") or c.startswith("shell am start") for c in calls),
    f"never-resolves without flag installed/started app: {calls}",
)

# Never resolves with --boot-again-without-network outside a workflow (no GITHUB_OUTPUT): fails.
code, out, err, calls, _, _ = run_smoke(
    extra_args=("--boot-again-without-network",),
    dns_never=True,
    github_output=None,
    wait_s="0.05",
    settle_s="0",
    poll_s="0.01",
)
expect(code == 1 and "::error::" in out, f"never-resolves without GITHUB_OUTPUT wrong: {code} {out!r}")

# Invalid timing override fails cleanly (exit 2) even with --boot-again-without-network and GITHUB_OUTPUT.
code, out, err, calls, _, output_text = run_smoke(
    extra_args=("--boot-again-without-network",),
    github_output="",
    poll_s="-1",
)
expect(code == 2 and output_text == "" and "SMOKE_DNS_POLL_S must be a non-negative finite number" in out,
       f"invalid SMOKE_DNS_POLL_S wrong: {code} {output_text!r} {out!r}")

# Resolves on the third try: waits until both hosts resolve, logs the wait, then installs and starts the app.
code, out, err, calls, _, _ = run_smoke(
    extra_args=("--boot-again-without-network",),
    resolve_after=2,
    stop_at_start=True,
    wait_s="5",
    settle_s="0.04",
    poll_s="0.01",
)
expect("the phone's network is up:" in err and "missed checks: 2" in err, f"third-try wait log missing: {err!r}")
ping1_calls = calls.count("shell ping -c 1 -W 2 tiles.openfreemap.org")
ping2_calls = calls.count("shell ping -c 1 -W 2 tiles.versatiles.org")
install_idx = next((i for i, c in enumerate(calls) if c.startswith("install -r ")), None)
start_idx = next((i for i, c in enumerate(calls) if c.startswith("shell am start ")), None)
last_ping_idx = max((i for i, c in enumerate(calls) if c.startswith("shell ping ")), default=-1)
expect(
    ping1_calls >= 3 and ping2_calls >= 3 and install_idx is not None and start_idx is not None
    and last_ping_idx < install_idx < start_idx,
    f"third-try did not retry 3x before install/start: pings=({ping1_calls},{ping2_calls}) calls={calls}",
)

# Shared helper check: neither script duplicates wait_for_tile_hosts; both call tile_hosts_wait.py.
smoke_text = SMOKE.read_text()
bench_text = BENCHMARK_RUN.read_text()
expect("tile_hosts_wait.py" in smoke_text and "wait_for_tile_hosts" not in smoke_text,
       "emulator-smoke.sh must use tile_hosts_wait.py without duplicating wait_for_tile_hosts")
expect("tile_hosts_wait.py" in bench_text and "wait_for_tile_hosts" not in bench_text,
       "benchmark-run.sh must use tile_hosts_wait.py without duplicating wait_for_tile_hosts")

# Bad CLI usage on emulator-suite.sh exits 2 before running any suite script.
suite_bad = subprocess.run(["bash", str(SUITE), "only-one"], capture_output=True, text=True, timeout=10)
expect(suite_bad.returncode == 2, f"suite missing args exited {suite_bad.returncode}, expected 2")
suite_bad_flag = subprocess.run(
    ["bash", str(SUITE), "app.apk", "out/smoke", "--unknown"],
    capture_output=True, text=True, timeout=10,
)
expect(suite_bad_flag.returncode == 2, f"suite unknown arg exited {suite_bad_flag.returncode}, expected 2")


def extract_script_lines(step):
    lines = step.splitlines()
    for i, line in enumerate(lines):
        m = re.match(r"^(\s*)script:\s*(.*)$", line)
        if not m:
            continue
        indent = len(m.group(1))
        rest = m.group(2).strip()
        if rest in ("|", "|-", "|+"):
            block = []
            for sub in lines[i + 1:]:
                if sub.strip() == "":
                    continue
                sub_indent = len(sub) - len(sub.lstrip(" "))
                if sub_indent <= indent:
                    break
                block.append(sub.strip())
            return block
        return [rest] if rest else []
    return []


def run_step_script_lines(script_lines, network_missing=False, fail_script=None, initial_output=""):
    """Runs each line of a workflow step's `script:` in its own `sh -c`, as android-emulator-runner does."""
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        ci = tmp / "scripts" / "ci"
        ci.mkdir(parents=True)
        shutil.copy2(SUITE, ci / "emulator-suite.sh")
        (ci / "emulator-suite.sh").chmod(0o755)

        stub_sh = r"""#!/usr/bin/env bash
name=$(basename "$0")
echo "$name $*" >> "$STUB_LOG"
if [ "$name" = "emulator-smoke.sh" ] && [ "${STUB_NETWORK_MISSING:-0}" = "1" ]; then
    for arg in "$@"; do
        if [ "$arg" = "--boot-again-without-network" ] && [ -n "${GITHUB_OUTPUT:-}" ]; then
            echo "network=missing" >> "$GITHUB_OUTPUT"
            exit 0
        fi
    done
fi
if [ -n "${STUB_FAIL_SCRIPT:-}" ] && [ "$name" = "$STUB_FAIL_SCRIPT" ]; then
    exit 1
fi
exit 0
"""
        stub_py = r"""#!/usr/bin/env python3
import os, sys
name = os.path.basename(sys.argv[0])
with open(os.environ["STUB_LOG"], "a", encoding="utf-8") as log:
    log.write(f"{name} {' '.join(sys.argv[1:])}\n")
if os.environ.get("STUB_FAIL_SCRIPT") == name:
    sys.exit(1)
"""
        for name in ("emulator-smoke.sh", "emulator-links.sh", "emulator-search.sh",
                     "emulator-place.sh", "emulator-pubky-pois.sh", "emulator-offline.sh"):
            p = ci / name
            p.write_text(stub_sh)
            p.chmod(0o755)
        py = ci / "sign-in-probe.py"
        py.write_text(stub_py)
        py.chmod(0o755)

        log = tmp / "stub.log"
        log.write_text("")
        out_file = tmp / "github_output.txt"
        out_file.write_text(initial_output)
        env = {
            **os.environ,
            "STUB_LOG": str(log),
            "STUB_NETWORK_MISSING": "1" if network_missing else "0",
            "STUB_FAIL_SCRIPT": fail_script or "",
            "GITHUB_OUTPUT": str(out_file),
        }
        line_codes = []
        for line in script_lines:
            done = subprocess.run(
                ["sh", "-c", line],
                cwd=tmp,
                env=env,
                capture_output=True,
                text=True,
                timeout=15,
            )
            line_codes.append(done.returncode)
            if done.returncode != 0:
                return done.returncode, line_codes, log.read_text().splitlines(), out_file.read_text()
        return 0, line_codes, log.read_text().splitlines(), out_file.read_text()


# Workflow wiring in android.yml: smoke step calls emulator-suite.sh in one line with
# --boot-again-without-network; the new-boot step calls it in one line without the flag into its
# own smoke out dir.
yml = ANDROID_YML.read_text()
smoke_job = re.split(r"\n  [a-z-]+:\n", yml.split("\n  emulator-smoke:\n", 1)[1], maxsplit=1)[0]
smoke_steps = [step for step in smoke_job.split("\n      - ") if "emulator-suite.sh" in step]
expect(len(smoke_steps) == 2, f"expected 2 emulator-suite.sh steps in android.yml, found {len(smoke_steps)}")
expect(not any("emulator-smoke.sh" in line for line in smoke_job.splitlines() if not line.lstrip().startswith("#")),
       "android.yml emulator-smoke job should call emulator-suite.sh, not emulator-smoke.sh directly")
if len(smoke_steps) == 2:
    first, again = smoke_steps
    expect("id: smoke" in first, "first smoke step missing id: smoke")
    expect("if: ${{ !cancelled() && steps.smoke.outputs.network == 'missing' }}" in again,
           f"new-boot smoke step missing network=missing condition: {again!r}")

    first_lines = extract_script_lines(first)
    again_lines = extract_script_lines(again)
    expect(len(first_lines) == 1, f"first smoke step must have a single-line script, got {first_lines!r}")
    expect(len(again_lines) == 1, f"new-boot smoke step must have a single-line script, got {again_lines!r}")
    expect(first_lines == ["bash scripts/ci/emulator-suite.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke --boot-again-without-network"],
           f"first smoke step script wrong: {first_lines!r}")
    expect(again_lines == ["bash scripts/ci/emulator-suite.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke-new-boot"],
           f"new-boot smoke step script wrong: {again_lines!r}")

    # Run the extracted YAML script lines in per-line `sh -c` shells against stub suite scripts:
    # 1) With network=missing, all lines end 0 and no later suite script runs (even if they would fail).
    rc, codes, ran, output_text = run_step_script_lines(
        first_lines, network_missing=True, fail_script="sign-in-probe.py",
    )
    expect(rc == 0 and all(c == 0 for c in codes),
           f"network=missing YAML run failed: rc={rc} codes={codes} ran={ran}")
    expect(ran == ["emulator-smoke.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke --boot-again-without-network"],
           f"network=missing ran later suite scripts: {ran}")
    expect(output_text == "network=missing\n", f"network=missing GITHUB_OUTPUT wrong: {output_text!r}")

    # 2) When DNS resolves on the first boot, all 7 suite scripts run in order and end 0.
    expected_rest = [
        "sign-in-probe.py apk/androidApp-direct-debug.apk /tmp/smoke/sign-in",
        "emulator-links.sh /tmp/smoke/links",
        "emulator-search.sh apk/androidApp-direct-debug.apk /tmp/smoke/search",
        "emulator-place.sh apk/androidApp-direct-debug.apk /tmp/smoke/place",
        "emulator-pubky-pois.sh apk/androidApp-direct-debug.apk /tmp/smoke/pubky-pois",
        "emulator-offline.sh apk/androidApp-direct-debug.apk /tmp/smoke/offline",
    ]
    rc, codes, ran, output_text = run_step_script_lines(first_lines, network_missing=False)
    expect(rc == 0 and all(c == 0 for c in codes), f"first boot passing YAML run failed: {rc} {codes}")
    expect(ran == [
        "emulator-smoke.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke --boot-again-without-network",
        *expected_rest,
    ], f"first boot passing suite order/paths wrong: {ran}")
    expect(output_text == "", f"passing first boot wrote GITHUB_OUTPUT: {output_text!r}")

    # 3) On the new boot, all 7 suite scripts run in order (even if GITHUB_OUTPUT held network=missing).
    rc, codes, ran, _ = run_step_script_lines(
        again_lines, network_missing=True, initial_output="network=missing\n",
    )
    expect(rc == 0 and all(c == 0 for c in codes), f"new-boot YAML run failed: {rc} {codes}")
    expect(ran == [
        "emulator-smoke.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke-new-boot",
        *expected_rest,
    ], f"new-boot suite order/paths wrong: {ran}")

    # 4) A failing suite script stops the suite immediately and fails the step.
    rc, _, ran, _ = run_step_script_lines(first_lines, fail_script="emulator-place.sh")
    expect(rc != 0, "failing emulator-place.sh did not fail the step")
    expect(ran == [
        "emulator-smoke.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke --boot-again-without-network",
        *expected_rest[:4],
    ], f"failing emulator-place.sh ran later scripts or wrong scripts: {ran}")

    rc, _, ran, _ = run_step_script_lines(first_lines, fail_script="emulator-smoke.sh")
    expect(rc != 0 and ran == [
        "emulator-smoke.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke --boot-again-without-network",
    ], f"failing emulator-smoke.sh wrong: rc={rc} ran={ran}")

expect("python3 -I scripts/ci/emulator-smoke-check.py" in yml,
       "android.yml build job does not run scripts/ci/emulator-smoke-check.py")


# Extracted helpers for theme-switch save-on-leaving checks (finger down + after-lift fling).
def extract_smoke_fn(name):
    m = re.search(rf"^{name}\(\) \{{(?:\n.*?\n|[^\n]*)\}}", smoke_text, re.M | re.DOTALL)
    if not m:
        raise AssertionError(f"missing {name}() in emulator-smoke.sh")
    return m.group(0)


FAKE_MOVE_ADB = r"""#!/usr/bin/env bash
state="$FAKE_ADB_STATE"
echo "$*" >> "$state/calls"
n=$(cat "$state/switch_count" 2>/dev/null || echo 0)
if [[ "$*" == "shell run-as "*stat\ * ]]; then
    if [ "$n" -eq 0 ]; then
        echo "2026-12-25 21:30:00.000000000 +0000"
    else
        sec=$(cat "$state/write_sec")
        frac=$(cat "$state/write_frac")
        printf "2026-12-25 21:30:%02d.%s +0000\n" "$((n * 10 + sec))" "$frac"
    fi
    exit 0
fi
if [[ "$*" == "shell run-as "*cat\ * ]]; then
    if [ "$n" -eq 0 ]; then
        cat "$state/json_before"
    elif [ -e "$state/slept_8" ] && [ -e "$state/rested_delta" ]; then
        delta=$(cat "$state/rested_delta")
        python3 -I -c "import sys; n, d = int(sys.argv[1]), float(sys.argv[2]); print(f'{{\"version\":1,\"view\":{{\"lat\":{47.357 - n * d:.6f},\"lon\":8.54,\"zoom\":14.0,\"bearing\":0.0,\"pitch\":0.0}}}}')" "$n" "$delta"
    else
        delta=$(cat "$state/after_delta")
        python3 -I -c "import sys; n, d = int(sys.argv[1]), float(sys.argv[2]); print(f'{{\"version\":1,\"view\":{{\"lat\":{47.357 - n * d:.6f},\"lon\":8.54,\"zoom\":14.0,\"bearing\":0.0,\"pitch\":0.0}}}}')" "$n" "$delta"
    fi
    exit 0
fi
if [[ "$*" == logcat\ -d\ -v\ epoch* ]]; then
    cat "$state/logcat"
    exit 0
fi
if [[ "$*" == "shell "*cmd\ uimode\ night* ]]; then
    n=$((n + 1))
    echo "$n" > "$state/switch_count"
    rm -f "$state/slept_8"
    tag=$(sed -n "s/.*'switch \([^']*\)'.*/\1/p" <<< "$*")
    base=$((1798234200 + n * 10))
    printf "%d.000  1000  1000 I PubkyMapsSmoke: switch %s\n" "$base" "$tag" >> "$state/logcat"
    printf "%d.350  1000  1000 I wm_on_destroy_called: [1,to.pubky.maps.android.MainActivity,performDestroy,0]\n" "$base" >> "$state/logcat"
    exit 0
fi
exit 0
"""

FAKE_SLEEP = r"""#!/usr/bin/env bash
state="$FAKE_ADB_STATE"
if [ "${1:-}" = "8" ]; then
    touch "$state/slept_8"
fi
exit 0
"""


def run_switch_theme(kind, label, write_sec, write_frac, after_delta, rested_delta=None, last_lat="47.357"):
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        (tmp / "bin").mkdir()
        adb = tmp / "bin" / "adb"
        adb.write_text(FAKE_MOVE_ADB)
        adb.chmod(0o755)
        slp = tmp / "bin" / "sleep"
        slp.write_text(FAKE_SLEEP)
        slp.chmod(0o755)
        state = tmp / "state"
        state.mkdir()
        (state / "calls").write_text("")
        (state / "logcat").write_text("")
        (state / "switch_count").write_text("0")
        (state / "write_sec").write_text(str(write_sec))
        (state / "write_frac").write_text(write_frac)
        (state / "json_before").write_text(
            f'{{"version":1,"view":{{"lat":{last_lat},"lon":8.54,"zoom":14.0,"bearing":0.0,"pitch":0.0}}}}\n'
        )
        (state / "after_delta").write_text(str(after_delta))
        if rested_delta is not None:
            (state / "rested_delta").write_text(str(rested_delta))
        out = tmp / "out"
        out.mkdir()
        fns = "\n".join(
            extract_smoke_fn(name)
            for name in (
                "save_view",
                "check_view_file",
                "expect_view",
                "view_lat",
                "south_range",
                "south_of",
                "flung_south_of",
                "mark_to_destroy",
                "written_at",
                "first_write_after",
                "ms_after",
                "pan_down",
                "switch_theme_during_move",
            )
        )
        script = tmp / "test_switch.sh"
        script.write_text(
            f"""#!/usr/bin/env bash
set -euo pipefail
pkg=to.pubky.maps
out={out}
fail() {{ echo "FAIL_MSG: $1" >&2; exit 1; }}
wait_for() {{ return 0; }}
check_alive() {{ return 0; }}
{fns}
night=no
last={last_lat}
switch_theme_during_move {kind} {label}
echo "FINAL_LAST=$last"
""",
            encoding="utf-8",
        )
        env = {**os.environ, "PATH": f"{tmp / 'bin'}:{os.environ['PATH']}", "FAKE_ADB_STATE": str(state), "TZ": "UTC"}
        done = subprocess.run(["bash", str(script)], capture_output=True, text=True, env=env, timeout=15)
        calls = (state / "calls").read_text().splitlines()
        return done.returncode, done.stdout, done.stderr, calls


# 1) flung_south_of rejects a non-flung 800 px drag (0.009 deg south) that south_of accepts.
with tempfile.TemporaryDirectory() as tmp:
    tmp = Path(tmp)
    out = tmp / "out"
    out.mkdir()
    (out / "map-view-drag.json").write_text('{"version":1,"view":{"lat":47.3608,"lon":8.54,"zoom":14.0}}')
    (out / "map-view-fling.json").write_text('{"version":1,"view":{"lat":47.345,"lon":8.54,"zoom":14.0}}')
    range_script = tmp / "range_check.sh"
    range_script.write_text(
        "\n".join([
            "#!/usr/bin/env bash",
            "set -euo pipefail",
            f"out={out}",
            extract_smoke_fn("check_view_file"),
            extract_smoke_fn("south_range"),
            extract_smoke_fn("south_of"),
            extract_smoke_fn("flung_south_of"),
            "check_view_file drag $(south_of 47.37)",
            "if check_view_file drag $(flung_south_of 47.37); then exit 11; fi",
            "check_view_file fling $(flung_south_of 47.37)",
        ]),
        encoding="utf-8",
    )
    range_res = subprocess.run(["bash", str(range_script)], capture_output=True, text=True, timeout=10)
    expect(range_res.returncode == 0, f"flung_south_of vs south_of check failed: rc={range_res.returncode} {range_res.stdout} {range_res.stderr}")

# 2) After-lift fling passes when stat updates +100 ms after destroy and immediate cat holds flung view.
rc, out_s, err_s, calls = run_switch_theme("fling", "fling", write_sec=0, write_frac="450000000", after_delta=0.022)
expect(rc == 0 and "destroy to the view's first write 100 ms" in out_s, f"fling pass case failed: rc={rc} out={out_s!r} err={err_s!r}")
expect(any("input swipe 540 1600 540 800 60; sleep 0.2;" in c and "cmd uimode night yes" in c for c in calls),
       f"fling swipe+sleep command missing: {calls}")

# 3) After-lift fling fails if cameraMoveReason reset at lift (immediate cat holds frozen 0.009 deg
# pre-lift position, even when the recreated map later writes the 0.022 deg post-fling position).
rc, out_s, err_s, _ = run_switch_theme(
    "fling", "fling", write_sec=0, write_frac="450000000", after_delta=0.009, rested_delta=0.022
)
expect(rc != 0 and "no theme switch (fling) first wrote the view within 1 s of the destroy" in err_s,
       f"frozen pre-lift fling view should fail even if rested view moved: rc={rc} out={out_s!r} err={err_s!r}")

# 4) After-lift fling fails when write comes from the recreated map's 1 s rest (+1400 ms after destroy).
rc, out_s, err_s, _ = run_switch_theme("fling", "fling", write_sec=1, write_frac="750000000", after_delta=0.022)
expect(rc != 0 and "destroy to the view's first write 1400 ms" in out_s,
       f"late rest write on fling should fail: rc={rc} out={out_s!r} err={err_s!r}")

# 5) Finger-down switch still passes and lifts the finger only after first_write_after.
rc, out_s, err_s, calls = run_switch_theme("switch", "switched", write_sec=0, write_frac="430000000", after_delta=0.013)
expect(rc == 0 and "destroy to the view's first write 80 ms" in out_s, f"finger-down switch case failed: rc={rc} out={out_s!r} err={err_s!r}")
up_idx = next((i for i, c in enumerate(calls) if c == "shell input motionevent UP 540 600"), None)
stat_idx = next((i for i, c in enumerate(calls) if "stat -c %y" in c), None)
expect(up_idx is not None and stat_idx is not None and stat_idx < up_idx, f"finger lifted before stat check: {calls}")

# 6) check_reopened_view runs both finger-down and after-lift theme switches.
reopened_fn = extract_smoke_fn("check_reopened_view")
expect("switch_theme_during_move switch switched" in reopened_fn and "switch_theme_during_move fling fling" in reopened_fn,
       f"check_reopened_view missing switch/fling calls: {reopened_fn}")

if failures:
    for f in failures:
        print(f"FAIL: {f}")
    sys.exit(1)
print("emulator-smoke-check: ok")
