#!/usr/bin/env python3
"""Checks scripts/ci/dex-registers.py on synthetic APKs against a fake dexdump, and checks that
.github/workflows/android.yml runs this check in build and runs dex-registers.py on the shrunk APKs
in frame-timing and update-apks.
CI: android.yml, build job.

Usage: dex-registers-check.py
"""
import re
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
SCRIPT = HERE / "dex-registers.py"
ANDROID_YML = ROOT / ".github/workflows/android.yml"
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


def dex_block(method, registers):
    return (
        f"    #0              : (in Lto/pubky/maps/Sample;)\n"
        f"      name          : '{method}'\n"
        f"      registers     : {registers}\n"
        f"      insns size    : 12\n"
        f"000100:                                        |[000100] {method}\n"
        f"000100: 0000                                   |0000: nop\n"
    )


FAKE_DEXDUMP = """#!/usr/bin/env python3
import pathlib, sys
if len(sys.argv) < 3 or sys.argv[1] != "-d":
    sys.exit(2)
data = pathlib.Path(sys.argv[2]).read_text(encoding="utf-8")
if data == "FAIL":
    sys.exit(1)
sys.stdout.write(data)
"""


def run_check(dex_entries, fake_dexdump, *extra):
    with tempfile.NamedTemporaryFile(suffix=".apk", delete=False) as f:
        apk = Path(f.name)
    try:
        with zipfile.ZipFile(apk, "w") as z:
            for name, content in dex_entries.items():
                z.writestr(name, content)
        done = subprocess.run(
            ["python3", "-I", str(SCRIPT), str(apk), str(fake_dexdump), *extra],
            capture_output=True,
            text=True,
            timeout=30,
        )
        return done.returncode, done.stdout, done.stderr
    finally:
        apk.unlink(missing_ok=True)


with tempfile.TemporaryDirectory() as tmp:
    dexdump = Path(tmp) / "dexdump"
    dexdump.write_text(FAKE_DEXDUMP, encoding="utf-8")
    dexdump.chmod(0o755)

    # Boundary 256 passes; non-dex zip entries are ignored.
    code, out, err = run_check(
        {
            "classes.dex": dex_block("to.pubky.maps.Alpha.ok:()V", 256),
            "classes2.dex": dex_block("to.pubky.maps.Beta.ok:()V", 12),
            "assets/notes.txt": "      registers     : 999\n|[0001] ignored\n",
        },
        dexdump,
    )
    expect(code == 0 and "2 methods, 0 over 256 registers" in out, f"<= 256 registers failed: {code} {out!r} {err!r}")

    # Over 256 fails and sorts descending across multiple dex files.
    code, out, err = run_check(
        {
            "classes.dex": dex_block("to.pubky.maps.Alpha.mid:()V", 257),
            "classes2.dex": dex_block("to.pubky.maps.Beta.high:()V", 278) + dex_block("to.pubky.maps.Beta.fine:()V", 200),
        },
        dexdump,
    )
    lines = [line for line in out.strip().splitlines() if line]
    expect(
        code == 1
        and len(lines) == 3
        and lines[0].startswith("278 registers: to.pubky.maps.Beta.high:()V")
        and lines[1].startswith("257 registers: to.pubky.maps.Alpha.mid:()V")
        and lines[2] == "3 methods, 2 over 256 registers",
        f"over 256 registers output wrong: {code} {out!r} {err!r}",
    )

    # Custom limit works too.
    code, out, err = run_check(
        {"classes.dex": dex_block("to.pubky.maps.Alpha.mid:()V", 210)},
        dexdump,
        "200",
    )
    expect(code == 1 and "1 over 200 registers" in out, f"custom limit failed: {code} {out!r}")

    # Empty dex / no methods read exits 2.
    code, out, err = run_check({"classes.dex": ""}, dexdump)
    expect(code == 2 and "no methods read" in out, f"empty dex did not exit 2: {code} {out!r}")

    # Failing dexdump exits non-zero.
    code, out, err = run_check({"classes.dex": "FAIL"}, dexdump)
    expect(code != 0 and "dexdump failed on classes.dex" in err, f"dexdump failure: {code} {out!r} {err!r}")

# Workflow wiring in android.yml, scoped per job block.
workflow = ANDROID_YML.read_text(encoding="utf-8")
jobs_section = workflow[workflow.index("\njobs:\n") :]
parts = re.split(r"(?m)^  ([a-z0-9-]+):\s*$", jobs_section)
job_blocks = dict(zip(parts[1::2], parts[2::2]))
expect(
    "python3 -I scripts/ci/dex-registers-check.py" in job_blocks.get("build", ""),
    "android.yml build job does not run dex-registers-check.py",
)
expect(
    "scripts/ci/dex-registers.py androidApp/build/outputs/apk/direct/benchmarkRelease/androidApp-direct-benchmarkRelease.apk"
    in job_blocks.get("frame-timing", ""),
    "android.yml frame-timing job does not check benchmarkRelease APK with dex-registers.py",
)
expect(
    "scripts/ci/dex-registers.py out/old.apk" in job_blocks.get("update-apks", ""),
    "android.yml update-apks job does not check out/old.apk with dex-registers.py",
)

if failures:
    for f in failures:
        print(f"::error::dex-registers-check: {f}")
    sys.exit(1)
print("dex-registers-check: ok")
