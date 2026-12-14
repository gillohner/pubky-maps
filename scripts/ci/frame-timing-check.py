#!/usr/bin/env python3
"""Checks scripts/ci/frame_timing.py on result files as Macrobenchmark writes them: the first
iteration is left out, the percentiles are linear between ranks, a path within its gate passes and
one over it fails (both rules: under and over 32 ms at the baseline), a path without a baseline is
only reported, a path of the baseline that did not run or has no frames is an error, and --baseline
gives the medians and spreads of three runs. Also checks the GPS replay's polyline decoding
(scripts/ci/frame_timing_gps.py) on the fixture route, and that the committed baseline file reads.
CI: android.yml, build job.

Usage: frame-timing-check.py
"""
import contextlib
import importlib.util
import io
import json
import sys
import tempfile
from pathlib import Path

here = Path(__file__).parent


def load(name, file):
    spec = importlib.util.spec_from_file_location(name, here / file)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


frame_timing = load("frame_timing", "frame_timing.py")
gps = load("frame_timing_gps", "frame_timing_gps.py")
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


def result(**runs_of):
    """A result file with one benchmark per name, its frames per iteration as given."""
    return {
        "benchmarks": [
            {
                "name": name,
                "className": "to.pubky.maps.baselineprofile.FrameTimingBenchmark",
                "metrics": {"frameCount": {"runs": [len(run) for run in runs]}},
                "sampledMetrics": {"frameDurationCpuMs": {"P50": 0, "P90": 0, "P99": 0, "runs": runs}},
            }
            for name, runs in runs_of.items()
        ]
    }


def run(*args):
    """(exit code, stdout) of frame_timing.py's main."""
    out = io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(io.StringIO()):
        code = frame_timing.main(["frame_timing.py", *args])
    return code, out.getvalue()


# Percentiles: linear between the two nearest ranks.
hundred = [float(i) for i in range(1, 101)]
expect(frame_timing.percentile(hundred, 50) == 50.5, f"P50 of 1..100: {frame_timing.percentile(hundred, 50)}")
expect(abs(frame_timing.percentile(hundred, 99) - 99.01) < 1e-9, f"P99 of 1..100: {frame_timing.percentile(hundred, 99)}")
expect(frame_timing.percentile([7.0], 99) == 7.0, "P99 of one frame")
expect(frame_timing.percentile([3.0, 1.0, 2.0], 50) == 2.0, "the percentile does not sort")

# The first iteration is warm-up: its 500 ms frames count for nothing.
steady = [[500.0] * 10, [8.0] * 50 + [20.0], [8.0] * 50 + [20.0]]
frames = frame_timing.paths(result(mapPan=steady))["mapPan"]
expect(len(frames) == 102 and max(frames) == 20.0, f"warm-up not left out: {len(frames)} frames, longest {max(frames)}")

with tempfile.TemporaryDirectory() as tmp:
    tmp = Path(tmp)

    def write(name, body):
        path = tmp / name
        path.write_text(json.dumps(body), encoding="utf-8")
        return str(path)

    base = {"p50": 8.0, "p90": 12.0, "p99": 20.0, "spread_p90": 1.0, "spread_p99": 6.0}
    baseline = write("baseline.json", {"paths": {"mapPan": base}})

    # Reported, not gated, without a baseline; one long frame in 200 does not fail a path.
    fast = [[9.0] * 10, [8.0] * 99 + [300.0], [8.0] * 100]
    code, out = run(write("fast.json", result(mapPan=fast)))
    expect(code == 0 and "| `mapPan` | 8.0 | 8.0 | 8.0 | 300.0 | 200 | none | reported |" in out, f"no baseline: {code} {out}")
    code, out = run(write("fast.json", result(mapPan=fast)), baseline)
    expect(code == 0 and "8.0 / 12.0 / 20.0 | ok (P99) |" in out, f"within the gate: {code} {out}")

    # P99 at 35.5 ms: within 32 + 4 (the 6 ms spread counts for 4), then over it at 36.5 ms.
    for p99, want in ((35.5, 0), (36.5, 1)):
        slow = [[9.0] * 10, [8.0] * 95 + [p99] * 5]
        code, out = run(write("slow.json", result(mapPan=slow)), baseline)
        expect(code == want, f"P99 {p99} against 32 ms + 4 ms: exit {code}\n{out}")
        expect(("::error::frame timing: mapPan: P99" in out) == (want == 1), f"P99 {p99}: {out}")

    # A baseline already over 32 ms: P90 may be worse by 30 %; a steady P99 (spread at most 15 % of
    # it) too, an unsteady one is not gated.
    steady = {"p50": 20.0, "p90": 40.0, "p99": 60.0, "spread_p90": 2.0, "spread_p99": 9.0}
    steady_file = write("steady.json", {"paths": {"placeSheet": steady}})
    for p90, p99, want in ((51.9, 60.0, 0), (52.5, 60.0, 1), (40.0, 77.9, 0), (40.0, 78.5, 1)):
        runs = [[9.0] * 10, [10.0] * 80 + [p90] * 15 + [p99] * 5]
        code, out = run(write("runs.json", result(placeSheet=runs)), steady_file)
        expect(code == want, f"steady baseline, P90 {p90} P99 {p99}: exit {code}\n{out}")
    expect("ok (P90, P99)" in run(write("runs.json", result(placeSheet=[[9.0] * 10, [10.0] * 80 + [40.0] * 15 + [60.0] * 5])), steady_file)[1], "the table names both gated values")
    unsteady = {"p50": 100.0, "p90": 160.0, "p99": 400.0, "spread_p90": 100.0, "spread_p99": 150.0}
    unsteady_file = write("unsteady.json", {"paths": {"searchOpen": unsteady}})
    for p90, p99, want in ((207.0, 900.0, 0), (209.0, 300.0, 1)):
        runs = [[9.0] * 10, [100.0] * 80 + [p90] * 15 + [p99] * 5]
        code, out = run(write("runs.json", result(searchOpen=runs)), unsteady_file)
        expect(code == want, f"unsteady P99, P90 {p90} P99 {p99}: exit {code}\n{out}")
        if want == 0:
            expect("ok (P90) |" in out, f"the table says only P90 is gated: {out}")

    # A path of the baseline that did not run, a path without frames, a file that is no result.
    code, out = run(write("other.json", result(searchOpen=fast)), baseline)
    expect(code == 2 and "no result for mapPan" in out, f"missing path: {code} {out}")
    code, out = run(write("empty.json", result(mapPan=[[9.0], [], []])), baseline)
    expect(code == 2 and "no frames" in out, f"no frames: {code} {out}")
    code, out = run(write("one.json", result(mapPan=[[9.0]])))
    expect(code == 2, f"one iteration: {code} {out}")
    code, out = run(write("none.json", {"benchmarks": []}))
    expect(code == 2, f"no benchmarks: {code} {out}")
    code, out = run(str(tmp / "absent.json"))
    expect(code == 2, f"no file: {code} {out}")

    # --baseline: the median of three runs, the spread of P90 and P99.
    files = [
        write(f"run{i}.json", result(mapPan=[[9.0], [8.0] * 90 + [p90] * 9 + [p99]]))
        for i, (p90, p99) in enumerate(((12.0, 20.0), (14.0, 26.0), (13.0, 21.0)))
    ]
    code, out = run("--baseline", *files)
    made = json.loads(out)["paths"]["mapPan"] if code == 0 else {}
    expect(made.get("p50") == 8.0, f"baseline P50: {made}")
    # P90 lies a tenth of the way from 8 to the run's 12, 14 or 13; P99 a hundredth from there to its longest.
    expect(made.get("p90") == 8.5 and made.get("spread_p90") == 0.2, f"baseline P90: {made}")
    expect(made.get("p99") == 13.1 and made.get("spread_p99") == 2.0, f"baseline P99: {made}")
    code, _ = run("--baseline", files[0], files[1])
    expect(code == 2, "--baseline took two runs")
    code, out = run("--baseline", files[0], files[1], write("other.json", result(searchOpen=fast)))
    expect(code == 2 and "not in every run" in out, f"--baseline with a path missing in one run: {code} {out}")

# The committed baseline has the numbers the gate reads.
committed = json.loads((here / "frame-timing-baseline.json").read_text(encoding="utf-8"))
for name, entry in committed.get("paths", {}).items():
    expect(set(entry) == {"p50", "p90", "p99", "spread_p90", "spread_p99"}, f"baseline of {name}: {sorted(entry)}")
expect(isinstance(committed.get("paths"), dict), "frame-timing-baseline.json has no paths")

# The GPS replay starts at Zürich HB, on the fixture route.
route = json.loads((here / "../../shared/src/commonTest/fixtures/search/hauptbahnhof-kunsthaus.valhalla.json").read_text(encoding="utf-8"))
points = gps.decode(route["trip"]["legs"][0]["shape"])
expect(len(points) > gps.POINTS, f"the route has {len(points)} points, the replay wants {gps.POINTS}")
expect(abs(points[0][0] - 47.3782) < 0.001 and abs(points[0][1] - 8.5406) < 0.001, f"the route starts at {points[0]}")
expect(gps.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 1e5) == [(38.5, -120.2), (40.7, -120.95), (43.252, -126.453)], "polyline decoding")

if failures:
    for f in failures:
        print("frame_timing check failed:", f)
    sys.exit(1)
print("frame_timing checks passed")
