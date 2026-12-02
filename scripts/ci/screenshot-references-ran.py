#!/usr/bin/env python3
"""Fails when a Gradle log of a screenshot run lacks the lines of screenshot_references.py: the pruning of
Roborazzi's copy (finalizeTestRoborazziDirectDebug) and the reference check (checkScreenshotReferences).
Both are wired to Roborazzi's task names in androidApp/build.gradle.kts, so a Roborazzi upgrade that
renames a task would otherwise turn them off without failing. CI: android.yml, build job, after
`check verifyRoborazziDirectDebug`; checked by screenshot-references-check.py.

Usage: screenshot-references-ran.py <gradle log>
"""
import re
import sys
from pathlib import Path

LINES = {
    "the pruning of Roborazzi's copy (finalizeTestRoborazziDirectDebug)":
        re.compile(r"^screenshot references: Roborazzi's copy .* pruned, \d+ dropped$", re.M),
    "the reference check (checkScreenshotReferences)":
        re.compile(r"^screenshot references: \d+ captured, none left over in ", re.M),
}


def missing(log):
    """What of LINES the log does not show."""
    return [what for what, line in LINES.items() if not line.search(log)]


def main(path):
    try:
        log = Path(path).read_text(encoding="utf-8", errors="replace")
    except OSError as error:
        print(f"::error::screenshot-references-ran: {error}")
        return 1
    absent = missing(log)
    for what in absent:
        print(f"::error::screenshot-references-ran: {what} did not run; did a Roborazzi task get renamed?")
    return 1 if absent else 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
