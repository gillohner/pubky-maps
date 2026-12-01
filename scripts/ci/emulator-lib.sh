#!/usr/bin/env bash
# Helpers for emulator checks. The caller sets $out (where dumps and screenshots go) and $pkg.

fail() {
    echo "::error::$*"
    adb logcat -d > "$out/logcat.txt" || true
    exit 1
}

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
# (emulator-lib-check.py holds scripts/ci/*.sh to this). As scripts/ci/emulator.py's dump().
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

# Centre of the first node whose content-desc or text is $2 in dump $1, as "x y".
centre_of() {
    python3 -I - "$1" "$2" <<'PY'
import re, sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except ET.ParseError:
    sys.exit(1)
for node in root.iter("node"):
    if sys.argv[2] in (node.get("content-desc"), node.get("text")):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
sys.exit(1)
PY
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

# Fails when the app crashed ($1: the step); a Java crash names the process, a native one (MapLibre)
# shows it in the tombstone header.
check_no_crash() {
    adb logcat -d -b crash > "$out/crash.txt" || true
    if grep -qE "Process: $pkg|>>> $pkg <<<" "$out/crash.txt"; then
        fail "the app crashed ($1); see crash.txt"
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
    adb logcat -d > "$out/logcat.txt" || true
    python3 -I "$(dirname "${BASH_SOURCE[0]}")/strict_mode.py" "$out/logcat.txt" || fail "StrictMode caught our code ($1)"
}
