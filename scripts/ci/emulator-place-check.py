#!/usr/bin/env python3
"""Checks scripts/ci/emulator-place.sh's settle loops (wait_place_map_drawn and wait_route_drawn)
against a fake adb that serves PNG screenshots in turn:

- two consecutive blank shots do not satisfy wait_place_map_drawn until drawn map content (>= 40
  colours, dominant < 0.9) arrives and two consecutive shots are at least 0.97 alike in
  (0.05 0.12 0.95 0.4);
- a first shot without labels followed by two settled shots (0.834 alike between shot 1 and 2,
  matching run 51523426899's place-half vs place-lowest, then 1.000 between shot 2 and 3) retries
  and keeps the settled shot as place-half.png;
- differences outside the compared box are ignored;
- shots that never settle within 30 s (15 retakes of 2 s) fail with "the map did not finish
  drawing", keeping place-half.png and removing place-half-prev.png;
- wait_route_drawn retries every 2 s up to 8 tries until the route's #0b4fb3 pixels appear, and
  fails when they never do;
- emulator-place.sh calls wait_place_map_drawn before the drag, keeps its 0.9 limit after it,
  switches to Walk with the route sheet at the top before tapping a step and checking
  expect_step_view, and pins `"distance": "kilometres"` in its fixture settings.json.

CI: android.yml, build job.

Usage: emulator-place-check.py
"""
import os
import re
import struct
import subprocess
import sys
import tempfile
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
PLACE = HERE / "emulator-place.sh"
LIB = HERE / "emulator-lib.sh"
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


def png_bytes(width, height, blank=False, strip_fraction=0.0, bottom_rgb=None, route_fraction=0.0):
    """Builds an RGB PNG. When blank is False, draws a 60-colour map pattern in the compared box so
    png_stats counts >= 40 colours with dominant < 0.9, then optionally overlays strip_fraction of
    the compared box with accent pixels, bottom_rgb below y=0.40, and route_fraction of the upper
    half in #0b4fb3."""
    box_y1 = int(0.12 * height)
    box_y2 = int(0.40 * height)
    strip_end = box_y1 + int(strip_fraction * (box_y2 - box_y1))
    route_end = int(0.10 * height) + int(route_fraction * int(0.35 * height))
    box_x1 = int(0.05 * width)
    box_x2 = int(0.95 * width)
    palette = [bytes((160 + (i * 7) % 80, 160 + (i * 11) % 80, 160 + (i * 13) % 80)) for i in range(60)]
    blank_px = bytes((240, 240, 240))
    accent = bytes((120, 40, 40))
    route_px = bytes((0x0B, 0x4F, 0xB3))
    bottom_px = bytes(bottom_rgb) if bottom_rgb else blank_px
    raw = bytearray()
    for y in range(height):
        raw.append(0)
        if blank:
            if y < route_end and route_fraction > 0 and y >= int(0.10 * height):
                raw.extend(route_px * width)
            else:
                raw.extend(blank_px * width)
        elif y >= box_y2:
            raw.extend(bottom_px * width)
        elif box_y1 <= y < strip_end:
            raw.extend(blank_px * box_x1)
            raw.extend(accent * (box_x2 - box_x1))
            raw.extend(blank_px * (width - box_x2))
        else:
            row = bytearray()
            for x in range(width):
                row.extend(palette[(x // 2 + y * 3) % len(palette)])
            raw.extend(row)

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(raw))) + chunk(b"IEND", b"")


PLACE_TEXT = PLACE.read_text(encoding="utf-8")


def extract_fn(name):
    m = re.search(rf"{name}\(\) \{{\n.*?\n\}}", PLACE_TEXT, re.DOTALL)
    if not m:
        sys.exit(f"emulator-place.sh is missing {name}()")
    return m.group(0)


WAIT_MAP_FN = extract_fn("wait_place_map_drawn")
WAIT_ROUTE_FN = extract_fn("wait_route_drawn")

FAKE_ADB = r"""#!/usr/bin/env bash
state="$FAKE_ADB_STATE"
case "$*" in
    "exec-out screencap -p")
        n=$(( $(cat "$state/at") + 1 ))
        [ -e "$state/shots/$n.png" ] && echo "$n" > "$state/at"
        cat "$state/shots/$(cat "$state/at").png"
        echo "$n" >> "$state/takes"
        ;;
    "logcat -d"*) ;;
esac
exit 0
"""
FAKE_SLEEP = '#!/usr/bin/env bash\necho "$1" >> "$FAKE_ADB_STATE/sleeps"\n'


def run_fn(fn_def, call_stmt, shots, out_name):
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        (tmp / "bin").mkdir()
        adb = tmp / "bin" / "adb"
        adb.write_text(FAKE_ADB, encoding="utf-8")
        adb.chmod(0o755)
        sleep_bin = tmp / "bin" / "sleep"
        sleep_bin.write_text(FAKE_SLEEP, encoding="utf-8")
        sleep_bin.chmod(0o755)
        state = tmp / "state"
        (state / "shots").mkdir(parents=True)
        for i, data in enumerate(shots, 1):
            (state / "shots" / f"{i}.png").write_bytes(data)
        (state / "at").write_text("0")
        out = tmp / "out"
        out.mkdir()
        env = {**os.environ, "PATH": f"{tmp / 'bin'}:{os.environ['PATH']}", "FAKE_ADB_STATE": str(state)}
        script = f'set -euo pipefail; here="$1"; out="$2"; pkg=to.pubky.maps; source "$3"; {fn_def}; {call_stmt}'
        done = subprocess.run(
            ["bash", "-c", script, "check", str(HERE), str(out), str(LIB)],
            capture_output=True,
            text=True,
            env=env,
            timeout=30,
        )
        takes = (state / "takes").read_text().splitlines() if (state / "takes").exists() else []
        sleeps = (state / "sleeps").read_text().split() if (state / "sleeps").exists() else []
        final_png = (out / f"{out_name}.png").read_bytes() if (out / f"{out_name}.png").exists() else None
        prev_exists = (out / f"{out_name}-prev.png").exists()
        return done.returncode, done.stdout, done.stderr, takes, sleeps, final_png, prev_exists


BLANK = png_bytes(120, 200, blank=True)
BARE = png_bytes(120, 200)
LABELED = png_bytes(120, 200, strip_fraction=0.17)  # ~0.83 alike vs BARE, like run 51523426899
DIFF_OUTSIDE_BOX = png_bytes(120, 200, bottom_rgb=(10, 20, 30))
WITH_ROUTE = png_bytes(120, 200, blank=True, route_fraction=0.05)

# Two blank shots do not settle prematurely; settles once the drawn map appears and repeats.
code, out, err, takes, sleeps, final_png, prev_exists = run_fn(
    WAIT_MAP_FN, "wait_place_map_drawn place-half", [BLANK, BLANK, LABELED, LABELED], "place-half"
)
expect(code == 0 and len(takes) == 4 and sleeps == ["2", "2", "2"],
       f"blank then settled: {(code, len(takes), sleeps)} {out!r} {err!r}")
expect(final_png == LABELED and not prev_exists, "blank then settled did not keep LABELED")

# Already settled: two drawn shots 2 s apart settle on the first retake.
code, out, err, takes, sleeps, final_png, prev_exists = run_fn(
    WAIT_MAP_FN, "wait_place_map_drawn place-half", [LABELED, LABELED], "place-half"
)
expect(code == 0 and (len(takes), sleeps, not prev_exists) == (2, ["2"], True),
       f"already settled: {(code, len(takes), sleeps, prev_exists)}")
expect("map settled after 1 retake(s)" in out and final_png == LABELED, f"already settled output wrong: {out!r}")

# Labels finish drawing between shot 1 and shot 2 (0.83 alike), then shot 3 matches shot 2.
code, out, err, takes, sleeps, final_png, prev_exists = run_fn(
    WAIT_MAP_FN, "wait_place_map_drawn place-half", [BARE, LABELED, LABELED], "place-half"
)
expect(code == 0 and (len(takes), sleeps, not prev_exists) == (3, ["2", "2"], True),
       f"delayed labels: {(code, len(takes), sleeps, prev_exists)}")
expect("map settled after 2 retake(s)" in out and final_png == LABELED, f"delayed labels did not keep settled shot: {out!r}")

# Changes outside the compared box (y >= 0.40, e.g. the sheet) do not block settling.
code, out, err, takes, sleeps, final_png, prev_exists = run_fn(
    WAIT_MAP_FN, "wait_place_map_drawn place-half", [BARE, DIFF_OUTSIDE_BOX], "place-half"
)
expect(code == 0 and len(takes) == 2 and sleeps == ["2"], f"change outside box blocked settling: {(code, len(takes), sleeps)}")

# Never settles within 30 s (15 retakes of 2 s): fails naming the cause, keeps place-half.png, removes prev.
alternating = [BARE if i % 2 == 0 else LABELED for i in range(20)]
code, out, err, takes, sleeps, final_png, prev_exists = run_fn(
    WAIT_MAP_FN, "wait_place_map_drawn place-half", alternating, "place-half"
)
expect(code == 1, f"never settled exited {code}, expected 1")
expect("::error::the map did not finish drawing" in out, f"never settled missing error message: {out!r}")
expect(len(takes) == 16 and sleeps == ["2"] * 15, f"never settled takes/sleeps wrong: {len(takes)}, {sleeps}")
expect(final_png is not None and not prev_exists, f"never settled files wrong: final={final_png is not None}, prev={prev_exists}")

# wait_route_drawn: retries until route colour appears, fails after 8 tries when it never does.
code, out, err, takes, sleeps, _, _ = run_fn(
    WAIT_ROUTE_FN, "wait_route_drawn", [BLANK, BLANK, WITH_ROUTE], "place-directions"
)
expect(code == 0 and len(takes) == 3 and sleeps == ["2", "2", "2"],
       f"route retry: {(code, len(takes), sleeps)} {out!r}")
code, out, err, takes, sleeps, _, _ = run_fn(
    WAIT_ROUTE_FN, "wait_route_drawn", [BLANK] * 10, "place-directions"
)
expect(code == 1 and len(takes) == 8 and "::error::the route is not drawn on the map" in out,
       f"route missing failure: code={code}, takes={len(takes)}, out={out!r}")

# emulator-place.sh wires wait_place_map_drawn before the drag and keeps the 0.9 check after it.
expect("wait_place_map_drawn place-half" in PLACE_TEXT, "emulator-place.sh does not call wait_place_map_drawn place-half")
expect("wait_route_drawn" in PLACE_TEXT, "emulator-place.sh does not call wait_route_drawn")
expect("float(sys.argv[1]) < 0.9" in PLACE_TEXT, "emulator-place.sh did not keep the 0.9 limit")


def check_walk_at_full_step_order(text):
    """Checks that emulator-place.sh raises the route sheet to the top, switches to Walk there so
    its route fit waits on the sheet, and then taps a step and checks expect_step_view."""
    markers = [
        ('the handle did not raise the route sheet to the top', text.find('the handle did not raise the route sheet to the top')),
        ('wait_for "Walk"', text.find('wait_for "Walk"')),
        ('wait_routes 2', text.find('wait_routes 2')),
        ('wait_for "Turn left onto Rudolf-Brun-Brücke."', text.find('wait_for "Turn left onto Rudolf-Brun-Brücke."')),
        ('expect_step_view rudolf-brun', text.find('expect_step_view rudolf-brun')),
    ]
    missing = [name for name, pos in markers if pos < 0]
    if missing:
        return f"missing Walk-at-Full step-fit marker(s): {', '.join(missing)}"
    positions = [pos for _, pos in markers]
    if positions != sorted(positions):
        return f"Walk-at-Full step-fit markers out of order: {[(n, p) for n, p in markers]}"
    return None


if err := check_walk_at_full_step_order(PLACE_TEXT):
    failures.append(err)


def check_metric_distance_setting(text):
    """Checks that emulator-place.sh pins metric units inside its settings.json heredoc."""
    # The number and its unit are joined by a no-break space the script writes as ${nbsp}.
    asks_metric = re.search(r'"[^"]*\b\d+(?:\.\d+)?(?:\s|\$\{nbsp\})*(?:km|m)"', text)
    if not asks_metric:
        return None
    heredoc = re.search(r'cat\s*>\s*"\$out/settings\.json"\s*<<JSON\n(.*?)\nJSON', text, re.DOTALL)
    if not heredoc:
        return 'emulator-place.sh is missing its settings.json heredoc'
    if not re.search(r'"distance"\s*:\s*"kilometres"', heredoc.group(1)):
        return (
            'emulator-place.sh asserts metric route distances without pinning "distance": "kilometres" in settings.json'
        )
    return None


if err := check_metric_distance_setting(PLACE_TEXT):
    failures.append(err)


def check_guided_card_settled_before_empty_map_tap(text):
    """Checks that emulator-place.sh waits for Add stop to settle before tapping empty map."""
    anchor = "# While guiding, a long-press drops a pin"
    start = text.find(anchor)
    scoped = text[start:] if start >= 0 else text
    markers = [
        ('wait_for "Turn left onto Rudolf-Brun-Brücke."', scoped.find('wait_for "Turn left onto Rudolf-Brun-Brücke."')),
        ('wait_settled "Add stop"', scoped.find('wait_settled "Add stop"')),
        ('adb shell input tap 540 1400', scoped.find('adb shell input tap 540 1400')),
        ('wait_gone "Add stop" 20', scoped.find('wait_gone "Add stop" 20')),
    ]
    missing = [name for name, pos in markers if pos < 0]
    if missing:
        return f"missing guided-card settle marker(s): {', '.join(missing)}"
    positions = [pos for _, pos in markers]
    if positions != sorted(positions):
        return f"guided-card settle markers out of order: {[(n, p) for n, p in markers]}"
    return None


if err := check_guided_card_settled_before_empty_map_tap(PLACE_TEXT):
    failures.append(err)

expect(
    check_guided_card_settled_before_empty_map_tap(
        'wait_for "Turn left onto Rudolf-Brun-Brücke."\n'
        'adb shell input tap 540 1400\n'
        'wait_gone "Add stop" 20'
    )
    is not None,
    "check_guided_card_settled_before_empty_map_tap accepted missing wait_settled",
)

# Self-tests for check_walk_at_full_step_order: moving Walk before Full or dropping wait_routes 2 must fail.
expect(
    check_walk_at_full_step_order(
        'wait_for "Walk"\nwait_routes 2\nthe handle did not raise the route sheet to the top\n'
        'wait_for "Turn left onto Rudolf-Brun-Brücke."\nexpect_step_view rudolf-brun'
    ) is not None,
    "check_walk_at_full_step_order accepted Walk before Full",
)
expect(
    check_walk_at_full_step_order(
        'the handle did not raise the route sheet to the top\nwait_for "Walk"\n'
        'wait_for "Turn left onto Rudolf-Brun-Brücke."\nexpect_step_view rudolf-brun'
    ) is not None,
    "check_walk_at_full_step_order accepted missing wait_routes 2",
)
expect(
    check_metric_distance_setting(
        'cat > "$out/settings.json" <<JSON\n{"schemaVersion": 1, "servers": {}}\nJSON\nwait_for "5${nbsp}min${nbsp}· 1.4${nbsp}km"'
    )
    is not None,
    "check_metric_distance_setting accepted missing distance setting",
)
expect(
    check_metric_distance_setting(
        '# "distance": "kilometres" only in a comment\n'
        'cat > "$out/settings.json" <<JSON\n{"schemaVersion": 1, "servers": {}}\nJSON\nwait_for "Step 5 of 9${nbsp}· 330${nbsp}m"'
    )
    is not None,
    "check_metric_distance_setting accepted comment outside settings.json",
)
expect(
    check_metric_distance_setting(
        'cat > "$out/settings.json" <<JSON\n{"schemaVersion": 1, "distance": "kilometres", "servers": {}}\nJSON\n'
        'wait_for "5${nbsp}min${nbsp}· 1.4${nbsp}km"'
    )
    is None,
    "check_metric_distance_setting rejected pinned kilometres setting",
)

if failures:
    print("\n".join(failures))
    sys.exit(1)
print("emulator-place.sh: all settle and Walk-at-Full checks passed")
