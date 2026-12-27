#!/usr/bin/env python3
"""Checks scripts/ci/benchmark-run.sh, scripts/ci/anr-lib.sh, scripts/ci/frame-timing.sh,
StartSteps.kt / StartupBenchmark.kt, and .github/workflows/baseline-profile.yml: benchmark and
Baseline Profile runs wait for the default map tile hosts to resolve on the phone before starting
(failing with the missing network and Wi-Fi state when they do not, or writing network=missing and
exiting 0 without running the command when --boot-again-without-network and $GITHUB_OUTPUT are set
so baseline-profile.yml runs once more on a new boot), hide other apps' "isn't responding" dialogs
(hide_error_dialogs 1) before starting the app, do not clear logcat between iterations, save
logcat.txt, fail on an ANR of to.pubky.maps (also when the command exited 0), and print the app's
last log lines (app_log.py) on any failure or own ANR.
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
        boot_again=False, github_output=None,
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
        output_file = None
        if github_output is not None:
            output_file = tmp / "github_output.txt"
            output_file.write_text(github_output)
            env["GITHUB_OUTPUT"] = str(output_file)
        else:
            env.pop("GITHUB_OUTPUT", None)
        args = ["bash", str(BENCHMARK_RUN)]
        if boot_again:
            args.append("--boot-again-without-network")
        args.extend([str(out), "benchmark failed", str(cmd), *extra_args])
        done = subprocess.run(args, capture_output=True, text=True, env=env, timeout=30)
        calls = (state / "calls").read_text().splitlines()
        logcat_text = (out / "logcat.txt").read_text() if (out / "logcat.txt").exists() else None
        output_text = output_file.read_text() if output_file is not None and output_file.exists() else None
        if boot_again or github_output is not None:
            return done.returncode, done.stdout, done.stderr, calls, logcat_text, output_text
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

# Missing command arguments or unknown options before <out dir> fail cleanly.
missing = subprocess.run(["bash", str(BENCHMARK_RUN), "out", "msg"], capture_output=True, text=True, timeout=10)
expect(missing.returncode == 2, f"benchmark-run.sh with 2 args exited {missing.returncode}, expected 2")
bad_opt = subprocess.run(["bash", str(BENCHMARK_RUN), "--unknown", "out", "msg", "cmd"], capture_output=True, text=True, timeout=10)
expect(bad_opt.returncode == 2, f"benchmark-run.sh with --unknown exited {bad_opt.returncode}, expected 2")
missing_with_flag = subprocess.run(["bash", str(BENCHMARK_RUN), "--boot-again-without-network", "out", "msg"], capture_output=True, text=True, timeout=10)
expect(missing_with_flag.returncode == 2, f"benchmark-run.sh with flag + 2 args exited {missing_with_flag.returncode}, expected 2")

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

# DNS wait with --boot-again-without-network and GITHUB_OUTPUT: exits 0, writes network=missing,
# warns naming the missing network and Wi-Fi state, saves logcat.txt, and never runs the command.
code, out, err, calls, logcat_text, output_text = run(
    "exit 0", f"{START}\n", dns_never=True,
    wifi_status="Wifi is enabled\nWifi is not connected\n",
    boot_again=True, github_output="earlier=1\n",
    wait_s="0.05", settle_s="0", poll_s="0.01",
)
expect(code == 0, f"boot-again dns_never exited {code}, expected 0: {out!r} {err!r}")
expect(output_text == "earlier=1\nnetwork=missing\n", f"boot-again GITHUB_OUTPUT wrong: {output_text!r}")
expect(
    "::warning::tiles.openfreemap.org, tiles.versatiles.org do not resolve on the phone after 0.05 s" in out
    and "Wi-Fi: Wifi is enabled; Wifi is not connected" in out
    and "no network, cannot reach the map tile hosts" in out
    and "the run runs once more on a new boot" in out,
    f"boot-again warning wrong: {out!r}",
)
expect(logcat_text is not None and START in logcat_text, "boot-again did not save logcat.txt")
expect(not any(c.startswith("cmd:") or "hide_error_dialogs" in c or c == "logcat -c" for c in calls),
       f"boot-again ran setup/command despite missing DNS: {calls}")

# DNS wait with --boot-again-without-network outside a workflow (no GITHUB_OUTPUT): fails.
code, out, _, calls, logcat_text, _ = run(
    "exit 0", f"{START}\n", dns_never=True,
    boot_again=True, github_output=None,
    wait_s="0.05", settle_s="0", poll_s="0.01",
)
expect(code == 1 and "::error::" in out and not any(c.startswith("cmd:") for c in calls)
       and logcat_text is not None,
       f"boot-again without GITHUB_OUTPUT wrong: code={code} out={out!r} calls={calls}")

# DNS wait with --boot-again-without-network and no attached device: exits 0 quickly without hanging.
code, out, _, calls, logcat_text, output_text = run(
    "exit 0", f"{START}\n", dns_never=True, adb_no_device=True,
    boot_again=True, github_output="",
    wait_s="0.05", settle_s="0", poll_s="0.01",
)
expect(code == 0 and output_text == "network=missing\n" and logcat_text is None
       and "get-state" in calls and "logcat -d" not in calls and not any(c.startswith("cmd:") for c in calls),
       f"boot-again no-device dns_never wrong: code={code} calls={calls} out={out!r}")

# DNS wait with --boot-again-without-network and invalid timing override: fails without writing network=missing.
code, out, _, calls, _, output_text = run(
    "exit 0", boot_again=True, github_output="", poll_s="-1",
)
expect(code == 1 and output_text == "" and not any(c.startswith("cmd:") for c in calls)
       and "BENCHMARK_DNS_POLL_S must be a non-negative finite number" in out,
       f"boot-again invalid poll_s wrong: code={code} output={output_text!r} out={out!r}")

# DNS wait with --boot-again-without-network resolving on third try: waits, leaves GITHUB_OUTPUT empty, runs command.
code, out, err, calls, logcat_text, output_text = run(
    "exit 0", f"{START}\n{APP_LINE}\n", resolve_after=2,
    boot_again=True, github_output="",
    wait_s="5", settle_s="0.04", poll_s="0.01",
)
expect(code == 0 and output_text == "" and "missed checks: 2" in err and "the phone's network is up:" in err
       and any(c.startswith("cmd:") for c in calls) and logcat_text is not None,
       f"boot-again third try wrong: code={code} output={output_text!r} err={err!r} calls={calls}")

# Passing command with own ANR and --boot-again-without-network still fails on first try (no retry on ANR).
code, out, _, calls, _, output_text = run(
    "exit 0", f"{START}\n{APP_LINE}\n{OWN_ANR}\n",
    boot_again=True, github_output="",
)
expect(code == 1 and output_text == ""
       and f"::error::Pubky Maps had stopped responding (ANR) and Android closed it: {OWN_ANR}" in out
       and "::group::The app's last log lines" in out,
       f"boot-again ANR did not fail on first try: code={code} output={output_text!r} out={out!r}")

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

# Wiring of baseline-profile.yml: on.push.paths, two-boot benchmark-run.sh steps, later steps, and script lines.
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
                if len(sub) - len(sub.lstrip(" ")) <= indent:
                    break
                block.append(sub.strip())
            return block
        return [rest] if rest else []
    return []


def check_baseline_profile_wiring(bp_text):
    problems = []
    paths_match = re.search(r"(?ms)^  push:\n    branches:.*\n    paths:\n((?:      - .*\n)+)", bp_text)
    paths_block = paths_match.group(1) if paths_match else ""
    for watched in ("scripts/ci/anr-lib.sh", "scripts/ci/app_log.py", "scripts/ci/benchmark-run.sh",
                    "scripts/ci/tile_hosts_wait.py"):
        if watched not in paths_block:
            problems.append(f"baseline-profile.yml on.push.paths missing {watched}")
    steps_section = bp_text.split("\n    steps:\n", 1)[1] if "\n    steps:\n" in bp_text else ""
    steps = [step for step in steps_section.split("\n      - ") if any(
        "scripts/ci/benchmark-run.sh" in line and not line.lstrip().startswith("#") for line in step.splitlines()
    )]
    if len(steps) != 2:
        problems.append(f"baseline-profile.yml expected 2 benchmark-run.sh steps, found {len(steps)}")
        return problems
    first, again = steps
    if not re.search(r"(?m)^\s*id:\s*benchmark\b", first):
        problems.append("baseline-profile.yml first benchmark-run.sh step missing id: benchmark")
    if "if: ${{ !cancelled() && steps.benchmark.outputs.network == 'missing' }}" not in again:
        problems.append(f"baseline-profile.yml new-boot step missing network=missing condition: {again!r}")
    first_lines = extract_script_lines(first)
    again_lines = extract_script_lines(again)
    want_first = ['bash scripts/ci/benchmark-run.sh --boot-again-without-network /tmp/baseline-profile/run "the ${{ matrix.job }} run failed; see the ${{ matrix.job }}-reports artifact" ${{ matrix.run }}']
    want_again = ['bash scripts/ci/benchmark-run.sh /tmp/baseline-profile/run-new-boot "the ${{ matrix.job }} run failed; see the ${{ matrix.job }}-reports artifact" ${{ matrix.run }}']
    if first_lines != want_first:
        problems.append(f"baseline-profile.yml first benchmark-run.sh script wrong: {first_lines!r}")
    if again_lines != want_again:
        problems.append(f"baseline-profile.yml new-boot benchmark-run.sh script wrong: {again_lines!r}")
    if not re.search(r"(?ms)name:\s+startup times\n\s+id:\s+startup\n\s+if:\s+matrix\.job == 'measure'\s*\n", bp_text):
        problems.append("baseline-profile.yml startup times step missing id: startup / if: matrix.job == 'measure'")
    if "if: ${{ !cancelled() && steps.startup.outcome != 'skipped' && matrix.job == 'measure' }}" not in bp_text:
        problems.append("baseline-profile.yml startup-benchmark upload-artifact if: condition wrong")
    if not re.search(r"(?ms)if:\s+matrix\.job == 'generate'\n\s+uses:\s+actions/upload-artifact@", bp_text):
        problems.append("baseline-profile.yml baseline-profile upload-artifact if: condition wrong")
    reports_match = re.search(r"(?ms)if:\s+failure\(\) \|\| matrix\.job == 'measure'\n\s+uses:\s+actions/upload-artifact@.*\n\s+with:\n\s+name:\s+\$\{\{\s*matrix\.job\s*\}\}-reports\n\s+path:\s+\|\n((?:\s+\S.*\n)+)", bp_text)
    if reports_match is None or "/tmp/baseline-profile/" not in reports_match.group(1):
        problems.append("baseline-profile.yml reports upload-artifact missing if/path /tmp/baseline-profile/")
    return problems


def run_bp_script_lines(script_lines, *, dns_never=False, gradlew_exit=0, initial_output=""):
    """Runs baseline-profile.yml `script:` lines in isolated `sh -c` with real benchmark-run.sh and fake adb/gradlew."""
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        fake_bin = tmp / "bin"
        fake_bin.mkdir()
        (fake_bin / "adb").write_text(FAKE_ADB)
        (fake_bin / "adb").chmod(0o755)
        fake_root = tmp / "repo"
        ci_dir = fake_root / "scripts/ci"
        ci_dir.mkdir(parents=True)
        for src in (BENCHMARK_RUN, ANR_LIB, APP_LOG, HERE / "tile_hosts_wait.py"):
            shutil.copy2(src, ci_dir / src.name)
            (ci_dir / src.name).chmod(0o755)
        gradlew = fake_root / "gradlew"
        gradlew.write_text(f'#!/usr/bin/env bash\necho "gradlew $*" >> "$FAKE_ADB_STATE/calls"\nexit {gradlew_exit}\n')
        gradlew.chmod(0o755)
        state = tmp / "state"
        state.mkdir()
        (state / "calls").write_text("")
        (state / "logcat").write_text(f"{START}\n{APP_LINE}\n")
        if dns_never:
            (state / "dns_never").write_text("1")
        out_file = tmp / "github_output.txt"
        out_file.write_text(initial_output)
        bp_dir = tmp / "bp"
        env = {
            **os.environ,
            "PATH": f"{fake_bin}:{os.environ['PATH']}",
            "FAKE_ADB_STATE": str(state),
            "GITHUB_OUTPUT": str(out_file),
            "BENCHMARK_DNS_WAIT_S": "0.05",
            "BENCHMARK_DNS_SETTLE_S": "0",
            "BENCHMARK_DNS_POLL_S": "0.01",
        }
        rc = 0
        for line in script_lines:
            isolated = line.replace("/tmp/baseline-profile", str(bp_dir))
            done = subprocess.run(["sh", "-c", isolated], cwd=fake_root, env=env, capture_output=True, text=True, timeout=20)
            if done.returncode != 0:
                rc = done.returncode
                break
        calls = (state / "calls").read_text().splitlines()
        return rc, calls, out_file.read_text(), (bp_dir / "run/logcat.txt").exists(), (bp_dir / "run-new-boot/logcat.txt").exists()


bp = BASELINE_PROFILE.read_text()
bp_problems = check_baseline_profile_wiring(bp)
failures.extend(bp_problems)
if not bp_problems:
    bp_steps_section = bp.split("\n    steps:\n", 1)[1]
    bp_steps = [step for step in bp_steps_section.split("\n      - ") if any(
        "scripts/ci/benchmark-run.sh" in line and not line.lstrip().startswith("#") for line in step.splitlines()
    )]
    bp_first_tmpl, bp_again_tmpl = [extract_script_lines(s) for s in bp_steps]
    matrix_runs = re.findall(r"- job:\s*(\w+)\n\s+build:[^\n]+\n\s+run:\s*(?:>-\n\s+)?(.+(?:\n\s+-.+)*)", bp)
    expect(len(matrix_runs) == 2, f"baseline-profile.yml matrix jobs unexpected: {matrix_runs}")
    for job_name, run_cmd in matrix_runs:
        flat_run = " ".join(run_cmd.split())
        sub = lambda lines: [
            line.replace("${{ matrix.job }}", job_name).replace("${{ matrix.run }}", flat_run) for line in lines
        ]
        first_lines = sub(bp_first_tmpl)
        again_lines = sub(bp_again_tmpl)

        rc, calls, out_text, has_run_log, has_new_log = run_bp_script_lines(first_lines, dns_never=True)
        expect(rc == 0 and out_text == "network=missing\n" and has_run_log and not has_new_log
               and not any(c.startswith("gradlew ") for c in calls),
               f"baseline-profile {job_name} network=missing YAML run wrong: rc={rc} out={out_text!r} calls={calls}")

        rc, calls, out_text, has_run_log, has_new_log = run_bp_script_lines(
            again_lines, dns_never=False, initial_output="network=missing\n",
        )
        expect(rc == 0 and not has_run_log and has_new_log
               and any(c.startswith("gradlew ") for c in calls),
               f"baseline-profile {job_name} new-boot YAML run wrong: rc={rc} calls={calls}")

        rc, calls, out_text, _, has_new_log = run_bp_script_lines(again_lines, dns_never=True)
        expect(rc == 1 and has_new_log and not any(c.startswith("gradlew ") for c in calls),
               f"baseline-profile {job_name} new-boot dns_never wrong: rc={rc} calls={calls}")

        rc, calls, out_text, has_run_log, _ = run_bp_script_lines(first_lines, dns_never=False, gradlew_exit=1)
        expect(rc == 1 and out_text == "" and has_run_log and any(c.startswith("gradlew ") for c in calls),
               f"baseline-profile {job_name} failing gradlew wrong: rc={rc} out={out_text!r} calls={calls}")

expect(any("expected 2 benchmark-run.sh steps" in p for p in check_baseline_profile_wiring(
    bp.replace("      - name: ${{ matrix.job }} on the emulator, on a new boot\n", "", 1)
      .replace('        script: bash scripts/ci/benchmark-run.sh /tmp/baseline-profile/run-new-boot "the ${{ matrix.job }} run failed; see the ${{ matrix.job }}-reports artifact" ${{ matrix.run }}\n', "", 1))),
    "baseline-profile wiring check passed missing new-boot step")
expect(any("missing id: benchmark" in p for p in check_baseline_profile_wiring(bp.replace("        id: benchmark\n", "", 1))),
       "baseline-profile wiring check passed missing id: benchmark")
expect(any("missing network=missing condition" in p for p in check_baseline_profile_wiring(
    bp.replace("        if: ${{ !cancelled() && steps.benchmark.outputs.network == 'missing' }}\n", "", 1))),
    "baseline-profile wiring check passed missing network=missing condition")
expect(any("first benchmark-run.sh script wrong" in p for p in check_baseline_profile_wiring(
    bp.replace("--boot-again-without-network /tmp/baseline-profile/run", "/tmp/baseline-profile/run", 1))),
    "baseline-profile wiring check passed missing --boot-again-without-network")
expect(any("new-boot benchmark-run.sh script wrong" in p for p in check_baseline_profile_wiring(
    bp.replace("/tmp/baseline-profile/run-new-boot", "/tmp/baseline-profile/run-new-boot --boot-again-without-network", 1))),
    "baseline-profile wiring check passed --boot-again-without-network on new boot")
expect(any("reports upload-artifact missing" in p for p in check_baseline_profile_wiring(
    bp.replace("            /tmp/baseline-profile/\n", "            /tmp/other/\n", 1))),
    "baseline-profile wiring check passed wrong reports path")

if failures:
    for f in failures:
        print(f"FAIL: {f}")
    sys.exit(1)
print("benchmark-run-check: ok")
