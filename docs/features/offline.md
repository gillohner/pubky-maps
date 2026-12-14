# Offline maps

You can download whole regions (a country, or a part of a large one) and small custom areas of the
map. A custom area keeps its map in light and dark, a search index of its named places, the
OpenStreetMap details of those places, and the Pubky places in it with their Tags.

## What you can do

- Open Settings → Offline maps, pick a continent and a country (and, for a large country, a part
  of it), and download it; or search the regions by name.
- Watch each download's progress, pause, resume or cancel it; delete a region (it asks first).
- Download only on Wi-Fi (the default), or also on mobile data.
- Update a region when a newer build of it is out; on Wi-Fi it updates by itself.
- Tap a region or an area on the phone to see it on the map.
- **Custom area**, the page's last row, frames a small area on the map.
- Use the map, [search](search.md#search-without-a-connection) and
  [place pages](places.md) of downloaded custom areas without a connection.

The map draws downloaded regions once Offline mode is built
([Offline regions](../design/offline-regions.md)); until then a region is downloaded, checked and
kept, and the page manages it.

## The Offline maps page

From top to bottom:

1. **Download on Wi-Fi only** (on by default). On a phone with an SD card in it, also **Keep new
   regions on the SD card**; regions already downloaded stay where they are.
2. **On this phone · 1.4 GB**: the size of everything downloaded, then the regions being downloaded
   (in the order they download) and the regions on the phone (by name), each with its country.
   **Update all · 351 MB** shows when updates wait. Then **Custom areas**, shown only when there are
   any.
3. **All regions**: the continents. A tap opens a page of its countries, and a country with parts a
   page of its parts. A page with regions left to download has **Download all · 3 regions · 1.2 GB**
   in its menu.
4. **Custom area**, "Frame a small area on the map (up to 50 MB)", which opens the area picker.

The search icon in the bar searches every region by name: each word you type must start a word of
the name, without regard to accents or case ("thu" finds Thüringen, "ba wu" Baden-Württemberg). A result
names its country. Back closes the search.

### A region's row

Two lines and one control at the end. The line names the state and the size once.

| State | Line | At the end | A tap on the row |
| --- | --- | --- | --- |
| A continent or a country with parts | "3 of 16 on this phone · 4.1 GB" | Chevron | Opens its page |
| Not on the phone | "312 MB" | Download | Downloads |
| Waiting | "Waits for Wi-Fi · 312 MB", "Waits for a connection · 312 MB" or "Waits its turn · 312 MB" | Cancel | Menu: Download now (only when it waits for Wi-Fi), Cancel download |
| Downloading | "128 of 312 MB" | A ring with the share done and Pause in it | Menu: Pause, Cancel download |
| Paused | "Paused · 128 of 312 MB" | The ring, grey, with Resume in it | Menu: Resume, Cancel download |
| Checking | "Checking the download…" | A turning ring | Nothing |
| On the phone | "312 MB · October 2026" (the month of its map data) | Menu: Show on map, Delete | Shows it on the map |
| Update waits | "Update · 318 MB" (what the update fetches) | Menu: Update, Show on map, Delete | Shows it on the map |
| Failed | "Failed:" and the reason, in red | Try again | Menu: Try again, Cancel download |
| On the phone, its update failed | "Update failed:" and the reason, in red | Menu: Try the update again, Show on map, Delete | Shows it on the map |

With TalkBack the row says its name, its state and its line, and each button its action with the
region's name ("Download Zürich", "Pause the download of Zürich").

## Downloading a region

- The list of regions (`regions.json`) comes from the [Offline regions](settings-and-servers.md#server-lists)
  server list. It is fetched when Offline maps opens and the phone has none or it is a day old, and
  kept on the phone, so the page works without a connection.
- The list is taken only when it is signed with the app's key (the update feed's key) and names its
  type; a list older than the one kept is not taken. **Try again** fetches it when it could not be.
- A region is the files the list names for it: its map, and its land cover where the list has one.
  The first region also brings the map of the whole world at zoom 0 to 6 (34 MB), which draws
  around the regions; the world's land cover is not downloaded.
- A row's month is that of the region's OpenStreetMap data, which the list names for each region
  (Geofabrik makes each region's extract on its own day).
- One region downloads at a time; the others wait their turn.
- Each file is asked for beside each https address of the server list first (a mirror), then at the
  address the list names. A server whose file has another size is passed over, and one that sent a
  damaged file is asked last.
- A download that stops (a pause, a lost connection, the app closed, the phone restarted) goes on
  from the bytes already on the phone, with a range request.
- Each file is checked against the list's size and SHA-256 before it is moved into place. A file
  that does not match is deleted.
- A try that fails is tried again after 5 and 20 seconds. After 3 tries in a row that fetched
  nothing the row shows Failed with the reason; a try that fetched something starts the count again. A try that ends because the connection went is not
  counted: the download waits for a connection.
- Before a download starts, the phone must have room for it, the downloads already waiting and
  20 MB more. If not, a snackbar names both sizes: "Sweden needs 1.2 GB, and this phone has 640 MB
  free." A download that runs out of room later fails at once.
- If the world map fails, the next region you download, resume or update starts it again.
- A download on its way (waiting, paused or failed) takes the files a newer list names, keeping
  what was fetched of a file that did not change, so Try again fetches what the server has now.
- Cancel download removes what was fetched. Delete removes the region's files; with the last region
  the world map goes too.

### Wi-Fi and mobile data

- With **Download on Wi-Fi only** on, a download started on mobile data asks: **Wait for Wi-Fi** or
  **Download now**. Download all and Update ask the same.
- A download waiting for Wi-Fi starts when the phone is on a network Android does not count as
  metered, and goes back to waiting when the phone leaves it.
- With the switch off, downloads use any network.

### With the app closed

While downloads wait or run, the app keeps an Android job that starts it when the phone has the
network they need (any network for one the user said "Download now" for, else one without a data
cap), also after the phone restarts. The job lasts while a download runs; Android may stop it after
some minutes, and the next run goes on where it stopped.

### Updates

A region's files changed when the list names them with another SHA-256. Then:

- An update's row counts only what it fetches ("12 of 40 MB"); a file kind the newer list no longer
  has is deleted when the update ends.
- On a network without a data cap, the app fetches only the changed files by itself, on the first
  start a day after it last fetched the list (while regions are on the phone, 30 s after the start)
  and when Offline maps opens. A changed file replaces the old one once it is checked.
- On mobile data nothing starts by itself: the row shows "Update · size" until you tap Update, or
  the phone is on Wi-Fi.
- An update the app began by itself never uses mobile data, whatever the Wi-Fi switch says.

## Where regions are kept

In `regions/` of the app's no-backup folder: the list of regions as signed, what is on the phone and
what downloads (`regions.json`), the files, and the parts being downloaded (`.part`). A region kept
on the SD card has its files in the app's own folder there; with the card out, the region stays
listed. Android deletes both folders with the app.

## Custom areas

### Downloading an area

**Custom area** opens a frame over the map. The map in the frame downloads in the style on
screen and in the other theme's style of the same server, so it shows light and dark without a
connection. The two styles download one after the other, so the tiles they share are fetched once.

Limits for one download (OpenFreeMap's terms for offline downloads, applied to every map server):

| Limit | Value |
| --- | --- |
| Tiles | at most 3,000 (zoom 0 to 14) |
| Size | at most 50 MB of tiles |
| Parallel requests | at most 4 at a time |
| User-Agent | the app's |

The picker refuses a larger area, and a download that grows past the limit stops.

For an area that fits, the picker's card also says how much space the phone has free, for example
"12.3 GB free on this phone." The line stays while the map moves. Under 100 MB (the tiles of two
styles at the 50 MB limit; fonts and the place index come on top) it turns red and says a download
may not fit: "Only 40.0 MB free on this phone, less than a download may take. Free some space first."
Download still works then, as two styles that share their tiles take less. The free space is read
each time the picker opens, on the volume of the map database.

### The list of areas

The areas are listed under **Custom areas** on Offline maps.

- Each area shows its progress and what it takes on the phone, also while its download is paused
  or stopped ("Paused · 64% · 9.1 MB"); a paused update names no size. Progress shows at most 99 %
  until the area reads "Ready".
- A download that was paused, or that was running when the app was closed, resumes from where it
  stopped. Its bar stays where it stopped. A paused update shows no bar, as MapLibre may count it
  complete.
- Tapping an area goes back to the map and frames the area, under the search bar and above the
  map's credits, or above a track's card when a track is open. Search and an open place close. TalkBack names the tap "Show on map". An area whose
  bounds MapLibre lost takes no tap.
- An area can be deleted.

### Keeping areas up to date

20 seconds after the start and then every 30 minutes, the app walks each ready area again.

- When nothing changed, the walk costs no request.
- When the map server has moved its tiles to a new release (OpenFreeMap does with each one), the
  area downloads again at the new addresses, within the same limits, and shows "Updating".
- Once a walk shows "Updating", the area stays so until the walk of its last style is complete.

#### Freeing the old release's tiles

MapLibre keeps every tile a pack ever stored linked to it. So once an update has walked every
style, the app makes a new pack of each style from the tiles now on the phone (without fetching them
again) and deletes the old one. The old release's tiles then drop to MapLibre's map cache, whose
least used tiles go once it is over its size limit, instead of staying with the area until it is
deleted. A new pack left by an app closed in between is deleted, or takes the old one's place, at
the next check.

#### Mobile data and paused updates

Google Maps and OsmAnd update offline maps on Wi-Fi, and so does this app:

- On a network Android counts as metered, the walk stops after 10 seconds when it finds a new
  release.
- An update begun on Wi-Fi stops within 10 seconds of the phone moving to a metered network.
- A moment without a network does not stop a walk already downloading. A walk that finds a new
  release without a network stops there, as on mobile data.
- An update the user resumed goes on on any network.

An update that stops before it finishes leaves the area marked "Update paused". (MapLibre would call
it complete, as it counts the old release's tiles too.) **Resume** goes on with it, and so does the
next check on Wi-Fi, unless the user paused it since the app started.

An area marked so before the check found new data (the app was closed in the walk's first seconds)
is walked on mobile data too: it is Ready again when nothing changed.

### Where the map data is kept

MapLibre keeps the offline maps and the map cache in one database in the no-backup folder
(`maplibre.db`).

When the phone has a network but the map server cannot be reached, an offline area's style stays
drawn from its cached copy, even once the copy has expired (OpenFreeMap's expires a day after it was
fetched). It does not fail and move on to the next server, whose tiles are not on the phone. Any
other style still hands over to the next server.

## Pubky places of an area

The map's Pubky places of each area (the places people referenced on Pubky) are fetched from Pinakes
as soon as the area is in the list.

- At most 10,000 per area.
- Fetched again once a day on a network Android does not count as metered.
- When Pinakes cannot be reached, the map shows them in the downloaded areas.

Their Tags and counts come from Nexus with them:

- No viewer, at most 20 requests of 100 links per area.
- When Nexus did not answer, only Nexus is asked again, every 15 minutes, and the old Tags keep their
  date.
- When Nexus cannot be reached, a place page shows them (if newer than the Tags in the page's kept copy) with
  the date they were fetched, also for a place never opened before.

These requests tell Pinakes which areas are downloaded (the area widened to a 1/16° grid) and Nexus
which places are in them, also while you look elsewhere. See [Privacy](privacy.md).

The places and their Tags are kept in `offline-pubky-places.db` (no-backup folder). The map's
places layer reads it when every Pinakes server fails, and a place page when every Nexus server
does.

## Search without a connection

Each area's named places are indexed for offline search. See
[Search without a connection](search.md#search-without-a-connection).

## Place details without a connection

Once an area is listed, the app asks the Overpass list for the OpenStreetMap details of its named
places: opening hours, phone, website, email, wheelchair access, cuisine, operator, floor and bitcoin
payments (the tags a place page shows).

How the query works:

- It covers the area's whole zoom-14 tiles, which is what its map and place index hold.
- It is one query that answers only those tags as CSV (a few MB for the largest area one download
  may take) and ends with an end line.
- An answer a server cut off goes to the next server, and so does an empty one. A server may hold
  one region only: the first default, dresel.systems, holds Europe.
- An area is kept with no details only when every server answered it empty.
- Each Overpass server learns which areas you keep.

How the details are kept:

- By element in `offline-places.db`, apart from the places read from the tiles.
- Fetched again after a week on a network Android does not count as metered, one area at a time and
  10 s apart.
- Deleted with the area.
- An area that fails is asked again after 30 minutes, then twice as long after each failure, up to a
  day.

How a place page uses them:

- A page whose Pinakes card has no OSM details shows the details kept for its element. This is when
  no card could be loaded, Pinakes has none for the place, or its card brings none.
- The offline note then says when they were fetched.
- A card with OSM details shows only its own.

Search results use the kept opening hours too (see [Search](search.md#results)).

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `offline/OfflineMaps.kt`, `offline/MapLibrePackStore.kt`, `offline/OfflineMapResources.kt`:
  downloads, update checks, pack replacement, request limits and cached styles.
- `offline/OfflineMapsScreen.kt`, `map/AreaPicker.kt`: the list and the picker.
- `offline/OfflinePubkyPlaces.kt`: Pubky places and Tags of each area.
- `offline/OfflinePlaceDetails.kt`: OSM details from Overpass (`OverpassPlaceDetails`).
- `offline/OfflinePlaceIndexer.kt`, `offline/OfflinePlaceIndex.kt`: the offline search index.
- `offline/regions/RegionManifest.kt`, `offline/regions/RegionCatalog.kt`: reading and checking the
  signed list of regions, and keeping it.
- `offline/regions/RegionDownloads.kt`, `offline/regions/RegionHttp.kt`, `offline/regions/Regions.kt`:
  downloads, checks, updates and deletes; `androidApp/.../RegionDownloadsJob.kt`: the job that goes on
  with them with the app closed.
- `offline/regions/RegionRows.kt`, `offline/regions/RegionViews.kt`, `offline/OfflineMapsScreen.kt`
  (`RegionPageScreen`): the page, the region pages and the rows.
- `offline/regions/PmtilesArchive.kt`, `offline/LocalMapFiles.kt`: reading a region pack and
  answering the map from files on the phone. The map does not draw downloaded regions yet; see
  [Offline regions](../design/offline-regions.md).

## Decisions

[Offline](../decisions/offline.md)
