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
  it); an unsteady P99 is reported, not gated. On CI's emulator one commit's runs differ by about a
  quarter between runners (every path at once, P50 too), and an unsteady P99 by up to half: with 5
  iterations a path has 100 to 850 frames, so its P99 is one of its few longest.
A path without a baseline is reported, not gated. The longest frame is never gated: CI's emulator
stalls single frames.

With --baseline, prints the baseline of three (or more) result files of one commit instead: for each
path the median of the runs' P50, P90 and P99, and the spread (highest minus lowest) of P90 and P99.

Exit 0: every gated path is within its gate. 1: a path is over its gate. 2: the result file lacks a
path of the baseline, or a path has no frames. Checked by scripts/ci/frame-timing-check.py.

Usage: frame_timing.py <benchmarkData.json> [<baseline.json>]
       frame_timing.py --baseline <benchmarkData.json> <benchmarkData.json> <benchmarkData.json>...
"""
import json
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
    out = {}
    for name in names:
        entry = {}
        for key in ("p50", "p90", "p99"):
            values = [run[name][key] for run in per_run]
            entry[key] = round(statistics.median(values), 1)
            if key != "p50":
                entry[f"spread_{key}"] = round(max(values) - min(values), 1)
        out[name] = entry
    return out


def gate(now, base):
    """Why this path fails against its baseline; None when it passes."""
    allowed = min(base["spread_p99"], MAX_SPREAD_MS)
    if base["p99"] <= LIMIT_MS:
        if now["p99"] > LIMIT_MS + allowed:
            return f"P99 {now['p99']:.1f} ms is over {LIMIT_MS:.0f} ms + {allowed:.1f} ms"
        return None
    for key in gated(base):
        margin = base[key] * SLOW_SHARE
        if now[key] > base[key] + margin:
            return f"{key.upper()} {now[key]:.1f} ms is worse than the baseline {base[key]:.1f} ms by more than {margin:.1f} ms"
    return None


def gated(base):
    """The values gated for a path whose baseline is over the limit: P90, and P99 when it is steady."""
    return ("p90", "p99") if base["spread_p99"] <= base["p99"] * STEADY_P99_SHARE else ("p90",)


def report(result, baseline):
    """(Markdown lines, failures, missing paths)."""
    measured = {name: numbers(frames) for name, frames in paths(result).items()}
    lines = [
        "### Frame timing (frameDurationCpuMs, ms; first iteration left out)",
        "",
        "| Path | P50 | P90 | P99 | Longest | Frames | Baseline P50 / P90 / P99 | Gate |",
        "| --- | ---: | ---: | ---: | ---: | ---: | --- | --- |",
    ]
    failures = []
    for name in sorted(measured):
        now = measured[name]
        base = baseline.get(name)
        if base is None:
            was, verdict = "none", "reported"
        else:
            was = f"{base['p50']:.1f} / {base['p90']:.1f} / {base['p99']:.1f}"
            why = gate(now, base)
            which = "P99" if base["p99"] <= LIMIT_MS else ", ".join(key.upper() for key in gated(base))
            verdict = f"ok ({which})" if why is None else f"**over**: {why}"
            if why is not None:
                failures.append(f"{name}: {why}")
        lines.append(
            f"| `{name}` | {now['p50']:.1f} | {now['p90']:.1f} | {now['p99']:.1f} | {now['longest']:.1f} |"
            f" {now['frames']} | {was} | {verdict} |"
        )
    missing = sorted(set(baseline) - set(measured))
    return lines, failures, missing


def load(path):
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError) as e:
        raise BadResult(f"{path}: {e}") from e


def main(argv):
    try:
        if len(argv) >= 2 and argv[1] == "--baseline":
            if len(argv) < 5:
                print(__doc__, file=sys.stderr)
                return 2
            print(json.dumps({"paths": baseline_of([load(path) for path in argv[2:]])}, indent=2))
            return 0
        if len(argv) not in (2, 3):
            print(__doc__, file=sys.stderr)
            return 2
        baseline = load(argv[2]).get("paths", {}) if len(argv) == 3 else {}
        lines, failures, missing = report(load(argv[1]), baseline)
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
