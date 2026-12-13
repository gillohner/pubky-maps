#!/usr/bin/env python3
"""Sums up the startup benchmark (baselineprofile/, StartupBenchmark) as a Markdown table: for each
start, the median time to the first frame and until the map has drawn (fully drawn), with the
fastest and slowest of its runs, and what the Baseline Profile saves on each median.
Fails when no results are found, or a start lacks one of the two times.
CI: baseline-profile.yml, measure job (into the job summary).

Usage: startup_benchmark.py <dir of the connected test's additional output>
"""
import json
import sys
from pathlib import Path

CLASS = "to.pubky.maps.baselineprofile.StartupBenchmark"
METRICS = (("timeToInitialDisplayMs", "First frame"), ("timeToFullDisplayMs", "Map drawn"))
# Test name -> row label, in the table's order. The first is what the profile is compared with.
STARTS = (
    ("startWithoutProfile", "Without profile (first starts after a GitHub install)"),
    ("startWithBaselineProfile", "With the Baseline Profile"),
)


class Missing(Exception):
    pass


def results(out):
    """The StartupBenchmark entries of every benchmarkData.json below `out`, by test name."""
    found = {}
    for path in sorted(Path(out).rglob("*benchmarkData.json")):
        for bench in json.loads(path.read_text()).get("benchmarks", []):
            if bench.get("className") == CLASS:
                found[bench["name"]] = bench
    missing = [name for name, _ in STARTS if name not in found]
    if missing:
        raise Missing(f"no results for {', '.join(missing)} below {out}")
    for name, bench in found.items():
        for metric, _ in METRICS:
            if metric not in bench.get("metrics", {}):
                raise Missing(f"{name} has no {metric} (the map did not report itself drawn?)")
    return found


def ms(value):
    return f"{round(value):,} ms"


def table(found):
    base = found[STARTS[0][0]]["metrics"]
    lines = [
        "| Cold start | " + " | ".join(f"{label}: median (fastest-slowest)" for _, label in METRICS) + " |",
        "| --- |" + " --- |" * len(METRICS),
    ]
    for name, label in STARTS:
        metrics = found[name]["metrics"]
        cells = []
        for metric, _ in METRICS:
            m = metrics[metric]
            cell = f"{ms(m['median'])} ({ms(m['minimum'])}-{ms(m['maximum'])})"
            if name != STARTS[0][0]:
                saved = base[metric]["median"] - m["median"]
                cell += f", {'saves' if saved >= 0 else 'adds'} {ms(abs(saved))}"
            cells.append(cell)
        runs = len(metrics[METRICS[0][0]].get("runs", []))
        lines.append(f"| {label}, {runs} runs | " + " | ".join(cells) + " |")
    return "\n".join(lines) + "\n"


def main(argv):
    if len(argv) != 2:
        sys.exit(__doc__)
    try:
        print(table(results(argv[1])), end="")
    except Missing as e:
        sys.exit(f"startup benchmark: {e}")


if __name__ == "__main__":
    main(sys.argv)
