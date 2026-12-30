#!/usr/bin/env python3
"""Checks scripts/ci/region_search_timing.py:
- slow-runner failure from run 52692065115 attempt 1 (631 ms first, 558 ms repeated, 12s247ms offline map)
  scales up and passes;
- normal/fast runners stay near the 600 ms base limit;
- search regressions (cold-only, or both passes on a normal runner, or missing index on any runner)
  still fail;
- startup slowdowns alone (slow offline map, fast repeated searches) do not raise the search limit;
- missing / "not reported" offline map draw time falls back to 1.00x (unscaled 600 ms);
- truncated search logs fail clearly;
- CLI reads both files before printing summary lines.

CI: android.yml, build job.

Usage: region-search-timing-check.py
"""
import importlib.util
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT = HERE / "region_search_timing.py"
spec = importlib.util.spec_from_file_location("region_search_timing", SCRIPT)
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)

failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


def make_log(first_ms, second_ms, berlin_ms=400):
    lines = [f"12-30 07:15:36.000 1 1 D PubkyMapsRegionSearch: searched the regions in {ms} ms: 30 places" for ms in first_ms]
    lines += [f"12-30 07:17:36.000 1 1 D PubkyMapsRegionSearch: searched the regions in {ms} ms: 30 places" for ms in second_ms]
    lines.append(f"12-30 07:19:21.000 1 1 D PubkyMapsRegionSearch: searched the regions in {berlin_ms} ms: 30 places")
    return "\n".join(lines) + "\n"


def run_eval(first_med, second_med, offline_str, *, n1=15, n2=15, berlin_ms=400, base_limit=600):
    first = [first_med] * n1
    second = [second_med] * n2
    search_text = make_log(first, second, berlin_ms)
    timings_text = f"online map drawn at zoom 14: 15s0ms\noffline map drawn at zoom 14: {offline_str}\n" if offline_str else ""
    return mod.evaluate(search_text, timings_text, 30, base_limit, n1, n1 + n2)


# 1. Slow runner (run 52692065115 attempt 1): 631 ms first, 558 ms repeated, 12s247ms offline map -> passes with scaled limit.
lines, med, limit, factor = run_eval(631, 558, "12s247ms", n2=16, berlin_ms=737)
expect(1.45 <= factor <= 1.50, f"slow runner factor expected ~1.48, got {factor}")
expect(870 <= limit <= 900, f"slow runner limit expected ~885, got {limit}")
expect(med == 631 and med <= limit, f"slow runner should pass: med={med}, limit={limit}")
expect("runner scale: 1.48x -> limit 885 ms" in lines[-1], f"unexpected scale line: {lines[-1]}")

# 2. Fast runner: factor clamped to 1.00x -> limit stays at 600 ms.
_, med, limit, factor = run_eval(171, 130, "6s906ms")
expect(factor == 1.0 and limit == 600, f"fast runner should stay 1.00x / 600 ms: {factor} / {limit}")

# 3. Normal-slowish passing run (52652206480: 530 ms first, 292 ms repeated, 9s130ms offline) -> passes.
_, med, limit, factor = run_eval(530, 292, "9s130ms", n1=16, n2=16)
expect(factor > 1.0 and med <= limit, f"52652206480 should pass: med={med}, limit={limit}, factor={factor}")

# 4. Search regression on a normal runner (both passes slower, offline unchanged at 8s300ms) -> limit stays 600 ms, fails.
_, med, limit, factor = run_eval(650, 550, "8s300ms")
expect(factor == 1.0 and limit == 600 and med > limit, f"normal-runner search regression must fail: med={med}, limit={limit}")

# 5. Cold-only search regression on a slow runner (offline slow, repeated normal) -> limit stays 600 ms, fails.
_, med, limit, factor = run_eval(650, 275, "12s247ms")
expect(factor == 1.0 and limit == 600 and med > limit, f"cold-only regression must fail: med={med}, limit={limit}")

# 6. Startup regression only (offline slow, repeated normal) does not raise search limit.
_, med, limit, factor = run_eval(620, 275, "16s0ms")
expect(factor == 1.0 and limit == 600 and med > limit, f"startup slowdown must not raise limit: {factor}, {limit}")

# 7. Missing-index regression on the slowest runner exceeds the 1.5x (900 ms) cap -> fails.
_, med, limit, factor = run_eval(1050, 900, "20s0ms")
expect(factor == 1.5 and limit == 900 and med > limit, f"cap failed: med={med}, limit={limit}, factor={factor}")

# 8. "not reported" or absent offline draw time falls back safely to 1.00x / 600 ms.
for missing in ("not reported", "", "bogus"):
    _, med, limit, factor = run_eval(631, 558, missing)
    expect(factor == 1.0 and limit == 600 and med > limit, f"missing offline ({missing!r}) should stay unscaled 600 ms: {factor}/{limit}")

# 9. Duration parsing handles minutes as Android TimeUtils writes them (1m2s3ms -> 62003 ms).
expect(mod.parse_offline_drawn_ms("offline map drawn at zoom 14: 1m2s3ms\n") == 62003, "minute duration parse failed")

# 10. Truncated log fails with TimingError.
try:
    mod.evaluate(make_log([100] * 5, [100] * 5), "", 30, 600, 5, 10)
    expect(False, "truncated log should raise TimingError")
except mod.TimingError:
    pass

# 11. CLI integration: passing slow-runner run and failing regression run.
with tempfile.TemporaryDirectory() as tmp:
    d = Path(tmp)
    search_file = d / "search-times.txt"
    timings_file = d / "timings.txt"
    # Realistic slow-runner data (run 52692065115 attempt 1)
    search_file.write_text(make_log([631] * 15, [558] * 16, 737), encoding="utf-8")
    timings_file.write_text("online map drawn at zoom 14: 29s425ms\noffline map drawn at zoom 14: 12s247ms\n", encoding="utf-8")
    ok = subprocess.run(
        [sys.executable, "-I", str(SCRIPT), str(search_file), str(timings_file), "30", "600", "15", "31"],
        capture_output=True, text=True,
    )
    expect(ok.returncode == 0, f"CLI slow-runner failed ({ok.returncode}): {ok.stderr}")
    expect("offline search runner scale: 1.48x -> limit 885 ms" in ok.stdout, f"CLI stdout missing scale line: {ok.stdout!r}")

    # Same 631 ms with normal offline map draw (8s300ms) -> fails!
    timings_file.write_text("online map drawn at zoom 14: 14s0ms\noffline map drawn at zoom 14: 8s300ms\n", encoding="utf-8")
    bad = subprocess.run(
        [sys.executable, "-I", str(SCRIPT), str(search_file), str(timings_file), "30", "600", "15", "31"],
        capture_output=True, text=True,
    )
    expect(bad.returncode == 1 and "over 600 ms (base 600 ms x 1.00)" in bad.stderr,
           f"CLI normal-runner 631 ms should fail: rc={bad.returncode}, stderr={bad.stderr!r}")

if failures:
    for failure in failures:
        print(f"::error::region-search-timing-check: {failure}")
    sys.exit(1)
print("region-search-timing-check: ok")
