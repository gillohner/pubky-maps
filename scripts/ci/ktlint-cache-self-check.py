#!/usr/bin/env python3
"""Checks scripts/ci/ktlint-cache-check.py's timeout, partial output, retry-once, process-group
cleanup, and --offline forwarding, and that android.yml caps the step and runs it offline.
CI: android.yml, build job.

Usage: ktlint-cache-self-check.py
"""
import contextlib
import importlib.util
import io
import os
import re
import signal
import sys
import tempfile
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
WORKFLOW = ROOT / ".github/workflows/android.yml"

spec = importlib.util.spec_from_file_location("ktlint_cache_check", HERE / "ktlint-cache-check.py")
ktlint_cache_check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ktlint_cache_check)

failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


def make_fake_checkout(base, script_body):
    checkout = base / "checkout"
    checkout.mkdir()
    gradlew = checkout / "gradlew"
    gradlew.write_text("#!/usr/bin/env bash\n" + script_body)
    gradlew.chmod(0o755)
    init_script = base / "init.gradle"
    init_script.write_text("")
    cache = base / "cache"
    return checkout, init_script, cache


def is_pid_alive(pid):
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    stat = Path(f"/proc/{pid}/stat")
    if stat.is_file():
        try:
            after_comm = stat.read_text().rsplit(") ", 1)[1]
            if after_comm.startswith("Z "):
                return False
        except (OSError, IndexError):
            pass
    return True


def wait_pid_gone(pid, wait=1.0):
    deadline = time.monotonic() + wait
    while True:
        if not is_pid_alive(pid):
            return True
        if time.monotonic() >= deadline:
            return False
        time.sleep(0.02)


def call_gradle(checkout, init_script, cache, *tasks, **kwargs):
    err = io.StringIO()
    with contextlib.redirect_stderr(err):
        ok, output = ktlint_cache_check.gradle(checkout, init_script, cache, *tasks, **kwargs)
    return ok, output, err.getvalue()


with tempfile.TemporaryDirectory(prefix="ktlint-cache-self-check-") as tmp:
    tmp = Path(tmp)

    # 1. Timeout on attempt 1 prints partial output and retries once; attempt 2 succeeds.
    case1 = tmp / "case1"
    case1.mkdir()
    state1 = case1 / "count"
    checkout, init_script, cache = make_fake_checkout(
        case1,
        f'echo "$@" >> "{case1 / "args"}"\n'
        f'count=$(cat "{state1}" 2>/dev/null || echo 0)\n'
        f'count=$((count + 1))\n'
        f'echo "$count" > "{state1}"\n'
        'if [ "$count" -eq 1 ]; then\n'
        '  echo "partial output before hang"\n'
        '  sleep 30\n'
        'fi\n'
        'echo "attempt $count ok"\n',
    )
    ok, output, err = call_gradle(checkout, init_script, cache, ":shared:check", timeout=0.4)
    expect(ok, f"retry after timeout should succeed: ok={ok}, output={output!r}, err={err!r}")
    expect("attempt 2 ok" in output, f"missing retry output: {output!r}")
    expect("partial output before hang" in err, f"missing partial output on stderr: {err!r}")
    expect("timed out after 0.4s (attempt 1/2), retrying" in err, f"missing retry notice: {err!r}")
    expect(state1.read_text().strip() == "2", f"expected 2 attempts, got {state1.read_text()!r}")

    # 2. Timeout twice fails with partial output and stops after 2 attempts.
    case2 = tmp / "case2"
    case2.mkdir()
    state2 = case2 / "count"
    checkout, init_script, cache = make_fake_checkout(
        case2,
        f'count=$(cat "{state2}" 2>/dev/null || echo 0)\n'
        f'count=$((count + 1))\n'
        f'echo "$count" > "{state2}"\n'
        'echo "hung attempt $count"\n'
        'sleep 30\n',
    )
    ok, output, err = call_gradle(checkout, init_script, cache, ":shared:check", timeout=0.4)
    expect(not ok, f"two timeouts must fail: ok={ok}")
    expect("hung attempt 1" in err and "attempt 1/2" in err, f"missing attempt 1 stderr: {err!r}")
    expect("hung attempt 2" in output and "timed out after 0.4s (attempt 2/2)" in output,
           f"missing attempt 2 output/timeout: {output!r}")
    expect(state2.read_text().strip() == "2", f"expected 2 attempts max, got {state2.read_text()!r}")

    # 3. Normal non-zero failure does not retry.
    case3 = tmp / "case3"
    case3.mkdir()
    state3 = case3 / "count"
    checkout, init_script, cache = make_fake_checkout(
        case3,
        f'count=$(cat "{state3}" 2>/dev/null || echo 0)\n'
        f'count=$((count + 1))\n'
        f'echo "$count" > "{state3}"\n'
        'echo "ktlint violation"\n'
        'exit 1\n',
    )
    ok, output, err = call_gradle(checkout, init_script, cache, ":shared:check", timeout=5.0)
    expect(not ok and "ktlint violation" in output, f"normal failure wrong: ok={ok} output={output!r}")
    expect(state3.read_text().strip() == "1" and err == "", f"normal failure retried: count={state3.read_text()!r} err={err!r}")

    # 4. --offline is forwarded only when requested.
    case4 = tmp / "case4"
    case4.mkdir()
    args4 = case4 / "args"
    checkout, init_script, cache = make_fake_checkout(case4, f'echo "$@" >> "{args4}"\n')
    ok_on, _, _ = call_gradle(checkout, init_script, cache, ":shared:check", offline=False, timeout=5.0)
    ok_off, _, _ = call_gradle(checkout, init_script, cache, ":shared:check", offline=True, timeout=5.0)
    lines4 = args4.read_text().splitlines()
    expect(ok_on and ok_off and len(lines4) == 2, f"offline arg run failed: {lines4}")
    expect("--offline" not in lines4[0].split() and "--offline" in lines4[1].split(),
           f"--offline forwarding wrong: {lines4}")

    # 5. Child process holding stdout is killed with the session on timeout (does not hang 30s and leaves no child alive).
    case5 = tmp / "case5"
    case5.mkdir()
    pids5 = case5 / "child_pids"
    checkout, init_script, cache = make_fake_checkout(
        case5,
        'sleep 30 &\n'
        f'echo "$!" >> "{pids5}"\n'
        'echo "spawning child"\n'
        'wait\n',
    )
    start = time.monotonic()
    ok, output, err = call_gradle(checkout, init_script, cache, ":shared:check", timeout=0.4)
    elapsed = time.monotonic() - start
    expect(not ok and elapsed < 6.0, f"timeout hung on child process: elapsed={elapsed:.2f}s")
    expect("spawning child" in err and "spawning child" in output, f"missing child partial output: err={err!r} output={output!r}")
    child_pids = [int(line) for line in pids5.read_text().splitlines() if line.strip()] if pids5.is_file() else []
    expect(len(child_pids) == 2, f"expected 2 child PIDs from 2 timeout attempts, got {child_pids!r}")
    for pid in child_pids:
        gone = wait_pid_gone(pid)
        if not gone:
            try:
                os.kill(pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
        expect(gone, f"child process {pid} survived timeout")

# 6. parse_args accepts defaults, --offline, positive --timeout, and rejects invalid --timeout.
defaults = ktlint_cache_check.parse_args([])
expect(not defaults.offline and defaults.timeout == ktlint_cache_check.DEFAULT_GRADLE_TIMEOUT, f"defaults wrong: {defaults}")
parsed = ktlint_cache_check.parse_args(["--offline", "--timeout", "12.5"])
expect(parsed.offline and parsed.timeout == 12.5, f"parse_args flags wrong: {parsed}")
for bad in ("0", "-1", "nan", "inf"):
    try:
        with contextlib.redirect_stderr(io.StringIO()):
            ktlint_cache_check.parse_args(["--timeout", bad])
        failures.append(f"parse_args accepted invalid --timeout {bad!r}")
    except SystemExit:
        pass

# 7. android.yml runs ktlint-cache-check.py --offline with timeout-minutes, and runs this self-check.
text = WORKFLOW.read_text()
expect(
    "python3 -I scripts/ci/ktlint-cache-self-check.py" in text,
    "android.yml does not run scripts/ci/ktlint-cache-self-check.py in release and CI tools",
)
match = re.search(r"(?m)^([ \t]+)- name: ktlint with a shared build cache\n((?:\1[ \t]+.*\n)+)", text)
expect(match is not None, "android.yml missing step 'ktlint with a shared build cache'")
if match:
    step = match.group(2)
    timeout_match = re.search(r"(?m)^\s+timeout-minutes:\s*(\d+)\s*$", step)
    expect(
        timeout_match is not None and 1 <= int(timeout_match.group(1)) <= 15,
        f"android.yml ktlint-cache-check step missing reasonable timeout-minutes: {step!r}",
    )
    expect(
        "python3 -I scripts/ci/ktlint-cache-check.py --offline" in step,
        f"android.yml ktlint-cache-check step must pass --offline: {step!r}",
    )

if failures:
    print("ktlint-cache-self-check: FAILED", *failures, sep="\n  ")
    sys.exit(1)
print("ktlint-cache-self-check: ok")
