#!/usr/bin/env python3
"""The start time of the app's last start, from Android's own log lines: "Displayed" (its first
window drawn) and "Fully drawn" (the app's reportFullyDrawn, called once the map has drawn its first
whole view). Prints both as a GitHub notice, or an error when the map took longer than the budget.

Exit 0: within the budget. 1: over the budget. 3: no start in the log, or the last start has not
reported its map yet. 4: as 3, but the app's latest process (ActivityManager's "Start proc" line, so
the log needs those lines too) wrote "PubkyMapsMap: map drawn" (as it calls reportFullyDrawn) with no
"Fully drawn" line after it. Call again later on 3 and 4; the caller fails when the line never
comes, and 4 then says that the app did report its map. Checked by scripts/ci/start-time-check.py.

Usage: start_time.py <logcat file> <package> <name of the start> <budget for the map in ms>
"""
import re
import sys

DURATION = re.compile(r"(?:(\d+)d)?(?:(\d+)h)?(?:(\d+)m(?!s))?(?:(\d+)s)?(?:(\d+)ms)?$")


def millis(text):
    """Android's TimeUtils.formatDuration ("1s234ms", "850ms", "1m2s3ms") in milliseconds."""
    m = DURATION.match(text)
    if not text or not m:
        raise ValueError(f"not a duration: {text}")
    days, hours, minutes, seconds, ms = (int(g or 0) for g in m.groups())
    return (((days * 24 + hours) * 60 + minutes) * 60 + seconds) * 1000 + ms


# The app's own line as its map has drawn (MainActivity), before Android's "Fully drawn", in logcat's
# threadtime form (date, time, pid, tid, priority, tag): its pid ties it to a process of the app.
APP_DRAWN = re.compile(r"^\S+ \S+\s+(\d+)\s+\d+ I PubkyMapsMap: map drawn")


def start_lines(package):
    return re.compile(rf"(Displayed|Fully drawn) {re.escape(package)}/\S+(?: for user \d+)?: \+(\S+)")


def last_start(lines, package):
    """(window ms, map ms or None) of the last start of package's activities, or None."""
    line = start_lines(package)
    start = None
    for text in lines:
        m = line.search(text)
        if not m:
            continue
        if m.group(1) == "Displayed":
            start = (millis(m.group(2)), None)
        elif start is not None and start[1] is None:
            start = (start[0], millis(m.group(2)))
    return start


def app_map_unreported(lines, package):
    """Whether the app's latest process ("Start proc <pid>:<package>/") logged its map drawn with no
    "Fully drawn" line of package after it: the app reported a map that Android did not log. Read on
    its own, as Android may write the start's "Displayed" after the app's line or not at all. A map
    made again in a process (back from another page) logs its line again, which Android ignores, so
    a line of an older process, or of no process the log shows starting, does not count."""
    line = start_lines(package)
    started = re.compile(rf"Start proc (\d+):{re.escape(package)}/")
    pid, unreported = None, False
    for text in lines:
        if m := started.search(text):
            pid, unreported = m.group(1), False
        elif (m := APP_DRAWN.search(text)) and m.group(1) == pid:
            unreported = True
        elif (m := line.search(text)) and m.group(1) == "Fully drawn":
            unreported = False
    return unreported


def main(path, package, name, budget):
    with open(path, errors="replace") as log:
        lines = log.readlines()
    start = last_start(lines, package)
    if start is None or start[1] is None:
        return 4 if app_map_unreported(lines, package) else 3
    window, drawn = start
    said = f"start {name}: window after {window} ms, map drawn after {drawn} ms (budget {budget} ms)"
    if drawn > budget:
        print(f"::error::{said}")
        return 1
    print(f"::notice::{said}")
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 5:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4])))
