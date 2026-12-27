#!/usr/bin/env bash
# Offline maps on a running emulator, against two tiny map styles served on the runner
# (scripts/ci/offline_fixture_server.py through adb reverse; no public network): Settings > Offline
# maps > Custom area opens the area picker on the map; Download fetches the area in the light
# and the dark style until its row is done (it ends in its menu) under the name of the town the map labels in it, with
# the app's User-Agent, never more than 4 tile requests at once and no tile twice. Then the server
# moves its tiles to a new release and the app, started far from the area, updates the area by
# itself and replaces its packs, so no tile of the old release stays linked to it. With the server
# gone the area draws in light and dark (and in Offline mode) (the fixture's water colour, not the bare background) from
# the styles' cached copies, which the fixture serves expired (light) and expired `must-revalidate` (dark), so no
# style fails to load, also after three theme switches in one process (which count MainActivity's
# instances for StrictMode), and search, whose servers are gone too, finds the area's places in the
# offline maps, each saying whether it is open now from the opening hours the app kept for the area
# from Overpass (the server's fixture), as soon as the download began, and the place page of one shows
# those hours and its phone number. Delete, in the row's menu and after its question, removes it.
# Usage: emulator-offline.sh <apk> <out dir>
set -euo pipefail

apk=$1
out=$2
pkg=to.pubky.maps
port=18493
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$out"
log="$out/requests.jsonl"
: > "$log"
# shellcheck source=scripts/ci/emulator-lib.sh
source "$here/emulator-lib.sh"

python3 -I "$here/offline_fixture_server.py" "$port" "$log" &
server=$!
trap 'kill $server 2> /dev/null || true; adb shell cmd uimode night no > /dev/null 2>&1 || true' EXIT
for _ in $(seq 1 20); do
    curl -fsS "http://127.0.0.1:$port/light.json" > /dev/null 2>&1 && break
    sleep 0.5
done
: > "$log"

adb install -r "$apk" > /dev/null
adb shell am force-stop "$pkg"
adb reverse "tcp:$port" "tcp:$port"
cat > "$out/settings.json" <<JSON
{"schemaVersion": 1, "servers": {
  "map_style_light": [{"name": "Fixture light", "url": "http://127.0.0.1:$port/light.json"}],
  "map_style_dark": [{"name": "Fixture dark", "url": "http://127.0.0.1:$port/dark.json"}],
  "photon": [{"name": "Fixture Photon", "url": "http://127.0.0.1:$port/photon"}],
  "pinakes": [{"name": "Fixture Pinakes", "url": "http://127.0.0.1:$port/pinakes"}],
  "overpass": [{"name": "Fixture Overpass", "url": "http://127.0.0.1:$port/overpass"}]}}
JSON
adb push "$out/settings.json" /data/local/tmp/pubky-maps-settings.json > /dev/null
adb shell chmod 644 /data/local/tmp/pubky-maps-settings.json
adb shell run-as "$pkg" mkdir -p files/datastore
adb shell run-as "$pkg" cp /data/local/tmp/pubky-maps-settings.json files/datastore/settings.json
adb shell run-as "$pkg" rm -f no_backup/maplibre.db no_backup/maplibre.db-journal
adb logcat -c || true
adb logcat -b crash -c || true

# When the app last started (open_at); long before the script's start until it does.
app_started=-1000

# Starts the app afresh on a map link, from the whole world (not where the last start left the map).
# A Ready area's check starts 20 s after a start and walks each of its two styles for 10 s; a stop
# during a walk leaves the area "Update paused" until a later start walks it again (without a server,
# not at once). So a stop waits for a check that has started to end, whatever the steps since the
# start took (a run of theme switches, a search).
open_at() {
    local age=$((SECONDS - app_started))
    if ((age >= 15 && age < 45)); then sleep $((45 - age)); fi
    adb shell am force-stop "$pkg"
    adb shell run-as "$pkg" rm -f no_backup/map-view.json
    local started
    started=$(adb shell am start -W -a android.intent.action.VIEW -d "'geo:$1'" -p "$pkg" 2>&1) || true
    app_started=$SECONDS
    if grep -q "Error" <<< "$started"; then fail "the link did not reach the app: $started"; fi
    sleep 5
}

# Prints the resting map view and each downloaded area's bounds when a water check fails.
offline_area_diag() {
    local view
    view=$(adb shell "run-as $pkg cat no_backup/map-view.json 2>/dev/null" || true)
    echo "resting map view: ${view:-missing}"
    adb exec-out run-as "$pkg" cat no_backup/maplibre.db > "$out/maplibre-diag.db" 2>/dev/null || true
    python3 -I - "$out/maplibre-diag.db" <<'PY' || true
import json, math, sqlite3, sys
def tile_bounds(w, s, e, n, z=14):
    m = 2**z
    def tx(lon): return min(max(int(math.floor((lon + 180) / 360 * m)), 0), m - 1)
    def ty(lat):
        c = max(min(lat, 85.05112878), -85.05112878) * math.pi / 180
        return min(max(int(math.floor((1 - math.log(math.tan(c) + 1 / math.cos(c)) / math.pi) / 2 * m)), 0), m - 1)
    def pt(x, y):
        return x / m * 360 - 180, math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * y / m))))
    tw, tn = pt(tx(w), ty(n))
    te, ts = pt(tx(e) + 1, ty(s) + 1)
    return tw, ts, te, tn
try:
    db = sqlite3.connect(f"file:{sys.argv[1]}?mode=ro", uri=True)
    for row_id, desc in db.execute("SELECT id, description FROM regions").fetchall():
        meta = json.loads(desc)
        tb = tile_bounds(meta["west"], meta["south"], meta["east"], meta["north"])
        print(f"region {row_id}: {meta.get('name')} bounds=({meta.get('west')}, {meta.get('south')}, {meta.get('east')}, {meta.get('north')}) z14_tiles={tb}")
except Exception as e:
    print(f"could not read regions: {e}")
PY
}

# Waits until the map shows the fixture's water colour $2 over most of the frame's top half.
expect_water() {
    local stats share=0
    for _ in $(seq 1 15); do
        screenshot "$1"
        stats=$(python3 -I "$here/png_stats.py" "$out/$1.png" 0.15 0.2 0.85 0.45 "$2") || stats="0 1.000 0"
        share=$(awk '{print $3}' <<< "$stats")
        if python3 -I -c "import sys; sys.exit(float(sys.argv[1]) < 0.8)" "$share"; then
            echo "$1: water covers $share of the map"
            return 0
        fi
        sleep 2
    done
    offline_area_diag
    fail "the offline map does not draw ($1): water covers $share of the map"
}

open_offline_maps() {
    local xy
    xy=$(wait_for "You" 30) || fail "no You button on the map"
    xy=$(tap_to "$xy" "You" "Settings" 15) || fail "You did not open"
    xy=$(tap_to "$xy" "Settings" "Offline maps" 15) || fail "Settings did not open (no Offline maps)"
    tap_to "$xy" "Offline maps" "Custom area" 15 > /dev/null || fail "Offline maps did not open (no Custom area)"
}

# Waits up to $2 seconds until the list shows the area done: its row ends in its menu ("More for
# Fixture Town") where a download's ends in its ring with Pause or Resume.
wait_ready() {
    local deadline=$((SECONDS + $2)) dump
    while ((SECONDS < deadline)); do
        dump=$(dump_ui "$1") || exit 1
        if grep -q 'content-desc="More for Fixture Town"' "$dump" && ! grep -q 'text="Stopped at ' "$dump"; then return 0; fi
        sleep 3
    done
    return 1
}

# A map link puts the map on a few streets of Zürich: small enough for one download.
zurich="47.3769,8.5417?z=16"
open_at "$zurich"

open_offline_maps
xy=$(wait_for "Custom area" 15) || fail "no Custom area on the Offline maps page"
tap_to "$xy" "Custom area" "The map in the frame, light and dark, to use without a connection." 30 > /dev/null ||
    fail "the area picker does not offer the area on screen"
screenshot picker
check_alive "area picker"
xy=$(wait_for "Download" 5) || fail "no Download button in the area picker"
# From here on the requests are the download's (the map has its tiles already); a tile request of
# the map that is still open finishes first.
sleep 2
: > "$log"
adb shell input tap $xy  # not tap_to: a second tap would start a second download

# The area is listed under Custom areas, apart from the regions.
wait_for "Custom areas" 15 > /dev/null || fail "Download did not open the Offline maps page"
wait_ready offline-list 120 || fail "the offline map did not finish downloading"
# Named after the town the map labels in the frame, not its coordinates.
wait_for "Fixture Town" 5 > /dev/null || fail "the offline map is not named after the town in its area"
screenshot offline-ready
check_alive "offline map ready"

# The light style downloads first; the dark one finds the tiles they share on the phone.
python3 -I - "$log" <<'PY' || fail "the download did not keep to the limits"
import collections, json, sys
lines = [json.loads(line) for line in open(sys.argv[1], encoding="utf-8") if line.strip()]
tiles = [line for line in lines if line["path"].startswith("/tiles/")]
assert tiles, "no tile was requested"
most = max(line["open"] for line in tiles)
assert most <= 4, f"{most} tile requests at once"
agents = {line["ua"] for line in tiles}
assert all(agent.startswith("PubkyMaps/") for agent in agents), f"tiles asked as {agents}"
twice = [path for path, n in collections.Counter(line["path"] for line in tiles).items() if n > 1]
assert not twice, f"tiles requested more than once: {twice}"
print(f"{len(tiles)} tile requests, at most {most} at once, as {sorted(agents)}")
details = [line for line in lines if line["path"] == "/overpass"]
assert len(details) == 1, f"{len(details)} Overpass queries for the area's place details, not 1"
assert details[0]["ua"].startswith("PubkyMaps/"), f"Overpass asked as {details[0]['ua']}"
assert "[bbox:" in details[0]["query"] and "make end;out;" in details[0]["query"], details[0]["query"]
for key in ('"wikipedia"', '"wikidata"', '"wikivoyage"'):
    assert key in details[0]["query"], details[0]["query"]
print(f"one Overpass query for the place details: {details[0]['query'][:80]}...")
PY
cp "$log" "$out/download.jsonl"

# The server publishes a new release of its map data at new tile addresses. The app starts on the
# other side of the world, so the map itself fetches none of the area's new tiles: only the app's
# check for updates (20 s after the start) can.
curl -fsS "http://127.0.0.1:$port/release/2" > /dev/null
# On a metered network a check stops as soon as it finds the new release: the update needs the
# emulator's Wi-Fi as the default network.
adb shell svc wifi enable || true
default_network() {
    local dump id
    dump=$(adb shell dumpsys connectivity 2> /dev/null) || return 1
    id=$(sed -n 's/.*Active default network: \([0-9]*\).*/\1/p' <<< "$dump" | sed -n 1p)
    [ -n "$id" ] || return 1
    grep -E "network\{$id\}" <<< "$dump" | sed -n 1p
}
network=""
for _ in $(seq 1 15); do
    network=$(default_network) || network=""
    grep -q NOT_METERED <<< "$network" && break
    sleep 2
done
echo "default network: ${network:-none reported}" | cut -c 1-300
: > "$log"
open_at "-33.8688,151.2093?z=16"
# Exit 3: not yet. The map's flight to Sydney may fetch a low-zoom tile of the area itself (MapLibre's
# own client); it counts, while the limits are checked on the app's requests.
updated=""
deadline=$((SECONDS + 150))
while ((SECONDS < deadline)); do
    rc=0
    python3 -I - "$out/download.jsonl" "$log" <<'PY' || rc=$?
import collections, json, sys
def tiles(path):
    lines = [json.loads(line) for line in open(path, encoding="utf-8") if line.strip()]
    return [line for line in lines if line["path"].startswith("/tiles/")]
before = {tuple(line["path"].split("/")[3:]) for line in tiles(sys.argv[1])}
now = [line for line in tiles(sys.argv[2]) if tuple(line["path"].split("/")[3:]) in before]
got = {tuple(line["path"].split("/")[3:]) for line in now if line["path"].startswith("/tiles/2/")}
if not before <= got:
    sys.exit(3)
app = [line for line in now if line["ua"].startswith("PubkyMaps/")]
assert app, "the app fetched none of the area's new tiles"
assert max(line["open"] for line in app) <= 4, "the update sent more than 4 tile requests at once"
twice = [p for p, n in collections.Counter(line["path"] for line in app).items() if n > 1]
assert not twice, f"the update requested tiles more than once: {twice}"
print(f"the area's {len(got)} tiles of the new release are on the phone, {len(app)} fetched by the update")
PY
    if ((rc == 0)); then
        updated=1
        break
    fi
    ((rc == 3)) || fail "the update did not keep to the limits"
    sleep 5
done
cp "$log" "$out/update.jsonl"
[ -n "$updated" ] || fail "the app did not update the offline map to the server's new tiles (default network: ${network:-none reported})"
open_offline_maps
wait_ready offline-updated 60 || fail "the updated offline map is not Ready"
check_alive "offline map updated"
# The check walks each style for 10 s and marks it until its walk ends; the row says Ready during
# a walk, Updating from a walk still downloading after its 10 s until the last walk ends. Stopping
# the app before both walks end leaves the area "Update paused" at the next start until its first
# check walks it again, so the steps below would not see it Ready at once.
sleep 25

# After the update the app replaces each style's pack by one that links only the new release's
# tiles, and deletes the old one: no tile of the release before stays linked to the area (MapLibre's
# map cache keeps them within its size limit). Read from a copy of MapLibre's database (journal mode
# DELETE, so a copy taken between two writes is whole; a torn one is taken again).
linked=""
for _ in $(seq 1 20); do
    adb exec-out run-as "$pkg" cat no_backup/maplibre.db > "$out/maplibre-updated.db" || true
    rc=0
    linked=$(python3 -I - "$out/maplibre-updated.db" <<'PY'
import sqlite3, sys
try:
    db = sqlite3.connect(f"file:{sys.argv[1]}?mode=ro", uri=True)
    regions = db.execute("SELECT COUNT(*) FROM regions").fetchone()[0]
    rows = db.execute(
        "SELECT t.url_template, COUNT(*) FROM region_tiles r JOIN tiles t ON t.id = r.tile_id GROUP BY t.url_template"
    ).fetchall()
    cached = db.execute("SELECT COUNT(*) FROM tiles WHERE url_template LIKE '%/tiles/1/%'").fetchone()[0]
except sqlite3.DatabaseError as e:
    print(f"unreadable copy: {e}")
    sys.exit(3)
links = {template.split("/tiles/")[1].split("/")[0]: n for template, n in rows}
print(f"{regions} packs; tiles linked per release: {links}; release 1 tiles in the database: {cached}")
sys.exit(0 if regions == 2 and "2" in links and "1" not in links else 3)
PY
) || rc=$?
    ((rc == 0)) && break
    sleep 3
done
echo "$linked"
((rc == 0)) || fail "the update left the release before's tiles linked to the offline map: $linked"

# Without the server the area still draws, in both themes. Each map load asks the server for its
# style again (the fixture's are expired, the dark one `must-revalidate` too); the app keeps the cached copy, where
# MapLibre's own answer, the error, would fail the style and the map would move on to nothing.
kill "$server"
wait "$server" 2> /dev/null || true
gone=$(adb shell date +"'%m-%d %H:%M:%S.000'" | tr -d '\r')
open_at "$zurich"
wait_for "You" 30 > /dev/null || fail "the map screen did not appear offline"
expect_water offline-light "#3c78d8"
adb shell cmd uimode night yes
open_at "$zurich"
wait_for "You" 30 > /dev/null || fail "the map screen did not appear offline (dark)"
expect_water offline-dark "#1c4587"
# Three theme switches in this one process, each with the map drawn after it. A switch recreates
# MainActivity, and Android counts its instances when the old one is destroyed: the old one still
# counts then, so only an earlier one that is still in memory (a leak) goes over the limit. That
# needs a second recreation in the same process; open_at's force-stop would start the count afresh.
# The 5 s after a redraw let the old activity's teardown (MapLibre's render thread) finish, so only
# an activity still held seconds after its destroy counts.
adb shell cmd uimode night no
expect_water offline-light-recreated "#3c78d8"
sleep 5
adb shell cmd uimode night yes
expect_water offline-dark-recreated "#1c4587"
sleep 5
adb shell cmd uimode night no
expect_water offline-light-recreated-again "#3c78d8"
read_logcat -T "$gone" > "$out/logcat-without-server.txt" 2> /dev/null || fail "could not read the log without the server"
failed=$(grep -E "loading style failed" "$out/logcat-without-server.txt") || true
echo "five map loads without the server, styles failed to load: $(grep -c . <<< "$failed")"
[ -z "$failed" ] || fail "a cached style failed to load without the server: ${failed:0:300}"
check_alive "offline map drawn without a connection"

# A theme switch while the area's update check walks its packs (from 20 s after a start, at least
# 10 s per style), when the app's download client loads every request of the map too. The new map's
# tiles are fresh in MapLibre's cache: asking the unreachable server for them again would fail them,
# as it failed a fresh style the map already drew, which then fell back to nothing (run 45865109025;
# the fixture's styles are expired now, kept from the cache as above). The new map always asks for
# the area's tiles: so no style and no tile the area's packs hold may fail to load meanwhile (scripts/ci/tile_failures.py;
# the source's TileJSON, served with max-age=0, is rightly asked again and fails). A tile outside the
# area fails without a server and does not count: the start's world view, which a slow emulator can
# still be drawing when the window opens. The screenshots wait 3 s, as a failed style blanks the map
# only after its cached copy drew.
open_at "$zurich"
since=$(adb shell date +"'%m-%d %H:%M:%S.000'" | tr -d '\r')
wait_for "You" 30 > /dev/null || fail "the map screen did not appear offline before the update check"
age=$((SECONDS - app_started))
((age <= 27)) || fail "the map screen took ${age}s to appear, so the theme switch would miss the update check's walk"
if ((age < 23)); then sleep $((23 - age)); fi
adb shell cmd uimode night yes
sleep 3
expect_water offline-dark-during-check "#1c4587"
adb shell cmd uimode night no
sleep 3
expect_water offline-light-during-check "#3c78d8"
age=$((SECONDS - app_started))
read_logcat -T "$since" > "$out/logcat-during-check.txt" 2> /dev/null || fail "could not read the log of the theme switches"
rc=0
failed=$(python3 -I "$here/tile_failures.py" "$out/logcat-during-check.txt" "$out/maplibre-updated.db") || rc=$?
((rc != 2)) || fail "could not check the failed loads against the area's tiles: $failed"
echo "theme switches 23-${age} s after the start; meanwhile ${failed%%$'\n'*}"
((rc == 0)) || fail "the map's cached tiles or style failed to load during the update check's walk without a server: ${failed:0:400}"
check_alive "theme switches during an update check"

# Without any server, search answers from the places in the area's tiles (by the bakery's word:
# the fixture's town labels are places too, and could fill the list for "fixture").
open_at "$zurich"
xy=$(wait_for "Search" 30) || fail "no search bar without a connection"
tap_to "$xy" "Search" "Back" 10 > /dev/null || fail "the search bar did not open (no Back)"
# The field takes the keyboard a moment after the tap; earlier keys are lost.
sleep 1
adb shell input text bakery
wait_for "Fixture Bakery" 30 > /dev/null || fail "search without a connection did not find the offline area's places"
# The town it lies in comes from the tiles' place labels (a Fixture Town label is in every tile).
wait_for "Fixture Town" 5 > /dev/null || fail "an offline result does not say which town it is in"
# The opening hours kept for the area say on the row whether it is open now (the fixture's are 24/7),
# after its kind, and its distance where the phone knows its place.
dump=$(dump_ui "offline-row") || exit 1
grep -qE 'text="Bakery( · [^"·]+)? · Open 24 hours"' "$dump" ||
    fail "an offline result does not say whether it is open from the hours kept for the area (offline-row.xml)"
wait_for "Search is offline: places from your offline maps" 5 > /dev/null ||
    fail "search does not say its results come from the offline maps"
screenshot offline-search
check_alive "search in the offline maps"
# Its page has no Pinakes card without a connection: the details kept for the area stand in.
xy=$(wait_for "Fixture Bakery" 5) || fail "no offline result to open"
# The Call button first: the row it was opened from also says "Open 24 hours". The list leaves the
# screen once a result is picked (MapScreen shows it only while typing or with the results), so the
# hours below are the page's.
tap_to "$xy" "Fixture Bakery" "Call" 20 > /dev/null ||
    fail "the offline place page has no Call button for the phone number kept for the area"
# The number itself is a row under Details, below the half-open sheet's edge: its handle raises it.
number=""
for _ in 1 2 3; do
    dump=$(dump_ui "offline-place-phone") || exit 1
    if centre_of "$dump" "+41 44 000 00 00" > /dev/null; then number=1; break; fi
    xy=$(wait_for "Drag handle" 3) || fail "no handle on the offline place's sheet"
    adb shell input tap $xy  # not tap_to: it raises the sheet a stop
    sleep 2
done
[ -n "$number" ] || fail "the offline place page does not show the phone number kept for the area (offline-place-phone.xml)"
# The page says them on its one line under the name, after what the place is ("Bakery · Open 24 hours").
hours=""
for _ in 1 2 3; do
    dump=$(dump_ui "offline-place-hours") || exit 1
    if grep -qE 'text="[^"]*Open 24 hours"' "$dump"; then hours=1; break; fi
    sleep 2
done
[ -n "$hours" ] || fail "the offline place page does not show the opening hours kept for the area"
screenshot offline-place-details
check_alive "offline place page with kept details"
open_at "$zurich"
open_offline_maps
wait_ready offline-final 20 || fail "the offline map is not Ready on the list"

# Offline mode on: the area still draws, from its style's kept copy, which the app answers itself
# (every map request is refused in Offline mode; the tiles come from MapLibre's offline database).
xy=$(wait_for "Offline mode" 15) || fail "no Offline mode switch on Offline maps"
adb shell input tap $xy  # not tap_to: a switch tapped twice would undo itself
sleep 1
dump=$(dump_ui offline-mode-on) || exit 1
[ "$(checked_of "$dump" "Offline mode")" = true ] || fail "Offline mode did not switch on"
open_at "$zurich"
wait_for "You" 30 > /dev/null || fail "the map screen did not appear in Offline mode"
if adb shell cmd uimode night | grep -q "yes"; then water="#1c4587"; else water="#3c78d8"; fi
expect_water offline-mode "$water"
check_alive "the area in Offline mode"

# Bitcoin in Offline mode: the area's kept details hold payment:lightning on the bakery, so turning
# Bitcoin on draws its amber dot from zoom 14 without a connection or BTC Map's list and tapping it shows Accepts Lightning.
# Rest inside the custom area's bounds (so Offline mode keeps its style) at a zoom from 14 that keeps the bakery in view.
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
open_at "47.3785,8.5405?z=14.8"
wait_for "You" 30 > /dev/null || fail "the map screen did not appear over the bakery in Offline mode"
wait_for "Directions" 15 > /dev/null || fail "the geo link did not open its place sheet"
back_until_gone "Directions" 15 || fail "Back did not close the geo place sheet"
rested=""
deadline=$((SECONDS + 20))
while ((SECONDS < deadline)); do
    view=$(adb shell "run-as $pkg cat no_backup/map-view.json 2>/dev/null" || true)
    adb exec-out run-as "$pkg" cat no_backup/maplibre.db > "$out/maplibre-diag.db" 2>/dev/null || true
    if python3 -I - "$out/maplibre-diag.db" "$view" <<'PY'
import json, math, sqlite3, sys
def tile_bounds(w, s, e, n, z=14):
    m = 2**z
    def tx(lon): return min(max(int(math.floor((lon + 180) / 360 * m)), 0), m - 1)
    def ty(lat):
        c = max(min(lat, 85.05112878), -85.05112878) * math.pi / 180
        return min(max(int(math.floor((1 - math.log(math.tan(c) + 1 / math.cos(c)) / math.pi) / 2 * m)), 0), m - 1)
    def pt(x, y):
        return x / m * 360 - 180, math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * y / m))))
    tw, tn = pt(tx(w), ty(n))
    te, ts = pt(tx(e) + 1, ty(s) + 1)
    return tw, ts, te, tn
try:
    v = json.loads(sys.argv[2])["view"]
    if not v or v["zoom"] < 14:
        sys.exit(1)
    db = sqlite3.connect(f"file:{sys.argv[1]}?mode=ro", uri=True)
    for (desc,) in db.execute("SELECT description FROM regions").fetchall():
        meta = json.loads(desc)
        tw, ts, te, tn = tile_bounds(meta["west"], meta["south"], meta["east"], meta["north"])
        if tw <= v["lon"] <= te and ts <= v["lat"] <= tn:
            sys.exit(0)
except Exception:
    pass
sys.exit(1)
PY
    then
        rested=1
        break
    fi
    sleep 1
done
if [ -z "$rested" ]; then
    offline_area_diag
    fail "the camera did not rest inside the offline area's zoom-14 tiles"
fi
expect_water offline-bitcoin-before "$water"
amber_spots() { python3 -I "$here/png_spots.py" "$out/$1.png" 0.03 0.11 0.97 0.78 '#c36b05,#d97706' 80; }
amber_spots offline-bitcoin-before > "$out/offline-bitcoin-before.txt" || fail "png_spots could not read offline-bitcoin-before.png"
before_btc=$(head -1 "$out/offline-bitcoin-before.txt")
bitcoin_switch() {
    local xy dump state
    xy=$(wait_for "Map layers" 15) || fail "no Map layers button for offline bitcoin"
    xy=$(tap_to "$xy" "Map layers" "Bitcoin" 10) || fail "the layers panel did not open or has no Bitcoin"
    adb shell input tap $xy  # not tap_to: a switch tapped twice would undo itself
    sleep 1
    dump=$(dump_ui "offline-bitcoin-$1") || exit 1
    state=$(checked_of "$dump" "Bitcoin") || true
    [ "$state" = "$1" ] || fail "the switch did not turn Bitcoin to $1 in Offline mode (it is ${state:-not found})"
    back_until_gone "Bitcoin" 15 || fail "Back did not close the layers panel"
}
bitcoin_switch true
for take in 1 2 3 4 5; do
    sleep 2
    screenshot offline-bitcoin
    found=$(amber_spots offline-bitcoin) || fail "png_spots could not read offline-bitcoin.png"
    badges=$(head -1 <<< "$found")
    echo "offline bitcoin badges, take $take: $badges (before the layer: $before_btc)"
    [ "$((badges - before_btc))" -ge 1 ] && break
done
[ "$((badges - before_btc))" -ge 1 ] || fail "no amber bitcoin badge in Offline mode from the kept area (offline-bitcoin.png)"
badge=$(python3 -I -c "
import sys
before = [tuple(map(int, l.split())) for l in open(sys.argv[1]).read().splitlines()[1:]]
spots = [tuple(map(int, l.split())) for l in sys.argv[2].splitlines()[1:]]
new = [s for s in spots if all(abs(s[0] - b[0]) > 20 or abs(s[1] - b[1]) > 20 for b in before)]
one = sorted(new, key=lambda s: s[2])[len(new) // 2]
print(one[0], one[1])" "$out/offline-bitcoin-before.txt" "$found") || fail "no offline bitcoin badge to tap"
adb shell input tap $badge  # not tap_to: a point of the map, with no label to find it by again
wait_for "Directions" 15 > /dev/null || fail "tapping an offline bitcoin badge opened no place page"
shown=""
for _ in 1 2 3; do
    dump=$(dump_ui "offline-bitcoin-card") || exit 1
    if grep -q 'text="Accepts Lightning"' "$dump"; then
        shown=1
        break
    fi
    xy=$(wait_for "Drag handle" 3) || fail "no handle on the offline bitcoin badge's place sheet"
    adb shell input tap $xy  # not tap_to: it raises the sheet a stop
    sleep 2
done
[ -n "$shown" ] || fail "tapping an offline bitcoin badge opened no place that accepts Lightning (offline-bitcoin-card.xml)"
screenshot offline-bitcoin-card
check_alive "offline bitcoin"
adb shell input keyevent KEYCODE_BACK
wait_for "Search offline" 10 > /dev/null || fail "back from the offline bitcoin place did not return to the map"
bitcoin_switch false

open_offline_maps
wait_ready offline-final 20 || fail "the offline map is not Ready on the list"

dump=$(dump_ui offline-delete) || exit 1
xy=$(python3 -I - "$dump" <<'PY'
import re, sys, xml.etree.ElementTree as ET
for node in ET.parse(sys.argv[1]).getroot().iter("node"):
    if (node.get("content-desc") or "") == "More for Fixture Town":
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
else:
    sys.exit(1)
PY
) || fail "no menu on the offline map's row"
adb shell input tap $xy  # not tap_to: a second tap would close the menu
xy=$(wait_for "Delete" 5) || fail "no Delete in the offline map's menu"
adb shell input tap $xy  # not tap_to: it asks to delete
wait_for "Delete this offline map?" 5 > /dev/null || fail "no confirmation to delete"
xy=$(wait_for "Delete" 5) || fail "no Delete button in the confirmation"
adb shell input tap $xy  # not tap_to: it deletes
wait_for "No regions on this phone yet." 20 > /dev/null || fail "the offline map was not deleted"
check_alive "offline map deleted"

# This also fails on a leaked activity of ours, counted by the theme switches above.
check_strict_mode "offline maps"
echo "an area downloads, updates to new tiles, draws and is searched without a connection in light and dark, its places show their kept details, and it deletes"
