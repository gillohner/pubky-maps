#!/usr/bin/env python3
"""Checks scripts/ci/benchmark-run.sh, scripts/ci/anr-lib.sh, scripts/ci/frame-timing.sh,
StartSteps.kt / StartupBenchmark.kt, and .github/workflows/baseline-profile.yml: benchmark and
Baseline Profile runs wait for the default map tile hosts to resolve on the phone before starting
(failing with the missing network and Wi-Fi state when they do not), hide other apps' "isn't
responding" dialogs (hide_error_dialogs 1) before starting the app, do not clear logcat between
iterations, save logcat.txt, fail on an ANR of to.pubky.maps (also when the command exited 0), and
print the app's last log lines (app_log.py) on any failure or own ANR.
CI: android.yml, build job.

Usage: benchmark-run-check.py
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
BENCHMARK_RUN = HERE / "benchmark-run.sh"
ANR_LIB = HERE / "anr-lib.sh"
APP_LOG = HERE / "app_log.py"
FRAME_TIMING = HERE / "frame-timing.sh"
BASELINE_PROFILE = ROOT / ".github/workflows/baseline-profile.yml"
START_STEPS = ROOT / "baselineprofile/src/main/kotlin/to/pubky/maps/baselineprofile/StartSteps.kt"
STARTUP_BENCHMARK = ROOT / "baselineprofile/src/main/kotlin/to/pubky/maps/baselineprofile/StartupBenchmark.kt"
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


FAKE_ADB = r"""#!/usr/bin/env bash
state="$FAKE_ADB_STATE"
echo "$*" >> "$state/calls"
if [ -e "$state/adb_fail" ]; then exit 1; fi
if [ -e "$state/log_adb_fail" ]; then
    case "$*" in
        *settings*|*logcat*) exit 1 ;;
    esac
fi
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
        if [ -e "$state/dns_fail_host" ] && [ "$(cat "$state/dns_fail_host")" = "$host" ]; then
            echo "ping: unknown host $host" >&2
            exit 2
        fi
        if [ -e "$state/resolve_after" ] && [ "$count" -le "$(cat "$state/resolve_after")" ]; then
            echo "ping: unknown host $host" >&2
            exit 2
        fi
        if [ -e "$state/drop_on" ] && [ "$count" = "$(cat "$state/drop_on")" ]; then
            echo "ping: unknown host $host" >&2
            exit 2
        fi
        if [ -e "$state/drop_after" ] && [ "$count" -gt "$(cat "$state/drop_after")" ]; then
            echo "ping: unknown host $host" >&2
            exit 2
        fi
        echo "PING $host (127.0.0.1): 56 data bytes"
        if [ -e "$state/icmp_blocked" ]; then exit 1; fi
        ;;
esac
exit 0
"""


def run(command_script, logcat="", extra_args=(), adb_fail=False, log_adb_fail=False,
        adb_no_device=False, dns_never=False, dns_fail_host=None, resolve_after=None, drop_on=None,
        drop_after=None, icmp_blocked=False, wifi_status=None,
        wait_s="1", settle_s="0", poll_s="0"):
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        (tmp / "bin").mkdir()
        adb = tmp / "bin" / "adb"
        adb.write_text(FAKE_ADB)
        adb.chmod(0o755)
        cmd = tmp / "cmd.sh"
        cmd.write_text(f'#!/usr/bin/env bash\necho "cmd:$*" >> "$FAKE_ADB_STATE/calls"\n{command_script}\n')
        cmd.chmod(0o755)
        state = tmp / "state"
        state.mkdir()
        (state / "calls").write_text("")
        (state / "logcat").write_text(logcat)
        if adb_no_device:
            (state / "adb_no_device").write_text("1")
        if adb_fail:
            (state / "adb_fail").write_text("1")
        if log_adb_fail:
            (state / "log_adb_fail").write_text("1")
        if dns_never:
            (state / "dns_never").write_text("1")
        if dns_fail_host is not None:
            (state / "dns_fail_host").write_text(dns_fail_host)
        if resolve_after is not None:
            (state / "resolve_after").write_text(str(resolve_after))
        if drop_on is not None:
            (state / "drop_on").write_text(str(drop_on))
        if drop_after is not None:
            (state / "drop_after").write_text(str(drop_after))
        if icmp_blocked:
            (state / "icmp_blocked").write_text("1")
        if wifi_status is not None:
            (state / "wifi_status").write_text(wifi_status)
        out = tmp / "out"
        env = {
            **os.environ,
            "PATH": f"{tmp / 'bin'}:{os.environ['PATH']}",
            "FAKE_ADB_STATE": str(state),
            "BENCHMARK_DNS_WAIT_S": str(wait_s),
            "BENCHMARK_DNS_SETTLE_S": str(settle_s),
            "BENCHMARK_DNS_POLL_S": str(poll_s),
        }
        done = subprocess.run(
            ["bash", str(BENCHMARK_RUN), str(out), "benchmark failed", str(cmd), *extra_args],
            capture_output=True, text=True, env=env, timeout=30,
        )
        calls = (state / "calls").read_text().splitlines()
        logcat_text = (out / "logcat.txt").read_text() if (out / "logcat.txt").exists() else None
        return done.returncode, done.stdout, done.stderr, calls, logcat_text


def run_frame_timing(gradle_exit=0, logcat="", write_result=True, extra_args=(), adb_no_device=False):
    """Runs the real scripts/ci/frame-timing.sh in a temporary workspace with fake adb, curl,
    ./gradlew, and a python3 wrapper (app_log.py real, fixture/summary scripts stubbed)."""
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        fake_bin = tmp / "bin"
        fake_bin.mkdir()
        (fake_bin / "adb").write_text(FAKE_ADB)
        (fake_bin / "adb").chmod(0o755)
        (fake_bin / "curl").write_text("#!/usr/bin/env bash\nexit 0\n")
        (fake_bin / "curl").chmod(0o755)
        py_wrapper = (
            "#!/usr/bin/env bash\n"
            f'state="$FAKE_ADB_STATE"\n'
            'for arg in "$@"; do\n'
            '    case "$arg" in\n'
            f'        */app_log.py) exec "{sys.executable}" "$@" ;;\n'
            '        */frame_timing.py) echo "frame_timing.py $*" >> "$state/calls"; exit 0 ;;\n'
            '        *fixture_server.py | *frame_timing_gps.py) trap "exit 0" TERM; while true; do sleep 1; done ;;\n'
            '    esac\n'
            'done\n'
            f'exec "{sys.executable}" "$@"\n'
        )
        (fake_bin / "python3").write_text(py_wrapper)
        (fake_bin / "python3").chmod(0o755)

        fake_root = tmp / "repo"
        ci_dir = fake_root / "scripts/ci"
        ci_dir.mkdir(parents=True)
        for src in (FRAME_TIMING, ANR_LIB, APP_LOG):
            shutil.copy2(src, ci_dir / src.name)
        (fake_root / "shared/src/commonTest/fixtures/search").mkdir(parents=True)
        (fake_root / "shared/src/commonTest/fixtures/place").mkdir(parents=True)
        (fake_root / "baselineprofile/build/outputs").mkdir(parents=True)
        gradlew = fake_root / "gradlew"
        gradlew.write_text(
            "#!/usr/bin/env bash\n"
            'echo "gradlew $*" >> "$FAKE_ADB_STATE/calls"\n'
            + (
                f'echo "{{}}" > "{fake_root}/baselineprofile/build/outputs/to.pubky.maps-benchmarkData.json"\n'
                if write_result
                else ""
            )
            + f"exit {gradle_exit}\n"
        )
        gradlew.chmod(0o755)

        state = tmp / "state"
        state.mkdir()
        (state / "calls").write_text("")
        (state / "logcat").write_text(logcat)
        if adb_no_device:
            (state / "adb_no_device").write_text("1")
        out = tmp / "out"
        env = {**os.environ, "PATH": f"{fake_bin}:{os.environ['PATH']}", "FAKE_ADB_STATE": str(state)}
        done = subprocess.run(
            ["bash", str(ci_dir / "frame-timing.sh"), str(out), *extra_args],
            capture_output=True, text=True, env=env, timeout=30,
        )
        calls = (state / "calls").read_text().splitlines()
        return done.returncode, done.stdout, done.stderr, calls, (out / "benchmarkData.json").exists(), (out / "logcat.txt").exists()


PKG = "to.pubky.maps"
START = f"12-22 10:00:00.000   550   600 I ActivityManager: Start proc 1234:{PKG}/u0a1 for top {{{PKG}/{PKG}.android.MainActivity}}"
APP_LINE = "12-22 10:00:01.000  1234  1234 I PubkyMapsMap: map drawn: its first whole view"
OWN_ANR = f"12-22 10:00:05.000   550   600 E ActivityManager: ANR in {PKG} ({PKG}/.android.MainActivity)"
SECONDARY_ANR = f"12-22 10:00:05.000   550   600 E ActivityManager: ANR in {PKG}:remote ({PKG}/.RemoteService)"
OTHER_ANRS = (
    "12-22 10:00:05.000   550   600 E ActivityManager: ANR in com.google.android.apps.nexuslauncher\n"
    f"12-22 10:00:06.000   550   600 E ActivityManager: ANR in {PKG}x\n"
    f"12-22 10:00:07.000   550   600 E ActivityManager: ANR in {PKG}.extra\n"
    "12-22 10:00:08.000   550   600 E ActivityManager: ANR in to-pubky-maps\n"
)

# Missing command arguments fail cleanly.
missing = subprocess.run(["bash", str(BENCHMARK_RUN), "out", "msg"], capture_output=True, text=True, timeout=10)
expect(missing.returncode == 2, f"benchmark-run.sh with 2 args exited {missing.returncode}, expected 2")

# Passing command with spaces in arguments and no ANR: hides error dialogs and clears logcat before running, saves logcat.txt.
code, out, err, calls, logcat_text = run("exit 0", f"{START}\n{APP_LINE}\n", extra_args=("hello world", "--flag"))
expect(code == 0, f"passing run failed: {code} {out} {err}")
expect("hide_error_dialogs: 1" in err, f"hide_error_dialogs not logged: {err!r}")
expect("cmd:hello world --flag" in calls, f"arguments with spaces not preserved: {calls}")
cmd_idx = next(i for i, c in enumerate(calls) if c.startswith("cmd:"))
for step in (
    "shell ping -c 1 -W 2 tiles.openfreemap.org",
    "shell ping -c 1 -W 2 tiles.versatiles.org",
    "shell settings put global hide_error_dialogs 1",
    "logcat -G 16M",
    "logcat -c",
):
    expect(step in calls and calls.index(step) < cmd_idx,
           f"{step!r} did not run before the command: {calls}")
expect("logcat -d" in calls and cmd_idx < calls.index("logcat -d"),
       f"logcat -d did not run after the command: {calls}")
expect(logcat_text is not None and APP_LINE in logcat_text, "logcat.txt not saved")
expect("::error::" not in out and "::group::" not in out, f"passing run printed errors or log group: {out!r}")

# Failing command without own ANR: prints failure message and app_log group, keeps command exit code.
code, out, err, calls, _ = run("exit 2", f"{START}\n{APP_LINE}\n")
expect(code == 2, f"failing run exit {code}, expected 2")
expect("::error::benchmark failed" in out and "(ANR)" not in out, f"failing run errors: {out!r}")
expect("::group::The app's last log lines" in out and APP_LINE in out and "::endgroup::" in out,
       f"failing run did not print app log lines: {out!r}")

# Failing command with own ANR: prints both failure message and ANR line, plus app_log group.
code, out, err, calls, _ = run("exit 1", f"{START}\n{APP_LINE}\n{OWN_ANR}\n")
expect(code == 1, f"failing ANR run exit {code}, expected 1")
expect("::error::benchmark failed" in out
       and f"::error::Pubky Maps had stopped responding (ANR) and Android closed it: {OWN_ANR}" in out,
       f"failing ANR run missing error lines: {out!r}")
expect("::group::The app's last log lines" in out and "::endgroup::" in out, f"failing ANR run missing log group: {out!r}")

# Passing command with own ANR (main or secondary process) in logcat: fails and prints ANR line + app_log group.
for anr_label, anr_line in (("main", OWN_ANR), ("secondary", SECONDARY_ANR)):
    code, out, err, calls, _ = run("exit 0", f"{START}\n{APP_LINE}\n{anr_line}\n")
    expect(code == 1, f"passing command with {anr_label} ANR exited {code}, expected 1")
    expect(f"::error::Pubky Maps had stopped responding (ANR) and Android closed it: {anr_line}" in out
           and "::error::benchmark failed" not in out,
           f"passing command with {anr_label} ANR errors: {out!r}")
    expect("::group::The app's last log lines" in out and APP_LINE in out and "::endgroup::" in out,
           f"passing command with {anr_label} ANR missing app log group: {out!r}")

# Passing command with another app's ANR or similar package name: passes.
code, out, err, calls, _ = run("exit 0", f"{START}\n{APP_LINE}\n{OTHER_ANRS}")
expect(code == 0 and "::error::" not in out, f"other app ANR failed the run: {code} {out!r}")

# Failing settings/logcat adb calls do not crash a passing or failing run.
code, out, err, _, _ = run("exit 0", log_adb_fail=True)
expect(code == 0, f"log adb failure broke passing run: {code} {out} {err}")
code, out, err, _, _ = run("exit 3", log_adb_fail=True)
expect(code == 3 and "::error::benchmark failed" in out and "::group::The app's last log lines" in out,
       f"log adb failure broke error reporting: {code} {out!r}")

# DNS wait: tile hosts resolve even when ICMP echo fails (exit 1 with PING header).
code, out, err, calls, _ = run("exit 0", icmp_blocked=True)
expect(code == 0 and any(c.startswith("cmd:") for c in calls),
       f"ICMP-blocked ping prevented run: {code} {out} {err}")

# DNS wait: fake adb that resolves on the third try waits and then runs the command.
code, out, err, calls, logcat_text = run(
    "exit 0", f"{START}\n{APP_LINE}\n",
    resolve_after=2, wait_s="5", settle_s="0.04", poll_s="0.01",
)
expect(code == 0, f"resolve on third try failed: {code} {out} {err}")
expect("missed checks: 2" in err and "the phone's network is up:" in err,
       f"resolve on third try wait log missing: {err!r}")
expect(calls.count("shell ping -c 1 -W 2 tiles.openfreemap.org") >= 3
       and calls.count("shell ping -c 1 -W 2 tiles.versatiles.org") >= 3,
       f"resolve on third try did not retry enough: {calls}")
expect(any(c.startswith("cmd:") for c in calls) and logcat_text is not None,
       f"resolve on third try did not run command and save logcat: {calls}")

# DNS wait: a drop resets the settle timer and still runs once stable again.
code, out, err, calls, _ = run(
    "exit 0", drop_on=2, wait_s="5", settle_s="0.04", poll_s="0.01",
)
expect(code == 0 and "missed checks: 1" in err and any(c.startswith("cmd:") for c in calls),
       f"drop then settle failed: {code} {out} {err}")

# DNS wait: fake adb that never resolves fails naming the missing network and does not run the command.
code, out, err, calls, logcat_text = run(
    "exit 0", f"{START}\n", dns_never=True,
    wifi_status="Wifi is enabled\nWifi is not connected\n",
    wait_s="0.05", settle_s="0", poll_s="0.01",
)
expect(code == 1, f"never-resolves exited {code}, expected 1")
expect(not any(c.startswith("cmd:") for c in calls), f"never-resolves still ran command: {calls}")
expect("::error::tiles.openfreemap.org, tiles.versatiles.org do not resolve on the phone after 0.05 s" in out
       and "Wi-Fi: Wifi is enabled; Wifi is not connected" in out
       and "no network, cannot reach the map tile hosts" in out,
       f"never-resolves error message wrong: {out!r}")
expect(logcat_text is not None and START in logcat_text, "never-resolves did not save logcat.txt")

# DNS wait: no attached device (`get-state` exits 1 while `logcat -d` would block) exits quickly without hanging.
code, out, _, calls, logcat_text = run(
    "exit 0", f"{START}\n", dns_never=True, adb_no_device=True,
    wait_s="0.05", settle_s="0", poll_s="0.01",
)
expect(code == 1 and not any(c.startswith("cmd:") for c in calls)
       and "get-state" in calls and "logcat -d" not in calls and logcat_text is None,
       f"no-device DNS failure wrong: code={code} calls={calls} logcat={logcat_text!r}")

# DNS wait: one host failing names only that host.
code, out, _, calls, _ = run(
    "exit 0", dns_fail_host="tiles.versatiles.org",
    wait_s="0.05", settle_s="0", poll_s="0.01",
)
expect(code == 1 and not any(c.startswith("cmd:") for c in calls)
       and "::error::tiles.versatiles.org does not resolve on the phone after 0.05 s" in out,
       f"single missing host error wrong: {code} {out!r}")

# DNS wait: a host that resolves initially then drops until the deadline reports it did not stay up.
code, out, _, calls, _ = run(
    "exit 0", drop_after=1,
    wait_s="0.04", settle_s="0.1", poll_s="0.01",
)
expect(code == 1 and not any(c.startswith("cmd:") for c in calls)
       and "the phone's network did not stay up for 0.1 s in 0.04 s" in out
       and "no network, cannot reach the map tile hosts" in out,
       f"drop-after error wrong: {code} {out!r}")

# DNS wait: total adb failure fails the DNS wait cleanly without running the command.
code, out, _, calls, _ = run("exit 0", adb_fail=True, wait_s="0.05", settle_s="0", poll_s="0.01")
expect(code == 1 and not any(c.startswith("cmd:") for c in calls)
       and "cmd wifi status failed" in out
       and "no network, cannot reach the map tile hosts" in out,
       f"adb failure during DNS wait wrong: {code} {out!r}")

# DNS wait: invalid timing override fails cleanly without running the command.
for bad in ("-1", "nan", "abc"):
    code, out, _, calls, _ = run("exit 0", poll_s=bad)
    expect(code == 1 and not any(c.startswith("cmd:") for c in calls)
           and "BENCHMARK_DNS_POLL_S must be a non-negative finite number" in out,
           f"invalid poll_s={bad!r} wrong: {code} {out!r}")

# Live execution of frame-timing.sh against fake adb/curl/gradlew.
code, out, err, calls, has_data, has_log = run_frame_timing(gradle_exit=0, logcat=f"{START}\n{APP_LINE}\n")
expect(code == 0 and has_data and has_log, f"frame-timing.sh passing run: {code} data={has_data} log={has_log} {out} {err}")
gradlew_idx = next((i for i, c in enumerate(calls) if c.startswith("gradlew ")), -1)
ft_idx = next((i for i, c in enumerate(calls) if c.startswith("frame_timing.py ")), -1)
expect("shell settings put global hide_error_dialogs 1" in calls
       and gradlew_idx >= 0 and ft_idx >= 0
       and calls.index("shell settings put global hide_error_dialogs 1") < gradlew_idx < calls.index("logcat -d") < ft_idx,
       f"frame-timing.sh call order wrong: {calls}")
expect(gradlew_idx >= 0 and "--offline" in calls[gradlew_idx]
       and "-Pandroid.testInstrumentationRunnerArguments.class=to.pubky.maps.baselineprofile.FrameTimingBenchmark" in calls[gradlew_idx],
       f"frame-timing.sh local all gradlew args wrong: {calls}")

for part, want_class_part, want_expect in (
    ("baselined", "FrameTimingBenchmark#mapPan", "--expect mapPan,notices,placeSheet,routePlan,searchOpen,settingsLists"),
    ("reported", "FrameTimingBenchmark#layersPanel", "--expect layersPanel,satellitePanLucerne,streetView,streetViewDrag"),
):
    code, out, err, calls, has_data, _ = run_frame_timing(gradle_exit=0, logcat=f"{START}\n{APP_LINE}\n", extra_args=("--part", part))
    gw = next((c for c in calls if c.startswith("gradlew ")), "")
    ft = next((c for c in calls if c.startswith("frame_timing.py ")), "")
    expect(code == 0 and has_data and "--offline" in gw and want_class_part in gw and want_expect in ft,
           f"frame-timing.sh --part {part} wrong: code={code} gw={gw!r} ft={ft!r}")

code, _, _, _, _, _ = run_frame_timing(extra_args=("--part", "bogus"))
expect(code == 2, f"frame-timing.sh invalid --part exited {code}, expected 2")

code, out, err, calls, has_data, _ = run_frame_timing(gradle_exit=1, logcat=f"{START}\n{APP_LINE}\n")
expect(code == 1 and has_data and not any(c.startswith("frame_timing.py") for c in calls)
       and "::error::the frame timing benchmark failed" in out and "::group::The app's last log lines" in out,
       f"frame-timing.sh failing gradle run: {code} {calls} {out!r}")

code, out, err, calls, has_data, has_logcat = run_frame_timing(
    gradle_exit=1, logcat=f"{START}\n{APP_LINE}\n", adb_no_device=True
)
expect(code == 1 and has_data and has_logcat and "get-state" in calls and "logcat -d" not in calls
       and "::error::the frame timing benchmark failed" in out,
       f"frame-timing.sh no-device failing gradle run: {code} {calls} {out!r}")

code, out, err, calls, has_data, _ = run_frame_timing(gradle_exit=0, logcat=f"{START}\n{APP_LINE}\n{OWN_ANR}\n")
expect(code == 1 and has_data and not any(c.startswith("frame_timing.py") for c in calls)
       and f"::error::Pubky Maps had stopped responding (ANR) and Android closed it: {OWN_ANR}" in out
       and "::group::The app's last log lines" in out,
       f"frame-timing.sh own ANR with exit 0: {code} {calls} {out!r}")

# StartSteps / StartupBenchmark never run logcat -c between iterations (outside comments).
for kt_path in (START_STEPS, STARTUP_BENCHMARK):
    code_only = re.sub(r"/\*.*?\*/|//[^\n]*", "", kt_path.read_text(), flags=re.S)
    expect("logcat -c" not in code_only, f"{kt_path.name} still runs logcat -c between iterations")

# Wiring of baseline-profile.yml: on.push.paths, benchmark-run.sh step, and /tmp/baseline-profile/ upload.
bp = BASELINE_PROFILE.read_text()
paths_match = re.search(r"(?ms)^  push:\n    branches:.*\n    paths:\n((?:      - .*\n)+)", bp)
paths_block = paths_match.group(1) if paths_match else ""
for watched in ("scripts/ci/anr-lib.sh", "scripts/ci/app_log.py", "scripts/ci/benchmark-run.sh",
                "scripts/ci/tile_hosts_wait.py"):
    expect(watched in paths_block, f"baseline-profile.yml on.push.paths missing {watched}")
expect(re.search(r"(?m)^\s*script:\s+bash scripts/ci/benchmark-run\.sh /tmp/baseline-profile\b.*\$\{\{\s*matrix\.run\s*\}\}\s*$", bp),
       "baseline-profile.yml does not run matrix.run through scripts/ci/benchmark-run.sh")
reports_match = re.search(r"(?ms)name:\s+\$\{\{\s*matrix\.job\s*\}\}-reports\n\s+path:\s+\|\n((?:\s+\S.*\n)+)", bp)
expect(reports_match is not None and "/tmp/baseline-profile/" in reports_match.group(1),
       "baseline-profile.yml reports upload-artifact missing /tmp/baseline-profile/")

if failures:
    for f in failures:
        print(f"FAIL: {f}")
    sys.exit(1)
print("benchmark-run-check: ok")
