#!/usr/bin/env python3
"""The app's last lines in an emulator test's log, for the job log of a failed check: a re-run of the
job deletes the failed attempt's artifacts (its logcat.txt with them), the job log stays. Prints the
last lines of the app's latest process (as Android started it: ActivityManager's "Start proc <pid>:
<package>/"), without StrictMode's reports (strict_mode.py checks those, and they are most of the
app's lines), then ActivityManager's and ActivityTaskManager's last lines that name the package (its
starts, "Displayed", "Fully drawn", a kill, a death) or an ANR of any app (another app's "isn't
responding" dialog over the app takes taps meant for it), with its reason. Prints a line saying so when the log
holds no process of the app.
CI: emulator-lib.sh fail(), emulator.py (the sign-in probe and the Synonym-blocked test) and
update-probe.py through report(); checked by app-log-check.py.

Usage: app_log.py <logcat.txt> <package>
"""
import contextlib
import io
import re
import sys
from pathlib import Path

APP_LINES = 60
SYSTEM_LINES = 15
# logcat's threadtime form: date, time, pid, tid, priority, tag.
LINE = re.compile(r"^\S+ \S+\s+(\d+)\s+\d+ [VDIWEF] (.*?)\s*: ")
STRICT_MODE_TAGS = {"StrictMode", "PubkyMapsStrictMode"}
SYSTEM_TAGS = {"ActivityManager", "ActivityTaskManager"}
# The line after an "ANR in" line that says why ("Reason: Input dispatching timed out ...").
ANR_REASON = re.compile(r": Reason: ")


def app_lines(lines, package):
    """(the app's last lines, the system's last lines naming package), or None when no process of the
    app started in the log. A line of an older process of the app is neither."""
    start = re.compile(rf"Start proc (\d+):{re.escape(package)}/")
    pids = [m.group(1) for m in map(start.search, lines) if m]
    if not pids:
        return None
    own, system = [], []
    for text in lines:
        m = LINE.match(text)
        if m and m.group(1) == pids[-1]:
            if m.group(2) not in STRICT_MODE_TAGS:
                own.append(text)
        elif m and m.group(2) in SYSTEM_TAGS and (package in text or "ANR in " in text or ANR_REASON.search(text)):
            system.append(text)
    return own[-APP_LINES:], system[-SYSTEM_LINES:]


def main(path, package):
    with open(path, errors="replace") as log:
        lines = [line.rstrip("\n") for line in log]
    found = app_lines(lines, package)
    if found is None:
        print(f"no process of {package} in the log")
        return 0
    own, system = found
    print(f"the last {len(own)} lines of {package}'s latest process (no StrictMode):")
    for text in own:
        print(text)
    print(f"the system's last {len(system)} lines about {package}'s starts and any app's ANR:")
    for text in system:
        print(text)
    return 0


def report(logcat, package, saved):
    """Prints main()'s lines for `logcat` into the job log, in the group "The app's last log lines",
    and keeps them as the file `saved`. A log that cannot be read says so in the group: it never hides
    the failure being reported."""
    text = io.StringIO()
    try:
        with contextlib.redirect_stdout(text):
            main(logcat, package)
    except Exception as e:  # noqa: BLE001 (the failure being reported matters more than its log)
        text.write(f"could not read {logcat}: {e}\n")
    Path(saved).write_text(text.getvalue())
    print("::group::The app's last log lines")
    print(text.getvalue(), end="")
    print("::endgroup::", flush=True)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1], sys.argv[2]))
