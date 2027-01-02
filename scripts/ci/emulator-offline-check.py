#!/usr/bin/env python3
"""Checks scripts/ci/emulator-offline.sh's Overpass details wait and download-limits assertions, plus
.github/workflows/android.yml wiring:

- wait_ready offline-list 120 runs before wait_for_overpass 15, which runs before the unchanged
  download-limits Python check, with no retry loop around the Python assertion;
- when /overpass is already in $log, wait_for_overpass returns immediately (0 sleeps) and the
  assertion passes;
- when OfflinePlaceDetails logs /overpass asynchronously 3 s (or on the 15 s boundary) after
  wait_ready, wait_for_overpass stops as soon as it sees "path": "/overpass" and the assertion
  passes once;
- when /overpass never arrives within 15 s, wait_for_overpass sleeps 15 times and the single
  assertion run still fails with "0 Overpass queries for the area's place details, not 1";
- a stray "/overpass" outside the JSON "path" field does not end the wait early;
- duplicate /overpass queries and tile-limit violations still fail;
- android.yml runs emulator-offline-check.py in the build job.

CI: android.yml, build job.

Usage: emulator-offline-check.py
"""
import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
OFFLINE = HERE / "emulator-offline.sh"
ANDROID_YML = ROOT / ".github/workflows/android.yml"
failures: list[str] = []


def expect(cond: bool, what: str) -> None:
    if not cond:
        failures.append(what)


OFFLINE_TEXT = OFFLINE.read_text(encoding="utf-8")
YML_TEXT = ANDROID_YML.read_text(encoding="utf-8")

WAIT_FN_MATCH = re.search(r"wait_for_overpass\(\) \{\n.*?\n\}", OFFLINE_TEXT, re.DOTALL)
ASSERT_BLOCK_MATCH = re.search(
    r'python3 -I - "\$log" <<\'PY\' \|\| fail "the download did not keep to the limits"\n.*?\nPY',
    OFFLINE_TEXT,
    re.DOTALL,
)

expect(WAIT_FN_MATCH is not None, "emulator-offline.sh is missing wait_for_overpass()")
expect(ASSERT_BLOCK_MATCH is not None, "emulator-offline.sh is missing the download-limits assertion block")


def check_order_and_single_assertion(text: str) -> str | None:
    markers = [
        ("wait_ready offline-list 120", text.find("wait_ready offline-list 120")),
        ("wait_for_overpass 15", text.find("wait_for_overpass 15")),
        (
            'python3 -I - "$log" <<\'PY\' || fail "the download did not keep to the limits"',
            text.find('python3 -I - "$log" <<\'PY\' || fail "the download did not keep to the limits"'),
        ),
        ('cp "$log" "$out/download.jsonl"', text.find('cp "$log" "$out/download.jsonl"')),
    ]
    missing = [name for name, pos in markers if pos < 0]
    if missing:
        return f"missing marker(s): {', '.join(missing)}"
    positions = [pos for _, pos in markers]
    if positions != sorted(positions):
        return f"markers out of order: {[(n, p) for n, p in markers]}"
    between = text[markers[1][1] : markers[2][1]]
    if re.search(r"^\s*(?:for|while)\b", between, re.MULTILINE):
        return "unexpected loop between wait_for_overpass 15 and the download-limits assertion"
    py_end = text.find("\nPY\n", markers[2][1])
    if py_end < 0 or py_end > markers[3][1]:
        return "could not locate end of download-limits Python block before cp"
    after_py = text[py_end + 4 : markers[3][1]]
    if re.search(r"^\s*(?:for|while|done)\b", after_py, re.MULTILINE):
        return "download-limits assertion must run once without a retry loop"
    return None


if err := check_order_and_single_assertion(OFFLINE_TEXT):
    failures.append(err)

build_tools_match = re.search(r"- name: release and CI tools\n(.*?)(?=\n      - name:|\Z)", YML_TEXT, re.DOTALL)
expect(
    build_tools_match is not None and "python3 -I scripts/ci/emulator-offline-check.py" in build_tools_match.group(1),
    "android.yml build job (release and CI tools) does not run scripts/ci/emulator-offline-check.py",
)

# Self-checks for the structural validator.
expect(
    check_order_and_single_assertion(
        'wait_ready offline-list 120\npython3 -I - "$log" <<\'PY\' || fail "the download did not keep to the limits"\nPY\n'
        'cp "$log" "$out/download.jsonl"'
    )
    is not None,
    "check_order_and_single_assertion accepted missing wait_for_overpass 15",
)
expect(
    check_order_and_single_assertion(
        'wait_ready offline-list 120\npython3 -I - "$log" <<\'PY\' || fail "the download did not keep to the limits"\nPY\n'
        'wait_for_overpass 15\ncp "$log" "$out/download.jsonl"'
    )
    is not None,
    "check_order_and_single_assertion accepted wait_for_overpass 15 after the assertion",
)
expect(
    check_order_and_single_assertion(
        'wait_ready offline-list 120\nwait_for_overpass 15\nfor try in 1 2; do\n'
        'python3 -I - "$log" <<\'PY\' || fail "the download did not keep to the limits"\nPY\n'
        'done\ncp "$log" "$out/download.jsonl"'
    )
    is not None,
    "check_order_and_single_assertion accepted a retry loop around the assertion",
)

TILE_1 = json.dumps({"path": "/tiles/1/14/8580/5737.pbf", "ua": "PubkyMaps/0.1.0", "open": 2})
TILE_2 = json.dumps({"path": "/tiles/1/14/8581/5737.pbf", "ua": "PubkyMaps/0.1.0", "open": 4})
OVERPASS_LINE = json.dumps(
    {
        "path": "/overpass",
        "ua": "PubkyMaps/0.1.0",
        "query": '[out:csv(::type,::id,"opening_hours","phone","payment:lightning","wikipedia","wikidata","wikivoyage")][bbox:47.37,8.53,47.38,8.55];nwr;make end;out;',
    }
)


def run_overpass_wait_and_assert(initial_lines: list[str], delayed_line: str | None = None, arrive_on_sleep: int = 0):
    assert WAIT_FN_MATCH is not None and ASSERT_BLOCK_MATCH is not None
    with tempfile.TemporaryDirectory() as tmp:
        tmp_path = Path(tmp)
        log = tmp_path / "requests.jsonl"
        log.write_text("\n".join(initial_lines) + ("\n" if initial_lines else ""), encoding="utf-8")
        sleeps_file = tmp_path / "sleeps"
        delayed_file = tmp_path / "delayed.jsonl"
        if delayed_line is not None:
            delayed_file.write_text(delayed_line + "\n", encoding="utf-8")
        bash_sleep = (
            'sleep() { echo "$1" >> "$FAKE_STATE/sleeps"; '
            'case "$1" in ""|*[!0-9]*) ;; *) SECONDS=$((SECONDS + $1)) ;; esac; '
            'n=$(wc -l < "$FAKE_STATE/sleeps"); '
            'if [ "${ARRIVE_ON_SLEEP:-0}" -gt 0 ] && [ "$n" -eq "$ARRIVE_ON_SLEEP" ] && [ -e "$FAKE_STATE/delayed.jsonl" ]; then '
            'cat "$FAKE_STATE/delayed.jsonl" >> "$log"; fi; }; '
        )
        script = (
            'set -euo pipefail; '
            'fail() { echo "::error::$*"; exit 1; }; '
            f"{bash_sleep}"
            f"{WAIT_FN_MATCH.group(0)}\n"
            "wait_for_overpass 15\n"
            f"{ASSERT_BLOCK_MATCH.group(0)}\n"
        )
        env = {
            **os.environ,
            "FAKE_STATE": str(tmp_path),
            "ARRIVE_ON_SLEEP": str(arrive_on_sleep),
            "log": str(log),
        }
        res = subprocess.run(
            ["bash", "-c", script],
            capture_output=True,
            text=True,
            env=env,
            timeout=15,
        )
        sleeps = sleeps_file.read_text(encoding="utf-8").split() if sleeps_file.exists() else []
        return res.returncode, res.stdout, res.stderr, sleeps


if WAIT_FN_MATCH and ASSERT_BLOCK_MATCH:
    # 1. /overpass already logged before wait_for_overpass runs: 0 sleeps and passes.
    rc, out, err, sleeps = run_overpass_wait_and_assert([TILE_1, TILE_2, OVERPASS_LINE])
    expect(
        rc == 0 and sleeps == [] and "one Overpass query for the place details" in out,
        f"already-present overpass failed: rc={rc} sleeps={sleeps} out={out!r} err={err!r}",
    )

    # 2. /overpass arrives asynchronously 3 s after wait_ready: stops at 3 sleeps and passes.
    rc, out, err, sleeps = run_overpass_wait_and_assert([TILE_1, TILE_2], OVERPASS_LINE, arrive_on_sleep=3)
    expect(
        rc == 0 and sleeps == ["1", "1", "1"] and "one Overpass query for the place details" in out,
        f"delayed (3 s) overpass failed: rc={rc} sleeps={sleeps} out={out!r} err={err!r}",
    )

    # 3. /overpass arrives on the 15th sleep (t = 15 boundary): caught before returning and passes.
    rc, out, err, sleeps = run_overpass_wait_and_assert([TILE_1, TILE_2], OVERPASS_LINE, arrive_on_sleep=15)
    expect(
        rc == 0 and sleeps == ["1"] * 15 and "one Overpass query for the place details" in out,
        f"boundary (15 s) overpass failed: rc={rc} sleeps={sleeps} out={out!r} err={err!r}",
    )

    # 4. /overpass never arrives: sleeps 15 times, then the single assertion fails with 0 Overpass queries.
    rc, out, err, sleeps = run_overpass_wait_and_assert([TILE_1, TILE_2], OVERPASS_LINE, arrive_on_sleep=16)
    expect(
        rc == 1
        and sleeps == ["1"] * 15
        and "0 Overpass queries for the area's place details, not 1" in err
        and "::error::the download did not keep to the limits" in out,
        f"missing overpass did not fail cleanly: rc={rc} sleeps={sleeps} out={out!r} err={err!r}",
    )

    # 5. A request whose query text mentions /overpass without "path": "/overpass" does not end the wait early.
    decoy = json.dumps({"path": "/tiles/1/14/8580/5737.pbf", "ua": "PubkyMaps/0.1.0", "open": 1, "query": "/overpass"})
    rc, out, err, sleeps = run_overpass_wait_and_assert([decoy, TILE_2], OVERPASS_LINE, arrive_on_sleep=2)
    expect(
        rc == 0 and sleeps == ["1", "1"],
        f"decoy /overpass ended wait early: rc={rc} sleeps={sleeps} out={out!r} err={err!r}",
    )

    # 6. Duplicate /overpass queries still fail the assertion.
    rc, out, err, sleeps = run_overpass_wait_and_assert([TILE_1, TILE_2, OVERPASS_LINE, OVERPASS_LINE])
    expect(
        rc == 1 and "2 Overpass queries for the area's place details, not 1" in err,
        f"duplicate overpass queries did not fail: rc={rc} err={err!r}",
    )

    # 7. Tile-limit violation still fails even when /overpass is present.
    over_open = json.dumps({"path": "/tiles/1/14/8582/5737.pbf", "ua": "PubkyMaps/0.1.0", "open": 5})
    rc, out, err, _ = run_overpass_wait_and_assert([TILE_1, over_open, OVERPASS_LINE])
    expect(
        rc == 1 and "5 tile requests at once" in err,
        f"tile concurrency violation did not fail: rc={rc} err={err!r}",
    )

if failures:
    for failure in failures:
        print(f"FAIL: {failure}")
    sys.exit(1)
print("emulator-offline.sh: all Overpass wait and download-limit checks passed")
