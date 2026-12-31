#!/usr/bin/env python3
"""Evaluates Switzerland offline-search timings from scripts/ci/emulator-regions.sh.

Holds the median of the first-time searches against a base budget scaled by how slow this
runner's emulator is in the same job, measured from two signals together:
- the offline map draw time at zoom 14 in timings.txt (independent of RegionSearch);
- the repeated searches' median in search-times.txt (the same search code on warm caches).

Taking the slower-downward minimum of those two ratios (clamped to [1.0, MAX_RUNNER_FACTOR]) means
the limit only rises above the base budget when both the independent emulator draw and the warm
searches ran slower than the CI median, so:
- a genuinely slow runner scales cleanly up to 1.5x;
- a regression in RegionSearch on a normal runner keeps the offline draw ratio at ~1.0x and still
  fails;
- a startup/rendering slowdown alone keeps the repeated-search ratio at ~1.0x and does not relax
  the search limit;
- a missing-index or multi-second regression still fails even on the slowest runner.

When round 1 exceeds its scaled limit (for instance on an unevenly noisy runner where the repeated
median happened to land low despite high variance), emulator-regions.sh runs the same set once
more in a fresh app process and fails only when both rounds exceed their limits (--check-round
exits 3 on exceedance and 2 on incomplete logs; --retry exits 1 when both rounds exceed).

Checked by scripts/ci/region-search-timing-check.py.

Usage:
  region_search_timing.py <search-times.txt> <timings.txt> <typed> <base-limit-ms> <first-count> <inside-count>
  region_search_timing.py --check-round <search-times.txt> <timings.txt> <typed> <base-limit-ms> <first-count> <inside-count>
  region_search_timing.py --retry <round1-search-times.txt> <typed1> <first1> <inside1> <round2-search-times.txt> <timings.txt> <typed2> <base-limit-ms> <first2> <inside2>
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


def _evaluate_core(
    search_times_text: str,
    timings_text: str,
    typed: int,
    base_limit_ms: int,
    first_count: int,
    inside_count: int,
    *,
    require_outside: bool,
) -> tuple[list[str], int, int, float]:
    """Evaluates search timings; returns (summary_lines, first_median, limit_ms, factor) or raises TimingError."""
    logged = [int(ms) for ms in _SEARCH_TIME.findall(search_times_text)]
    enough = (
        len(logged) > typed and 0 < first_count < inside_count < len(logged)
        if require_outside
        else len(logged) >= typed and 0 < first_count < inside_count <= len(logged)
    )
    if not enough:
        expected = typed + (1 if require_outside else 0)
        raise TimingError(
            f"only {len(logged)} searches of the regions were logged for {expected} expected; see search-times.txt"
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
    ]
    if require_outside:
        lines.append(
            f"offline search from Berlin, outside the regions, for a word in thousands of places: {logged[-1]} ms"
        )
    lines.append(
        f"offline search runner scale: {factor:.2f}x -> limit {limit_ms} ms "
        f"(base {base_limit_ms} ms; repeated {second_median} ms vs {BASELINE_SECOND_MEDIAN_MS} ms, offline map {offline_desc})"
    )
    return lines, first_median, limit_ms, factor


def evaluate_round(
    search_times_text: str,
    timings_text: str,
    typed: int,
    base_limit_ms: int,
    first_count: int,
    inside_count: int,
) -> tuple[list[str], int, int, float]:
    """Evaluates an inside-regions search round before the outside-region Berlin query."""
    return _evaluate_core(
        search_times_text, timings_text, typed, base_limit_ms, first_count, inside_count, require_outside=False
    )


def evaluate(
    search_times_text: str,
    timings_text: str,
    typed: int,
    base_limit_ms: int,
    first_count: int,
    inside_count: int,
) -> tuple[list[str], int, int, float]:
    """Evaluates search timings including the outside-region Berlin query."""
    return _evaluate_core(
        search_times_text, timings_text, typed, base_limit_ms, first_count, inside_count, require_outside=True
    )


def evaluate_retry(
    round1_text: str,
    typed1: int,
    first1: int,
    inside1: int,
    round2_text: str,
    timings_text: str,
    typed2: int,
    base_limit_ms: int,
    first2: int,
    inside2: int,
) -> tuple[bool, tuple[list[str], int, int, float], tuple[list[str], int, int, float]]:
    """Evaluates round 1 and a fresh-process round 2; passes when either round is within its limit."""
    r1 = evaluate_round(round1_text, timings_text, typed1, base_limit_ms, first1, inside1)
    r2 = evaluate(round2_text, timings_text, typed2, base_limit_ms, first2, inside2)
    passed = (r1[1] <= r1[2]) or (r2[1] <= r2[2])
    return passed, r1, r2


def _read_timings(timings_path: Path) -> str:
    return timings_path.read_text(encoding="utf-8", errors="replace") if timings_path.exists() else ""


def main(argv: list[str]) -> int:
    if len(argv) >= 2 and argv[1] == "--check-round":
        if len(argv) != 8:
            print(__doc__, file=sys.stderr)
            return 2
        search_times_text = Path(argv[2]).read_text(encoding="utf-8", errors="replace")
        timings_text = _read_timings(Path(argv[3]))
        typed, base_limit_ms, first_count, inside_count = int(argv[4]), int(argv[5]), int(argv[6]), int(argv[7])
        try:
            lines, first_median, limit_ms, factor = evaluate_round(
                search_times_text, timings_text, typed, base_limit_ms, first_count, inside_count
            )
        except TimingError as err:
            print(err, file=sys.stderr)
            return 2
        for line in lines:
            print(line)
        if first_median > limit_ms:
            print(
                f"round 1 median {first_median} ms exceeded {limit_ms} ms (base {base_limit_ms} ms x {factor:.2f})",
                file=sys.stderr,
            )
            return 3
        return 0

    if len(argv) >= 2 and argv[1] == "--retry":
        if len(argv) != 12:
            sys.exit(__doc__)
        round1_text = Path(argv[2]).read_text(encoding="utf-8", errors="replace")
        typed1, first1, inside1 = int(argv[3]), int(argv[4]), int(argv[5])
        round2_text = Path(argv[6]).read_text(encoding="utf-8", errors="replace")
        timings_text = _read_timings(Path(argv[7]))
        typed2, base_limit_ms, first2, inside2 = int(argv[8]), int(argv[9]), int(argv[10]), int(argv[11])
        try:
            passed, (lines1, med1, limit1, factor1), (lines2, med2, limit2, factor2) = evaluate_retry(
                round1_text, typed1, first1, inside1, round2_text, timings_text, typed2, base_limit_ms, first2, inside2
            )
        except TimingError as err:
            print(err, file=sys.stderr)
            return 1
        for line in lines1:
            print(f"round 1: {line}")
        for line in lines2:
            print(f"round 2: {line}")
        if not passed:
            print(
                f"both rounds exceeded the limit: round 1 took {med1} ms (over {limit1} ms, base {base_limit_ms} ms x {factor1:.2f}); "
                f"round 2 took {med2} ms (over {limit2} ms, base {base_limit_ms} ms x {factor2:.2f})",
                file=sys.stderr,
            )
            return 1
        if med1 > limit1:
            print(f"offline search passed on retry (round 1 {med1} ms > {limit1} ms, round 2 {med2} ms <= {limit2} ms)")
        return 0

    if len(argv) != 7:
        sys.exit(__doc__)
    search_times_path, timings_path = Path(argv[1]), Path(argv[2])
    typed, base_limit_ms, first_count, inside_count = int(argv[3]), int(argv[4]), int(argv[5]), int(argv[6])
    search_times_text = search_times_path.read_text(encoding="utf-8", errors="replace")
    timings_text = _read_timings(timings_path)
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
