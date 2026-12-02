#!/usr/bin/env python3
"""Checks scripts/ci/start_time.py on logcat lines as Android 15 writes them: the last start counts,
its map must come after its own window, a start without a map (or no start yet) waits, and the budget fails a slow map;
the "map drawn" line of the app's latest process tells a missing "Fully drawn" from a map that did not draw.
CI: android.yml, build job.

Usage: start-time-check.py
"""
import contextlib
import importlib.util
import io
import sys
import tempfile
from pathlib import Path

spec = importlib.util.spec_from_file_location("start_time", Path(__file__).with_name("start_time.py"))
start_time = importlib.util.module_from_spec(spec)
spec.loader.exec_module(start_time)
failures = []
pkg = "to.pubky.maps"


def expect(cond, what):
    if not cond:
        failures.append(what)


for text, ms in (("850ms", 850), ("3s558ms", 3558), ("1m2s3ms", 62003), ("2s", 2000), ("1h0m0s1ms", 3600001)):
    expect(start_time.millis(text) == ms, f"millis({text}) = {start_time.millis(text)}, not {ms}")
for text in ("", "fast", "3s558"):
    try:
        start_time.millis(text)
        failures.append(f"millis({text!r}) did not refuse")
    except ValueError:
        pass

displayed = "11-26 06:42:28.530  1234  1260 I ActivityTaskManager: Displayed {}/.android.MainActivity for user 0: +{}"
drawn = "11-26 06:42:31.120  1234  1260 I ActivityTaskManager: Fully drawn {}/.android.MainActivity: +{}"
first = [displayed.format(pkg, "3s558ms"), "I MapLibre: noise", drawn.format(pkg, "8s120ms")]
restart = [displayed.format(pkg, "2s226ms"), drawn.format(pkg, "4s5ms")]

expect(start_time.last_start(first, pkg) == (3558, 8120), f"first start: {start_time.last_start(first, pkg)}")
expect(start_time.last_start(first + restart, pkg) == (2226, 4005), "the restart is the last start")
# The restart has drawn its window but not its map yet: the first start's map does not count.
expect(start_time.last_start(first + restart[:1], pkg) == (2226, None), "a start without its map yet")
# Another app's start, and a map report before any window of ours, are not ours.
other = [displayed.format("com.android.settings", "500ms"), drawn.format("com.android.settings", "600ms")]
expect(start_time.last_start(first + other, pkg) == (3558, 8120), "another app's lines counted")
expect(start_time.last_start(restart[1:], pkg) is None, "a map report without a start counted")
# The app's line as it reports its map (MainActivity's reportMapDrawn), as logcat writes it, and
# ActivityManager's line as it starts the app's process (pid 4321) for the first start.
app_drawn = "11-26 06:42:31.110  4321  4321 I PubkyMapsMap: map drawn: its first whole view, reporting it fully drawn"
proc_1 = "11-26 06:42:25.000  1234  1250 I ActivityManager: Start proc 4321:to.pubky.maps/u0a209 for next-top-activity"
unreported = start_time.app_map_unreported
expect(not unreported([proc_1] + first, pkg), "no app line")
expect(not unreported([proc_1, first[0], app_drawn, first[2]], pkg), "the app's line with Android's after it")
expect(unreported([proc_1, first[0], app_drawn], pkg), "the app's line without Android's")
expect(unreported([proc_1, app_drawn], pkg), "the app's line with no Displayed line")
# A line of no process the log shows starting cannot be tied to a start.
expect(not unreported(first[:1] + [app_drawn], pkg), "an app line without its process start counted")
# Only the app's own line: another tag, another priority, or the words elsewhere in a line are not it.
for line in (app_drawn.replace("PubkyMapsMap", "PubkyMapsMapX"), app_drawn.replace(" I ", " D "),
             app_drawn.replace("PubkyMapsMap: map", "Other: PubkyMapsMap: map"),
             proc_1.replace("Start proc", "quoting " + app_drawn[:18] + " 4321  4321 I PubkyMapsMap: map drawn; Start")):
    expect(not unreported([proc_1, line], pkg), f"not the app's line counted: {line}")
# Another app's "Fully drawn" does not report ours.
expect(unreported([proc_1, app_drawn, other[1]], pkg), "another app's Fully drawn counted")
# The smoke test goes back from Settings to the map before the timed restart: the first process makes
# its map again and logs its line again (Android ignores that report). The restart in a new process
# (pid 5678) has not drawn yet: the old process's line is not the restart's, before or after the
# restart's process start (logcat merges its buffers, and a dying process may still write).
proc_2 = "11-26 06:43:25.000  1234  1250 I ActivityManager: Start proc 5678:to.pubky.maps/u0a209 for next-top-activity"
again = app_drawn.replace("06:42:31.110", "06:43:00.000")
app_drawn_2 = app_drawn.replace("4321  4321", "5678  5678")
before_restart = [proc_1, first[0], app_drawn, first[2], again]
expect(not unreported(before_restart + [proc_2] + restart[:1], pkg), "the old process's back-from-Settings line counted for the restart")
expect(not unreported(before_restart + [proc_2], pkg), "a new process before its start")
expect(not unreported(before_restart[:-1] + [proc_2, again] + restart[:1], pkg), "the old process's line after the new one started counted")
# The restart's own line, before its Displayed line and after it.
expect(unreported(before_restart + [proc_2, app_drawn_2] + restart[:1], pkg), "the restart's line before its window")
expect(unreported(before_restart + [proc_2, restart[0], app_drawn_2], pkg), "the restart's line without Android's")
expect(not unreported(before_restart + [proc_2, restart[0], app_drawn_2, restart[1]], pkg), "the restart's line with its map")
# Another package's process does not change whose lines count.
expect(unreported([proc_1, app_drawn, proc_1.replace("to.pubky.maps", "com.android.settings")], pkg),
       "another package's process counted")

def run(lines, budget):
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as log:
        log.write("\n".join(lines) + "\n")
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code = start_time.main(log.name, pkg, "first", budget)
    Path(log.name).unlink()
    return code, out.getvalue()


code, out = run(first, 10000)
expect(code == 0 and out.startswith("::notice::") and "8120 ms" in out and "3558 ms" in out, f"within budget: {code} {out}")
code, out = run(first, 8000)
expect(code == 1 and out.startswith("::error::"), f"over budget: {code} {out}")
code, out = run(first + restart[:1], 10000)
expect(code == 3 and out == "", f"map not drawn yet: {code} {out!r}")
# The app reported its map, Android has not written its line (yet): wait, and say so if it never comes.
code, out = run(before_restart + [proc_2] + restart[:1] + [app_drawn_2], 10000)
expect(code == 4 and out == "", f"the app's map without Android's line: {code} {out!r}")
code, out = run([proc_1, app_drawn], 10000)
expect(code == 4 and out == "", f"the app's map with no Displayed line: {code} {out!r}")
# The restart's map never drew after the map was made again before it: no line of the app counts.
code, out = run(before_restart + [proc_2] + restart[:1], 10000)
expect(code == 3 and out == "", f"the back-from-Settings line read as the restart's: {code} {out!r}")
code, out = run([proc_1, first[0], app_drawn, first[2]], 10000)
expect(code == 0 and "8120 ms" in out, f"Android's line after the app's: {code} {out}")
# A log read that failed or came too early: ask again.
code, out = run(["I MapLibre: noise"], 10000)
expect(code == 3 and out == "", f"no start: {code} {out!r}")

if failures:
    for failure in failures:
        print(f"::error::start-time-check: {failure}")
    sys.exit(1)
print("start-time-check: ok")
