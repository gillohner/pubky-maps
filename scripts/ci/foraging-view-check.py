#!/usr/bin/env python3
"""Checks that emulator-search.sh's Foraging point keeps two recorded forests and the forecast cell's
badge inside the screenshot region it counts badges in, wherever the map leaves the point.

The script opens the point with a typed geo: link, which opens its Coordinates card. The map waits up
to 600 ms for the room the card leaves above it (OPEN_ROOM_WAIT_MS) and puts the point in its middle,
or in the whole map's middle when the room has not settled by then; Back closes the card without
moving the map back. Measured: y 1160 in run 52505525249 (the forest badge at 700, 820) and y 605 in
run 52063549600, both after the Sydney path's 60 px drag (Northern winter); without the drag the
point stays up to 60 px lower. From 47.35, 8.55 at y 605 the one recorded forest in view lay at the
top of the region beside a road shield, and MapLibre drew no badge for it (badges yield to labels):
"no foraging forest type badge" with the forest cell asked and every label drawn. Two forests in
view give the badge check two chances. A Pixel 6 (1080x2400 px, 2.625 px per dp) at zoom 14 (512 px
tiles); badges are 20 dp wide.

The check projects the fixture's forests (shared/src/commonTest/fixtures/overpass/forest-zurich-cell.tsv)
and the 0.1° forecast cell's centre around the point for each place it can stay, and fails when fewer
than two forest badges, or not the cell badge, fall inside the png_spots region of
`forest_spots`/`foraging_spots`. It also fails when the fixture server's forest cell
(`FORAGING_FOREST_CELL`) does not hold the point or is not the script's `forest_cell` (the cell its
shots wait for), when a Foraging geo: link does not use the point, and, as its own test, when the
point the script used before (47.35, 8.55) would pass at y 605 or the projection misses the forest
badge measured in run 52505525249 by more than 15 px.
CI: android.yml, build job.

Usage: foraging-view-check.py
"""
import math
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/ci/emulator-search.sh"
SERVER = ROOT / "scripts/ci/search_fixture_server.py"
FORESTS = ROOT / "shared/src/commonTest/fixtures/overpass/forest-zurich-cell.tsv"

WIDTH, HEIGHT, DENSITY, ZOOM, TILE = 1080, 2400, 2.625, 14, 512
BADGE_HALF = 10 * DENSITY
SEARCH_BAR_BOTTOM = 252
# Where the point stayed (badge centre y), measured, and up to 60 px lower without the Sydney path's drag.
LANDINGS = (605, 1160, 665, 1220)
MIN_FORESTS = 2
OLD_POINT = (47.35, 8.55)
MEASURED_FOREST = (700, 820)  # run 52505525249, point at y 1160


def world_px(lat, lon):
    scale = TILE * 2**ZOOM * DENSITY
    x = (lon + 180) / 360 * scale
    s = math.sin(math.radians(lat))
    y = (0.5 - math.log((1 + s) / (1 - s)) / (4 * math.pi)) * scale
    return x, y


def on_screen(point, landing_y, lat, lon):
    px, py = world_px(*point)
    x, y = world_px(lat, lon)
    return WIDTH / 2 + (x - px), landing_y + (y - py)


def inside(region, xy):
    left, top, right, bottom = region
    x, y = xy
    return (
        left * WIDTH + BADGE_HALF <= x <= right * WIDTH - BADGE_HALF
        and max(top * HEIGHT, SEARCH_BAR_BOTTOM) + BADGE_HALF <= y <= bottom * HEIGHT - BADGE_HALF
    )


def cell_centre(point):
    return (math.floor(point[0] * 10) + 0.5) / 10, (math.floor(point[1] * 10) + 0.5) / 10


def read_forests(text):
    forests = []
    for line in text.splitlines():
        cells = line.split("\t")
        if cells[0] in ("way", "relation") and len(cells) == 6:
            forests.append((float(cells[2]), float(cells[3])))
    return forests


def region_of(script, function):
    m = re.search(rf"^{function}\(\) \{{\n\s*python3 -I \"\$here/png_spots.py\" \"\$out/\$1.png\" ([\d. ]+?) \\$", script, re.M)
    if not m:
        raise ValueError(f"no png_spots region in {function}()")
    return tuple(float(v) for v in m.group(1).split())


def problems(point, forests, forest_region, cell_region, landings=LANDINGS):
    """What would go wrong with [point]: one line per landing where a badge leaves its region."""
    found = []
    for landing in landings:
        shown = sum(inside(forest_region, on_screen(point, landing, *f)) for f in forests)
        if shown < MIN_FORESTS:
            found.append(f"point {point} at y {landing}: {shown} recorded forest badges inside the counted region, want {MIN_FORESTS}")
        cell = on_screen(point, landing, *cell_centre(point))
        if not inside(cell_region, cell):
            found.append(f"point {point} at y {landing}: the forecast cell's badge at {cell[0]:.0f}, {cell[1]:.0f} is outside it")
    return found


def main():
    failures = []
    script = SCRIPT.read_text(encoding="utf-8")
    server = SERVER.read_text(encoding="utf-8")
    forests = read_forests(FORESTS.read_text(encoding="utf-8"))
    if not forests:
        print(f"FAIL: no forests in {FORESTS}")
        return 1
    m = re.search(r'^foraging_geo="(-?[\d.]+),(-?[\d.]+)"$', script, re.M)
    if not m:
        print('FAIL: emulator-search.sh sets no foraging_geo="<lat>,<lon>"')
        return 1
    point = (float(m.group(1)), float(m.group(2)))
    forest_region = region_of(script, "forest_spots")
    cell_region = region_of(script, "foraging_spots")

    if "# Foraging:" not in script or "# Trail conditions" not in script:
        print("FAIL: emulator-search.sh has no '# Foraging:' ... '# Trail conditions' section")
        return 1
    section = script[script.index("# Foraging:") : script.index("# Trail conditions")]
    links = re.findall(r"geo:(-?[\d.]+,-?[\d.]+)\?z=14", section)
    if links != ["-33.86,151.21"]:
        failures.append(f"the Foraging section types a geo: link other than Sydney's and the point: {links}")
    if section.count("'geo:$foraging_geo?z=14'") != 2:
        failures.append("the Foraging section does not open the point twice (first visit, back from Sydney)")

    cell = re.search(r'^FORAGING_FOREST_CELL = "\[bbox:([-\d.]+),([-\d.]+),([-\d.]+),([-\d.]+)\]"$', server, re.M)
    if not cell:
        failures.append("search_fixture_server.py has no FORAGING_FOREST_CELL bbox")
    else:
        south, west, north, east = map(float, cell.groups())
        if not (south <= point[0] < north and west <= point[1] < east):
            failures.append(f"the point {point} is outside the fixture's forest cell {cell.groups()}")
        if f'forest_cell="{",".join(cell.groups())}"' not in script:
            failures.append(f"emulator-search.sh's forest_cell is not the fixture's forest cell {cell.groups()}")
        if cell_centre(point) != (47.35, 8.55):
            failures.append(f"the point {point} is outside forecast cell (473, 85) that the sheet's texts are for")

    failures += problems(point, forests, forest_region, cell_region)

    if not problems(OLD_POINT, forests, forest_region, cell_region, landings=(605,)):
        failures.append("self-test: the old point 47.35, 8.55 passes at y 605, where run 52063549600 failed")
    nearest = min((on_screen(OLD_POINT, 1160, *f) for f in forests), key=lambda xy: math.dist(xy, MEASURED_FOREST))
    if math.dist(nearest, MEASURED_FOREST) > 15:
        failures.append(f"self-test: projected forest badge {nearest[0]:.0f}, {nearest[1]:.0f}, measured {MEASURED_FOREST}")

    for f in failures:
        print(f"FAIL: {f}")
    if failures:
        return 1
    print(f"ok (point {point[0]}, {point[1]}; {len(forests)} forests; landings {', '.join(map(str, LANDINGS))})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
