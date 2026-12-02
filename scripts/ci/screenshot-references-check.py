#!/usr/bin/env python3
"""Checks scripts/ci/screenshot_references.py on summaries in Roborazzi's format: a folder whose PNGs were
all captured passes, also when the summary names another checkout's folder (one restored from the build
cache); a PNG no capture names fails, and so does a summary of no capture, an unreadable one or none.
Files that are not PNGs do not count. CI: android.yml, build job.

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
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


def run(summary, folder):
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code = screenshot_references.main(summary, folder)
    return code, out.getvalue()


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
expect(code == 0 and out == "", f"all captured: {code} {out}")

write_summary(summary, [f"/elsewhere/other-checkout/androidApp/screenshots/{n}" for n in captured])
code, out = run(summary, folder)
expect(code == 0 and out == "", f"another checkout's paths: {code} {out}")

write_summary(summary, [])
code, out = run(summary, folder)
expect(code == 2 and "lists no screenshot" in out, f"no capture: {code} {out}")

summary.write_text('{"summary": {}, "results": [{"type": "unchanged"}]}', encoding="utf-8")
code, out = run(summary, folder)
expect(code == 2 and out.startswith("unreadable summary"), f"a result without a path: {code} {out}")

summary.write_text("{ torn", encoding="utf-8")
code, out = run(summary, folder)
expect(code == 2 and out.startswith("unreadable summary"), f"torn summary: {code} {out}")

code, out = run(work / "missing.json", folder)
expect(code == 2 and out.startswith("unreadable summary"), f"no summary: {code} {out}")
shutil.rmtree(work)

if failures:
    for failure in failures:
        print(f"::error::screenshot-references-check: {failure}")
    sys.exit(1)
print("screenshot-references-check: ok")
