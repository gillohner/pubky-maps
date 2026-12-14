#!/usr/bin/env python3
"""Sums up the startup benchmark (baselineprofile/, StartupBenchmark) as a Markdown table: for each
start, the median time to the first frame and until the map has drawn (fully drawn), with the
fastest and slowest of its runs, what the Baseline Profile saves on each median, and how many of
the starts asked for were read. Fails when no results are found, a start lacks one of the two
times, or Macrobenchmark left out a start (its trace held no "fully drawn"; the table is written
first): the medians would then come from fewer starts than the test asks for.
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
        lines.append(f"| {label}, {read(found[name])} of {found[name].get('repeatIterations', '?')} starts | " + " | ".join(cells) + " |")
    return "\n".join(lines) + "\n"


def read(bench):
    """How many starts have both times: Macrobenchmark leaves out a start a metric is missing in."""
    return min(len(bench["metrics"][metric].get("runs", [])) for metric, _ in METRICS)


def left_out(found):
    """'<test>: <read> of <asked> starts read' for each start that read fewer than it asked for."""
    short = []
    for name, _ in STARTS:
        asked = found[name].get("repeatIterations")
        if asked is not None and read(found[name]) < asked:
            short.append(f"{name}: {read(found[name])} of {asked} starts read")
    return short


def main(argv):
    if len(argv) != 2:
        sys.exit(__doc__)
    try:
        found = results(argv[1])
    except Missing as e:
        sys.exit(f"startup benchmark: {e}")
    print(table(found), end="")
    short = left_out(found)
    if short:
        sys.exit("startup benchmark: Macrobenchmark left out starts (their traces hold no fully drawn): " + "; ".join(short))


if __name__ == "__main__":
    main(sys.argv)
