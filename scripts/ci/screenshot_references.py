#!/usr/bin/env python3
"""The reference screenshots in androidApp/screenshots that no screenshot test captured in the last
verify or record run, as Roborazzi's results summary lists the captures. Such a file is left from a test
that was removed or renamed, or brought back from Roborazzi's copy of the folder
(build/intermediates/roborazzi, put back when the test task does not run), and would be committed again.
Only the file names count: a summary restored from the build cache names another checkout's folder.

Prints each PNG no test captured, or the number checked when all were. Exit 0: every PNG was captured;
1: some were not; 2: the summary is unreadable or lists no capture, so there was nothing to check against.
Gradle: androidApp's checkScreenshotReferences, after verifyRoborazziDirectDebug,
recordRoborazziDirectDebug and verifyAndRecordRoborazziDirectDebug.

With --prune, the folder is Roborazzi's copy and every PNG no test captured is deleted from it, so the copy
Roborazzi puts back holds only captured references; exit 0, and nothing is deleted when the summary is
unreadable or lists no capture. Prints the number deleted only: after a run with --tests that is every
other test's reference, and the check names a file left in androidApp/screenshots. Gradle: the first
action of finalizeTestRoborazziDirectDebug, before it copies the folder back.
Both checked by screenshot-references-check.py; CI's build job also checks both ran
(screenshot-references-ran.py).

Usage: screenshot_references.py [--prune] <results-summary.json> <folder>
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
    if orphans:
        return 1
    print(f"screenshot references: {len(captured)} captured, none left over in {folder}")
    return 0


def prune(summary_path, folder):
    captured = captured_names(summary_path)
    if not captured:
        print(f"screenshot references: Roborazzi's copy {folder} kept as it is, no capture to compare with")
        return 0
    dropped = sorted(p for p in Path(folder).glob("*.png") if p.name not in captured)
    for path in dropped:
        path.unlink()
    print(f"screenshot references: Roborazzi's copy {folder} pruned, {len(dropped)} dropped")
    return 0


if __name__ == "__main__":
    args = sys.argv[1:]
    if len(args) == 3 and args[0] == "--prune":
        sys.exit(prune(args[1], args[2]))
    if len(args) != 2:
        sys.exit(__doc__)
    sys.exit(main(args[0], args[1]))
