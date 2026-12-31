#!/usr/bin/env python3
"""Checks scripts/ci/frame_timing.py on result files as Macrobenchmark writes them: the first
iteration is left out, the percentiles are linear between ranks, a path within its gate passes and
one over it fails (both rules: under and over 32 ms at the baseline), a steady P99 is gated only
from 300 frames in the run or the baseline (the Gate column saying why it is not), the baseline is
scaled by the other paths' median P50 against theirs (from 3 such paths, held between 1.0 and 1.25,
not for the 32 ms rule), a path without a baseline is only reported, a path of the baseline that did
not run or has no frames is an error, and --baseline gives the medians and spreads of three or more runs
(the spreads with each run's runner speed taken out) and their median frame count. Also checks the GPS replay's polyline decoding
(scripts/ci/frame_timing_gps.py) on the fixture route, that the committed baseline file reads, and
that `FrameTimingBenchmark.kt` pins `"distance": "kilometres"` for its metric `ROUTE_SUMMARY`.
CI: android.yml, build job.

Usage: frame-timing-check.py
"""
import contextlib
import importlib.util
import io
import json
import re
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
    expect(code == 0 and "| `mapPan` | 8.0 | 8.0 | 8.0 | 300.0 | 200 | none |  | reported |" in out, f"no baseline: {code} {out}")
    code, out = run(write("fast.json", result(mapPan=fast)), baseline)
    expect(code == 0 and "8.0 / 12.0 / 20.0 | - | ok (P99) |" in out, f"within the gate: {code} {out}")

    # P99 at 35.5 ms: within 32 + 4 (the 6 ms spread counts for 4), then over it at 36.5 ms.
    for p99, want in ((35.5, 0), (36.5, 1)):
        slow = [[9.0] * 10, [8.0] * 95 + [p99] * 5]
        code, out = run(write("slow.json", result(mapPan=slow)), baseline)
        expect(code == want, f"P99 {p99} against 32 ms + 4 ms: exit {code}\n{out}")
        expect(("::error::frame timing: mapPan: P99" in out) == (want == 1), f"P99 {p99}: {out}")

    # A baseline already over 32 ms: P90 may be worse by 30 %; a steady P99 (spread at most 15 % of
    # it) too, over at least 300 frames; an unsteady one is not gated.
    steady = {"p50": 20.0, "p90": 40.0, "p99": 60.0, "spread_p90": 2.0, "spread_p99": 9.0}
    steady_file = write("steady.json", {"paths": {"placeSheet": steady}})
    for p90, p99, want in ((51.9, 60.0, 0), (52.5, 60.0, 1), (40.0, 77.9, 0), (40.0, 78.5, 1)):
        runs = [[9.0] * 10] + [[10.0] * 80 + [p90] * 15 + [p99] * 5] * 3
        code, out = run(write("runs.json", result(placeSheet=runs)), steady_file)
        expect(code == want, f"steady baseline, P90 {p90} P99 {p99}: exit {code}\n{out}")
    many = [[9.0] * 10] + [[10.0] * 80 + [40.0] * 15 + [60.0] * 5] * 3
    expect("ok (P90, P99)" in run(write("runs.json", result(placeSheet=many)), steady_file)[1], "the table names both gated values")
    # Under 300 frames (in the run and in the baseline) a steady P99 is not gated: it is set by the path's three longest frames, which
    # one stalled frame decides (main's mapPan, 111 frames, P99 428 ms against 198, run 49221840557).
    def frames_of(count, longest=500.0):
        """count frames after the warm-up: P90 40 ms, the longest 1 % at longest."""
        top = max(count // 100, 1) + 1
        return [[9.0] * 10, [10.0] * (count - count // 10 - top) + [40.0] * (count // 10) + [longest] * top]

    code, out = run(write("few.json", result(placeSheet=frames_of(100))), steady_file)
    expect(code == 0 and "| 100 | 20.0 / 40.0 / 60.0 | x1.00 | ok (P90; P99 thin) |" in out, f"P99 of 100 frames gated: {code} {out}")
    code, out = run(write("few.json", result(placeSheet=frames_of(299))), steady_file)
    expect(code == 0 and "| 299 |" in out and "ok (P90; P99 thin) |" in out, f"P99 of 299 frames gated: {code} {out}")
    code, out = run(write("few.json", result(placeSheet=frames_of(300))), steady_file)
    expect(code == 1 and "| 300 |" in out and "placeSheet: P99 500.0 ms" in out, f"P99 of 300 frames not gated: {code} {out}")
    # A slowdown that costs frames does not turn its own P99 gate off: the baseline's 300 count too.
    # 299 frames, the longest 10 at 500 ms: P90 40 ms, P99 500 ms.
    stalled = write("stalled.json", result(placeSheet=[[9.0] * 10, [10.0] * 259 + [40.0] * 30 + [500.0] * 10]))
    code, out = run(stalled, write("counted.json", {"paths": {"placeSheet": dict(steady, frames=300)}}))
    expect(code == 1 and "placeSheet: P99 500.0 ms" in out, f"P99 of 299 frames, baseline of 300, not gated: {code} {out}")
    code, out = run(stalled, write("thin.json", {"paths": {"placeSheet": dict(steady, frames=299)}}))
    expect(code == 0 and "| 299 |" in out and "ok (P90; P99 thin) |" in out, f"P99 of 299 frames, baseline of 299, gated: {code} {out}")
    # An unsteady P99 is named as such, whatever the frame count.
    code, out = run(write("runs.json", result(placeSheet=many)), write("unsteady.json", {"paths": {"placeSheet": dict(steady, spread_p99=9.1, frames=900)}}))
    expect(code == 0 and "ok (P90; P99 unsteady) |" in out, f"unsteady P99: {code} {out}")

    # The runner's speed: the other paths' median P50 against their baseline's scales the baseline.
    four = {"p50": 100.0, "p90": 160.0, "p99": 400.0, "spread_p90": 20.0, "spread_p99": 150.0}
    names = ("mapPan", "notices", "placeSheet", "searchOpen")
    four_file = write("four.json", {"paths": {name: four for name in names}})

    def paths_at(slower, notices_p90=None, p90_slower=None, p99=400.0, only=names):
        """Each path's frames at slower times the baseline's P50 (and P90, unless p90_slower says
        otherwise), notices' P90 as given; 400 frames a path, the longest 5 % at p99."""
        runs = {}
        for name in only:
            p90 = 160.0 * (slower if p90_slower is None else p90_slower)
            if name == "notices" and notices_p90 is not None:
                p90 = notices_p90
            runs[name] = [[9.0] * 10] + [[100.0 * slower] * 85 + [p90] * 10 + [p99] * 5] * 4
        return result(**runs)

    def set_runs(body, index, per_iteration):
        body["benchmarks"][index]["sampledMetrics"]["frameDurationCpuMs"]["runs"] = [[9.0] * 10] + [per_iteration] * 4

    # #322's run 49217391177: every path's P50 +14 to 43 %, notices' P90 267.5 against 200.5 (+33 %).
    # A runner 1.2 times slower holds P90 at 160 x 1.2 x 1.3 = 249.6 ms.
    code, out = run(write("slow-runner.json", paths_at(1.2)), four_file)
    expect(code == 0 and out.count("| x1.20 | ok (P90; P99 unsteady) |") == 4, f"a slow runner failed: {code} {out}")
    code, out = run(write("slow-runner.json", paths_at(1.2, 255.0)), four_file)
    expect(code == 1 and "notices: P90 255.0 ms is worse than the baseline 192.0 ms (160.0 ms x 1.20 for this runner)" in out, f"slow runner, slower notices: {code} {out}")
    # The speed is read from P50: the other paths' P90 alone slower moves nothing.
    code, out = run(write("p90-only.json", paths_at(1.0, 210.0, p90_slower=1.3)), four_file)
    expect(code == 1 and out.count("| x1.00 |") == 4, f"runner read from P90: {code} {out}")
    # One path slower alone is not forgiven: its own P50 is not part of its runner's speed. With
    # searchOpen 1.3 times slower, the median of all four would be 1.15 (P90 held at 239 ms); the
    # other three's is 1.0 (208 ms).
    one = paths_at(1.0)
    set_runs(one, 1, [200.0] * 85 + [220.0] * 15)
    set_runs(one, 3, [130.0] * 85 + [160.0] * 15)
    code, out = run(write("one-slow.json", one), four_file)
    expect(code == 1 and "notices: P90 220.0 ms is worse than the baseline 160.0 ms by" in out, f"one slow path: {code} {out}")
    # The runner counts for 1.25 at most: the app 1.7 times as slow everywhere fails.
    code, out = run(write("slower.json", paths_at(1.7)), four_file)
    expect(code == 1 and out.count("| x1.25 | **over**") == 4, f"1.7 times as slow everywhere: {code} {out}")
    # A fast runner is not read: a change that speeds up most paths looks like one. With three paths
    # 25 % faster, notices (untouched, P90 200 ms) stays held to 160 x 1.3 = 208 ms, not to
    # 160 x 0.8 x 1.3 = 166 ms, inside its run-to-run noise (run 49229505584 replayed so: 251.0
    # against 191.7 ms).
    faster = paths_at(0.75)
    set_runs(faster, 1, [100.0] * 85 + [200.0] * 15)
    code, out = run(write("faster.json", faster), four_file)
    expect(code == 0 and out.count("| x1.00 | ok (P90; P99 unsteady) |") == 4, f"a change that speeds up most paths: {code} {out}")
    code, out = run(write("fastest.json", paths_at(0.5, 210.0)), four_file)
    expect(code == 1 and "notices: P90 210.0 ms is worse than the baseline 160.0 ms by" in out, f"runner factor not held at 1.0: {code} {out}")
    # A steady P99 is held to the runner's line too: 560 ms is over 400 x 1.3, within 400 x 1.2 x 1.3.
    steady_four = dict(four, spread_p99=40.0)
    steady_four_file = write("steady-four.json", {"paths": {name: steady_four for name in names}})
    code, out = run(write("steady-slow.json", paths_at(1.2, p99=560.0)), steady_four_file)
    expect(code == 0 and out.count("| x1.20 | ok (P90, P99) |") == 4, f"steady P99 on a slow runner: {code} {out}")
    code, out = run(write("steady-slow.json", paths_at(1.0, p99=560.0)), steady_four_file)
    expect(code == 1 and "P99 560.0 ms" in out, f"steady P99 over the line: {code} {out}")
    # Fewer than 3 other paths with a baseline: the runner is not read.
    three_file = write("three-paths.json", {"paths": {name: four for name in names[:3]}})
    code, out = run(write("three.json", paths_at(1.2, 255.0, only=names[:3])), three_file)
    expect(code == 1 and "| x1.00 | **over**: P90 255.0 ms is worse than the baseline 160.0 ms by" in out, f"runner read from two other paths: {code} {out}")
    # A path without a baseline (mapAlone) is not read for the speed; a baseline P50 of 0 neither.
    alone = paths_at(1.2, only=names + ("mapAlone",))
    set_runs(alone, 4, [500.0] * 100)
    code, out = run(write("alone.json", alone), four_file)
    expect(code == 0 and out.count("| x1.20 | ok (P90; P99 unsteady) |") == 4 and "| none |  | reported |" in out, f"a path without a baseline read: {code} {out}")
    zero_file = write("zero.json", {"paths": {**{name: four for name in names}, "settingsLists": dict(four, p50=0.0)}})
    code, out = run(write("zero-run.json", paths_at(1.2, only=names + ("settingsLists",))), zero_file)
    expect(code == 0 and out.count("| x1.20 |") == 5, f"a baseline P50 of 0: {code} {out}")
    # The 32 ms rule is the same on every runner: P99 36.5 ms fails beside three paths 1.25 times slower.
    under = paths_at(1.25, only=names[1:] + ("mapPan",))
    set_runs(under, 3, [8.0] * 95 + [36.5] * 5)
    under_file = write("under.json", {"paths": {**{name: four for name in names[1:]}, "mapPan": base}})
    code, out = run(write("under-run.json", under), under_file)
    expect(code == 1 and "mapPan: P99 36.5 ms is over 32 ms + 4.0 ms" in out and "| 8.0 / 12.0 / 20.0 | - |" in out, f"32 ms rule scaled: {code} {out}")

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
    expect(made.get("frames") == 100, f"baseline frames: {made}")
    # The frame count is the median of the runs': 100, 140 and 120 frames give 120.
    counts = [write(f"count{i}.json", result(mapPan=[[9.0], [8.0] * count])) for i, count in enumerate((100, 140, 120))]
    code, out = run("--baseline", *counts)
    expect(code == 0 and json.loads(out)["paths"]["mapPan"].get("frames") == 120, f"baseline frame count: {code} {out}")
    # A faster or slower runner among the three is not a path's noise: each run's P90 and P99 count
    # divided by the other paths' median P50 against their median P50 over the runs (main
    # 17d2e258's runs took 1.09, 0.72 and 1.0 times as long). Each path's frames per run: P50 at
    # 80 ms x its P50 factor, P99 at 151.5 ms x its tail factor (a hundredth of the way from 150 to
    # 300). mapPan's own P50 does not move, its tail follows the runner; the third run is the median.
    def paths_by(factors):
        """A result file from {path: (P50 factor, tail factor)}."""
        return result(**{
            name: [[9.0], [base * p50 for base in (80.0,) * 90] + [150.0 * tail] * 9 + [300.0 * tail]]
            for name, (p50, tail) in factors.items()
        })

    others = {"notices": (1.2, 0.8, 1.0), "placeSheet": (1.3, 0.7, 1.0), "searchOpen": (1.1, 0.9, 1.0), "settingsLists": (1.25, 0.6, 1.0)}
    pan_tail = (1.2, 0.8, 1.0)
    speeds = [
        write(f"speed{i}.json", paths_by({"mapPan": (1.0, pan_tail[i])} | {name: (f[i], f[i]) for name, f in others.items()}))
        for i in range(3)
    ]
    code, out = run("--baseline", *speeds)
    pan = json.loads(out)["paths"].get("mapPan", {}) if code == 0 else {}
    # The others' median speed: 1.225, 0.75, 1.0; mapPan's P99 181.8, 121.2, 151.5 -> 148.41, 161.6,
    # 151.5: 13.2 ms. Its own P50 (1.0) would leave 60.6, the first run as the measure 19.3, the
    # others' mean (1.2125) 11.7.
    expect(pan.get("p50") == 80.0 and pan.get("p99") == 151.5, f"baseline of runs on three runners: {pan}")
    expect(pan.get("spread_p99") == 13.2, f"a runner's speed counted as noise: {pan}")
    # A path under 32 ms keeps its plain spread: 12.08 ms x 1.2, 0.8, 1.0 gives 4.8 (divided: 1.1).
    under = [
        write(f"under{i}.json", paths_by({"mapAlone": (0.1, 0.08 * pan_tail[i])} | {name: (f[i], f[i]) for name, f in others.items()}))
        for i in range(3)
    ]
    code, out = run("--baseline", *under)
    alone = json.loads(out)["paths"].get("mapAlone", {}) if code == 0 else {}
    expect(alone.get("p99") == 12.1 and alone.get("spread_p99") == 4.8, f"under 32 ms, the spread divided: {alone}")
    code, _ = run("--baseline", files[0], files[1])
    expect(code == 2, "--baseline took two runs")
    code, out = run("--baseline", files[0], files[1], write("other.json", result(searchOpen=fast)))
    expect(code == 2 and "not in every run" in out, f"--baseline with a path missing in one run: {code} {out}")

    # --map-stats: prints MapLibre render stats and raster layer counts per path.
    logcat = tmp / "logcat.txt"
    logcat.write_text(
        "12-25 11:00:00.000 1000 1000 I PubkyMapsMapStats: "
        + json.dumps({
            "path": "satellitePanLucerne",
            "rasterLayers": 2,
            "frames": 180,
            "renderP50": 1.5,
            "renderP90": 3.2,
            "renderP99": 5.4,
            "renderMax": 9.8,
            "encodeP50": 0.4,
            "encodeP90": 0.9,
            "encodeP99": 1.4,
            "drawCallsP50": 14.0,
            "drawCallsMax": 22.0,
        })
        + "\n",
        encoding="utf-8",
    )
    code, out = run(write("sat.json", result(mapPan=fast)), baseline, "--map-stats", str(logcat))
    expect(
        code == 0
        and "### MapLibre render timing" in out
        and "| `satellitePanLucerne` | 2 | 180 | 1.5 / 3.2 / 5.4 / 9.8 | 0.4 / 0.9 / 1.4 | 14.0 / 22.0 |" in out,
        f"--map-stats table: {code} {out}",
    )
    code, out = run(write("sat2.json", result(mapPan=fast)), baseline, "--map-stats")
    expect(code == 2, f"--map-stats missing argument: {code}")

    # --expect: fails exit 2 when any expected path (including one without a baseline) gave no result,
    # and passes for a reported-only run when all expected unbaselined paths ran.
    code, out = run(write("reported-ok.json", result(layersPanel=fast, streetView=fast)), baseline, "--expect", "layersPanel,streetView")
    expect(code == 0 and "| `layersPanel` |" in out and "| `streetView` |" in out,
           f"--expect reported-only passing run failed: {code} {out}")
    code, out = run(write("reported-miss.json", result(layersPanel=fast)), baseline, "--expect", "layersPanel,streetView")
    expect(code == 2 and "no result for streetView" in out,
           f"--expect missing unbaselined path did not exit 2: {code} {out}")
    code, out = run(write("baselined-miss.json", result(mapPan=fast)), baseline, "--expect", "mapPan,notices")
    expect(code == 2 and "no result for notices" in out,
           f"--expect missing baselined path did not exit 2: {code} {out}")
    code, _ = run(write("empty-expect.json", result(mapPan=fast)), baseline, "--expect", "")
    expect(code == 2, f"--expect empty did not exit 2: {code}")
    code, _ = run(write("missing-arg.json", result(mapPan=fast)), baseline, "--expect")
    expect(code == 2, f"--expect without argument did not exit 2: {code}")
    code, _ = run("--baseline", files[0], files[1], files[2], "--expect", "mapPan")
    expect(code == 2, f"--baseline with --expect did not exit 2: {code}")

# The committed baseline has the numbers the gate reads.
committed = json.loads((here / "frame-timing-baseline.json").read_text(encoding="utf-8"))
for name, entry in committed.get("paths", {}).items():
    expect(set(entry) - {"frames"} == {"p50", "p90", "p99", "spread_p90", "spread_p99"}, f"baseline of {name}: {sorted(entry)}")
expect(isinstance(committed.get("paths"), dict), "frame-timing-baseline.json has no paths")


def parse_benchmark_tests(kt_text):
    """Extracts @Test method names from FrameTimingBenchmark.kt."""
    code = re.sub(r"/\*.*?\*/|//[^\n]*", "", kt_text, flags=re.S)
    return re.findall(r"@Test\s+(?:@\w+(?:\([^)]*\))?\s+)*fun\s+([A-Za-z0-9_]+)\s*\(", code)


def parse_frame_timing_parts(sh_text):
    """Extracts baselined_paths and reported_paths arrays from scripts/ci/frame-timing.sh."""
    parts = {}
    for key in ("baselined", "reported"):
        m = re.search(rf"(?m)^{key}_paths=\(([^)]*)\)", sh_text)
        parts[key] = m.group(1).split() if m else []
    return parts


def check_frame_timing_parts(kt_text, sh_text, yml_text, baseline_paths):
    """Guards against a FrameTimingBenchmark @Test path landing in 0 parts or 2+ parts, or
    splitting baselined paths across runners."""
    problems = []
    tests = parse_benchmark_tests(kt_text)
    if len(tests) != len(set(tests)):
        problems.append(f"FrameTimingBenchmark.kt has duplicate @Test methods: {tests}")
    parts = parse_frame_timing_parts(sh_text)

    ft_job = re.split(r"\n  [a-z-]+:\n", yml_text.split("\n  frame-timing:\n", 1)[1], maxsplit=1)[0]
    m = re.search(r"(?m)^\s*part:\s*\[([^\]]+)\]", ft_job)
    matrix_parts = [p.strip().strip("'\"") for p in m.group(1).split(",") if p.strip()] if m else []
    if matrix_parts != ["baselined", "reported"]:
        problems.append(f"android.yml frame-timing matrix parts unexpected: {matrix_parts}")
    if not re.search(r"(?m)^\s*fail-fast:\s*false\b", ft_job):
        problems.append("android.yml frame-timing strategy missing fail-fast: false")
    if "name: frame-timing-${{ matrix.part }}-api${{ env.API_LEVEL }}" not in ft_job:
        problems.append("android.yml frame-timing artifact name must be unique per part")
    if "bash scripts/ci/frame-timing.sh /tmp/frame-timing --part ${{ matrix.part }}" not in ft_job:
        problems.append("android.yml frame-timing step must pass --part ${{ matrix.part }}")
    build_job = re.split(r"\n  [a-z-]+:\n", yml_text.split("\n  build:\n", 1)[1], maxsplit=1)[0]
    if not any(line.strip() == "python3 -I scripts/ci/frame-timing-check.py" for line in build_job.splitlines()):
        problems.append("android.yml build job does not run scripts/ci/frame-timing-check.py")

    owners = {name: [] for name in tests}
    for part in matrix_parts:
        listed = parts.get(part, [])
        if not listed:
            problems.append(f"frame-timing.sh part {part!r} has no paths")
            continue
        for name in listed:
            if name not in owners:
                problems.append(f"frame-timing.sh part {part!r} names unknown path {name!r}")
            else:
                owners[name].append(part)
    for name, where in sorted(owners.items()):
        if len(where) == 0:
            problems.append(f"FrameTimingBenchmark path {name!r} is in no frame-timing part")
        elif len(where) > 1:
            problems.append(f"FrameTimingBenchmark path {name!r} is in multiple frame-timing parts: {where}")

    baselined_set = set(parts.get("baselined", []))
    for name in sorted(baseline_paths):
        if name not in baselined_set:
            problems.append(f"baselined path {name!r} is not in frame-timing.sh baselined_paths (splitting breaks runner_factor)")
    if len(baselined_set) < frame_timing.MIN_RUNNER_PATHS + 1:
        problems.append(f"baselined part needs at least {frame_timing.MIN_RUNNER_PATHS + 1} paths for runner_factor")
    return problems


root = here.parent.parent
kt_text = (root / "baselineprofile/src/main/kotlin/to/pubky/maps/baselineprofile/FrameTimingBenchmark.kt").read_text(encoding="utf-8")
sh_text = (here / "frame-timing.sh").read_text(encoding="utf-8")
yml_text = (root / ".github/workflows/android.yml").read_text(encoding="utf-8")
baseline_paths = set(committed.get("paths", {}))
failures.extend(check_frame_timing_parts(kt_text, sh_text, yml_text, baseline_paths))

# Guard self-tests on broken copies: path in 0 parts, path in 2 parts, baselined path moved to reported, missing fail-fast.
expect(any("in no frame-timing part" in p for p in check_frame_timing_parts(kt_text + "\n@Test fun extraPath() {}\n", sh_text, yml_text, baseline_paths)),
       "frame-timing part guard passed a @Test path in 0 parts")
broken_dup_sh = sh_text.replace("reported_paths=(layersPanel", "reported_paths=(mapPan layersPanel")
expect(any("multiple frame-timing parts" in p for p in check_frame_timing_parts(kt_text, broken_dup_sh, yml_text, baseline_paths)),
       "frame-timing part guard passed a path in 2 parts")
broken_split_sh = sh_text.replace("baselined_paths=(mapPan ", "baselined_paths=(").replace("reported_paths=(", "reported_paths=(mapPan ")
expect(any("splitting breaks runner_factor" in p for p in check_frame_timing_parts(kt_text, broken_split_sh, yml_text, baseline_paths)),
       "frame-timing part guard passed a baselined path moved to reported")
broken_ff_yml = yml_text.replace("      fail-fast: false\n", "")
expect(any("fail-fast: false" in p for p in check_frame_timing_parts(kt_text, sh_text, broken_ff_yml, baseline_paths)),
       "frame-timing part guard passed missing fail-fast: false")

# The GPS replay starts at Zürich HB, on the fixture route.
route = json.loads((here / "../../shared/src/commonTest/fixtures/search/hauptbahnhof-kunsthaus.valhalla.json").read_text(encoding="utf-8"))
points = gps.decode(route["trip"]["legs"][0]["shape"])
expect(len(points) > gps.POINTS, f"the route has {len(points)} points, the replay wants {gps.POINTS}")
expect(abs(points[0][0] - 47.3782) < 0.001 and abs(points[0][1] - 8.5406) < 0.001, f"the route starts at {points[0]}")
expect(gps.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 1e5) == [(38.5, -120.2), (40.7, -120.95), (43.252, -126.453)], "polyline decoding")


def benchmark_distance_problem(text):
    """Returns a problem if FrameTimingBenchmark asserts metric route distances without pinning kilometres."""
    # The number and its unit are joined by a no-break space the benchmark writes as \u00A0.
    if not re.search(r'"[^"]*\b\d+(?:\.\d+)?(?:\s|\\u00A0)*(?:km|m)"', text):
        return None
    settings = re.search(r'val\s+settings\s*:\s*String\s*=\s*(.*?)\n\s*\}', text, re.DOTALL)
    if not settings:
        return "FrameTimingBenchmark.kt is missing Servers.settings"
    if not re.search(r'"distance"\s*:\s*"kilometres"', settings.group(1)):
        return (
            'FrameTimingBenchmark.kt asserts metric route distances without pinning "distance": "kilometres" '
            "in Servers.settings"
        )
    return None


benchmark_file = here / "../../baselineprofile/src/main/kotlin/to/pubky/maps/baselineprofile/FrameTimingBenchmark.kt"
if err := benchmark_distance_problem(benchmark_file.read_text(encoding="utf-8")):
    failures.append(err)
expect(
    benchmark_distance_problem(
        'val settings: String =\n    """{"schemaVersion": 1, "servers": {}"""\n}\n'
        'const val ROUTE_SUMMARY = "5\\u00A0min\\u00A0· 1.4\\u00A0km"'
    )
    is not None,
    "benchmark_distance_problem accepted missing distance setting",
)
expect(
    benchmark_distance_problem(
        '// "distance": "kilometres"\n'
        'val settings: String =\n    """{"schemaVersion": 1, "servers": {}"""\n}\n'
        'const val ROUTE_SUMMARY = "5\\u00A0min\\u00A0· 1.4\\u00A0km"'
    )
    is not None,
    "benchmark_distance_problem accepted comment outside Servers.settings",
)
expect(
    benchmark_distance_problem(
        'val settings: String =\n    """{"schemaVersion": 1, "distance": "kilometres", "servers": {}"""\n}\n'
        'const val ROUTE_SUMMARY = "5\\u00A0min\\u00A0· 1.4\\u00A0km"'
    )
    is None,
    "benchmark_distance_problem rejected pinned kilometres setting",
)

if failures:
    for f in failures:
        print("frame_timing check failed:", f)
    sys.exit(1)
print("frame_timing checks passed")
