#!/usr/bin/env python3
"""Checks scripts/ci/startup_benchmark.py on benchmark results as benchmark-macro 1.5 writes them:
both starts are read from any file below the folder, other classes are left out, the table has the
medians, the fastest and slowest run and what the profile saves or adds, and missing results or a
missing time fail.
CI: android.yml, build job.

Usage: startup-benchmark-check.py
"""
import importlib.util
import json
import sys
import tempfile
from pathlib import Path

spec = importlib.util.spec_from_file_location("startup_benchmark", Path(__file__).with_name("startup_benchmark.py"))
startup_benchmark = importlib.util.module_from_spec(spec)
spec.loader.exec_module(startup_benchmark)
failures = []
CLASS = "to.pubky.maps.baselineprofile.StartupBenchmark"


def expect(cond, what):
    if not cond:
        failures.append(what)


def metric(median, low, high, runs=3):
    return {"minimum": low, "maximum": high, "median": median, "coefficientOfVariation": 0.1, "runs": [median] * runs}


def bench(name, initial, full, cls=CLASS):
    metrics = {}
    if initial:
        metrics["timeToInitialDisplayMs"] = metric(*initial)
    if full:
        metrics["timeToFullDisplayMs"] = metric(*full)
    return {"name": name, "params": {}, "className": cls, "metrics": metrics, "sampledMetrics": {}, "repeatIterations": 3}


def write(folder, benches):
    # As AGP leaves it: .../connected/<device>/<package>-benchmarkData.json
    path = Path(folder, "directBenchmarkReleaseAndroidTest", "connected", "Pixel_6(AVD) - 15")
    path.mkdir(parents=True, exist_ok=True)
    (path / "to.pubky.maps.baselineprofile-benchmarkData.json").write_text(
        json.dumps({"context": {"build": {"model": "sdk_gphone64_x86_64"}}, "benchmarks": benches})
    )


def missing(folder):
    try:
        startup_benchmark.results(folder)
    except startup_benchmark.Missing as e:
        return str(e)
    return None


none = bench("startWithoutProfile", (1480.4, 1301.2, 1902.9), (6210.0, 5120.5, 8800.1))
profile = bench("startWithBaselineProfile", (902.6, 850.0, 1200.4), (6500.2, 5000.0, 9000.0))
other = bench("startWithoutProfile", (1.0, 1.0, 1.0), (2.0, 2.0, 2.0), cls="to.pubky.maps.Other")

with tempfile.TemporaryDirectory() as d:
    write(d, [other, profile, none])
    table = startup_benchmark.table(startup_benchmark.results(d))
    lines = table.splitlines()
    expect(len(lines) == 4, f"not a header, a rule and two rows:\n{table}")
    expect(lines[2].startswith("| Without profile"), f"the start without profile is not first:\n{table}")
    expect("1,480 ms (1,301 ms-1,903 ms)" in lines[2], f"no rounded median and range without profile:\n{table}")
    expect("3 runs" in lines[2], f"no number of runs:\n{table}")
    expect("saves 578 ms" in lines[3], f"the first frame's saving is not 1480.4 - 902.6:\n{table}")
    expect("adds 290 ms" in lines[3], f"a slower map drawn is not said to add time:\n{table}")
    expect("saves" not in lines[2] and "adds" not in lines[2], f"the start without profile compares itself:\n{table}")
    expect("1.0" not in table, f"another class's results came in:\n{table}")

with tempfile.TemporaryDirectory() as d:
    expect("startWithoutProfile" in (missing(d) or ""), "no results at all did not fail")
    write(d, [profile, other])
    expect("startWithoutProfile" in (missing(d) or ""), "only another class's start without profile did not fail")
with tempfile.TemporaryDirectory() as d:
    write(d, [none, bench("startWithBaselineProfile", (900.0, 800.0, 1000.0), None)])
    found = missing(d) or ""
    expect("startWithBaselineProfile has no timeToFullDisplayMs" in found, f"a start without fully drawn did not fail: {found!r}")

if failures:
    print("\n".join(failures))
    sys.exit(1)
print("startup-benchmark-check: ok")
