#!/usr/bin/env bash
# Offline regions on a running emulator: a region downloaded from a signed list, then drawn in
# Offline mode without a network. scripts/ci/regions_fixture.py makes the list (signed with a key
# made for the run, which the debug build trusts from its files) and the files it names, served on
# the runner through `adb reverse`: Liechtenstein's map (OpenMapTiles) and its search file, the
# world map at zoom 0 to 6 and the boundaries. Switzerland is listed with a file that is not there.
#
# 1. The map opens online at Vaduz, zoom 14 (the time to its first whole view is "online").
# 2. Settings > Offline maps > Europe > Liechtenstein downloads the region (and the world map) until
#    its row names its size and month; the time it takes and the files' sizes are logged.
# 3. Offline mode goes on, the phone into flight mode, and the map opens at Vaduz at zoom 8, 14 and
#    18 from the regions' style: each view must draw, with no "could not load" notice (zoom 14's
#    time to its first whole view is "offline").
# 4. Still without a network, search finds a museum of the region with its street address and a
#    house by its street and number, both from the region's search file, and the museum's page
#    shows the phone number the file keeps for it.
# 5. On Zürich, zoom 10, where no region is on the phone, the map offers "Download Switzerland".
# 6. Switzerland's search file (the pipeline's, 136 MB, a country's worth of places and addresses)
#    is copied into the app as a region on the phone, and 15 searches are typed over Zürich, each
#    into an emptied bar, each of which must find a place, and then the same 15 once more: the app
#    logs how long each search of the regions took (debug builds, never the text), and the median
#    and the 90th percentile of the first and of the second time go into timings.txt. The median of
#    the first time must stay under $search_median_ms scaled by the runner's speed in this job
#    (region_search_timing.py); if it exceeds that limit, the same set is measured once more in a
#    fresh app process and the job fails only when both medians exceed their limits. Then one
#    search is typed over Berlin, far outside both regions,
#    where a common word reads all its places: its time goes into timings.txt too, and is held to
#    nothing.
# The screenshots are <out dir>/regions-z<zoom>.png, region-search.png, region-place.png and
# chip.png; timings in timings.txt.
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
nbsp=$(printf '\xc2\xa0')

python3 -I "$here/regions_fixture.py" "$out/fixture/serve" "$port"
python3 -I -m http.server "$port" --bind 127.0.0.1 --directory "$out/fixture/serve" > "$out/server.log" 2>&1 &
server=$!
trap 'kill $server 2> /dev/null || true; adb reverse --remove tcp:'"$port"' > /dev/null 2>&1 || true; adb shell cmd connectivity airplane-mode disable > /dev/null 2>&1 || true' EXIT
adb reverse tcp:$port tcp:$port > /dev/null

vaduz_lat=47.1410
vaduz_lon=9.5209
# Base limit for the median of the searches typed for the first time in Switzerland's file, in ms.
# region_search_timing.py scales it up to 1.5x when both the offline map draw and the repeated
# searches in this job ran slower than the CI medians (275 ms repeated, 8300 ms offline map); when
# round 1 still exceeds that limit, the same set runs once more in a fresh app process.
search_median_ms=600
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
    # The start's "Fully drawn" and the searches after it must be this start's, not an earlier one's.
    clear_logcat "Fully drawn $pkg/\|searched the regions in" -s ActivityTaskManager:I PubkyMapsRegionSearch:D \
        || fail "logcat kept an earlier start's or search's lines after clearing it (zoom $3)"
    local started
    started=$(adb shell am start -W -n "$pkg/.android.MainActivity" 2>&1) || true
    if grep -q "Error" <<< "$started"; then fail "the app did not start: $started"; fi
    wait_for "Show my location" 60 > /dev/null || fail "the map screen did not appear (zoom $3)"
    if [ -n "${4:-}" ]; then
        local drawn=""
        for _ in $(seq 1 30); do
            read_logcat -s ActivityTaskManager:I > "$out/drawn-logcat.txt" 2> /dev/null || fail "could not read start logcat (zoom $3)"
            drawn=$(sed -n 's/.*Fully drawn [^ ]*: +\([0-9a-z]*\).*/\1/p' "$out/drawn-logcat.txt" | tail -1)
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
xy=$(wait_for "You" 30) || fail "no You button on the map"
xy=$(tap_to "$xy" "You" "Settings" 15) || fail "You did not open"
xy=$(tap_to "$xy" "Settings" "Offline maps" 15) || fail "Settings did not open"
tap_to "$xy" "Offline maps" "Offline mode" 15 > /dev/null || fail "Offline maps did not open"
xy=$(wait_for "Europe" 60) || fail "the list of regions did not load (no Europe)"
xy=$(tap_to "$xy" "Europe" "Liechtenstein" 15) || fail "Europe's page did not open"
start=$SECONDS
adb shell input tap $xy  # not tap_to: a second tap would open the row's menu
if wait_for "Download now" 3 > "$out/xy"; then read -r xy < "$out/xy"; adb shell input tap $xy; fi  # not tap_to: it downloads
wait_text "December 2026" 300 || fail "Liechtenstein did not finish downloading; see wait-text.xml"
took=$((SECONDS - start))
bytes=$(python3 -I -c "import os,sys; print(sum(os.path.getsize(os.path.join(sys.argv[1], f)) for f in ('liechtenstein.openmaptiles.pmtiles', 'liechtenstein.search.db', 'world.osm-vector.pmtiles')))" "$out/fixture/serve")
echo "download: $bytes bytes (Liechtenstein's map and search file, and the world map) fetched, checked and in place in ${took}s" | tee -a "$out/timings.txt"
adb shell run-as "$pkg" ls no_backup/regions > "$out/regions-folder.txt"
grep -q "liechtenstein.search.db" "$out/regions-folder.txt" || fail "the region's search file is not on the phone; see regions-folder.txt"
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

# Opens the search bar of the map on screen and types $1 (ASCII: adb types nothing else).
type_search() {
    local xy
    xy=$(wait_for "Search offline" 20) || fail "no search bar that says Search offline"
    tap_to "$xy" "Search offline" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
    # The field takes the keyboard a moment after the tap; earlier keys are lost.
    sleep 1
    adb shell input text "$1"
}

# 4. Search and a place page from the region's search file, still in Offline mode and flight mode.
open_map "$vaduz_lat" "$vaduz_lon" 14
type_search kunstmuseum
wait_for "Kunstmuseum Liechtenstein" 30 > /dev/null || fail "search did not find the museum in the region's search file"
wait_for "Städtle 32, 9490 Vaduz" 5 > /dev/null || fail "the region's result does not show its street address"
# What it is stands on a line of its own, with whether it is open now after it.
dump=$(dump_ui "region-row") || exit 1
grep -qE "text=\"Museum(( |${nbsp})· [^\"]+)?\"" "$dump" || fail "the region's result does not say what it is (region-row.xml)"
wait_for "Search is offline: places from your offline maps" 5 > /dev/null ||
    fail "search does not say its results come from the offline maps"
screenshot region-search
check_alive "search in the region"
xy=$(wait_for "Kunstmuseum Liechtenstein" 5) || fail "no result of the region to open"
tap_to "$xy" "Kunstmuseum Liechtenstein" "Drag handle" 20 > /dev/null || fail "the region's result opened no place page"
# The phone number is among the page's details, which the sheet shows in full once raised: the
# handle raises it a stop at a tap.
shown=""
for _ in 1 2 3; do
    if wait_for "+423 2350300" 6 > /dev/null; then
        shown=1
        break
    fi
    xy=$(wait_for "Drag handle" 3) || fail "no handle on the place sheet"
    adb shell input tap $xy  # not tap_to: it raises the sheet a stop
    sleep 2
done
[ -n "$shown" ] || fail "the place page does not show the phone number the region's search file keeps"
screenshot region-place
check_alive "place page with the region's details"
check_strict_mode "search and place page of a region"
# The next search starts from the map, whatever stop the sheet was left at.
adb shell am force-stop "$pkg"
# A house by its street and number ("Städtle" typed without its accent).
open_map "$vaduz_lat" "$vaduz_lon" 14
type_search "stadtle%s32"
wait_for "Städtle 32" 30 > /dev/null || fail "search did not find the house by its street and number"
wait_for "9490 Vaduz" 5 > /dev/null || fail "the house's row does not show its postcode and town"
check_alive "house search in the region"

# 4b. Wheelchair access in Offline mode and flight mode from Liechtenstein's kept details.
open_map "$vaduz_lat" "$vaduz_lon" 16
green_spots() { python3 -I "$here/png_spots.py" "$out/$1.png" 0.03 0.11 0.97 0.78 '#157332,#188038' 400; }
expect_drawn region-wheelchair-before 10 0.97
check_alive "before offline wheelchair"
green_spots region-wheelchair-before > "$out/region-wheelchair-before.txt" || fail "png_spots could not read region-wheelchair-before.png"
before=$(head -1 "$out/region-wheelchair-before.txt")
layer_switch "Wheelchair access" true
for take in 1 2 3 4 5; do
    sleep 2
    screenshot region-wheelchair
    found=$(green_spots region-wheelchair) || fail "png_spots could not read region-wheelchair.png"
    badges=$(head -1 <<< "$found")
    echo "offline wheelchair badges, take $take: $badges (before the layer: $before)"
    [ "$((badges - before))" -ge 5 ] && break
done
[ "$((badges - before))" -ge 5 ] || fail "only $((badges - before)) green wheelchair badges in Vaduz at zoom 16 (region-wheelchair.png)"
dump=$(dump_ui "region-wheelchair-map") || exit 1
if grep -q "Can't reach wheelchair access" "$dump"; then fail "Offline mode reported an Overpass outage for wheelchair access"; fi
badge=$(python3 -I -c "
import sys
before = [tuple(map(int, l.split())) for l in open(sys.argv[1]).read().splitlines()[1:]]
spots = [tuple(map(int, l.split())) for l in sys.argv[2].splitlines()[1:]]
new = [s for s in spots if all(abs(s[0] - b[0]) > 20 or abs(s[1] - b[1]) > 20 for b in before)]
one = sorted(new, key=lambda s: s[2])[len(new) // 2]
print(one[0], one[1])" "$out/region-wheelchair-before.txt" "$found") || fail "no offline wheelchair badge to tap"
adb shell input tap $badge  # not tap_to: a point of the map, with no label to find it by again
wait_for "Directions" 15 > /dev/null || fail "tapping an offline green wheelchair badge opened no place page"
shown=""
for _ in 1 2 3; do
    dump=$(dump_ui "region-wheelchair-card") || exit 1
    if grep -q 'text="Wheelchair accessible"' "$dump"; then
        shown=1
        break
    fi
    xy=$(wait_for "Drag handle" 3) || fail "no handle on the offline wheelchair badge's place sheet"
    adb shell input tap $xy  # not tap_to: it raises the sheet a stop
    sleep 2
done
[ -n "$shown" ] || fail "tapping an offline green wheelchair badge opened no place that is wheelchair accessible"
screenshot region-wheelchair-card
check_alive "offline wheelchair access"
check_strict_mode "offline wheelchair access"
adb shell input keyevent KEYCODE_BACK
wait_for "Search offline" 10 > /dev/null || fail "back from the offline wheelchair place did not return to the map"
layer_switch "Wheelchair access" false

# 5. A view without a region: the download chip.
open_map 47.3769 8.5417 10
wait_text "Download Switzerland" 30 || fail "no download chip on Zürich"
screenshot chip
check_alive "download chip"

# 6. Search times in Switzerland's search file.
adb shell am force-stop "$pkg"
adb shell run-as "$pkg" cat no_backup/regions/regions.json > "$out/regions-state.json"
python3 -I - "$out/regions-state.json" "$out/fixture/switzerland-pack.json" <<'PY'
import json, sys
state = json.load(open(sys.argv[1]))
state["installed"] = [pack for pack in state.get("installed", []) if pack["id"] != "switzerland"] + [json.load(open(sys.argv[2]))]
json.dump(state, open(sys.argv[1], "w"))
PY
put "$out/fixture/switzerland.search.db" no_backup/regions/switzerland.search.db
put "$out/regions-state.json" no_backup/regions/regions.json
# How many searches of the regions the app has logged.
logged() {
    read_logcat -s PubkyMapsRegionSearch:D > "$out/region-search-logcat.txt" 2> /dev/null || return 1
    grep -c "searched the regions in" "$out/region-search-logcat.txt" || true
}

# Opens Zürich in a fresh app process (force-stop in open_map) and runs the 15 first + 15 repeated
# searches, storing the logged lines in $1 and updating searches, first_time and inside.
run_zurich_searches() {
    local times_file=$1
    open_map 47.3769 8.5417 14
    # Room for every search's line until the end: the app's other lines must not push the first ones out.
    adb logcat -G 16M || true
    # Only this round's searches may be in the log: round 1's would count as round 2's.
    clear_logcat "searched the regions in" -s PubkyMapsRegionSearch:D \
        || fail "logcat kept earlier searches of the regions after clearing it"
    xy=$(wait_for "Search offline" 20) || fail "no search bar that says Search offline over Zürich"
    tap_to "$xy" "Search offline" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
    sleep 1
    searches=0
    first_time=0
    # Twice: the first time a search runs code the phone has not run yet, the second time it is the search itself.
    for pass in first second; do
    if [ "$pass" != first ]; then first_time=$(logged) || fail "could not read region search log"; fi
    for query in bahnhofstrasse "zurich%shb" cafe "restaurant%skrone" migros "bahnhofstrasse%s12" sprungli "st%sgallen" \
        "rue%sde%sberne%s5" matterhorn apotheke "coop%sbern" "hauptstrasse%s1%sbern" kunsthaus "pizzeria%swinterthur"; do
        searches=$((searches + 1))
        # The bar keeps the text before: each search starts from an empty bar, so it is the text meant.
        if wait_for "Clear search" 3 > "$out/xy"; then read -r xy < "$out/xy"; adb shell input tap $xy; fi  # not tap_to: it empties the bar, it opens no page
        before=$(logged) || fail "could not read region search log"
        adb shell input text "$query"
        for _ in $(seq 1 15); do
            now=$(logged) || fail "could not read region search log"
            [ "$now" -gt "$before" ] && break
            sleep 1
        done
        now=$(logged) || fail "could not read region search log"
        [ "$now" -gt "$before" ] || fail "the app logged no search of the regions for search $searches"
        # Typing is searched as it pauses: the last search logged is the whole text's, once no more are logged.
        seen=$(logged) || fail "could not read region search log"
        for _ in $(seq 1 10); do
            sleep 2
            now=$(logged) || fail "could not read region search log"
            [ "$now" -eq "$seen" ] && break
            seen=$now
        done
        read_logcat -s PubkyMapsRegionSearch:D > "$out/region-search-logcat.txt" 2> /dev/null || fail "could not read region search log"
        places=$(sed -n 's/.*searched the regions in [0-9]* ms: \([0-9]*\) places.*/\1/p' "$out/region-search-logcat.txt" | tail -1)
        [ "${places:-0}" -gt 0 ] || fail "search $searches found nothing in Switzerland's search file"
    done
    done
    read_logcat -s PubkyMapsRegionSearch:D > "$times_file" 2> /dev/null || fail "could not read region search times"
    inside=$(logged) || fail "could not read region search log"
}

run_zurich_searches "$out/search-times.txt"
check_alive "search times"
check_strict_mode "searches in Switzerland's search file"

round1_rc=0
python3 -I "$here/region_search_timing.py" --check-round "$out/search-times.txt" "$out/timings.txt" "$searches" "$search_median_ms" "$first_time" "$inside" > "$out/round1-timing.txt" 2>&1 || round1_rc=$?
if [ "$round1_rc" -ne 0 ] && [ "$round1_rc" -ne 3 ]; then
    cat "$out/round1-timing.txt" >&2
    fail "could not check round 1 region search timings (exit $round1_rc)"
fi
if [ "$round1_rc" -eq 3 ]; then
    cp "$out/search-times.txt" "$out/search-times-round1.txt"
    searches1=$searches
    first_time1=$first_time
    inside1=$inside
    echo "offline search round 1 over limit, measuring the same set once more in a fresh app process:" | tee -a "$out/timings.txt"
    sed 's/^/  /' "$out/round1-timing.txt" | tee -a "$out/timings.txt"
    run_zurich_searches "$out/search-times.txt"
    check_alive "search times (round 2)"
    check_strict_mode "searches in Switzerland's search file (round 2)"
fi

# Far outside the regions: the word's places are not near the map, so a box around it finds none.
# The map is opened anew, which empties the log: the searches so far are kept in $out/search-times.txt.
open_map 52.5200 13.4050 12
xy=$(wait_for "Search offline" 20) || fail "no search bar that says Search offline over Berlin"
tap_to "$xy" "Search offline" "Back" 10 > /dev/null || fail "the search bar did not open over Berlin (no Back)"
sleep 1
adb shell input text "str"
for _ in $(seq 1 30); do
    now=$(logged) || fail "could not read region search log"
    [ "$now" -gt 0 ] && break
    sleep 1
done
now=$(logged) || fail "could not read region search log"
[ "$now" -gt 0 ] || fail "the app logged no search of the regions from outside them"
seen=$(logged) || fail "could not read region search log"
for _ in $(seq 1 10); do
    sleep 2
    now=$(logged) || fail "could not read region search log"
    [ "$now" -eq "$seen" ] && break
    seen=$now
done
read_logcat -s PubkyMapsRegionSearch:D >> "$out/search-times.txt" 2> /dev/null || fail "could not read outside-region search times"
if [ "$round1_rc" -eq 3 ]; then
    python3 -I "$here/region_search_timing.py" --retry \
        "$out/search-times-round1.txt" "$searches1" "$first_time1" "$inside1" \
        "$out/search-times.txt" "$out/timings.txt" "$searches" "$search_median_ms" "$first_time" "$inside" \
        | tee -a "$out/timings.txt"
else
    python3 -I "$here/region_search_timing.py" "$out/search-times.txt" "$out/timings.txt" "$searches" "$search_median_ms" "$first_time" "$inside" \
        | tee -a "$out/timings.txt"
fi
check_alive "search times (outside regions)"
check_strict_mode "outside-region search"
echo "emulator-regions: ok"
