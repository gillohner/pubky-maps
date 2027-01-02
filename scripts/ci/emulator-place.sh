#!/usr/bin/env bash
# The place page on a running emulator, against recorded Pinakes and Nexus answers served on the
# runner (scripts/ci/place_fixture_server.py through adb reverse; no public network): an
# openstreetmap.org link to the Conditorei Schober opens the app on its place page, a sheet over the
# map with the card's name and kind, the Pubky tags and the posts. Directions, with location granted
# and the emulator's GPS at Zürich HB, change the screen to route planning: the route panel in the
# search bar's place names the two ends, the fixture Valhalla is asked for a route by car from the
# fix to the place, the sheet shows its time and the map draws it. The sheet's handle raises it to
# the route's steps; with the sheet at the top, the Walk tab asks again on foot and a tapped step
# lowers it and moves the map to that turn at zoom 17 without fitting the whole route over it, as
# does the sheet's next step; the swap button then routes from the place back to the fix and again
# to the place. Back in the panel returns to the place's page. The lists holding the place show at the
# top; back closes it. A long-press on the map then drops a pin: its page is named by its
# coordinates and asks no server; its Start here makes it the start of the next directions: the link
# opened again, Directions route from the pin to the place, and Your location in the search for the
# start from the fix again; Start then guides the user along the route as the GPS moves (the next
# turn, the map following, off the route and a new route by itself, then on request), Back ends it;
# back leaves the route and closes the page. A tram stop's page from its link starts with its next
# departures.
# Checks that Pinakes, Nexus and Valhalla were asked with the app's User-Agent, Nexus for every
# spelling people used for the place.
# Usage: emulator-place.sh <apk> <out dir>
set -euo pipefail

apk=$1
out=$2
pkg=to.pubky.maps
port=18492
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
mkdir -p "$out"
log="$out/requests.jsonl"
: > "$log"
# shellcheck source=scripts/ci/emulator-lib.sh
source "$here/emulator-lib.sh"

# The app joins a line's facts with a no-break space before the dot ("5 min · 1.4 km"), so a wrapped
# line never starts with it, and the route's times and lengths hold each number to its unit with one
# ("5 min", "1.4 km"); the texts waited for here carry them too.
nbsp=$(printf '\xc2\xa0')

# Waits up to $2 seconds for a node whose text starts with $1 (the kind line carries the distance
# once location is granted: "Café${nbsp}· 790 m"); prints its centre.
wait_for_start() {
    local deadline=$((SECONDS + $2)) dump
    while ((SECONDS < deadline)); do
        dump=$(dump_ui "wait") || exit 1
        if python3 -I - "$dump" "$1" <<'PY'; then return 0; fi
import re, sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except ET.ParseError:
    sys.exit(1)
for node in root.iter("node"):
    if (node.get("text") or "").startswith(sys.argv[2]):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
sys.exit(1)
PY
        sleep 2
    done
    return 1
}

# Waits up to $2 seconds for a node whose content description starts with $1 (the route panel's
# ends: "Start: 47.38143, 8.56922"); prints its centre.
wait_for_desc_start() {
    local deadline=$((SECONDS + $2)) dump
    while ((SECONDS < deadline)); do
        dump=$(dump_ui "wait") || exit 1
        if python3 -I - "$dump" "$1" <<'PY'; then return 0; fi
import re, sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except ET.ParseError:
    sys.exit(1)
for node in root.iter("node"):
    if (node.get("content-desc") or "").startswith(sys.argv[2]):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
sys.exit(1)
PY
        sleep 2
    done
    return 1
}

python3 -I "$here/place_fixture_server.py" "$port" "$root/shared/src/commonTest/fixtures/place" "$log" &
server=$!
trap 'kill $server 2> /dev/null || true' EXIT
for _ in $(seq 1 20); do
    curl -fsS "http://127.0.0.1:$port/v1/search?q=x" > /dev/null 2>&1 && break
    sleep 0.5
done
: > "$log"

adb install -r "$apk" > /dev/null
adb shell am force-stop "$pkg"
adb reverse "tcp:$port" "tcp:$port"
# Kilometres by choice: the emulator's region is the US, where Automatic shows miles.
cat > "$out/settings.json" <<JSON
{"schemaVersion": 1, "distance": "kilometres", "servers": {
  "pinakes": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "nexus": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "valhalla": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "panoramax": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "mangrove": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "departures": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}]}}
JSON
adb push "$out/settings.json" /data/local/tmp/pubky-maps-settings.json > /dev/null
adb shell chmod 644 /data/local/tmp/pubky-maps-settings.json
adb shell run-as "$pkg" mkdir -p files/datastore
adb shell run-as "$pkg" cp /data/local/tmp/pubky-maps-settings.json files/datastore/settings.json
adb shell run-as "$pkg" rm -f no_backup/place-cache.db no_backup/place-cache.db-journal
# The map opens at the whole world, not where an earlier test left it.
adb shell run-as "$pkg" rm -f no_backup/map-view.json
# A log buffer large enough to keep StrictMode's reports from the start until the end.
adb logcat -G 16M || true
adb logcat -c || true
adb logcat -b crash -c || true

# The emulator's GPS at Zürich HB, sent again every 2 s: Android hands a fix only to listeners
# already registered.
( for _ in $(seq 1 90); do adb emu geo fix 8.5403 47.3779 > /dev/null 2>&1 || true; sleep 2; done ) &
gps=$!
# The tests after this one start without location access, as a fresh install does.
revoke_location() {
    adb shell pm revoke "$pkg" android.permission.ACCESS_FINE_LOCATION > /dev/null 2>&1 || true
    adb shell pm revoke "$pkg" android.permission.ACCESS_COARSE_LOCATION > /dev/null 2>&1 || true
    adb shell pm revoke "$pkg" android.permission.POST_NOTIFICATIONS > /dev/null 2>&1 || true
}
trap 'kill $server $gps 2> /dev/null || true; revoke_location' EXIT
# Directions start from the user's position: the permission is granted up front (the dialog is the
# my-location button's, tested in the smoke test) and the GPS is put at Zürich HB above.
# Notifications are NOT granted at launch: the first Start asks for them.
adb shell pm grant "$pkg" android.permission.ACCESS_FINE_LOCATION
adb shell pm grant "$pkg" android.permission.ACCESS_COARSE_LOCATION
adb shell pm revoke "$pkg" android.permission.POST_NOTIFICATIONS > /dev/null 2>&1 || true
started=$(adb shell am start -W -a android.intent.action.VIEW -d "'https://www.openstreetmap.org/node/270803095'" -p "$pkg" 2>&1) || true
if grep -q "Error" <<< "$started"; then fail "the link did not reach the app: $started"; fi

# Takes screenshot $1 and takes it again every 2 s (at most 30 s) until the map box holds
# drawn content (at least 40 colours, none over 90 %) and two shots in a row are at least 0.97
# the same, so the map's street names and icons have finished drawing before comparing with the
# lowered sheet.
wait_place_map_drawn() {
    local name=$1 timeout=${PLACE_SETTLE_TIMEOUT_S:-30} poll=${PLACE_SETTLE_POLL_S:-2}
    local deadline=$((SECONDS + timeout)) max_tries=$(((timeout + poll - 1) / poll)) tries=0 same=0.000 stats colours=0 dominant=1.000
    screenshot "$name"
    cp "$out/$name.png" "$out/$name-prev.png"
    while ((SECONDS < deadline && tries < max_tries)); do
        tries=$((tries + 1))
        sleep "$poll"
        screenshot "$name"
        same=$(python3 -I "$here/png_same.py" "$out/$name-prev.png" "$out/$name.png" 0.05 0.12 0.95 0.4) || {
            rm -f "$out/$name-prev.png"
            fail "png_same could not compare $name screenshots"
        }
        stats=$(python3 -I "$here/png_stats.py" "$out/$name.png" 0.05 0.12 0.95 0.4) || stats="0 1.000"
        read -r colours dominant <<< "$stats"
        if ((colours >= 40)) && python3 -I -c "import sys; sys.exit(float(sys.argv[1]) >= 0.9 or float(sys.argv[2]) < 0.97)" "$dominant" "$same"; then
            rm -f "$out/$name-prev.png"
            echo "$name: map settled after $tries retake(s) ($same the same, $colours colours)"
            return 0
        fi
        cp "$out/$name.png" "$out/$name-prev.png"
    done
    rm -f "$out/$name-prev.png"
    fail "the map did not finish drawing ($name; last two shots $same the same, $colours colours, most common $dominant)"
}

wait_for "Conditorei schober" 60 > /dev/null || fail "no place page for the Conditorei Schober"
wait_for_start "Café" 15 > /dev/null || fail "the place page does not say what the place is (the Pinakes card)"
wait_for "coffee" 20 > /dev/null || fail "no Pubky tags on the place page (Nexus)"
sleep 3
wait_place_map_drawn place-half
check_alive "place page"
# The map stays where it is when the sheet settles at another stop: the app moves the camera only to
# show a place, never because a sheet came to rest (redesign review, Low 5). Dragged from half down
# to the lowest stop, the map above where half's top and the controls riding on it were is the same.
xy=$(wait_for "Drag handle" 5) || fail "no handle on the place sheet"
read -r hx hy <<< "$xy"
adb shell input swipe "$hx" "$hy" "$hx" $((hy + 600)) 1200  # not tap_to: a slow drag, no tap
sleep 3
wait_gone "More" 20 || fail "a slow drag from half did not lower the sheet to its lowest stop"
screenshot place-lowest
same=$(python3 -I "$here/png_same.py" "$out/place-half.png" "$out/place-lowest.png" 0.05 0.12 0.95 0.4) ||
    fail "png_same could not compare place-half.png and place-lowest.png"
echo "the map above the sheet is $same the same after it settled lower"
python3 -I -c "import sys; sys.exit(float(sys.argv[1]) < 0.9)" "$same" ||
    fail "the map moved when the sheet settled at its lowest stop ($same of it the same)"

xy=$(wait_for "Directions" 10) || fail "no Directions on the place page"
adb shell input tap $xy  # not tap_to: a second tap would ask for the route again, and place_routes.py counts them
wait_for "5${nbsp}min${nbsp}· 1.4${nbsp}km" 40 > /dev/null || fail "no route time and length after Directions"
# Route planning: the route panel is in the search bar's place and names the route's two ends, and
# the sheet says when the route gets there.
wait_for "Start: Your location" 5 > /dev/null || fail "the route panel does not name the user's location as the start"
wait_for "Destination: Conditorei schober" 5 > /dev/null || fail "the route panel does not name the place as the destination"
wait_gone "You" 20 || fail "the search bar stayed with the route panel"
wait_for_start "Arrive at " 5 > /dev/null || fail "the route sheet does not say when the route gets there"
# A server the user added carries no credits of its own: OpenStreetMap's, and where to report errors.
# Map data names them while the route shows; it opens from the credits chip riding on the sheet,
# found by the start of its label (which names the map style's credits).
dump=$(dump_ui route-credits) || exit 1
xy=$(python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
for node in ET.parse(sys.argv[1]).getroot().iter("node"):
    if (node.get("content-desc") or "").startswith("Map data"):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
sys.exit(1)' "$dump") || fail "no credits chip over the route's sheet"
adb shell input tap $xy  # not tap_to: the chip has no fixed label to tap again by
wait_for "Report a map error" 10 > /dev/null || fail "no routing credits in Map data: no Report a map error"
wait_for "© OpenStreetMap contributors" 5 > /dev/null || fail "no routing credits in Map data: no OpenStreetMap credit"
adb shell input keyevent KEYCODE_BACK
wait_for "5${nbsp}min${nbsp}· 1.4${nbsp}km" 10 > /dev/null || fail "Back from Map data did not return to the route"
# The route's darker edge (RouteLine.kt) on the map above the sheet; taken again every 2 s
# while MapLibre finishes redrawing the map and route line after Back from Map data.
wait_route_drawn() {
    local poll=${PLACE_SETTLE_POLL_S:-2} stats share=0
    for _ in 1 2 3 4 5 6 7 8; do
        sleep "$poll"
        screenshot place-directions
        stats=$(python3 -I "$here/png_stats.py" "$out/place-directions.png" 0 0.1 1 0.45 '#0b4fb3') ||
            fail "png_stats could not read the screenshot"
        share=$(awk '{print $3}' <<< "$stats")
        if python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.0005 else 1)" "$share"; then
            return 0
        fi
    done
    fail "the route is not drawn on the map (share of its colour: $share)"
}
wait_route_drawn
check_alive "directions"
# routes_asked: how many routes the fixture server was asked for so far (a line still being
# written is not counted).
routes_asked() {
    python3 -I -c "
import json, sys
n = 0
for line in open(sys.argv[1], encoding='utf-8'):
    try:
        n += json.loads(line).get('path') == '/route'
    except ValueError:
        pass
print(n)" "$log"
}
# wait_routes N: until the fixture server was asked for N routes, at most 20 s.
wait_routes() {
    local deadline=$((SECONDS + 20))
    while ((SECONDS < deadline)); do
        [ "$(routes_asked)" -ge "$1" ] && return 0
        sleep 1
    done
    return 1
}
# The route's steps are the sheet's page (the fixture's turn instructions, as FOSSGIS gave them; the
# fixture answers every mode with the same route): the handle raises the sheet a stop at a time, to
# half, where the first steps show, and to the top, where the sheet takes the controls that ride on
# it away. The handle rises with the sheet, so each tap reads where it is.
xy=$(wait_for "Drag handle" 5) || fail "no handle on the route sheet"
adb shell input tap $xy  # not tap_to: each tap raises the sheet a stop
wait_for "Turn right onto Museumstrasse." 5 > /dev/null || fail "the route's steps are not on the sheet raised to half"
sleep 2
screenshot place-steps
check_alive "steps"
xy=$(wait_for "Drag handle" 5) || fail "no handle on the route sheet at half"
adb shell input tap $xy  # not tap_to: each tap raises the sheet a stop
wait_gone "Show my location" 20 || fail "the handle did not raise the route sheet to the top"
# Switch to Walk while the sheet covers the map: its new route arrives with routeToFit pending
# until the sheet lowers, so tapping a step right here must clear the pending route fit and keep
# the camera on the turn at zoom 17 (DirectionsController.showStep).
xy=$(wait_for "Walk" 5) || fail "no Walk tab in the route panel"
adb shell input tap $xy  # not tap_to: a choice
wait_routes 2 || fail "Walk at Full did not ask for a pedestrian route"
wait_for "5${nbsp}min${nbsp}· 1.4${nbsp}km" 20 > /dev/null || fail "no route on foot"
wait_for "Turn left onto Rudolf-Brun-Brücke." 5 > /dev/null || fail "no Rudolf-Brun-Brücke step after Walk at Full"
check_alive "directions on foot"
# A tapped step lowers the sheet and the map moves to the turn at zoom 17 (DirectionsController
# .showStep, MapRoute's moveToStep), the sheet showing it at its lowest stop; the next step from
# there moves the map on. The view the camera rests at is stored (no_backup/map-view.json), so it
# says where the map went: the turn's point on the fixture's line. The turn lands in the middle of
# the map between the route panel and the sheet, which is within some 30 dp of the screen's middle
# (~0.0001 degrees at zoom 17), by the bars of the emulator. That the sheet is at its lowest stop
# RoutePlanningTest checks.
# expect_step_view NAME LAT LON: the stored view is at zoom 17, at the turn's longitude and
# within 0.0002 degrees north to 0.0005 degrees south of LAT LON.
expect_step_view() {
    for _ in $(seq 1 8); do
        sleep 1
        adb shell run-as "$pkg" cat no_backup/map-view.json > "$out/map-view-$1.json" 2> /dev/null || true
        python3 -I -c "
import json, sys
try:
    view = json.load(open(sys.argv[1], encoding='utf-8')).get('view') or {}
except ValueError:
    view = {}
lat, lon = float(sys.argv[2]), float(sys.argv[3])
south = lat - view.get('lat', 0)
ok = abs(view.get('zoom', 0) - 17) < 0.1 and -0.0002 <= south <= 0.0005 and abs(view.get('lon', 0) - lon) < 0.0004
sys.exit(0 if ok else 1)" "$out/map-view-$1.json" "$2" "$3" && return 0
    done
    fail "the map did not move to the step $1 at $2,$3 (stored view: $(cat "$out/map-view-$1.json" 2> /dev/null))"
}
xy=$(wait_for "Turn left onto Rudolf-Brun-Brücke." 5) || fail "no Rudolf-Brun-Brücke step in the list"
adb shell input tap $xy  # not tap_to: a choice of step
wait_for "Step 5 of 9${nbsp}· 330${nbsp}m" 5 > /dev/null || fail "the route sheet does not show the tapped step"
# Lowered from the top, the controls ride on the sheet again.
wait_for "Show my location" 5 > /dev/null || fail "a tapped step did not lower the sheet"
expect_step_view rudolf-brun 47.374429 8.541692
screenshot place-step
check_alive "step on the map"
xy=$(wait_for "Next step" 3) || fail "no Next step on the route sheet"
adb shell input tap $xy  # not tap_to: each tap goes a step on
wait_for "Step 6 of 9${nbsp}· 210${nbsp}m" 5 > /dev/null || fail "Next step did not show the next step"
expect_step_view seilergraben 47.374664 8.545873
check_alive "next step"
# Swapped, the route goes from the place back to the GPS fix; swapped again, to the place.
xy=$(wait_for "Swap start and destination" 5) || fail "no swap button in the route panel"
adb shell input tap $xy  # not tap_to: it swaps back on a second tap
wait_for "Destination: Your location" 20 > /dev/null || fail "the swapped route does not say it goes to the user's location"
wait_for "Start: Conditorei schober" 5 > /dev/null || fail "the swapped route does not say it starts at the place"
check_alive "swapped directions"
adb shell input tap $xy  # not tap_to: it swaps back on a second tap
wait_for "Start: Your location" 20 > /dev/null || fail "swapping again did not route from the user's location"
wait_for "5${nbsp}min${nbsp}· 1.4${nbsp}km" 20 > /dev/null || fail "no route after swapping again"
# Back in the route panel leaves route planning: the place's page is back in the sheet, at the
# lowest stop it was dragged to before Directions, and the search bar over the map.
xy=$(wait_for "Back" 5) || fail "no Back in the route panel"
tap_to "$xy" "Back" "Directions" 10 > /dev/null || fail "Back in the route panel did not return to the place's page"
wait_for "You" 5 > /dev/null || fail "the search bar did not come back after route planning"
kill $gps 2> /dev/null || true
if wait_for "Step 6 of 9${nbsp}· 210${nbsp}m" 1 > /dev/null; then fail "leaving route planning left its step on the sheet"; fi
# The handle raises the sheet a stop at a time, up to the top, where the controls riding on it go:
# two taps from the lowest stop. The handle rises with the sheet, so each tap reads where it is.
raised=""
for _ in 1 2; do
    xy=$(wait_for "Drag handle" 3) || fail "no handle on the place sheet"
    adb shell input tap $xy  # not tap_to: each tap raises the sheet a stop
    if wait_gone "Show my location" 4; then raised=1; break; fi
done
[ -n "$raised" ] || fail "the sheet's handle did not raise it to the top"
found=""
for _ in 1 2 3; do
    if wait_for "Posts" 4 > /dev/null; then found=1; break; fi
    adb shell input swipe 540 1700 540 900 400
    sleep 1
done
[ -n "$found" ] || fail "no posts section on the page"
wait_for "Share your experience" 5 > /dev/null || fail "no Share your experience prompt on the place page"
screenshot place-full
check_alive "place page full"
# Street-level photos of the place at the end of the page, from the fixture Panoramax (the recorded
# answer, its thumbnails served by the fixture server; a thumbnail that fails takes its photo off).
# Scrolled until the section's last line is in view, so its photos above it are too.
found=""
for _ in 1 2 3 4 5 6; do
    if wait_for "Photos: Panoramax, Etalab 2.0" 3 > /dev/null; then found=1; break; fi
    adb shell input swipe 540 1700 540 900 400
    sleep 1
done
[ -n "$found" ] || fail "no street-level photos with their licences on the place page"
sleep 3
# The place's header stays at the top of the sheet while the page scrolls under it, so the swipe that
# brought the licence lines up can leave the section's title under the header: pulled back down a
# little at a time until it shows (the photos and licences stay in view below it). Each pull starts
# beside the first licence line, inside the page's scroll view as the dump places it (page_pull.py):
# a swipe that starts on the header drags the sheet, which snaps back, and the page stays put.
# When page_pull.py finds no pull in a dump (unreadable, no licence line under another app's
# dialog, the line too low), the page is read again; the last pull is checked too, and a title
# that never shows fails with the pulls made and the last reason.
found=""
why=""
pulls=0
for i in 1 2 3 4; do
    if wait_for "Street-level photos" 3 > /dev/null; then found=1; break; fi
    dump=$(dump_ui "street-title-$i") || exit 1
    if ! swipe=$(python3 -I "$here/page_pull.py" "$dump" "Street-level photos" "Photos: Panoramax, CC BY-SA 4.0"); then
        why="pull-backs made: $pulls, then no way to pull the page back to it: $swipe"
        sleep 1
        continue
    fi
    if [ "$swipe" = shown ]; then found=1; break; fi
    pulls=$((pulls + 1))
    why="pull-backs made: $pulls"
    # shellcheck disable=SC2086 # four coordinates
    adb shell input swipe $swipe 800
    sleep 1
done
if [ -z "$found" ] && wait_for "Street-level photos" 3 > /dev/null; then found=1; fi
[ -n "$found" ] || fail "no Street-level photos title, $why (the page's dumps: street-title-*.xml)"
wait_for "Street-level photo by Koreller taken Jul 2025" 5 > /dev/null || fail "the first street-level photo is not shown"
wait_for "Photos: Panoramax, CC BY-SA 4.0" 5 > /dev/null || fail "no CC BY-SA licence under the street-level photos"
screenshot place-street-photos
check_alive "street-level photos"
# A photo opens street view at it (the place's photo known already: not asked again), with its
# credits, Report and an arrow for each step; the next photo of its sequence (asked ahead, from the
# recorded answer) is one tap away, and the step asks for the photo after it ahead. Back returns to
# the place page.
xy=$(wait_for "Street-level photo by Koreller taken Jul 2025" 5) || fail "no street-level photo to tap"
tap_to "$xy" "Street-level photo by Koreller taken Jul 2025" "Report" 10 > /dev/null ||
    fail "the street-level photo did not open street view"
wait_for_desc_start "Street view, photo by Koreller, Jul 2025, looking " 5 > /dev/null || fail "street view does not name the photo and its direction"
xy=$(wait_for_desc_start "Next photo, " 10) || fail "street view has no arrow to the next photo"
screenshot street-view
check_alive "street view"
adb shell input tap $xy  # not tap_to: a step stays in street view; the request log below says it arrived
# The step shows the next photo, which has its own next photo ahead (0ea6104a… in the recorded answer).
stepped=""
for _ in 1 2 3 4 5 6; do
    if grep -q '"ids": "0ea6104a-e45d-4f2c-bf92-9b08e7f90ac2"' "$log"; then stepped=1; break; fi
    sleep 2
done
[ -n "$stepped" ] || fail "a step in street view did not show the next photo (no photo after it asked ahead)"
wait_for_desc_start "Previous photo, " 5 > /dev/null || fail "after a step street view has no arrow back"
screenshot street-view-step
check_alive "street view step"
adb shell input keyevent KEYCODE_BACK
# The map is drawn anew under the page: wait for the page (at its photos or its top) to be back.
back=""
for _ in 1 2 3 4 5 6; do
    dump=$(dump_ui viewer-back) || exit 1
    if centre_of "$dump" "Street-level photo by Koreller taken Jul 2025" > /dev/null ||
        centre_of "$dump" "Conditorei schober" > /dev/null; then
        back=1
        break
    fi
    sleep 2
done
[ -n "$back" ] || fail "Back from street view did not return to the place page"
sleep 1
dump=$(dump_ui viewer-gone) || exit 1
centre_of "$dump" "Report" > /dev/null && fail "street view is still open after Back"

adb shell input keyevent KEYCODE_BACK
sleep 2
dump=$(dump_ui after-back) || exit 1
if centre_of "$dump" "Conditorei schober" > /dev/null; then fail "back did not close the place page"; fi
centre_of "$dump" "Show my location" > /dev/null || fail "back did not return to the map"
check_alive "after back"

# A long-press on the map drops a pin there: the point's page, named by its coordinates (the map is
# in Zürich, showing the route after the second swap), with Directions. The point is asked of no server.
before_dropped_pin=$(wc -l < "$log")
adb shell input swipe 540 900 540 900 1500
wait_for_start "Dropped pin" 15 > /dev/null || fail "a long-press on the map dropped no pin"
wait_for_start "47.3" 5 > /dev/null || fail "the dropped pin's page is not named by its coordinates"
wait_for "Directions" 5 > /dev/null || fail "no Directions on the dropped pin's page"
screenshot place-dropped-pin
check_alive "dropped pin"
# Its page asks Pinakes, Nexus and Mangrove nothing (the places layer is held while it is open, see layerMayAsk).
python3 -I - "$log" "$before_dropped_pin" <<'PY' || fail "the dropped pin's point was sent to a server"
import json, sys
lines = [json.loads(l) for l in open(sys.argv[1], encoding="utf-8") if l.strip()]
since_pin = lines[int(sys.argv[2]):]
assert not any(l["path"] == "/reviews" for l in since_pin), since_pin
assert not any("geo:" in json.dumps(l) for l in since_pin), since_pin
assert not any("geo:" in json.dumps(l) for l in lines if l["path"] != "/reviews"), lines
PY
# Start here is under More, which shows once the sheet is over its lowest stop.
xy=$(wait_for "Drag handle" 5) || fail "no handle on the dropped pin's sheet"
adb shell input tap $xy  # not tap_to: it raises the sheet a stop
xy=$(wait_for "More" 5) || fail "no More on the dropped pin's page at half"
tap_to "$xy" "More" "Start here" 5 > /dev/null || fail "no Start here under More on the dropped pin's page"
xy=$(wait_for "Start here" 3) || fail "no Start here under More on the dropped pin's page"
adb shell input tap $xy  # not tap_to: it turns Start here on and off
wait_for "Directions to other places start here." 5 > /dev/null || fail "the chosen start does not say what it does"
xy=$(wait_for "More" 5) || fail "no More on the dropped pin's page after Start here"
tap_to "$xy" "More" "Starting here" 5 > /dev/null || fail "Start here did not make the dropped pin the start"
# Back closes the menu; the next Back closes the page.
adb shell input keyevent KEYCODE_BACK
wait_gone "Starting here" 20 || fail "Back did not close the More menu"
screenshot place-dropped-pin-start
# A drag down from the handle to the bottom of the screen closes the page, as Back does.
xy=$(wait_for "Drag handle" 5) || fail "no handle on the dropped pin's sheet to drag"
read -r hx hy <<< "$xy"
adb shell input swipe "$hx" "$hy" "$hx" 2300 300  # not tap_to: a drag, no tap
wait_gone "Drag handle" 20 || fail "a drag down did not close the dropped pin's page"
wait_for "Show my location" 10 > /dev/null || fail "closing the dropped pin did not return to the map"
if wait_for_start "Dropped pin" 2 > /dev/null; then fail "a drag down did not close the dropped pin's page"; fi
check_alive "after the dropped pin"

# The place again from its link: its Directions start at the dropped pin, no position asked, the
# start's dot on the map (looked at in the screenshot) and the pin's coordinates as the route panel's
# start. A tap on that end opens the search for the start, whose first row, Your location, routes
# from the GPS fix again, fed anew (it was stopped for the steps' views).
( for _ in $(seq 1 30); do adb emu geo fix 8.5403 47.3779 > /dev/null 2>&1 || true; sleep 2; done ) &
gps=$!
started=$(adb shell am start -W -a android.intent.action.VIEW -d "'https://www.openstreetmap.org/node/270803095'" -p "$pkg" 2>&1) || true
if grep -q "Error" <<< "$started"; then fail "the link did not reach the app again: $started"; fi
wait_for "Conditorei schober" 30 > /dev/null || fail "no place page for the Conditorei Schober from its link again"
xy=$(wait_for "Directions" 10) || fail "no Directions on the place page opened again"
adb shell input tap $xy  # not tap_to: a second tap would ask for the route again, and place_routes.py counts them
wait_for_desc_start "Start: 47.3" 30 > /dev/null || fail "the directions do not start at the dropped pin"
wait_for "5${nbsp}min${nbsp}· 1.4${nbsp}km" 20 > /dev/null || fail "no route from the dropped pin"
sleep 3
screenshot place-directions-from-pin
check_alive "directions from the dropped pin"
xy=$(wait_for_desc_start "Start: 47.3" 5) || fail "no start to tap in the route panel"
adb shell input tap $xy  # not tap_to: the end's label is the pin's coordinates
wait_for "Choose start" 10 > /dev/null || fail "a tap on the route's start did not open the search for it"
xy=$(wait_for "Your location" 5) || fail "no Your location row in the search for the start"
adb shell input tap $xy  # not tap_to: a choice of start, which asks for the route again
wait_for "Start: Your location" 20 > /dev/null || fail "Your location did not route from the user's location"
wait_for "5${nbsp}min${nbsp}· 1.4${nbsp}km" 20 > /dev/null || fail "no route from the user's location again"
check_alive "directions from the user's location again"
# Start: the route from the GPS fix guides the user (the guidance banner and bar instead of the
# route panel and sheet): the next step is the first turn, the map follows the fix at zoom 17 (the stored view);
# on Bahnhofquai (the fixture's point 22) the next step is the bridge; 150 m east of the line the
# user is off the route and a new route is asked for by itself from there (the fixture's route still
# leaves them off it; standing there asks no other, but a first one from a fix on the way more than
# 50 m short of the spot is followed by one more at the spot), Find a new route asks again; Back ends
# the guidance and route planning is back. place_routes.py checks where each was asked from.
xy=$(wait_for "Start" 5) || fail "no Start on the route from the user's location"
adb shell input tap $xy  # not tap_to: it starts the guidance, whose routes place_routes.py counts
# First Start asks for notification permission (never at launch).
if wait_for "Allow" 5 > "$out/allow_xy"; then
    read -r allow_xy < "$out/allow_xy"
    adb shell input tap $allow_xy  # not tap_to: optional first-Start permission dialog
fi
wait_for "Turn right onto Museumstrasse." 15 > /dev/null || fail "the guidance does not show the first turn"
wait_for "End" 5 > /dev/null || fail "no End while the route guides the user"
if wait_for "Swap start and destination" 1 > /dev/null; then fail "the route panel stayed while the route guides the user"; fi
adb shell dumpsys activity services "$pkg" | grep -q "GuidanceService" || fail "GuidanceService did not start with guidance"
notif_dump=$(adb shell dumpsys notification --noredact 2> /dev/null || true)
if ! grep -q "Turn right onto Museumstrasse." <<< "$notif_dump"; then
    fail "ongoing guidance notification did not show the next turn"
fi
if ! grep -q "Arrive at " <<< "$notif_dump"; then
    fail "ongoing guidance notification did not show arrival time"
fi
sleep 3
screenshot guidance-start
check_alive "guidance"
# geo_loop LON LAT: the emulator's GPS there, every 2 s, in the background (replacing the last loop).
geo_loop() {
    kill $gps 2> /dev/null || true
    ( for _ in $(seq 1 20); do adb emu geo fix "$1" "$2" > /dev/null 2>&1 || true; sleep 2; done ) &
    gps=$!
}
geo_loop 8.541531 47.377335
wait_for "Turn left onto Rudolf-Brun-Brücke." 20 > /dev/null || fail "the guidance did not move on to the bridge on Bahnhofquai"
followed=""
for _ in $(seq 1 8); do
    sleep 1
    adb shell run-as "$pkg" cat no_backup/map-view.json > "$out/map-view-guidance.json" 2> /dev/null || true
    if python3 -I -c "
import json, sys
try:
    view = json.load(open(sys.argv[1], encoding='utf-8')).get('view') or {}
except ValueError:
    view = {}
ok = abs(view.get('zoom', 0) - 17) < 0.1 and abs(view.get('lat', 0) - 47.377335) < 0.0005 and abs(view.get('lon', 0) - 8.541531) < 0.0005
sys.exit(0 if ok else 1)" "$out/map-view-guidance.json"; then followed=1; break; fi
done
[ -n "$followed" ] || fail "the map does not follow the user (stored view: $(cat "$out/map-view-guidance.json" 2> /dev/null))"
screenshot guidance-bahnhofquai
check_alive "guidance on Bahnhofquai"
# While guiding, a long-press drops a pin and opens the compact Add stop card over the bar without
# ending guidance; tapping the empty map closes it again.
adb shell input swipe 540 1400 540 1400 1500
wait_for_start "Dropped pin" 10 > /dev/null || fail "a long-press while guiding did not open the Add stop card"
wait_for "Add stop" 5 > /dev/null || fail "the guided place card did not offer Add stop"
wait_for "End" 5 > /dev/null || fail "a long-press while guiding ended the guidance"
wait_for "Turn left onto Rudolf-Brun-Brücke." 5 > /dev/null || fail "the guidance banner went after a long-press"
wait_settled "Add stop" 10 > /dev/null || fail "the guided place card did not settle"
adb shell input tap 540 1400  # not tap_to: tapping the empty map closes the guided place card
wait_gone "Add stop" 20 || fail "a tap on the empty map did not close the guided place card"
check_alive "long-press while guiding"
# Background the app (HOME) before going 150 m off route: GuidanceService keeps location updates
# and rerouting running while another app is in front, and updates the ongoing notification.
adb shell input keyevent KEYCODE_HOME
sleep 1
geo_loop 8.543611 47.377685
wait_routes 7 || fail "150 m off the route while backgrounded no new route was asked for by itself ($(routes_asked) routes)"
bg_notif=""
bg_notif_ok=""
for _ in $(seq 1 10); do
    bg_notif=$(adb shell dumpsys notification --noredact 2> /dev/null || true)
    if grep -q "You're off the route" <<< "$bg_notif"; then
        bg_notif_ok=1
        break
    fi
    sleep 1
done
[ -n "$bg_notif_ok" ] || fail "ongoing guidance notification did not update while backgrounded"
adb shell am start -W -a to.pubky.maps.android.guidance.OPEN -n "$pkg/.android.MainActivity" > /dev/null 2>&1 || true
wait_for "You're off the route" 20 > /dev/null || fail "150 m from the route the guidance does not say the user is off it"
screenshot guidance-off-route
# Past the 10 s spacing, so only the 50 m the user has not moved holds the next one back (8 routes:
# the first came from a fix on the way, place_routes.py checks the user moved 50 m since).
sleep 12
asked=$(routes_asked)
[ "$asked" -le 8 ] || fail "standing off the route asked for a new route again ($asked routes)"
xy=$(wait_for "Find a new route" 5) || fail "no Find a new route off the route"
adb shell input tap $xy  # not tap_to: each tap asks for a route, and they are counted
wait_routes $((asked + 1)) || fail "Find a new route asked for none"
check_alive "a new route"
adb shell input keyevent KEYCODE_BACK
wait_for "Swap start and destination" 10 > /dev/null || fail "Back did not end the guidance and show the route panel again"
wait_for "5${nbsp}min${nbsp}· 1.4${nbsp}km" 10 > /dev/null || fail "Back from the guidance did not show the route again"
if wait_for "End" 1 > /dev/null; then fail "the guidance bar stayed after Back"; fi
kill $gps 2> /dev/null || true
sleep 1
if adb shell dumpsys activity services "$pkg" | grep -q "GuidanceService"; then
    fail "GuidanceService stayed running after guidance ended"
fi
check_alive "guidance ended"
# Back leaves route planning for the place's page; Back again closes the page.
adb shell input keyevent KEYCODE_BACK
wait_for "Directions" 10 > /dev/null || fail "Back did not leave route planning for the place's page"
adb shell input keyevent KEYCODE_BACK
wait_gone "Drag handle" 20 || fail "Back did not close the place opened again"
wait_for "Show my location" 10 > /dev/null || fail "back did not return to the map from the place opened again"

# A tram stop's page from its link (the card says railway/tram_stop) starts with its next departures
# from the fixture Transport API: the stops recorded near it, its departures moved to leave from a
# minute from now on. The timetable names the stop with its town; a departure is one TalkBack stop
# with its line, destination and time; the timetable is credited.
started=$(adb shell am start -W -a android.intent.action.VIEW -d "'https://www.openstreetmap.org/node/4881705897'" -p "$pkg" 2>&1) || true
if grep -q "Error" <<< "$started"; then fail "the tram stop's link did not reach the app: $started"; fi
wait_for "Bahnhofplatz/HB" 30 > /dev/null || fail "no place page for the tram stop Bahnhofplatz/HB from its link"
wait_for "Departures" 20 > /dev/null || fail "no Departures on the tram stop's page"
wait_for "From Zürich, Bahnhofplatz/HB" 20 > /dev/null || fail "the tram stop's departures did not come"
dump=$(dump_ui "departures") || exit 1
python3 -I - "$dump" <<'PY' || fail "no departure of tram 3 to Klusplatz on the stop's page (dump: departures.xml)"
import sys, xml.etree.ElementTree as ET
nodes = ET.parse(sys.argv[1]).getroot().iter("node")
sys.exit(0 if any((n.get("content-desc") or "").startswith("Tram 3 to Zürich, Klusplatz at ") for n in nodes) else 1)
PY
sleep 2
screenshot place-departures
check_alive "departures"
adb shell input keyevent KEYCODE_BACK
sleep 2
wait_for "Show my location" 10 > /dev/null || fail "back did not return to the map from the tram stop's page"

python3 -I - "$log" <<'PY' || fail "the place page did not ask Pinakes and Nexus as expected"
import json, sys
from urllib.parse import unquote
lines = [json.loads(l) for l in open(sys.argv[1], encoding="utf-8") if l.strip()]
paths = [l["path"] for l in lines]
assert "/v1/resources/by-uri" in paths, paths
views = [l for l in lines if l["path"] == "/v1/stream/resources/by_ids"]
assert views, paths
asked = set(views[0]["uris"])
assert {"https://www.openstreetmap.org/node/270803095", "https://www.openstreetmap.org/node/270803095/"} <= asked, asked
assert "/v1/stream/users/by_ids" in paths, paths
reviews = [l for l in lines if l["path"] == "/reviews"]
assert reviews, paths
assert all(l["ua"].startswith("PubkyMaps/") for l in reviews), reviews
assert all(
    (sub := unquote(l.get("sub") or "")).startswith("geo:")
    and "q=" in sub
    and "Dropped pin" not in sub
    and any(name in sub for name in ("Conditorei schober", "Bahnhofplatz/HB"))
    for l in reviews
), reviews
assert any(p.endswith("/replies") for p in paths), paths
assert not any(p.endswith("/collections") for p in paths), paths
# The link itself is read by the Rust core (its own User-Agent); the page's requests by the app.
agents = {l["ua"] for l in lines}
assert all(a.startswith(("PubkyMaps/", "pubky-maps-core/")) for a in agents), agents
assert all(l["ua"].startswith("PubkyMaps/") for l in lines if l["path"].startswith("/v1/stream/")), agents
# Street-level photos: Panoramax asked once for the Schober, for the card's point, with the app's
# User-Agent (the link opened again shows the kept answer); the dropped pin's point asked of no
# server; the thumbnails and the viewer's larger copy loaded. The tram stop's page asks for its own.
searches = [l for l in lines if l["path"] == "/api/search"]
assert all(l["ua"].startswith("PubkyMaps/") for l in searches), searches
# Street view asks photos by id and the photos around one (its junctions); the page asks by place.
photos = [l for l in searches if "place_position" in l]
walk = [l for l in searches if "place_position" not in l]
assert walk and all(("ids" in l) or ("bbox" in l) for l in walk), walk
assert any("bbox" in l for l in walk), walk
assert photos[0]["place_position"] == "8.5418241,47.3708689", photos[0]
assert [l["place_position"] for l in photos] in (["8.5418241,47.3708689"], ["8.5418241,47.3708689", "8.53951,47.37717"]), photos
assert any(l["path"].startswith("/panoramax/thumb/") for l in lines), paths
assert any(l["path"].startswith("/panoramax/sd/") for l in lines), paths
# Departures: the stops near the card's point asked (x the latitude, y the longitude), then the
# departures of the one named as the place, with the app's User-Agent; none for the Schober.
stops = [l for l in lines if l["path"] == "/v1/locations"]
assert len(stops) >= 1 and all(l["ua"].startswith("PubkyMaps/") for l in stops), stops
assert {(l["x"], l["y"]) for l in stops} == {("47.37717", "8.53951")}, stops
boards = [l for l in lines if l["path"] == "/v1/stationboard"]
assert boards and {l["id"] for l in boards} == {"8587348"}, boards
print("requests:", len(lines), sorted(set(paths)))
PY
# The directions asked for, in order, from where (scripts/ci/place_routes.py).
python3 -I "$here/place_routes.py" "$log" || fail "the place page did not ask for the routes as expected"

check_strict_mode "place page"
echo "place page test passed"
