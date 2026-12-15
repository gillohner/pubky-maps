# Offline regions

Status: Draft.

You download a whole region (a country, or a part of a large one) and then have its map at every
zoom, search, place details and Pubky places without a connection. The online map stays the normal
map; the downloaded regions are what the app uses in Offline mode and when it has no connection.
This page says where the map data of a region comes from, how it is packed, how large the packs
are, how the app finds and checks them, when the map draws them, and what is still to build. The
numbers were measured on 2026-12-13.

Offline maps lists the regions, downloads and checks them, keeps them up to date and deletes
them ([Offline maps](../features/offline.md)); the framed squares of at most 3,000 tiles stay as
custom areas. The app can read a pack and draw it, which the
[region-pack emulator test](../development.md#region-pack-scriptsciemulator-region-packsh) proves,
but the map does not draw the downloaded regions yet, and there is no Offline mode yet.

## Where the map data comes from

A region's map is built from that region's own OpenStreetMap extract: the `.osm.pbf` file Geofabrik
publishes every day for each region of its index (`download.geofabrik.de`). The pipeline downloads
it once and builds the tiles with [Planetiler](https://github.com/onthegomap/planetiler) (0.11.2) in
the OpenMapTiles schema (3.16.0), zoom 0 to 14:

- **The map looks as online.** OpenMapTiles is the schema of OpenFreeMap's tiles, which the app's
  first online style, OpenFreeMap Liberty (and its dark twin), draws. The offline map is the same
  style on other sources: the same colours, the same places of interest and their ranks.
- **One extract per region for everything.** The same file is what a region's search file and its
  routing data are to be built from, so the map, search and routing of a region hold the same day's
  data and the same OpenStreetMap ids.
- **Fresh every month.** Geofabrik's extracts are a day old; a monthly build has a month-old map at
  most.

Planetiler adds three inputs that are the same for every region: Natural Earth for the low zooms
(public domain), OpenStreetMap's water polygons for the sea and the lake centerlines for lake labels.
The pipeline downloads them once per build and pins them by SHA-256.

The world around the regions (zoom 0 to 6) is cut from VersaTiles' planet file instead (the
Shortbread schema, 34 MB, and 28 MB of land cover). A Planetiler build of the world needs the
planet's extract, about 86 GB, and far more memory and disk than a runner has (16 GB and 14 GB).

Measured on 2026-12-13 on GitHub's runners (4 cores, 16 GB of memory):

| Region | Extract (downloaded in) | Pack | Tiles | Planetiler | VersaTiles cut (map + land cover) |
| --- | --- | --- | --- | --- | --- |
| Liechtenstein | 3.5 MB (9 s) | 2.4 MB | 143 | 8 s | 4.2 + 0.4 MB |
| Switzerland | 553 MB (833 s) | 349 MB | 21,060 | 188 s | 350.6 + 4.3 MB |
| Sweden, the largest extract | 1,123 MB (1,488 s) | 1,701 MB | 612,588 | 456 s | 1,178.7 + 41.4 MB |

Geofabrik serves an extract at about 0.7 MB/s to a runner, so downloading is most of a build.

Other sources, and why they are not used:

- **VersaTiles' planet files** (`download.versatiles.org`; `osm-vector` in the Shortbread schema and
  `landcover-vector`), cut per region over HTTP range requests in minutes. The pipeline keeps this
  as its fallback builder. Not the default: Shortbread is another schema than the online map, so the
  offline map would look different, and its places of interest have no rank; the planet file is
  rebuilt a few times a year (four times in 2026), and a search file or routing data built from
  Geofabrik's extract would hold other data than the tiles.
- **OpenFreeMap** (the online tiles): its terms allow offline downloads of at most 3,000 tiles and
  50 MB, and it publishes no planet file to cut.
- **Protomaps' daily planet** (`pmtiles extract` cuts it by polygon in one step): in the Protomaps
  schema, whose styles the app does not have, and its points of interest carry only a kind and a
  name.

## The format of a pack

A region's map is one PMTiles file (version 3) with gzip directories and gzip tiles, in which
Planetiler writes it:

- One file, read in place: installing is a download and a checksum, deleting is deleting the file.
  Land cover is part of it (the OpenMapTiles layers `landcover`, `landuse` and `park`).
- MapLibre's own PMTiles reader takes gzip or no compression and refuses brotli.
- MBTiles of the same tiles is 4 to 5 % larger and needs SQLite to read.

A pack carries no style, fonts or sprite. The app brings them: OpenFreeMap's Liberty and Dark styles
with their sources on the phone, their sprite and the three Noto Sans weights they name (Regular,
Bold, Italic). Liberty also draws a shaded relief at zoom 0 to 6 from OpenFreeMap's raster tiles;
the offline style leaves it out or the app brings it. The world pack is in the Shortbread schema, so
the offline style also needs a few layers that draw it below zoom 7.

## How a pack is built

A pack holds every tile that touches Geofabrik's polygon of the region
(`download.geofabrik.de/index-v1.json`), at every zoom:

1. The region's extract is downloaded from Geofabrik and compared with Geofabrik's MD5 sum.
2. Planetiler builds the tiles that touch the polygon (`--polygon`), offline, from the extract and
   the three inputs.

The polygon holds 40 % fewer tiles than the region's bounding box for Switzerland and 28 % fewer for
Baden-Württemberg. Switzerland's pack has the same 21,060 tiles with Planetiler as the VersaTiles
cut by the same polygon.

A tile at the border holds what the region's extract holds. Geofabrik's polygons are a buffer of a
few kilometres around the border, so at the close zooms a border tile holds both sides; at the low
zooms a tile reaches past the buffer, and the neighbour's roads and places are missing in it.
Where two downloaded regions meet, each pack has its own copy of the border tiles, each with its
own side (see [What is still to build](#what-is-still-to-build)).

There is one pack for each Geofabrik region that has no sub-regions. A country with sub-regions
(Germany, France, Italy, Spain, Poland, the Netherlands, Norway, Czechia, the United Kingdom) is
downloaded as its parts. The largest extract of such a region in Europe is Sweden's (1.12 GB);
Planetiler needed 3.9 GB of memory and 6.9 GB of temporary files for it, which a runner has.

## Sizes for Europe

Before any build, VersaTiles' planet index gave each pack's size without downloading the tiles (the
sum of the stored tiles that touch each polygon; three cut packs came out within 1 % of it): 218
regions of 26.1 GB, the largest Sweden at 1.19 GB, while France (3.20 GB) and Germany (3.13 GB) as one
pack would exceed 2 GiB, the limit for one file of a GitHub release; both have sub-regions. The
whole world at zoom 0 to 6, for the map around the downloaded regions, is 34 MB (12 MB to zoom 5,
126 MB to zoom 7), and its land cover another 28 MB.

The first builds of Europe, on 2026-12-13:

| | Planetiler (the default) | VersaTiles cut |
| --- | --- | --- |
| Packs | 218 regions, one file each | 218 regions, map and land cover |
| Total | 27.9 GB, from 33.0 GB of extracts | 26.7 GB (estimate: 26.1 GB of map) |
| Largest file | Sweden, 1.70 GB, 79 % of the 2 GiB limit | Sweden's map, 1.18 GB |
| Over 1 GiB | Sweden, Ukraine (1.19 GB) | Sweden |
| Median region | 66 MB; the smallest, Monaco, 0.4 MB | 72 MB |
| Largest countries as their parts | France 3.58 GB, Germany 3.26 GB | France 3.51 GB, Germany 3.56 GB |
| Jobs | 1 to 89 minutes, mostly downloading extracts | 1 to 29 minutes, 57 minutes in all |

With Planetiler, a region of many lakes and forests grows most: Sweden's pack is 1.5 times its
extract, Switzerland's 0.6 times. A region over 2 GiB fails its build loudly; Europe's largest is at
79 %.

## The manifest

`regions.json` lists every region and its files. It is signed the way the
[update feed](../features/updates.md) is: the file holds the manifest as a string and an Ed25519
signature over that string's exact UTF-8 bytes, checked with the key in
`release/update-feed-key.pub`.

One key signs both files, and the outer names (`manifest`, `feed`) are not part of what is signed,
so the documents themselves keep the two apart:

- The manifest names its `type`, `pubky-maps-regions`. The app reads a manifest only with this
  type, and an update feed has none.
- A manifest never has an update feed's names at its top level (`app`, `channel`, `versionCode`,
  `versionName`, `minSdk`, `apk`). The update feed's reader ignores names it does not know, so a
  manifest that carried them could be handed to the app as an update. The pipeline's signing
  script signs only a document whose top-level names are exactly the manifest's, and a reader of
  manifests refuses one that has a feed's name.

```json
{"manifest": "{\"format\":1,\"type\":\"pubky-maps-regions\", ...}", "signature": "<base64>"}
```

The manifest, shortened to one region. The addresses, the dates and the search and routing files
with their sizes are examples; no routing file exists yet ([Routing on the phone](#routing-on-the-phone)). The pipeline's repository
describes every name and the rules for changing the format
([The manifest](https://github.com/gillohner/pubky-maps-regions/blob/main/docs/manifest.md)):

```json
{
  "format": 1,
  "type": "pubky-maps-regions",
  "built": "2026-12-13T21:40:00Z",
  "sources": {
    "tiles": {"schema": "openmaptiles@3.16.0", "tool": "planetiler@0.11.2", "inputs": {"…": "…"}},
    "search": {"schema": "pubky-maps-search@1", "tool": "pyosmium@4.4.0"},
    "valhalla": {"schema": "valhalla-tiles@3.9", "tool": "pyvalhalla@3.9.3"},
    "boundaries": {"release": "2026-12-13"}
  },
  "boundaries": {
    "url": "https://github.com/gillohner/pubky-maps-regions/releases/download/2026-12-13-europe/boundaries-europe.geojson.gz",
    "size": 562737,
    "sha256": "…"
  },
  "world": {
    "maxzoom": 6,
    "sources": {
      "tiles": {"schema": "shortbread@1.1", "tool": "versatiles@5.17.1", "release": "2026-10-27", "data": "2026-10-19T00:00:04Z"},
      "landcover": {"schema": "versatiles/landcover@1.0", "tool": "versatiles@5.17.1", "release": "2026-11-02"}
    },
    "files": {
      "tiles": {"url": "…/world.osm-vector.pmtiles", "size": 34132697, "sha256": "…"},
      "landcover": {"url": "…/world.landcover-vector.pmtiles", "size": 27812534, "sha256": "…"}
    }
  },
  "regions": [
    {"id": "europe", "name": "Europe", "parent": null, "bbox": [-32.68, 29.64, 46.75, 81.47]},
    {
      "id": "switzerland",
      "name": "Switzerland",
      "parent": "europe",
      "bbox": [5.9544, 45.8164, 10.4958, 47.8113],
      "data": "2026-12-12T21:21:21Z",
      "extract": {"size": 553340901, "sha256": "…"},
      "files": {
        "tiles": {
          "url": "https://github.com/gillohner/pubky-maps-regions/releases/download/2026-12-13-europe/switzerland.openmaptiles.pmtiles",
          "size": 348605906,
          "sha256": "…"
        },
        "search": {"url": "…/switzerland.search.db", "size": 137576448, "sha256": "…"},
        "valhalla": {"url": "…/switzerland.valhalla.tar", "size": 258590720, "sha256": "…"}
      }
    }
  ]
}
```

- `format` rises only for a change an older app cannot read; an app ignores names it does not know.
- The app reads a manifest only with `type` `pubky-maps-regions` and none of an update feed's
  top-level names, and keeps it only when its `built` is newer than the manifest it has: a server
  cannot hand it an older, correctly signed list.
- `id` and `parent` are Geofabrik's. A region with `files` can be downloaded; one without is a
  heading for its parts, and its size is the sum of theirs.
- `bbox` is west, south, east, north. The polygons are in the one `boundaries` file, a GeoJSON
  FeatureCollection with the same ids, so the manifest stays small.
- Each file has its address, its size in bytes and its SHA-256. `sources` names, for each kind of
  file, the schema a style must draw and the tool that made it; the app picks the style by the
  schema. A kind the pipeline does not build (`valhalla` until it exists) is left out.
- `data` is the time of the region's OpenStreetMap data, and `extract` the size and SHA-256 of the
  extract its files were built from. Regions of one build hold extracts of different days.
- `world` is the pack of the whole world at zoom 0 to `maxzoom`, with `sources` of its own, as it is
  in another schema. It is not a region of the tree: the app downloads it with the first region.
- A region's files changed when their SHA-256 did. A monthly build has new data for every region,
  so every downloaded region has an update each month.

## How packs reach the phone

- A GitHub Actions workflow in the public repository
  [`gillohner/pubky-maps-regions`](https://github.com/gillohner/pubky-maps-regions) cuts the packs
  and uploads them as release assets, one release per continent and build. A release takes files
  under 2 GiB and up to 1,000 of them, with no limit on its total size or its traffic. A runner has
  14 GB of disk, so packs are built and uploaded one after the other. The workflow runs monthly.
- A build ends as a pre-release with the manifest unsigned (`regions.unsigned.json`). The manifest
  is signed on the machine that holds the feed key, after comparing each file's size and SHA-256
  with what the release reports, and uploaded as `regions.json`; the release is then published.
  The key never goes into that repository's CI. Until a build is signed and published, the app
  keeps using the last one that is.
- The manifest's address is a server list in Settings, as every server of the app. The default is
  the latest published release's `regions.json`. Each file's name (the end of its address) is unique in the
  manifest, so a mirror is a folder with `regions.json` and the files beside it: the app asks a
  mirror for the file by its name and falls back to the address in the manifest. What the server
  sends is never trusted, only the signature and the checksums.
- The app downloads a file, checks its size and SHA-256, and moves it into place. It never unpacks
  or copies the tiles.

## Online first, Offline mode

- **Online, the map is as today.** It draws the first map style of your list that loads, with tiles
  from that style's server. Downloaded regions change nothing about it.
- **Offline mode** is a switch. While it is on, the app uses only what is on the phone: the map
  draws the downloaded regions and sends no map, search or routing request.
- **Without a connection** the map draws the downloaded regions by itself, as the last entry of the
  style list: the styles before it fail, or are skipped when Android reports no network.
- "Download <region>" shows on the map only in Offline mode or without a connection, where the map
  has no region for the place in view.

Where the switch is, what the map shows while it is on, and the pages that list the regions are in
[the redesign](redesign.md#offline-mode-and-regions).

The regions are drawn with OpenFreeMap Liberty or its dark twin, the first styles of the default
online lists, on the packs: Offline mode looks as the online map does. A user whose first online
style is another one sees Liberty in Offline mode.

## How the map draws the regions

A MapLibre style source is one tile set at one address, and the map has to draw several regions
at once with one style. So the regions have a style of their own, in the app, whose sources, fonts
and sprite name only files on the phone, and the app answers its requests itself:

- The app's resource provider (`OfflineMapResources`) already loads the map's styles. It also
  takes the requests for map files on the phone (`LocalMapFiles`): the regions' style, its fonts
  and sprite, and the tiles.
- A tile request is answered from the pack that holds the tile (`PmtilesArchive`: a lookup in the
  pack's directories and one read). A tile no pack holds is empty. Nothing of this style is ever
  fetched from the network.
- A small pack of the whole world at zoom 0 to 6 (34 MB, and 28 MB of land cover) gives the map
  around the regions.
- MapLibre keeps what a provider answers in its map cache. Answers from the phone are marked as
  expired, so a pack that was replaced is not hidden by the old one's tiles; a file is also marked
  `must-revalidate`, an empty tile cannot be.

The emulator test draws Liechtenstein's pack both ways, through the app's reader and as a
`pmtiles://file://` source read by MapLibre, in flight mode at zoom 8, 12, 14, 17 and 20. Both draw
the same map, pixel for pixel. Above zoom 14 the map draws the zoom 14 tiles larger: the lines
stay sharp, and names, icons and house numbers are placed for the zoom on screen.

| Zoom 8 | Zoom 12 | Zoom 14 | Zoom 17 | Zoom 20 |
| --- | --- | --- | --- | --- |
| ![Zoom 8](offline-regions/pack-z8.png) | ![Zoom 12](offline-regions/pack-z12.png) | ![Zoom 14](offline-regions/pack-z14.png) | ![Zoom 17](offline-regions/pack-z17.png) | ![Zoom 20](offline-regions/pack-z20.png) |

The emulator in flight mode, drawing the pack of Liechtenstein (4.2 MB and 0.4 MB of land cover)
through the app's reader. At zoom 8 the pack has one tile there, so the map ends above and below
it; the world pack fills that. Map data © OpenStreetMap contributors, land cover © ESA WorldCover
2021, style and tiles by VersaTiles. The test still cuts its pack with VersaTiles and draws it with
Colorful; the reader is the same for an OpenMapTiles pack, as it reads only PMTiles and gzip.

Ways not taken:

| Way | Why not |
| --- | --- |
| The pack as a `pmtiles://` source of the style | One file per source: a second region would need every layer of the style again. |
| Packs as MapLibre offline databases, merged into the app's (`mergeDatabase`) | Every tile is copied once more at install, the packs must name one tile server's addresses and so fit one online style only, and a region cannot live on other storage. |

## Routing on the phone

Status: planned, not built. The numbers were measured on 2026-12-15.

A route in Offline mode, or when every server of the Valhalla list fails, is to come from Valhalla
on the phone, reading routing tiles that the pipeline builds from the region's extract. Until then,
Offline mode says "Routes need a connection" ([Directions](../features/directions.md)).

### Why it is not built yet

- **The plain tiles are almost twice the map.** Switzerland's Valhalla tiles are 661 MB, beside its
  349 MB map pack. Only tiles gzipped one by one are smaller than the map (258 MB), and Valhalla
  reads those only from a folder, so the app has to unpack them, which it does for no other file.
- **The phone's speed is unknown.** On a desktop machine, a long bike or walking route from the
  gzipped tiles takes up to 1.7 s (1.9 s the first time); the target is 2 s on a phone. An emulator
  run in CI gives a first bound, and a slow phone the real one.
- **It is several pull requests.** The download overlaps the search file's download, the router
  is a new native library, and the proof is a new emulator test whose CI round takes 60 to 90
  minutes.

### What was measured

Valhalla 3.9.3 (the `pyvalhalla` wheel, which carries `valhalla_build_admins` and
`valhalla_build_tiles`) with 4 threads, on Geofabrik's extracts downloaded on 2026-12-15. "Gzipped" is each tile
gzipped (level 6), packed in one uncompressed tar.

| Region | Extract | Map pack | Routing tiles | Gzipped | Build | Peak memory |
| --- | --- | --- | --- | --- | --- | --- |
| Liechtenstein | 3.5 MB | 2.4 MB | 4.7 MB | 1.8 MB | 1 s | 0.6 GB |
| Switzerland | 553 MB | 349 MB | 661 MB | 258 MB | 80 s | 4.5 GB |
| Baden-Württemberg | 656 MB | 402 MB (its four parts) | 750 MB | 287 MB | 81 s | 5.0 GB |

- Baden-Württemberg was built as one extract; the app downloads it as its four Geofabrik parts,
  whose map packs are 402 MB together.
- For Switzerland and Baden-Württemberg, the plain tiles are 1.14 to 1.20 times the extract and the
  gzipped ones 0.44 to 0.47 times (Liechtenstein, a small extract: 1.34 and 0.51). The tar
  of plain tiles is the size of the tiles, and gzip of the whole tar (256 MB for Switzerland)
  saves no more than gzip per tile.
- Leaving data out does not bring the plain tiles under the map: Switzerland without driveways is
  651 MB, and for cars only (no footways or cycleways) 388 MB.
- A build of Baden-Württemberg needed 3.1 GB of disk at its peak, beside the extract.
- **Europe (estimate):** 38 to 40 GB of plain tiles from the 33.0 GB of extracts, or 14.5 to
  15.5 GB gzipped. Sweden, the largest extract (1.12 GB), comes to about 1.35 GB plain or 0.53 GB
  gzipped, under the 2 GiB limit of a release file either way.

Routes on Switzerland's tiles, on a desktop machine (the second of two runs; plain tiles in a tar,
Valhalla's default 1 GB cache):

| Route | Car | Bike | Walk |
| --- | --- | --- | --- |
| Bern, 2 km across the town | 6 ms | 5 ms | 4 ms |
| Basel to Chur, 206 km | 20 ms | 477 ms | 393 ms |
| Zürich to Lugano, 206 km | 77 ms | 700 ms | 435 ms |
| Zürich to Geneva, 277 km | 44 ms | 727 ms | 831 ms |
| The three long routes from gzipped tiles, 256 MB LRU cache | 23 to 74 ms | 0.9 to 1.7 s | 0.5 to 1.3 s |

The process that routed (Python with Valhalla) peaked at 0.86 GB resident from the plain tar,
most of it pages of the mapped file that the system can drop, and at 1.1 GB from gzipped tiles
with the 256 MB cache, all of it the process's own memory. The 256 MB cache is the smallest that
kept the long routes under 2 s here; a phone's figure comes from the emulator test.

The first route after opening gzipped tiles takes up to 0.8 s more. With a 128 MB cache that is
emptied when full (Valhalla's default kind of cache), the long bike and walking routes from
gzipped tiles took 1.1 to 2.3 s.

### The router

| Router | Licence | On Android | Why (not) |
| --- | --- | --- | --- |
| **Valhalla, through [valhalla-mobile](https://github.com/Rallista/valhalla-mobile) 0.6.6** | MIT | An AAR on Maven Central (`io.github.rallista:valhalla-mobile`), Valhalla 3.9.2, minSdk 24, released 2026-11-16 | **Chosen.** The online list is Valhalla, so the request (`valhallaRouteBody`), the answer's reader (`parseValhallaRoute`), the error codes and the spoken sentences stay the same. Its `routeRaw(json)` takes and returns Valhalla's JSON. |
| Ferrostar | BSD-3-Clause | A navigation SDK | Has no router: offline it calls a route provider the app writes. The app's guidance is its own ([decisions](../decisions/directions.md#guidance)). |
| GraphHopper | Apache-2.0 | Offline on Android unsupported; the last Android build is of version 1.0 | Another engine than the online one, and no maintained Android build. |
| BRouter | MIT | A separate app that other apps call | Bike first, own data format (`.rd5`); the user would install a second app. |
| OSRM | BSD-2-Clause | None | Built for servers; one data set per mode. |
| OsmAnd's router | GPLv3 | Inside OsmAnd | The licence does not fit an MIT app. |

The AAR is 133 MB, because its native library keeps its debug information; packaged and stripped,
the library is about 7.6 MB for arm64-v8a and 8.0 MB for x86_64. The Android Gradle plugin strips
it only where an NDK is installed, as it is for the Rust core's build; without one, the APK would
carry the 133 MB libraries as they are. The APK stores native libraries
uncompressed, so the direct APK (both ABIs, 51.6 MB today) grows by about 15.6 MB, and an install
from a store split by ABI by about 8 MB. It also brings Moshi and three small model libraries (`valhalla-models`,
`valhalla-models-config`, `osrm-openapi`).

### The design

1. **Tiles from the region's extract.** In the job that builds the region's map and search file:
   `valhalla_build_admins`, then `valhalla_build_tiles`, from the same `.osm.pbf`. Each tile is
   gzipped, and the tiles go into one uncompressed tar in Valhalla's folder layout
   (`2/000/751/234.gph.gz`). The tool is the `pyvalhalla` wheel, pinned by version and SHA-256 as
   the search file's `pyosmium` is: no container, no build from source.
2. **The manifest kind is `valhalla`, not `routing`.** The app up to 0.2.0 downloads every kind of
   file it knows, and `routing` is one of them (`RegionFileKind.Routing`): a manifest with
   `files.routing` would send every phone hundreds of megabytes it cannot use. `sources.valhalla`
   says `{"schema": "valhalla-tiles@3.9", "tool": "pyvalhalla@3.9.3"}`; the app reads tiles of a
   schema whose Valhalla version its library reads, and leaves the kind out otherwise.
3. **Downloaded with the region.** One download gives a region's map, search and routes, as in
   maps.me; the region's size in the list includes it (Switzerland: 349 + 138 + 258 MB). The tar's
   size and SHA-256 are checked as every file's, then it is unpacked into a folder of its own beside the
   region's files (`<region id>.valhalla/`: the regions' files share one folder, told apart by
   name), regular files only, each path checked to stay inside it, and the tar is deleted. An
   update unpacks beside the old folder and swaps it in, so a failed unpack leaves the old routes.
   Delete, update and following a changed list remove the folder with everything in it; today
   they delete single files.
4. **One router at a time, for one region.** Valhalla reads one set of tiles, and two regions' tiles
   of a border hold different data under the same tile ids, so they cannot be read together. The
   phone routes when one downloaded region's polygon holds both ends, with that region's folder as
   `mjolnir.tile_dir` and `mjolnir.tile_extract` empty (valhalla-mobile's default config names a
   tar, and a tar named there is read instead of the folder), and an LRU cache of 256 MB (`use_lru_mem_cache`, `max_cache_size`).
   The router is opened at the first route and kept until a route needs another region, the region
   changes, or the app's memory runs low.
5. **Online first.** Offline mode routes only on the phone. Otherwise the Valhalla list is asked
   first, as today, and the phone routes only when every server failed (`Unreachable`); a server's
   "no route" stays the answer. Guidance's reroutes go the same way. Without a network (Android
   reports none) the list is skipped; on a network that does not answer, a server can take up to
   20 s (5 s to connect, 15 s per request), so the phone's route starts once the list has had
   5 s and the first answer of the two is used.
6. **What the user sees.** A route from the phone is drawn, listed and guided as any other. Map
   data names Valhalla and OpenStreetMap for it, without FOSSGIS. With ends outside one
   downloaded region, Offline mode says "Download a region with both ends for routes offline"
   instead of "Routes need a connection".

### Work order

Each step is one pull request, in this order.

1. **Pipeline** (`gillohner/pubky-maps-regions`): `requirements-routing.txt` pins `pyvalhalla`
   with its hash, installed where the search file's requirements are (`build.yml`'s rehearsal and
   packs jobs, `test.yml`); a builder in `scripts/regionpacks/` makes the tar after the search file
   and before the extract is deleted, and a failed build fails the region as the search file's
   does; the size check (under 2 GiB), the SHA-256 and the kind
   `valhalla` with its `sources` in the manifest and in `scripts/verify_manifest.py`; `docs/manifest.md`, `docs/pipeline.md` and
   `docs/decisions.md`. Tests on the small fixture extract (`tests/fixtures/search/`); the pull
   request's rehearsal builds Liechtenstein, and a test build of `liechtenstein,switzerland` gives
   the runner's time. Until the app's step 3 is released, a build may hold the kind: no released
   app downloads it.
2. **Router** (app): the `valhalla-mobile` dependency (the advisory check, the `.aab` check, its
   licences in the app's credits); a `Routing` on Android that writes the config and runs
   `routeRaw` off the main thread, one request at a time, mapping Valhalla's error codes as
   `HttpRouting` does; a routing chain in common code (the list, then the phone) with JVM tests on
   fakes. The first emulator run checks that the AAR's Valhalla reads gzipped tiles and the
   pipeline's tiles (a Liechtenstein tar in the test's fixtures).
3. **Download and Offline mode** (app): `RegionFileKind.Routing` becomes `Valhalla("valhalla")`;
   download, unpack, size, update and delete of the folder; the route sheet's lines; the region
   emulator test routes in Liechtenstein in Offline mode in flight mode and logs the time (the
   limit: under 2 s); screenshots of the changed lines and rows; `docs/features/directions.md`,
   `docs/features/offline.md`, `docs/architecture.md` and `docs/development.md`.

### Open risks

- **Speed on a phone.** Long bike and walking routes from gzipped tiles took 0.9 to 1.7 s on a
  desktop; a phone may be slower. If the emulator test is over 2 s, the ways out are a larger
  cache, plain tiles in a tar (661 MB, read in place without unpacking; a kind of its own, as a
  kind keeps its format) or limits on bike and walking distance.
- **Memory.** The cache and the router's working memory are native memory, outside the app's Java
  heap; a phone with little memory may end the app in the background sooner.
- **Two Valhalla versions.** The pipeline's (3.9.3) and the AAR's (3.9.2) must read the same tile
  format; the `schema` check guards against a later mismatch.
- **Borders.** No offline route between two downloaded regions, such as Germany's parts. A route
  inside one region whose best way crosses the border (Basel to Schaffhausen through Germany)
  takes a longer way, or none, as the extract ends a few kilometres past the border. Where two
  downloaded regions' polygons overlap and both hold both ends, either can route; the router keeps
  the one it has open.
- **One maintainer.** valhalla-mobile is one company's wrapper; the licence allows a fork.
- **Room during install.** Unpacking needs the tar and the folder at once, twice the routing data
  for a moment.

## What is still to build

The pipeline is built: the workflow, the checks per file, the unsigned manifest and the signing
script are in `gillohner/pubky-maps-regions`, for Europe first. The app lists, downloads, checks and
updates regions, and draws them in Offline mode and without a connection, with the Liberty and Dark
styles, their sprite and fonts, the Shortbread world pack below zoom 7 and each border tile from the
pack whose polygon holds its centre ([Offline maps](../features/offline.md)). Still to build:

1. **Search and place details:** one search file per region, built in the same job from the same
   extract as the region's tiles.
2. **Routing:** routing tiles per region, from the same extract, and a router on the phone
   ([Routing on the phone](#routing-on-the-phone)).
3. **The rest of the world:** the pipeline builds one continent per release; a manifest that lists
   several continents' releases is not built yet.
4. **Writes in Offline mode:** Tags, Posts and Bookmarks waiting as without a connection (the Rust
   core is not held back by Offline mode yet).
