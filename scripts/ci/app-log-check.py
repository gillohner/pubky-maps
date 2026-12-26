#!/usr/bin/env python3
"""Checks scripts/ci/app_log.py on logcat lines as the API 35 emulator writes them: only the app's
latest process counts, StrictMode's reports are left out, the last lines are kept, the system's lines
naming the app (ActivityManager, ActivityTaskManager) or an ANR (with its reason) come after them, and a log without the app says so. report()
prints them in a group of the job log and keeps them, and a log it cannot read does not stop it. Also checks that emulator-lib.sh's fail() prints them into the job log (emulator-check.py and
update-probe-check.py check the Python tests).
CI: android.yml, build job.

Usage: app-log-check.py
"""
import contextlib
import importlib.util
import io
import sys
import tempfile
from pathlib import Path

here = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("app_log", here / "app_log.py")
app_log = importlib.util.module_from_spec(spec)
spec.loader.exec_module(app_log)
failures = []
pkg = "to.pubky.maps"


def expect(cond, what):
    if not cond:
        failures.append(what)


def line(pid, tag, text, priority="I"):
    return f"12-02 16:55:28.939  {pid:>4}  {pid:>4} {priority} {tag}: {text}"


start_1 = line(550, "ActivityManager", f"Start proc 3271:{pkg}/u0a209 for next-top-activity {{{pkg}/{pkg}.android.MainActivity}}")
start_2 = line(550, "ActivityManager", f"Start proc 5881:{pkg}/u0a209 for next-top-activity {{{pkg}/{pkg}.android.MainActivity}}")
displayed = line(550, "ActivityTaskManager", f"Displayed {pkg}/.android.MainActivity for user 0: +5s234ms")
old = line(3271, "maplibre-compose", "Rendered the first map frame with OpenGl")
# An older process's line that names the package (its tag): not a system line either.
old_named = line(3271, pkg, "Late-enabling -Xcheck:jni")
strict = line(5881, "StrictMode", "StrictMode policy violation: android.os.strictmode.DiskReadViolation", "D")
ours = line(5881, "PubkyMapsStrictMode", "at to.pubky.maps.Something", "D")
mbgl = line(5881, "maplibre-compose", "[HttpRequest] Request failed due to a connection error", "E")
drawn = line(5881, "PubkyMapsMap", "map drawn: its first whole view, reporting it fully drawn")
# Another process's line that only shares digits with the app's pid in its tid or text.
other = "12-02 16:55:29.000  1234  5881 I Other   : pid 5881 here"
launcher = line(1300, "Launcher", "a line about something else")
anr = line(550, "ActivityManager", "ANR in com.google.android.apps.nexuslauncher (com.google.android.apps.nexuslauncher/.NexusLauncherActivity)", "E")
anr_reason = line(550, "ActivityManager", "Reason: Input dispatching timed out (Application does not have a focused window)", "E")
anr_pid = line(550, "ActivityManager", "PID: 1300", "E")
# The window manager's chatter about the app's windows is not one of the system's lines.
window = line(550, "WindowManager", f"finishDrawing of relaunch: Window{{e1cc7a3 u0 {pkg}/{pkg}.android.MainActivity}}")

log = [start_1, old, old_named, displayed, window, start_2, anr, anr_reason, anr_pid, strict, mbgl, ours, other, launcher, drawn]
own, system = app_log.app_lines(log, pkg)
expect(own == [mbgl, drawn], f"the latest process's lines without StrictMode: {own}")
expect(system == [start_1, displayed, start_2, anr, anr_reason], f"the system's lines naming the app, and any ANR with its reason: {system}")
expect(app_log.app_lines([launcher, displayed], pkg) is None, "a log without the app's process")
expect(app_log.app_lines([line(550, "ActivityManager", "Start proc 77:to.pubky.mapsx/u0a1 for x")], pkg) is None,
       "another package that starts with the app's name counted")

many = [start_2] + [line(5881, "maplibre-compose", f"n {i}") for i in range(app_log.APP_LINES + 5)]
own, _ = app_log.app_lines(many, pkg)
expect(len(own) == app_log.APP_LINES and own[-1].endswith(f"n {app_log.APP_LINES + 4}"), "the last lines are kept")


def run(lines):
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as f:
        f.write("\n".join(lines) + "\n")
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code = app_log.main(f.name, pkg)
    Path(f.name).unlink()
    return code, out.getvalue()


code, out = run(log)
expect(code == 0 and out.index(mbgl) < out.index(drawn) < out.index("the system's last") < out.index(displayed),
       f"printed in order: {code} {out}")
expect(strict not in out and ours not in out and old not in out and old_named not in out, f"StrictMode or the old process printed: {out}")
code, out = run([launcher])
expect(code == 0 and out == f"no process of {pkg} in the log\n", f"no app: {code} {out!r}")


def report(logcat, saved):
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        app_log.report(logcat, pkg, saved)
    return out.getvalue()


with tempfile.TemporaryDirectory() as tmp:
    logcat, saved = Path(tmp) / "logcat.txt", Path(tmp) / "app-log.txt"
    logcat.write_text("\n".join(log) + "\n")
    out = report(logcat, saved)
    expect(out.startswith("::group::The app's last log lines\n") and out.endswith("\n::endgroup::\n")
           and out.index(mbgl) < out.index(drawn) < out.index(displayed) and strict not in out,
           f"report prints the app's lines in a group: {out!r}")
    expect(saved.exists() and saved.read_text() == run(log)[1], f"report keeps what it printed: {saved.read_text() if saved.exists() else None!r}")
    saved.unlink()
    out = report(Path(tmp) / "missing.txt", saved)
    expect(out.startswith("::group::") and "could not read" in out and "missing.txt" in out and out.endswith("::endgroup::\n")
           and saved.exists(), f"a log that cannot be read: {out!r}")

# fail() prints it in a group of the job log, after saving the log it reads via read_logcat.
lib = (here / "emulator-lib.sh").read_text()
body = lib[lib.index("fail() {"):lib.index("\n}\n", lib.index("fail() {"))]
read_body = lib[lib.index("read_logcat() {"):lib.index("\n}\n", lib.index("read_logcat() {"))]
expect('adb get-state' in read_body and 'timeout 30 adb logcat -d' in read_body,
       "read_logcat() no longer checks adb get-state with a timeout")
expect('read_logcat > "$out/logcat.txt"' in body, "fail() no longer saves the log via read_logcat")
expect(body.index("logcat.txt") < body.index("app_log.py") < body.index("exit 1"), "fail() prints the app's lines after saving the log")
expect("::group::" in body and "::endgroup::" in body, "fail() prints the app's lines outside a group")

if failures:
    for failure in failures:
        print(f"::error::app-log-check: {failure}")
    sys.exit(1)
print("app-log-check: ok")
