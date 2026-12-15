#!/usr/bin/env python3
"""Checks that sourcing scripts/ci/emulator-lib.sh hides other apps' "isn't responding" dialogs
(hide_error_dialogs) and that check_no_crash and fail read this app's own ANR from the log; and how
it reads the screen when such a dialog covers it anyway, against a fake adb that serves uiautomator
dumps in turn (excerpts of real ones from the CI emulator, API 35). Another app's dialog is
dismissed with "Wait" and the screen read again, so checked_of on a dump_ui read sees the app's
switch, not the dialog; a failed read right after a dismissal is read again; at most 3 reads, 1 s
apart; this app's own dialog fails the read, and a wait there. Every dump_ui read in scripts/ci/*.sh
is a whole `name=$(dump_ui ...) || exit 1` line, as a read inside another command's arguments only
ends that command substitution on this app's own dialog: a check that a node does not show would
then pass. A fail inside `$(wait_for ...)` and the caller's `|| fail` both print their error line,
the app's last log lines once. tap_to taps a row again on the first read that shows it after a read
dismissed such a dialog and the page did not open, once per dismissal, where the row is then, and
never when no dialog came or the page opened behind it; every other tap in scripts/ci/*.sh says why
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


# Settings with "Follow local rules" on: the text sits in the switch row, which is checkable.
SETTINGS = hierarchy(node("", "android.view.View", "to.pubky.maps", "[0,0][1080,2400]", children=(
    node("Settings", "android.widget.TextView", "to.pubky.maps", "[148,175][356,249]")
    + node("", "android.view.View", "to.pubky.maps", "[0,2338][1080,2400]", "true", "true", children=(
        node("Follow local rules", "android.widget.TextView", "to.pubky.maps", "[42,2370][388,2400]"))))))
WAIT_CENTRE = "540 1359"

# A fake adb: "shell uiautomator dump" moves to the next screen (screens/1, 2, ...; the last one
# stays), "exec-out cat" prints it ("" stands for a failed dump: cat's error, which exec-out passes on
# as output), "shell input tap" is logged, "logcat -d" and its system buffer print the run's log
# (ActivityManager's lines are there), everything else does nothing; every call is logged. A fake sleep logs its seconds.
FAKE_ADB = r"""#!/usr/bin/env bash
state="$FAKE_ADB_STATE"
echo "$*" >> "$state/calls"
case "$*" in
    "logcat -d" | "logcat -d -b system") cat "$state/logcat" ;;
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


def run(screens, script, logcat=""):
    """Runs bash script (with emulator-lib.sh sourced) against adb serving screens in turn and logcat
    as its log; returns (exit status, stdout, stderr, the number of dumps taken, the taps, the sleeps)."""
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
        (tmp / "out").mkdir()
        env = {**os.environ, "PATH": f"{tmp / 'bin'}:{os.environ['PATH']}", "FAKE_ADB_STATE": str(state)}
        done = subprocess.run(
            ["bash", "-c", f'set -euo pipefail; out="$1"; pkg=to.pubky.maps; source "$2"; {script}', "check", str(tmp / "out"), str(LIB)],
            capture_output=True, text=True, env=env, timeout=60)
        dumps = len((state / "dumps").read_text().split()) if (state / "dumps").exists() else 0
        taps = (state / "taps").read_text().splitlines() if (state / "taps").exists() else []
        sleeps = (state / "sleeps").read_text().split() if (state / "sleeps").exists() else []
        calls[:] = (state / "calls").read_text().splitlines() if (state / "calls").exists() else []
        return done.returncode, done.stdout.strip(), done.stderr, dumps, taps, sleeps


READ_SWITCH = 'checked_of "$(dump_ui rules-before)" "Follow local rules"'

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
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pixel Launcher"), SETTINGS], 'wait_for "Follow local rules" 10')
expect((status, stdout, taps) == (0, "215 2385", [WAIT_CENTRE]), f"wait_for through a dialog: {(status, stdout, taps)}; {stderr}")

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

# This app's own dialog after the tap stops the script there.
status, stdout, stderr, dumps, taps, sleeps = run([anr("Pubky Maps"), LIST], TAP_TO + ' > /dev/null || echo "went on"')
expect((status, stdout, taps) == (1, "", [ROW]), f"tap_to on our own ANR: {(status, stdout, taps)}, not a stop after the tap")

# This app's own dialog in a wait stops the script there, also where the caller goes on after a
# failed wait, and also in a check that the node does not show.
for wait in ('wait_for "Follow local rules" 10 > /dev/null || echo "went on"',
             'if wait_for "Follow local rules" 10 > /dev/null; then echo found; fi; echo "went on"'):
    status, stdout, stderr, dumps, taps, sleeps = run([anr("Pubky Maps"), SETTINGS], wait)
    expect((status, stdout, dumps, taps) == (1, "", 1, []), f"our own ANR in `{wait}`: {(status, stdout, dumps, taps)}, not a stop after one read")
    expect("::error::Pubky Maps is not responding (ANR)" in stderr, f"our own ANR in `{wait}` not named: {stderr!r}")

# This app's own dialog in a wait read as a value: the fail inside the command substitution and the
# caller's `|| fail` both name what failed, the app's last log lines come once.
status, stdout, stderr, dumps, taps, sleeps = run(
    [anr("Pubky Maps"), SETTINGS], 'xy=$(wait_for "Follow local rules" 10) || fail "no rules row"; echo "went on"')
both = stdout + stderr
expect(status == 1 and "went on" not in both, f"our own ANR in a wait read as a value: exit {status}, {stdout!r}")
expect("::error::Pubky Maps is not responding (ANR)" in both and "::error::no rules row" in both,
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

# So every read in the emulator scripts has that form, the assignment alone (`local dump=$(...)`
# returns local's status, 0) and nothing but dump_ui and its words inside (`$(dump_ui x | cat)`
# returns cat's). A bare `dump_ui name > /dev/null` is not scanned: in the script's own shell it
# stops the script (emulator-smoke.sh's map wait).
READ = re.compile(r"(\$\(|`)\s*dump_ui\b")
WHOLE_READ = re.compile(r"^\s*[A-Za-z_][A-Za-z0-9_]*=\$\(dump_ui [^()$;|&`]*(\$\{?[A-Za-z0-9_]+\}?[^()$;|&`]*)*\) \|\| exit 1$")
for script in sorted(LIB.parent.glob("*.sh")):
    for number, line in enumerate(script.read_text().splitlines(), 1):
        if READ.search(line) and not WHOLE_READ.match(line) and not line.lstrip().startswith("#"):
            failures.append(f"{script.name}:{number}: read the dump as `name=$(dump_ui ...) || exit 1` on a line of its own: {line.strip()}")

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

for failure in failures:
    print(f"FAIL: {failure}")
if failures:
    sys.exit(1)
print("emulator-lib.sh: all checks passed")
