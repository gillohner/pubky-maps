#!/usr/bin/env bash
# Offline regions on a running emulator: a region downloaded from a signed list, then drawn in
# Offline mode without a network. scripts/ci/regions_fixture.py makes the list (signed with a key
# made for the run, which the debug build trusts from its files) and the files it names, served on
# the runner through `adb reverse`: Liechtenstein's map (OpenMapTiles), the world map at zoom 0 to 6
# and the boundaries. Switzerland is listed with a file that is not there.
#
# 1. The map opens online at Vaduz, zoom 14 (the time to its first whole view is "online").
# 2. Settings > Offline maps > Europe > Liechtenstein downloads the region (and the world map) until
#    its row names its size and month; the time it takes and the files' sizes are logged.
# 3. Offline mode goes on, the phone into flight mode, and the map opens at Vaduz at zoom 8, 14 and
#    18 from the regions' style: each view must draw, with no "could not load" notice (zoom 14's
#    time to its first whole view is "offline").
# 4. On Zürich, zoom 10, where no region is on the phone, the map offers "Download Switzerland".
# The screenshots are <out dir>/regions-z<zoom>.png and chip.png; timings in timings.txt.
# Usage: emulator-regions.sh <apk> <out dir>
set -euo pipefail

apk=$1
out=$2
pkg=to.pubky.maps
port=8765
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$out"
# shellcheck source=scripts/ci/emulator-lib.sh
source "$here/emulator-lib.sh"

python3 -I "$here/regions_fixture.py" "$out/fixture/serve" "$port"
python3 -I -m http.server "$port" --bind 127.0.0.1 --directory "$out/fixture/serve" > "$out/server.log" 2>&1 &
server=$!
trap 'kill $server 2> /dev/null || true; adb reverse --remove tcp:'"$port"' > /dev/null 2>&1 || true; adb shell cmd connectivity airplane-mode disable > /dev/null 2>&1 || true' EXIT
adb reverse tcp:$port tcp:$port > /dev/null

vaduz_lat=47.1410
vaduz_lon=9.5209
: > "$out/timings.txt"

adb install -r "$apk" > /dev/null
adb shell am force-stop "$pkg"
adb shell pm clear "$pkg" > /dev/null
adb logcat -G 16M || true

# Copies $1 to the app's file $2 (relative to its data folder).
put() {
    adb push "$1" /data/local/tmp/pubky-maps-put > /dev/null
    adb shell chmod 644 /data/local/tmp/pubky-maps-put
    adb shell run-as "$pkg" mkdir -p "$(dirname "$2")"
    adb shell run-as "$pkg" cp /data/local/tmp/pubky-maps-put "$2"
    adb shell rm -f /data/local/tmp/pubky-maps-put
}

put "$out/fixture/regions-key.pub" files/region-probe/regions-key.pub
cat > "$out/settings.json" <<JSON
{"schemaVersion": 1, "servers": {"regions": [{"name": "Test list", "url": "http://127.0.0.1:$port/regions.json"}]},
 "regionsWifiOnly": false}
JSON
put "$out/settings.json" files/datastore/settings.json

# Starts the app with the map at $1,$2, zoom $3; logs the time to the map's first whole view as $4.
open_map() {
    printf '{"version":1,"view":{"lat":%s,"lon":%s,"zoom":%s}}' "$1" "$2" "$3" > "$out/map-view.json"
    adb shell am force-stop "$pkg"
    put "$out/map-view.json" no_backup/map-view.json
    adb logcat -c || true
    local started
    started=$(adb shell am start -W -n "$pkg/.android.MainActivity" 2>&1) || true
    if grep -q "Error" <<< "$started"; then fail "the app did not start: $started"; fi
    wait_for "Show my location" 60 > /dev/null || fail "the map screen did not appear (zoom $3)"
    if [ -n "${4:-}" ]; then
        local drawn=""
        for _ in $(seq 1 30); do
            drawn=$(adb logcat -d -s ActivityTaskManager:I | sed -n 's/.*Fully drawn [^ ]*: +\([0-9a-z]*\).*/\1/p' | tail -1)
            [ -n "$drawn" ] && break
            sleep 1
        done
        echo "$4 map drawn at zoom $3: ${drawn:-not reported}" | tee -a "$out/timings.txt"
    fi
}

# Waits up to $2 seconds until a text on screen holds $1; prints the dump's path.
wait_text() {
    local deadline=$((SECONDS + $2)) dump
    while ((SECONDS < deadline)); do
        dump=$(dump_ui "wait-text") || exit 1
        if grep -q "text=\"[^\"]*$1" "$dump"; then return 0; fi
        sleep 2
    done
    return 1
}

# Waits until the map of view $1 has drawn: at least $2 colours, no single colour over $3 of it,
# the same picture twice in a row.
expect_drawn() {
    local stats colours=0 dominant=1 before=""
    for _ in $(seq 1 30); do
        screenshot "$1"
        stats=$(python3 -I "$here/png_stats.py" "$out/$1.png" 0.05 0.2 0.95 0.8) || stats="0 1.000"
        read -r colours dominant <<< "$stats"
        if ((colours >= $2)) && python3 -I -c "import sys; sys.exit(float(sys.argv[1]) >= float(sys.argv[2]))" "$dominant" "$3"; then
            if [ "$stats" = "$before" ]; then
                echo "$1: $colours colours, most common $dominant"
                return 0
            fi
            before=$stats
        fi
        sleep 2
    done
    fail "the regions' map did not draw ($1): $colours colours, most common $dominant"
}

# 1. Online.
open_map "$vaduz_lat" "$vaduz_lon" 14 online
check_alive "online map"

# 2. Download Liechtenstein.
xy=$(wait_for "Settings" 30) || fail "no Settings button on the map"
xy=$(tap_to "$xy" "Settings" "Offline maps" 15) || fail "Settings did not open"
tap_to "$xy" "Offline maps" "Offline mode" 15 > /dev/null || fail "Offline maps did not open"
xy=$(wait_for "Europe" 60) || fail "the list of regions did not load (no Europe)"
xy=$(tap_to "$xy" "Europe" "Liechtenstein" 15) || fail "Europe's page did not open"
start=$SECONDS
adb shell input tap $xy  # not tap_to: a second tap would open the row's menu
if xy=$(wait_for "Download now" 3); then adb shell input tap $xy; fi  # not tap_to: it downloads
wait_text "December 2026" 300 || fail "Liechtenstein did not finish downloading; see wait-text.xml"
took=$((SECONDS - start))
bytes=$(python3 -I -c "import os,sys; print(sum(os.path.getsize(os.path.join(sys.argv[1], f)) for f in ('liechtenstein.openmaptiles.pmtiles', 'world.osm-vector.pmtiles')))" "$out/fixture/serve")
echo "download: $bytes bytes (Liechtenstein and the world map) fetched, checked and in place in ${took}s" | tee -a "$out/timings.txt"
screenshot downloaded
check_alive "region downloaded"

# 3. Offline mode on, no network.
adb shell input keyevent KEYCODE_BACK
xy=$(wait_for "Offline mode" 15) || fail "back on Offline maps, no Offline mode switch"
adb shell input tap $xy  # not tap_to: a switch tapped twice would undo itself
sleep 1
dump=$(dump_ui "offline-mode") || exit 1
[ "$(checked_of "$dump" "Offline mode")" = true ] || fail "Offline mode did not switch on"
adb shell cmd connectivity airplane-mode enable
for _ in $(seq 1 15); do
    adb shell dumpsys connectivity > "$out/connectivity.txt" 2> /dev/null || true
    grep -q "Active default network: none" "$out/connectivity.txt" && break
    sleep 1
done
grep -q "Active default network: none" "$out/connectivity.txt" || fail "the phone still has a network in flight mode"

for zoom in 8 14 18; do
    if [ "$zoom" = 14 ]; then open_map "$vaduz_lat" "$vaduz_lon" "$zoom" offline; else open_map "$vaduz_lat" "$vaduz_lon" "$zoom"; fi
    # At zoom 8 the region is a small part of the view: most of it is the world map's plain land.
    # Close up a street and two houses fill the screen.
    if ((zoom == 14)); then expect_drawn "regions-z$zoom" 30 0.9; else expect_drawn "regions-z$zoom" 10 0.97; fi
    dump=$(dump_ui "regions-z$zoom") || exit 1
    if grep -q "The map could not load" "$dump"; then fail "the regions' style did not load (zoom $zoom)"; fi
    # The empty field is named by its hint (content-desc); the hint's text is drawn, not a node of its own.
    grep -Eq '(text|content-desc)="Search offline"' "$dump" || fail "the search bar does not say Search offline (zoom $zoom)"
    check_alive "regions zoom $zoom"
    check_strict_mode "regions zoom $zoom"
done

# 4. A view without a region: the download chip.
open_map 47.3769 8.5417 10
wait_text "Download Switzerland" 30 || fail "no download chip on Zürich"
screenshot chip
check_alive "download chip"
echo "emulator-regions: ok"
