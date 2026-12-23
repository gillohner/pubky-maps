#!/usr/bin/env python3
"""Checks that ktlint gives each checkout of this repository its own results when checkouts share a
Gradle build cache, as several worktrees on one machine share ~/.gradle/caches/build-cache-1.
CI: android.yml, build job.

ktlint's lint and format tasks keep the absolute path of every file they read, and on their next run
read again each such file that exists. A result taken from the build cache names the files of the
checkout that stored it: a check in one checkout would fail on another checkout's half-written file,
and a format served from the cache would leave the files unformatted, so build.gradle.kts keeps both
tasks out of the cache. This script copies the working tree twice (A and B, sharing a new, empty
build cache), puts the same badly formatted file into both, and:
1. formats and checks A;
2. formats and checks B, which must read A's cache entries (the reporters list) and still come out
   formatted, not as the cache left it;
3. breaks A's file and changes B's, still well formatted: B's check must pass and name no file of A.

Usage: ktlint-cache-check.py [--offline] [--timeout SECONDS]
"""
import argparse
import math
import os
import shutil
import signal
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PROBE = Path("shared/src/commonTest/kotlin/KtlintCacheProbe.kt")
FORMAT = ":shared:runKtlintFormatOverCommonTestSourceSet"
CHECK = ":shared:ktlintCommonTestSourceSetCheck"
# Cacheable and the same in both checkouts: B taking it from the cache proves the two share one.
REPORTERS = ":shared:loadKtlintReporters"
CACHE_PROPERTY = "ktlintCacheCheck.dir"
DEFAULT_GRADLE_TIMEOUT = 180
BADLY_FORMATTED = "val ktlintCacheProbe   =    1\n"
FORMATTED = "val ktlintCacheProbe = 1\n"
CHANGED = "val ktlintCacheProbe = 2\n"
BROKEN = "val ktlintCacheProbe   =    3\n"
# local.properties is not in git but names the Android SDK on a machine without ANDROID_HOME.
UNTRACKED_NEEDED = ("local.properties",)


def fail(message, output=""):
    if output:
        print(output[-6000:], file=sys.stderr)
    print(f"ktlint-cache-check: {message}", file=sys.stderr)
    sys.exit(1)


def copy_tree(dest):
    listed = subprocess.run(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
        cwd=ROOT,
        check=True,
        capture_output=True,
    ).stdout.decode()
    names = [name for name in listed.split("\0") if name] + list(UNTRACKED_NEEDED)
    for name in names:
        source = ROOT / name
        if not source.is_file():
            continue  # deleted in the working tree, or no local.properties
        target = dest / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, target)


def run_gradle_once(checkout, init_script, cache, *tasks, offline=False, timeout=DEFAULT_GRADLE_TIMEOUT):
    """Runs tasks once in one checkout; returns (ok, timed_out, output)."""
    cmd = [
        str(checkout / "gradlew"),
        "--build-cache",
        "--init-script",
        str(init_script),
        f"-D{CACHE_PROPERTY}={cache}",
        "--console=plain",
    ]
    if offline:
        cmd.append("--offline")
    cmd.extend(tasks)
    with tempfile.TemporaryFile(mode="w+b") as log:
        proc = subprocess.Popen(
            cmd,
            cwd=checkout,
            stdin=subprocess.DEVNULL,
            stdout=log,
            stderr=subprocess.STDOUT,
            start_new_session=True,
        )
        timed_out = False
        try:
            returncode = proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            timed_out = True
            returncode = 1
            try:
                os.killpg(proc.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
            try:
                proc.wait(timeout=2)
            except subprocess.TimeoutExpired:
                try:
                    os.killpg(proc.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                proc.wait()
        log.seek(0)
        output = log.read().decode("utf-8", errors="replace")
    return returncode == 0 and not timed_out, timed_out, output


def gradle(checkout, init_script, cache, *tasks, offline=False, timeout=DEFAULT_GRADLE_TIMEOUT):
    """Runs tasks in one checkout, printing partial output and retrying once on timeout."""
    label = " ".join(tasks) or "gradlew"
    ok, timed_out, output = run_gradle_once(
        checkout, init_script, cache, *tasks, offline=offline, timeout=timeout
    )
    if not timed_out:
        return ok, output
    if output:
        print(output[-6000:], file=sys.stderr)
    print(
        f"ktlint-cache-check: {label} in {checkout.name} timed out after {timeout:g}s (attempt 1/2), retrying",
        file=sys.stderr,
    )
    ok, timed_out, output = run_gradle_once(
        checkout, init_script, cache, *tasks, offline=offline, timeout=timeout
    )
    if timed_out:
        note = f"ktlint-cache-check: {label} in {checkout.name} timed out after {timeout:g}s (attempt 2/2)\n"
        output = f"{output}\n{note}" if output else note
        return False, output
    return ok, output


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description="Check ktlint with a shared Gradle build cache.")
    parser.add_argument("--offline", action="store_true", help="Pass --offline to ./gradlew.")
    parser.add_argument(
        "--timeout",
        type=float,
        default=DEFAULT_GRADLE_TIMEOUT,
        help=f"Seconds before killing a hung ./gradlew call (default: {DEFAULT_GRADLE_TIMEOUT}).",
    )
    args = parser.parse_args(argv)
    if not math.isfinite(args.timeout) or args.timeout <= 0:
        parser.error("--timeout must be finite and positive")
    return args


def main(argv=None):
    args = parse_args(argv)
    with tempfile.TemporaryDirectory(prefix="ktlint-cache-check-") as temp:
        temp = Path(temp)
        cache = temp / "build-cache"
        init_script = temp / "build-cache.init.gradle"
        init_script.write_text(
            "settingsEvaluated { settings ->\n"
            "    settings.buildCache.local.directory =\n"
            f"        new File(System.getProperty('{CACHE_PROPERTY}'))\n"
            "}\n"
        )
        a, b = temp / "a", temp / "b"
        for checkout in (a, b):
            copy_tree(checkout)
            (checkout / PROBE).write_text(BADLY_FORMATTED)

        def run_gradle(checkout, *tasks):
            return gradle(checkout, init_script, cache, *tasks, offline=args.offline, timeout=args.timeout)

        ok, output = run_gradle(a, FORMAT)
        if not ok:
            fail("formatting checkout A failed", output)
        if (a / PROBE).read_text() != FORMATTED:
            got = (a / PROBE).read_text()
            fail(f"ktlint did not format A's {PROBE} as this script expects: {got!r}")
        ok, output = run_gradle(a, CHECK)
        if not ok:
            fail("checking checkout A failed after its format", output)

        ok, output = run_gradle(b, FORMAT)
        if not ok:
            fail("formatting checkout B failed", output)
        if f"> Task {REPORTERS} FROM-CACHE" not in output:
            fail(f"B did not take {REPORTERS} from A's cache entry, so this tests nothing", output)
        if (b / PROBE).read_text() != FORMATTED:
            fail(
                f"B's {PROBE} was left unformatted: its format came from A's cache entry "
                f"({FORMAT} {'FROM-CACHE' if f'> Task {FORMAT} FROM-CACHE' in output else 'ran'})",
                output,
            )
        ok, output = run_gradle(b, CHECK)
        if not ok:
            fail("checking checkout B failed after its format", output)

        (a / PROBE).write_text(BROKEN)
        (b / PROBE).write_text(CHANGED)
        ok, output = run_gradle(b, CHECK)
        if not ok or f"{a}{os.sep}" in output:
            fail(f"B's check read A's {PROBE} (half-written in A, fine in B)", output)
    print("ktlint-cache-check: two checkouts sharing a build cache lint and format their own files")


if __name__ == "__main__":
    main()
