#!/usr/bin/env python3
"""The reference screenshots in androidApp/screenshots that no screenshot test captured in the last
verify or record run, as Roborazzi's results summary lists the captures. Such a file is left from a test
that was removed or renamed, or brought back from Roborazzi's copy of the folder
(build/intermediates/roborazzi, put back when the test task does not run), and would be committed again.
Only the file names count: a summary restored from the build cache names another checkout's folder.

Prints each PNG no test captured. Exit 0: every PNG was captured; 1: some were not; 2: the summary is
unreadable or lists no capture, so there was nothing to check against.
Gradle: androidApp's checkScreenshotReferences, after verifyRoborazziDirectDebug,
recordRoborazziDirectDebug and verifyAndRecordRoborazziDirectDebug; checked by
screenshot-references-check.py.

Usage: screenshot_references.py <results-summary.json> <screenshots folder>
"""
import json
import sys
from pathlib import Path, PurePath


def captured_names(summary_path):
    """The file names of every screenshot the summary lists, or None when it is unreadable."""
    try:
        summary = json.loads(Path(summary_path).read_text(encoding="utf-8"))
        return {PurePath(result["golden_file_path"]).name for result in summary["results"]}
    except (OSError, ValueError, KeyError, TypeError) as error:
        print(f"unreadable summary {summary_path}: {error}")
        return None


def main(summary_path, folder):
    captured = captured_names(summary_path)
    if captured is None:
        return 2
    if not captured:
        print(f"the summary {summary_path} lists no screenshot: nothing to check against")
        return 2
    orphans = sorted(p.name for p in Path(folder).glob("*.png") if p.name not in captured)
    for name in orphans:
        print(f"{Path(folder) / name}: no screenshot test captures it; delete it")
    return 1 if orphans else 0


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1], sys.argv[2]))
