#!/usr/bin/env python3
"""Checks scripts/ci/benchmark-run.sh, scripts/ci/anr-lib.sh, scripts/ci/frame-timing.sh,
StartSteps.kt / StartupBenchmark.kt, and .github/workflows/baseline-profile.yml: benchmark and
Baseline Profile runs hide other apps' "isn't responding" dialogs (hide_error_dialogs 1) before
starting the app, do not clear logcat between iterations, save logcat.txt, fail on an ANR of
to.pubky.maps (also when the command exited 0), and print the app's last log lines (app_log.py)
on any failure or own ANR.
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
case "$*" in
    "shell settings get global hide_error_dialogs") echo "1" ;;
    "logcat -d") cat "$state/logcat" ;;
esac
exit 0
"""


def run(command_script, logcat="", extra_args=(), adb_fail=False):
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
        if adb_fail:
            (state / "adb_fail").write_text("1")
        out = tmp / "out"
        env = {**os.environ, "PATH": f"{tmp / 'bin'}:{os.environ['PATH']}", "FAKE_ADB_STATE": str(state)}
        done = subprocess.run(
            ["bash", str(BENCHMARK_RUN), str(out), "benchmark failed", str(cmd), *extra_args],
            capture_output=True, text=True, env=env, timeout=30,
        )
        calls = (state / "calls").read_text().splitlines()
        logcat_text = (out / "logcat.txt").read_text() if (out / "logcat.txt").exists() else None
        return done.returncode, done.stdout, done.stderr, calls, logcat_text


def run_frame_timing(gradle_exit=0, logcat="", write_result=True):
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
            '        */frame_timing.py) echo "frame_timing.py" >> "$state/calls"; exit 0 ;;\n'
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
            'echo "gradlew" >> "$FAKE_ADB_STATE/calls"\n'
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
        out = tmp / "out"
        env = {**os.environ, "PATH": f"{fake_bin}:{os.environ['PATH']}", "FAKE_ADB_STATE": str(state)}
        done = subprocess.run(
            ["bash", str(ci_dir / "frame-timing.sh"), str(out)],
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
for step in ("shell settings put global hide_error_dialogs 1", "logcat -G 16M", "logcat -c"):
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

# Failing adb calls do not crash a passing or failing run.
code, out, err, _, _ = run("exit 0", adb_fail=True)
expect(code == 0, f"adb failure broke passing run: {code} {out} {err}")
code, out, err, _, _ = run("exit 3", adb_fail=True)
expect(code == 3 and "::error::benchmark failed" in out and "::group::The app's last log lines" in out,
       f"adb failure broke error reporting: {code} {out!r}")

# Live execution of frame-timing.sh against fake adb/curl/gradlew.
code, out, err, calls, has_data, has_log = run_frame_timing(gradle_exit=0, logcat=f"{START}\n{APP_LINE}\n")
expect(code == 0 and has_data and has_log, f"frame-timing.sh passing run: {code} data={has_data} log={has_log} {out} {err}")
expect("shell settings put global hide_error_dialogs 1" in calls
       and calls.index("shell settings put global hide_error_dialogs 1") < calls.index("gradlew") < calls.index("logcat -d")
       and "frame_timing.py" in calls,
       f"frame-timing.sh call order wrong: {calls}")

code, out, err, calls, has_data, _ = run_frame_timing(gradle_exit=1, logcat=f"{START}\n{APP_LINE}\n")
expect(code == 1 and has_data and "frame_timing.py" not in calls
       and "::error::the frame timing benchmark failed" in out and "::group::The app's last log lines" in out,
       f"frame-timing.sh failing gradle run: {code} {calls} {out!r}")

code, out, err, calls, has_data, _ = run_frame_timing(gradle_exit=0, logcat=f"{START}\n{APP_LINE}\n{OWN_ANR}\n")
expect(code == 1 and has_data and "frame_timing.py" not in calls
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
for watched in ("scripts/ci/anr-lib.sh", "scripts/ci/app_log.py", "scripts/ci/benchmark-run.sh"):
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
