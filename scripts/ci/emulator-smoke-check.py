#!/usr/bin/env python3
"""Checks scripts/ci/emulator-smoke.sh, scripts/ci/emulator-suite.sh and the shared tile-host DNS
wait (scripts/ci/tile_hosts_wait.py) against a fake adb (including disconnected-device logcat
guards and isolated /tmp/smoke paths), plus .github/workflows/android.yml's emulator-smoke and
.github/workflows/release.yml's install-published new-boot wiring.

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
RELEASE_YML = ROOT / ".github/workflows/release.yml"
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


FAKE_ADB = r"""#!/usr/bin/env bash
state="$FAKE_ADB_STATE"
echo "$*" >> "$state/calls"
if [ -e "$state/adb_fail" ]; then exit 1; fi
if [ -e "$state/adb_no_device" ]; then
    case "$*" in
        "get-state") echo "error: no devices/emulators found" >&2; exit 1 ;;
        "logcat -d") echo "- waiting for device -" >&2; sleep 30; exit 1 ;;
    esac
fi
case "$*" in
    "get-state") echo "device" ;;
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
    adb_no_device=False,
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
        if adb_no_device:
            (state / "adb_no_device").write_text("1")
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

# Never resolves when adb has no attached device (`get-state` exits 1 while `logcat -d` would block):
# exits quickly without hanging on `adb logcat -d`.
code, out, err, calls, logcat_text, output_text = run_smoke(
    extra_args=("--boot-again-without-network",),
    dns_never=True,
    adb_no_device=True,
    github_output="",
    wait_s="0.05",
    settle_s="0",
    poll_s="0.01",
)
expect(code == 0 and output_text == "network=missing\n" and logcat_text is None
       and "get-state" in calls and "logcat -d" not in calls,
       f"no-device dns_never smoke failed: code={code} out={out!r} err={err!r} calls={calls}")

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
suite_bad_part = subprocess.run(
    ["bash", str(SUITE), "app.apk", "out/smoke", "--part", "unknown"],
    capture_output=True, text=True, timeout=10,
)
expect(suite_bad_part.returncode == 2, f"suite unknown part exited {suite_bad_part.returncode}, expected 2")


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


def run_step_script_lines(
    script_lines,
    network_missing=False,
    fail_script=None,
    initial_output="",
    adb_no_device=False,
    wait_exit=None,
    dns_logcat="suite dns logcat\n",
    captured_files=None,
):
    """Runs each line of a workflow step's `script:` in its own `sh -c`, as android-emulator-runner does."""
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        ci = tmp / "scripts" / "ci"
        ci.mkdir(parents=True)
        shutil.copy2(SUITE, ci / "emulator-suite.sh")
        (ci / "emulator-suite.sh").chmod(0o755)
        fake_bin = tmp / "bin"
        fake_bin.mkdir()
        state = tmp / "state"
        state.mkdir()
        (state / "calls").write_text("")
        (state / "logcat").write_text(dns_logcat)
        if adb_no_device:
            (state / "adb_no_device").write_text("1")
        adb = fake_bin / "adb"
        adb.write_text(FAKE_ADB)
        adb.chmod(0o755)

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
if name == "tile_hosts_wait.py":
    forced = os.environ.get("STUB_WAIT_EXIT")
    if forced:
        sys.exit(int(forced))
    if os.environ.get("STUB_NETWORK_MISSING") == "1" and "--boot-again-without-network" in sys.argv[1:]:
        out = os.environ.get("GITHUB_OUTPUT")
        if out:
            with open(out, "a", encoding="utf-8") as f:
                f.write("network=missing\n")
            sys.exit(3)
    sys.exit(0)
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
        for name in ("sign-in-probe.py", "tile_hosts_wait.py"):
            py = ci / name
            py.write_text(stub_py)
            py.chmod(0o755)

        log = tmp / "stub.log"
        log.write_text("")
        out_file = tmp / "github_output.txt"
        out_file.write_text(initial_output)
        smoke_dir = tmp / "smoke"
        smoke_root = str(smoke_dir)
        env = {
            **os.environ,
            "PATH": f"{fake_bin}:{os.environ['PATH']}",
            "FAKE_ADB_STATE": str(state),
            "STUB_LOG": str(log),
            "STUB_NETWORK_MISSING": "1" if network_missing else "0",
            "STUB_FAIL_SCRIPT": fail_script or "",
            "STUB_WAIT_EXIT": "" if wait_exit is None else str(wait_exit),
            "GITHUB_OUTPUT": str(out_file),
        }
        line_codes = []
        rc = 0
        for line in script_lines:
            isolated = line.replace("/tmp/smoke", smoke_root).replace("/tmp/published", smoke_root)
            done = subprocess.run(
                ["sh", "-c", isolated],
                cwd=tmp,
                env=env,
                capture_output=True,
                text=True,
                timeout=15,
            )
            line_codes.append(done.returncode)
            if done.returncode != 0:
                rc = done.returncode
                break
        if captured_files is not None and smoke_dir.exists():
            for path in smoke_dir.iterdir():
                if path.is_file():
                    captured_files[path.name] = path.read_text()
        ran = [
            entry.replace(smoke_root, "/tmp/published" if any("/tmp/published" in line for line in script_lines) else "/tmp/smoke")
            for entry in log.read_text().splitlines()
        ]
        return rc, line_codes, ran, out_file.read_text()


def parse_suite_parts(suite_text):
    """Extracts {part: [script_name, ...]} from emulator-suite.sh's dispatch `case "$part" in` block."""
    blocks = re.findall(r'(?ms)^case "\$part" in\n(.*?)^esac', suite_text)
    body = next((b for b in blocks if re.search(r"(?m)^\s*all\)\s*$", b)), "")
    if not body:
        return {}
    parts = {}
    current = None
    for line in body.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        pm = re.match(r"^([A-Za-z0-9_-]+)\)\s*$", stripped)
        if pm:
            current = pm.group(1)
            parts[current] = []
            continue
        if stripped == ";;":
            current = None
            continue
        if current is None:
            continue
        if "run_smoke_script" in stripped:
            parts[current].append("emulator-smoke.sh")
        for sm in re.finditer(r'"\$here/([A-Za-z0-9_.-]+\.(?:sh|py))"', stripped):
            parts[current].append(sm.group(1))
    return parts


def parse_smoke_matrix(yml_text):
    """Returns (smoke_job_text, matrix_parts, has_fail_fast_false)."""
    smoke_job = re.split(r"\n  [a-z-]+:\n", yml_text.split("\n  emulator-smoke:\n", 1)[1], maxsplit=1)[0]
    m = re.search(r"(?m)^\s*part:\s*\[([^\]]+)\]", smoke_job)
    matrix_parts = [p.strip().strip("'\"") for p in m.group(1).split(",") if p.strip()] if m else []
    fail_fast_false = bool(re.search(r"(?m)^\s*fail-fast:\s*false\b", smoke_job))
    return smoke_job, matrix_parts, fail_fast_false


def check_suite_parts(suite_text, yml_text, ci_scripts):
    """Guards against a suite script landing in 0 parts or 2+ parts, or missing fail-fast/artifact wiring."""
    problems = []
    suite_parts = parse_suite_parts(suite_text)
    smoke_job, matrix_parts, fail_fast_false = parse_smoke_matrix(yml_text)
    if not matrix_parts:
        problems.append("android.yml emulator-smoke job has no matrix.part list")
    if not fail_fast_false:
        problems.append("android.yml emulator-smoke strategy missing fail-fast: false")
    if "name: emulator-smoke-${{ matrix.part }}-api${{ env.API_LEVEL }}" not in smoke_job:
        problems.append("android.yml emulator-smoke artifact name must be unique per part (emulator-smoke-${{ matrix.part }}-api${{ env.API_LEVEL }})")

    # Any emulator-*.sh or sign-in-probe.py in scripts/ci/ not wired into another android.yml job
    # (like region-pack's emulator-region-pack.sh and emulator-regions.sh) belongs to the smoke suite.
    # A script a comment names is not run: only the other jobs' own lines count.
    other_jobs_text = "\n".join(
        line for line in yml_text.replace(smoke_job, "").splitlines() if not line.lstrip().startswith("#")
    )
    all_scripts = suite_parts.get("all", [])
    discovered = sorted(
        name for name in ci_scripts
        if (name == "sign-in-probe.py" or (name.startswith("emulator-") and name.endswith(".sh")))
        and name not in ("emulator-lib.sh", "emulator-suite.sh")
        and name not in other_jobs_text
    )
    expected_suite = sorted(set(all_scripts) | set(discovered))
    if len(all_scripts) != len(set(all_scripts)):
        problems.append(f"emulator-suite.sh `all` repeats a script: {all_scripts}")
    for name in discovered:
        if name not in all_scripts:
            problems.append(f"{name} is not run by emulator-suite.sh `all`")

    counts = {name: [] for name in expected_suite}
    for part in matrix_parts:
        if part not in suite_parts or not suite_parts[part]:
            problems.append(f"android.yml emulator-smoke matrix part {part!r} has no scripts in emulator-suite.sh")
            continue
        for name in suite_parts[part]:
            counts.setdefault(name, []).append(part)
    for name, owners in sorted(counts.items()):
        if len(owners) == 0:
            problems.append(f"suite script {name} is in no emulator-smoke matrix part")
        elif len(owners) > 1:
            problems.append(f"suite script {name} is in multiple emulator-smoke matrix parts: {owners}")
    return problems


# Workflow wiring in android.yml: smoke step calls emulator-suite.sh in one line with
# --part ${{ matrix.part }} and --boot-again-without-network; the new-boot step calls it in one
# line without the flag into its own smoke out dir.
yml = ANDROID_YML.read_text()
suite_text = SUITE.read_text()
ci_script_names = [p.name for p in HERE.iterdir() if p.is_file()]
for problem in check_suite_parts(suite_text, yml, ci_script_names):
    failures.append(problem)

# Guard self-tests on broken copies: script in 0 parts, script in 2 parts, new emulator-*.sh in 0 parts, missing fail-fast.
broken_zero = suite_text.replace('        bash "$here/emulator-offline.sh" "$apk" "$suite_out/offline"\n        ;;\n    search-place)', "        ;;\n    search-place)")
expect(any("emulator-offline.sh is in no emulator-smoke matrix part" in p for p in check_suite_parts(broken_zero, yml, ci_script_names)),
       "suite part guard passed a copy with emulator-offline.sh in 0 parts")
broken_dup = suite_text.replace('    search-place)\n', '    search-place)\n        bash "$here/emulator-offline.sh" "$apk" "$suite_out/offline"\n')
expect(any("emulator-offline.sh is in multiple emulator-smoke matrix parts" in p for p in check_suite_parts(broken_dup, yml, ci_script_names)),
       "suite part guard passed a copy with emulator-offline.sh in 2 parts")
expect(any("emulator-extra.sh is not run by emulator-suite.sh" in p and "emulator-extra.sh is in no emulator-smoke matrix part" in p
           for p in ["; ".join(check_suite_parts(suite_text, yml, [*ci_script_names, "emulator-extra.sh"]))]),
       "suite part guard passed an untracked emulator-extra.sh script")
expect(any("emulator-extra.sh is in no emulator-smoke matrix part" in p
           for p in check_suite_parts(suite_text, "# scripts/ci/emulator-extra.sh\n" + yml, [*ci_script_names, "emulator-extra.sh"])),
       "suite part guard passed an emulator-extra.sh that only a comment of android.yml names")
gone = "\n".join(line for line in suite_text.splitlines() if "/emulator-offline.sh" not in line)
expect(any("emulator-offline.sh is in no emulator-smoke matrix part" in p for p in check_suite_parts(gone, yml, ci_script_names)),
       "suite part guard passed a suite that runs emulator-offline.sh nowhere")
broken_ff = yml.replace("      fail-fast: false\n", "", 1)
expect(any("fail-fast: false" in p for p in check_suite_parts(suite_text, broken_ff, ci_script_names)),
       "suite part guard passed missing fail-fast: false")

smoke_job, matrix_parts, _ = parse_smoke_matrix(yml)
expect(matrix_parts == ["smoke-offline", "search-place", "sign-in-pois"],
       f"emulator-smoke matrix parts unexpected: {matrix_parts}")
expect(any("matrix.part == 'sign-in-pois'" in step and "zbar-tools" in step for step in smoke_job.split("\n      - ")),
       "android.yml emulator-smoke zbar-tools step must match sign-in-pois part")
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
    expect(first_lines == ["bash scripts/ci/emulator-suite.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke --part ${{ matrix.part }} --boot-again-without-network"],
           f"first smoke step script wrong: {first_lines!r}")
    expect(again_lines == ["bash scripts/ci/emulator-suite.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke-new-boot --part ${{ matrix.part }}"],
           f"new-boot smoke step script wrong: {again_lines!r}")

    expected_by_part = {
        "smoke-offline": lambda smoke_dir: [
            f"emulator-smoke.sh apk/androidApp-direct-debug.apk {smoke_dir} --boot-again-without-network"
            if smoke_dir.endswith("/smoke")
            else f"emulator-smoke.sh apk/androidApp-direct-debug.apk {smoke_dir}",
            "emulator-offline.sh apk/androidApp-direct-debug.apk /tmp/smoke/offline",
        ],
        "search-place": lambda _smoke_dir: [
            "emulator-search.sh apk/androidApp-direct-debug.apk /tmp/smoke/search",
            "emulator-place.sh apk/androidApp-direct-debug.apk /tmp/smoke/place",
        ],
        "sign-in-pois": lambda _smoke_dir: [
            "sign-in-probe.py apk/androidApp-direct-debug.apk /tmp/smoke/sign-in",
            "emulator-links.sh /tmp/smoke/links",
            "emulator-pubky-pois.sh apk/androidApp-direct-debug.apk /tmp/smoke/pubky-pois",
        ],
    }

    for part in matrix_parts:
        part_first = [line.replace("${{ matrix.part }}", part) for line in first_lines]
        part_again = [line.replace("${{ matrix.part }}", part) for line in again_lines]

        # 1) With network=missing, all lines end 0, network=missing is written, and no later script runs.
        rc, codes, ran, output_text = run_step_script_lines(
            part_first, network_missing=True, fail_script="emulator-offline.sh",
        )
        expect(rc == 0 and all(c == 0 for c in codes),
               f"{part} network=missing YAML run failed: rc={rc} codes={codes} ran={ran}")
        want_missing = ["emulator-smoke.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke --boot-again-without-network"] if part == "smoke-offline" else []
        expect(ran == want_missing, f"{part} network=missing ran later suite scripts: {ran}")
        expect(output_text == "network=missing\n", f"{part} network=missing GITHUB_OUTPUT wrong: {output_text!r}")

        # 2) Passing first boot runs this part's scripts in order.
        rc, codes, ran, output_text = run_step_script_lines(part_first, network_missing=False)
        expect(rc == 0 and all(c == 0 for c in codes), f"{part} first boot passing YAML run failed: {rc} {codes}")
        expect(ran == expected_by_part[part]("/tmp/smoke/smoke"),
               f"{part} first boot suite order/paths wrong: {ran}")
        expect(output_text == "", f"{part} passing first boot wrote GITHUB_OUTPUT: {output_text!r}")

        # 3) On the new boot, this part's scripts run in order (even if GITHUB_OUTPUT held network=missing).
        rc, codes, ran, _ = run_step_script_lines(
            part_again, network_missing=True, initial_output="network=missing\n",
        )
        expect(rc == 0 and all(c == 0 for c in codes), f"{part} new-boot YAML run failed: {rc} {codes}")
        expect(ran == expected_by_part[part]("/tmp/smoke/smoke-new-boot"),
               f"{part} new-boot suite order/paths wrong: {ran}")

        # 4) Failing the first script in each part stops immediately before the next script.
        first_script = expected_by_part[part]("/tmp/smoke/smoke")[0].split()[0]
        rc, _, ran, _ = run_step_script_lines(part_first, fail_script=first_script)
        expect(rc != 0 and ran == expected_by_part[part]("/tmp/smoke/smoke")[:1],
               f"{part} failing {first_script} wrong: rc={rc} ran={ran}")

    # 5) Local one-command invocation (no --part) runs all 7 scripts in order.
    rc, codes, ran, _ = run_step_script_lines(
        ["bash scripts/ci/emulator-suite.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke"],
        network_missing=False,
    )
    expect(rc == 0 and ran == [
        "emulator-smoke.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke",
        "sign-in-probe.py apk/androidApp-direct-debug.apk /tmp/smoke/sign-in",
        "emulator-links.sh /tmp/smoke/links",
        "emulator-search.sh apk/androidApp-direct-debug.apk /tmp/smoke/search",
        "emulator-place.sh apk/androidApp-direct-debug.apk /tmp/smoke/place",
        "emulator-pubky-pois.sh apk/androidApp-direct-debug.apk /tmp/smoke/pubky-pois",
        "emulator-offline.sh apk/androidApp-direct-debug.apk /tmp/smoke/offline",
    ], f"local emulator-suite.sh (no --part) wrong: rc={rc} ran={ran}")

    # 6) emulator-suite.sh saves dns logcat when connected, and never hangs on `adb logcat -d` when no device is attached.
    for part_name in ("search-place", "sign-in-pois"):
        connected_files = {}
        rc, _, ran, output_text = run_step_script_lines(
            [f"bash scripts/ci/emulator-suite.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke --part {part_name} --boot-again-without-network"],
            network_missing=True,
            adb_no_device=False,
            captured_files=connected_files,
        )
        expect(rc == 0 and ran == [] and output_text == "network=missing\n"
               and connected_files.get("smoke-dns-logcat.txt") == "suite dns logcat\n",
               f"{part_name} connected network=missing wrong: rc={rc} ran={ran} out={output_text!r} files={connected_files}")
        no_dev_files = {}
        rc, _, ran, output_text = run_step_script_lines(
            [f"bash scripts/ci/emulator-suite.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke --part {part_name} --boot-again-without-network"],
            network_missing=True,
            adb_no_device=True,
            captured_files=no_dev_files,
        )
        expect(rc == 0 and ran == [] and output_text == "network=missing\n"
               and "smoke-dns-logcat.txt" not in no_dev_files,
               f"{part_name} no-device network=missing wrong: rc={rc} ran={ran} out={output_text!r} files={no_dev_files}")
        fail_files = {}
        rc, _, ran, _ = run_step_script_lines(
            [f"bash scripts/ci/emulator-suite.sh apk/androidApp-direct-debug.apk /tmp/smoke/smoke --part {part_name}"],
            wait_exit=1,
            adb_no_device=True,
            captured_files=fail_files,
        )
        expect(rc == 1 and ran == [] and "smoke-dns-logcat.txt" not in fail_files,
               f"{part_name} no-device DNS failure wrong: rc={rc} ran={ran} files={fail_files}")

build_job = re.split(r"\n  [a-z-]+:\n", yml.split("\n  build:\n", 1)[1], maxsplit=1)[0]
expect(any(line.strip() == "python3 -I scripts/ci/emulator-smoke-check.py" for line in build_job.splitlines()),
       "android.yml build job does not run scripts/ci/emulator-smoke-check.py")


def check_release_wiring(release_text):
    """Guards release.yml's install-published two-boot smoke test wiring and artifact upload."""
    problems = []
    if "\n  install-published:\n" not in release_text:
        return ["release.yml missing install-published job"]
    job = re.split(r"\n  [a-z-]+:\n", release_text.split("\n  install-published:\n", 1)[1], maxsplit=1)[0]
    steps = [step for step in job.split("\n      - ") if any(
        "emulator-smoke.sh" in line and not line.lstrip().startswith("#") for line in step.splitlines()
    )]
    if len(steps) != 2:
        problems.append(f"release.yml install-published expected 2 emulator-smoke.sh steps, found {len(steps)}")
        return problems
    first, again = steps
    if not re.search(r"(?m)^\s*id:\s*smoke\b", first):
        problems.append("release.yml install-published first smoke step missing id: smoke")
    if "if: ${{ !cancelled() && steps.smoke.outputs.network == 'missing' }}" not in again:
        problems.append(f"release.yml install-published new-boot smoke step missing network=missing condition: {again!r}")
    first_lines = extract_script_lines(first)
    again_lines = extract_script_lines(again)
    want_first = ["bash scripts/ci/emulator-smoke.sh published/app.apk /tmp/published/smoke --boot-again-without-network"]
    want_again = ["bash scripts/ci/emulator-smoke.sh published/app.apk /tmp/published/smoke-new-boot"]
    if first_lines != want_first:
        problems.append(f"release.yml install-published first smoke script wrong: {first_lines!r}")
    if again_lines != want_again:
        problems.append(f"release.yml install-published new-boot smoke script wrong: {again_lines!r}")
    if not re.search(r"(?ms)name:\s+install-published-api\$\{\{\s*env\.API_LEVEL\s*\}\}\s*\n\s+path:\s+/tmp/published/\s*$", job):
        problems.append("release.yml install-published upload-artifact missing path: /tmp/published/")
    return problems


release_yml = RELEASE_YML.read_text()
release_problems = check_release_wiring(release_yml)
failures.extend(release_problems)
if not release_problems:
    rel_job = re.split(r"\n  [a-z-]+:\n", release_yml.split("\n  install-published:\n", 1)[1], maxsplit=1)[0]
    rel_first, rel_again = [
        extract_script_lines(step)
        for step in rel_job.split("\n      - ")
        if any("emulator-smoke.sh" in line and not line.lstrip().startswith("#") for line in step.splitlines())
    ]
    rc, codes, ran, output_text = run_step_script_lines(rel_first, network_missing=True)
    expect(rc == 0 and all(c == 0 for c in codes) and output_text == "network=missing\n"
           and ran == ["emulator-smoke.sh published/app.apk /tmp/published/smoke --boot-again-without-network"],
           f"release.yml first smoke network=missing wrong: rc={rc} codes={codes} ran={ran} out={output_text!r}")
    rc, codes, ran, output_text = run_step_script_lines(rel_first, network_missing=False)
    expect(rc == 0 and all(c == 0 for c in codes) and output_text == ""
           and ran == ["emulator-smoke.sh published/app.apk /tmp/published/smoke --boot-again-without-network"],
           f"release.yml first smoke pass wrong: rc={rc} codes={codes} ran={ran} out={output_text!r}")
    rc, codes, ran, _ = run_step_script_lines(rel_again, network_missing=True, initial_output="network=missing\n")
    expect(rc == 0 and all(c == 0 for c in codes)
           and ran == ["emulator-smoke.sh published/app.apk /tmp/published/smoke-new-boot"],
           f"release.yml new-boot smoke wrong: rc={rc} codes={codes} ran={ran}")
    rc, _, ran, _ = run_step_script_lines(rel_first, fail_script="emulator-smoke.sh")
    expect(rc != 0 and ran == ["emulator-smoke.sh published/app.apk /tmp/published/smoke --boot-again-without-network"],
           f"release.yml failing first smoke wrong: rc={rc} ran={ran}")

expect(any("expected 2 emulator-smoke.sh steps" in p for p in check_release_wiring(
    release_yml.replace("      - name: install and smoke-test the published APK, on a new boot\n", "", 1)
               .replace("        script: bash scripts/ci/emulator-smoke.sh published/app.apk /tmp/published/smoke-new-boot\n", "", 1))),
    "release wiring check passed missing new-boot step")
expect(any("missing id: smoke" in p for p in check_release_wiring(release_yml.replace("        id: smoke\n", "", 1))),
       "release wiring check passed missing id: smoke")
expect(any("missing network=missing condition" in p for p in check_release_wiring(
    release_yml.replace("        if: ${{ !cancelled() && steps.smoke.outputs.network == 'missing' }}\n", "", 1))),
    "release wiring check passed missing network=missing condition")
expect(any("first smoke script wrong" in p for p in check_release_wiring(
    release_yml.replace("/tmp/published/smoke --boot-again-without-network", "/tmp/published/smoke", 1))),
    "release wiring check passed missing --boot-again-without-network")
expect(any("new-boot smoke script wrong" in p for p in check_release_wiring(
    release_yml.replace("/tmp/published/smoke-new-boot", "/tmp/published/smoke-new-boot --boot-again-without-network", 1))),
    "release wiring check passed --boot-again-without-network on new boot")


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

# 7) Non-debug (release) APKs without run-as still test theme recreation and Back destruction,
# waiting for MainActivity's destroy via mark_to_destroy and giving cold geo: link starts 60 s.
expect("check_release_activity_recreation" in smoke_text.split("if adb shell run-as", 1)[1],
       "emulator-smoke.sh else branch must call check_release_activity_recreation")


def run_release_smoke(destroy_delay=2, missing_destroy_on="", crash_on="", crash_on_check_num=0):
    rel_fns = "\n".join(
        extract_smoke_fn(name)
        for name in ("mark_to_destroy", "wait_for_destroy", "check_release_activity_recreation")
    )
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        (tmp / "bin").mkdir()
        state = tmp / "state"
        state.mkdir()
        (state / "calls").write_text("")
        (state / "waits").write_text("")
        (state / "sleeps").write_text("")
        (state / "crash_checks").write_text("")
        (state / "logcat").write_text("")
        (state / "seq").write_text("0")
        out = tmp / "out"
        out.mkdir()
        fake_rel_adb = tmp / "bin" / "adb"
        fake_rel_adb.write_text(
            "#!/usr/bin/env bash\n"
            'state="$FAKE_REL_STATE"\n'
            'echo "$*" >> "$state/calls"\n'
            'if [ "$1" = "get-state" ]; then exit 0; fi\n'
            'if [[ "$*" == logcat\\ -d\\ -v\\ epoch* ]]; then\n'
            '    if [ -f "$state/pending_tag" ]; then\n'
            '        rem=$(cat "$state/pending_rem")\n'
            '        if [ "$rem" -le 0 ]; then\n'
            '            tag=$(cat "$state/pending_tag")\n'
            '            if [ "$tag" != "${MISSING_DESTROY_ON:-}" ]; then\n'
            '                ts=$(cat "$state/pending_ts")\n'
            '                printf "%d.250  1000  1000 I wm_on_destroy_called: [1,to.pubky.maps.android.MainActivity,performDestroy,0]\\n" "$ts" >> "$state/logcat"\n'
            '            fi\n'
            '            rm -f "$state/pending_tag" "$state/pending_rem" "$state/pending_ts"\n'
            '        else\n'
            '            echo $((rem - 1)) > "$state/pending_rem"\n'
            '        fi\n'
            '    fi\n'
            '    cat "$state/logcat"\n'
            '    exit 0\n'
            'fi\n'
            'if [[ "$*" == "shell "*PubkyMapsSmoke* ]]; then\n'
            '    seq=$(cat "$state/seq")\n'
            '    seq=$((seq + 1))\n'
            '    echo "$seq" > "$state/seq"\n'
            '    ts=$((1798235000 + seq * 10))\n'
            '    tag=$(sed -n "s/.*\'\\([^\']*\\)\'.*/\\1/p" <<< "$*")\n'
            '    printf "%d.000  1000  1000 I PubkyMapsSmoke: %s\\n" "$ts" "$tag" >> "$state/logcat"\n'
            '    echo "$tag" > "$state/pending_tag"\n'
            '    echo "$ts" > "$state/pending_ts"\n'
            f'    echo "{destroy_delay}" > "$state/pending_rem"\n'
            '    exit 0\n'
            'fi\n'
            'exit 0\n',
            encoding="utf-8",
        )
        fake_rel_adb.chmod(0o755)
        fake_sleep = tmp / "bin" / "sleep"
        fake_sleep.write_text(
            "#!/usr/bin/env bash\n"
            'echo "$1" >> "$FAKE_REL_STATE/sleeps"\n'
            'exit 0\n',
            encoding="utf-8",
        )
        fake_sleep.chmod(0o755)
        rel_script = tmp / "test_release_smoke.sh"
        rel_script.write_text(
            f"""#!/usr/bin/env bash
set -euo pipefail
pkg=to.pubky.maps
out={out}
fail() {{ echo "FAIL_MSG: $1" >&2; exit 1; }}
wait_for() {{ echo "wait_for $1 $2" >> "$FAKE_REL_STATE/waits"; return 0; }}
wait_gone() {{ echo "wait_gone $1 $2" >> "$FAKE_REL_STATE/waits"; return 0; }}
check_alive() {{ check_no_crash "$1"; }}
check_no_crash() {{
    echo "$1" >> "$FAKE_REL_STATE/crash_checks"
    if [ -n "${{CRASH_ON:-}}" ] && [ "$1" = "$CRASH_ON" ]; then
        if [ "${{CRASH_ON_CHECK_NUM:-0}}" -eq 0 ] || [ "$(grep -cF "$1" "$FAKE_REL_STATE/crash_checks")" -ge "$CRASH_ON_CHECK_NUM" ]; then
            fail "crashed: $1"
        fi
    fi
}}
{rel_fns}
check_release_activity_recreation
""",
            encoding="utf-8",
        )
        rel_env = {
            **os.environ,
            "PATH": f"{tmp / 'bin'}:{os.environ['PATH']}",
            "FAKE_REL_STATE": str(state),
            "MISSING_DESTROY_ON": missing_destroy_on,
            "CRASH_ON": crash_on,
            "CRASH_ON_CHECK_NUM": str(crash_on_check_num),
        }
        res = subprocess.run(["bash", str(rel_script)], capture_output=True, text=True, env=rel_env, timeout=15)
        return (
            res.returncode,
            res.stdout,
            res.stderr,
            (state / "calls").read_text().splitlines(),
            (state / "waits").read_text().splitlines(),
            (state / "sleeps").read_text().splitlines(),
            (state / "logcat").read_text().splitlines(),
        )


rc, out_s, err_s, rel_calls, rel_waits, rel_sleeps, rel_logcat = run_release_smoke(destroy_delay=2)
expect(
    rc == 0
    and any("cmd uimode night yes" in c and "PubkyMapsSmoke" in c for c in rel_calls)
    and any("cmd uimode night no" in c and "PubkyMapsSmoke" in c for c in rel_calls)
    and sum(1 for c in rel_calls if "input keyevent KEYCODE_BACK" in c) == 2
    and "wait_for Drag handle 60" in rel_waits
    and len(rel_sleeps) == 6
    and all(s == "1" for s in rel_sleeps)
    and sum(1 for line in rel_logcat if "wm_on_destroy_called" in line) == 3,
    f"release recreation helper failed: rc={rc} calls={rel_calls} waits={rel_waits} sleeps={rel_sleeps} logcat={rel_logcat} err={err_s!r}",
)
for missing_tag, label in (
    ("switch release-yes", "theme switch (yes)"),
    ("switch release-no", "theme switch (no)"),
    ("lift release-back", "back on the release app"),
):
    rc, _, err_s, _, _, _, _ = run_release_smoke(destroy_delay=0, missing_destroy_on=missing_tag)
    expect(
        rc != 0 and f"MainActivity was not destroyed ({label})" in err_s,
        f"release helper missed missing destroy for {missing_tag}: rc={rc} err={err_s!r}",
    )
rc, _, err_s, _, _, crash_sleeps, _ = run_release_smoke(
    destroy_delay=10, crash_on="theme switch (yes)", crash_on_check_num=1
)
expect(
    rc != 0 and "crashed: theme switch (yes)" in err_s and crash_sleeps == [],
    f"release helper missed theme-switch crash before destroy: rc={rc} sleeps={crash_sleeps} err={err_s!r}",
)
rc, _, err_s, _, _, crash_sleeps, _ = run_release_smoke(
    destroy_delay=2, crash_on="back on the release app", crash_on_check_num=2
)
expect(
    rc != 0 and "crashed: back on the release app" in err_s and len(crash_sleeps) == 5,
    f"release helper missed back crash before destroy: rc={rc} sleeps={crash_sleeps} err={err_s!r}",
)


def ui_hierarchy(*nodes):
    return "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">" + "".join(nodes) + "</hierarchy>"


def ui_node(label, bounds, desc=False):
    return (
        f'<node index="0" text="{"" if desc else label}" resource-id="" class="android.view.View" '
        f'package="to.pubky.maps" content-desc="{label if desc else ""}" checkable="false" '
        f'checked="false" clickable="true" enabled="true" focusable="false" focused="false" '
        f'scrollable="false" long-clickable="false" password="false" selected="false" bounds="{bounds}" />'
    )


def run_smoke_ui(screens, body):
    ui_fns = "\n".join(extract_smoke_fn(name) for name in ("scroll_to", "open_settings"))
    fake_ui_adb = r"""#!/usr/bin/env bash
state="$FAKE_UI_STATE"
echo "$*" >> "$state/calls"
case "$*" in
    "shell uiautomator dump"*)
        n=$(( $(cat "$state/at") + 1 ))
        [ -e "$state/screens/$n" ] && echo "$n" > "$state/at"
        ;;
    "exec-out cat /sdcard/ui.xml")
        cat "$state/screens/$(cat "$state/at")"
        ;;
    "shell input tap"*) echo "$4 $5" >> "$state/taps" ;;
    "shell input swipe"*) echo "$*" >> "$state/swipes" ;;
esac
exit 0
"""
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        (tmp / "bin").mkdir()
        adb = tmp / "bin" / "adb"
        adb.write_text(fake_ui_adb, encoding="utf-8")
        adb.chmod(0o755)
        sleep_bin = tmp / "bin" / "sleep"
        sleep_bin.write_text('#!/usr/bin/env bash\necho "$1" >> "$FAKE_UI_STATE/sleeps"\n', encoding="utf-8")
        sleep_bin.chmod(0o755)
        state = tmp / "state"
        (state / "screens").mkdir(parents=True)
        for i, screen in enumerate(screens, 1):
            (state / "screens" / str(i)).write_text(screen, encoding="utf-8")
        (state / "at").write_text("0", encoding="utf-8")
        out = tmp / "out"
        out.mkdir()
        env = {**os.environ, "PATH": f"{tmp / 'bin'}:{os.environ['PATH']}", "FAKE_UI_STATE": str(state)}
        bash_sleep = (
            'sleep() { echo "$1" >> "$FAKE_UI_STATE/sleeps"; '
            'case "$1" in ""|*[!0-9]*) ;; *) SECONDS=$((SECONDS + $1)) ;; esac; }; '
        )
        script = (
            f'set -euo pipefail; {bash_sleep}out="$1"; pkg=to.pubky.maps; '
            'source "$2"; screenshot() { :; }; check_alive() { :; }; '
            f'{ui_fns}\n{body}'
        )
        done = subprocess.run(
            ["bash", "-c", script, "check", str(out), str(HERE / "emulator-lib.sh")],
            capture_output=True,
            text=True,
            env=env,
            timeout=15,
        )
        taps = (state / "taps").read_text().splitlines() if (state / "taps").exists() else []
        swipes = (state / "swipes").read_text().splitlines() if (state / "swipes").exists() else []
        sleeps = (state / "sleeps").read_text().split() if (state / "sleeps").exists() else []
        return done.returncode, done.stdout.strip(), done.stderr, taps, swipes, sleeps


# scroll_to waits until two dumps 1 s apart show the same bounds for the row, without swiping while it settles.
ROW_MID = ui_hierarchy(ui_node("What is stored online", "[42,1400][500,1500]"))
ROW_SETTLED = ui_hierarchy(ui_node("What is stored online", "[42,1000][500,1100]"))
ROW_TOO_HIGH = ui_hierarchy(ui_node("What is stored online", "[42,100][500,200]"))
ROW_PULLED_DOWN = ui_hierarchy(ui_node("What is stored online", "[42,600][500,700]"))

rc, out_s, err_s, _, swipes, sleeps = run_smoke_ui(
    [ROW_MID, ROW_SETTLED, ROW_SETTLED], 'xy=$(scroll_to "What is stored online"); echo "$xy"'
)
expect(
    rc == 0 and out_s == "271 1050" and swipes == [] and sleeps == ["1", "1"],
    f"scroll_to did not wait for settled bounds without swiping: rc={rc} out={out_s!r} swipes={swipes} sleeps={sleeps} err={err_s!r}",
)

# If the row coasts behind the top bar (y < 280) while settling, scroll_to swipes down slowly and settles again.
rc, out_s, err_s, _, swipes, sleeps = run_smoke_ui(
    [ROW_MID, ROW_TOO_HIGH, ROW_PULLED_DOWN, ROW_PULLED_DOWN], 'xy=$(scroll_to "What is stored online"); echo "$xy"'
)
expect(
    rc == 0 and out_s == "271 650" and swipes == ["shell input swipe 540 900 540 1400 1000"],
    f"scroll_to missed row coasting above top bar: rc={rc} out={out_s!r} swipes={swipes} err={err_s!r}",
)

# If the row stays in view [280, limit) and keeps moving past 5 checks, scroll_to keeps waiting instead of swiping.
ROW_MOVING = [
    ui_hierarchy(ui_node("What is stored online", f"[42,{y}][500,{y + 100}]"))
    for y in (1400, 1300, 1200, 1100, 1000, 900, 800, 800)
]
rc, out_s, err_s, _, swipes, _ = run_smoke_ui(
    ROW_MOVING, 'xy=$(scroll_to "What is stored online"); echo "$xy"'
)
expect(
    rc == 0 and out_s == "271 850" and swipes == [],
    f"scroll_to swiped a visible moving row: rc={rc} out={out_s!r} swipes={swipes} err={err_s!r}",
)

# If the row stays in [280, limit) and never settles across all 12 outer attempts, scroll_to returns 1 without swiping.
ROW_NEVER_SETTLES = [
    ui_hierarchy(ui_node("What is stored online", f"[42,{1400 - (i % 2) * 100}][500,{1500 - (i % 2) * 100}]"))
    for i in range(72)
]
rc, out_s, err_s, _, swipes, _ = run_smoke_ui(
    ROW_NEVER_SETTLES, 'xy=$(scroll_to "What is stored online"); echo "$xy"'
)
expect(
    rc == 1 and out_s == "" and swipes == [],
    f"scroll_to did not return 1 without swiping when row never settles: rc={rc} out={out_s!r} swipes={swipes} err={err_s!r}",
)

# If the row disappears below y >= 800 while settling, scroll_to still swipes up to bring it back.
EMPTY_SCREEN = ui_hierarchy()
rc, out_s, err_s, _, swipes, _ = run_smoke_ui(
    [ROW_MID, EMPTY_SCREEN, ROW_MID, ROW_MID], 'xy=$(scroll_to "What is stored online"); echo "$xy"'
)
expect(
    rc == 0 and out_s == "271 1450" and swipes == ["shell input swipe 540 1800 540 1000 600"],
    f"scroll_to failed to swipe up after row disappeared at y>=800: rc={rc} out={out_s!r} swipes={swipes} err={err_s!r}",
)

# open_settings waits for Settings bounds to settle after You opens (sliding in via NavHost) before tapping it.
MAP_YOU = ui_hierarchy(ui_node("You", "[900,100][1000,200]", desc=True))
YOU_SLIDING = ui_hierarchy(ui_node("Settings", "[960,120][1088,248]", desc=True))
YOU_SETTLED = ui_hierarchy(ui_node("Settings", "[900,120][1028,248]", desc=True))
SETTINGS_PAGE = ui_hierarchy(ui_node("Theme", "[42,400][300,460]"))
rc, out_s, err_s, taps, _, _ = run_smoke_ui(
    [MAP_YOU, YOU_SLIDING, YOU_SETTLED, YOU_SETTLED, SETTINGS_PAGE], "open_settings"
)
expect(
    rc == 0 and taps == ["950 150", "964 184"],
    f"open_settings tapped stale/mid-slide Settings bounds: rc={rc} taps={taps} err={err_s!r}",
)

if failures:
    for f in failures:
        print(f"FAIL: {f}")
    sys.exit(1)
print("emulator-smoke-check: ok")
