#!/usr/bin/env python3
"""Checks that sourcing scripts/ci/emulator-lib.sh hides other apps' "isn't responding" dialogs
(hide_error_dialogs) and that check_no_crash and fail read this app's own ANR from the log; and how
it reads the screen when such a dialog covers it anyway, against a fake adb that serves uiautomator
dumps in turn (excerpts of real ones from the CI emulator, API 35). Another app's dialog is
dismissed with "Wait" and the screen read again, so checked_of on a dump_ui read sees the app's
switch, not the dialog; a failed read right after a dismissal is read again; at most 3 reads, 1 s
apart; this app's own dialog fails the read, and a wait there. Every `$(dump_ui ...)` read in
`scripts/ci/*.sh` is a whole `name=$(dump_ui ...) || exit 1` line, and every `$(...)` call to
a wrapper that reads `dump_ui` (`wait_for`, `scroll_to`, `wait_ready`, `wait_for_start`,
`tap_to`, ...) is a whole `name=$(...) || fail|exit 1` line without `local` (optional waits run in
the main shell as `if wait_for ... > "$out/xy"; then ...`), as a read inside another command's
arguments only ends that command substitution on this app's own dialog: a check that a node does
not show would then pass. A fail inside `$(wait_for ...)` and the caller's `|| fail` both print
their error line, the app's last log lines once. tap_to taps a row again on the first read that shows it after a read
dismissed such a dialog and the page did not open, once per dismissal, where the row is then, and
never when no dialog came or the page opened behind it; layer_switch raises the half-height layers panel
once and scrolls to a row that is still below the edge; every other tap in scripts/ci/*.sh says why
it is not one. The first check of each screenshot emulator-pubky-pois.sh's open_at takes goes
through its again, which takes the screenshot again while the check fails.
CI: android.yml, build job.

Usage: emulator-lib-check.py
"""
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

LIB = Path(__file__).resolve().with_name("emulator-lib.sh")
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


def node(text, cls, pkg, bounds, checkable="false", checked="false", children=""):
    return (f'<node index="0" text="{text}" resource-id="" class="{cls}" package="{pkg}" content-desc="" '
            f'checkable="{checkable}" checked="{checked}" clickable="{checkable}" enabled="true" focusable="false" '
            f'focused="false" scrollable="false" long-clickable="false" password="false" selected="false" '
            f'bounds="{bounds}">{children}</node>')


def hierarchy(*nodes):
    return "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">" + "".join(nodes) + "</hierarchy>"


def anr(app):
    """The dialog of app over Settings, as the API 35 emulator dumps it: only the dialog's nodes."""
    return hierarchy(node("", "android.widget.FrameLayout", "android", "[28,979][1052,1485]", children=(
        node(f"{app} isn't responding", "android.widget.TextView", "android", "[133,1068][947,1131]")
        + node("Close app", "android.widget.Button", "android", "[70,1170][1010,1296]")
        + node("Wait", "android.widget.Button", "android", "[70,1296][1010,1422]"))))


# Simplified Settings dump with "Zoom buttons" on: the text sits in the checkable switch row.
SETTINGS = hierarchy(node("", "android.view.View", "to.pubky.maps", "[0,0][1080,2400]", children=(
    node("Settings", "android.widget.TextView", "to.pubky.maps", "[148,175][356,249]")
    + node("", "android.view.View", "to.pubky.maps", "[0,2338][1080,2400]", "true", "true", children=(
        node("Zoom buttons", "android.widget.TextView", "to.pubky.maps", "[42,2370][388,2400]"))))))
# Simplified layers panel dump with "Street view" off: emulator-smoke.sh reads this switch with checked_of.
LAYERS = hierarchy(node("", "android.view.View", "to.pubky.maps", "[0,900][1080,2400]", children=(
    node("On the map", "android.widget.TextView", "to.pubky.maps", "[42,1300][350,1360]")
    + node("", "android.view.View", "to.pubky.maps", "[720,1400][1038,1620]", "true", "false", children=(
        node("Street view", "android.widget.TextView", "to.pubky.maps", "[740,1540][1018,1600]"))))))
WAIT_CENTRE = "540 1359"

# A fake adb: "shell uiautomator dump" moves to the next screen (screens/1, 2, ...; the last one
# stays), "exec-out cat" prints it ("" stands for a failed dump: cat's error, which exec-out passes on
# as output), "shell input tap" is logged, "logcat -d" and its system buffer print the run's log
# (ActivityManager's lines are there), as does "logcat -d -s" (unfiltered), "logcat -c" empties the log
# unless state/clears_ignored still counts down, everything else does nothing; every call is logged.
# A fake sleep logs its seconds.
FAKE_ADB = r"""#!/usr/bin/env bash
state="$FAKE_ADB_STATE"
echo "$*" >> "$state/calls"
if [ -e "$state/no_device" ]; then
    case "$*" in
        "get-state") echo "error: no devices/emulators found" >&2; exit 1 ;;
        "logcat -d"*) echo "- waiting for device -" >&2; sleep 30; exit 1 ;;
    esac
    exit 0
fi
case "$*" in
    "logcat -d" | "logcat -d -b system" | "logcat -d -s "*) cat "$state/logcat" ;;
    "logcat -c")
        ignored=$(cat "$state/clears_ignored")
        if [ "$ignored" -gt 0 ]; then echo $((ignored - 1)) > "$state/clears_ignored"; else : > "$state/logcat"; fi ;;
    "shell uiautomator dump"*)
        n=$(( $(cat "$state/at") + 1 ))
        [ -e "$state/screens/$n" ] && echo "$n" > "$state/at"
        echo "$n" >> "$state/dumps" ;;
    "exec-out cat /sdcard/ui.xml")
        screen="$state/screens/$(cat "$state/at")"
        if [ -s "$screen" ]; then cat "$screen"; else echo "cat: /sdcard/ui.xml: No such file or directory"; fi ;;
    "shell input tap"*) echo "$4 $5" >> "$state/taps" ;;
esac
exit 0
"""
FAKE_SLEEP = '#!/usr/bin/env bash\necho "$1" >> "$FAKE_ADB_STATE/sleeps"\n'


calls = []  # the adb calls of the last run


def run(screens, script, logcat="", no_device=False, clears_ignored=0):
    """Runs bash script (with emulator-lib.sh sourced) against adb serving screens in turn and logcat
    as its log, the first clears_ignored `logcat -c` leaving it as it was; returns (exit status, stdout, stderr, the number of dumps taken, the taps, the sleeps)."""
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        (tmp / "bin").mkdir()
        adb = tmp / "bin" / "adb"
        adb.write_text(FAKE_ADB)
        adb.chmod(0o755)
        (tmp / "bin" / "sleep").write_text(FAKE_SLEEP)
        (tmp / "bin" / "sleep").chmod(0o755)
        state = tmp / "state"
        (state / "screens").mkdir(parents=True)
        for i, screen in enumerate(screens, 1):
            (state / "screens" / str(i)).write_text(screen)
        (state / "at").write_text("0")
        (state / "logcat").write_text(logcat)
        (state / "clears_ignored").write_text(str(clears_ignored))
        if no_device:
            (state / "no_device").write_text("1")
        (tmp / "out").mkdir()
        env = {**os.environ, "PATH": f"{tmp / 'bin'}:{os.environ['PATH']}", "FAKE_ADB_STATE": str(state)}
        # Advance bash's SECONDS on integer sleeps so deadline loops finish immediately without waiting real wall-clock seconds.
        bash_sleep = (
            'sleep() { echo "$1" >> "$FAKE_ADB_STATE/sleeps"; '
            'case "$1" in ""|*[!0-9]*) ;; *) SECONDS=$((SECONDS + $1)) ;; esac; }; '
        )
        done = subprocess.run(
            ["bash", "-c", f'set -euo pipefail; {bash_sleep}out="$1"; pkg=to.pubky.maps; source "$2"; {script}', "check", str(tmp / "out"), str(LIB)],
            capture_output=True, text=True, env=env, timeout=10 if no_device else 60)
        dumps = len((state / "dumps").read_text().split()) if (state / "dumps").exists() else 0
        taps = (state / "taps").read_text().splitlines() if (state / "taps").exists() else []
        sleeps = (state / "sleeps").read_text().split() if (state / "sleeps").exists() else []
        calls[:] = (state / "calls").read_text().splitlines() if (state / "calls").exists() else []
        return done.returncode, done.stdout.strip(), done.stderr, dumps, taps, sleeps


READ_SWITCH = 'checked_of "$(dump_ui zoom-before)" "Zoom buttons"'

# The flake: Pixel Launcher's dialog over Settings, then Settings.
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pixel Launcher"), SETTINGS], READ_SWITCH)
expect((status, stdout) == (0, "true"), f"a launcher ANR over Settings: switch read {stdout!r} (exit {status}), not 'true'; {stderr}")
expect(taps == [WAIT_CENTRE], f"a launcher ANR: taps {taps}, not one on Wait")
expect(dumps == 2, f"a launcher ANR: {dumps} dumps, not 2")
expect("dismissing an ANR dialog of Pixel Launcher" in stderr, f"a launcher ANR: not logged on stderr: {stderr!r}")

# No dialog: one read, no tap.
status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], READ_SWITCH)
expect((status, stdout, dumps, taps) == (0, "true", 1, []), f"no dialog: {(status, stdout, dumps, taps)}, not one read of 'true'; {stderr}")

# The dialog going away: a failed read after the dismissal is read again.
status, stdout, stderr, dumps, taps, sleeps = run([anr("System UI"), "", SETTINGS], READ_SWITCH)
expect((status, stdout, dumps, taps) == (0, "true", 3, [WAIT_CENTRE]),
       f"a failed read after a dismissal: {(status, stdout, dumps, taps)}, not 'true' on the third read; {stderr}")

# A failed read with no dialog before it is not read again (a caller's wait reads again itself).
status, stdout, stderr, dumps, taps, sleeps = run(["", SETTINGS], 'f=$(dump_ui failed); grep -q "<hierarchy" "$f" && echo read || echo failed')
expect((stdout, dumps, sleeps) == ("failed", 1, []), f"a failed read without a dialog: {stdout!r} after {dumps} dumps and sleeps {sleeps}, not 'failed' after 1")

# A dialog that stays: 3 reads, each dismissed, then the dump holds the dialog (the caller's check fails).
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pixel Launcher")], READ_SWITCH)
expect(status != 0 and stdout == "", f"a dialog that stays: switch read {stdout!r} (exit {status}), not a failure")
expect((dumps, taps) == (3, [WAIT_CENTRE] * 3), f"a dialog that stays: {dumps} dumps and taps {taps}, not 3 of each")
expect(sleeps == ["1", "1"], f"a dialog that stays: sleeps {sleeps}, not 1 s between reads and none after the last")

# This app's own dialog: no tap, the read fails and names it.
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pubky Maps"), SETTINGS], READ_SWITCH)
expect(status != 0 and stdout == "" and taps == [], f"our own ANR: {(status, stdout, taps)}, not a failed read without a tap")
expect("::error::Pubky Maps is not responding (ANR)" in stderr, f"our own ANR not named: {stderr!r}")

# wait_for reads through another app's dialog too (it no longer dismisses one itself).
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pixel Launcher"), SETTINGS], 'wait_for "Zoom buttons" 10')
expect((status, stdout, taps) == (0, "215 2385", [WAIT_CENTRE]), f"wait_for through a dialog: {(status, stdout, taps)}; {stderr}")

# Layers panel "Street view" switch off, also read through another app's dialog.
status, stdout, stderr, dumps, taps, sleeps = run(
    [anr("Pixel Launcher"), LAYERS], 'checked_of "$(dump_ui layers-false)" "Street view"')
expect((status, stdout, dumps, taps) == (0, "false", 2, [WAIT_CENTRE]),
       f"layers Street view switch through a dialog: {(status, stdout, dumps, taps)}; {stderr}")

# The layers panel opens over half the screen, its second row below the edge and so not in the dump; one tap
# on its handle raises it. open_layers taps the handle once, layer_row finds the row, layer_switch does both.
MAP_WITH_LAYERS = hierarchy(node("Map layers", "android.view.View", "to.pubky.maps", "[944,2043][1007,2106]"))


def panel(top, *rows, checked="false"):
    """The panel with its handle at top; each row is a (name, label top) switch."""
    return hierarchy(node("Drag handle", "android.view.View", "to.pubky.maps", f"[0,{top}][1080,{top + 126}]")
                     + node("On the map", "android.widget.TextView", "to.pubky.maps", f"[63,{top + 708}][285,{top + 771}]")
                     + "".join(node("", "android.view.View", "to.pubky.maps", f"[63,{y - 170}][277,{y + 52}]", "true", checked,
                                    children=node(name, "android.widget.TextView", "to.pubky.maps", f"[100,{y}][240,{y + 42}]"))
                               for name, y in rows))


HALF = panel(1289, ("Transit", 2261))
RAISED = panel(277, ("Transit", 1249), ("Vegan", 1904))
VEGAN_ON = panel(277, ("Transit", 1249), ("Vegan", 1904), checked="true")
LAYERS_BUTTON, HANDLE, VEGAN = "975 2074", "540 1352", "170 1925"
SWITCH = 'layer_switch "Vegan" true; echo "went on"'


def swipes():
    return [c for c in calls if c.startswith("shell input swipe")]


status, stdout, stderr, dumps, taps, sleeps = run(
    [MAP_WITH_LAYERS, HALF, HALF, RAISED, RAISED, VEGAN_ON, MAP_WITH_LAYERS], SWITCH)
expect((status, stdout, taps, swipes()) == (0, "went on", [LAYERS_BUTTON, HANDLE, VEGAN], []),
       f"layer_switch on a row below half the screen: {(status, stdout, taps, swipes())}; {stderr}")

# A row still below the edge of the raised panel, or in the navigation bar, is scrolled to and never tapped there.
for low in (panel(277, ("Transit", 1249)), panel(277, ("Transit", 1249), ("Vegan", 2300))):
    status, stdout, stderr, dumps, taps, sleeps = run(
        [MAP_WITH_LAYERS, HALF, HALF, RAISED, low, RAISED, VEGAN_ON, MAP_WITH_LAYERS], SWITCH)
    expect((status, stdout, taps, len(swipes())) == (0, "went on", [LAYERS_BUTTON, HANDLE, VEGAN], 1),
           f"layer_switch on a row below the raised panel's edge: {(status, stdout, taps, swipes())}; {stderr}")

# A row found on the 4th look (after 3 swipes) is still reached and tapped.
NO_VEGAN = panel(277, ("Transit", 1249))
status, stdout, stderr, dumps, taps, sleeps = run(
    [MAP_WITH_LAYERS, HALF, HALF, RAISED, NO_VEGAN, NO_VEGAN, NO_VEGAN, RAISED, VEGAN_ON, MAP_WITH_LAYERS], SWITCH)
expect((status, stdout, taps, len(swipes())) == (0, "went on", [LAYERS_BUTTON, HANDLE, VEGAN], 3),
       f"layer_switch on the 4th layer_row look: {(status, stdout, taps, swipes())}; {stderr}")

# No such row, a panel that stays at half, a switch that does not turn and a panel that Back leaves open all
# fail, nothing but the row is tapped after the handle, a missing row stops after 3 swipes without swiping
# past the last look, and the 15 s Back timeout ticks via fake sleep without waiting real wall-clock seconds.
for screens, error, tapped, expected_swipes, sleeps_ok in (
    ([MAP_WITH_LAYERS, HALF, HALF, NO_VEGAN], "the layers panel has no Vegan", [LAYERS_BUTTON, HANDLE], 3, lambda s: s == ["1"] * 4),
    ([MAP_WITH_LAYERS, HALF], "the layers panel did not rise from half the screen (Vegan)", [LAYERS_BUTTON, HANDLE], 0, lambda s: s == ["1"] * 3),
    ([MAP_WITH_LAYERS, HALF, HALF, RAISED], "the switch did not turn Vegan to true (it is false)", [LAYERS_BUTTON, HANDLE, VEGAN], 0, lambda s: s == ["1"] * 2),
    ([MAP_WITH_LAYERS, HALF, HALF, RAISED, RAISED, VEGAN_ON], "Back did not close the layers panel (Vegan)", [LAYERS_BUTTON, HANDLE, VEGAN], 0,
     lambda s: s[:2] == ["1", "1"] and 1 <= len(s[2:]) <= 8 and all(x == "2" for x in s[2:])),
):
    status, stdout, stderr, dumps, taps, sleeps = run(screens, SWITCH)
    expect(status == 1 and f"::error::{error}" in stdout and "went on" not in stdout and taps == tapped
           and len(swipes()) == expected_swipes and sleeps_ok(sleeps),
           f"layer_switch, expected {error!r}: {(status, stdout[:300], taps, len(swipes()), sleeps)}; {stderr}")

# back_until_gone sends Back again when another app's ANR dialog took the first press.
status, stdout, stderr, dumps, taps, sleeps = run(
    [anr("Pixel Launcher"), RAISED, MAP_WITH_LAYERS], 'back_until_gone "Drag handle" 15 && echo closed')
expect((status, stdout, taps, [c for c in calls if "KEYCODE_BACK" in c]) == (0, "closed", [WAIT_CENTRE], ["shell input keyevent KEYCODE_BACK"] * 2),
       f"back_until_gone through a dialog: {(status, stdout, taps, calls)}; {stderr}")

# tap_to: Server lists with its Map style, light row, and the list it opens.
SERVERS = hierarchy(node("", "android.view.View", "to.pubky.maps", "[0,0][1080,2400]", children=(
    node("Server lists", "android.widget.TextView", "to.pubky.maps", "[148,175][500,249]")
    + node("Map style, light", "android.widget.TextView", "to.pubky.maps", "[42,700][500,760]"))))
LIST = hierarchy(node("", "android.view.View", "to.pubky.maps", "[0,0][1080,2400]", children=(
    node("Map style, light", "android.widget.TextView", "to.pubky.maps", "[148,175][700,249]")
    + node("Add server", "android.widget.Button", "to.pubky.maps", "[700,2200][1040,2300]"))))
ROW, ADD = "271 730", "870 2250"
TAP_TO = f'tap_to "{ROW}" "Map style, light" "Add server" 15'

# The flake (main b8afa4db): the tap fell on Pixel Launcher's dialog; the read after it dismisses the
# dialog, still shows the row and taps it again.
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pixel Launcher"), SERVERS, LIST], TAP_TO)
expect((status, stdout) == (0, ADD), f"tap_to on a dialog: {(status, stdout)}, not Add server's centre; {stderr}")
expect(taps == [ROW, WAIT_CENTRE, ROW], f"tap_to on a dialog: taps {taps}, not the row, Wait, the row again")
expect('tapping "Map style, light" again' in stderr, f"tap_to on a dialog: the second tap is not logged: {stderr!r}")

# No dialog: a page that is slow to open is not tapped again.
status, stdout, stderr, dumps, taps, sleeps = run([SERVERS, SERVERS, LIST], TAP_TO)
expect((status, stdout, taps) == (0, ADD, [ROW]), f"tap_to on a slow page: {(status, stdout, taps)}, not one tap; {stderr}")

# A dialog that opened after the tap went through: the page shows behind it, no second tap.
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pixel Launcher"), LIST], TAP_TO)
expect((status, stdout, taps) == (0, ADD, [ROW, WAIT_CENTRE]), f"tap_to, dialog after the page opened: {(status, stdout, taps)}; {stderr}")

# One dialog, one more tap: a page that still does not open is not tapped on and on, and fails.
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pixel Launcher"), SERVERS], TAP_TO.replace(" 15", " 2"))
expect(status != 0 and stdout == "" and taps == [ROW, WAIT_CENTRE, ROW],
       f"tap_to on a page that does not open: {(status, stdout, taps)}, not a failure after 2 taps on the row")

# A dialog in each of two reads: the row is tapped again after each.
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pixel Launcher"), SERVERS, anr("System UI"), SERVERS, LIST], TAP_TO)
expect((status, stdout, taps) == (0, ADD, [ROW, WAIT_CENTRE, ROW, WAIT_CENTRE, ROW]),
       f"tap_to with two dialogs: {(status, stdout, taps)}; {stderr}")

# A read that ends empty or on the dialog again leaves the second tap owed to the next read that
# shows the row.
for screens in ([anr("Pixel Launcher"), "", "", SERVERS, LIST], [anr("Pixel Launcher")] * 3 + [SERVERS, LIST]):
    status, stdout, stderr, dumps, taps, sleeps = run(screens, TAP_TO)
    expect((status, stdout, taps.count(ROW)) == (0, ADD, 2), f"tap_to, the owed tap after {len(screens)} screens: {(status, stdout, taps)}; {stderr}")

# The second tap goes where the row is now (the page scrolled while the dialog showed).
MOVED = SERVERS.replace("[42,700][500,760]", "[42,1000][500,1060]")
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pixel Launcher"), MOVED, LIST], TAP_TO)
expect(taps == [ROW, WAIT_CENTRE, "271 1030"], f"tap_to, row moved: taps {taps}, not the row where it is now")

# A dismissal with neither the row nor the page on screen: no tap until the row shows.
OTHER = SETTINGS
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pixel Launcher"), OTHER, SERVERS, LIST], TAP_TO)
expect((status, stdout, taps) == (0, ADD, [ROW, WAIT_CENTRE, ROW]), f"tap_to, no row after the dialog: {(status, stdout, taps)}; {stderr}")

# wait_settled: waits until two consecutive dumps 1 s apart have identical bounds for the label.
MOVING_A = SERVERS.replace("[42,700][500,760]", "[42,1000][500,1060]")
MOVING_B = SERVERS.replace("[42,700][500,760]", "[42,1200][500,1260]")
WAIT_SETTLED = 'wait_settled "Map style, light" 10'

# Already settled: two dumps 1 s apart with matching bounds return its centre.
status, stdout, stderr, dumps, taps, sleeps = run([SERVERS, SERVERS], WAIT_SETTLED)
expect((status, stdout, dumps, sleeps) == (0, ROW, 2, ["1"]),
       f"wait_settled already settled: {(status, stdout, dumps, sleeps)}; {stderr}")

# Still moving, then disappears, then settles at a new location: keeps polling until two match.
status, stdout, stderr, dumps, taps, sleeps = run(
    [MOVING_A, MOVING_B, "", SERVERS, SERVERS], WAIT_SETTLED)
expect((status, stdout, dumps, sleeps) == (0, ROW, 5, ["1", "1", "1", "1"]),
       f"wait_settled moving then settled: {(status, stdout, dumps, sleeps)}; {stderr}")

# Never settles before timeout: fails cleanly.
status, stdout, stderr, dumps, taps, sleeps = run(
    [SERVERS, MOVING_A, SERVERS, MOVING_A], 'wait_settled "Map style, light" 3')
expect(status != 0 and stdout == "" and 2 <= dumps <= 3,
       f"wait_settled never settled: {(status, stdout, dumps, sleeps)}; {stderr}")

# Another app's ANR dialog is dismissed and wait_settled still settles; ours fails on the first read.
status, stdout, stderr, dumps, taps, sleeps = run(
    [anr("Pixel Launcher"), MOVING_A, SERVERS, SERVERS], WAIT_SETTLED)
expect((status, stdout, dumps, taps) == (0, ROW, 4, [WAIT_CENTRE]),
       f"wait_settled through another app's ANR: {(status, stdout, dumps, taps)}; {stderr}")
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pubky Maps"), SERVERS], WAIT_SETTLED)
expect((status, stdout, dumps, taps) == (1, "", 1, []) and "::error::Pubky Maps is not responding (ANR)" in stderr,
       f"wait_settled on our own ANR: {(status, stdout, dumps, taps, stderr)}")

# This app's own dialog after the tap stops the script there.
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pubky Maps"), LIST], TAP_TO + ' > /dev/null || echo "went on"')
expect((status, stdout, taps) == (1, "", [ROW]), f"tap_to on our own ANR: {(status, stdout, taps)}, not a stop after the tap")

# This app's own dialog in a wait stops the script there, also where the caller goes on after a
# failed wait, and also in a check that the node does not show.
for wait in ('wait_for "Zoom buttons" 10 > /dev/null || echo "went on"',
             'if wait_for "Zoom buttons" 10 > /dev/null; then echo found; fi; echo "went on"'):
    status, stdout, stderr, dumps, taps, sleeps = run([anr("Pubky Maps"), SETTINGS], wait)
    expect((status, stdout, dumps, taps) == (1, "", 1, []), f"our own ANR in `{wait}`: {(status, stdout, dumps, taps)}, not a stop after one read")
    expect("::error::Pubky Maps is not responding (ANR)" in stderr, f"our own ANR in `{wait}` not named: {stderr!r}")

# This app's own dialog in a wait read as a value: the fail inside the command substitution and the
# caller's `|| fail` both name what failed, the app's last log lines come once.
status, stdout, stderr, dumps, taps, sleeps = run(
    [anr("Pubky Maps"), SETTINGS], 'xy=$(wait_for "Zoom buttons" 10) || fail "no zoom row"; echo "went on"')
both = stdout + stderr
expect(status == 1 and "went on" not in both, f"our own ANR in a wait read as a value: exit {status}, {stdout!r}")
expect("::error::Pubky Maps is not responding (ANR)" in both and "::error::no zoom row" in both,
       f"our own ANR in a wait read as a value: an error line missing: {both!r}")
expect(both.count("::group::The app's last log lines") == 1, f"the app's last log lines not printed once: {both!r}")
# emulator-pubky-pois.sh's again throws away the output of each failed try (a fail in a subshell),
# then runs the check once more: its fail prints the group once; a mark left by an earlier run into
# the same out folder goes as emulator-lib.sh is sourced.
pois = (LIB.parent / "emulator-pubky-pois.sh").read_text()
again = pois[pois.index("again() {"):pois.index("\n}\n", pois.index("again() {")) + 3]
status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], again + 'ring() { fail "no ring"; }; again shot ring')
expect(status == 1 and stdout.count("::group::The app's last log lines") == 1 and stdout.count("::error::no ring") == 1,
       f"a fail after again's thrown-away tries: exit {status}, {stdout!r}")
status, stdout, stderr, dumps, taps, sleeps = run(
    [SETTINGS], 'touch "$out/app-log.txt"; source "$2"; fail "a check"')
expect(status == 1 and stdout.count("::group::The app's last log lines") == 1,
       f"a fail after an old run's mark: exit {status}, {stdout!r}")
status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], 'fail "a check"')
expect(status == 1 and stdout.count("::group::The app's last log lines") == 1 and "::endgroup::" in stdout,
       f"a fail: exit {status}, the app's last log lines not printed once: {stdout!r}")

# Other apps' "isn't responding" dialogs are hidden as the helpers are sourced, before a script
# starts the app (Android closes such an app instead): Pixel Launcher's came back every few seconds
# and took a Back meant for the app.
status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], 'adb shell am start -W -n "$pkg/.android.MainActivity"')
put = calls.index("shell settings put global hide_error_dialogs 1") if "shell settings put global hide_error_dialogs 1" in calls else None
start = next((i for i, c in enumerate(calls) if c.startswith("shell am start")), None)
expect(status == 0 and put is not None and start is not None and put < start,
       f"sourcing emulator-lib.sh does not hide error dialogs before the app starts: exit {status}, {calls}")

# With the dialogs hidden this app's own ANR shows only in the log: check_no_crash (so check_alive)
# fails on it, and any fail after it names it; another app's ANR, or one of a package with a longer
# name or other characters in place of the dots, does not.
ANR_LINE = "12-03 01:00:05.000   550   600 E ActivityManager: ANR in to.pubky.maps (to.pubky.maps/.android.MainActivity)"
OTHER_ANRS = ("12-03 01:00:05.000   550   600 E ActivityManager: ANR in com.google.android.apps.nexuslauncher\n"
              "12-03 01:00:06.000   550   600 E ActivityManager: ANR in to.pubky.mapsx\n"
              "12-03 01:00:07.000   550   600 E ActivityManager: ANR in to-pubky-maps\n")
status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], 'check_no_crash "map screen"; echo "went on"', logcat=ANR_LINE + "\n")
expect(status == 1 and "::error::Pubky Maps is not responding (ANR) (map screen): " + ANR_LINE in stdout
       and stdout.count("(ANR)") == 1 and "went on" not in stdout,
       f"check_no_crash on our own ANR in the log: exit {status}, {stdout!r}, not one failure naming it")
status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], 'check_no_crash "map screen"; echo "went on"', logcat=OTHER_ANRS)
expect((status, stdout) == (0, "went on"), f"check_no_crash on another app's ANR: exit {status}, {stdout!r}, not a pass")
status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], 'fail "Back did not close Map data"', logcat=ANR_LINE + "\n")
expect(status == 1 and "::error::Pubky Maps had stopped responding (ANR) and Android closed it: " + ANR_LINE in stdout,
       f"a fail after our own ANR does not name it: exit {status}, {stdout!r}")
status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], 'fail "a check"', logcat=OTHER_ANRS)
expect(status == 1 and "(ANR)" not in stdout, f"a fail without our own ANR names one: {stdout!r}")

# This app's own dialog in a check that a node does not show: read as every script reads (a whole
# assignment with `|| exit 1`), it stops the script, at the top level and in a function called as a
# condition (where set -e is off).
for check in ('dump=$(dump_ui map) || exit 1; if centre_of "$dump" "Retry" > /dev/null; then echo shown; fi; echo "went on"',
              'gone() { local dump; dump=$(dump_ui closed) || exit 1; ! centre_of "$dump" "Settings" > /dev/null; }; '
              'if gone; then echo gone; fi; echo "went on"'):
    status, stdout, stderr, dumps, taps, sleeps = run([anr("Pubky Maps"), SETTINGS], check)
    expect((status, stdout, dumps, taps) == (1, "", 1, []), f"our own ANR in `{check}`: {(status, stdout, dumps, taps)}, not a stop after one read")
    expect("::error::Pubky Maps is not responding (ANR)" in stderr, f"our own ANR in `{check}` not named: {stderr!r}")

# A read inside another command's arguments goes on past this app's own dialog: the exit ends only
# the command substitution, and the check that the node does not show passes.
status, stdout, stderr, dumps, taps, sleeps = run(
    [anr("Pubky Maps"), SETTINGS], 'if centre_of "$(dump_ui map)" "Retry" > /dev/null; then echo shown; fi; echo "went on"')
expect((status, stdout) == (0, "went on"), f"an inline read on our own ANR: {(status, stdout)}, not the pass the scan below rules out")

# An optional `if wait_for ... > "$out/xy"` runs in the main shell so our own ANR stops the script
# at once (where `if xy=$(wait_for ...)` would swallow the subshell's exit 1 and keep going), while
# a missing node still skips the body cleanly.
status, stdout, stderr, dumps, taps, sleeps = run(
    [anr("Pubky Maps"), SETTINGS],
    'if wait_for "Download now" 3 > "$out/xy"; then read -r xy < "$out/xy"; echo "tapped:$xy"; fi; echo "went on"')
expect((status, stdout, dumps, taps) == (1, "", 1, []),
       f"our own ANR in main-shell optional wait_for: {(status, stdout, dumps, taps)}, not a stop after one read")
expect("::error::Pubky Maps is not responding (ANR)" in stderr,
       f"our own ANR in main-shell optional wait_for not named: {stderr!r}")

status, stdout, stderr, dumps, taps, sleeps = run(
    [SETTINGS],
    'if wait_for "Zoom buttons" 10 > "$out/xy"; then read -r xy < "$out/xy"; echo "tapped:$xy"; fi; echo "went on"')
expect((status, stdout, dumps, taps) == (0, "tapped:215 2385\nwent on", 1, []),
       f"main-shell optional wait_for when found: {(status, stdout, dumps, taps)}; {stderr}")

status, stdout, stderr, dumps, taps, sleeps = run(
    [SETTINGS],
    'if wait_for "Download now" 0 > "$out/xy"; then read -r xy < "$out/xy"; echo "tapped:$xy"; fi; echo "went on"')
expect((status, stdout, dumps, taps) == (0, "went on", 0, []),
       f"main-shell optional wait_for when absent: {(status, stdout, dumps, taps)}; {stderr}")

# An unguarded `if xy=$(wait_for ...)` swallows our own ANR and keeps going, which the scan below rules out.
status, stdout, stderr, dumps, taps, sleeps = run(
    [anr("Pubky Maps"), SETTINGS],
    'if xy=$(wait_for "Download now" 3); then echo "tapped:$xy"; fi; echo "went on"')
expect((status, stdout) == (0, "went on"),
       f"an unguarded subshell wait_for on our own ANR: {(status, stdout)}, not the silent pass the scan rules out")

# A helper redirected to a file (`street_photos_shown > "$out/..." || rc=$?`) stops on our own ANR
# on the first try instead of returning rc=1 to a retry loop.
status, stdout, stderr, dumps, taps, sleeps = run(
    [anr("Pubky Maps"), SETTINGS],
    'probe() { local dump; dump=$(dump_ui p) || exit 1; echo ok; }; '
    'rc=0; probe > "$out/p" || rc=$?; echo "went on"')
expect((status, stdout, dumps) == (1, "", 1),
       f"our own ANR in main-shell helper with || rc=$?: {(status, stdout, dumps)}")

# So every dump_ui read and every subshell call to a wrapper that reads dump_ui has that form:
# no `local name=$(...)`, no `if xy=$(wait_for ...)`, no bare `echo "$(wait_for ...)"`, no trailing
# pipe/background after `|| fail`, and ending with `|| exit 1` (dump_ui) or `|| fail` / `|| exit 1`
# (wrappers). Bare calls without `$(...)` run in the main shell and fail directly.
HEREDOC_START = re.compile(r"""(?<!<)<<(?!<)(-?)\s*(?:'([^']+)'|"([^"]+)"|\\?([A-Za-z0-9_]+))""")
FUNC_DEF = re.compile(r"^\s*(?:function\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*(?:\(\))?\s*(\{.*)?$")
LIB_SCRIPTS = ("anr-lib.sh", "emulator-lib.sh")


def strip_shell_comment(line):
    """Code portion of a bash line before an unquoted `#` comment."""
    quote, escaped = None, False
    for i, ch in enumerate(line):
        if escaped:
            escaped = False
        elif ch == "\\" and quote != "'":
            escaped = True
        elif quote is not None:
            if ch == quote:
                quote = None
        elif ch in ("'", '"'):
            quote = ch
        elif ch == "#" and (i == 0 or line[i - 1].isspace()):
            return line[:i]
    return line


def count_unquoted_braces(code):
    """Net `{` minus `}` outside single/double quotes in a bash code fragment."""
    quote, escaped, depth = None, False, 0
    for ch in code:
        if escaped:
            escaped = False
        elif ch == "\\" and quote != "'":
            escaped = True
        elif quote is not None:
            if ch == quote:
                quote = None
        elif ch in ("'", '"'):
            quote = ch
        elif ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
    return depth


def heredoc_delimiter(code):
    """Returns (delimiter, strip_tabs) if code starts a heredoc, else None."""
    m = HEREDOC_START.search(code)
    if not m:
        return None
    delim = next(g for g in m.groups()[1:] if g is not None)
    return delim, m.group(1) == "-"


def parse_functions(text):
    """Maps function name -> body lines for one bash file, skipping heredocs and comments."""
    funcs = {}
    stack = []  # list of [name, body_lines, brace_depth]
    pending_name = None
    heredoc = None
    for line in text.splitlines():
        if heredoc is not None:
            delim, strip_tabs = heredoc
            if (line.lstrip("\t") if strip_tabs else line) == delim:
                heredoc = None
            continue
        code = strip_shell_comment(line)
        hd = heredoc_delimiter(code)
        if pending_name is not None:
            if code.strip().startswith("{"):
                depth = count_unquoted_braces(code)
                stack.append([pending_name, [code], depth])
                pending_name = None
                if stack[-1][2] <= 0:
                    name, body, _ = stack.pop()
                    funcs[name] = body
                if hd:
                    heredoc = hd
                continue
            pending_name = None
        m = FUNC_DEF.match(code)
        if m and (m.group(2) is not None or code.rstrip().endswith("()")):
            fname, rest = m.group(1), m.group(2)
            if rest is None:
                pending_name = fname
            else:
                depth = count_unquoted_braces(rest)
                stack.append([fname, [rest], depth])
                if depth <= 0:
                    name, body, _ = stack.pop()
                    funcs[name] = body
        elif stack:
            if code.strip():
                stack[-1][1].append(code)
            stack[-1][2] += count_unquoted_braces(code)
            if stack[-1][2] <= 0:
                name, body, _ = stack.pop()
                funcs[name] = body
        if hd:
            heredoc = hd
    return funcs


def find_dump_wrappers(named_texts):
    """Maps each script name -> sorted dump-reading wrapper names visible in that script."""
    by_script = {name: parse_functions(text) for name, text in named_texts}
    lib_funcs = {}
    for lib in LIB_SCRIPTS:
        lib_funcs.update(by_script.get(lib, {}))
    wrappers_by_script = {}
    for name, _ in named_texts:
        # Script's own definitions shadow shared library helpers (as bash sourcing does).
        funcs = {**lib_funcs, **by_script[name]} if name not in LIB_SCRIPTS else by_script[name]
        dumpers = {"dump_ui"}
        changed = True
        while changed:
            changed = False
            pat = re.compile(r"\b(?:" + "|".join(re.escape(d) for d in sorted(dumpers)) + r")\b")
            for fname, body in funcs.items():
                if fname not in dumpers and pat.search("\n".join(body)):
                    dumpers.add(fname)
                    changed = True
        wrappers_by_script[name] = sorted(dumpers - {"dump_ui"}, key=len, reverse=True)
    return wrappers_by_script


READ = re.compile(r"(\$\(|`)\s*dump_ui\b")
WHOLE_READ = re.compile(
    r"^\s*[A-Za-z_][A-Za-z0-9_]*=\$\(dump_ui [^()$;|&`]*(\$\{?[A-Za-z0-9_]+\}?[^()$;|&`]*)*\) \|\| exit 1\s*(?:#.*)?$"
)
TAIL_GUARD = r"(?:exit 1\s*(?:#.*)?|fail\b(?:[^\"';|&\n]|\"[^\"]*\"|'[^']*')*(?:#.*)?)$"


def join_or_continuation(lines, index):
    """Joins a trailing `||` or `|| \\` continuation onto the current line."""
    joined = lines[index].rstrip()
    if joined.endswith("|| \\") and index + 1 < len(lines):
        return f"{joined[:-1].rstrip()} {lines[index + 1].lstrip()}"
    if joined.endswith("||") and index + 1 < len(lines):
        return f"{joined} {lines[index + 1].lstrip()}"
    return joined


def scan_dump_reads(named_texts, wrappers_by_script=None):
    """Fails any unsafe `$(dump_ui ...)` or `$(<wrapper> ...)` read in named_texts."""
    if wrappers_by_script is None:
        wrappers_by_script = find_dump_wrappers(named_texts)
    found = []
    for name, text in named_texts:
        wrappers = wrappers_by_script[name] if isinstance(wrappers_by_script, dict) else wrappers_by_script
        wrapper_alt = "|".join(re.escape(w) for w in wrappers)
        wrapper_read = re.compile(rf"(\$\(|`)\s*(?:{wrapper_alt})\b") if wrappers else None
        whole_wrapper = (
            re.compile(
                rf"^\s*[A-Za-z_][A-Za-z0-9_]*=\$\((?:{wrapper_alt})\b"
                rf"[^()$;|&`]*(\$\{{?[A-Za-z0-9_]+\}}?[^()$;|&`]*)*\) \|\| {TAIL_GUARD}"
            )
            if wrappers
            else None
        )
        lines = text.splitlines()
        heredoc = None
        for idx, line in enumerate(lines):
            number = idx + 1
            if heredoc is not None:
                delim, strip_tabs = heredoc
                if (line.lstrip("\t") if strip_tabs else line) == delim:
                    heredoc = None
                continue
            code = strip_shell_comment(line)
            hd = heredoc_delimiter(code)
            if READ.search(code):
                joined = join_or_continuation(lines, idx)
                if not WHOLE_READ.match(joined):
                    found.append(f"{name}:{number}: read the dump as `name=$(dump_ui ...) || exit 1` on a line of its own: {line.strip()}")
            if wrapper_read and wrapper_read.search(code):
                joined = join_or_continuation(lines, idx)
                if not whole_wrapper.match(joined):
                    found.append(
                        f"{name}:{number}: call dump wrappers in `$(...)` as `name=$(...) || fail ...` "
                        f"on a line of its own (without `local`), or run in the main shell: {line.strip()}"
                    )
            if hd:
                heredoc = hd
    return found


script_texts = [(script.name, script.read_text()) for script in sorted(LIB.parent.glob("*.sh"))]
wrappers_by_script = find_dump_wrappers(script_texts)
wrappers = sorted({w for ws in wrappers_by_script.values() for w in ws}, key=len, reverse=True)
for required in ("wait_for", "wait_gone", "wait_settled", "scroll_to", "wait_ready", "wait_for_start", "tap_to"):
    expect(required in wrappers_by_script["emulator-lib.sh"] or any(required in ws for ws in wrappers_by_script.values()),
           f"find_dump_wrappers missed {required}: {wrappers_by_script}")
failures.extend(scan_dump_reads(script_texts, wrappers_by_script))

# Cross-script collision & bash parser checks: a non-wrapper in another script with a colliding
# name neither hides the library wrapper nor taints other scripts, indented functions and `<<`
# heredocs are parsed accurately.
shadow_check = find_dump_wrappers([
    ("emulator-lib.sh", 'wait_for() {\n    dump=$(dump_ui wait) || exit 1\n}\n'),
    ("a.sh", 'wait_for() { echo plain; }\nother() {\n    if true; then echo ok; fi\n    helper() {\n        dump=$(dump_ui h) || exit 1\n    }\n}\n'),
    ("b.sh", 'uses_heredoc() {\n    cat <<\'EOF\'\ndump_ui fake\nEOF\n}\n'),
])
expect("wait_for" not in shadow_check["a.sh"] and "helper" in shadow_check["a.sh"],
       f"shadow/nested function check failed: {shadow_check['a.sh']}")
expect("wait_for" in shadow_check["b.sh"] and "uses_heredoc" not in shadow_check["b.sh"],
       f"heredoc/cross-script check failed: {shadow_check['b.sh']}")

# Self-tests of scan_dump_reads: catches unguarded wrapper subshells, `local`, inline calls, and
# piped/backgrounded tails, while accepting guarded assignments, continuations, heredocs, and
# main-shell optional waits.
for bad_line in (
    'if xy=$(wait_for "Download now" 3); then adb shell input tap $xy; fi',
    'xy=$(scroll_to "Theme")',
    'local xy=$(wait_for "Settings" 10) || fail "no Settings"',
    'echo "$(wait_ready done 5)"',
    'xy=$(wait_for_start "Café" 5) || return 1',
    'xy=`wait_for "Settings" 10` || fail "no Settings"',
    'xy=$(wait_for "Settings" 10) || fail "no Settings" &',
    'xy=$(wait_for "Settings" 10) || fail "no Settings" | true',
    'xy=$(wait_for "Settings" 10) || exit 1; echo ok',
):
    expect(len(scan_dump_reads([("fake.sh", bad_line)], wrappers)) == 1,
           f"scan_dump_reads did not reject unsafe line: {bad_line!r}")

for good_line in (
    'xy=$(wait_for "Settings" 10) || fail "no Settings"',
    'xy=$(scroll_to "Theme") || exit 1',
    'xy=$(wait_for "Settings" 10) ||\n    fail "no Settings"',
    'xy=$(wait_for "Settings" 10) || \\\n    fail "no Settings"',
    'dump=$(dump_ui map) || \\\n    exit 1',
    'if wait_for "Download now" 3 > "$out/xy"; then read -r xy < "$out/xy"; fi',
    'tap_to "$xy" "a" "b" 10 > /dev/null ||\n    fail "no b"',
    'cat <<"EOF"\n$(wait_for "x" 3)\nEOF',
    '# if xy=$(wait_for "Download now" 3); then echo ok; fi',
):
    expect(scan_dump_reads([("fake.sh", good_line)], wrappers) == [],
           f"scan_dump_reads rejected valid line: {good_line!r}")

# The first check of each screenshot open_at takes in emulator-pubky-pois.sh goes through again: the
# map draws its highlights once idle, which can come later than open_at's fixed 8 s (a slow software
# renderer, a tile still on its way: Zürich Hauptbahnhof at 13 not highlighted after 13 s once). Later checks of
# the same shot read what again took. Only the script's own top-level lines are scanned.
checked, shots = None, 0
for number, line in enumerate(pois.splitlines(), 1):
    words = line.split()
    if not words or line[0].isspace():
        continue
    if words[0] == "open_at":
        checked = words[1]
    elif checked and checked in words[1:] and (words[0] == "again" or words[0].startswith("expect_")):
        expect(words[:2] == ["again", checked],
               f"emulator-pubky-pois.sh:{number}: the first check of {checked} goes through again: {line.strip()}")
        checked, shots = None, shots + 1
expect(shots == 5, f"emulator-pubky-pois.sh: the open_at scan found {shots} checked screenshots, not 5")

# Every other tap in the emulator scripts goes through tap_to, which taps again when another app's
# dialog took the tap; a plain `adb shell input tap` says on its line why not (`# not tap_to: a
# switch`): a switch, a choice or an action tapped twice would undo itself or do it twice, and a
# point of the map has no label to find it by again. A tap on several lines (`input \` then `tap`)
# or through a helper of the script's own is not seen.
TAP = re.compile(r"\binput\s+(touchscreen\s+)?tap\b")
REASON = re.compile(r"# not tap_to: \S")
for script in sorted(LIB.parent.glob("*.sh")):
    if script == LIB:
        continue
    for number, line in enumerate(script.read_text().splitlines(), 1):
        if TAP.search(line) and not line.lstrip().startswith("#") and not REASON.search(line):
            failures.append(f"{script.name}:{number}: tap a page open with tap_to, or say on the line why not (# not tap_to: ...): {line.strip()}")

# When no device is attached (`adb get-state` exits 1 while `adb logcat -d` would block),
# read_logcat, fail, check_no_crash, and check_strict_mode return fast without calling `adb logcat -d`.
status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], 'read_logcat; echo "went on"', no_device=True)
expect(status == 1 and "went on" not in stdout and "get-state" in calls and not any(c.startswith("logcat -d") for c in calls),
       f"read_logcat without device: exit {status}, calls={calls}")

status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], 'fail "lost emulator"', logcat=ANR_LINE + "\n", no_device=True)
expect(status == 1 and "::error::lost emulator" in stdout and "no process of to.pubky.maps in the log" in stdout
       and "get-state" in calls and not any(c.startswith("logcat -d") for c in calls),
       f"fail without device: exit {status}, out={stdout!r}, calls={calls}")

status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], 'check_no_crash "mid-test"; echo "went on"', no_device=True)
expect(status == 1 and "::error::could not read crash log (mid-test)" in stdout and "went on" not in stdout
       and "get-state" in calls and not any(c.startswith("logcat -d") for c in calls),
       f"check_no_crash without device: exit {status}, out={stdout!r}, calls={calls}")

status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], 'check_strict_mode "end"; echo "went on"', no_device=True)
expect(status == 1 and "::error::could not read logcat (end)" in stdout and "went on" not in stdout
       and "get-state" in calls and not any(c.startswith("logcat -d") for c in calls),
       f"check_strict_mode without device: exit {status}, out={stdout!r}, calls={calls}")

# clear_logcat: a clear that left the earlier lines is tried again, 1 s apart, 3 times; then it fails,
# so a count of log lines never takes an earlier step's lines as the next one's.
SEARCHED = "12-31 01:00:00.000  4242  4300 D PubkyMapsRegionSearch: searched the regions in 7 ms: 12 places\n"
CLEAR = 'clear_logcat "searched the regions in" -s PubkyMapsRegionSearch:D && echo cleared'
for ignored, want_status, want_clears, want_sleeps in ((0, 0, 1, []), (1, 0, 2, ["1"]), (2, 0, 3, ["1", "1"]), (3, 1, 3, ["1", "1"])):
    status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], CLEAR, logcat=SEARCHED * 2, clears_ignored=ignored)
    clears = calls.count("logcat -c")
    expect((status, stdout == "cleared", clears, sleeps) == (want_status, want_status == 0, want_clears, want_sleeps),
           f"clear_logcat with {ignored} clears ignored: exit {status}, out {stdout!r}, {clears} clears, sleeps {sleeps}, "
           f"not exit {want_status} after {want_clears} clears and sleeps {want_sleeps}; {stderr}")
    expect(any(c == "logcat -d -s PubkyMapsRegionSearch:D" for c in calls), f"clear_logcat did not read the filtered log: {calls}")
expect("logcat still holds 2 earlier lines with 'searched the regions in' after clearing it (try 3 of 3)" in stderr,
       f"clear_logcat that stays full: not said on stderr: {stderr!r}")
# Other lines left after a clear do not count: the phone logs all the time.
status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], CLEAR, logcat=ANR_LINE + "\n", clears_ignored=3)
expect((status, stdout, calls.count("logcat -c")) == (0, "cleared", 1), f"clear_logcat with only other lines left: exit {status}, out {stdout!r}, calls {calls}")
status, stdout, stderr, dumps, taps, sleeps = run([SETTINGS], CLEAR, no_device=True)
expect(status != 0 and stdout == "", f"clear_logcat without device: exit {status}, out {stdout!r}, not a failure")
# The regions test counts searches and start times from the log: every clear there is checked.
regions = LIB.with_name("emulator-regions.sh").read_text()
expect("adb logcat -c" not in regions, "emulator-regions.sh clears logcat without clear_logcat: an earlier step's lines could count as the next one's")
expect(regions.count("clear_logcat ") == 2, "emulator-regions.sh: open_map and run_zurich_searches each clear with clear_logcat")
# The region-pack test checks each view's tiles from the log since its start: the zoom 20 view must
# not pass on the zoom 17 view's zoom 14 tiles, nor the native style fail on the provider's.
pack = LIB.with_name("emulator-region-pack.sh").read_text()
expect("adb logcat -c" not in pack, "emulator-region-pack.sh clears logcat without clear_logcat: a view's tiles could count as the next one's")
expect('clear_logcat "PubkyMapsRegionProbe: tile " -s PubkyMapsRegionProbe:I' in pack,
       "emulator-region-pack.sh: open_view clears with clear_logcat on the tile lines pack_tiles reads")


ADB_LOGCAT_D = re.compile(r"\badb\b(?:\s+-[A-Za-z]\s+\S+|\s+-\S+)*\s+logcat\b[^\n;|&]*\s-d(?:\s|$)")
GUARDED_LOGCAT_D = re.compile(r"\btimeout\s+\d+\s+adb\b(?:\s+-[A-Za-z]\s+\S+|\s+-\S+)*\s+logcat\b[^\n;|&]*\s-d(?:\s|$)")


def join_backslash_continuations(lines):
    """Yields (start_line_number, logical_code_line) skipping heredocs and stripping comments."""
    heredoc = None
    buf = []
    start_num = None
    for idx, raw in enumerate(lines, 1):
        if heredoc is not None:
            delim, strip_tabs = heredoc
            if (raw.lstrip("\t") if strip_tabs else raw) == delim:
                heredoc = None
            continue
        code = strip_shell_comment(raw)
        hd = heredoc_delimiter(code)
        stripped = code.rstrip()
        if start_num is None:
            start_num = idx
        if stripped.endswith("\\") and not stripped.endswith("\\\\"):
            buf.append(stripped[:-1].rstrip())
        else:
            buf.append(code)
            yield start_num, " ".join(part.strip() for part in buf if part.strip())
            buf, start_num = [], None
        if hd:
            heredoc = hd
    if buf:
        yield start_num, " ".join(part.strip() for part in buf if part.strip())


def scan_unguarded_logcat(named_texts):
    """Fails any unguarded `adb logcat -d` in emulator-lib.sh and post-source per-suite scripts.
    Inside `read_logcat()` or an `if timeout ... adb get-state` then-branch, `timeout <n> adb logcat -d`
    is required; bare `adb logcat -d` (including in `else` branches) is rejected."""
    bad = []
    for name, text in named_texts:
        read_logcat_depth = None
        if_stack = []  # True only when inside the `then` branch of `if timeout ... adb get-state`
        for number, code in join_backslash_continuations(text.splitlines()):
            if not code:
                continue
            # Handle read_logcat() function boundaries via brace depth.
            if read_logcat_depth is None and re.match(r"^read_logcat\s*\(\)\s*\{", code):
                if ADB_LOGCAT_D.search(code) and not GUARDED_LOGCAT_D.search(code):
                    bad.append(f"{name}:{number}: read_logcat must bound `adb logcat -d` with `timeout`: {code}")
                read_logcat_depth = count_unquoted_braces(code)
                if read_logcat_depth <= 0:
                    read_logcat_depth = None
                continue
            if read_logcat_depth is not None:
                read_logcat_depth += count_unquoted_braces(code)
                if ADB_LOGCAT_D.search(code) and not GUARDED_LOGCAT_D.search(code):
                    bad.append(f"{name}:{number}: read_logcat must bound `adb logcat -d` with `timeout`: {code}")
                if read_logcat_depth <= 0:
                    read_logcat_depth = None
                continue
            # Split compound `;` / `then` / `else` clauses in order on one logical line.
            clauses = re.split(r"(?:;|\bthen\b)", code)
            for clause in clauses:
                part = clause.strip()
                if not part:
                    continue
                if re.match(r"^if\b", part):
                    guarded = bool(re.search(r"\btimeout\b[^\n;|&]*\badb\s+get-state\b", part))
                    if_stack.append(guarded)
                elif re.match(r"^(?:elif|else)\b", part) and if_stack:
                    if_stack[-1] = False
                if ADB_LOGCAT_D.search(part):
                    in_guarded_then = bool(if_stack and if_stack[-1])
                    if not in_guarded_then or not GUARDED_LOGCAT_D.search(part):
                        bad.append(f"{name}:{number}: guard `adb logcat -d` via read_logcat (or `if timeout ... adb get-state` + `timeout ...`): {code}")
                if re.search(r"(?:^|\s)fi(?:\s|$)", part) and if_stack:
                    if_stack.pop()
    return bad


def post_source_smoke_text(text):
    """Lines of emulator-smoke.sh from `source "$here/emulator-lib.sh"` onward (preserving line numbers)."""
    lines = text.splitlines()
    for i, line in enumerate(lines):
        if "emulator-lib.sh" in line and line.lstrip().startswith("source "):
            return "\n".join([""] * (i + 1) + lines[i + 1:])
    raise AssertionError("emulator-smoke.sh does not source emulator-lib.sh")


# Check emulator-lib.sh and all post-source per-suite scripts sourced from it.
suite_logcat_texts = [
    (name, post_source_smoke_text(text) if name == "emulator-smoke.sh" else text)
    for name, text in script_texts
    if name in ("emulator-lib.sh", "emulator-smoke.sh", "emulator-search.sh", "emulator-offline.sh",
                "emulator-pubky-pois.sh", "emulator-regions.sh", "emulator-region-pack.sh",
                "emulator-place.sh", "emulator-links.sh")
]
failures.extend(scan_unguarded_logcat(suite_logcat_texts))
for bad_snippet in (
    'adb logcat -d > "$out/logcat.txt"',
    'adb logcat -b crash -d > "$out/crash.txt"',
    'adb \\\n    logcat -d > "$out/logcat.txt"',
    'if timeout 5 adb get-state; then :; else adb logcat -d > "$out/l.txt"; fi',
    'if timeout 5 adb get-state; then adb logcat -d > "$out/l.txt"; fi',
    'if timeout 5 adb get-state; then timeout 30 adb logcat -d; fi\nadb logcat -d',
    'read_logcat() { adb logcat -d "$@"; }',
):
    expect(len(scan_unguarded_logcat([("bad.sh", bad_snippet)])) == 1,
           f"scan_unguarded_logcat missed unsafe snippet: {bad_snippet!r}")
for good_snippet in (
    'read_logcat > "$out/logcat.txt"',
    'if timeout 5 adb get-state > /dev/null; then\n    if true; then :; fi\n    timeout 30 adb logcat -d > "$out/l.txt"\nfi',
    'cat <<\'EOF\'\nadb logcat -d\nEOF',
    'read_logcat() {\n    if true; then :; fi\n    timeout 5 adb get-state || return 1\n    timeout 30 adb logcat -d "$@"\n}',
):
    expect(scan_unguarded_logcat([("good.sh", good_snippet)]) == [],
           f"scan_unguarded_logcat rejected valid snippet: {good_snippet!r}")

for failure in failures:
    print(f"FAIL: {failure}")
if failures:
    sys.exit(1)
print("emulator-lib.sh: all checks passed")
