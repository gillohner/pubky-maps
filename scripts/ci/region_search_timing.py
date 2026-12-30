#!/usr/bin/env python3
"""Evaluates Switzerland offline-search timings from scripts/ci/emulator-regions.sh.

Holds the median of the first-time searches against a base budget scaled by how slow this
runner's emulator is in the same job, measured from two signals together:
- the offline map draw time at zoom 14 in timings.txt (independent of RegionSearch);
- the repeated searches' median in search-times.txt (the same search code on warm caches).

Taking the slower-downward minimum of those two ratios (clamped to [1.0, MAX_RUNNER_FACTOR]) means
the limit only rises above the base budget when both the independent emulator draw and the warm
searches ran slower than the CI median, so:
- a genuinely slow runner (such as run 52692065115 attempt 1) scales cleanly up to 1.5x;
- a regression in RegionSearch on a normal runner keeps the offline draw ratio at ~1.0x and still
  fails;
- a startup/rendering slowdown alone keeps the repeated-search ratio at ~1.0x and does not relax
  the search limit;
- a missing-index or multi-second regression still fails even on the slowest runner.

Checked by scripts/ci/region-search-timing-check.py.

Usage: region_search_timing.py <search-times.txt> <timings.txt> <typed> <base-limit-ms> <first-count> <inside-count>
"""
import importlib.util
import re
import sys
from pathlib import Path

_start_time_spec = importlib.util.spec_from_file_location("start_time", Path(__file__).with_name("start_time.py"))
_start_time = importlib.util.module_from_spec(_start_time_spec)
_start_time_spec.loader.exec_module(_start_time)

# Medians across 22 CI runs (2026-12-29 .. 2026-12-30):
# - repeated searches ("once more"): 275 ms
# - offline map drawn at zoom 14: 8337 ms (21 passing runs: 8280 ms)
BASELINE_SECOND_MEDIAN_MS = 275
BASELINE_OFFLINE_MAP_MS = 8300
MAX_RUNNER_FACTOR = 1.5

_SEARCH_TIME = re.compile(r"searched the regions in (\d+) ms")
_OFFLINE_DRAWN = re.compile(r"^offline map drawn at zoom 14:\s*(.+?)\s*$", re.MULTILINE)


class TimingError(Exception):
    """Raised when logged search timings are incomplete or exceed the budget."""


def parse_offline_drawn_ms(timings_text: str) -> int | None:
    """Returns the offline map draw time in ms from timings.txt, or None when not reported."""
    matches = _OFFLINE_DRAWN.findall(timings_text)
    if not matches:
        return None
    token = matches[-1]
    if token == "not reported":
        return None
    try:
        ms = _start_time.millis(token)
    except ValueError:
        return None
    return ms if ms > 0 else None


def runner_factor(second_median_ms: int, offline_map_ms: int | None) -> float:
    """Runner speed multiplier in [1.0, MAX_RUNNER_FACTOR] from both calibration signals."""
    if offline_map_ms is None or offline_map_ms <= 0:
        return 1.0
    second_ratio = second_median_ms / BASELINE_SECOND_MEDIAN_MS
    offline_ratio = offline_map_ms / BASELINE_OFFLINE_MAP_MS
    return min(max(min(second_ratio, offline_ratio), 1.0), MAX_RUNNER_FACTOR)


def format_stats(times: list[int]) -> str:
    ordered = sorted(times)
    p90 = ordered[min(len(ordered) - 1, int(len(ordered) * 0.9))]
    return f"{len(ordered)} searches, median {ordered[len(ordered) // 2]} ms, 90th percentile {p90} ms, slowest {ordered[-1]} ms"


def evaluate(
    search_times_text: str,
    timings_text: str,
    typed: int,
    base_limit_ms: int,
    first_count: int,
    inside_count: int,
) -> tuple[list[str], int, int, float]:
    """Evaluates search timings; returns (summary_lines, first_median, limit_ms, factor) or raises TimingError."""
    logged = [int(ms) for ms in _SEARCH_TIME.findall(search_times_text)]
    if len(logged) <= typed or not 0 < first_count < inside_count < len(logged):
        raise TimingError(
            f"only {len(logged)} searches of the regions were logged for {typed + 1} typed; see search-times.txt"
        )
    first_times = logged[:first_count]
    second_times = logged[first_count:inside_count]
    first_median = sorted(first_times)[len(first_times) // 2]
    second_median = sorted(second_times)[len(second_times) // 2]
    offline_ms = parse_offline_drawn_ms(timings_text)
    factor = runner_factor(second_median, offline_ms)
    limit_ms = round(base_limit_ms * factor)

    offline_desc = f"{offline_ms} ms vs {BASELINE_OFFLINE_MAP_MS} ms" if offline_ms is not None else "not reported"
    lines = [
        f"offline search in Switzerland's search file, each search for the first time: {format_stats(first_times)}",
        f"offline search in Switzerland's search file, each search once more: {format_stats(second_times)}",
        f"offline search from Berlin, outside the regions, for a word in thousands of places: {logged[-1]} ms",
        f"offline search runner scale: {factor:.2f}x -> limit {limit_ms} ms "
        f"(base {base_limit_ms} ms; repeated {second_median} ms vs {BASELINE_SECOND_MEDIAN_MS} ms, offline map {offline_desc})",
    ]
    return lines, first_median, limit_ms, factor


def main(argv: list[str]) -> int:
    if len(argv) != 7:
        sys.exit(__doc__)
    search_times_path, timings_path = Path(argv[1]), Path(argv[2])
    typed, base_limit_ms, first_count, inside_count = int(argv[3]), int(argv[4]), int(argv[5]), int(argv[6])
    search_times_text = search_times_path.read_text(encoding="utf-8", errors="replace")
    timings_text = timings_path.read_text(encoding="utf-8", errors="replace") if timings_path.exists() else ""
    try:
        lines, first_median, limit_ms, factor = evaluate(
            search_times_text, timings_text, typed, base_limit_ms, first_count, inside_count
        )
    except TimingError as err:
        print(err, file=sys.stderr)
        return 1
    for line in lines:
        print(line)
    if first_median > limit_ms:
        print(
            f"the median of the searches typed for the first time took {first_median} ms, "
            f"over {limit_ms} ms (base {base_limit_ms} ms x {factor:.2f})",
            file=sys.stderr,
        )
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
