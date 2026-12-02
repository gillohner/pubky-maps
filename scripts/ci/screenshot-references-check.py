#!/usr/bin/env python3
"""Checks scripts/ci/screenshot_references.py on summaries in Roborazzi's format: a folder whose PNGs were
all captured passes, also when the summary names another checkout's folder (one restored from the build
cache); a PNG no capture names fails, and so does a summary of no capture, an unreadable one or none.
Files that are not PNGs do not count. --prune deletes from Roborazzi's copy exactly the PNGs no capture
names, and nothing when there is no capture to compare with. screenshot-references-ran.py fails a Gradle
log without the lines of both. CI: android.yml, build job.

Usage: screenshot-references-check.py
"""
import contextlib
import importlib.util
import io
import json
import shutil
import sys
import tempfile
from pathlib import Path

spec = importlib.util.spec_from_file_location(
    "screenshot_references", Path(__file__).with_name("screenshot_references.py")
)
screenshot_references = importlib.util.module_from_spec(spec)
spec.loader.exec_module(screenshot_references)
ran_spec = importlib.util.spec_from_file_location(
    "screenshot_references_ran", Path(__file__).with_name("screenshot-references-ran.py")
)
screenshot_references_ran = importlib.util.module_from_spec(ran_spec)
ran_spec.loader.exec_module(screenshot_references_ran)
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


def run(summary, folder, action=screenshot_references.main):
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code = action(summary, folder)
    return code, out.getvalue()


def pngs(folder):
    return sorted(p.name for p in folder.glob("*.png"))


def write_summary(path, golden_paths):
    results = [{"golden_file_path": p, "timestamp": 1, "context_data": {}, "type": "unchanged"} for p in golden_paths]
    summary = {"total": len(results), "recorded": 0, "added": 0, "changed": 0, "unchanged": len(results)}
    path.write_text(json.dumps({"summary": summary, "results": results}), encoding="utf-8")


work = Path(tempfile.mkdtemp())
folder = work / "screenshots"
folder.mkdir()
for name in ["map-phone-light.png", "map-phone-dark.png", "stored-online-large-font-phone-light.png"]:
    (folder / name).write_bytes(b"\x89PNG")
(folder / "notes.txt").write_text("not a screenshot", encoding="utf-8")
summary = work / "results-summary.json"

write_summary(summary, [str(folder / n) for n in ["map-phone-light.png", "map-phone-dark.png"]])
code, out = run(summary, folder)
expect(code == 1, f"an uncaptured PNG: exit {code}")
expect(out.count("\n") == 1 and "stored-online-large-font-phone-light.png: no screenshot test" in out, f"named: {out}")

captured = ["map-phone-light.png", "map-phone-dark.png", "stored-online-large-font-phone-light.png"]
write_summary(summary, [str(folder / n) for n in captured])
code, out = run(summary, folder)
all_captured = f"screenshot references: 3 captured, none left over in {folder}\n"
expect(code == 0 and out == all_captured, f"all captured: {code} {out}")

write_summary(summary, [f"/elsewhere/other-checkout/androidApp/screenshots/{n}" for n in captured])
code, out = run(summary, folder)
expect(code == 0 and out == all_captured, f"another checkout's paths: {code} {out}")
code, out = run(summary, folder, screenshot_references.prune)
expect(code == 0 and len(pngs(folder)) == 3, f"prune, all captured: {code} {pngs(folder)}")
expect(out == f"screenshot references: Roborazzi's copy {folder} pruned, 0 dropped\n", f"prune line: {out}")

# A record run after the stray reference was deleted: Roborazzi's copy still holds it, the summary
# (restored with the test's outputs) does not list it, so it goes and the copy put back lacks it.
write_summary(summary, [f"/elsewhere/other-checkout/androidApp/screenshots/{n}" for n in captured[:2]])
code, out = run(summary, folder, screenshot_references.prune)
expect(code == 0 and pngs(folder) == sorted(captured[:2]), f"prune of the stray: {code} {pngs(folder)}")
expect((folder / "notes.txt").exists(), "prune left a file that is not a PNG")
expect(out == f"screenshot references: Roborazzi's copy {folder} pruned, 1 dropped\n", f"prune count: {out}")
expect(screenshot_references_ran.missing(out + all_captured) == [], f"ran, both lines: {out}")
expect(len(screenshot_references_ran.missing(all_captured)) == 1, "ran without the prune line")
expect(len(screenshot_references_ran.missing(out)) == 1, "ran without the check line")
(folder / "stored-online-large-font-phone-light.png").write_bytes(b"\x89PNG")

write_summary(summary, [])
code, out = run(summary, folder)
expect(code == 2 and "lists no screenshot" in out, f"no capture: {code} {out}")
code, out = run(summary, folder, screenshot_references.prune)
expect(code == 0 and len(pngs(folder)) == 3 and "kept as it is" in out, f"prune, no capture: {code} {out}")
expect(len(screenshot_references_ran.missing(out + all_captured)) == 1, "ran counted a prune that compared nothing")

summary.write_text('{"summary": {}, "results": [{"type": "unchanged"}]}', encoding="utf-8")
code, out = run(summary, folder)
expect(code == 2 and out.startswith("unreadable summary"), f"a result without a path: {code} {out}")

summary.write_text("{ torn", encoding="utf-8")
code, out = run(summary, folder)
expect(code == 2 and out.startswith("unreadable summary"), f"torn summary: {code} {out}")

code, out = run(work / "missing.json", folder)
expect(code == 2 and out.startswith("unreadable summary"), f"no summary: {code} {out}")
code, out = run(work / "missing.json", folder, screenshot_references.prune)
expect(code == 0 and len(pngs(folder)) == 3, f"prune, no summary: {code} {pngs(folder)}")
write_summary(summary, [str(folder / n) for n in captured])
code, out = run(summary, work / "no-copy-yet", screenshot_references.prune)
expect(code == 0 and out.endswith("pruned, 0 dropped\n"), f"prune of a copy that does not exist: {code} {out}")

log = work / "gradle.log"
log.write_text(f"> Task :androidApp:checkScreenshotReferences\n{all_captured}", encoding="utf-8")
with contextlib.redirect_stdout(io.StringIO()) as out:
    code = screenshot_references_ran.main(log)
expect(code == 1 and "pruning of Roborazzi's copy" in out.getvalue(), f"ran on a log without prune: {code}")
with contextlib.redirect_stdout(io.StringIO()):
    code = screenshot_references_ran.main(work / "no.log")
expect(code == 1, f"ran without a log: {code}")
shutil.rmtree(work)

if failures:
    for failure in failures:
        print(f"::error::screenshot-references-check: {failure}")
    sys.exit(1)
print("screenshot-references-check: ok")
