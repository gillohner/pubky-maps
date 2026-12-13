# Offline maps

You can download areas of the map to use without a connection. A downloaded area keeps its map in
light and dark, a search index of its named places, the OpenStreetMap details of those places, and
the Pubky places in it with their Tags.

## What you can do

- Open Settings → Offline maps → **Download an area** and frame the area on the map.
- Watch each area's progress and size in the list; pause, resume and delete areas.
- Tap an area in the list to see it on the map.
- Use the map, [search](search.md#search-without-a-connection) and
  [place pages](places.md) of downloaded areas without a connection.

## Downloading an area

**Download an area** opens a frame over the map. The map in the frame downloads in the style on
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

## The list of areas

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

## Keeping areas up to date

20 seconds after the start and then every 30 minutes, the app walks each ready area again.

- When nothing changed, the walk costs no request.
- When the map server has moved its tiles to a new release (OpenFreeMap does with each one), the
  area downloads again at the new addresses, within the same limits, and shows "Updating".
- Once a walk shows "Updating", the area stays so until the walk of its last style is complete.

### Freeing the old release's tiles

MapLibre keeps every tile a pack ever stored linked to it. So once an update has walked every
style, the app makes a new pack of each style from the tiles now on the phone (without fetching them
again) and deletes the old one. The old release's tiles then drop to MapLibre's map cache, whose
least used tiles go once it is over its size limit, instead of staying with the area until it is
deleted. A new pack left by an app closed in between is deleted, or takes the old one's place, at
the next check.

### Mobile data and paused updates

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

## Where the map data is kept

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
- `offline/regions/PmtilesArchive.kt`, `offline/LocalMapFiles.kt`: reading a region pack and
  answering the map from files on the phone. No screen uses them yet; see
  [Offline regions](../design/offline-regions.md).

## Decisions

[Offline](../decisions/offline.md)
