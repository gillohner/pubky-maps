#!/usr/bin/env bash
# Smoke test on a running emulator: install the APK, start the app, wait until the map has drawn
# and hold the start time to a budget, open Settings and each settings page, pick the Dark
# theme and check it stays after a restart (a second start held to a budget), open the
# open-source licences and swipe to their end, then go back with the system back button; move the
# map with a link and check that the next start opens it there, then switch the theme during a pan
# (finger down), after a fast fling (finger lifted) and press Back right after a pan and check that
# the panned view is stored. Before that, turn the
# street-level photo layer on over Paris and off again. Fails on a crash or when the app is not in front.
# Screenshots, the UI dumps, the start times and the log go to <out dir>.
# Usage: emulator-smoke.sh <apk> <out dir> [--boot-again-without-network]
set -euo pipefail

if [ "$#" -lt 2 ] || [ "$#" -gt 3 ] || { [ "$#" -eq 3 ] && [ "$3" != "--boot-again-without-network" ]; }; then
    echo "Usage: $0 <apk> <out dir> [--boot-again-without-network]" >&2
    exit 2
fi

apk=$1
out=$2
boot_again=${3:-}
pkg=to.pubky.maps
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$out"

# Wait until the default map tile hosts resolve on the phone and keep resolving before starting
# the app (a boot with no DNS otherwise draws no map and fails with "Retry notice shown"). With
# --boot-again-without-network and $GITHUB_OUTPUT set, a boot without network writes
# network=missing, saves logcat.txt, and ends 0 so the workflow runs the suite on a new boot.
wait_args=(--env-prefix SMOKE_DNS --boot-again-note "the smoke test runs once more on a new boot")
if [ -n "$boot_again" ]; then
    wait_args+=("$boot_again")
fi
wait_status=0
python3 -I "$here/tile_hosts_wait.py" "${wait_args[@]}" || wait_status=$?
if [ "$wait_status" != 0 ]; then
    if timeout 5 adb get-state > /dev/null 2>&1; then
        timeout 30 adb logcat -d > "$out/logcat.txt" 2> /dev/null || true
    fi
    if [ "$wait_status" = 3 ]; then
        exit 0
    fi
    exit "$wait_status"
fi

# The theme-switch step below leaves the emulator in the light theme the next tests expect.
trap 'adb shell cmd uimode night no > /dev/null 2>&1 || true' EXIT

# shellcheck source=scripts/ci/emulator-lib.sh
source "$here/emulator-lib.sh"

# How long a start may take until the map has drawn its first whole view (Android's "Fully drawn",
# see check_start_time). The budgets are for this CI emulator (software GPU, shared runner), which is
# several times slower than a phone; the plan's target is under 1 s on a mid-range phone. On it the
# first start, which fetches the style and tiles over the network, took 10-18 s, and the restart,
# which has them in MapLibre's cache, 5-8 s. Runners differ up to about 2x, so each budget is over
# twice the slowest run: it fails a start that stalls for more than about 27 s (first) or 12 s
# (restart), or got several times slower, not a slow runner or a single short network wait.
first_start_budget_ms=45000
restart_budget_ms=20000

# Prints the last start's times from Android's "Displayed" and "Fully drawn" lines (start_time.py) and
# fails when its map took longer than $2 ms; waits up to a minute for the map. $1 names the start. When
# no "Fully drawn" line comes, the failure says whether the app logged its map drawn (it calls
# reportFullyDrawn then, so Android dropped the report) or not (MapLibre never went idle with a style
# from the list in place).
check_start_time() {
    local status=3
    for _ in $(seq 1 30); do
        read_logcat > "$out/start-logcat-$1.txt" 2> /dev/null || fail "could not read start logcat ($1)"
        grep -E "Displayed |Fully drawn | PubkyMapsMap: map drawn|Start proc [0-9]+:$pkg/" "$out/start-logcat-$1.txt" > "$out/start-$1.txt" || true
        status=0
        python3 -I "$here/start_time.py" "$out/start-$1.txt" "$pkg" "$1" "$2" || status=$?
        [ "$status" = 3 ] || [ "$status" = 4 ] || break
        sleep 2
    done
    [ "$status" = 4 ] && fail "the app logged its map of the $1 start drawn, but Android wrote no \"Fully drawn\" line for it after a minute; see start-$1.txt"
    [ "$status" = 3 ] && fail "no \"Displayed\" and \"Fully drawn\" lines of the $1 start of $pkg after a minute, and the app did not log its map drawn; see start-$1.txt"
    [ "$status" = 0 ] || fail "the map of the $1 start took longer than its budget; see start-$1.txt"
}

adb install -r "$apk"
# A log buffer large enough to keep StrictMode's reports and the start's lines until the end.
adb logcat -G 16M || true
adb logcat -c || true
adb logcat -b crash -c || true
started=$(adb shell am start -W -n "$pkg/.android.MainActivity" 2>&1) || true
echo "$started"
if grep -q "Error" <<< "$started"; then fail "the app did not start: $started"; fi

wait_for "Show my location" 60 > /dev/null || fail "the map screen did not appear"
check_alive "map screen"

# The map has drawn once the middle of the screen holds many colours and no single colour covers
# almost all of it (land, water and labels, not one flat background). Tiles come over the network,
# so give it time.
drawn=false
for _ in $(seq 1 30); do
    dump_ui map-wait > /dev/null
    screenshot map || { sleep 3; continue; }
    stats=$(python3 -I "$here/png_stats.py" "$out/map.png" 0.1 0.2 0.9 0.8) || stats="0 1.000"
    read -r colours dominant <<< "$stats"
    echo "map: $colours colours, most common $dominant"
    if ((colours >= 40)) && python3 -I -c "import sys; sys.exit(float(sys.argv[1]) >= 0.9)" "$dominant"; then
        drawn=true
        break
    fi
    sleep 3
done
check_alive "map drawn"
# The could-not-load notice means every style failed, even if the screen looks busy.
dump=$(dump_ui map) || exit 1
if centre_of "$dump" "Retry" > /dev/null; then fail "the map could not load any style (Retry notice shown)"; fi
$drawn || fail "the map did not draw ($colours colours, most common $dominant in the middle of the screen)"

# Let the remaining tiles and labels arrive: keep screenshotting until two in a row are identical.
for _ in $(seq 1 10); do
    sleep 3
    screenshot map-next || continue
    if cmp -s "$out/map.png" "$out/map-next.png"; then break; fi
    mv "$out/map-next.png" "$out/map.png"
done
rm -f "$out/map-next.png"
check_start_time first "$first_start_budget_ms"

# Signed out, the start built no Rust core: a user who never signs in runs no DHT node (core_threads.py).
pid=$(adb shell pidof "$pkg" | tr -d '\r') || fail "the app was not running for the core-thread check"
adb shell ps -T -p "$pid" > "$out/threads-signed-out.txt" || true
python3 -I "$here/core_threads.py" "$out/threads-signed-out.txt" || fail "the signed-out start built the Rust core; see threads-signed-out.txt"

open_settings() {
    local xy
    xy=$(wait_for "You" 10) || fail "no You button"
    tap_to "$xy" "You" "Settings" 15 > /dev/null || fail "You did not open"
    screenshot you
    check_alive "you"
    xy=$(wait_settled "Settings" 10) || fail "no Settings button on You"
    tap_to "$xy" "Settings" "Theme" 15 > /dev/null || fail "Settings did not open"
}

# Scrolls to the row labelled $1, taps it, waits for $2 on the page it opens, screenshots it as $3,
# goes back and waits for $4 on the page it came from.
visit() {
    local xy
    xy=$(scroll_to "$1") || fail "no \"$1\" row"
    tap_to "$xy" "$1" "$2" 15 > /dev/null || fail "\"$1\" did not open (no \"$2\")"
    screenshot "$3"
    check_alive "$3"
    adb shell input keyevent KEYCODE_BACK
    wait_for "$4" 15 > /dev/null || fail "back from \"$1\" did not return (no \"$4\")"
}

# Swipes the page up until a node labelled $1 stays at the same bounds in two dumps 1 s apart
# and clear of the bottom edge (the gesture bar); prints its centre. $2 lowers that edge for a
# page's last row, which the list cannot scroll further up than just over the navigation bar (its
# centre near y 2180 to 2240). A row that a swipe threw up behind the page's top bar (it ends near
# y 231) is still in the dump, but a tap there falls on the bar: a slow swipe, which does not
# fling, brings it down again.
scroll_to() {
    local bounds x1 y1 x2 y2 y next limit=${2:-1900}
    local dump
    for _ in $(seq 1 12); do
        dump=$(dump_ui scroll) || exit 1
        if bounds=$(bounds_of "$dump" "$1"); then
            read -r x1 y1 x2 y2 <<< "$bounds"
            y=$(((y1 + y2) / 2))
            if [ "$y" -ge 280 ] && [ "$y" -lt "$limit" ]; then
                for _ in $(seq 1 5); do
                    sleep 1
                    dump=$(dump_ui scroll) || exit 1
                    if ! next=$(bounds_of "$dump" "$1"); then
                        if [ "$y" -lt 800 ]; then y=0; else y=$limit; fi
                        break
                    fi
                    if [ "$next" = "$bounds" ]; then
                        read -r x1 y1 x2 y2 <<< "$bounds"
                        echo "$(((x1 + x2) / 2)) $(((y1 + y2) / 2))"
                        return 0
                    fi
                    read -r x1 y1 x2 y2 <<< "$next"
                    y=$(((y1 + y2) / 2))
                    bounds=$next
                    if [ "$y" -lt 280 ] || [ "$y" -ge "$limit" ]; then break; fi
                done
                if [ "$y" -ge 280 ] && [ "$y" -lt "$limit" ]; then
                    continue
                fi
            fi
            if [ "$y" -lt 280 ]; then
                adb shell input swipe 540 900 540 1400 1000
                sleep 1
                continue
            fi
        fi
        adb shell input swipe 540 1800 540 1000 600
        sleep 1
    done
    return 1
}

# Swipes the page down to its top.
scroll_top() {
    adb shell input swipe 540 800 540 2000 300
    adb shell input swipe 540 800 540 2000 300
    sleep 1
}

open_settings
screenshot settings
check_alive "settings"

# Every settings page: Server lists and one list, What is stored online, Open in other apps. Server
# lists is in the Servers group, at the bottom edge of the first screen: scroll it up first.
xy=$(scroll_to "Server lists") || fail "no Server lists row"
tap_to "$xy" "Server lists" "Map style, light" 15 > /dev/null || fail "Server lists did not open"
screenshot servers
check_alive "servers"
# One server list, and its Add server page.
xy=$(wait_for "Map style, light" 10) || fail "no Map style, light row"
xy=$(tap_to "$xy" "Map style, light" "Add server" 15) || fail "the Map style, light list did not open"
screenshot server-list
check_alive "server list"
tap_to "$xy" "Add server" "Added at the end of Map style, light. Move it to the top to use it first." 15 > /dev/null ||
    fail "the Add server page did not open"
screenshot add-server
check_alive "add server page"
adb shell input keyevent KEYCODE_BACK
wait_for "OpenFreeMap Liberty" 15 > /dev/null || fail "back from Add server did not return to the list"
adb shell input keyevent KEYCODE_BACK
wait_for "Map style, dark" 15 > /dev/null || fail "back from the server list did not return to Server lists"
adb shell input keyevent KEYCODE_BACK
# Local rules: a heading only Settings has, just above the row (Server lists is also the title of the page it leaves).
wait_for "Local rules" 15 > /dev/null || fail "back from Server lists did not return to Settings"
scroll_top
visit "What is stored online" "Bookmarks" stored-online "Open in other apps"
visit "Open in other apps" "Organic Maps" open-in "What is stored online"

# Whether dump $1 shows Settings' Theme row reading $2 with no theme dialog over it: of the three
# choices only that one is on screen (the dialog lists all three).
theme_reads() {
    local choice
    for choice in "Same as the phone" "Light" "Dark"; do
        if [ "$choice" = "$2" ]; then
            grep -q "text=\"$choice\"" "$1" || return 1
        elif grep -q "text=\"$choice\"" "$1"; then
            return 1
        fi
    done
}

# A setting survives a restart: pick Dark in Settings > Theme, restart the app, look again (the map
# starts in its dark style), and go back to Same as the phone. The Theme row is the Map group's first,
# near the top: back at the top, it shows with its summary (no text off screen is in a dump). The
# list keeps its place under the dialog.
scroll_top
xy=$(scroll_to "Theme") || fail "no Theme row"
dump=$(dump_ui theme-before) || exit 1
theme_reads "$dump" "Same as the phone" || fail "Theme is not Same as the phone by default"
xy=$(tap_to "$xy" "Theme" "Dark" 10) || fail "the Theme dialog did not open"
adb shell input tap $xy  # not tap_to: a choice
sleep 2
dump=$(dump_ui theme-dark) || exit 1
theme_reads "$dump" "Dark" || fail "Theme did not change to Dark"
screenshot settings-dark
# Back on the map before the timed restart, so the dark style, its sprite and fonts are fetched here
# and the restart has them in MapLibre's cache, as the budget assumes.
adb shell input keyevent KEYCODE_BACK
wait_for "You" 15 > /dev/null || fail "back from Settings did not return to You in Dark"
adb shell input keyevent KEYCODE_BACK
wait_for "Show my location" 15 > /dev/null || fail "back from You did not return to the map in Dark"
sleep 10
screenshot map-dark
check_alive "the map in Dark"
adb shell am force-stop "$pkg"
started=$(adb shell am start -W -n "$pkg/.android.MainActivity" 2>&1) || true
if grep -q "Error" <<< "$started"; then fail "the app did not start again: $started"; fi
wait_for "Show my location" 60 > /dev/null || fail "the map screen did not appear after the restart"
# Before Settings: the map leaves the screen there and would not report.
check_start_time restart "$restart_budget_ms"
screenshot map-dark-after-restart
open_settings
xy=$(scroll_to "Theme") || fail "no Theme row after the restart"
dump=$(dump_ui theme-after) || exit 1
theme_reads "$dump" "Dark" || fail "Theme Dark was not kept across the restart"
xy=$(tap_to "$xy" "Theme" "Same as the phone" 10) || fail "the Theme dialog did not open after the restart"
adb shell input tap $xy  # not tap_to: a choice
sleep 2
dump=$(dump_ui theme-back) || exit 1
theme_reads "$dump" "Same as the phone" || fail "Theme did not go back to Same as the phone"
check_alive "settings after the restart"

# The open-source licences: the Gradle libraries and the Rust crates of the core in one list. Swipe
# through all of it: every item is composed once, so a broken entry crashes here.
# The last row of Settings: it stops just over the navigation bar.
xy=$(scroll_to "Open-source licences" 2300) || fail "no Open-source licences row"
tap_to "$xy" "Open-source licences" "aead" 20 > /dev/null || fail "the licence list has no Rust crates (no aead)"
screenshot licences
check_alive "licences"
for _ in $(seq 1 90); do adb shell input swipe 540 2000 540 400 150; done
sleep 2
check_alive "licences, scrolled to the end"
wait_for "zeroize" 10 > /dev/null || fail "the end of the licence list did not show (no zeroize)"
screenshot licences-end
adb shell input keyevent KEYCODE_BACK
wait_for "Open-source licences" 15 > /dev/null || fail "back from the licences did not return to Settings"

adb shell input keyevent KEYCODE_BACK
wait_for "You" 15 > /dev/null || fail "back from Settings did not return to You"
adb shell input keyevent KEYCODE_BACK
wait_for "Show my location" 15 > /dev/null || fail "back from You did not return to the map"
sleep 3
screenshot map-after-back
check_alive "back to the map"

# An empty map tap and a pan/fling keep the controls visible and Map layers tappable.
adb shell input tap 540 900  # not tap_to: tapping the empty map
xy=$(wait_for "Map layers" 5) || fail "Map layers disappeared after an empty map tap"
tap_to "$xy" "Map layers" "Street view" 10 > /dev/null || fail "Map layers did not open after an empty map tap"
adb shell input keyevent KEYCODE_BACK
wait_gone "Street view" 20 || fail "Back did not close Map layers after an empty tap"

adb shell input swipe 540 1600 540 700 250
xy=$(wait_for "Map layers" 5) || fail "Map layers disappeared after a pan"
tap_to "$xy" "Map layers" "Street view" 10 > /dev/null || fail "Map layers did not open after a pan"
adb shell input keyevent KEYCODE_BACK
wait_gone "Street view" 20 || fail "Back did not close Map layers after a pan"

# "outage" when the map's notice says no Panoramax server answered, in dump $1, alone ("Can't reach
# street-level photos") or with another missing part ("Some services can't be reached"); else fails.
street_photos_outage() {
    python3 -I - "$1" <<'PY'
import sys, xml.etree.ElementTree as ET
try:
    texts = [node.get("text") or "" for node in ET.parse(sys.argv[1]).getroot().iter("node")]
except ET.ParseError:
    sys.exit(1)
if not any(text in ("Can't reach street-level photos", "Some services can't be reached") for text in texts):
    sys.exit(1)
PY
}
# The centre of the map's credits chip (TalkBack's "Map data: …") in dump $1.
credits_chip() {
    python3 -I - "$1" <<'PY'
import re, sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except ET.ParseError:
    sys.exit(1)
for node in root.iter("node"):
    if (node.get("content-desc") or "").startswith("Map data"):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
sys.exit(1)
PY
}
# "photos" when Map data (opened from the credits chip) names Panoramax, "outage" when the map's notice
# says no Panoramax server answered; returns 1 while neither shows yet. Leaves Map data closed again.
# Writes "photos" or "outage" when found (returns 0), returns 1 while neither shows yet, or 2 when
# Back did not close Map data. Runs in the main shell (`> "$out/street-photos-shown"`) so this
# app's own ANR stops the script at once instead of ending only a command substitution.
street_photos_shown() {
    local dump xy
    local data
    dump=$(dump_ui street-photos) || exit 1
    xy=$(credits_chip "$dump") || return 1
    adb shell input tap $xy  # not tap_to: the chip is found by the start of its label, which names the style's credits; the loop around this tries again
    wait_for "Report a map error" 10 > /dev/null || return 1
    data=$(dump_ui map-data) || exit 1
    adb shell input keyevent KEYCODE_BACK
    wait_for "Show my location" 10 > /dev/null || return 2
    if grep -q "Panoramax" "$data"; then echo photos; return 0; fi
    # Map data names no Panoramax yet: the outage counts once the notice says it (the credit is asked
    # first, as "Some services can't be reached" may name another part).
    if street_photos_outage "$dump"; then echo outage; return 0; fi
    return 1
}
# Taps Map layers, then the street-level photos switch, expects it at $1 afterwards, and closes the
# panel with Back.
switch_street_photos() {
    local xy state dump
    xy=$(wait_for "Map layers" 15) || fail "no Map layers button"
    xy=$(tap_to "$xy" "Map layers" "Street view" 10) || fail "the layers panel did not open"
    adb shell input tap $xy  # not tap_to: a switch
    sleep 1
    dump=$(dump_ui "layers-$1") || exit 1
    state=$(checked_of "$dump" "Street view") || true
    [ "$state" = "$1" ] || fail "the switch did not turn street-level photos to $1 (it is ${state:-not found})"
    screenshot "layers-$1"
    adb shell input keyevent KEYCODE_BACK
    # Back closes the panel and leaves the map (my location is out of TalkBack's and uiautomator's
    # reach while the panel is open); a Back that left the app would show neither.
    wait_for "Show my location" 10 > /dev/null || fail "Back did not close the layers panel back to the map"
    # The panel slides out before it leaves.
    wait_gone "Street view" 20 || fail "Back did not close the layers panel"
    check_alive "layers panel closed"
}
# The street-level photo layer on the live map, over Paris, where Panoramax has many photos: once a
# server of the list named its tiles the credits name Panoramax and the map has its layers (whether
# MapLibre drew the tiles shows only on the screenshot, street-photos.png, and as no crash). A
# Panoramax outage is only a warning: the app named it in its notice as it should. The switch is kept
# in the settings, so it goes off again for the steps after.
started=$(adb shell am start -W -a android.intent.action.VIEW -d "'geo:48.8606,2.3376?z=16'" -p "$pkg" 2>&1) || true
if grep -q "Error" <<< "$started"; then fail "the map link to Paris did not reach the app: $started"; fi
# The link opens its point's page in the sheet, where Layers and my location ride on the sheet;
# closing it leaves the map at Paris.
wait_for "Drag handle" 20 > /dev/null || fail "the map link to Paris opened no page"
wait_for "Map layers" 5 > /dev/null || fail "Map layers did not show over the Paris place sheet"
adb shell input keyevent KEYCODE_BACK
wait_gone "Drag handle" 20 || fail "Back did not close the page of the map link to Paris"
switch_street_photos true
shown=""
for _ in $(seq 1 15); do
    rc=0
    street_photos_shown > "$out/street-photos-shown" || rc=$?
    if ((rc == 0)); then
        read -r shown < "$out/street-photos-shown"
        break
    fi
    ((rc == 2)) && fail "Back did not close Map data"
    sleep 2
done
case "$shown" in
    photos) echo "street-level photos: Panoramax credited in Map data" ;;
    outage) echo "::warning::no Panoramax server answered; the map named it in its notice" ;;
    *) fail "neither the Panoramax credit nor the outage notice after turning street-level photos on" ;;
esac
# Time for the tiles to arrive and draw.
sleep 6
screenshot street-photos
check_alive "street-level photos"
switch_street_photos false

# The map opens where the user left it: a map link moves it to Zürich, the camera rests there and
# the app stores the view; after a restart the stored view is still Zürich (a map that opened at
# the whole world would store that once its camera rested). The file is read through run-as, so
# only on a debug APK; release.yml's run on the published release APK skips this part.
# save_view NAME: copies the phone's stored map view into $out/map-view-NAME.json.
save_view() {
    adb shell run-as "$pkg" cat no_backup/map-view.json > "$out/map-view-$1.json" 2> /dev/null || true
}
# check_view_file NAME [LAT_FROM LAT_TO]: checks that map-view-NAME.json is at Zürich's longitude
# and zoom 14, with its latitude in the range (Zürich's 47.37 by default).
check_view_file() {
    python3 -I -c "
import json, sys
try:
    view = json.load(open(sys.argv[1], encoding='utf-8')).get('view') or {}
except ValueError:
    view = {}
lat_from, lat_to = float(sys.argv[3]), float(sys.argv[4])
ok = lat_from <= view.get('lat', 0) <= lat_to and abs(view.get('lon', 0) - 8.54) < 0.01 and abs(view.get('zoom', 0) - 14) < 0.5
print(sys.argv[2] + ':', view)
sys.exit(0 if ok else 1)" "$out/map-view-$1.json" "$1" "${2:-47.36}" "${3:-47.38}"
}
# expect_view NAME [LAT_FROM LAT_TO]: reads the stored view and checks it with check_view_file.
expect_view() {
    save_view "$1"
    check_view_file "$@"
}
# The latitude of the view kept as map-view-NAME.json.
view_lat() {
    python3 -I -c "import json, sys; print(json.load(open(sys.argv[1], encoding='utf-8'))['view']['lat'])" "$out/map-view-$1.json"
}
# south_range LAT MIN_DEG: latitude range [LAT - 0.1, LAT - MIN_DEG] south of LAT.
south_range() { python3 -I -c "import sys; lat = float(sys.argv[1]); min_deg = float(sys.argv[2]); print(lat - 0.1, lat - min_deg)" "$1" "$2"; }
# The latitude range of a pan's view: 0.005-0.1 degrees south of LAT (a pan that flings goes further).
south_of() { south_range "$1" 0.005; }
# The latitude range of a fast 800 px fling's view: >0.012 degrees south of LAT (an 800 px drag
# without a post-lift fling moves at most ~0.0092 degrees at zoom 14, so passing requires keeping
# the fling's updates after the finger lifted).
flung_south_of() { south_range "$1" 0.012; }
# mark_to_destroy NAME [WORD]: "MS EPOCH", milliseconds from the log line "WORD NAME" (WORD is
# "lift" unless given) to the next destroy of MainActivity, and the destroy's time in seconds since
# 1970; nothing before that destroy.
mark_to_destroy() {
    : > "$out/logcat-$1.txt"
    if timeout 5 adb get-state > /dev/null 2>&1; then
        timeout 30 adb logcat -d -v epoch -b main -b events > "$out/logcat-$1.txt" 2> /dev/null || true
    fi
    awk -v tag="${2:-lift} $1" 'index($0, "PubkyMapsSmoke") && index($0, tag) { up = $1 }
        up && /wm_on_destroy_called.*MainActivity/ { printf "%d %.3f\n", ($1 - up) * 1000, $1; exit }' "$out/logcat-$1.txt"
}
# The stored view's write time as stat prints it, or nothing.
written_at() { adb shell run-as "$pkg" stat -c %y no_backup/map-view.json 2> /dev/null || true; }
# The time of the first write of the stored view after the one at BEFORE, waiting up to SECONDS.
first_write_after() {
    local deadline=$((SECONDS + $2)) at
    while ((SECONDS < deadline)); do
        at=$(written_at)
        if [ -n "$at" ] && [ "$at" != "$1" ]; then echo "$at"; return; fi
    done
}
# Milliseconds from EPOCH (seconds since 1970) to the write time AT (as stat prints it).
ms_after() {
    python3 -I -c "
import datetime, sys
day, time, zone = sys.argv[1].split()
whole, _, frac = time.partition('.')
at = datetime.datetime.strptime(day + ' ' + whole + ' ' + zone, '%Y-%m-%d %H:%M:%S %z').timestamp()
print(round((at + float('0.' + (frac or '0')) - float(sys.argv[2])) * 1000))" "$1" "$2"
}
# A pan down (moves the finger up so the map pans south).
pan_down() {
    adb shell "input motionevent DOWN 540 1800; input motionevent MOVE 540 1400; input motionevent MOVE 540 1000; input motionevent MOVE 540 600"
}
pan_up() {
    pan_down
    adb shell "log -t PubkyMapsSmoke 'lift $1'; input motionevent UP 540 600; $2"
}
# Switches the theme up to 5 times during a move of KIND ("switch" with the finger down, or "fling"
# after a fast 800 px fling's finger has lifted) until a try first writes the stored view within 1 s
# of MainActivity's destroy and in the expected south range. Updates night ("yes"/"no") and last.
switch_theme_during_move() {
    local kind=$1 label=$2 proved=false try before written destroy switch_ms destroyed_at write_ms range moved
    for try in 1 2 3 4 5; do
        if [ "$night" = no ]; then night=yes; else night=no; fi
        before=$(written_at)
        if [ "$kind" = switch ]; then
            pan_down
            adb shell "log -t PubkyMapsSmoke 'switch switch-$try'; cmd uimode night $night"
        else
            adb shell "input swipe 540 1600 540 800 60; sleep 0.2; log -t PubkyMapsSmoke 'switch $kind-$try'; cmd uimode night $night"
        fi
        # Polled at once: the new map may write the view again after its rest (its camera comes back
        # from the saved state a few bits apart), so only the first write tells when it was stored.
        written=$(first_write_after "$before" 6 || true)
        if [ "$kind" = fling ]; then
            # Read immediately before the new map's 1 s rest can overwrite a frozen pre-lift write.
            save_view "$label-$try"
        else
            adb shell input motionevent UP 540 600
        fi
        destroy=""
        for _ in $(seq 1 15); do
            sleep 1
            destroy=$(mark_to_destroy "$kind-$try" switch)
            [ -z "$destroy" ] || break
        done
        [ -n "$destroy" ] || fail "MainActivity was not recreated after a theme switch"
        wait_for "Show my location" 60 > /dev/null || fail "the map did not come back after a theme switch"
        check_alive "theme switch ($kind)"
        # The new map draws before the next pan (and has rested long since).
        sleep 8
        read -r switch_ms destroyed_at <<< "$destroy"
        write_ms=""
        if [ -n "$written" ]; then write_ms=$(ms_after "$written" "$destroyed_at"); fi
        echo "theme switch ($kind) $try: switch to destroy $switch_ms ms, destroy to the view's first write ${write_ms:-unknown} ms"
        moved=false
        if [ "$kind" = fling ]; then
            range=$(flung_south_of "$last")
            if check_view_file "$label-$try" $range; then moved=true; fi
            save_view "$label-$try-after"
            last=$(view_lat "$label-$try-after" 2> /dev/null || echo "$last")
        else
            range=$(south_of "$last")
            if expect_view "$label-$try" $range; then moved=true; fi
            last=$(view_lat "$label-$try" 2> /dev/null || echo "$last")
        fi
        if $moved && ((${write_ms:-1000} < 1000 && ${write_ms:-1000} > -1000)); then proved=true; break; fi
    done
    $proved || fail "no theme switch ($kind) first wrote the view within 1 s of the destroy in 5 tries; see map-view-$label-*.json"
}
check_reopened_view() {
    started=$(adb shell am start -W -a android.intent.action.VIEW -d "'geo:47.37,8.54?z=14'" -p "$pkg" 2>&1) || true
    if grep -q "Error" <<< "$started"; then fail "the map link did not reach the app: $started"; fi
    stored=false
    for _ in $(seq 1 10); do
        sleep 2
        if expect_view link; then stored=true; break; fi
    done
    $stored || fail "the map's view at Zürich was not stored; see map-view-link.json"
    screenshot map-link
    adb shell am force-stop "$pkg"
    started=$(adb shell am start -W -n "$pkg/.android.MainActivity" 2>&1) || true
    if grep -q "Error" <<< "$started"; then fail "the app did not start a third time: $started"; fi
    wait_for "Show my location" 60 > /dev/null || fail "the map screen did not appear after the third start"
    # Longer than the camera's rest before a view is stored (VIEW_REST_MS, 1 s) once the map is up.
    sleep 8
    screenshot map-reopened
    check_alive "map reopened"
    expect_view reopened || fail "the map did not open where it was left (stored view changed); see map-view-reopened.json"
    # A pan, then the map leaves the screen at once, before its camera has rested for 1 s: it stores
    # the last view it showed. Each pan moves the finger up by 1,200 px (about 460 dp, about 0.013
    # degrees of latitude at zoom 14), so the map shows a view further south; the finger rests before
    # it lifts (each input call takes a few hundred ms), so the map mostly does not fling on; when
    # it does, south_of allows up to 0.1 degrees (about 7 pans). A first pan must be stored after its
    # rest: it shows that gestures reach the camera, and gives the software-drawn map time to draw
    # (it can stall for 8 s after a start, and a pan in a stall may not reach the camera before it
    # leaves). That pan flings too when it lands in the stall (2 and 4 pans' worth in runs
    # 45879166390 and 45879110548, each with an 8 s frame at the lift), so its range is south_of's.
    # The "lift" line is logged just before the finger lifts, so the camera's rest starts after it.
    pan_up first ""
    range=$(south_of "$(view_lat reopened)")
    stored=false
    for _ in $(seq 1 15); do
        sleep 2
        if expect_view rested $range; then stored=true; break; fi
    done
    $stored || fail "the view after a pan was not stored once the camera rested; see map-view-rested.json"
    last=$(view_lat rested)
    sleep 5
    # Two theme switches (Android recreates MainActivity while the map reports its camera moving):
    # 1) during a pan with the finger still down (gestureActive = true), and
    # 2) right after a fast 800 px fling's finger has lifted (gestureActive = false, fling active).
    # Together they prove both halves of saveRestingViews on leaving: the second check requires
    # >0.012 deg south (>~0.0092 deg max touch drag of an 800 px swipe at zoom 14) read before the
    # recreated map's 1 s rest, so a library change that resets cameraMoveReason at gesture end fails.
    # A try proves the save on leaving when the view is first written within 1 s of MainActivity's
    # destroy (the new map's rest ends later).
    night=no
    switch_theme_during_move switch switched
    switch_theme_during_move fling fling
    if [ "$night" = yes ]; then
        adb shell cmd uimode night no
        sleep 3
        wait_for "Show my location" 60 > /dev/null || fail "the map did not come back after the theme switched back"
        sleep 8
    fi
    # Back right after a pan, the case the user meets. This start has no launcher intent, so Back
    # finishes the activity (from the launcher, Android 12+ only moves the task back and the rest
    # still runs). Back destroys the activity 0.9-1.5 s after the lift on CI, so a rest can end
    # first, and the camera may still be moving (a fling, a frame stall): this checks that Back
    # stores the view, the theme switch above that the save on leaving does it.
    pan_up back "input keyevent KEYCODE_BACK"
    sleep 3
    check_no_crash "back right after a pan"
    destroy=$(mark_to_destroy back)
    lift_ms=${destroy%% *}
    echo "back: lift to destroy ${lift_ms:-unknown} ms"
    expect_view panned $(south_of "$last") || fail "the view at Back right after a pan was not stored; see map-view-panned.json"
}
# Waits up to 15 s for MainActivity's destroy after log tag "WORD NAME", failing early on a crash.
wait_for_destroy() {
    local name=$1 word=$2 step=$3 destroy=""
    for _ in $(seq 1 15); do
        check_no_crash "$step"
        destroy=$(mark_to_destroy "$name" "$word")
        [ -z "$destroy" ] || return 0
        sleep 1
    done
    check_no_crash "$step"
    fail "MainActivity was not destroyed ($step)"
}
check_release_activity_recreation() {
    local night_state started
    for night_state in yes no; do
        adb shell "log -t PubkyMapsSmoke 'switch release-$night_state'; cmd uimode night $night_state"
        wait_for_destroy "release-$night_state" switch "theme switch ($night_state)"
        wait_for "Show my location" 60 > /dev/null || fail "the map did not come back after theme switch ($night_state)"
        check_alive "theme switch ($night_state)"
    done
    adb shell am force-stop "$pkg"
    started=$(adb shell am start -W -a android.intent.action.VIEW -d "'geo:47.37,8.54?z=14'" -p "$pkg" 2>&1) || true
    if grep -q "Error" <<< "$started"; then fail "the map link did not reach the release app: $started"; fi
    wait_for "Drag handle" 60 > /dev/null || fail "the map link opened no page on the release app"
    adb shell input keyevent KEYCODE_BACK
    wait_gone "Drag handle" 20 || fail "Back did not close the page on the release app"
    adb shell "log -t PubkyMapsSmoke 'lift release-back'; input keyevent KEYCODE_BACK"
    wait_for_destroy release-back lift "back on the release app"
    check_no_crash "back on the release app"
}
if adb shell run-as "$pkg" true > /dev/null 2>&1; then
    check_reopened_view
else
    echo "not a debug APK (no run-as): checking release activity recreation and Back without stored view"
    check_release_activity_recreation
fi

check_strict_mode "smoke test"
echo "smoke test passed"
