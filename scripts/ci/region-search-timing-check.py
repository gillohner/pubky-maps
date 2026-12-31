#!/usr/bin/env python3
"""Checks scripts/ci/region_search_timing.py:
- slow-runner failure from run 52692065115 attempt 1 (631 ms first, 558 ms repeated, 12s247ms offline map)
  and #474 (631/558/12s000ms) plus the five green runs scale up and pass on round 1;
- #484 uneven slow-runner exceedance (610 ms first, 254 ms repeated, 11s213ms offline map) triggers
  a fresh-process retry (exit 3 from --check-round) and passes via --retry when round 2 passes;
- search regressions (all first searches x 2 on a normal runner, cold-only on a slow runner, or
  missing index on any runner) fail --check-round and fail --retry when both rounds exceed the limit;
- startup slowdowns alone (slow offline map, fast repeated searches) do not raise the search limit;
- missing / "not reported" offline map draw time falls back to 1.00x (unscaled 600 ms);
- truncated search logs fail clearly (exit 2 from --check-round so bash never retries a bad log);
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

    # 12. The five green runs + #474 row pass round 1 (--check-round exit 0 and standard CLI exit 0).
    for label, first_med, second_med, offline_str in (
        ("green-1", 259, 214, "7s705ms"),
        ("green-2", 641, 524, "10s197ms"),
        ("green-3", 244, 169, "6s828ms"),
        ("green-4", 314, 241, "7s039ms"),
        ("green-5", 483, 384, "9s824ms"),
        ("pr474", 631, 558, "12s000ms"),
    ):
        r_log = d / f"{label}-inside.txt"
        r_full = d / f"{label}-full.txt"
        r_timings = d / f"{label}-timings.txt"
        # Inside-only log (no Berlin search yet) for --check-round:
        r_lines = [f"12-30 07:15:36.000 1 1 D PubkyMapsRegionSearch: searched the regions in {first_med} ms: 30 places" for _ in range(15)]
        r_lines += [f"12-30 07:17:36.000 1 1 D PubkyMapsRegionSearch: searched the regions in {second_med} ms: 30 places" for _ in range(15)]
        r_log.write_text("\n".join(r_lines) + "\n", encoding="utf-8")
        r_full.write_text(make_log([first_med] * 15, [second_med] * 15, 421), encoding="utf-8")
        r_timings.write_text(f"offline map drawn at zoom 14: {offline_str}\n", encoding="utf-8")
        chk = subprocess.run(
            [sys.executable, "-I", str(SCRIPT), "--check-round", str(r_log), str(r_timings), "30", "600", "15", "30"],
            capture_output=True, text=True,
        )
        expect(chk.returncode == 0, f"{label} --check-round should pass (rc={chk.returncode}): {chk.stderr!r}")
        full = subprocess.run(
            [sys.executable, "-I", str(SCRIPT), str(r_full), str(r_timings), "30", "600", "15", "30"],
            capture_output=True, text=True,
        )
        expect(full.returncode == 0, f"{label} standard CLI should pass (rc={full.returncode}): {full.stderr!r}")

    # 13. PR #484 run 52853964322 attempt 1 (610 first / 254 repeated / 11s213ms offline) fails single-round
    # CLI, triggers retry (--check-round rc=3), and passes on --retry when round 2 recovers or scales.
    r484_first = [644, 569, 788, 179, 483, 1207, 113, 192, 720, 9, 610, 674, 674, 34, 636]
    r484_second = [254, 249, 626, 125, 558, 791, 19, 193, 822, 122, 135, 572, 574, 41, 349]
    r484_round1 = d / "r484-round1.txt"
    r484_round1.write_text(
        "\n".join(
            [f"12-30 23:19:44.000 8851 8868 D PubkyMapsRegionSearch: searched the regions in {ms} ms: 30 places"
             for ms in r484_first + r484_second]
        ) + "\n",
        encoding="utf-8",
    )
    r484_full = d / "r484-full.txt"
    r484_full.write_text(make_log(r484_first, r484_second, 541), encoding="utf-8")
    r484_timings = d / "r484-timings.txt"
    r484_timings.write_text("offline map drawn at zoom 14: 11s213ms\n", encoding="utf-8")
    single_484 = subprocess.run(
        [sys.executable, "-I", str(SCRIPT), str(r484_full), str(r484_timings), "30", "600", "15", "30"],
        capture_output=True, text=True,
    )
    expect(single_484.returncode == 1, f"#484 single-round CLI should fail, got {single_484.returncode}")
    chk_484 = subprocess.run(
        [sys.executable, "-I", str(SCRIPT), "--check-round", str(r484_round1), str(r484_timings), "30", "600", "15", "30"],
        capture_output=True, text=True,
    )
    expect(chk_484.returncode == 3, f"#484 round 1 --check-round should exit 3 (retry), got {chk_484.returncode}: {chk_484.stderr!r}")

    for label, r2_first, r2_second in (
        ("r484-recovered", [520] * 15, [250] * 15),
        ("r484-slow-both", [610] * 15, [420] * 15),
    ):
        r2_log = d / f"{label}.txt"
        r2_log.write_text(make_log(r2_first, r2_second, 541), encoding="utf-8")
        res = subprocess.run(
            [
                sys.executable, "-I", str(SCRIPT), "--retry",
                str(r484_round1), "30", "15", "30",
                str(r2_log), str(r484_timings), "30", "600", "15", "30",
            ],
            capture_output=True, text=True,
        )
        expect(res.returncode == 0 and "passed on retry" in res.stdout,
               f"{label} --retry should pass: rc={res.returncode}, out={res.stdout!r}, err={res.stderr!r}")

    # 14. Search slowed on purpose (all first searches x 2 on normal/slow runners) and cold-only
    # regression on slow runner must fail both --check-round and --retry.
    for label, r1_first, r1_second, r2_first, r2_second, offline_str in (
        ("x2-normal-314", [314 * 2] * 15, [241] * 15, [314 * 2] * 15, [241] * 15, "7s039ms"),
        ("x2-normal-483", [483 * 2] * 15, [384] * 15, [483 * 2] * 15, [384] * 15, "9s824ms"),
        ("x2-normal-610", [x * 2 for x in r484_first], r484_second, [x * 2 for x in r484_first], r484_second, "11s213ms"),
        ("cold-only-slow", [650] * 15, [275] * 15, [650] * 15, [275] * 15, "12s247ms"),
    ):
        bad_r1 = d / f"{label}-r1.txt"
        bad_r2 = d / f"{label}-r2.txt"
        bad_timings = d / f"{label}-timings.txt"
        bad_r1.write_text(
            "\n".join(
                [f"12-30 07:15:36.000 1 1 D PubkyMapsRegionSearch: searched the regions in {ms} ms: 30 places"
                 for ms in r1_first + r1_second]
            ) + "\n",
            encoding="utf-8",
        )
        bad_r2.write_text(make_log(r2_first, r2_second, 400), encoding="utf-8")
        bad_timings.write_text(f"offline map drawn at zoom 14: {offline_str}\n", encoding="utf-8")
        chk_bad = subprocess.run(
            [sys.executable, "-I", str(SCRIPT), "--check-round", str(bad_r1), str(bad_timings), "30", "600", "15", "30"],
            capture_output=True, text=True,
        )
        expect(chk_bad.returncode == 3, f"{label} --check-round expected rc=3, got {chk_bad.returncode}")
        res_bad = subprocess.run(
            [
                sys.executable, "-I", str(SCRIPT), "--retry",
                str(bad_r1), "30", "15", "30",
                str(bad_r2), str(bad_timings), "30", "600", "15", "30",
            ],
            capture_output=True, text=True,
        )
        expect(res_bad.returncode == 1 and "both rounds exceeded the limit" in res_bad.stderr,
               f"{label} --retry should fail: rc={res_bad.returncode}, err={res_bad.stderr!r}")

    # 15. Truncated log on --check-round exits 2 (distinct from over-limit exit 1); truncated log on --retry exits 1.
    trunc = d / "trunc.txt"
    trunc.write_text(make_log([100] * 5, [100] * 5), encoding="utf-8")
    chk_trunc = subprocess.run(
        [sys.executable, "-I", str(SCRIPT), "--check-round", str(trunc), str(r484_timings), "30", "600", "5", "10"],
        capture_output=True, text=True,
    )
    expect(chk_trunc.returncode == 2, f"truncated --check-round should exit 2, got {chk_trunc.returncode}")
    retry_trunc = subprocess.run(
        [
            sys.executable, "-I", str(SCRIPT), "--retry",
            str(trunc), "30", "5", "10",
            str(r484_round1), str(r484_timings), "30", "600", "15", "30",
        ],
        capture_output=True, text=True,
    )
    expect(retry_trunc.returncode == 1, f"truncated --retry should exit 1, got {retry_trunc.returncode}")

if failures:
    for failure in failures:
        print(f"::error::region-search-timing-check: {failure}")
    sys.exit(1)
print("region-search-timing-check: ok")
