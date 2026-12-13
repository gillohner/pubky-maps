# Decisions: offline maps

Format and how to add one: [README](README.md). Offline search is in [Search](search.md#offline-search).

## Downloads

- 2026-11-26 **Offline maps are user-picked areas (a frame over the map, as Google Maps) downloaded as MapLibre offline packs from the configured style servers, not region packs.** Region packs need tile hosting of our own, and OpenFreeMap's terms allow user-started downloads of up to 3,000 tiles and 50 MB each.
- 2026-11-26 **OpenFreeMap's limits (3,000 tiles, 50 MB, 4 parallel requests, the app's User-Agent) apply to every map server; the picker counts the vector tiles of zoom 0-14 and leaves 100 tiles for low-zoom sources; a download past a limit stops.** The tile count of other sources is known only while downloading.
- 2026-11-26 **The 4-request cap is a MapLibre resource provider (Ktor, the app's User-Agent) that takes every request only while a download this process started runs.** MapLibre's client sends up to 20 at once and cannot tell a download's requests apart.
- 2026-11-26 **An area downloads in the style on screen and the other theme's style, as one row, one style after the other.** A phone that switches to dark at night offline must still have a map, and two packs in flight fetched their shared tiles twice.
- 2026-11-26 **The other theme's style is the entry at the same place in its list as the style on screen.** The default lists keep one provider per place, so an area taken on VersaTiles is VersaTiles in both themes.
- 2026-11-26 **MapLibre's database (map cache and offline maps) lives in `no_backup/maplibre.db`, and the old cache file is deleted.** Android empties the cache folder when storage runs low, and offline maps must survive that; they are large and can be downloaded again.
- 2026-11-26 **A new area is named after the most important place the map labels in the frame (city before town before village and so on), else "Map around <centre>".** Rows of coordinates cannot be told apart; the name is read from the drawn map, so it works offline and needs no server. (Replaces: always "Map around <centre>".)
- 2026-12-04 **The area picker names the phone's free space for an area that fits, and under 100 MB (the tiles of two styles at the 50 MB limit) warns in red that a download may not fit, with Download still on.** The app cannot tell an area's size before downloading it, but free space tells you whether a download can fit, as Google Maps names it; Download stays on because two styles that share tiles take far less.
- 2026-11-26 **After Download, the Offline maps page opens to show the progress.** Google Maps does the same, and the progress is what you want to see next.
- 2026-11-26 **The download client is made by the first request, not at app start.** The provider only loads requests while a download runs, and start time is not lost in `onCreate`.
- 2026-12-03 **A tap on an area's row in Offline maps goes back to the map and frames that area (search and an open place close), above a track's card when one is open; its buttons keep their taps, and a row whose area MapLibre lost takes none.** Google Maps (View), CoMaps (Show on map) and OsmAnd all open a downloaded map on the map; before, the row did nothing and the user had to find the area by hand. The map only moves, as in CoMaps and OsmAnd, without an outline of the area: the frame fills the map.

## Updates

- 2026-11-26 **Ready areas are kept current by walking their packs again, 20 s after start and every 30 minutes, one style after the other.** MapLibre's walk fetches only missing resources: free when nothing changed, a download at the new addresses after an OpenFreeMap release. 20 s, not 1 minute, because the online map replaces the style data as soon as it loads, and a phone going offline in between would keep an area without tiles.
- 2026-11-26 **Each pack is set inactive once complete.** MapLibre ignores a resume of an active pack, so the 30-minute check would walk nothing.
- 2026-11-26 **A check marks each pack it walks before the walk and unmarks it when complete; an area with a marked pack is "Update paused", never Ready.** MapLibre reports a paused pack complete when the old release's tiles reach the new count, so only the app's mark says whether the update finished.
- 2026-11-26 **A check goes on with an unfinished update by itself unless the user paused it in this run.** The area lacks tiles offline until it finishes, while a pause is the user's wish for now.
- 2026-11-26 **On a metered network, a check walks each ready area but pauses a walk still downloading after 10 s ("Update paused"); an area marked paused is probed there only when no pack knows of new data.** Google Maps and OsmAnd update offline maps on Wi-Fi, a phone on mobile data must not keep a broken area labelled Ready, and probing known new data every 30 minutes would download the release in slices. (Replaces: no checks on metered networks.)
- 2026-11-26 **An update begun on Wi-Fi checks Android's metered flag every 5 s and pauses on a metered network; an update the user resumed goes on on any network.** A phone leaving Wi-Fi otherwise fetched the whole release on mobile data unasked.
- 2026-11-26 **A check that finds a new release without a network pauses there, while a Wi-Fi blip during a running update only waits.** A check begun offline would otherwise say "Updating" for hours and hold back the place reads.
- 2026-11-26 **An area whose check fetched new data shows "Updating" (at most 99 %) until the check's walks end.** MapLibre reports the next pack complete from before its walk for about 10 s, and the row showed a Resume that did nothing.
- 2026-12-01 **An area that is not Ready shows at most 99 %.** A pack MapLibre has not reported complete can still count every resource done, so an area could read "Paused at 100 %".
- 2026-11-30 **A paused download keeps its progress bar where it stopped; a paused update shows none.** Google Play and Android's download lists do the same, and MapLibre may count an update's pack complete.
- 2026-12-03 **A paused or stopped download's row names its size ("Paused · 64% · 9.1 MB", "Stopped · 49.8 MB"), as Ready and Downloading rows do; a paused update's row names none.** It takes room on the phone too, and Google Maps and OsmAnd name each map's size whatever its state; with the same line as "Downloading", a pause changes only its first word. A paused update's count is only the new release's tiles fetched so far, while the old release's are still on the phone, so any size would be too small.

## Freeing old tiles

- 2026-11-26 **After an update that walked every style and stored new data, each pack is replaced by a new pack of the same definition that links the tiles already there (no request), and the old one is deleted.** MapLibre links every tile a pack ever stored to it, so each OpenFreeMap release added up to 50 MB per area until the area was deleted. All styles are replaced, as a style sharing the new tiles keeps the old ones linked too. (Replaces: old tiles stay linked until the area is deleted.)
- 2026-11-26 **A pack being made is marked "replacing" and left out of the area while the old pack exists; a leftover is deleted or unmarked at the next check.** The two steps cannot be one MapLibre write, and the list must never show an area twice, lose it, or keep the old tiles for good.
- 2026-11-27 **A check checks an area right after its leftover's settle ends, and an update skips replacing a style that still has a leftover.** A settle the store kept refusing left the area without updates for the whole run.

## Styles without a connection

- 2026-11-27 **While a download or check runs, a map request with a fresh cached copy is answered from the cache.** MapLibre hands a provider every request at once, so a map made during a walk asked again for its cached style and an unreachable server failed it, which showed a blank map.
- 2026-11-27 **The provider takes every style request and, when an offline area's style cannot be fetched (no connection, timeout, 5xx, 429), keeps MapLibre's cached copy even once expired; any other style, a 404 or a request without a copy still fails.** An error moved the map to the next server's style, whose tiles are not in the packs: a blank map a day after a download. Keeping every cached style would pin online users to a dead server.

## Pubky places of an area

- 2026-11-26 **An area's Pubky places are fetched as soon as it is listed, on any network, and again after a day only on an unmetered network.** You just asked for that area offline, the list is small, and later refreshes should not spend mobile data.
- 2026-11-26 **The box asked is the area widened to the 1/16° grid; requests go at most one every 1.5 s, and a sync stops at its second Pinakes failure, failing areas last.** A 429 puts the Pinakes server on hold for the map and search too, and one refused area must not block the others.
- 2026-11-26 **When Pinakes fails, the map shows kept places only where a kept area overlaps the asked view, and still reports Pinakes missing.** The kept list can be a day old.
- 2026-11-26 **The kept places live in their own `offline-pubky-places.db`, not `place-cache.db`.** They can be fetched again with no loss and need no migration of the place cache.
- 2026-11-26 **The kept places also keep Nexus' Tags and counts (no viewer, at most 20 requests per area); Posts and photos are not kept.** A place in a downloaded area should show its Tags offline also when never opened, while a daily refresh stays small; Posts need one request per place.
- 2026-11-26 **When Nexus fails, the places and their old Tags stay with their own date, and only Nexus is asked again every 15 minutes; a sync stops asking Nexus only at its second failure.** Asking Pinakes again each time while Nexus is blocked would cost thousands of requests a day, and Nexus being down must not hold back the pins.
- 2026-11-26 **A page shows kept Tags only if fetched after its own copy, and names the older date in its offline note.** The page should not claim fresher data than it shows.

## Place details

- 2026-11-26 **Offline place details come from Overpass (ovp.dresel.systems, overpass-api.de, overpass.private.coffee); VK Maps' instance is left out.** It is the only public keyless source of OSM tags by area, and VK's instance would learn which areas you keep.
- 2026-11-26 **One query per area answers only the tags the page shows, as CSV with a final end line.** JSON is 5-6 times larger, and a timed-out CSV answer is a 200 with no error, so the end line is the only completeness signal.
- 2026-11-26 **Details are fetched once at listing on any network, again after 7 days on unmetered, one area at a time 10 s apart.** Hours and phones change slowly, and the public instances are shared.
- 2026-11-26 **Details come from Overpass by area, not from a search file built with the map, because the app's maps are third-party vector tiles without hours or phones.** When the app gets its own region extracts, the details move into them.
- 2026-11-26 **An empty Overpass answer hands over to the next server; an area is kept empty only when every server answered empty.** The first server holds Europe only and answers a complete empty result elsewhere.
- 2026-11-26 **A failing area backs off from 30 minutes, doubling up to a day.** A query no server can answer would otherwise load shared public servers 48 times a day.
- 2026-11-26 **Overpass failures do not go into `ServiceHealth`.** No feature on screen is missing when it fails: pages show what is kept.
- 2026-11-27 **Kept details show whenever the card brings none; a card with details wins as a whole. The query covers the area's whole zoom-14 tiles.** Pinakes gives today's OSM cards no facts, and mixing two sources per field would show combinations neither has. (Replaces: kept details only when no card loaded.)

## District and town

- 2026-11-26 **An offline place's district and town come from the area's own place labels, nearest of each weighted by a reach per kind (city 12 km, town 5 km, village 2 km, suburb 2.5 km and so on); a street address from Photon or the card replaces them.** The tiles carry no boundaries or addresses, and weighting keeps a city's suburbs named after the city.
- 2026-11-26 **Shortbread's `capital` and `state_capital` are stored as cities.** The rest of the app knows only city, town and village; a small capital then reaches as far as a city where nothing nearer does.
- 2026-11-26 **A place page with no address takes its district and town from the offline index (the element's stored ones, else the labels around its point) when an indexed place lies within 500 m; three indexes keep the lookup under 1 ms.** Offline, a tapped place showed only its coordinates, twice.

## Offline mode and region screens

These lines decide the screens of [the redesign](../design/redesign.md#offline-mode-and-regions);
they are built with the region downloads.

- 2026-12-13 **The online map stays the default. Offline mode is one switch in three places (a row of the map's Layers sheet, the first row of Settings → Offline maps, and the sheet the map's offline icon opens) that makes the app use only what is on the phone; without a connection the app falls back to the downloaded regions by itself.** Region downloads are for travelling without a connection, not a reason to take the live map, search and routes from someone who is online. The Layers sheet is where the map's own choices are, so the mode is one tap from the map while online too; the offline icon shows only once the mode is on or the connection is gone.
- 2026-12-13 **Offline mode and a phone without a connection show on the map as one `cloud_off` icon in the search bar and the hint "Search offline", not as a banner.** The state lasts for hours, and a banner that long is clutter; the icon is where search, the thing that changes most, starts.
- 2026-12-13 **"Download <Region> · size" shows on the map only in Offline mode or without a connection, from zoom 7, when the region around the map's centre is not on the phone, in the one notice place.** Online, the map draws without it, so the prompt would be an advert; Organic Maps shows its prompt from zoom 10, where its world map ends.
- 2026-12-13 **The region list is pages (continent, then country, then region), not an expanding tree, with search in the bar.** Three levels of indents do not fit a phone, and Organic Maps and CoMaps drill down the same way.
- 2026-12-13 **A region's row has two lines and one control at its end: a download button, a progress ring that pauses and resumes, or a menu; progress shows once, and a tap on an unfinished download's row opens its menu (Cancel download).** Today's area row has four heights, shows the percent as text and as a bar, and has up to three tap targets.
- 2026-12-13 **A region download that failed three times shows "Failed" with its reason and Try again.** An area's download retries without end under "Downloading", so a download that can never finish (no room, a file that is gone) looks alive.
- 2026-12-13 **The square picker stays as "Custom area", the last row of Offline maps, and its areas are listed as Custom areas.** It needs no region pack, so it works with any map server of the list and where no region exists; areas already on phones keep working.
- 2026-12-13 **In Offline mode the app also looks for no app update, writes wait as they do without a connection, and regions still download when started and update on Wi-Fi; Directions says routes need a connection until regions carry routing data.** "Only what is on the phone" is about what the app reads to show the map; keeping the regions themselves current is what makes the mode usable, and a dead Directions button would be a control that does not work.
- 2026-12-13 **With "Download on Wi-Fi only" on (the default), a region download started on mobile data asks: wait for Wi-Fi, or download now.** A region is hundreds of megabytes, and a silent wait would look like a download that does not start.
- 2026-12-13 **A blank map always says why: in Offline mode or without a connection, when the download chip does not apply (no list of regions, further out than zoom 7, dismissed), the map says "No map of this area on this phone"; until the region downloads ship, a phone without a connection keeps today's "The map could not load. Check your connection."** The download chip covers only a known region at a close zoom, and today's notice with Retry must not go before something takes its place.
