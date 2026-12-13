#!/usr/bin/env python3
"""Fails when the app's process runs a thread of the Rust core: its runtime (`pubky-maps-core`) or its
Mainline DHT node. A start with no stored sign-in builds no core, so a user who never signs in runs
no DHT node; the emulator smoke test checks it after the first start's map drew.

Usage: core_threads.py <file with `adb shell ps -T -p <pid>` output>
Exit 0 with no such thread, 1 naming them, 2 when the file lists no thread at all.
CI: android.yml, emulator-smoke job (scripts/ci/emulator-smoke.sh); checked by core-threads-check.py.
"""
import sys
from pathlib import Path

# Thread names as Linux keeps them: at most 15 characters.
CORE_THREADS = ("pubky-maps-core", "Mainline Dht")


def thread_names(ps_output):
    """The thread names (the CMD column, which may hold spaces) of toybox `ps -T` output."""
    lines = [line for line in ps_output.splitlines() if line.strip()]
    if not lines or not lines[0].split() or lines[0].split()[0] != "USER":
        return []
    header = lines[0].split()
    if "CMD" not in header:
        return []
    cmd = header.index("CMD")
    return [" ".join(line.split()[cmd:]) for line in lines[1:] if len(line.split()) > cmd]


def core_threads(names):
    return sorted({name for name in names if name.startswith(CORE_THREADS)})


def main(argv):
    if len(argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    names = thread_names(Path(argv[1]).read_text(errors="replace"))
    if not names:
        print(f"no threads listed in {argv[1]}")
        return 2
    found = core_threads(names)
    if found:
        print("the Rust core runs: " + ", ".join(found))
        return 1
    print(f"no Rust core thread among {len(names)} threads")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
