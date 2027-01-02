# Offline maps

You can download whole regions (a country, or a part of a large one) and use them in **Offline
mode**, where the app uses only what is on the phone. The online map stays the normal map: with
Offline mode off it draws, searches and routes online as before, and falls back to your regions by
itself only when the phone has no connection. A region brings its map and its search file: every
named place, the addresses, and the details a place page shows. Small custom areas of the map can
be downloaded too; a custom area keeps its map in light and dark, a search index of its named
places, the OpenStreetMap details of those places, and the Pubky places in it with their Tags.

## What you can do

- Open Settings → Offline maps, pick a continent and a country (and, for a large country, a part
  of it), and download it; or search the regions by name.
- Watch each download's progress, pause, resume or cancel it; delete a region (it asks first).
- Download only on Wi-Fi (the default), or also on mobile data.
- Update a region when a newer build of it is out; on Wi-Fi it updates by itself.
- Tap a region or an area on the phone to see it on the map.
- **Custom area**, the page's last row, frames a small area on the map.
- Switch **Offline mode** on: on Offline maps, or in the sheet of the offline icon in the search
  bar.
- In Offline mode or without a connection, see the map of your regions at every zoom, and
  "Download Zürich · 180 MB" where the map shows a region that is not on the phone.
- Search a downloaded region without a connection: places, streets, addresses by street and
  house number, and kinds of place ([Search](search.md#search-without-a-connection)).
- Open a place of a downloaded region and see its opening hours, phone and website without a
  connection ([Place details](#place-details-without-a-connection)).
- Use the map, search and [place pages](places.md) of downloaded custom areas without a connection.
- See drinking water, toilets, shelters and picnic sites of your regions and areas without a
  connection ([Outdoor essentials](map.md#outdoor-essentials)), and see wheelchair access,
  vegan options, motorhome details and bitcoin acceptance for their named places ([Wheelchair access](map.md#wheelchair-access),
  [Vegan](map.md#vegan), [Motorhomes](map.md#motorhomes), [Bitcoin](map.md#bitcoin)).

## Offline mode

Offline mode is a switch, off by default: "Use only what is on this phone: the map, search and
place details of your regions." It is one setting in two places: the first row of Offline maps and
the sheet of the offline icon.

While it is on:

- The map draws only the downloaded regions, in their own style (below).
- The app asks no server for the map, search, places, routes, map notes or place details: each of
  these clients refuses a request before it leaves the phone, and the map's resource provider
  answers every map request as a failed connection, so MapLibre's own client asks nothing either.
  Search answers from what is on the phone. Opened map links read only the shared link text without
  building the core or asking Pinakes, and a short link shows `"Short links need a connection"`
  (retried automatically while its sheet stays open when Offline mode is switched off). A
  route is asked of no server: the route sheet says
  "Routes need a connection" with **Turn off Offline mode**, which switches the mode off and asks
  for the route again.
- The app looks for no app update by itself.
- Regions still download when you start them, and update by themselves on Wi-Fi; a custom area you
  frame still downloads.

Sign-in, your Tags, Posts and Bookmarks, typed posts' homeserver reads and Pubky Ring go through
the Rust core, which Offline mode does not hold back. A map note waits in the outbox, as without a
connection.

### On the map

- Offline mode and a phone without a connection look the same: a `cloud_off` icon in the search
  bar, before You, and the hint "Search offline". There is no banner, and the list of
  missing services does not show (the icon says it once). Without a connection is the map's one
  state ([Map](map.md#controls)); the region downloads read the same network, with whether it is
  metered.
- A tap on the icon opens a sheet over a shaded map, as Map data does (it closes Layers if that is open): "Offline mode is on"
  (or "No connection: showing your regions"), the Offline mode switch (which moves under its text at the end when the column beside the icon and switch cannot fit `"Offline mode"` or a word of the line, as on a 280 dp split screen at 200 % font) and **Offline maps**.

### The map's style without a network

- Where a custom area whose map is whole (Ready, or updating a Ready area, also an update that
  paused) and that was downloaded with a map style still in Settings for the current theme has its
  zoom-14 tile box around the map's resting centre—or, when no region or world map is on the phone
  and the map is at zoom 7 or closer, touches the visible map—the online styles come first, then
  the regions' style, in Offline mode, and without a connection or online when regions are on the phone:
  the area draws from its style's kept copy and its tiles in MapLibre's database. In Offline mode
  that copy is answered by the app (no request goes out) and every other online style fails at once.
  Moving off the area switches the style (the map loads once more).
- Elsewhere in Offline mode the map's style list is only the regions' style.
- Online with regions on the phone, the regions' style is the last entry of the list: when every
  online style fails, the map draws the regions.
- Without a connection (Android reports no network) and with regions on the phone, the regions'
  style comes first: an online style's cached copy would otherwise draw with no tiles.
- Without regions on the phone nothing changes.

### The regions' style

The regions' tiles are OpenMapTiles, the schema of the first online style, so the regions are drawn
with OpenFreeMap Liberty (light) and Dark, bundled with the app with their sprite and the Noto Sans
glyphs of Europe's scripts (Latin, Greek, Cyrillic, Armenian, Georgian, Hebrew, Arabic letters):

- Every source, the sprite and the glyphs name `https://regions.pubky-maps.invalid/`, which the app
  answers itself and which never resolves.
- A tile comes from the region on the phone that holds it. At a border both neighbours hold the
  tile, each with its own side; the region whose polygon holds the tile's centre answers. A tile no
  region holds is empty.
- The world map (zoom 0 to 6, Shortbread tiles cut by VersaTiles, drawn larger beyond zoom 6) draws
  under the regions: ocean, water, country borders, capitals and cities.
- The style's sources are `volatile`: MapLibre keeps none of their tiles in its map cache, so an
  updated region shows at once.
- Labels in Chinese, Japanese and Korean, and Arabic labels that need its presentation forms, are
  left out: their glyphs are not bundled.
- A region in another schema (the first VersaTiles builds) is listed but not drawn until it updates;
  the map says "No map of this area on this phone" there.

### The download chip

In Offline mode or without a connection, once the map rests at zoom 7 or closer, the notice under
the search bar names the smallest region around the map's centre (the list's boundaries file):

| State | Notice | A tap |
| --- | --- | --- |
| Not on the phone | "Download Zürich · 180 MB" | Downloads, with the mobile-data question of a row |
| Waiting | "Zürich waits for Wi-Fi" or "for a connection" | Opens Offline maps |
| Downloading or paused | "Zürich · 42 %" or "Zürich · paused at 42 %" | Opens Offline maps |
| Failed | "Zürich: the download failed" | Opens Offline maps |
| Done | "Zürich is ready", for 2 s | |

- A swipe to the side (TalkBack: Dismiss) puts "Download …" away for that region until the app
  starts again. The waiting, progress, failed and ready chips answer a download you started and do
  not go with a swipe.
- The chip is the map's notice ([Map](map.md#notices)): one at a time, after "The map could not load"
  and "No map of this area on this phone" and before every other notice. Both stay visible while you
  move or tap the map.
- Where the phone has no map and no region can be offered (no list or boundaries yet, out at sea
  with no world map, a dismissed chip, further out than zoom 7 with nothing downloaded), the notice
  says "No map of this area on this phone"; a tap opens Offline maps. Without a connection, a map
  whose online styles failed says the same, and loads again by itself once the connection is back.
- A region on the phone, or a whole custom area's zoom-14 tile box (its style still in Settings,
  as above), that holds the centre draws the map: no notice. A custom area that only reaches into the view, at an edge, at a corner or on both
  sides of the centre, may still draw its map there, but the notice says what the phone holds at
  the centre: "No map of this area on this phone", or the chip and download state of the region
  there.
- The chip's Download does what a row's Download does: the mobile-data question, and a snackbar
  naming both sizes when the phone has no room (in place of any other snackbar).
- A sheet raised over the chip covers it, and TalkBack does not reach it there.
- The boundaries file is downloaded with the list (on any network, 0.6 MB for Europe), asked for
  beside each address of the Offline regions list first (skipping another release of the same
  GitHub repository), then at the list's own address, checked by
  its SHA-256 and kept beside the regions. A failure is tried again after 30 s, the wait doubling up
  to 10 minutes, six tries in all; the network's return, a new list or opening Offline maps tries
  again after that.
- Online with Offline mode off, the map never shows the chip.
## The Offline maps page

From top to bottom:

1. **Offline mode** (see above), **Download on Wi-Fi only** (on by default). On a phone with an SD card in it, also **Keep new
   regions on the SD card**; regions already downloaded stay where they are.
2. **On this phone · 1.4 GB**: the size of everything downloaded, then the regions being downloaded
   (in the order they download) and the regions on the phone (by name), each with its country.
   **Update all · 351 MB** shows when updates wait. Then **Custom areas**, shown only when there are
   any.
3. **All regions**: the continents. A tap opens a page of its countries, and a country with parts a
   page of its parts. A page with regions left to download has **Download all · 3 regions · 1.2 GB**
   in its menu.
4. **Custom area**, "Frame a small area on the map (up to 50 MB)", which opens the area picker. It
   ends in nothing: it opens the map, not a page.

The search icon in the bar searches every region by name: each word you type must start a word of
the name, without regard to accents or case ("thu" finds Thüringen, "ba wu" Baden-Württemberg). At
large fonts or on narrow split screens the empty `"Search regions"` hint wraps instead of clipping. A result
names its country. A clear button clears the text without closing search; Back closes the search.

### A region's row

Two lines and one control at the end. The line names the state and the size once; when it wraps at
a large font the dot stays at the end of a line, so no line starts with "·" (also on custom areas'
rows, the On this phone header, Update all, Download all and the notice on the map).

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
- A region is the files the list names for it: its map, its search file where the list has one
  (the builds from December 2026 on), its Overture places file where the list has one, its land
  cover where the list has one, and its passenger transit layer where the list has one. A region downloaded from an earlier list gets its search and
  Overture files as an update.
  The first region also brings the map of the whole world at zoom 0 to 6 (34 MB), which draws
  around the regions; the world's land cover is not downloaded.
- A row's month is that of the region's OpenStreetMap data, which the list names for each region
  (Geofabrik makes each region's extract on its own day).
- One region downloads at a time; the others wait their turn.
- Each file is asked for beside each https address of the server list first (a mirror, skipping
  another release of the same GitHub repository), then at the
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
- A download not finished yet (waiting, running, paused or failed) takes the files a newer list
  names: a running one stops and starts again with them, keeping what was fetched of a file that
  did not change, so Try again fetches what the server has now.
- Cancel download removes what was fetched. Delete removes the region's files; with the last region
  the world map goes too.

### Wi-Fi and mobile data

- With **Download on Wi-Fi only** on, a download started on mobile data asks: **Wait for Wi-Fi** or
  **Download now**. Download all and Update ask the same. Both the mobile-data question and region
  or custom-area delete dialogs scroll their body when height is short (such as in landscape at
  200 % font) so the buttons stay reachable.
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

The picker refuses a larger area, and a download that grows past the limit stops. **Cancel** and
**Download** sit side by side and wrap cleanly onto two rows on narrow screens at large fonts.

For an area that fits, the picker's card also says how much space the phone has free, for example
"12.3 GB free on this phone." The line stays while the map moves. Under 100 MB (the tiles of two
styles at the 50 MB limit; fonts and the place index come on top) it turns red and says a download
may not fit: "Only 40.0 MB free on this phone, less than a download may take. Free some space first."
Download still works then, as two styles that share their tiles take less. The free space is read
each time the picker opens, on the volume of the map database.

### The list of areas

The areas are listed under **Custom areas** on Offline maps. An area's row is a region's row: two
lines, one control at its end, and the share of a download shown once, as the ring
(`OfflineMapsScreen.kt`). MapLibre does not know an area's whole size ahead, so a download names
what it has fetched so far.

| State | Line | At the end | A tap on the row |
| --- | --- | --- | --- |
| Downloading | "6.3 MB so far"; "Trying again:" and the reason while a server fails | The ring with the share done and Pause in it | Menu: Pause, Cancel download |
| Updating | "Updating · 6.3 MB so far" | The ring with Pause in it | Menu: Pause, Show on map, Delete |
| Paused | "Paused · 9.1 MB so far" | The ring, grey, with Resume in it | Menu: Resume, Cancel download |
| Update paused | "Update paused: parts may be missing offline" | The ring, grey and empty, with Resume in it | Menu: Resume, Show on map, Delete |
| Ready | "18.4 MB · December 2026" (the month of its last update that fetched tiles, else of its download) | Menu: Show on map, Delete | Shows it on the map |
| Stopped at the limit | "Stopped at 50.2 MB: too large for one download", in red | Menu: Show on map, Delete | Shows it on the map |

- Progress stays at most 99 % until the area is Ready. The ring follows a new share with the
  effects spring instead of stepping (`RegionViews.kt`'s `ProgressRing`, the regions' ring too).
- A download that was paused, or that was running when the app was closed, resumes from where it
  stopped, its ring where it stopped. A paused update's ring is empty: MapLibre may count it
  complete.
- **Show on map** goes back to the map and frames the area, under the search bar and above the
  map's credits, or above a track's sheet when a track is open. Search and an open place close.
  TalkBack names the tap "Show on map". An area whose bounds MapLibre lost has no Show on map: a tap
  on its row opens its menu.
- **Cancel download** drops a first download without asking. **Delete** asks first; an update is
  deleted, not cancelled, as it would take the area with it.
- With TalkBack a row says its name, its state with the share the ring shows ("Downloading, 42 %",
  "Paused at 64 %", "On this phone") and its line, and the ring's button its action with the area's
  name ("Pause the download of Bern"). The share is said once, in the state: an area's ring gives
  no range of its own, and a paused update says no share at all. A region's row, whose line names
  the bytes, gets its ring's share as a range while it is known.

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
other style still hands over to the next server. A style held back to check with the server first
(`must-revalidate`) waits at most 3 seconds before an offline area draws its cached copy; any other
style that times out there tries once more with the download timeout before moving on.

## Pubky places of an area

The map's Pubky places of each area (the places people referenced on Pubky) are fetched from Pinakes
as soon as the area is in the list.

- At most 10,000 per area (20 pages of 500; fewer from a Pinakes with smaller pages).
- Fetched again once a day on a network Android does not count as metered.
- When Pinakes cannot be reached, the map shows them in the downloaded areas.

Their Tags and counts come from Nexus with them:

- No viewer, at most 20 requests of 100 links per area.
- When Nexus did not answer, only Nexus is asked again, every 15 minutes, and the old Tags keep their
  date. When Pinakes cannot be reached during a refresh, kept areas that still have no Tags still
  ask Nexus from their kept links.
- When Nexus cannot be reached, a place page shows them (if newer than the Tags in the page's kept copy) with
  the date they were fetched, also for a place never opened before.

These requests tell Pinakes which areas are downloaded (the area widened to a 1/16° grid) and Nexus
which places are in them, also while you look elsewhere. See [Privacy](privacy.md).

The places and their Tags are kept in `offline-pubky-places.db` (no-backup folder). The map's
places layer reads it when every Pinakes server fails, and a place page when every Nexus server
does.

## Search without a connection

A downloaded region is searched through its search file, with its addresses; each custom area's
named places are indexed on the phone. See
[Search without a connection](search.md#search-without-a-connection).

## Place details without a connection

A place page shows the OpenStreetMap details of its place without a connection: opening hours,
phone, website, email, wheelchair access, cuisine, vegan options, operator, floor, fee/payment tags,
EV charging socket counts and power outputs (`socket:*`), fuel types (including `fuel:lpg` and
`fuel:adblue`), and motorhome/camping tags (`motorhome`, `caravans`, `caravan`, `power_supply`,
`water_point`, `drinking_water`, `sanitary_dump_station*`, `maxlength`, `maxheight`, `seasonal`, `toilets`,
`shower`, `dog`, `washing_machine`, `laundry`) are fetched
in custom areas and online, while region search files will add them once region packs are rebuilt
with those keys, alongside bitcoin payments (the tags a place page shows).

### Of a region

A region's search file holds these details for every named element of the region, from the same
OpenStreetMap data as its map. Nothing is fetched for them: no Overpass server is asked about a
region. They are as old as the region's map data, and a page's offline note names that date.

### Of a custom area

Once an area is listed, the app asks the Overpass list for the details of its named places.

How the query works:

- It covers the area's whole zoom-14 tiles, which is what its map and place index hold.
- It keeps the place-details tags together with `wikipedia`, `wikidata` and `wikivoyage` tags (for
  **About** and **Travel guide**) and transit mode tags (`tram`, `light_rail`, `bus`, `trolleybus`,
  `subway`, `train`, `monorail`, `funicular`, `aerialway`, `ferry`) so stops and guides work for
  places without a Pinakes card.
- It is one query that answers only those tags as CSV (up to 32 MiB; the largest 46×46 z14 area
  measured 16,515,295 B in Paris) and ends with an end line.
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

### On a place page

- A page whose Pinakes card has no OSM details shows the details kept for its element. This is when
  no card could be loaded, Pinakes has none for the place, or its card brings none.
- When a region and a custom area both have details of the element, the ones fetched last show: an
  area's Overpass answer of this week before a region's data of last month, and the other way
  round. The two are never mixed.
- The offline note then says when they were fetched (for a region's: the date of its data).
- A card with OSM details shows only its own.

Search results use the kept opening hours too (see [Search](search.md#results)), the
[Wheelchair access](map.md#wheelchair-access), [Vegan](map.md#vegan) and
[Motorhomes](map.md#motorhomes) layers draw the kept
places (with offline water points restricted to vehicle-tagged taps or those within 100 m of a
site or dump station) and tags of your regions and areas when offline or while Overpass cannot
be reached, and the [Bitcoin layer](map.md#bitcoin) draws their kept `currency:XBT`, `payment:lightning`,
`payment:lightning_contactless` and `payment:onchain` places that BTC Map lacks.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `offline/OfflineMaps.kt`, `offline/MapLibrePackStore.kt`, `offline/OfflineMapResources.kt`:
  downloads, update checks, pack replacement, request limits and cached styles.
- `offline/OfflineMapsScreen.kt`, `map/AreaPicker.kt`: the list and the picker.
- `offline/OfflinePubkyPlaces.kt`: Pubky places and Tags of each area.
- `offline/OfflinePlaceDetails.kt`: OSM details from Overpass (`OverpassPlaceDetails`).
- `offline/OfflinePlaceIndexer.kt`, `offline/OfflinePlaceIndex.kt`: the custom areas' search index.
- `offline/regions/RegionSearchFile.kt`, `offline/regions/RegionSearch.kt`: a region's search file
  (places, houses, details, district and town), and regions and areas together;
  `offline/regions/RegionOvertureFile.kt`, `offline/regions/RegionOverture.kt`: a region's Overture
  Maps places file, opened with `offline/regions/AndroidRegionOverture.kt` and
  `offline/regions/AndroidRegionSearch.kt`.
- `offline/regions/RegionManifest.kt`, `offline/regions/RegionCatalog.kt`: reading and checking the
  signed list of regions, and keeping it.
- `offline/regions/RegionDownloads.kt`, `offline/regions/RegionHttp.kt`, `offline/regions/Regions.kt`:
  downloads, checks, updates and deletes; `androidApp/.../RegionDownloadsJob.kt`: the job that goes on
  with them with the app closed.
- `offline/regions/RegionRows.kt`, `offline/regions/RegionViews.kt`, `offline/OfflineMapsScreen.kt`
  (`RegionPageScreen`): the page, the region pages and the rows.
- `offline/regions/PmtilesArchive.kt`, `offline/regions/RemotePmtilesArchive.kt`,
  `offline/LocalMapFiles.kt`: reading a region pack (`openmaptiles`, `landcover`, and `transit`)
  from the phone and streaming remote `.transit.pmtiles` via HTTP `Range` requests online;
  `offline/regions/RegionMapFiles.kt`: the regions' style, sprite, glyphs
  (`androidApp/src/main/assets/regions/`, written by `scripts/regions/regions_style.py`), tiles,
  and transit vector routing.
- `net/OfflineMode.kt`: Offline mode and the gate of the services' clients.
- `offline/regions/RegionBoundaries.kt`, `offline/regions/RegionNotice.kt`, `map/MapRegions.kt`:
  the region around a point, the notice on the map, the offline sheet and switch.

## Decisions

[Offline](../decisions/offline.md)
