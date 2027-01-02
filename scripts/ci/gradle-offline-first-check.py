#!/usr/bin/env python3
"""Checks scripts/ci/gradle-offline-first.sh against a fake gradlew:
1. Exact cache hit (GRADLE_CACHE_HIT=true) + success: runs once with --offline.
2. Exact cache hit + missing library ('No cached version' / 'offline mode'): falls back online,
   retrying only downloadDependencies when combined with build tasks while running builds once.
3. Exact cache hit + compile error: exits immediately after one --offline run, keeping exit code.
4. Cache miss + 429 on downloadDependencies: retries downloadDependencies and runs build once.
5. Cache miss + compile error on build task: runs once and keeps exit code.
CI: android.yml, build job.

Usage: gradle-offline-first-check.py
"""
import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/ci/gradle-offline-first.sh"

FAKE_GRADLEW = r"""#!/usr/bin/env bash
set -euo pipefail
state="$FAKE_GRADLEW_STATE"
count=$(cat "$state/count" 2>/dev/null || echo 0)
count=$((count + 1))
echo "$count" > "$state/count"
echo "$*" >> "$state/calls"

mode=$(cat "$state/mode")
case "$mode" in
  hit-ok)
    echo "BUILD SUCCESSFUL"
    exit 0
    ;;
  missing-lib)
    if [ "$count" -eq 1 ]; then
      echo "Could not resolve com.example:lib:1.0." >&2
      echo "   > No cached version of com.example:lib:1.0 available for offline mode." >&2
      exit 1
    fi
    echo "BUILD SUCCESSFUL online"
    exit 0
    ;;
  missing-lib-combined)
    if [ "$count" -eq 1 ]; then
      echo "Could not GET 'https://repo1.maven.org/x.pom' in offline mode."
      exit 1
    fi
    if [ "$count" -eq 2 ]; then
      echo "Received status code 429 from server: Too Many Requests" >&2
      exit 1
    fi
    echo "ok $count: $*"
    exit 0
    ;;
  compile-error)
    echo "e: Main.kt:10:5 Unresolved reference: foo" >&2
    exit 3
    ;;
  miss-429-then-ok)
    if [ "$count" -eq 1 ]; then
      echo "Received status code 429 from server: Too Many Requests" >&2
      exit 1
    fi
    echo "BUILD SUCCESSFUL"
    exit 0
    ;;
  miss-429-then-compile-fail)
    if [ "$count" -eq 1 ]; then
      echo "Received status code 429 from server: Too Many Requests" >&2
      exit 1
    fi
    if [ "$count" -eq 2 ]; then
      echo "downloadDependencies ok"
      exit 0
    fi
    echo "e: App.kt:1:1 Syntax error" >&2
    exit 4
    ;;
  miss-build-fail)
    echo "R8 failed" >&2
    exit 5
    ;;
esac
"""


def run_case(mode, cache_hit, *args):
    with tempfile.TemporaryDirectory(prefix="gradle-offline-first-check-") as tmp:
        tmp = Path(tmp)
        gradlew = tmp / "gradlew"
        gradlew.write_text(FAKE_GRADLEW)
        gradlew.chmod(0o755)
        state = tmp / "state"
        state.mkdir()
        (state / "mode").write_text(mode)
        env = {
            **os.environ,
            "FAKE_GRADLEW_STATE": str(state),
            "GRADLEW": str(gradlew),
            "GRADLE_DOWNLOAD_TRIES": "4",
            "GRADLE_RETRY_DELAY": "0",
        }
        if cache_hit is not None:
            env["GRADLE_CACHE_HIT"] = cache_hit
        else:
            env.pop("GRADLE_CACHE_HIT", None)
        res = subprocess.run(
            ["bash", str(SCRIPT), *args],
            env=env,
            capture_output=True,
            text=True,
            timeout=30,
        )
        calls = (state / "calls").read_text().splitlines() if (state / "calls").exists() else []
        return res.returncode, res.stdout + res.stderr, calls


def main():
    failures = []

    def expect(cond, msg):
        if not cond:
            failures.append(msg)

    # 1. Exact cache hit and success.
    rc, out, calls = run_case("hit-ok", "true", ":androidApp:assembleDirectDebug")
    expect(rc == 0, f"hit-ok rc={rc}, out={out!r}")
    expect(calls == ["--offline :androidApp:assembleDirectDebug"], f"hit-ok calls={calls}")

    # 2a. Exact cache hit, missing library on build step -> single online fallback.
    rc, out, calls = run_case("missing-lib", "true", ":androidApp:assembleDirectRelease", "-Pfoo=bar")
    expect(rc == 0, f"missing-lib rc={rc}, out={out!r}")
    expect("::warning::" in out, f"missing-lib missing warning: {out!r}")
    expect(calls == [
        "--offline :androidApp:assembleDirectRelease -Pfoo=bar",
        ":androidApp:assembleDirectRelease -Pfoo=bar",
    ], f"missing-lib calls={calls}")

    # 2b. Exact cache hit, 'offline mode' on combined downloadDependencies + build -> retries download only, build once.
    rc, out, calls = run_case("missing-lib-combined", "true", "downloadDependencies", ":app:bench")
    expect(rc == 0, f"missing-lib-combined rc={rc}, out={out!r}")
    expect(calls == [
        "--offline downloadDependencies :app:bench",
        "downloadDependencies",
        "downloadDependencies",
        ":app:bench",
    ], f"missing-lib-combined calls={calls}")

    # 3. Exact cache hit, compile error -> one run only, exit code kept, no online retry.
    rc, out, calls = run_case("compile-error", "true", ":androidApp:assembleDirectDebug")
    expect(rc == 3, f"compile-error rc={rc}, expected 3, out={out!r}")
    expect("::warning::" not in out, f"compile-error unexpectedly warned: {out!r}")
    expect(calls == ["--offline :androidApp:assembleDirectDebug"], f"compile-error calls={calls}")

    # 4a. Cache miss with 429 first on downloadDependencies.
    rc, out, calls = run_case("miss-429-then-ok", "false", "downloadDependencies")
    expect(rc == 0, f"miss-429-then-ok rc={rc}, out={out!r}")
    expect(calls == ["downloadDependencies", "downloadDependencies"], f"miss-429-then-ok calls={calls}")

    # 4b. Cache miss with 429 on downloadDependencies then compile error on build -> build once, exit code kept.
    rc, out, calls = run_case("miss-429-then-compile-fail", "", "downloadDependencies", ":app:assemble")
    expect(rc == 4, f"miss-429-then-compile-fail rc={rc}, expected 4, out={out!r}")
    expect(calls == ["downloadDependencies", "downloadDependencies", ":app:assemble"],
           f"miss-429-then-compile-fail calls={calls}")

    # 5. Cache miss on build-only step -> runs once, exit code kept.
    rc, out, calls = run_case("miss-build-fail", None, ":androidApp:bundleStoreRelease")
    expect(rc == 5, f"miss-build-fail rc={rc}, expected 5, out={out!r}")
    expect(calls == [":androidApp:bundleStoreRelease"], f"miss-build-fail calls={calls}")

    for f in failures:
        print("FAIL " + f)
    if failures:
        return 1
    print("gradle-offline-first-check: ok (7 cases)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
