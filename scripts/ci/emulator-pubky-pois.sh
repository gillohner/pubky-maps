#!/usr/bin/env bash
# Pubky places on the base map, on a running emulator, against the recorded Pinakes places of Zürich
# (scripts/ci/place_fixture_server.py through adb reverse) and the live map styles: the map opens at
# zoom 16 on the Conditorei Schober (node 270803095), which Pinakes holds and the base map has as a
# point of interest, so it is drawn highlighted (MapPubkyPois.kt), not as a small teal dot beside the
# map's own icon. On the light map (OpenFreeMap Liberty, which draws points of interest, so the
# highlight has to win against the map's own icon and label) it is the style's own café icon (read
# from its style and sprite, StyleIcons.kt) in a teal ring: checked by the ring's teal around the
# screen's centre and the cup's orange in it. On the dark map (OpenFreeMap Dark, which draws none:
# the schema's layer is used, and there is no icon of the style's) it is a teal badge with its
# kind's glyph: checked by the badge's teal at the centre. A tap at the badge opens the
# place's page (a dot or the map's own icon there would open it too: this checks that the badge
# leaves the page reachable). The name under the badge is checked for its teal and for the base
# map's labels in its way giving way (expect_name_wins), and every places
# request for Pinakes' referenced filter. Zoomed out to 13, where the tiles hold only stations, halts
# and ferry terminals as points of interest, Zürich Hauptbahnhof (node 1236383343, a recorded Pinakes
# place) is highlighted too: the style's own train icon in the teal ring, where it was a dot before.
# On the light map the base map's own points of interest of rank 20 and more (restaurants, cafés,
# shops) are drawn from zoom 16 (expect_dense); on the dark map, which draws none of its own, the map
# draws Liberty's (AddedBasePois), from the same zooms; on VersaTiles' styles (Shortbread) the map's
# own, opaque, from 16 too (expect_shortbread_dense). Screenshots at zoom 16, 14, 13 and 12 are kept
# for a look. In Lucerne at zoom 15, the Satellite hybrid overlay (SatelliteOverlay.kt) is checked on
# the dark and light maps (base fills hidden so imagery shows, no layer edit refused) and switched
# back to Default in the Layers panel so the base light fills restore.
# Usage: emulator-pubky-pois.sh <apk> <out dir>
set -euo pipefail

apk=$1
out=$2
pkg=to.pubky.maps
port=18493
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
mkdir -p "$out"
log="$out/requests.jsonl"
: > "$log"
# shellcheck source=scripts/ci/emulator-lib.sh
source "$here/emulator-lib.sh"

python3 -I "$here/place_fixture_server.py" "$port" "$root/shared/src/commonTest/fixtures/place" "$log" &
server=$!
trap 'kill $server 2> /dev/null || true; adb shell cmd uimode night no > /dev/null 2>&1 || true' EXIT
for _ in $(seq 1 20); do
    curl -fsS "http://127.0.0.1:$port/v1/search?q=x" > /dev/null 2>&1 && break
    sleep 0.5
done
: > "$log"

adb install -r "$apk" > /dev/null
adb reverse "tcp:$port" "tcp:$port"
cat > "$out/settings.json" <<JSON
{"schemaVersion": 1, "servers": {
  "pinakes": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "nexus": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}]}}
JSON
adb logcat -G 16M || true
adb logcat -c || true
adb logcat -b crash -c || true

# open_at NAME ZOOM [LAT LON]: starts the app afresh at the Conditorei Schober (or at LAT LON) at ZOOM
# (the view a start opens at, no_backup/map-view.json) and takes a screenshot NAME once the places
# are on the map.
open_at() {
    adb shell am force-stop "$pkg"
    adb push "${settings:-$out/settings.json}" /data/local/tmp/pubky-maps-settings.json > /dev/null
    adb shell chmod 644 /data/local/tmp/pubky-maps-settings.json
    adb shell run-as "$pkg" mkdir -p files/datastore no_backup
    adb shell run-as "$pkg" cp /data/local/tmp/pubky-maps-settings.json files/datastore/settings.json
    printf '{"view":{"lat":%s,"lon":%s,"zoom":%s}}' "${3:-47.3708689}" "${4:-8.5418241}" "$2" > "$out/map-view.json"
    adb push "$out/map-view.json" /data/local/tmp/pubky-maps-view.json > /dev/null
    adb shell chmod 644 /data/local/tmp/pubky-maps-view.json
    adb shell run-as "$pkg" cp /data/local/tmp/pubky-maps-view.json no_backup/map-view.json
    : > "$log"
    adb shell am start -W -n "$pkg/.android.MainActivity" > /dev/null 2>&1 || true
    wait_for "Show my location" 60 > /dev/null || fail "the map did not open ($1)"
    # The places layer asks after the camera rests (400 ms); the tiles and the highlight follow.
    for _ in $(seq 1 15); do
        grep -q '"/v1/search"' "$log" && break
        sleep 1
    done
    grep -q '"/v1/search"' "$log" || fail "the map did not ask Pinakes for its places ($1)"
    # Only places someone referenced on Pubky are Pubky places, not every point of interest of
    # Pinakes' OpenStreetMap catalogue.
    unfiltered=$(grep '"/v1/search"' "$log" | grep -vc '"referenced": "true"' || true)
    [ "$unfiltered" = 0 ] || fail "the map asked Pinakes $unfiltered times for places without referenced=true ($1)"
    sleep 8
    screenshot "$1"
    check_alive "$1"
}

# expect_badge NAME: the badge's teal (#00897B) covers the middle of the screen as a 24 dp badge
# does, not only as a 12 dp dot. The box is ~37 x 40 dp around the screen's centre, where the
# camera's centre is (the map fills the screen, no camera padding): a badge, less its white ring and
# glyph, is ~15-17 % of it at the Pixel 6's density, a dot ~7 %; the bar is 12 %.
expect_badge() {
    local stats share
    stats=$(python3 -I "$here/png_stats.py" "$out/$1.png" 0.455 0.478 0.545 0.522 '#00897b') ||
        fail "png_stats could not read $1.png"
    share=$(awk '{print $3}' <<< "$stats")
    echo "$1: teal share at the centre $share"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.12 else 1)" "$share" ||
        fail "the Conditorei Schober is not highlighted on the map ($1; share of the badge's teal at the centre: $share)"
}

# expect_ring NAME: the style's own café icon in the highlight's teal ring. The ring's teal (#00897B,
# a 2 dp ring of 24 dp) is ~9 % of the box of expect_badge, less its anti-aliased edges ~5 %; the bar
# is 3 % (the map's own icon has no teal); the cup's orange (#D97200, OpenFreeMap's cafe image) is in a ~10 x 10 dp box at the centre,
# where a dot or a badge would be teal; its bar is 8 %.
expect_ring() {
    local stats ring cup
    stats=$(python3 -I "$here/png_stats.py" "$out/$1.png" 0.455 0.478 0.545 0.522 '#00897b') ||
        fail "png_stats could not read $1.png"
    ring=$(awk '{print $3}' <<< "$stats")
    stats=$(python3 -I "$here/png_stats.py" "$out/$1.png" 0.488 0.4945 0.512 0.5055 '#d97200') ||
        fail "png_stats could not read $1.png"
    cup=$(awk '{print $3}' <<< "$stats")
    echo "$1: ring teal share $ring, cup orange share at the centre $cup"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.03 else 1)" "$ring" ||
        fail "the Conditorei Schober is not highlighted on the map ($1; share of the ring's teal: $ring)"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.08 else 1)" "$cup" ||
        fail "the Conditorei Schober's highlight does not show the map's own café icon ($1; share of its orange: $cup)"
}

# expect_station NAME: Zürich Hauptbahnhof at the screen's centre is highlighted with the style's own
# train icon (OpenFreeMap's railway image, blue #4898FF) in the teal ring. The ring's teal as in
# expect_ring tells the highlight apart: unhighlighted, the station is a dot or in a cluster with the
# place 34 dp away (the cluster's 85 % teal is ~36 off in red, outside png_stats' 12), and Liberty
# draws its own train icon there either way. The train's blue in the ~10 x 10 dp box at the centre
# (~33 % on the CI emulator; the map's water is a paler blue) checks the icon is the style's; its bar
# is 8 %.
expect_station() {
    local stats ring train
    stats=$(python3 -I "$here/png_stats.py" "$out/$1.png" 0.455 0.478 0.545 0.522 '#00897b') ||
        fail "png_stats could not read $1.png"
    ring=$(awk '{print $3}' <<< "$stats")
    stats=$(python3 -I "$here/png_stats.py" "$out/$1.png" 0.488 0.4945 0.512 0.5055 '#4898ff') ||
        fail "png_stats could not read $1.png"
    train=$(awk '{print $3}' <<< "$stats")
    echo "$1: ring teal share $ring, train blue share at the centre $train"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.03 else 1)" "$ring" ||
        fail "Zürich Hauptbahnhof is not highlighted when zoomed out ($1; share of the ring's teal: $ring)"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.08 else 1)" "$train" ||
        fail "Zürich Hauptbahnhof's highlight does not show the map's own train icon when zoomed out ($1; share of its blue: $train)"
}

# expect_name NAME SHADE: the name under the highlight is drawn in the name's teal SHADE (#00695C
# light, #4DB6AC dark), not in the map's own label colour. The CI emulator's renderer draws every map
# text with the green channel of its layer's icon colour, the base style's own too (Liberty's water
# names, #495E91, have no icon colour and come out #490091), while icons keep theirs; the highlight's
# icon colour is its teal (#00897B), so the row counts in the shade as a phone draws it or as this
# emulator does (green 0x89, or 0 for a layer without an icon colour). The box is the row of
# "Conditorei schober" under the highlight: the name is ~17 % of it on light and ~9 % on dark (thinner
# letters on the dark style's halo), any other colour ~0 %; the bar is 5 %.
expect_name() {
    local shade=$1 as_drawn as_drawn_bare share
    as_drawn="#${shade:1:2}89${shade:5:2}"
    as_drawn_bare="#${shade:1:2}00${shade:5:2}"
    share=$(python3 -I -c '
import subprocess, sys
here, png, *shades = sys.argv[1:]
print(sum(float(subprocess.check_output([sys.executable, "-I", f"{here}/png_stats.py", png, "0.36", "0.515", "0.64", "0.533", s], text=True).split()[2]) for s in shades))
' "$here" "$out/$2.png" "$shade" "$as_drawn" "$as_drawn_bare") || fail "png_stats could not read $2.png"
    echo "$2: name shade share under the badge $share"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.05 else 1)" "$share" ||
        fail "the Conditorei Schober's name is not drawn in the Pubky teal ($2; share of $shade, $as_drawn or $as_drawn_bare: $share)"
}

# expect_name_wins SHADE NAME: the name is drawn (expect_name) and the base map's labels in its way
# gave way: the highlight is placed before every label of the base map (MapPubkyPois.kt), so a road
# name ('Wühre' and 'Storchengasse' cross the row) or a point's name there is left out. Only label
# colours are counted, not the base map's icons. The CI emulator draws the base map's names with no
# green (the green channel of a layer with no icon colour, see expect_name): Liberty's come out
# ~#b00080 and #600060, OpenFreeMap Dark's ~#400040 to #900090; the highlight's name has its icon
# colour's green (#00895c, #4d89ac) and is not counted, nor are roads, buildings, water or icons.
# Counted in the name's row: a map whose labels gave way had 0 % (light and dark); one that drew
# 'Wühre', 'Storchengasse' or 'Café Wühre' over or instead of the name 1.3-4.5 %. The bar is 0.2 %.
# The same colours have to cover some of the whole map (0.1 %; the settled maps had 1-2.5 %): a renderer
# that draws the labels in their own colours would otherwise pass this check unseen.
expect_name_wins() {
    local shares row map
    expect_name "$1" "$2"
    shares=$(python3 -I -c '
import sys
sys.path.insert(0, sys.argv[1])
import png_stats
width, height, bpp, rows = png_stats.read_png(sys.argv[2])
def label(px):
    r, g, b = px
    return g <= 0x20 and r >= 0x30 and b >= 0x30
def share(left, top, right, bottom, step):
    hits = total = 0
    for y in range(int(top * height), int(bottom * height), step):
        row = rows[y]
        for x in range(int(left * width), int(right * width), step):
            total += 1
            hits += label(row[x * bpp : x * bpp + 3])
    return hits / total
# The name row, and the map between the search bar and the attribution.
print(f"{share(0.36, 0.515, 0.64, 0.533, 1):.4f} {share(0, 0.1, 1, 0.94, 2):.4f}")
' "$here" "$out/$2.png") || fail "png_stats could not read $2.png"
    read -r row map <<< "$shares"
    echo "$2: base map label share in the name's row $row, on the map $map"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.001 else 1)" "$map" ||
        fail "the base map's labels are not drawn in the colours this check counts ($2; their share of the map: $map)"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) <= 0.002 else 1)" "$row" ||
        fail "the base map's labels do not give way to the Conditorei Schober's name ($2; share of their colours in its row: $row)"
}

# expect_dense NAME: the base map's own points of interest are drawn from zoom 16 (PoiDensity.kt),
# not only the ranks Liberty draws there (1-19: stations, schools, a few shops). Liberty's food and
# drink icons are orange (#D97200) and its shop icons purple (#5D60BE); in the old town at 16 they
# covered 0.28 per mille of the map when only ranks 1-19 were drawn (the two highlighted cafés' cups),
# and the restaurants, cafés and shops of rank 20 and more bring them to 12.7 on the CI emulator. The
# dark map (the same sprite) had 0 when it drew no points of interest at all. MapLibre
# refusing the edited filter (it would keep Liberty's filter at the new minzoom: every parking and
# waste basket of rank 20 and more from 15) shows in logcat as a write the layer "kept its previous".
check_no_refused_pattern() {
    local name=$1 pattern=$2 out_file=$3 message=$4
    read_logcat > "$out/logcat-$name.txt" 2> /dev/null || fail "could not read logcat ($name)"
    if grep -E "$pattern" "$out/logcat-$name.txt" > "$out/$out_file"; then
        fail "${message}$(head -1 "$out/$out_file"))"
    fi
}

expect_dense() {
    local permille
    check_no_refused_pattern "$1" "Layer 'poi_r[0-9]+' .* kept its previous" "refused-poi-edits.txt" \
        "MapLibre refused an edit of the base map's points of interest ("
    permille=$(python3 -I -c '
import sys
sys.path.insert(0, sys.argv[1])
import png_stats
width, height, bpp, rows = png_stats.read_png(sys.argv[2])
want = [bytes.fromhex(c) for c in ("d97200", "5d60be")]
near = total = 0
# The map between the search bar and the attribution.
for y in range(int(0.1 * height), int(0.94 * height), 2):
    row = rows[y]
    for x in range(0, width, 2):
        px = row[x * bpp : x * bpp + 3]
        total += 1
        near += any(all(abs(a - b) <= 12 for a, b in zip(px, c)) for c in want)
print(f"{near * 1000 / total:.2f}")
' "$here" "$out/$1.png") || fail "png_stats could not read $1.png"
    echo "$1: food and shop icons, per mille of the map: $permille"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 3.0 else 1)" "$permille" ||
        fail "the base map draws few of its points of interest at zoom 16 ($1; food and shop icons: $permille per mille)"
}

# expect_shortbread_dense NAME GREY: on a VersaTiles style (Shortbread schema) the base map's own
# points of interest are drawn, opaque, from zoom 16 (shortbreadPoiEdits, PoiDensity.kt). VersaTiles
# tints its icons GREY (#666666 Colorful, #848484 Colorful Dark) and drew them invisible at 16
# (icon-opacity 0 at 16, 0.4 at 17). Counted: points of the map whose 3 x 3 pixels are all within
# 2 of GREY, as the inside of an 18 dp icon is (a bold name's strokes in GREY can count too; names
# are drawn from 16 as well). VersaTiles' transit icons, #66626A on light, are 4 off and not counted.
# The bar is 0.3 per mille of the map: the CI emulator counted ~0 at 16 when the icons were invisible.
expect_shortbread_dense() {
    local permille
    check_no_refused_pattern "$1" "Layer 'poi-[a-z_]+' .* kept its previous" "refused-shortbread-edits.txt" \
        "MapLibre refused an edit of the base map's points of interest ("
    permille=$(python3 -I -c '
import sys
sys.path.insert(0, sys.argv[1])
import png_stats
width, height, bpp, rows = png_stats.read_png(sys.argv[2])
grey = bytes.fromhex(sys.argv[3].lstrip("#"))
def near(x, y):
    px = rows[y][x * bpp : x * bpp + 3]
    return all(abs(a - b) <= 2 for a, b in zip(px, grey))
solid = total = 0
# The map between the search bar and the attribution.
for y in range(int(0.1 * height), int(0.94 * height), 2):
    for x in range(1, width - 1, 2):
        total += 1
        solid += all(near(x + dx, y + dy) for dy in (-1, 0, 1) for dx in (-1, 0, 1))
print(f"{solid * 1000 / total:.2f}")
' "$here" "$out/$1.png" "$2") || fail "png_stats could not read $1.png"
    echo "$1: VersaTiles point of interest icons, per mille of the map: $permille"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.3 else 1)" "$permille" ||
        fail "the VersaTiles map draws few of its points of interest at zoom 16 ($1; icons: $permille per mille)"
}

# again NAME CHECK [ARGS]: runs CHECK on screenshot NAME, taken again every 5 s (up to 30 s more)
# while it fails. The highlights are drawn once the map is idle (its tiles laid out), which can come
# well after the 8 s open_at waits: at 16 in the old town the CI emulator's software renderer takes
# some seconds more for the base map's ~400 points of interest per screen, and at 13 a start once
# stopped drawing with a tile or image still on its way (no "Fully drawn" yet, Zürich Hauptbahnhof
# not highlighted 13 s after the start). The first check of each screenshot open_at takes goes
# through again (emulator-lib-check.py holds it). A failed try's fail printed the
# app's last log lines into nothing: its mark goes, so a later fail prints them with a fresh log.
again() {
    local name=$1 try
    shift
    for try in 1 2 3 4 5 6; do
        ("$@") > /dev/null 2>&1 && break
        rm -f "$out/app-log.txt"
        sleep 5
        screenshot "$name"
        echo "$name: taken again ($try)"
    done
    "$@"
}

adb shell cmd uimode night no
open_at pois-z16-light 16
again pois-z16-light expect_ring pois-z16-light
# The name is placed after the icon, once the map has laid out its labels again around the highlight.
again pois-z16-light expect_name_wins '#00695c' pois-z16-light
expect_dense pois-z16-light
open_at pois-z14-light 14
open_at pois-z13-station 13 47.3781008 8.5393635
again pois-z13-station expect_station pois-z13-station
open_at pois-z12-light 12 47.3781008 8.5393635

adb shell cmd uimode night yes
open_at pois-z16-dark 16
# As on the light map, ~400 points of interest per screen now: the highlight waits for the map to be idle.
again pois-z16-dark expect_badge pois-z16-dark
again pois-z16-dark expect_name_wins '#4db6ac' pois-z16-dark
expect_dense pois-z16-dark
adb shell cmd uimode night no

# A tap on the highlight (the ring around the map's own icon) opens the place's page (the Pinakes place).
# The ring is not waited for: the tap can land after the place left the dots and before the map has
# laid out its ring (that takes some seconds at 16 in the old town, as again's retakes show), and then
# opens the place by its point (tapTarget, MapTap.kt), not the map's own icon of a neighbour beside it.
# It can also land on the place's dot, still drawn a moment after the place became a highlight: the dot
# then opens that highlight's place (placeOfDot, MapPlacesPins.kt), not the place that took its place in the list.
open_at pois-z16-tap 16
size=$(adb shell wm size | awk '/Physical/ {print $3}')
w=${size%x*}
h=${size#*x}
adb shell input tap $((w / 2)) $((h / 2))  # not tap_to: a point of the map, with no label to find it by again
wait_for "Conditorei schober" 20 > /dev/null || fail "a tap on the highlighted point of interest did not open its place"
screenshot pois-tapped
check_alive "tapped highlight"
adb shell input keyevent KEYCODE_BACK

# VersaTiles (the map styles' fallback, Shortbread schema) draws its own points of interest too, from
# zoom 16 as OpenFreeMap's styles now do. Its styles' addresses are the app's defaults (ServerDefaults.kt).
defaults="$root/shared/src/commonMain/kotlin/to/pubky/maps/config/ServerDefaults.kt"
versatiles_light=$(grep -o '"https://[^"]*versatiles[^"]*/colorful/style.json"' "$defaults" | head -1)
versatiles_dark=$(grep -o '"https://[^"]*versatiles[^"]*/colorful-dark/style.json"' "$defaults" | head -1)
[ -n "$versatiles_light" ] && [ -n "$versatiles_dark" ] || fail "no VersaTiles styles in $defaults"
settings="$out/settings-versatiles.json"
cat > "$settings" <<JSON
{"schemaVersion": 1, "servers": {
  "pinakes": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "nexus": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "map_style_light": [{"name": "VersaTiles Colorful", "url": $versatiles_light}],
  "map_style_dark": [{"name": "VersaTiles Colorful Dark", "url": $versatiles_dark}]}}
JSON
open_at pois-z16-versatiles-light 16
again pois-z16-versatiles-light expect_shortbread_dense pois-z16-versatiles-light '#666666'
adb shell cmd uimode night yes
open_at pois-z16-versatiles-dark 16
again pois-z16-versatiles-dark expect_shortbread_dense pois-z16-versatiles-dark '#848484'
adb shell cmd uimode night no
unset settings

# Open the app with a pushed settings JSON and map view, wait for the map, and screenshot it.
open_with_settings() {
    local name=$1
    local settings_file=$2
    local lat=${3:-47.0502}
    local lon=${4:-8.3093}
    local zoom=${5:-15.0}
    adb shell am force-stop "$pkg"
    adb push "$settings_file" /data/local/tmp/pubky-maps-settings.json > /dev/null
    adb shell chmod 644 /data/local/tmp/pubky-maps-settings.json
    adb shell run-as "$pkg" mkdir -p files/datastore no_backup
    adb shell run-as "$pkg" cp /data/local/tmp/pubky-maps-settings.json files/datastore/settings.json
    printf '{"view":{"lat":%s,"lon":%s,"zoom":%s}}' "$lat" "$lon" "$zoom" > "$out/map-view.json"
    adb push "$out/map-view.json" /data/local/tmp/pubky-maps-view.json > /dev/null
    adb shell chmod 644 /data/local/tmp/pubky-maps-view.json
    adb shell run-as "$pkg" cp /data/local/tmp/pubky-maps-view.json no_backup/map-view.json
    adb shell am start -W -n "$pkg/.android.MainActivity" > /dev/null 2>&1 || true
    wait_for "Show my location" 60 > /dev/null || fail "the map did not open ($name)"
    sleep 8
    screenshot "$name"
    check_alive "$name"
}

open_satellite() {
    local name=$1
    local lat=${2:-47.0502}
    local lon=${3:-8.3093}
    local zoom=${4:-15.0}
    open_with_settings "$name" "$out/settings-satellite.json" "$lat" "$lon" "$zoom"
}

check_no_refused_edits() {
    local name=$1
    check_no_refused_pattern "$name" "Layer '.*' .* kept its previous" "refused-$name.txt" \
        "MapLibre refused a layer edit ($name: "
}

# Returns "<magenta> <near_white_all> <near_white_label>" shares over the middle map band.
satellite_label_shares() {
    python3 -I -c '
import sys
sys.path.insert(0, sys.argv[1])
import png_stats
width, height, bpp, rows = png_stats.read_png(sys.argv[2])
mag = nw_all = nw_label = total = 0
for y in range(int(0.15 * height), int(0.88 * height), 2):
    row = rows[y]
    for x in range(0, width, 2):
        r, g, b = row[x * bpp : x * bpp + 3]
        total += 1
        if r > 150 and b > 150 and g < 80:
            mag += 1
        mn, mx = min(r, g, b), max(r, g, b)
        if mn >= 210 and mx - mn <= 15:
            nw_all += 1
            if mx <= 250:
                nw_label += 1
print(f"{mag / total:.5f} {nw_all / total:.5f} {nw_label / total:.5f}")
' "$here" "$out/$1.png"
}

# In OpenFreeMap Dark without Satellite, a dark map at zoom 16 has ~0.121 non-dark pixels (> 45);
# Satellite imagery + white labels bring ~0.650 in Lucerne once fills/buildings are hidden (bar 0.35).
# Unfixed labels draw magenta (~0.025) and leave near-white pixels at ~0.017 (fixed: ~0.042, mag ~0).
expect_satellite_dark() {
    local dark_lit shares mag nw_all _nw_label
    dark_lit=$(python3 -I -c '
import sys
sys.path.insert(0, sys.argv[1])
import png_stats
width, height, bpp, rows = png_stats.read_png(sys.argv[2])
lit = total = 0
for y in range(int(0.15 * height), int(0.88 * height), 2):
    row = rows[y]
    for x in range(0, width, 2):
        r, g, b = row[x * bpp : x * bpp + 3]
        total += 1
        lit += max(r, g, b) > 45
print(f"{lit / total:.3f}")
' "$here" "$out/$1.png") || fail "png_stats could not read $1.png"
    shares=$(satellite_label_shares "$1") || fail "png_stats could not read $1.png"
    read -r mag nw_all _nw_label <<< "$shares"
    echo "$1: lit pixel share $dark_lit, magenta share $mag, near-white share $nw_all"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.35 else 1)" "$dark_lit" ||
        fail "Satellite imagery is covered on Dark theme ($1; lit share: $dark_lit)"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) <= 0.001 else 1)" "$mag" ||
        fail "Satellite labels drew magenta on Dark theme ($1; magenta share: $mag)"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.028 else 1)" "$nw_all" ||
        fail "Satellite near-white labels missing on Dark theme ($1; near-white share: $nw_all)"
}

light_fill_share() {
    python3 -I -c '
import sys
sys.path.insert(0, sys.argv[1])
import png_stats
width, height, bpp, rows = png_stats.read_png(sys.argv[2])
bright = total = 0
for y in range(int(0.15 * height), int(0.88 * height), 2):
    row = rows[y]
    for x in range(0, width, 2):
        r, g, b = row[x * bpp : x * bpp + 3]
        total += 1
        bright += min(r, g, b) >= 180
print(f"{bright / total:.3f}")
' "$here" "$out/$1.png"
}

# In OpenFreeMap Liberty, base light fills (min >= 180) cover >= 30 % of Lucerne; Satellite
# hides all fills so only thin white road lines and labels remain bright (< 20 %).
# Unfixed labels draw magenta (~0.022) and leave 210..250 near-white pixels at ~0.005 (fixed: ~0.019, mag ~0).
expect_satellite_light() {
    local light_fill shares mag _nw_all nw_label
    light_fill=$(light_fill_share "$1") || fail "png_stats could not read $1.png"
    shares=$(satellite_label_shares "$1") || fail "png_stats could not read $1.png"
    read -r mag _nw_all nw_label <<< "$shares"
    echo "$1: light fill share $light_fill, magenta share $mag, near-white label share $nw_label"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) < 0.20 else 1)" "$light_fill" ||
        fail "Base light style fills still cover Satellite ($1; bright share: $light_fill)"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) <= 0.001 else 1)" "$mag" ||
        fail "Satellite labels drew magenta on Light theme ($1; magenta share: $mag)"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.010 else 1)" "$nw_label" ||
        fail "Satellite near-white labels missing on Light theme ($1; near-white label share: $nw_label)"
}

expect_restored_light() {
    local light_fill
    light_fill=$(light_fill_share "$1") || fail "png_stats could not read $1.png"
    echo "$1: light fill share $light_fill"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.30 else 1)" "$light_fill" ||
        fail "Base light style fills did not restore after switching Satellite off ($1; bright share: $light_fill)"
}

cat > "$out/settings-satellite.json" <<JSON
{"schemaVersion": 1, "mapType": "satellite", "servers": {
  "pinakes": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "nexus": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}]}}
JSON
adb shell cmd uimode night yes
open_satellite satellite-dark-lucerne
again satellite-dark-lucerne expect_satellite_dark satellite-dark-lucerne
check_no_refused_edits satellite-dark-lucerne

adb shell cmd uimode night no
open_satellite satellite-light-lucerne
again satellite-light-lucerne expect_satellite_light satellite-light-lucerne
check_no_refused_edits satellite-light-lucerne
dump=$(dump_ui sat-lucerne) || exit 1
if grep -q "No sharper imagery here" "$dump"; then
    fail "Lucerne (covered by swisstopo) showed 'No sharper imagery here'"
fi
grep -q "swisstopo" "$dump" || fail "Lucerne credits chip did not show swisstopo"
grep -q "Sentinel-2 by EOX" "$dump" || fail "Lucerne credits chip did not show Sentinel-2 by EOX"

# Border cities (and Berlin) use a slightly softer label-pixel bar (0.003) in case water/forest
# fills much of the frame, while enforcing < 0.20 bright fills (no white border holes) and <= 0.001 magenta.
expect_satellite_border() {
    local light_fill shares mag _nw_all nw_label
    light_fill=$(light_fill_share "$1") || fail "png_stats could not read $1.png"
    shares=$(satellite_label_shares "$1") || fail "png_stats could not read $1.png"
    read -r mag _nw_all nw_label <<< "$shares"
    echo "$1: light fill share $light_fill, magenta share $mag, near-white label share $nw_label"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) < 0.20 else 1)" "$light_fill" ||
        fail "Base light style fills or white border holes cover Satellite ($1; bright share: $light_fill)"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) <= 0.001 else 1)" "$mag" ||
        fail "Satellite labels drew magenta on Light theme ($1; magenta share: $mag)"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.003 else 1)" "$nw_label" ||
        fail "Satellite near-white labels missing on Light theme ($1; near-white label share: $nw_label)"
}

# Berlin at zoom 15 draws Geoportal Berlin over Sentinel-2: no 'No sharper imagery here' note.
open_satellite satellite-berlin-z15 52.5200 13.4050 15.0
again satellite-berlin-z15 expect_satellite_border satellite-berlin-z15
check_no_refused_edits satellite-berlin-z15
dump=$(dump_ui sat-berlin) || exit 1
if grep -q "No sharper imagery here" "$dump"; then
    fail "Berlin (covered by Geoportal Berlin) showed 'No sharper imagery here'"
fi
grep -q "Berlin" "$dump" || fail "Berlin credits chip did not show © Berlin"
grep -q "Sentinel-2 by EOX" "$dump" || fail "Berlin credits chip did not show Sentinel-2 by EOX"

# Nairobi at zoom 15 has only Sentinel-2: verify the note shows without covering the map.
open_satellite satellite-nairobi-z15 -1.2921 36.8219 15.0
wait_for "No sharper imagery here" 10 > /dev/null || fail "Sentinel-2-only Nairobi z15 did not show 'No sharper imagery here'"
dump=$(dump_ui sat-nairobi) || exit 1
grep -q "Sentinel-2 by EOX" "$dump" || fail "Nairobi credits chip did not show Sentinel-2 by EOX"
check_no_refused_edits satellite-nairobi-z15

# On Basel z16, the Rhine open-water band just below the search bar (x 0.185..0.611, y 0.1075..0.129)
# has 0 % bright (>= 200) pixels once IGN's 2 px JPEG border fringe is stripped (vs 2.5 % unfixed).
expect_basel_no_white_fringe() {
    local fringe
    fringe=$(python3 -I -c '
import sys
sys.path.insert(0, sys.argv[1])
import png_stats
width, height, bpp, rows = png_stats.read_png(sys.argv[2])
bright = total = 0
for y in range(int(0.1075 * height), int(0.129 * height)):
    row = rows[y]
    for x in range(int(0.185 * width), int(0.611 * width)):
        r, g, b = row[x * bpp : x * bpp + 3]
        total += 1
        bright += min(r, g, b) >= 200
print(f"{bright / total:.4f}")
' "$here" "$out/$1.png") || fail "png_stats could not read $1.png"
    echo "$1: Basel Rhine white-fringe share $fringe"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) <= 0.002 else 1)" "$fringe" ||
        fail "White JPEG fringe remains on Basel border ($1; bright share over Rhine: $fringe)"
}

# Border cities at z16: Mulhouse (IGN France above swisstopo), Bregenz (basemap.at above swisstopo),
# and Basel (IGN blank/partial border tiles transparent so swisstopo draws underneath without white holes).
for border in "satellite-mulhouse-z16 47.7508 7.3359" "satellite-bregenz-z16 47.5031 9.7471" "satellite-basel-z16 47.5596 7.5886"; do
    read -r bname blat blon <<< "$border"
    open_satellite "$bname" "$blat" "$blon" 16.0
    again "$bname" expect_satellite_border "$bname"
    if [ "$bname" = "satellite-basel-z16" ]; then
        again "$bname" expect_basel_no_white_fringe "$bname"
    fi
    check_no_refused_edits "$bname"
    dump=$(dump_ui "$bname") || exit 1
    if grep -q "No sharper imagery here" "$dump"; then
        fail "$bname showed 'No sharper imagery here' despite national coverage"
    fi
done

open_satellite satellite-light-lucerne

xy=$(wait_for "Map layers" 10) || fail "no Map layers button on Satellite"
xy=$(tap_to "$xy" "Map layers" "Default" 10) || fail "the layers panel did not open on Satellite"
dump=$(dump_ui sat-panel) || exit 1
[ "$(checked_of "$dump" "Satellite")" = true ] || fail "Satellite is not checked in the layers panel"
if grep -q "Can't reach" "$dump"; then fail "Satellite is unreachable in the layers panel"; fi
adb shell input tap $xy  # not tap_to: a radio map-type choice
restored=false
for _ in $(seq 1 5); do
    dump=$(dump_ui sat-default) || exit 1
    if [ "$(checked_of "$dump" "Default")" = true ] && [ "$(checked_of "$dump" "Satellite")" = false ]; then
        restored=true
        break
    fi
    sleep 1
done
$restored || fail "Default did not become checked after switching Satellite off"
adb shell input keyevent KEYCODE_BACK
wait_for "Show my location" 10 > /dev/null || fail "Back did not close the layers panel after switching to Default"
screenshot satellite-restored-light
again satellite-restored-light expect_restored_light satellite-restored-light
check_alive "satellite restored to default"
check_no_refused_edits satellite-restore

# Verify each remaining raster/terrain layer (Terrain -> Mapterhorn, Transit -> OpenRailwayMap,
# Cycling/Hiking -> Waymarked Trails) draws without errors and capture screenshots.
cat > "$out/settings-terrain.json" <<JSON
{"schemaVersion": 1, "mapType": "terrain", "servers": {
  "pinakes": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "nexus": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}]}}
JSON
open_with_settings terrain-light-lucerne "$out/settings-terrain.json" 47.0502 8.3093 15.0
check_no_refused_edits terrain-light-lucerne
dump=$(dump_ui terrain-lucerne) || exit 1
grep -q "Mapterhorn" "$dump" || fail "Lucerne Terrain credits chip did not show Mapterhorn"

# Mapterhorn serves zoom 12 worldwide and deeper zooms only in some countries (404 past z12 in
# most of the world, e.g. Kathmandu, Nairobi, Lima). Verify on a slope north of Kathmandu
# (Shivapuri, 27.8000, 85.3850) at zoom 15 that z12 exists (200) and z13 is absent (404), yet
# Terrain still draws visible hills over Default by overzooming the z12 parent tile.
expect_terrain_hills() {
    local stats diff_share default_colours
    stats=$(python3 -I -c '
import sys
sys.path.insert(0, sys.argv[1])
import png_stats
w1, h1, bpp1, r1 = png_stats.read_png(sys.argv[2])
w2, h2, bpp2, r2 = png_stats.read_png(sys.argv[3])
assert (w1, h1) == (w2, h2), f"size mismatch: {(w1, h1)} vs {(w2, h2)}"
diff = total = 0
colours = set()
for y in range(int(0.15 * h1), int(0.86 * h1), 2):
    row1, row2 = r1[y], r2[y]
    for x in range(int(0.05 * w1), int(0.82 * w1), 2):
        p1 = row1[x * bpp1 : x * bpp1 + 3]
        p2 = row2[x * bpp2 : x * bpp2 + 3]
        colours.add(p2)
        total += 1
        if max(abs(a - b) for a, b in zip(p1, p2)) >= 12:
            diff += 1
print(f"{diff / total:.4f} {len(colours)}")
' "$here" "$out/$1.png" "$out/$2.png") || fail "png_stats could not compare $1.png and $2.png"
    read -r diff_share default_colours <<< "$stats"
    echo "$1 vs $2: map diff share (>=12 RGB) $diff_share, default distinct colours $default_colours"
    python3 -I -c "import sys; sys.exit(0 if int(sys.argv[1]) >= 5 else 1)" "$default_colours" ||
        fail "Default map did not draw over Kathmandu ($2; distinct colours: $default_colours)"
    python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) >= 0.08 else 1)" "$diff_share" ||
        fail "Terrain hills missing over Kathmandu at z15 ($1 vs $2; diff share: $diff_share)"
}

expect_default_drawn() {
    local stats distinct
    stats=$(python3 -I "$here/png_stats.py" "$out/$1.png" 0.05 0.15 0.82 0.86) ||
        fail "png_stats could not read $1.png"
    distinct=$(awk '{print $1}' <<< "$stats")
    echo "$1: distinct map colours $distinct"
    python3 -I -c "import sys; sys.exit(0 if int(sys.argv[1]) >= 5 else 1)" "$distinct" ||
        fail "Default map did not draw over Kathmandu ($1; distinct colours: $distinct)"
}

ktm_z12=$(curl -s -o /dev/null -w '%{http_code}' --max-time 15 -I "https://tiles.mapterhorn.com/12/3019/1718.webp" || true)
ktm_z13=$(curl -s -o /dev/null -w '%{http_code}' --max-time 15 -I "https://tiles.mapterhorn.com/13/6038/3437.webp" || true)
echo "Kathmandu Mapterhorn probe: z12=$ktm_z12 z13=$ktm_z13"
[ "$ktm_z12" = 200 ] || fail "Mapterhorn z12 tile missing near Kathmandu (HTTP $ktm_z12)"
[ "$ktm_z13" = 404 ] || fail "Mapterhorn z13 tile expected 404 near Kathmandu for parent-overzoom check (HTTP $ktm_z13)"

cat > "$out/settings-default.json" <<JSON
{"schemaVersion": 1, "mapType": "default", "servers": {
  "pinakes": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "nexus": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}]}}
JSON
open_with_settings default-light-kathmandu "$out/settings-default.json" 27.8000 85.3850 15.0
again default-light-kathmandu expect_default_drawn default-light-kathmandu
open_with_settings terrain-light-kathmandu "$out/settings-terrain.json" 27.8000 85.3850 15.0
again terrain-light-kathmandu expect_terrain_hills terrain-light-kathmandu default-light-kathmandu
check_no_refused_edits terrain-light-kathmandu
dump=$(dump_ui terrain-kathmandu) || exit 1
grep -q "Mapterhorn" "$dump" || fail "Kathmandu Terrain credits chip did not show Mapterhorn"

for layer_spec in \
    "light|transit|transit-light-zurich|Transit|47.3779|8.5402|15.0" \
    "dark|transit|transit-dark-zurich|Transit|47.3779|8.5402|15.0" \
    "dark|cycling|cycling-dark-lucerne|Cycling|47.0502|8.3093|14.0" \
    "dark|hiking|hiking-dark-lucerne|Hiking|47.0502|8.3093|14.0" \
    "dark|street_photos|street-view-dark-paris|Street view|48.8566|2.3522|15.0"; do
    IFS='|' read -r theme key shot label lat lon zoom <<< "$layer_spec"
    if [ "$theme" = "dark" ]; then
        adb shell cmd uimode night yes
    else
        adb shell cmd uimode night no
    fi
    if [ "$key" = "street_photos" ]; then
        detail_json='"streetPhotosLayer": true'
    else
        detail_json="\"mapDetails\": {\"$key\": true}"
    fi
    cat > "$out/settings-$shot.json" <<JSON
{"schemaVersion": 1, $detail_json, "servers": {
  "pinakes": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}],
  "nexus": [{"name": "Fixtures", "url": "http://127.0.0.1:$port"}]}}
JSON
    open_with_settings "$shot" "$out/settings-$shot.json" "$lat" "$lon" "$zoom"
    check_no_refused_edits "$shot"
    xy=$(wait_for "Map layers" 10) || fail "no Map layers button on $label ($theme)"
    xy=$(tap_to "$xy" "Map layers" "$label" 10) || fail "the layers panel did not open on $label ($theme)"
    dump=$(dump_ui "$shot-panel") || exit 1
    [ "$(checked_of "$dump" "$label")" = true ] || fail "$label is not checked in the layers panel ($theme)"
    if grep -q "Can't reach" "$dump"; then
        if [ "$key" = "street_photos" ]; then
            echo "::warning::no Panoramax server answered; $shot still recorded"
        else
            fail "$label is unreachable in the layers panel ($theme)"
        fi
    fi
done
adb shell cmd uimode night no

check_strict_mode "Pubky points of interest"
echo "Pubky points of interest test passed"
