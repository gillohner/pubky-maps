#!/usr/bin/env python3
"""Checks scripts/ci/core_threads.py on `ps -T` output as Android 15's toybox writes it: the core's
runtime and DHT threads are found (names with spaces too), an app without them passes, and output
with no thread (the app was not running) is no pass.
CI: android.yml, build job.

Usage: core-threads-check.py
"""
import contextlib
import importlib.util
import io
import sys
import tempfile
from pathlib import Path

spec = importlib.util.spec_from_file_location("core_threads", Path(__file__).with_name("core_threads.py"))
core_threads = importlib.util.module_from_spec(spec)
spec.loader.exec_module(core_threads)
failures = []

HEADER = "USER           PID   TID  PPID     VSZ    RSS WCHAN            ADDR S CMD"
ROW = "u0_a209       9509  {tid:>4}   354 15724280 312440 do_epoll_wait       0 S {name}"
APP = ["to.pubky.maps", "RenderThread", "maplibre-compose-render", "DefaultDispatcher-worker-1", "OkHttp TaskRunner"]


def ps(names):
    return "\n".join([HEADER] + [ROW.format(tid=9509 + i, name=name) for i, name in enumerate(names)]) + "\n"


def run(text):
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "threads.txt"
        path.write_text(text)
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            status = core_threads.main(["core_threads.py", str(path)])
        return status, out.getvalue()


def expect(cond, what):
    if not cond:
        failures.append(what)


names = core_threads.thread_names(ps(APP + ["Mainline Dht ac"]))
expect(names[-1] == "Mainline Dht ac", f"a name with spaces is read whole: {names[-1]!r}")
expect(names[0] == "to.pubky.maps", f"the first row is a thread: {names[0]!r}")

status, out = run(ps(APP))
expect(status == 0, f"an app without the core passes: {status} {out!r}")

status, out = run(ps(APP + ["pubky-maps-core", "pubky-maps-core", "Mainline Dht ac"]))
expect(status == 1, f"the core's threads fail: {status}")
expect("Mainline Dht ac, pubky-maps-core" in out, f"the failure names each core thread once: {out!r}")

status, out = run(ps(APP + ["Mainline Dht ac"]))
expect(status == 1 and "Mainline Dht ac" in out, f"the DHT alone fails: {status} {out!r}")

status, _ = run(HEADER + "\n")
expect(status == 2, f"no threads (the app was not running) is no pass: {status}")
status, _ = run("bad pid\n")
expect(status == 2, f"ps refusing the pid is no pass: {status}")
status, _ = run("")
expect(status == 2, f"empty output is no pass: {status}")

if failures:
    print("\n".join(failures))
    sys.exit(1)
print("core_threads.py: ok")
