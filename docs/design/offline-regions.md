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
with their sizes are examples; no search or routing file exists yet. The pipeline's repository
describes every name and the rules for changing the format
([The manifest](https://github.com/gillohner/pubky-maps-regions/blob/main/docs/manifest.md)):

```json
{
  "format": 1,
  "type": "pubky-maps-regions",
  "built": "2026-12-13T21:40:00Z",
  "sources": {
    "tiles": {"schema": "openmaptiles@3.16.0", "tool": "planetiler@0.11.2", "inputs": {"…": "…"}},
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
        "search": {"url": "…/switzerland.search.db", "size": 64000000, "sha256": "…"},
        "routing": {"url": "…/switzerland.routing.tar", "size": 150000000, "sha256": "…"}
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
  schema. A kind the pipeline does not build (`search` and `routing` until they exist) is left out.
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

## What is still to build

The pipeline is built: the workflow, the checks per file, the unsigned manifest and the signing
script are in `gillohner/pubky-maps-regions`, for Europe first. Still to build:

1. **App:** the Liberty and Dark styles pointed at the packs, their sprite and fonts, and the
   layers for the Shortbread world pack below zoom 7; the border tiles where two downloaded regions
   meet, either from the pack whose polygon holds the tile's centre (simple, the neighbour's side
   stays empty at the low zooms) or by merging both packs' tiles layer by layer (complete, more
   work per tile); the region-pack emulator test on an OpenMapTiles pack; the region tree with sizes,
   download, pause, update on Wi-Fi and delete; the Offline mode switch; the regions' style as
   the last entry of the style list and the only one in Offline mode; tiles from every downloaded
   pack; the manifest's signature check in both flavours (today only the `direct` flavour has the
   Ed25519 check), which also refuses a manifest without its `type` or with an update feed's
   names; the update feed's reader refusing a document that names a `type`; "Download <region>"
   on the map; the squares already downloaded stay.
2. **Search and place details:** one search file per region, built in the same job from the same
   extract as the region's tiles.
3. **Routing:** routing tiles per region, from the same extract, and a router on the phone.
4. **The rest of the world:** the pipeline builds one continent per release; a manifest that lists
   several continents' releases is not built yet.
