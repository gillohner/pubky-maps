#!/usr/bin/env python3
"""The frame timing of the app's paths, from Macrobenchmark's result file (FrameTimingBenchmark in
:baselineprofile, run by scripts/ci/frame-timing.sh). For each path it reads every frame's
frameDurationCpuMs (the UI and render threads' time for the frame) of each iteration, leaves the
first iteration out as warm-up, and prints P50, P90, P99, the longest frame and the frame count as a
Markdown table (the job summary), with each path's baseline beside it.

A path with a baseline (scripts/ci/frame-timing-baseline.json) is gated:
- its P99 is at most 32 ms plus its baseline's P99 spread, the spread counting for 4 ms at most;
- when its baseline P99 is already over 32 ms, its P90 must not be worse than the baseline's by
  more than 30 %, and its P99 neither, if the baseline's P99 is steady (its spread at most 15 % of
  it) and the path drew at least 300 frames in this run or in the baseline's; else its P99 is
  reported, not gated, and the Gate column says why ("P99 unsteady", "P99 thin"). On CI's emulator
  one commit's runs differ by about a quarter between runners (every path at once, P50 too), and an
  unsteady P99 by up to half: with 5 iterations a path has 260 to 1,500 frames, and with fewer than
  300 its P99 is set by its three longest, where one stalled frame decides it.
- for that 30 %, the baseline is scaled by the runner's speed: the median, over the other paths with
  a baseline (at least 3 of them), of their P50 against their baseline's P50, held between 1.0
  and 1.25. A slow runner slows every path at once; a change that slows one path does not move the
  other paths' median. The cost: a change that slows most paths by up to 1.25 times passes on its
  own, and every path slower by more than 1.25 x 1.3 (about 1.6 times) fails. A fast runner is not
  read: a change that speeds up most paths looks like one, and would hold the paths it did not
  touch to a line inside their run-to-run noise.
A path without a baseline is reported, not gated. The longest frame is never gated: CI's emulator
stalls single frames.

With --baseline, prints the baseline of three or more result files of one commit instead (five are
recorded: three can agree by luck): for each
path the median of the runs' P50, P90, P99 and frame count, and the spread (highest minus lowest)
of P90 and P99, each run's value divided by its runner's speed first (the other paths' P50 against
their median P50 over the runs, from at least 3 of them): the 30 % rule scales the baseline by the
runner's speed, so a faster or slower runner among the runs is not the path's own noise. A path
whose P99 is at most 32 ms keeps its plain spread: the 32 ms rule is not scaled.

Exit 0: every gated path is within its gate. 1: a path is over its gate. 2: the result file lacks a
path of the baseline (or of --expect when given), or a path has no frames. Checked by
scripts/ci/frame-timing-check.py.

Usage: frame_timing.py <benchmarkData.json> [<baseline.json>] [--expect <p1,p2,...>] [--map-stats <logcat.txt>]
       frame_timing.py --baseline <benchmarkData.json> <benchmarkData.json> <benchmarkData.json>...
"""
import json
import re
import statistics
import sys

METRIC = "frameDurationCpuMs"
# Two frames of a 60 Hz screen.
LIMIT_MS = 32.0
# How much of a path's run-to-run spread the gate allows for, while the path is under the limit.
MAX_SPREAD_MS = 4.0
# For a path whose baseline is over the limit: the share of the baseline its P90, and a steady P99,
# may get worse by (runs of one commit on different runners differ by about a quarter).
SLOW_SHARE = 0.30
# A baseline P99 whose spread is at most this share of it is steady enough to gate.
STEADY_P99_SHARE = 0.15
# A P99 of fewer frames is set by the path's three longest frames: one stalled frame decides it.
MIN_P99_FRAMES = 300
# The runner's speed is read from at least this many other paths, and counts for at most this factor
# (CI's runners measured 0.8 to 1.4 times a baseline's P50, every path at once; the median of the
# other paths' 0.81 to 1.37). A higher cap would let the app slow down everywhere. It counts for at
# least 1.0: a faster runner is not told apart from a change that speeds up most paths.
MIN_RUNNER_PATHS = 3
MAX_RUNNER_FACTOR = 1.25


class BadResult(Exception):
    """The result file cannot be read as frame timings."""


def percentile(values, share):
    """The share-th percentile (0..100) of values, linear between the two nearest ranks."""
    ordered = sorted(values)
    if not ordered:
        raise BadResult("no frames")
    rank = (len(ordered) - 1) * share / 100
    low = int(rank)
    high = min(low + 1, len(ordered) - 1)
    return ordered[low] + (ordered[high] - ordered[low]) * (rank - low)


def paths(result):
    """{path: its frames' durations in ms}, the first iteration of each path left out."""
    found = {}
    for benchmark in result.get("benchmarks", []):
        name = benchmark.get("name")
        runs = benchmark.get("sampledMetrics", {}).get(METRIC, {}).get("runs")
        if not isinstance(runs, list) or not all(isinstance(run, list) for run in runs):
            raise BadResult(f"{name}: no {METRIC} runs")
        if len(runs) < 2:
            raise BadResult(f"{name}: {len(runs)} iteration(s), need the warm-up and one more")
        frames = [float(ms) for run in runs[1:] for ms in run]
        if not frames:
            raise BadResult(f"{name}: no frames after the warm-up iteration")
        found[name] = frames
    if not found:
        raise BadResult("no benchmarks in the result file")
    return found


def numbers(frames):
    return {
        "p50": percentile(frames, 50),
        "p90": percentile(frames, 90),
        "p99": percentile(frames, 99),
        "longest": max(frames),
        "frames": len(frames),
    }


def baseline_of(results):
    """The baseline of several runs of one commit: medians, and the spread of P90 and P99."""
    per_run = [{name: numbers(frames) for name, frames in paths(result).items()} for result in results]
    names = sorted(set.intersection(*(set(run) for run in per_run)))
    missing = sorted(set.union(*(set(run) for run in per_run)) - set(names))
    if missing:
        raise BadResult(f"not in every run: {', '.join(missing)}")
    medians = {name: {"p50": statistics.median(run[name]["p50"] for run in per_run)} for name in names}
    out = {}
    for name in names:
        # In the time of a runner at the runs' median P50, as the gate's 30 % rule scales the
        # baseline by the runner's speed too; a path under the limit keeps its plain spread, as
        # the 32 ms rule is the same on every runner.
        speeds = [runner_speed(name, run, medians) for run in per_run]
        if statistics.median(run[name]["p99"] for run in per_run) <= LIMIT_MS:
            speeds = [None] * len(per_run)
        speeds = [1.0 if speed is None or speed <= 0 else speed for speed in speeds]
        entry = {}
        for key in ("p50", "p90", "p99"):
            values = [run[name][key] for run in per_run]
            entry[key] = round(statistics.median(values), 1)
            if key != "p50":
                scaled = [value / speed for value, speed in zip(values, speeds)]
                entry[f"spread_{key}"] = round(max(scaled) - min(scaled), 1)
        entry["frames"] = int(statistics.median(run[name]["frames"] for run in per_run))
        out[name] = entry
    return out


def gate(now, base, runner=1.0):
    """Why this path fails against its baseline, the baseline scaled by the runner's speed; None
    when it passes."""
    allowed = min(base["spread_p99"], MAX_SPREAD_MS)
    if base["p99"] <= LIMIT_MS:
        if now["p99"] > LIMIT_MS + allowed:
            return f"P99 {now['p99']:.1f} ms is over {LIMIT_MS:.0f} ms + {allowed:.1f} ms"
        return None
    for key in gated(now, base)[0]:
        held = base[key] * runner
        margin = held * SLOW_SHARE
        if now[key] > held + margin:
            scaled = "" if f"{runner:.2f}" == "1.00" else f" ({base[key]:.1f} ms x {runner:.2f} for this runner)"
            return f"{key.upper()} {now[key]:.1f} ms is worse than the baseline {held:.1f} ms{scaled} by more than {margin:.1f} ms"
    return None


def gated(now, base):
    """(The values gated for a path whose baseline is over the limit, why P99 is not among them or
    None): P90, and P99 when the baseline's is steady and the path drew enough frames, in this run or
    in the baseline's, for P99 to be more than its longest few. The baseline's count keeps P99 gated
    when a slowdown also costs the path frames (its animations are time-bound)."""
    if base["spread_p99"] > base["p99"] * STEADY_P99_SHARE:
        return ("p90",), "P99 unsteady"
    if max(now["frames"], base.get("frames", 0)) < MIN_P99_FRAMES:
        return ("p90",), "P99 thin"
    return ("p90", "p99"), None


def runner_speed(name, measured, baseline):
    """How much slower than the baseline's runner this one is, read from the paths other than name:
    the median of their P50 over their baseline's P50; None with fewer than MIN_RUNNER_PATHS of them."""
    ratios = [
        measured[other]["p50"] / baseline[other]["p50"]
        for other in measured
        if other != name and other in baseline and baseline[other]["p50"] > 0
    ]
    if len(ratios) < MIN_RUNNER_PATHS:
        return None
    return statistics.median(ratios)


def runner_factor(name, measured, baseline):
    """The runner's speed (runner_speed) the gate scales the baseline by: between 1.0 and
    MAX_RUNNER_FACTOR, 1.0 when it cannot be read."""
    speed = runner_speed(name, measured, baseline)
    if speed is None:
        return 1.0
    return min(max(speed, 1.0), MAX_RUNNER_FACTOR)


def parse_map_stats(path):
    """Reads PubkyMapsMapStats JSON lines from logcat [path] into {path_name: stats}."""
    found = {}
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            text = f.read()
    except OSError as e:
        raise BadResult(f"{path}: {e}") from e
    for line in text.splitlines():
        match = re.search(r"PubkyMapsMapStats:\s*(\{.*\})\s*$", line)
        if not match:
            continue
        try:
            entry = json.loads(match.group(1))
        except ValueError as e:
            raise BadResult(f"{path}: invalid PubkyMapsMapStats JSON: {e}") from e
        name = entry.get("path")
        if name:
            found[name] = entry
    return found


def map_stats_lines(map_stats):
    """Markdown table summarizing MapLibre's own frame stats and raster layer counts per path."""
    if not map_stats:
        return []
    lines = [
        "",
        "### MapLibre render timing (MapEvent.FrameRendered; first iteration left out)",
        "",
        "| Path | Raster layers | Map frames | Render P50 / P90 / P99 / Max (ms) | Encode P50 / P90 / P99 (ms) | Draw calls P50 / Max |",
        "| --- | ---: | ---: | --- | --- | --- |",
    ]
    for name in sorted(map_stats):
        entry = map_stats[name]
        lines.append(
            f"| `{name}` | {entry.get('rasterLayers', 0)} | {entry.get('frames', 0)} | "
            f"{entry.get('renderP50', 0.0):.1f} / {entry.get('renderP90', 0.0):.1f} / "
            f"{entry.get('renderP99', 0.0):.1f} / {entry.get('renderMax', 0.0):.1f} | "
            f"{entry.get('encodeP50', 0.0):.1f} / {entry.get('encodeP90', 0.0):.1f} / "
            f"{entry.get('encodeP99', 0.0):.1f} | "
            f"{entry.get('drawCallsP50', 0.0):.1f} / {entry.get('drawCallsMax', 0.0):.1f} |"
        )
    return lines


def report(result, baseline, map_stats=None, expected=None):
    """(Markdown lines, failures, missing paths)."""
    measured = {name: numbers(frames) for name, frames in paths(result).items()}
    lines = [
        "### Frame timing (frameDurationCpuMs, ms; first iteration left out)",
        "",
        "| Path | P50 | P90 | P99 | Longest | Frames | Baseline P50 / P90 / P99 | Runner | Gate |",
        "| --- | ---: | ---: | ---: | ---: | ---: | --- | ---: | --- |",
    ]
    failures = []
    for name in sorted(measured):
        now = measured[name]
        base = baseline.get(name)
        if base is None:
            was, speed, verdict = "none", "", "reported"
        else:
            was = f"{base['p50']:.1f} / {base['p90']:.1f} / {base['p99']:.1f}"
            # The 32 ms rule is not scaled: it is the same for every runner.
            runner = runner_factor(name, measured, baseline) if base["p99"] > LIMIT_MS else 1.0
            speed = f"x{runner:.2f}" if base["p99"] > LIMIT_MS else "-"
            why = gate(now, base, runner)
            if base["p99"] <= LIMIT_MS:
                which = "P99"
            else:
                keys, left_out = gated(now, base)
                which = ", ".join(key.upper() for key in keys) + ("" if left_out is None else f"; {left_out}")
            verdict = f"ok ({which})" if why is None else f"**over**: {why}"
            if why is not None:
                failures.append(f"{name}: {why}")
        lines.append(
            f"| `{name}` | {now['p50']:.1f} | {now['p90']:.1f} | {now['p99']:.1f} | {now['longest']:.1f} |"
            f" {now['frames']} | {was} | {speed} | {verdict} |"
        )
    lines.extend(map_stats_lines(map_stats or {}))
    required = set(baseline) if expected is None else set(expected)
    missing = sorted(required - set(measured))
    return lines, failures, missing


def load(path):
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError) as e:
        raise BadResult(f"{path}: {e}") from e


def main(argv):
    args = list(argv[1:])
    map_stats_path = None
    if "--map-stats" in args:
        idx = args.index("--map-stats")
        if idx + 1 >= len(args):
            print(__doc__, file=sys.stderr)
            return 2
        map_stats_path = args[idx + 1]
        del args[idx : idx + 2]
    expected = None
    while "--expect" in args:
        idx = args.index("--expect")
        if idx + 1 >= len(args):
            print(__doc__, file=sys.stderr)
            return 2
        items = [item.strip() for item in args[idx + 1].split(",") if item.strip()]
        if not items:
            print(__doc__, file=sys.stderr)
            return 2
        expected = (expected or []) + items
        del args[idx : idx + 2]
    try:
        if len(args) >= 1 and args[0] == "--baseline":
            if len(args) < 4 or expected is not None:
                print(__doc__, file=sys.stderr)
                return 2
            print(json.dumps({"paths": baseline_of([load(path) for path in args[1:]])}, indent=2))
            return 0
        if len(args) not in (1, 2):
            print(__doc__, file=sys.stderr)
            return 2
        baseline = load(args[1]).get("paths", {}) if len(args) == 2 else {}
        map_stats = parse_map_stats(map_stats_path) if map_stats_path else {}
        lines, failures, missing = report(load(args[0]), baseline, map_stats=map_stats, expected=expected)
    except BadResult as e:
        print(f"::error::frame timing: {e}")
        return 2
    print("\n".join(lines))
    for failure in failures:
        print(f"::error::frame timing: {failure}")
    if missing:
        print(f"::error::frame timing: no result for {', '.join(missing)}")
        return 2
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
