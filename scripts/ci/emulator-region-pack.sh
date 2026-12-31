#!/usr/bin/env bash
# A region pack on a running emulator, without a network: scripts/ci/region_pack.py cuts a pack of
# Liechtenstein from VersaTiles' planet file (the OpenStreetMap tiles to zoom 14 and the land cover
# to zoom 10, as PMTiles with gzip tiles) and makes a folder with it, the VersaTiles Colorful style,
# its fonts and its sprite. The folder goes into the debug app's files (RegionPackProbe.kt), the
# phone into flight mode, MapLibre's cache is deleted, and the map is opened on Vaduz at zoom 8, 12,
# 14, 17 and 20, twice:
#
# - provider: the style, fonts, sprite and tiles are answered by the app from the folder, the tiles
#   through its own PMTiles reader (the app logs each tile it reads from the pack);
# - native: MapLibre reads the pack itself as a pmtiles://file:// source, and the fonts and sprite
#   as file:// addresses (the app logs no tile).
#
# Each view must draw (many colours, no single one over nearly all of the map), from tiles of zoom
# 14 at most (beyond 14 the map draws the zoom 14 tiles larger), with no "could not load" notice;
# both ways must draw the same map. The screenshots are <out dir>/<variant>-z<zoom>.png.
# Usage: emulator-region-pack.sh <apk> <out dir>
set -euo pipefail

apk=$1
out=$2
pkg=to.pubky.maps
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$out"
# shellcheck source=scripts/ci/emulator-lib.sh
source "$here/emulator-lib.sh"

python3 -I "$here/region_pack.py" "$out/work" "$out" liechtenstein
read -r lat lon lat8 lon8 < <(python3 -I -c "
import json, sys
r = json.load(open(sys.argv[1]))
print(r['place']['lat'], r['place']['lon'], r['zoom8_centre']['lat'], r['zoom8_centre']['lon'])" "$out/region-probe.json")

trap 'adb shell cmd connectivity airplane-mode disable > /dev/null 2>&1 || true' EXIT

adb install -r "$apk" > /dev/null
adb shell am force-stop "$pkg"
adb logcat -G 16M || true
tar -C "$out" -cf "$out/region-probe.tar" region-probe
adb push "$out/region-probe.tar" /data/local/tmp/region-probe.tar > /dev/null
adb shell chmod 644 /data/local/tmp/region-probe.tar
adb shell run-as "$pkg" mkdir -p files/datastore
adb shell run-as "$pkg" rm -rf files/region-probe
adb shell run-as "$pkg" tar -C files -xf /data/local/tmp/region-probe.tar
adb shell rm -f /data/local/tmp/region-probe.tar
adb shell run-as "$pkg" ls files/region-probe/style/provider.json > /dev/null || fail "the pack's folder did not reach the app's files"

# No network from here on: every tile, font and icon on screen comes from the folder.
adb shell cmd connectivity airplane-mode enable
offline=false
for _ in $(seq 1 15); do
    adb shell dumpsys connectivity > "$out/connectivity.txt" 2> /dev/null || true
    if grep -q "Active default network: none" "$out/connectivity.txt"; then
        offline=true
        break
    fi
    sleep 1
done
$offline || fail "the phone still has a network in flight mode; see connectivity.txt"

# Starts the app with the map style $1 (provider or native) at $2,$3, zoom $4, from an empty map cache.
open_view() {
    # The credits of the pack's tiles, which the map shows for the style in use.
    local credits='[{"label": "VersaTiles", "url": "https://versatiles.org"},
      {"label": "© OpenStreetMap contributors", "url": "https://www.openstreetmap.org/copyright"},
      {"label": "© ESA WorldCover 2021", "url": "https://esa-worldcover.org/en/data-access"}]'
    cat > "$out/settings.json" <<JSON
{"schemaVersion": 1, "servers": {
  "map_style_light": [{"name": "Region pack ($1)", "url": "https://region-probe.invalid/style/$1.json", "attribution": $credits}],
  "map_style_dark": [{"name": "Region pack ($1)", "url": "https://region-probe.invalid/style/$1.json", "attribution": $credits}]}}
JSON
    printf '{"version":1,"view":{"lat":%s,"lon":%s,"zoom":%s}}' "$2" "$3" "$4" > "$out/map-view.json"
    adb shell am force-stop "$pkg"
    adb push "$out/settings.json" /data/local/tmp/pubky-maps-settings.json > /dev/null
    adb push "$out/map-view.json" /data/local/tmp/pubky-maps-view.json > /dev/null
    adb shell chmod 644 /data/local/tmp/pubky-maps-settings.json /data/local/tmp/pubky-maps-view.json
    adb shell run-as "$pkg" cp /data/local/tmp/pubky-maps-settings.json files/datastore/settings.json
    adb shell run-as "$pkg" mkdir -p no_backup
    adb shell run-as "$pkg" cp /data/local/tmp/pubky-maps-view.json no_backup/map-view.json
    adb shell run-as "$pkg" rm -f no_backup/maplibre.db no_backup/maplibre.db-journal no_backup/maplibre.db-wal no_backup/maplibre.db-shm
    # pack_tiles and check_strict_mode read the log since this start: a clear that left the view
    # before's tile lines would let zoom 20 pass on zoom 17's zoom 14 tiles.
    clear_logcat "PubkyMapsRegionProbe: tile " -s PubkyMapsRegionProbe:I || fail "logcat could not be cleared of the view before's tiles ($1, zoom $4)"
    adb logcat -b crash -c || true
    local started
    started=$(adb shell am start -W -n "$pkg/.android.MainActivity" 2>&1) || true
    if grep -q "Error" <<< "$started"; then fail "the app did not start: $started"; fi
    wait_for "Show my location" 60 > /dev/null || fail "the map screen did not appear ($1, zoom $4)"
}

# Waits until the map of view $1 has drawn: at least $2 colours in the middle of the screen and no
# single colour over $3 of it, twice in a row with the same picture (the labels have faded in).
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
    fail "the map from the pack did not draw ($1): $colours colours, most common $dominant"
}

# The tiles the app's own reader gave the map since the start, as "<pack>/<z>/<x>/<y>: <bytes>" lines.
pack_tiles() {
    : > "$out/$1-tiles.txt"
    read_logcat -s PubkyMapsRegionProbe:I > "$out/$1-logcat.txt" 2> /dev/null || fail "could not read logcat ($1)"
    sed -n 's/.*PubkyMapsRegionProbe: tile //p' "$out/$1-logcat.txt" > "$out/$1-tiles.txt" || true
}

for variant in provider native; do
    for zoom in 8 12 14 17 20; do
        view="$variant-z$zoom"
        if [ "$zoom" = 8 ]; then open_view "$variant" "$lat8" "$lon8" "$zoom"; else open_view "$variant" "$lat" "$lon" "$zoom"; fi
        # Close up a street and two houses fill the screen: fewer colours than a whole town.
        if ((zoom >= 17)); then expect_drawn "$view" 12 0.97; else expect_drawn "$view" 40 0.9; fi
        dump=$(dump_ui "$view") || exit 1
        if grep -q "The map could not load" "$dump"; then fail "the style of the pack failed to load ($view)"; fi
        check_alive "$view"
        # Each start clears the log, so each view is checked on its own.
        check_strict_mode "$view"
        pack_tiles "$view"
        if [ "$variant" = provider ]; then
            # The OpenStreetMap tiles of the view's zoom, 14 at most; a zoom above 14 would be a tile no pack has.
            want=$((zoom > 14 ? 14 : zoom))
            grep -Eq "^liechtenstein-osm-vector/$want/[0-9]+/[0-9]+: [0-9]+$" "$out/$view-tiles.txt" ||
                fail "the app read no zoom $want tile of the pack for $view; see $view-tiles.txt"
            if grep -Eq "^[a-z-]+/(1[5-9]|2[0-9])/" "$out/$view-tiles.txt"; then
                fail "the map asked the pack for a tile above zoom 14 ($view); see $view-tiles.txt"
            fi
            echo "$view: $(grep -Ec ': [0-9]+$' "$out/$view-tiles.txt") tiles read from the pack by the app"
        elif [ -s "$out/$view-tiles.txt" ]; then
            fail "the native style's tiles went through the app's reader ($view); see $view-tiles.txt"
        fi
    done
done

# Both ways draw the same map: the share of the map's pixels that are the same in the two screenshots.
for zoom in 8 12 14 17 20; do
    same=$(python3 -I "$here/png_same.py" "$out/provider-z$zoom.png" "$out/native-z$zoom.png" 0.05 0.2 0.95 0.8)
    echo "zoom $zoom: provider and native agree on $same of the map"
    python3 -I -c "import sys; sys.exit(float(sys.argv[1]) < 0.9)" "$same" ||
        fail "the app's reader and MapLibre's draw different maps at zoom $zoom ($same the same)"
done
echo "region pack: drawn without a network at zoom 8, 12, 14, 17 and 20, by the app's reader and by MapLibre's"
