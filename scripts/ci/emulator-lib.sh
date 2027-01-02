#!/usr/bin/env bash
# Helpers for emulator checks. The caller sets $out (where dumps and screenshots go) and $pkg.

# Fails the check with $*, saving the log. The app's last lines go into the job log too (app_log.py,
# also kept as app-log.txt): a re-run of the job deletes this attempt's artifacts, the job log of every
# attempt stays. They are printed once: a fail inside a command substitution (dump_ui on this app's
# own ANR inside `$(wait_for ...)`) ends only the substitution, and the caller's `|| fail` then adds
# its own error line. A caller that goes on after a failed subshell that threw its output away (as
# emulator-pubky-pois.sh's again) removes app-log.txt. One left by an earlier run into the same $out
# goes as this file is sourced.
rm -f "$out/app-log.txt"
fail() {
    local anr
    echo "::error::$*"
    if [ ! -e "$out/app-log.txt" ]; then
        : > "$out/logcat.txt"
        read_logcat > "$out/logcat.txt" 2> /dev/null || true
        anr=$(own_anr "$out/logcat.txt")
        if [ -n "$anr" ] && [[ "$*" != *"(ANR)"* ]]; then
            echo "::error::Pubky Maps had stopped responding (ANR) and Android closed it: $anr"
        fi
        python3 -I "$(dirname "${BASH_SOURCE[0]}")/app_log.py" "$out/logcat.txt" "$pkg" > "$out/app-log.txt" 2>&1 || true
        echo "::group::The app's last log lines"
        cat "$out/app-log.txt"
        echo "::endgroup::"
    fi
    exit 1
}

# shellcheck source=anr-lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/anr-lib.sh"

# Reads logcat with `adb logcat -d "$@"` only when a device is attached (`timeout 5 adb get-state`),
# bounded by `timeout 30`, so a disconnected or dead emulator fails fast instead of hanging on
# `- waiting for device -`.
read_logcat() {
    timeout 5 adb get-state > /dev/null 2>&1 || return 1
    timeout 30 adb logcat -d "$@"
}

# Clears logcat (`adb logcat -c`) and checks that no line holding $1 is left in
# `read_logcat "${@:2}"`: a clear that failed would leave an earlier step's lines, which a later count
# of such lines takes as this step's (a search the app did not log, a start time from the start
# before). Tries 3 times, 1 s apart; returns 1 when the lines stay or the log cannot be read.
clear_logcat() {
    local pattern=$1 left try
    shift
    for try in 1 2 3; do
        if [ "$try" -gt 1 ]; then sleep 1; fi
        timeout 10 adb logcat -c > /dev/null 2>&1 || true
        read_logcat "$@" > "$out/cleared-logcat.txt" 2> /dev/null || return 1
        left=$(grep -c -- "$pattern" "$out/cleared-logcat.txt" || true)
        if [ "$left" -eq 0 ]; then return 0; fi
        echo "logcat still holds $left earlier lines with '$pattern' after clearing it (try $try of 3)" >&2
    done
    return 1
}

hide_error_dialogs

screenshot() { adb exec-out screencap -p > "$out/$1.png"; }

# The UI as uiautomator sees it, as the file $out/$1.xml; prints its path. Another app's "isn't
# responding" dialog (the emulator's launcher or System UI stall now and then, also long after boot)
# is dismissed and the screen read again, up to 3 reads, so a caller reading a switch or a text sees
# the app, not the dialog. A read right after a dismissal can fail while the dialog goes away (no
# hierarchy in the file, at most cat's error, which adb exec-out passes on as output); it is read
# again too. On this app's own dialog it fails and prints nothing. Read it as
# `name=$(dump_ui ...) || exit 1` on a line of its own (not `local name=$(...)`, which returns
# local's status), so the script stops there: inside another command's arguments the failure ends
# only that command substitution, and a check that a node does not show would pass
# (emulator-lib-check.py holds scripts/ci/*.sh to this). Functions that call `dump_ui`
# (`wait_for`, `scroll_to`, `tap_to`, ...) have the same rule inside `$(...)`: only
# `name=$(...) || fail ...` (or `|| exit 1`, never `local name=$(...)`); an optional `wait_for`
# runs in the main shell (`if wait_for ... > "$out/xy"; then ...`). As scripts/ci/emulator.py's dump().
dump_ui() {
    local file="$out/$1.xml" dismissed=false read
    for read in 1 2 3; do
        adb shell rm -f /sdcard/ui.xml || true
        adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 || true
        adb exec-out cat /sdcard/ui.xml > "$file" 2>/dev/null || true
        if dismiss_anr_dialog "$file" >&2; then
            dismissed=true
        elif ! $dismissed || grep -q "<hierarchy" "$file"; then
            break
        fi
        [ "$read" = 3 ] || sleep 1
    done
    echo "$file"
}

# Bounds of the first node whose content-desc or text is $2 in dump $1, as "x1 y1 x2 y2".
bounds_of() {
    python3 -I - "$1" "$2" <<'PY'
import re, sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except (ET.ParseError, OSError):
    sys.exit(1)
for node in root.iter("node"):
    if sys.argv[2] in (node.get("content-desc"), node.get("text")):
        nums = re.findall(r"-?\d+", node.get("bounds") or "")
        if len(nums) == 4:
            print(" ".join(nums))
            sys.exit(0)
sys.exit(1)
PY
}

# Centre of the first node whose content-desc or text is $2 in dump $1, as "x y".
centre_of() {
    local bounds x1 y1 x2 y2
    bounds=$(bounds_of "$1" "$2") || return 1
    read -r x1 y1 x2 y2 <<< "$bounds"
    echo "$(((x1 + x2) / 2)) $(((y1 + y2) / 2))"
}

# A system "<app> isn't responding" dialog in dump $1: fails when it is about this app; for another
# app it taps "Wait" and returns 0. Returns 1 when the dump holds no such dialog.
dismiss_anr_dialog() {
    local title xy
    grep -q "isn.t responding" "$1" 2> /dev/null || return 1
    title=$(python3 -I -c "
import re, sys
m = re.search(r'text=\"([^\"]*) isn.t responding\"', open(sys.argv[1], errors='replace').read())
print(m.group(1) if m else '')" "$1")
    [ -n "$title" ] || return 1
    if [ "$title" = "Pubky Maps" ]; then fail "Pubky Maps is not responding (ANR)"; fi
    echo "dismissing an ANR dialog of $title"
    echo "$title" >> "$out/anr-dialogs.txt"
    if xy=$(centre_of "$1" "Wait"); then adb shell input tap $xy; fi
}

# "true" or "false": the checked state of the switch row holding the text $2 in dump $1.
checked_of() {
    python3 -I - "$1" "$2" <<'PY'
import sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except (ET.ParseError, OSError):
    sys.exit(1)
parents = {child: parent for parent in root.iter() for child in parent}
for node in root.iter("node"):
    if node.get("text") == sys.argv[2]:
        while node is not None and node.get("checkable") != "true":
            node = parents.get(node)
        if node is not None:
            print(node.get("checked"))
            sys.exit(0)
sys.exit(1)
PY
}

# Waits up to $2 seconds for a node labelled $1; prints its centre.
wait_for() {
    local deadline=$((SECONDS + $2)) dump
    while ((SECONDS < deadline)); do
        dump=$(dump_ui "wait") || exit 1
        if centre_of "$dump" "$1"; then return 0; fi
        sleep 2
    done
    return 1
}

# Waits up to $2 seconds for a node labelled $1 whose bounds match in two dumps 1 s apart
# (so a screen transition or sheet animation has finished before tapping); prints its centre.
wait_settled() {
    local deadline=$((SECONDS + $2)) dump bounds prev="" x1 y1 x2 y2
    while ((SECONDS < deadline)); do
        dump=$(dump_ui "wait") || exit 1
        if bounds=$(bounds_of "$dump" "$1"); then
            if [ "$bounds" = "$prev" ]; then
                read -r x1 y1 x2 y2 <<< "$bounds"
                echo "$(((x1 + x2) / 2)) $(((y1 + y2) / 2))"
                return 0
            fi
            prev=$bounds
        else
            prev=""
        fi
        sleep 1
    done
    return 1
}

# Waits up to $2 seconds until no node is labelled $1 (a sheet that left, a control it took away).
wait_gone() {
    local deadline=$((SECONDS + $2)) dump
    while ((SECONDS < deadline)); do
        dump=$(dump_ui "wait") || exit 1
        if ! centre_of "$dump" "$1" > /dev/null; then return 0; fi
        sleep 2
    done
    return 1
}

# How many other apps' "isn't responding" dialogs the reads have dismissed so far.
anr_dialogs() {
    if [ -e "$out/anr-dialogs.txt" ]; then wc -l < "$out/anr-dialogs.txt"; else echo 0; fi
}

# Taps $1 ("x y", the centre of the node labelled $2) and waits up to $4 seconds for a node labelled
# $3, the page the tap opens; prints its centre. Another app's "isn't responding" dialog can open
# between the read that found $2 and the tap, which then falls on the dialog and is lost (main
# b8afa4db: the tap on the Map style, light row of Server lists came while Pixel Launcher's dialog
# showed, and the list never opened). So once a read after the tap dismissed such a dialog, the next
# read that shows $2 and no $3 taps $2 again where it is now (a read that ends empty or on the dialog
# again leaves that tap owed). A tap that falls on the dialog's own buttons closes it unseen and is
# not tapped again. Only for a tap that opens a page: a switch or a choice tapped twice would undo
# itself.
tap_to() {
    local xy=$1 deadline=$((SECONDS + $4)) dialogs owed=false dump
    dialogs=$(anr_dialogs)
    adb shell input tap $xy
    while ((SECONDS < deadline)); do
        dump=$(dump_ui "wait") || exit 1
        if centre_of "$dump" "$3"; then return 0; fi
        if [ "$(anr_dialogs)" != "$dialogs" ]; then
            dialogs=$(anr_dialogs)
            owed=true
        fi
        if $owed && xy=$(centre_of "$dump" "$2"); then
            owed=false
            echo "tapping \"$2\" again: its tap may have fallen on that dialog" >&2
            adb shell input tap $xy
        fi
        sleep 2
    done
    return 1
}

# Presses Back and waits up to $2 seconds until no node is labelled $1; Back is pressed again when another
# app's "isn't responding" dialog was dismissed meanwhile, as the first may have gone to it.
back_until_gone() {
    local label=$1 deadline=$((SECONDS + $2)) dialogs dump
    dialogs=$(anr_dialogs)
    adb shell input keyevent KEYCODE_BACK
    while ((SECONDS < deadline)); do
        dump=$(dump_ui "wait") || exit 1
        if ! centre_of "$dump" "$label" > /dev/null; then return 0; fi
        if [ "$(anr_dialogs)" != "$dialogs" ]; then
            dialogs=$(anr_dialogs)
            adb shell input keyevent KEYCODE_BACK
        fi
        sleep 2
    done
    return 1
}

# Opens Map layers and raises its panel ($1: what for). It opens over half the screen, where the dump
# holds only the first row of "On the map": uiautomator leaves out what is below the edge. One tap on the
# handle raises it to its full height; a second would lower it again.
open_layers() {
    local xy half
    xy=$(wait_for "Map layers" 15) || fail "no Map layers button ($1)"
    tap_to "$xy" "Map layers" "On the map" 10 > /dev/null || fail "the layers panel did not open ($1)"
    xy=$(wait_for "Drag handle" 5) || fail "no handle on the layers panel ($1)"
    half=${xy#* }
    adb shell input tap $xy
    for _ in 1 2 3; do
        sleep 1
        xy=$(wait_for "Drag handle" 5) || fail "the layers panel closed instead of rising ($1)"
        if [ "${xy#* }" -lt "$half" ]; then return 0; fi
    done
    fail "the layers panel did not rise from half the screen ($1)"
}

# Puts the centre of the row labelled $1 in the open layers panel into $layer_xy, scrolling down to it
# when it is below the edge or in the navigation bar; returns 1 when the panel has no such row. Not for
# `$(...)`: it runs in the main shell.
layer_row() {
    local dump step
    for step in 1 2 3 4; do
        dump=$(dump_ui "layers") || exit 1
        if layer_xy=$(centre_of "$dump" "$1") && [ "${layer_xy#* }" -lt 2270 ]; then return 0; fi
        [ "$step" = 4 ] || { adb shell input swipe 540 1900 540 1300 600; sleep 1; }
    done
    return 1
}

# layer_switch NAME STATE: taps the layer's switch in Map layers, expects it at STATE, closes the panel.
# Every script that switches a layer uses it. The handle tells that the panel closed: unlike a row, it is
# in the dump wherever the panel is scrolled.
layer_switch() {
    local name="$1" want="$2" state dump
    open_layers "$name"
    layer_row "$name" || fail "the layers panel has no $name"
    adb shell input tap $layer_xy  # not tap_to: a switch tapped twice would undo itself
    sleep 1
    dump=$(dump_ui "layer-${name// /-}-$want") || exit 1
    state=$(checked_of "$dump" "$name") || true
    [ "$state" = "$want" ] || fail "the switch did not turn $name to $want (it is ${state:-not found})"
    back_until_gone "Drag handle" 15 || fail "Back did not close the layers panel ($name)"
}

# Fails when the app crashed or stopped responding ($1: the step); a Java crash names the process, a
# native one (MapLibre) shows it in the tombstone header, an ANR is the system's "ANR in" line.
check_no_crash() {
    local anr
    : > "$out/crash.txt"
    read_logcat -b crash > "$out/crash.txt" 2> /dev/null || fail "could not read crash log ($1)"
    if grep -qE "Process: $pkg|>>> $pkg <<<" "$out/crash.txt"; then
        fail "the app crashed ($1); see crash.txt"
    fi
    : > "$out/system.txt"
    read_logcat -b system > "$out/system.txt" 2> /dev/null || fail "could not read system log ($1)"
    anr=$(own_anr "$out/system.txt")
    if [ -n "$anr" ]; then
        fail "Pubky Maps is not responding (ANR) ($1): $anr"
    fi
}

# Fails when the app crashed or is not the resumed activity.
check_alive() {
    check_no_crash "$1"
    adb shell dumpsys activity activities | grep -E "topResumedActivity|mResumedActivity" > "$out/resumed.txt" || true
    grep -q "$pkg/" "$out/resumed.txt" || fail "the app is not the resumed activity ($1): $(cat "$out/resumed.txt")"
}

# Saves the log and fails when StrictMode caught our code ($1: the step); scripts/ci/strict_mode.py.
check_strict_mode() {
    : > "$out/logcat.txt"
    read_logcat > "$out/logcat.txt" 2> /dev/null || fail "could not read logcat ($1)"
    python3 -I "$(dirname "${BASH_SOURCE[0]}")/strict_mode.py" "$out/logcat.txt" || fail "StrictMode caught our code ($1)"
}
