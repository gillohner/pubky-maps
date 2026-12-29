#!/usr/bin/env bash
# Search on a running emulator, against recorded Photon and Pinakes answers served on the runner
# (scripts/ci/search_fixture_server.py through adb reverse; no public network). The app's Photon list
# starts with a server that is down, so the search also shows the fallback to the next server.
# Types "kunsthaus" and waits for the merged result (Photon's address, Pinakes' Pubky mark), checks
# that typing asked for the whole word once, never for short text and not per keystroke (debounce),
# always with the app's User-Agent; presses Search, picks the result, goes back twice, opens typed
# coordinates (no request), sees the picked place and the coordinates as recent searches, and finally
# searches again from the typed point's view: each source is also asked for the view's box, and the
# list is one list without a title or scope chips, as no result is in view; panning the map
# then offers "Search this area", whose tap asks each source once more for the new view. Last,
# "cafe" over the old town marks the base map's cafés in view (png_spots.py counts the red marks)
# and lists them as rows, a mark's tap and a row's tap each open its café; "restaurants" at zoom 14
# marks and lists some, without two marks touching. Then the Outdoor essentials layer, turned on in
# Map layers over the old town at zoom 16, draws its blue badges (png_spots.py counts them) and a
# badge's tap opens its place, named by its kind. Next, the Wheelchair access layer over Enge at zoom
# 16 asks the recorded Overpass answer for its grid cell (1,358 places) and draws green badges that
# give way to each other (no two touch), and a green badge's tap opens a place "Wheelchair accessible".
# Last, the Vegan layer over Sihlporte at zoom 16 asks the recorded Overpass answer for the same cell,
# draws green badges, and a badge's tap opens a place saying "Vegan only" or "Vegan options". Then
# the Foraging layer over Zürich cell (473, 85) asks the recorded Open-Meteo answer and draws the
# cell's badge, whose tap opens the Foraging forecast sheet with its disclaimer and Open-Meteo credit.
# Usage: emulator-search.sh <apk> <out dir>
set -euo pipefail

apk=$1
out=$2
pkg=to.pubky.maps
port=18490
dead_port=18491
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
mkdir -p "$out"
log="$out/requests.jsonl"
: > "$log"

# shellcheck source=scripts/ci/emulator-lib.sh
source "$here/emulator-lib.sh"

# Waits up to $2 seconds for a node labelled $1; prints its centre. Reads every second, not every 2 s
# as emulator-lib.sh's, as several waits here are 5 s.
wait_for() {
    local deadline=$((SECONDS + $2)) dump
    while ((SECONDS < deadline)); do
        dump=$(dump_ui "wait") || exit 1
        if centre_of "$dump" "$1"; then return 0; fi
        sleep 1
    done
    return 1
}

# Photon and Pinakes lines that ask for exactly $1, and every request line.
asked() { python3 -I -c "
import json, sys
lines = [json.loads(l) for l in open(sys.argv[1], encoding='utf-8') if l.strip()]
print(sum(1 for l in lines if l['path'] == sys.argv[2] and l['q'] == sys.argv[3]))" "$log" "$1" "$2"; }

python3 -I "$here/search_fixture_server.py" "$port" "$root/shared/src/commonTest/fixtures/search" "$log" &
server=$!
trap 'kill $server 2> /dev/null || true' EXIT
for _ in $(seq 1 20); do
    curl -fsS "http://127.0.0.1:$port/api?q=x" > /dev/null 2>&1 && break
    sleep 0.5
done
: > "$log"

adb install -r "$apk" > /dev/null
adb shell am force-stop "$pkg"
adb reverse "tcp:$port" "tcp:$port"
# Nothing listens on the first Photon server: the app must move on to the second.
cat > "$out/settings.json" <<JSON
{"schemaVersion": 1, "servers": {
  "photon": [{"name": "Down", "url": "http://127.0.0.1:$dead_port"}, {"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "pinakes": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "overpass": [{"name": "Fixtures", "url": "http://127.0.0.1:$port/api/interpreter"}],
  "open_meteo": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}]}}
JSON
adb push "$out/settings.json" /data/local/tmp/pubky-maps-settings.json > /dev/null
adb shell chmod 644 /data/local/tmp/pubky-maps-settings.json
adb shell run-as "$pkg" mkdir -p files/datastore
adb shell run-as "$pkg" cp /data/local/tmp/pubky-maps-settings.json files/datastore/settings.json
adb shell run-as "$pkg" rm -f no_backup/recent-searches.json
# The map opens at the whole world, not where an earlier test left it.
adb shell run-as "$pkg" rm -f no_backup/map-view.json
# A log buffer large enough to keep StrictMode's reports from the start until the end.
adb logcat -G 16M || true
adb logcat -c || true
adb logcat -b crash -c || true

started=$(adb shell am start -W -n "$pkg/.android.MainActivity" 2>&1) || true
if grep -q "Error" <<< "$started"; then fail "the app did not start: $started"; fi
wait_for "Show my location" 60 > /dev/null || fail "the map screen did not appear"

# Typing: one request per source once the typing pauses, with the app's User-Agent.
xy=$(wait_for "Search" 10) || fail "no search bar"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text kunsthaus
wait_for "Heimplatz 1, 8001 Zürich" 30 > /dev/null || fail "no merged Kunsthaus result (Photon's address)"
wait_for "Museum" 5 > /dev/null || fail "the Kunsthaus result does not say its kind"
wait_for "On Pubky" 10 > /dev/null || fail "the Kunsthaus result has no Pubky mark (Pinakes)"
screenshot search-typing
check_alive "typing"
[ "$(asked /api kunsthaus)" = 1 ] || fail "Photon was asked $(asked /api kunsthaus) times for kunsthaus, expected once"
[ "$(asked /v1/search kunsthaus)" = 1 ] || fail "Pinakes was asked $(asked /v1/search kunsthaus) times for kunsthaus, expected once"
python3 -I -c "
import json, sys
lines = [json.loads(l) for l in open(sys.argv[1], encoding='utf-8') if l.strip()]
short = [l['q'] for l in lines if l['q'] is not None and len(l['q']) < 3]
assert not short, f'asked for short text: {short}'
# adb types fast, so typing pauses rarely; 9 letters asked per keystroke would be 7 requests.
photon = [l['q'] for l in lines if l['path'] == '/api']
assert len(photon) <= 3, f'Photon asked per keystroke: {photon}'
agents = {l['ua'] for l in lines}
assert all(a.startswith('PubkyMaps/') for a in agents), f'User-Agent: {agents}'
print('requests:', len(lines), 'user agents:', agents)" "$log" || fail "requests broke the fair-use rules"

# Search key: the results on the map, then the place.
adb shell input keyevent KEYCODE_ENTER
wait_for "Show my location" 15 > /dev/null || fail "Search did not show the results on the map"
# The results are a sheet with a handle; its rows say the address too, so the place is found by Directions.
wait_for "Drag handle" 10 > /dev/null || fail "the results on the map are no sheet with a handle"
xy=$(wait_for "Heimplatz 1, 8001 Zürich" 10) || fail "no results list on the map"
screenshot search-results
tap_to "$xy" "Heimplatz 1, 8001 Zürich" "Directions" 15 > /dev/null || fail "the place's sheet did not open"
# The place's sheet, with its handle (Back closes it, as a drag down does).
wait_for "Drag handle" 5 > /dev/null || fail "the place opened no sheet"
screenshot search-place
check_alive "place card"

# Back: the results, then the map with an empty bar.
adb shell input keyevent KEYCODE_BACK
# "Tram stop" is a row of the results only: the place's page says the address too.
wait_for "Tram stop" 10 > /dev/null || fail "back from the place did not return to the results"
adb shell input keyevent KEYCODE_BACK
sleep 1
dump=$(dump_ui after-back) || exit 1
centre_of "$dump" "Search" > /dev/null || fail "back from the results did not empty the bar"
if centre_of "$dump" "Tram stop" > /dev/null; then fail "the results stayed after back"; fi

# Coordinates: no request, not even for their first half ("47.", "47.37,") when adb pauses between keys
# longer than the search's typing pause, and a card titled with the point.
lines_before=$(wc -l < "$log")
xy=$(wait_for "Search" 10) || fail "no search bar after back"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text "47.37,8.54"
adb shell input keyevent KEYCODE_ENTER
wait_for "Coordinates" 15 > /dev/null || fail "typed coordinates did not open a card"
# The camera rests on the point; the Pubky places layer must not ask for that area either.
sleep 3
screenshot search-coordinates
python3 -I -c "
import json, sys
lines = [json.loads(l) for l in open(sys.argv[1], encoding='utf-8') if l.strip()]
after = lines[int(sys.argv[2]):]
assert not after, f'requests while typed coordinates were shown: {after}'
def centred(box):
    w, s, e, n = map(float, box.split(','))
    return abs((w + e) / 2 - 8.54) < 0.005 and abs((s + n) / 2 - 47.37) < 0.005
sent = [l for l in lines if '47.37' in (l['q'] or '') or '47.37' in (l.get('uri') or '') or (l.get('bbox') and centred(l['bbox']))]
assert not sent, f'the typed point was sent: {sent}'" "$log" "$lines_before" || fail "coordinates went to the network"
adb shell input keyevent KEYCODE_BACK
sleep 1

# Recent searches: the picked place and the coordinates, newest first.
xy=$(wait_for "Search" 10) || fail "no search bar for recents"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
wait_for "Recent searches" 10 > /dev/null || fail "no recent searches for an empty bar"
wait_for "Kunsthaus" 5 > /dev/null || fail "the picked place is not a recent search"
wait_for "47.37,8.54" 5 > /dev/null || fail "the coordinates are not a recent search"
screenshot search-recent
check_alive "recent searches"
adb shell input keyevent KEYCODE_BACK
adb shell input keyevent KEYCODE_BACK
sleep 1

# This area: the map still shows the typed point at zoom 16. Kunsthaus (the fixtures' answer to both
# requests) is 600 m east of it, outside the view: with no result in view the list is one list, its
# first row a result, with no "Elsewhere" title over it (the map goes to them).
lines_before=$(wc -l < "$log")
xy=$(wait_for "Search" 10) || fail "no search bar for the area search"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text kunsthaus
adb shell input keyevent KEYCODE_ENTER
wait_for "Tram stop" 30 > /dev/null || fail "the area search listed no results"
dump=$(dump_ui "elsewhere") || exit 1
if centre_of "$dump" "Elsewhere" > /dev/null; then fail "a list with no result in view is titled Elsewhere"; fi
screenshot search-elsewhere
check_alive "area search"
python3 -I -c "
import json, sys
lines = [json.loads(l) for l in open(sys.argv[1], encoding='utf-8') if l.strip()][int(sys.argv[2]):]
asked = [l for l in lines if l['q'] == 'kunsthaus']
for path in ('/api', '/v1/search'):
    boxes = [l['bbox'] for l in asked if l['path'] == path and l['bbox']]
    assert boxes, f'{path} was not asked for the view: {asked}'
    assert any(l['path'] == path and not l['bbox'] for l in asked), f'{path} was not asked near the centre: {asked}'
    for box in boxes:
        w, s, e, n = map(float, box.split(','))
        # The view around the typed point at zoom 16: a few hundred metres, holding the point.
        assert w < 8.54 < e and s < 47.37 < n and e - w < 0.05, f'{path} view box {box} is not the map in view'
print('area search requests:', len(asked))" "$log" "$lines_before" || fail "the area search did not ask for the view"

# No scope chips: every result is elsewhere (the map's fit moves to them), so "This area" would list
# none of the places on screen and "Everywhere" the same list.
dump=$(dump_ui "scope") || exit 1
if centre_of "$dump" "This area" > /dev/null; then fail "scope chips offered with every result elsewhere"; fi

# Search this area: the map has fitted Kunsthaus; a swipe across the map above the half-open sheet
# pans it east, the map offers "Search this area", and its tap asks each source once more, near the
# new centre and for the new view (east of every box asked before), then the offer is gone.
sleep 3
# The map's own fit is no move of the user's: nothing offered yet.
dump=$(dump_ui "before-pan") || exit 1
if centre_of "$dump" "Search this area" > /dev/null; then fail "Search this area offered before the user moved the map"; fi
size=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
width=${size%x*}
height=${size#*x}
lines_before_pan=$(wc -l < "$log")
adb shell input swipe $((width * 7 / 10)) $((height * 3 / 10)) $((width * 3 / 10)) $((height * 3 / 10)) 400
sleep 2
xy=$(wait_for "Search this area" 10) || fail "no Search this area after panning the map with results open"
screenshot search-this-area
lines_before_tap=$(wc -l < "$log")
python3 -I -c "
import json, sys
lines = [json.loads(l) for l in open(sys.argv[1], encoding='utf-8') if l.strip()][int(sys.argv[2]):]
assert not [l for l in lines if l['q'] == 'kunsthaus'], lines" "$log" "$lines_before_pan" ||
    fail "panning the map asked search before Search this area was tapped"
adb shell input tap $xy  # not tap_to: a second tap would ask each source again, and the requests are counted
sleep 4
check_alive "search this area"
python3 -I -c "
import json, sys
lines = [json.loads(l) for l in open(sys.argv[1], encoding='utf-8') if l.strip()]
before, after = lines[int(sys.argv[2]):int(sys.argv[3])], lines[int(sys.argv[3]):]
for path in ('/api', '/v1/search'):
    old = [float(l['bbox'].split(',')[0]) for l in before if l['path'] == path and l['bbox']]
    new = [l for l in after if l['path'] == path and l['q'] == 'kunsthaus']
    boxes = [l['bbox'] for l in new if l['bbox']]
    assert len(boxes) == 1 and len(new) == 2, f'{path} was not asked once near and once for the view: {new}'
    assert float(boxes[0].split(',')[0]) > max(old), f'{path} view box {boxes[0]} is not east of the boxes asked before'
print('search this area requests:', len(after))" "$log" "$lines_before" "$lines_before_tap" || fail "Search this area did not ask for the new view"
dump=$(dump_ui "after-this-area") || exit 1
if centre_of "$dump" "Search this area" > /dev/null; then fail "Search this area is still offered after its tap"; fi
centre_of "$dump" "Kunsthaus" > /dev/null || fail "the results are gone after Search this area"
# Search hid the keyboard: one back leaves the results.
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "back from the area search did not empty the bar"

# A category: "cafe" marks every café of the base map's tiles in view (the fixtures answer it with no
# result, so only the tiles' cafés can be on the map) and lists them (rows "Café": the tiles give no
# address), and a mark's tap opens that café's card; Back returns to the category's results, and a
# row of a mark opens its café too. The
# view: Zürich's old town at zoom 16 (typed coordinates), where the tiles hold dozens of cafés.
xy=$(wait_for "Search" 10) || fail "no search bar for the category search"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text "47.3717,8.5435"
adb shell input keyevent KEYCODE_ENTER
wait_for "Coordinates" 15 > /dev/null || fail "the old town's coordinates did not open a card"
adb shell input keyevent KEYCODE_BACK
xy=$(wait_for "Search" 10) || fail "no search bar after the old town's coordinates"
# The tiles of the view drawn, for the red the map itself has. The marks are search's red #d93025.
# The emulator's map draws it as it is, or at 90 % as #c32b21 (run 46554763539, every mark's fill)
# where the last frames of the map's own fade were not drawn: with the results' pins on the map, whose
# coming in draws more frames, the marks have the full colour (run 49446926846). Both count.
sleep 5
screenshot search-category-before
# spots NAME: the red marks of screenshot NAME on the map under the bar and over the results' sheet,
# left of the map's buttons: their count, then one "x y pixels" per spot. An 18 dp mark is ~880 red pixels
# on the emulator's screen with the dot of a kind without an icon, ~780 with a kind's white glyph (its
# outline white too); a red speck of the base map is not one.
spots() { python3 -I "$here/png_spots.py" "$out/$1.png" 0.03 0.14 0.82 0.5 '#c32b21,#d93025' 120; }
spots search-category-before > "$out/spots-before.txt" || fail "png_spots could not read search-category-before.png"
before=$(head -1 "$out/spots-before.txt")
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text cafe
adb shell input keyevent KEYCODE_ENTER
# The marks the map draws are the list's rows, once it has drawn them.
wait_for "Café" 30 > /dev/null || fail "the category search lists none of the cafés the map marks"
dump=$(dump_ui "category-list") || exit 1
if centre_of "$dump" "Nothing to list for “cafe”: the map marks any in view" > /dev/null; then
    fail "the category search lists the cafés the map marks and still says it has nothing to list (category-list.xml)"
fi
# The marks' layer comes with the answer and is drawn with the next frames of the software renderer:
# taken again every 2 s, up to 12 s, until they are there.
for take in 1 2 3 4 5 6; do
    sleep 2
    screenshot search-category
    found=$(spots search-category) || fail "png_spots could not read search-category.png"
    marks=$(head -1 <<< "$found")
    echo "category marks, take $take: $marks (before the search: $before)"
    [ "$((marks - before))" -ge 5 ] && break
done
check_alive "category search"
[ "$((marks - before))" -ge 5 ] || fail "only $((marks - before)) cafés marked in the old town at zoom 16 (search-category.png)"
# A mark's tap picks its café: a card titled with its name, "Café" under it. The mark tapped is a
# spot of one mark's size (the median spot: several marks that overlap make a larger one, whose
# centre can lie between them) and no spot of the map before the search.
mark=$(python3 -I -c "
import sys
before = [tuple(map(int, l.split())) for l in open(sys.argv[1]).read().splitlines()[1:]]
spots = [tuple(map(int, l.split())) for l in sys.argv[2].splitlines()[1:]]
new = [s for s in spots if all(abs(s[0] - b[0]) > 20 or abs(s[1] - b[1]) > 20 for b in before)]
one = sorted(new, key=lambda s: s[2])[len(new) // 2]
print(one[0], one[1])" "$out/spots-before.txt" "$found") || fail "no café mark to tap"
adb shell input tap $mark  # not tap_to: a point of the map, with no label to find it by again
# The list's rows say "Café" too, on a sheet with a handle of its own: the place's sheet is the one with Directions.
deadline=$((SECONDS + 15))
while true; do
    dump=$(dump_ui "category-card") || exit 1
    grep -qE 'text="Café( ·[^"]*)?"' "$dump" && centre_of "$dump" "Directions" > /dev/null && break
    ((SECONDS < deadline)) || fail "tapping a café's mark did not open its card (category-card.xml)"
    sleep 1
done
screenshot search-category-card
check_alive "category card"
# Back: the category's results again, with the rows of its marks.
adb shell input keyevent KEYCODE_BACK
category_rows() {
    local deadline=$((SECONDS + 10)) dump
    while ((SECONDS < deadline)); do
        dump=$(dump_ui "category-rows") || exit 1
        if ! centre_of "$dump" "Directions" > /dev/null && centre_of "$dump" "Café"; then return 0; fi
        sleep 1
    done
    return 1
}
row=$(category_rows) || fail "back from the café did not return to the category's rows (category-rows.xml)"
screenshot search-category-rows
# A row of a mark opens its café's card, as its mark does.
adb shell input tap $row  # not tap_to: several rows say "Café", and the card it opens too
wait_for "Directions" 15 > /dev/null || fail "tapping a row of the cafés the map marks did not open its card"
check_alive "category row card"
adb shell input keyevent KEYCODE_BACK
category_rows > /dev/null || fail "back from the café's row did not return to the category's rows"
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "back from the category search did not empty the bar"

# Crowded marks give way to each other: "restaurants" over the old town at zoom 14, where one tile
# holds 532 named restaurants, marks some (the better known) and no two marks touch (each spot is of
# one mark's size; drawn overlapping, they made a red carpet of merged spots).
xy=$(wait_for "Search" 10) || fail "no search bar for the crowded category search"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text "'geo:47.3717,8.5435?z=14'"
adb shell input keyevent KEYCODE_ENTER
wait_for "Coordinates" 15 > /dev/null || fail "the old town's geo: link did not open a card"
adb shell input keyevent KEYCODE_BACK
xy=$(wait_for "Search" 10) || fail "no search bar after the old town's geo: link"
sleep 5
screenshot search-crowded-before
spots search-crowded-before > "$out/spots-crowded-before.txt" || fail "png_spots could not read search-crowded-before.png"
before=$(head -1 "$out/spots-crowded-before.txt")
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text restaurants
adb shell input keyevent KEYCODE_ENTER
wait_for "Restaurant" 30 > /dev/null || fail "the crowded category search lists none of the restaurants the map marks"
for take in 1 2 3 4 5 6; do
    sleep 2
    screenshot search-crowded
    found=$(spots search-crowded) || fail "png_spots could not read search-crowded.png"
    marks=$(head -1 <<< "$found")
    echo "crowded marks, take $take: $marks (before the search: $before)"
    [ "$((marks - before))" -ge 5 ] && break
done
check_alive "crowded category search"
[ "$((marks - before))" -ge 5 ] || fail "only $((marks - before)) restaurants marked in the old town at zoom 14 (search-crowded.png)"
# The new spots (none of the map before the search) are whole marks (~880 red pixels each): none
# of two or more merged, and not mostly the crescents a mark's white outline leaves of one under it.
sizes=$(python3 -I -c "
import sys
before = [tuple(map(int, l.split())) for l in open(sys.argv[1]).read().splitlines()[1:]]
spots = [tuple(map(int, l.split())) for l in sys.argv[2].splitlines()[1:]]
new = sorted(s[2] for s in spots if all(abs(s[0] - b[0]) > 20 or abs(s[1] - b[1]) > 20 for b in before))
print(new[-1], new[len(new) // 2])" "$out/spots-crowded-before.txt" "$found") || fail "no restaurant mark to measure"
read -r largest median <<< "$sizes"
echo "crowded marks: largest spot $largest, median $median red pixels"
[ "$largest" -le 1300 ] || fail "restaurant marks overlap at zoom 14: a spot of $largest red pixels (search-crowded.png)"
[ "$median" -ge 650 ] || fail "restaurant marks cover each other at zoom 14: the median spot is $median red pixels (search-crowded.png)"
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "back from the crowded category search did not empty the bar"

# Outdoor essentials: over the old town at zoom 16 (typed coordinates), where the base map's tiles
# hold dozens of drinking water taps (Zürich's fountains), turning the layer on in Map layers draws
# its water-blue badges (#0288D1, or #027abc at 90 % as the red marks above) from the base map's own
# tiles, and a badge's tap opens its place, named by its kind when it has no name. The layer is
# turned off again for the steps after (the choice is kept in the settings).
# layer_switch NAME STATE: taps the layer's switch in Map layers, expects it at STATE, closes the panel.
layer_switch() {
    local name="$1" want="$2" xy state dump
    xy=$(wait_for "Map layers" 15) || fail "no Map layers button for $name"
    xy=$(tap_to "$xy" "Map layers" "$name" 10) || fail "the layers panel did not open or has no $name"
    adb shell input tap $xy  # not tap_to: a switch
    sleep 1
    dump=$(dump_ui "layer-${name// /-}-$want") || exit 1
    state=$(checked_of "$dump" "$name") || true
    [ "$state" = "$want" ] || fail "the switch did not turn $name to $want (it is ${state:-not found})"
    adb shell input keyevent KEYCODE_BACK
    wait_gone "$name" 5 || fail "Back did not close the layers panel"
}
xy=$(wait_for "Search" 10) || fail "no search bar for Outdoor essentials"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text "47.3717,8.5435"
adb shell input keyevent KEYCODE_ENTER
wait_for "Coordinates" 15 > /dev/null || fail "the old town's coordinates did not open a card"
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "no search bar after the old town's coordinates"
sleep 5
screenshot outdoor-before
# blue NAME: the badges of screenshot NAME, in the same part of the map as the red marks. A 20 dp badge
# is ~1300 blue pixels on the emulator's screen around its white glyph; the base map's water is a paler blue.
blue() { python3 -I "$here/png_spots.py" "$out/$1.png" 0.03 0.14 0.82 0.5 '#027abc,#0288d1' 400; }
blue outdoor-before > "$out/outdoor-before.txt" || fail "png_spots could not read outdoor-before.png"
before=$(head -1 "$out/outdoor-before.txt")
layer_switch "Outdoor essentials" true
for take in 1 2 3 4 5 6; do
    sleep 2
    screenshot outdoor
    found=$(blue outdoor) || fail "png_spots could not read outdoor.png"
    badges=$(head -1 <<< "$found")
    echo "outdoor badges, take $take: $badges (before the layer: $before)"
    [ "$((badges - before))" -ge 3 ] && break
done
check_alive "outdoor essentials"
[ "$((badges - before))" -ge 3 ] || fail "only $((badges - before)) outdoor badges in the old town at zoom 16 (outdoor.png)"
badge=$(python3 -I -c "
import sys
before = [tuple(map(int, l.split())) for l in open(sys.argv[1]).read().splitlines()[1:]]
spots = [tuple(map(int, l.split())) for l in sys.argv[2].splitlines()[1:]]
new = [s for s in spots if all(abs(s[0] - b[0]) > 20 or abs(s[1] - b[1]) > 20 for b in before)]
one = sorted(new, key=lambda s: s[2])[len(new) // 2]
print(one[0], one[1])" "$out/outdoor-before.txt" "$found") || fail "no outdoor badge to tap"
adb shell input tap $badge  # not tap_to: a point of the map, with no label to find it by again
deadline=$((SECONDS + 15))
while true; do
    dump=$(dump_ui "outdoor-card") || exit 1
    grep -qE 'text="(Drinking water|Toilets|Shelter|Picnic site)( ·[^"]*)?"' "$dump" && centre_of "$dump" "Directions" > /dev/null && break
    ((SECONDS < deadline)) || fail "tapping an outdoor badge opened no place card of an outdoor kind (outdoor-card.xml)"
    sleep 1
done
screenshot outdoor-card
check_alive "outdoor card"
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "back from the outdoor badge's place did not return to the map"
layer_switch "Outdoor essentials" false

# Wheelchair access: over Enge at zoom 16 (typed coordinates), inside the grid cell (546, 3031) whose
# recorded Overpass answer holds 1,358 places (465 accessible), turning the layer on in Map layers asks
# the fixture server for the cell (by its box, not the typed point) and draws the accessible places'
# green badges (#188038, or #157332 at 90 %). They give way to each other where they crowd: each new
# green spot is one badge (a 20 dp badge is ~1300 pixels as Outdoor essentials'; badges drawn over
# each other made spots of two and more). A green badge's tap opens its place, accessible.
xy=$(wait_for "Search" 10) || fail "no search bar for Wheelchair access"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text "47.3672,8.5391"
adb shell input keyevent KEYCODE_ENTER
wait_for "Coordinates" 15 > /dev/null || fail "Enge's coordinates did not open a card"
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "no search bar after Enge's coordinates"
sleep 5
screenshot wheelchair-before
# green NAME: the badges of screenshot NAME, in the open map from under the search bar to above the Map layers
# button. Which badges win their place changes from run to run, so the upper half alone can hold only one.
green() { python3 -I "$here/png_spots.py" "$out/$1.png" 0.03 0.11 0.97 0.78 '#157332,#188038' 400; }
green wheelchair-before > "$out/wheelchair-before.txt" || fail "png_spots could not read wheelchair-before.png"
before=$(head -1 "$out/wheelchair-before.txt")
layer_switch "Wheelchair access" true
for take in 1 2 3 4 5 6; do
    sleep 2
    screenshot wheelchair
    found=$(green wheelchair) || fail "png_spots could not read wheelchair.png"
    badges=$(head -1 <<< "$found")
    echo "wheelchair badges, take $take: $badges (before the layer: $before)"
    [ "$((badges - before))" -ge 5 ] && break
done
check_alive "wheelchair access"
[ "$((badges - before))" -ge 5 ] || fail "only $((badges - before)) green wheelchair badges in Enge at zoom 16 (wheelchair.png)"
python3 -I -c "
import json, sys
asked = [json.loads(l) for l in open(sys.argv[1]) if l.strip()]
boxes = [l['bbox'] for l in asked if l['path'] == '/api/interpreter']
assert '47.359375,8.531250,47.375000,8.546875' in boxes, f'the cell was not asked by its box: {boxes}'
assert all(l['ua'].startswith('PubkyMaps/') for l in asked if l['path'] == '/api/interpreter'), 'an Overpass request without the app User-Agent'
" "$log" || fail "the wheelchair layer did not ask Overpass for Enge's cell as expected"
sizes=$(python3 -I -c "
import sys
before = [tuple(map(int, l.split())) for l in open(sys.argv[1]).read().splitlines()[1:]]
spots = [tuple(map(int, l.split())) for l in sys.argv[2].splitlines()[1:]]
new = sorted(s[2] for s in spots if all(abs(s[0] - b[0]) > 20 or abs(s[1] - b[1]) > 20 for b in before))
print(new[-1], new[len(new) // 2])" "$out/wheelchair-before.txt" "$found") || fail "no wheelchair badge to measure"
read -r largest median <<< "$sizes"
echo "wheelchair badges: largest spot $largest, median $median green pixels"
[ "$largest" -le $((median * 3 / 2)) ] || fail "wheelchair badges overlap at zoom 16: a spot of $largest green pixels, the median $median (wheelchair.png)"
badge=$(python3 -I -c "
import sys
before = [tuple(map(int, l.split())) for l in open(sys.argv[1]).read().splitlines()[1:]]
spots = [tuple(map(int, l.split())) for l in sys.argv[2].splitlines()[1:]]
new = [s for s in spots if all(abs(s[0] - b[0]) > 20 or abs(s[1] - b[1]) > 20 for b in before)]
one = sorted(new, key=lambda s: s[2])[len(new) // 2]
print(one[0], one[1])" "$out/wheelchair-before.txt" "$found") || fail "no wheelchair badge to tap"
adb shell input tap $badge  # not tap_to: a point of the map, with no label to find it by again
wait_for "Directions" 15 > /dev/null || fail "tapping a green wheelchair badge opened no place page (no Directions)"
# The access is a row of the page's details, under the sheet's lowest stop: the handle raises the
# sheet a stop at a tap until the row is in view.
shown=""
for _ in 1 2 3; do
    dump=$(dump_ui "wheelchair-card") || exit 1
    if grep -q 'text="Wheelchair accessible"' "$dump"; then
        shown=1
        break
    fi
    xy=$(wait_for "Drag handle" 3) || fail "no handle on the wheelchair badge's place sheet"
    adb shell input tap $xy  # not tap_to: it raises the sheet a stop
    sleep 2
done
[ -n "$shown" ] || fail "tapping a green wheelchair badge opened no place that is wheelchair accessible (wheelchair-card.xml)"
screenshot wheelchair-card
check_alive "wheelchair card"
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "back from the wheelchair badge's place did not return to the map"
layer_switch "Wheelchair access" false

# Vegan: over Sihlporte / Talstrasse at zoom 16 (inside the same cell 546, 3031), turning Vegan on
# in Map layers draws the green badges (#1B5E20 / #558B2F) and a badge's tap opens its place with
# "Vegan only" or "Vegan options".
xy=$(wait_for "Search" 10) || fail "no search bar for Vegan"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text "47.3705,8.5365"
adb shell input keyevent KEYCODE_ENTER
wait_for "Coordinates" 15 > /dev/null || fail "Sihlporte's coordinates did not open a card"
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "no search bar after Sihlporte's coordinates"
sleep 5
screenshot vegan-before
vegan_green() { python3 -I "$here/png_spots.py" "$out/$1.png" 0.03 0.11 0.97 0.78 '#18551C,#1B5E20,#4D7D2A,#558B2F' 400; }
vegan_green vegan-before > "$out/vegan-before.txt" || fail "png_spots could not read vegan-before.png"
before=$(head -1 "$out/vegan-before.txt")
layer_switch "Vegan" true
for take in 1 2 3 4 5 6; do
    sleep 2
    screenshot vegan
    found=$(vegan_green vegan) || fail "png_spots could not read vegan.png"
    badges=$(head -1 <<< "$found")
    echo "vegan badges, take $take: $badges (before the layer: $before)"
    [ "$((badges - before))" -ge 3 ] && break
done
check_alive "vegan"
[ "$((badges - before))" -ge 3 ] || fail "only $((badges - before)) vegan badges at Sihlporte zoom 16 (vegan.png)"
badge=$(python3 -I -c "
import sys
before = [tuple(map(int, l.split())) for l in open(sys.argv[1]).read().splitlines()[1:]]
spots = [tuple(map(int, l.split())) for l in sys.argv[2].splitlines()[1:]]
new = [s for s in spots if all(abs(s[0] - b[0]) > 20 or abs(s[1] - b[1]) > 20 for b in before)]
one = sorted(new, key=lambda s: s[2])[len(new) // 2]
print(one[0], one[1])" "$out/vegan-before.txt" "$found") || fail "no vegan badge to tap"
adb shell input tap $badge  # not tap_to: a point of the map, with no label to find it by again
wait_for "Directions" 15 > /dev/null || fail "tapping a vegan badge opened no place page (no Directions)"
shown=""
for _ in 1 2 3; do
    dump=$(dump_ui "vegan-card") || exit 1
    if grep -qE 'text="Vegan (only|options)"' "$dump"; then
        shown=1
        break
    fi
    xy=$(wait_for "Drag handle" 3) || fail "no handle on the vegan badge's place sheet"
    adb shell input tap $xy  # not tap_to: it raises the sheet a stop
    sleep 2
done
[ -n "$shown" ] || fail "tapping a vegan badge opened no place saying Vegan only/options (vegan-card.xml)"
screenshot vegan-card
check_alive "vegan card"
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "back from the vegan badge's place did not return to the map"
layer_switch "Vegan" false

# Foraging: over Zürich cell (473, 85) centre (47.35, 8.55) at zoom 14, turning Foraging on asks
# Open-Meteo for the 14-day history and Overpass for forest leaf types, drawing both the cell's
# badge and the forest badges; tapping the cell badge opens the Foraging forecast sheet. In Northern
# winter (Dec–Feb) Foraging is hidden in Zürich's panel and shown in the Southern Hemisphere (Sydney),
# so it is turned on there and the map goes back to Zürich.
# A typed point goes to the middle of the map its Coordinates card leaves above it, or to the whole
# map's middle when that room has not settled within 600 ms; Back leaves the map there. From
# 47.35, 8.55 the room's middle left one recorded forest in view, beside a road shield at the top,
# and it was not drawn (run 52063549600). foraging-view-check.py keeps two recorded forests and the
# cell's badge inside the counted region for both. Back waits for the move: during the room's wait
# it would cancel it and leave the map where it was.
foraging_geo="47.3558,8.5554"
xy=$(wait_for "Search" 10) || fail "no search bar for Foraging"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text "'geo:$foraging_geo?z=14'"
adb shell input keyevent KEYCODE_ENTER
wait_for "Coordinates" 15 > /dev/null || fail "Foraging cell geo link did not open a card"
sleep 3  # the move: up to 600 ms for the card's room, then a flight of up to 1.2 s (slow emulator frames)
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "no search bar after Foraging coordinates"
sleep 5
screenshot foraging-before
foraging_spots() {
    python3 -I "$here/png_spots.py" "$out/$1.png" 0.03 0.11 0.97 0.78 \
        '#8E8D20,#9E9D24,#E2AD29,#FBC02D,#BB3810,#D03E12,#B22424,#C62828' 400
}
foraging_spots foraging-before > "$out/foraging-before.txt" || fail "png_spots could not read foraging-before.png"
before=$(head -1 "$out/foraging-before.txt")
xy=$(wait_for "Map layers" 15) || fail "no Map layers button for Foraging"
tap_to "$xy" "Map layers" "On the map" 10 > /dev/null || fail "the layers panel did not open for Foraging"
dump_layers=$(dump_ui "foraging-layers") || exit 1
if centre_of "$dump_layers" "Foraging" > /dev/null; then
    adb shell input keyevent KEYCODE_BACK
    wait_gone "On the map" 5 || fail "Back did not close the layers panel"
    layer_switch "Foraging" true
else
    adb shell input keyevent KEYCODE_BACK
    wait_gone "On the map" 5 || fail "Back did not close the layers panel"
    xy=$(wait_for "Search" 10) || fail "no search bar for Sydney Foraging"
    tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open for Sydney Foraging"
    sleep 1
    adb shell input text "'geo:-33.86,151.21?z=14'"
    adb shell input keyevent KEYCODE_ENTER
    wait_for "Coordinates" 15 > /dev/null || fail "Sydney geo link did not open a card"
    sleep 3  # the move: up to 600 ms for the card's room, then a flight of up to 1.2 s (slow emulator frames)
    adb shell input keyevent KEYCODE_BACK
    wait_for "Search" 10 > /dev/null || fail "no search bar after Sydney coordinates"
    layer_switch "Foraging" true
    xy=$(wait_for "Search" 10) || fail "no search bar returning to Zürich"
    tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open returning to Zürich"
    sleep 1
    adb shell input text "'geo:$foraging_geo?z=14'"
    adb shell input keyevent KEYCODE_ENTER
    wait_for "Coordinates" 15 > /dev/null || fail "Foraging cell geo link did not open a card on return"
    sleep 3  # the move: up to 600 ms for the card's room, then a flight of up to 1.2 s (slow emulator frames)
    adb shell input keyevent KEYCODE_BACK
    wait_for "Search" 10 > /dev/null || fail "no search bar after returning to Zürich"
    # Typed coordinates never leave the phone: a layer that is already on asks nothing there until the
    # map is moved. A slow drag of 60 px, so the map stops where the finger does.
    sleep 1
    adb shell input swipe 540 1200 540 1140 800
fi
for take in 1 2 3 4 5 6; do
    sleep 2
    screenshot foraging
    found=$(foraging_spots foraging) || fail "png_spots could not read foraging.png"
    badges=$(head -1 <<< "$found")
    echo "foraging badges, take $take: $badges (before the layer: $before)"
    [ "$((badges - before))" -ge 1 ] && break
done
check_alive "foraging"
[ "$((badges - before))" -ge 1 ] || fail "no foraging badge drawn over $foraging_geo (foraging.png)"
forest_spots() {
    python3 -I "$here/png_spots.py" "$out/$1.png" 0.03 0.11 0.97 0.78 \
        '#2E7D32,#29702D,#165B4A,#145243,#5F6B17,#556015' 250
}
found_forests=$(forest_spots foraging-before) || fail "png_spots could not read foraging-before.png for forests"
forest_before=$(head -1 <<< "$found_forests")
# The 1/64° cell the fixture server answers with recorded forests (FORAGING_FOREST_CELL); the
# shots wait for the app to have asked it, not any forest cell.
forest_cell="47.343750,8.546875,47.359375,8.562500"
# grep -c, not -q: it reads to the end, so pipefail never sees the first grep cut off.
forest_asked() { grep -F "\"bbox\": \"$forest_cell\"" "$log" | grep -c '"leaf_type": true' > /dev/null; }
wait_for_forest_badges() {
    local take found_forests
    forest_badges=0
    for take in 1 2 3 4 5 6; do
        if forest_asked; then
            screenshot foraging-forests
            found_forests=$(forest_spots foraging-forests) || fail "png_spots could not read foraging-forests.png"
            forest_badges=$(head -1 <<< "$found_forests")
            echo "foraging forest badges, take $take: $forest_badges (before: $forest_before)"
            [ "$((forest_badges - forest_before))" -ge 1 ] && return 0
        fi
        sleep 2
    done
    forest_asked || fail "Foraging never asked Overpass for the recorded forest cell $forest_cell (the map left it?)"
    if [ "$((forest_badges - forest_before))" -lt 1 ]; then
        screenshot foraging-forests
        found_forests=$(forest_spots foraging-forests) || fail "png_spots could not read foraging-forests.png"
        forest_badges=$(head -1 <<< "$found_forests")
        echo "foraging forest badges, final: $forest_badges (before: $forest_before)"
    fi
    [ "$((forest_badges - forest_before))" -ge 1 ] || fail "no foraging forest type badge drawn at zoom 14 after the forest cell's answer (foraging-forests.png)"
}
wait_for_forest_badges
python3 -I -c "
import json, sys
asked = [json.loads(l) for l in open(sys.argv[1]) if l.strip()]
om = [l for l in asked if l['path'] == '/v1/forecast']
assert om, 'Foraging layer did not query Open-Meteo /v1/forecast'
assert all(l['ua'].startswith('PubkyMaps/') for l in om), 'an Open-Meteo request without the app User-Agent'
forests = [l for l in asked if l['path'] == '/api/interpreter' and l.get('leaf_type')]
assert forests, 'Foraging layer did not query Overpass for forest leaf_type at zoom 14'
assert all(l['ua'].startswith('PubkyMaps/') for l in forests), 'a forest Overpass request without the app User-Agent'
finds = [l for l in asked if l['path'] == '/v1/search' and l.get('tags') and 'foraging' in l['tags']]
assert finds, 'Foraging layer did not query Pinakes for foraging tags at zoom 14'
assert all(l['ua'].startswith('PubkyMaps/') for l in finds), 'a foraging Pinakes request without the app User-Agent'
" "$log" || fail "the foraging layer did not query Open-Meteo, Overpass, and Pinakes as expected"
badge=$(python3 -I -c "
import sys
before = [tuple(map(int, l.split())) for l in open(sys.argv[1]).read().splitlines()[1:]]
spots = [tuple(map(int, l.split())) for l in sys.argv[2].splitlines()[1:]]
new = [s for s in spots if all(abs(s[0] - b[0]) > 20 or abs(s[1] - b[1]) > 20 for b in before)]
one = sorted(new, key=lambda s: s[2])[len(new) // 2]
print(one[0], one[1])" "$out/foraging-before.txt" "$found") || fail "no foraging badge to tap"
adb shell input tap $badge  # not tap_to: a point of the map, with no label to find it by again
wait_for "Foraging forecast" 15 > /dev/null || fail "tapping a foraging badge did not open Foraging forecast"
wait_for "Closed 1st–10th of each month · Max 1 kg/person/day · No picking in nature reserves." 10 > /dev/null || fail "Foraging forecast sheet missing Canton Zürich local rules"
dump_foraging=$(dump_ui "foraging-sheet") || exit 1
grep -q 'Canton Zürich, Switzerland' "$dump_foraging" || fail "Foraging forecast sheet missing Canton Zürich header (foraging-sheet.xml)"
grep -q 'Forests loaded here: 2 broadleaf · 1 mixed' "$dump_foraging" || fail "Foraging forecast sheet missing loaded forest summary (foraging-sheet.xml)"
grep -q '2 Pubky finds in 1 grid cell (~1 km)' "$dump_foraging" || fail "Foraging forecast sheet missing snapped Pubky finds summary (foraging-sheet.xml)"
grep -q '47.36° N, 8.55° E · 2 finds' "$dump_foraging" || fail "Foraging forecast sheet missing 0.01° snapped grid row (foraging-sheet.xml)"
grep -q 'Share a find (~1 km grid)' "$dump_foraging" || fail "Foraging forecast sheet missing Share a find button (foraging-sheet.xml)"
wait_for "Open-Meteo (CC BY 4.0)" 5 > /dev/null || fail "Foraging forecast sheet missing Open-Meteo credit"
grep -q 'OpenStreetMap contributors' "$dump_foraging" || fail "Foraging forecast sheet missing OpenStreetMap credit (foraging-sheet.xml)"
screenshot foraging-sheet
python3 -I -c "
import json, sys
asked = [json.loads(l) for l in open(sys.argv[1]) if l.strip()]
rev = [l for l in asked if l['path'] == '/reverse']
assert rev, 'Foraging forecast sheet did not query Photon /reverse for local picking rules'
assert all(l['ua'].startswith('PubkyMaps/') for l in rev), 'a Photon /reverse request without the app User-Agent'
" "$log" || fail "the foraging sheet did not query Photon /reverse for local rules"
check_alive "foraging sheet"
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "back from Foraging forecast did not return to the map"
layer_switch "Foraging" false

# Trail conditions (part of Hiking): over Uetliberg cell (543, 3030) at zoom 14, turning Hiking on asks
# Overpass for sac_scale ways and draws yellow/red/blue trail lines; tapping a line opens its
# OpenStreetMap way page with the SAC difficulty in Details.
xy=$(wait_for "Search" 10) || fail "no search bar for Hiking trail conditions"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
sleep 1
adb shell input text "'geo:47.35,8.49?z=14'"
adb shell input keyevent KEYCODE_ENTER
wait_for "Coordinates" 15 > /dev/null || fail "Hiking trail conditions geo link did not open a card"
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "no search bar after Hiking trail conditions coordinates"
sleep 5
screenshot trails-before
trail_spots() {
    # MapLibre draws the line or at 90 % while its fade finishes (like category marks above), so both
    # the full and faded fill/casing shades count.
    python3 -I "$here/png_spots.py" "$out/$1.png" 0.03 0.11 0.97 0.78 \
        '#FBC02D,#E1AC28,#E53935,#CE3330,#1E88E5,#1B7ACE,#5D4037,#543931,#7F0000,#720000,#0D47A1,#0C4091' 120
}
trail_spots trails-before > "$out/trails-before.txt" || fail "png_spots could not read trails-before.png"
before=$(head -1 "$out/trails-before.txt")
layer_switch "Hiking" true
for take in 1 2 3 4 5 6; do
    sleep 2
    screenshot trails
    found=$(trail_spots trails) || fail "png_spots could not read trails.png"
    lines=$(head -1 <<< "$found")
    echo "trail lines, take $take: $lines (before the layer: $before)"
    [ "$((lines - before))" -ge 1 ] && grep -q '"sac_scale": true' "$log" && break
done
check_alive "trails"
[ "$((lines - before))" -ge 1 ] || fail "no trail lines drawn over Uetliberg zoom 14 (trails.png)"
python3 -I -c "
import json, sys
asked = [json.loads(l) for l in open(sys.argv[1]) if l.strip()]
trails = [l for l in asked if l['path'] == '/api/interpreter' and l.get('sac_scale')]
assert trails, 'Trail conditions layer did not query Overpass for sac_scale at zoom 14'
assert all(l['ua'].startswith('PubkyMaps/') for l in trails), 'a trail Overpass request without the app User-Agent'
" "$log" || fail "the trail conditions layer did not query Overpass as expected"
trail_tap=$(python3 -I -c "
import importlib.util, sys
from pathlib import Path
spec = importlib.util.spec_from_file_location('png_stats', Path(sys.argv[1]) / 'png_stats.py')
png_stats = importlib.util.module_from_spec(spec)
spec.loader.exec_module(png_stats)
w, h, bpp, rows = png_stats.read_png(sys.argv[2])
_, _, bbpp, brows = png_stats.read_png(sys.argv[3])
shades = [bytes.fromhex(c) for c in ('FBC02D', 'E1AC28', 'E53935', 'CE3330', '1E88E5', '1B7ACE')]
left, top, right, bottom = int(0.03 * w), int(0.11 * h), int(0.97 * w), int(0.78 * h)
hits = []
for y in range(top, bottom):
    row = rows[y]
    brow = brows[y]
    for x in range(left, right):
        px = row[x * bpp : x * bpp + 3]
        bpx = brow[x * bbpp : x * bbpp + 3]
        if any(all(abs(a - b) <= 12 for a, b in zip(px, want)) for want in shades):
            if not any(all(abs(a - b) <= 12 for a, b in zip(bpx, want)) for want in shades):
                hits.append((x, y))
assert hits, 'no new trail pixel found'
x, y = hits[len(hits) // 2]
print(x, y)
" "$here" "$out/trails.png" "$out/trails-before.png") || fail "no trail line pixel to tap"
adb shell input tap $trail_tap  # not tap_to: a line on the map, with no accessibility node
wait_for "Directions" 15 > /dev/null || fail "tapping a trail line opened no place page (no Directions)"
shown=""
for _ in 1 2 3; do
    dump=$(dump_ui "trail-card") || exit 1
    if grep -qE 'text="(Strolling path|Hiking trail \(T1\)|Mountain trail \(T2\)|Demanding mountain trail \(T3\)|Alpine trail \(T4\)|Demanding alpine trail \(T5\)|Difficult alpine trail \(T6\))( ·[^"]*)?"' "$dump"; then
        shown=1
        break
    fi
    xy=$(wait_for "Drag handle" 3) || fail "no handle on the trail place sheet"
    adb shell input tap $xy  # not tap_to: it raises the sheet a stop
    sleep 2
done
[ -n "$shown" ] || fail "tapping a trail line opened no place saying its SAC grade (trail-card.xml)"
screenshot trail-card
check_alive "trail card"
adb shell input keyevent KEYCODE_BACK
wait_for "Search" 10 > /dev/null || fail "back from the trail place did not return to the map"
layer_switch "Hiking" false

check_alive "end"

check_strict_mode "search"
echo "search test passed"
