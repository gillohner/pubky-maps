# Passenger transit map

Status: Built on 2026-12-28 for Transit (slice 1 `<region>.transit.pmtiles` pipeline merged in `pubky-maps-regions`; slice 2 app PMTiles Transit layer and slice 3 Overpass `z14+` fallback built in [Map](../features/map.md#layers) and [Offline maps](../features/offline.md)); slice 4 Cycling/Hiking vectors not built yet.

Today the **Transit** layer draws [OpenRailwayMap](https://www.openrailwaymap.org)'s raster tiles
(`512 px` PNGs clamped to `256 dp`, zooms `0–19`). Because OpenRailwayMap is a railway
infrastructure map, it draws track numbers, sidings, signals and speeds baked into raster images
that rotate with the map and glare in dark mode, omits bus and ferry routes, carries no passenger
line colours or line numbers, and offers no tappable stop layer wired to Departures.

Wanted: our own vector transit layer from OpenStreetMap route relations (`train`, `light_rail`,
`monorail`, `subway`, `tram`, `bus`, `trolleybus`, `ferry`) and stops:

- Lines coloured by each relation's OSM `colour` tag where set, else one colour per mode.
- Clear zoom hierarchy: trains, subways, light rail, trams and ferries first (`z10–z11+`); buses
  and trolleybuses from `z13` with thinner strokes.
- Line numbers (`ref`) as upright vector symbol labels that stay horizontal when the map rotates.
- Tappable stop icons opening the place page (with [Departures](../features/departures.md)).
- Light, dark and Satellite hybrid variants anchored above base fills, buildings and roads and
  under base labels (`overlayAnchorOf`).
- Works offline from downloaded [region packs](offline-regions.md), while keeping a user-edited
  custom `Service.Transit` raster/tile entry working.

Because the base vector tiles (`OpenMapTiles` and `Shortbread`) carry physical rail geometry and stop
POIs only (no route relations, `ref` or `colour`), this spike measured three ways to source the
vector data in **Lucerne** and **Zürich** (plus Berlin, Tokyo and New York for global behaviour).

## Options measured (2026-12-25)

### (a) `<region>.transit.pmtiles` in `pubky-maps-regions` (offline packs + HTTP Range online)

Build a separate gzip MVT PMTiles archive (`<region>.transit.pmtiles`, zooms `6–14`) from each
region's daily Geofabrik `.osm.pbf` extract alongside `<region>.openmaptiles.pmtiles` and
`<region>.search.db` in `gillohner/pubky-maps-regions`:

- **Why the same extract:** shares the exact OpenStreetMap node/way IDs of the offline map and
  `search.db`, so tapping a stop opens its matching place page and Departures without a query.
- **Switzerland data volume** (`taginfo.geofabrik.de/europe:switzerland`, `553 MB` extract,
  `348.7 MB` `openmaptiles.pmtiles`, `137.6 MB` `search.db`): `7,928` passenger transit route
  relations (`bus` `6,490`, `train` `804`, `ferry` `384` + `560` ways, `trolleybus` `126`, `tram`
  `112`, `light_rail` `6`, `subway` `4`, `monorail` `2`) plus `195` `route=railway`, and ~`45,000`
  distinct stop nodes (`highway=bus_stop` `38,029`, `railway=station` `1,235`, `railway=halt` `744`,
  `railway=tram_stop` `1,255`, `railway=subway_entrance` `72`, `amenity=ferry_terminal` `494`).
- **Measured zoom-14 MVT v2 tile sizes** (built from live Lucerne and Zürich OSM route relations
  and named stops; `transit_routes` lines + `transit_stops` points):

| Tile (`z14`) | Ways | Route memberships | Named stops | Collapsed MVT (raw / gzip) | Per-route MVT (raw / gzip) |
| --- | ---: | ---: | ---: | ---: | ---: |
| Zürich HB (`14/8580/5732`) | 806 | 4,904 | 160 | `36.2 KB` / `21.8 KB` | `159.2 KB` / `35.3 KB` |
| Lucerne Bahnhof (`14/8570/5754`) | 312 | 2,127 | 73 | `11.9 KB` / `6.6 KB` | `59.2 KB` / `11.6 KB` |

  Across Switzerland (~`10,000` populated tiles at `z6–z14`, buses omitted below `z13`),
  `switzerland.transit.pmtiles` adds roughly `5–15 MB` (`~1–3 %` of Switzerland's `486.3 MB`
  map + search download), and roughly `0.5–1.0 GB` across Europe's `218` regions (`27.9 GB` maps).
- **Measured online HTTP Range streaming** against `2026-12-15-europe` on GitHub Releases
  (`objects.githubusercontent.com`, `switzerland.openmaptiles.pmtiles`): `HTTP 206` with
  `Accept-Ranges: bytes`; `16 KB` header/root read in `0.60 s` (including redirect), `48 KB` tile
  range read in `0.10 s`. Offline reads from `PmtilesArchive` take `< 1 ms`.
- **Current gap:** `pubky-maps-regions` currently publishes Europe (`218` downloadable regions in
  `2026-12-15-europe`); North America, Asia, South America, Africa and Australia-Oceania are not
  built yet, and border viewports stitch up to 2–3 neighbouring packs via `boundaries`.

### (b) Overpass by area (grid cells, as Vegan and Trail conditions)

Measured live against the app's three `Service.Overpass` servers (`ovp.dresel.systems`,
`overpass-api.de`, `overpass.private.coffee`) using three query shapes:

1. **Naive `relation out geom;` (`lucerne_1_64`):** timed out / hung (`> 35 s`) because Overpass
   dumps full cross-country member geometries for long-distance trains (`EC`, `IC`, `IR`).
2. **`relation out body; way(r)(bbox); out geom;` (`lucerne_1_64`):** `17.50 s`, `7,005.7 KB` raw
   (`461.5 KB` gz) because `176` relations dump `88,522` out-of-box member IDs for `3,973` in-box
   `(way, route)` pairs; a repeat run hit Overpass's `print` timeout at `13 s` (`6.70 MB` partial).
3. **Optimized `foreach.r` clipping member IDs to the bbox** (`way(r.ri)(bbox)->.rw; make m ... wids=rw.set(id());`
   plus `way(r.r)(bbox); out geom qt;` and stop nodes):

| Area & mode | Server | Time | Raw / gzip | Relations (unique / w/ `colour`) | Ways / stops (named) |
| --- | --- | ---: | ---: | ---: | ---: |
| Lucerne `1/64°` (~1.2 × 1.7 km, all) | `dresel.systems` | `3.46 s` | `444.6` / `50.2 KB` | 171 (73 / 49) | 407 / 99 (30) |
| Lucerne `1/64°` (rail + ferry) | `dresel.systems` | `2.07 s` | `104.0` / `10.8 KB` | 69 (27 / 34) | 53 / 99 (30) |
| Zürich HB `1/64°` (all) | `dresel.systems` | `12.19 s` | `771.7` / `102.9 KB` | 256 (115 / 177) | 605 / 118 (30) |
| Zürich HB `1/64°` (all) | `overpass-api.de` | `1.63 s` | `771.7` / `102.9 KB` | 256 (115 / 177) | 605 / 118 (30) |
| Zürich HB `1/64°` (all) | `private.coffee` | failed | — | — | — |
| Zürich HB `1/64°` (rail + ferry) | `dresel.systems` | `7.25 s` | `437.2` / `58.8 KB` | 136 (57 / 125) | 296 / 118 (30) |
| Lucerne `1/16°` (~4.8 × 6.9 km, all) | `dresel.systems` | `8.18 s` | `1,542.7` / `186.1 KB` | 208 (84 / 51) | 1,446 / 413 (159) |
| Lucerne `1/16°` (rail + ferry) | `dresel.systems` | `2.54 s` | `363.9` / `34.7 KB` | 69 (27 / 34) | 179 / 413 (159) |
| Zürich `1/16°` (all) | `dresel.systems` | `24.71 s` | `4,130.9` / `561.8 KB` | 382 (165 / 295) | 3,291 / 898 (238) |
| Zürich `1/16°` (all, `compact_json_gz`) | `overpass-api.de` | `3.96 s` | `146.4 KB` compact gz | 382 (165 / —) | 3,291 / 896 |
| Zürich `1/16°` (rail + ferry) | `dresel.systems` | `10.10 s` | `2,185.2` / `293.2 KB` | 166 (66 / 147) | 1,331 / 898 (238) |
| Lucerne `1/8°` (~9.5 × 13.9 km, all) | `dresel.systems` | `19.24 s` | `3,378.1` / `419.7 KB` | 250 (96 / 55) | 3,262 / 962 (361) |
| Lucerne `1/8°` (rail + ferry) | `dresel.systems` | `5.93 s` | `781.0` / `76.0 KB` | 78 (29 / 34) | 351 / 962 (361) |
| Zürich `1/8°` (all) | `dresel.systems` | **timeout `28 s`** | `> 2.39 MB` partial | — | — |
| Zürich `1/8°` (rail + ferry) | `overpass-api.de` | `1.54 s` | `144.5 KB` compact gz | — | 2,052 / 1,919 |
| Berlin Alex `1/64°` (all) | `dresel.systems` | `9.79 s` | `755.6` / `82.1 KB` | 113 (— / 67) | 552 / 116 |
| Tokyo Shibuya `1/64°` (all) | `overpass-api.de` | `0.70 s` | `521.0` / `67.7 KB` | 154 (— / 59) | 340 / 156 |
| New York Midtown `1/64°` (all) | `overpass-api.de` | `1.03 s` | `556.0` / `57.4 KB` | 234 (— / 123) | 327 / 375 |

  **Coverage note (`colour`):** in Zürich `1/16°`, `14/14` trams, `6/6` trolleybuses, `38/46` train
  routes and `58/92` buses carry OSM `colour`; in Lucerne `1/16°`, `16/23` train routes, `6/49` buses
  and `0/8` trolleybuses carry `colour`, so per-mode fallback colours are essential.

  **Why Overpass fails as the primary global source:** it cannot draw offline, cannot render city
  overviews (`z10–z12`) without timing out or overloading shared Overpass servers (`zurich_1_8_all`
  timed out at `28 s`; `dresel.systems` is Europe-only and `private.coffee` errors frequently), and
  GeoJSON `LineLayer` cannot cleanly tile-clip parallel route labels across cell edges. However,
  `overpass-api.de` answers `1/64°` (`z14+`) in `0.7–1.6 s` (`57–103 KB` gz) in Zürich, Tokyo and
  New York, making it viable as an **online `z14+` fallback outside published region packs**.

### (c) Existing keyless vector sources

| Candidate | Coverage & schema | Terms & blockers | Verdict |
| --- | --- | --- | --- |
| OpenFreeMap (`openmaptiles`) / VersaTiles (`shortbread`) | Already in app; physical rail lines + stop POIs only; **no** route relations, `ref` or `colour` | Already attributed | Insufficient |
| OpenRailwayMap Vector (`openrailwaymap.app`) | Railway infrastructure only (`maxspeed`, `voltage`, `gauge`, `operator_color`); **no** bus/ferry routes or passenger `ref`/`colour` lines; low zooms (`z0–7`) use `mlt` | `HTTP 403` without allowlisted `Referer`; `USAGE.md` forbids spoofing and bulk downloads | Rejected |
| ÖPNVKarte (`tileserver.memomaps.de`) | Raster PNG tiles (`24.5 KB` at `z14`, `0.13 s`) with baked labels; no keyless vector tiles | Hosted commercial map service | Rejected |
| Transitous (`/api/v1/map/stops`) | GTFS stops only (`120` in Lucerne `1/64°`, `126` in Zürich `1/64°`, `0.13 s`); no OSM route `colour` or non-GTFS routes | Policy forbids bulk/tile-like polling; online only | Rejected |
| MapTiler / Thunderforest / Stadia / Jawg | Require API keys | Keyed commercial APIs | Rejected |

## Decision

1. **Primary source — Option (a):** build `<region>.transit.pmtiles` (`z6–z14` gzip MVT) in
   `gillohner/pubky-maps-regions` from each region's Geofabrik `.osm.pbf` extract, distributed as
   a region manifest kind (`transit`). Downloaded with the region for **Offline mode** (`< 1 ms`
   tile reads, zero network), and streamed **online** via HTTP `Range` requests (`0.10 s` per tile)
   for any published region whose pack covers the viewport (cached by MapLibre).
2. **Online fallback outside published packs — Option (b):** where no published `.transit.pmtiles`
   covers the viewport (e.g. Tokyo, New York, Nairobi, São Paulo, Sydney until all continents are
   built, or custom areas), fall back online at `z14+` (`1/64°` cells) to the optimized `foreach.r`
   Overpass query via `Service.Overpass`.
3. **Custom `Service.Transit` servers & transition:** until the vector pipeline and app layer ship,
   Transit keeps OpenRailwayMap raster tiles (`512 px` / `256 dp`) at the fixed `overlayAnchorOf`
   height. If the user replaces `Service.Transit` with a custom tile URL, the app keeps drawing that
   custom raster entry.
4. **Cycling & Hiking later:** the same `pubky-maps-regions` vector pipeline (`<region>.routes.pmtiles`
   or additional layers in `<region>.transit.pmtiles` / `<region>.trails.pmtiles`) cleanly replaces
   Waymarked Trails' `256 px` baked-label raster tiles in a later slice.

## Vector schema & styling design (for build slices)

- **Layers in `<region>.transit.pmtiles`** (`z6–z14`, MVT v2, gzip):
  - `transit_routes` (`LineString`, per `(way_id, mode, ref_bucket)` or coalesced corridor):
    `mode` (`train`, `subway`, `light_rail`, `monorail`, `tram`, `bus`, `trolleybus`, `ferry`),
    `refs` (comma/space-joined line numbers for shields, ordered by priority), `ref` (primary line
    number), `colour` (validated hex `#RRGGBB` or CSS colour from OSM `colour`), `minzoom`
    (`train`/`subway`/`ferry` from `z6–z10`, `tram`/`light_rail` from `z12`, `bus`/`trolleybus`
    from `z13`).
  - `transit_stops` (`Point`, deduplicated per station/stop area): `osm_type`, `osm_id`, `name`,
    `mode` (`rail`, `subway`, `tram`, `bus`, `ferry`), `rank`.
- **Styling (light, dark, and Satellite hybrid):**
  - Anchored below `poiTiles.base?.overlayAnchor` so base fills, buildings and roads sit underneath
    while base street/place labels stay legible on top.
  - Line stroke uses OSM `colour` when present, else mode defaults tuned for contrast on both
    Liberty light and OpenFreeMap Dark / Satellite (e.g. train blue `#1565C0` / `#64B5F6`, subway
    indigo/teal, tram red `#C62828` / `#EF5350`, bus amber/slate thinner at `z13+`, ferry cyan
    dashed), with subtle dark/light casings so colours hold over Satellite.
  - `SymbolLayer` for upright `ref` pills/labels (`text-rotation-alignment: viewport`) along
    corridors (`symbol-placement: line` with `symbol-sort-key` ordering rail/subway/ferry/tram
    before day buses and night buses last, plus `symbol-spacing` deduplication).
  - `transit_stops` `SymbolLayer` from `z13` (stations and ferry piers with a dedicated ferry badge
    from `z10` in packs, `z14` outside packs) with `onClick` opening the matching `OsmId` place
    page (showing Departures).

## Build order

1. **Pipeline (`gillohner/pubky-maps-regions`):** build `<region>.transit.pmtiles` (`z6–z14` gzip
   MVT) from Geofabrik `.osm.pbf`, verify Liechtenstein & Switzerland sizes (`~5–15 MB` CH) and
   publish under `files.transit` in `regions.json`.
2. **App PMTiles Transit layer:** add `RegionFileKind.Transit`, read local packs offline and stream
   remote `.transit.pmtiles` via HTTP Range online (within `OfflineMode` / connection rules), render
   `transit_routes` + `transit_stops` in light, dark and Satellite, keep user-added `Service.Transit`
   URLs working, update `docs/features/map.md`, `docs/data-sources.md`, `docs/features/offline.md`
   and `docs/decisions/map-and-tiles.md`.
3. **Global Overpass `z14+` fallback:** add `OverpassTransitLayer` (`foreach.r` `1/64°` query at
   `z14+`) when no published `transit` region pack covers the view, loading a tapped line's own
   stops in relation order on demand (`relation(<id>);out body;node(r);out body;`) and caching both
   cells and route stop lists for 7 days.
4. **Cycling & Hiking vectors:** apply the same region-pack vector pattern to replace Waymarked
   Trails raster tiles.
