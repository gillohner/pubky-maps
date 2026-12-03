#!/usr/bin/env python3
"""Installs what android-emulator-runner installs before it starts the emulator, and tries again when
a download fails. Run it before each job's first emulator step: the action then finds every package
up to date and downloads nothing.

The action installs the emulator and the system image in a job's first emulator step, once, and a
download that breaks fails the step before the emulator starts ("Warning: An error occurred while
preparing SDK package Android Emulator: Error on ZipFile unknown archive.", android.yml run
47128990789; the system image the same in run 46775647616). The next emulator step of the same job
downloaded both again and passed, so a second try is what that step lacked. A try counts once
sdkmanager ended with exit 0 and the emulator and the system image are on disk: it also answers a
package it cannot find with exit 0.

The packages are the action's (reactivecircus/android-emulator-runner v2.38.0, lib/sdk-installer.js:
build-tools 37.0.0, platform-tools, the platform, the emulator, the system image, channel 0). With
another version of the action the list may differ; a package missing here is still installed by the
action, only without a second try.

Usage: emulator_sdk.py <api level> <target> <arch>   (e.g. 35 google_apis x86_64)
CI: android.yml's emulator jobs, release.yml's install-published job. emulator-sdk-check.py checks it.
"""
import os
import subprocess
import sys
import time
from pathlib import Path

BUILD_TOOLS = "37.0.0"
CHANNEL = 0
TRIES = 3
PAUSE_SECONDS = 15
# The last lines of a failed try's output, printed into the job log (sdkmanager's progress bars
# fill thousands of lines before them).
SHOWN_LINES = 20


def packages(api_level, target, arch):
    """The action's packages; the last two are what the emulator needs to start (needed())."""
    return [
        f"build-tools;{BUILD_TOOLS}",
        "platform-tools",
        f"platforms;android-{api_level}",
        "emulator",
        f"system-images;android-{api_level};{target};{arch}",
    ]


def needed(api_level, target, arch):
    """The emulator and its system image: a try counts only once both are on disk."""
    return packages(api_level, target, arch)[-2:]


def sdkmanager_path(android_home):
    return Path(android_home) / "cmdline-tools" / "latest" / "bin" / "sdkmanager"


def run_sdkmanager(args, stdin_text=None):
    """(exit code, output) of one sdkmanager run."""
    done = subprocess.run(
        args,
        input=stdin_text,
        stdin=None if stdin_text is not None else subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        errors="replace",
    )
    return done.returncode, done.stdout


def missing_on_disk(android_home, needed):
    """The packages of needed with no package.xml (or an older SDK's source.properties) on disk:
    sdkmanager answers a package it cannot find with exit 0."""
    root = Path(android_home)
    return [
        p for p in needed
        if not any((root / p.replace(";", "/") / name).is_file() for name in ("package.xml", "source.properties"))
    ]


def install(sdkmanager, wanted, missing, run=run_sdkmanager, sleep=time.sleep, tries=TRIES):
    """True once an sdkmanager run of wanted ended with exit 0 and missing() is empty, within tries
    runs."""
    # As the action does: an image whose licence is not accepted is not installed.
    run([str(sdkmanager), "--licenses"], "y\n" * 50)
    for attempt in range(1, tries + 1):
        code, output = run([str(sdkmanager), "--install", *wanted, f"--channel={CHANNEL}"], None)
        absent = missing()
        if code == 0 and not absent:
            print(f"Installed {', '.join(wanted)} (try {attempt} of {tries}).")
            return True
        why = f"exit {code}" + (f", not installed: {', '.join(absent)}" if absent else "")
        if attempt < tries:
            print(f"::warning::sdkmanager failed ({why}; try {attempt} of {tries}); trying again in {PAUSE_SECONDS} s")
        else:
            print(f"::error::sdkmanager failed ({why}) on all {tries} tries; the emulator cannot start")
        tail = "\n".join(output.strip().splitlines()[-SHOWN_LINES:])
        print(f"::group::sdkmanager's last lines (try {attempt})\n{tail}\n::endgroup::")
        if attempt < tries:
            sleep(PAUSE_SECONDS)
    return False


def main(argv):
    if len(argv) != 4:
        print("Usage: emulator_sdk.py <api level> <target> <arch>", file=sys.stderr)
        return 2
    _, api_level, target, arch = argv
    android_home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""
    sdkmanager = sdkmanager_path(android_home)
    if not android_home or not sdkmanager.is_file():
        # The action installs the command-line tools itself on a runner without them, and then
        # the packages, as before: only the second try is lost.
        print(f"::warning::no sdkmanager at {sdkmanager}; the emulator action installs its packages without a second try")
        return 0
    wanted = needed(api_level, target, arch)
    ok = install(sdkmanager, packages(api_level, target, arch), lambda: missing_on_disk(android_home, wanted))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
