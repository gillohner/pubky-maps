# Offline regions

Status: Draft.

You download a whole region (a country, or a part of a large one) and then have its map at every
zoom, search, place details and Pubky places without a connection. The online map stays the normal
map; the downloaded regions are what the app uses in Offline mode and when it has no connection.
This page says where the map data of a region comes from, how it is packed, how large the packs
are, how the app finds and checks them, when the map draws them, and what is still to build. The
numbers were measured on 2026-12-13.

Today the app downloads a framed square from the map style's own server, at most 3,000 tiles
([Offline maps](../features/offline.md)). Nothing on this page has changed that yet: the app can
read a pack and draw it, which the [region-pack emulator test](../development.md#region-pack-scriptsciemulator-region-packsh)
proves, and no screen offers regions.

## Where the map data comes from

A pack is cut from the planet files VersaTiles publishes at `download.versatiles.org`:

| Tile set | What it holds | Zooms | Planet file |
| --- | --- | --- | --- |
| `osm-vector` | OpenStreetMap in the Shortbread schema 1.1 | 0 to 14 | 66.6 GB, built 2026-10-27 from OSM data of 2026-10-19 |
| `landcover-vector` | Land cover (ESA WorldCover 2021 with OSM land use) | 0 to 10 | 4.4 GB |

The VersaTiles Colorful and Colorful Dark styles, which the app has as its second map style, draw
from both tile sets. The `versatiles` tool (5.17.1) reads a bounding box out of a planet file over
HTTP range requests: Switzerland's box, 37,118 tiles, took about a minute, and the planet file is
never downloaded. VersaTiles' terms name this file as the way to fetch large areas. The planet file
was rebuilt four times in 2026, so a pack is as old as the last rebuild, not a month at most.

Other sources, and why they are not used:

- **OpenFreeMap** (the app's first map style, OpenMapTiles schema): its terms allow offline
  downloads of at most 3,000 tiles and 50 MB, and it publishes no planet file to cut.
- **Protomaps' daily planet** (`pmtiles extract` cuts it by polygon in one step): fresher, but in the
  Protomaps schema. Its styles are none the app draws today, and its points of interest carry only a
  kind and a name.
- **Tiles built from Geofabrik's extracts** with our own pipeline: fresh every day and any schema,
  but hours of build time per run instead of minutes, and a tile at a border would hold one
  country only.

## The format of a pack

A region's map is two PMTiles files (version 3), one per tile set, with gzip directories and gzip
tiles:

- One file each, read in place: installing is a download and a checksum, deleting is deleting the
  file.
- MapLibre's own PMTiles reader takes gzip or no compression and refuses brotli, which the planet
  file's tiles come in (`versatiles convert --compress gzip` rewrites them). Gzip costs 6 %.
- MBTiles of the same tiles is 4 to 5 % larger and needs SQLite to read.

| Switzerland, bounding box, zoom 0 to 14 | Size |
| --- | --- |
| PMTiles, brotli (as in the planet file) | 552.2 MB |
| PMTiles, gzip | 585.2 MB |
| MBTiles, gzip | 614.8 MB |

A pack carries no style, fonts or sprite. The app brings them: the two Colorful styles, their
sprite (0.36 MB) and the two Noto Sans weights they name. Those fonts are 79 MB as glyph files, of
which Chinese, Japanese and Korean are 68 MB; without them they are 10.8 MB (4.1 MB compressed).

## How a pack is cut

A pack holds every tile that touches Geofabrik's polygon of the region
(`download.geofabrik.de/index-v1.json`), whole:

1. `versatiles convert --bbox` cuts the polygon's bounding box from the planet file.
2. `pmtiles extract --region` keeps the tiles that touch the polygon, at every zoom.

Tiles are never clipped at the border. A tile that two neighbouring packs hold is the same in both,
so the map has no seam between two downloaded regions and either pack can answer for the tile.

| Region | Bounding box | Polygon | Tiles (polygon) | Land cover |
| --- | --- | --- | --- | --- |
| Switzerland | 585.2 MB | 350.6 MB | 21,060 | 4.3 MB |
| Baden-Württemberg | 583.9 MB | 420.6 MB | 19,558 | 3.9 MB |
| Liechtenstein | 5.9 MB | 4.2 MB | 143 | 0.4 MB |

There is one pack for each Geofabrik region that has no sub-regions. A country with sub-regions
(Germany, France, Italy, Spain, Poland, the Netherlands, Norway, Czechia, the United Kingdom) is
downloaded as its parts.

## Sizes for Europe

The planet file's index gives the stored size of every tile. Summing the tiles that touch each
polygon, without downloading them, gives each pack's size; the three packs above came out within
1 % of it. For Geofabrik's Europe:

| | Packs | Total | Largest |
| --- | --- | --- | --- |
| Regions without sub-regions | 218 | 26.1 GB | Sweden, 1.19 GB |
| Whole countries | 49 | 24.9 GB | France, 3.20 GB; Germany, 3.13 GB |

- No region without sub-regions exceeds 2 GiB, the limit for one file of a GitHub release. France
  and Germany as one pack would; both have sub-regions.
- The next largest whole countries are Poland (1.62 GB), Norway (1.60 GB), Italy (1.55 GB) and the
  United Kingdom (1.47 GB). Half of the 218 packs are under 70 MB.
- The whole world at zoom 0 to 6, for the map around the downloaded regions, is 34 MB (12 MB to
  zoom 5, 126 MB to zoom 7), and its land cover another 28 MB.

The first build of Europe, on 2026-12-13, confirmed the estimate:

| | Built |
| --- | --- |
| Packs | 218 regions, each with its map and its land cover |
| Total | 26.7 GB: 26.0 GB of map (estimate: 26.1 GB) and 0.6 GB of land cover |
| Largest file | Sweden's map, 1.18 GB, 55 % of the 2 GiB limit |
| Median region | 72 MB; the smallest, Ceuta, is 1 MB |
| Build time | 57 minutes in 16 jobs of 7 to 29 minutes |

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
  "built": "2026-12-13T04:10:00Z",
  "sources": {
    "osm-vector": {"release": "2026-10-27", "data": "2026-10-19T00:00:04Z", "schema": "shortbread@1.1"},
    "landcover-vector": {"release": "2026-11-02", "schema": "versatiles/landcover@1.0"},
    "boundaries": {"release": "2026-12-13"}
  },
  "boundaries": {
    "url": "https://github.com/gillohner/pubky-maps-regions/releases/download/2026-12-13-europe/boundaries-europe.geojson.gz",
    "size": 412345,
    "sha256": "…"
  },
  "world": {
    "maxzoom": 6,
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
      "files": {
        "tiles": {
          "url": "https://github.com/gillohner/pubky-maps-regions/releases/download/2026-12-13-europe/switzerland.osm-vector.pmtiles",
          "size": 350586797,
          "sha256": "…"
        },
        "landcover": {"url": "…/switzerland.landcover-vector.pmtiles", "size": 4334153, "sha256": "…"},
        "search": {"url": "…/switzerland.search.db", "size": 64000000, "sha256": "…"},
        "routing": {"url": "…/switzerland.routing.tar", "size": 150000000, "sha256": "…"}
      }
    }
  ]
}
```

- `format` rises only for a change an older app cannot read; an app ignores names it does not know.
- `id` and `parent` are Geofabrik's. A region with `files` can be downloaded; one without is a
  heading for its parts, and its size is the sum of theirs.
- `bbox` is west, south, east, north. The polygons are in the one `boundaries` file, a GeoJSON
  FeatureCollection with the same ids, so the manifest stays small.
- Each file has its address, its size in bytes and its SHA-256. `sources` says which planet build
  and which OSM data date the packs hold, and the schema a style must draw. A kind the pipeline does
  not build (`search` and `routing` until they exist) is left out of `files`.
- `world` is the pack of the whole world at zoom 0 to `maxzoom`, with the same kinds of file as a
  region. It is not a region of the tree: the app downloads it with the first region.
- A region's files changed when their SHA-256 did. Cutting a region again from the same planet
  build gives the same bytes, so a new build without new map data changes no downloaded region.

## How packs reach the phone

- A GitHub Actions workflow in the public repository
  [`gillohner/pubky-maps-regions`](https://github.com/gillohner/pubky-maps-regions) cuts the packs
  and uploads them as release assets, one release per continent and build. A release takes files
  under 2 GiB and up to 1,000 of them, with no limit on its total size or its traffic. A runner has
  14 GB of disk, so packs are cut and uploaded one after the other. The workflow runs monthly and
  builds only when VersaTiles has rebuilt its planet files.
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

The regions are drawn with VersaTiles Colorful, light or dark. Online, the first style of the
default list is OpenFreeMap Liberty, so the map looks different in Offline mode unless VersaTiles
Colorful is your first style.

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
- A small pack of the whole world at zoom 0 to 6 (33 MB) gives the map around the regions.
- MapLibre keeps what a provider answers in its map cache. Answers from the phone are marked as
  expired and to be checked first, so a pack that was replaced is not hidden by the old one's tiles.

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
2021, style and tiles by VersaTiles.

Ways not taken:

| Way | Why not |
| --- | --- |
| The pack as a `pmtiles://` source of the style | One file per source: a second region would need every layer of the style again. |
| Packs as MapLibre offline databases, merged into the app's (`mergeDatabase`) | Every tile is copied once more at install, the packs must name one tile server's addresses and so fit one online style only, and a region cannot live on other storage. |

## What is still to build

The pipeline is built: the workflow, the checks per file, the unsigned manifest and the signing
script are in `gillohner/pubky-maps-regions`, for Europe first. Still to build:

1. **App:** the Colorful styles, sprite and fonts in the app; the region tree with sizes,
   download, pause, update on Wi-Fi and delete; the Offline mode switch; the regions' style as
   the last entry of the style list and the only one in Offline mode; tiles from every downloaded
   pack; the manifest's signature check in both flavours (today only the `direct` flavour has the
   Ed25519 check), which also refuses a manifest without its `type` or with an update feed's
   names; the update feed's reader refusing a document that names a `type`; "Download <region>"
   on the map; the squares already downloaded stay.
2. **Search and place details:** one search file per region, built from Geofabrik's extract of the
   same region.
3. **Routing:** routing tiles per region and a router on the phone.
4. **The rest of the world:** the pipeline builds one continent per release; a manifest that lists
   several continents' releases is not built yet.
