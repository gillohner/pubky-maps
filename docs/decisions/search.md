# Decisions: search

Format and how to add one: [README](README.md).

## Sources and requests

- 2026-11-25 **Pinakes is asked with `near=<map centre>` and a radius of 3 times the centre-to-corner distance (10-200 km), not a box; Photon gets the map's position only as a bias.** Search as you type must find places just off screen, and far places (Lugano from Zürich) must still come from Photon.
- 2026-11-30 **When the map's view is known, each source is also asked for the view's box at the same time, up to 100 km centre-to-corner.** Ten nearer-first answers often miss what is on screen. Wider than that, the near answers are mostly the view's already, Photon's public server asks for fair use, and Pinakes would get a box beyond its 200 km radius. Pinakes answers 400 to a box with `near`, so it gets the box alone.
- 2026-11-25 **Signed in, Pinakes is asked with `boost=following` and the viewer, not `reach=`.** People you follow rank higher and nothing disappears.
- 2026-11-25 **Per source, no connection, a timeout (5 s connect, 8 s request), any non-2xx or an unreadable body moves to the next server; a 429 also parks that server for its Retry-After (60 s default, 10 min at most).** Pinakes' budget is 120 requests a minute per address, and a boosted search costs 6.
- 2026-11-25 **Photon's language is the phone's when Photon has it (de, en, fr), else `default` (local names).** The public server answers 400 for other languages.
- 2026-11-25 **Under 3 characters nothing is asked while typing (recent searches are filtered instead); pressing Search asks for any text; pressing Search with one result opens it.** Google Maps opens a lone result too.
- 2026-11-25 **Coordinates, `geo:` URIs and plus codes never leave the phone; a short plus code is recovered near the map's centre, but one with a town name goes to text search.** Reading "9G8F+6W Zürich" would need geocoding the town.
- 2026-11-25 **Pressing Search asks again any source whose last answer was a failure.** The offline line tells you to check the connection, and pressing Search is how you retry.
- 2026-11-25 **"Search is offline" shows in the map's line when neither Photon nor Pinakes answered, and clears when one answers or search closes.** The line names what is missing now, and a closed search is not missing anything.
- 2026-11-30 **The four answers (two per source) publish one by one, and a source counts as loading until both its answers are in.** A slow view request then holds back neither the near rows nor the other source.

## Ranking and merging

- 2026-11-25 **Ranking = (0.55 text + 0.25 nearness + 0.20 source order) × prominence + 0.15 social, with fixed text-match grades; prominence 0.5 for stops and signposts, 1.15 for landmarks.** Text must lead, nearby, prominent and socially used places should win among similar matches, and stops named after a place must not beat it. On the Zürich query set 14 of 15 first results were right.
- 2026-11-25 **Results merge on the OSM element (Photon's type and id against the Pinakes card's URI, refs or an exact "Also on" OSM link); merged rows keep the Pinakes card plus Photon's address and category; street pieces of one name and town are one row.** Map apps list a street once.
- 2026-11-25 **Stops, platforms and signposts of one name and kind within 150 m are one result; same-name shops stay separate.** They are different places: Zürich has several Sprüngli shops 100 m apart.

## Layout

- 2026-11-25 **On a phone, typing opens a full-screen page, Search shows pins plus a list sheet, and a pick shows the place; on a wide screen the map stays with a 400 dp panel under the bar.** Google Maps' phone and tablet pattern.
- 2026-11-25 **Pins are teardrop markers with the kind's white glyph, anchored at their tip, without text; tapping a pin picks its row.** A symbol layer's text needs the style's fonts, and a missing font dropped the whole layer; the base map already labels places. (Replaces: the 5 best pins show their names.)
- 2026-11-25 **Photon is credited in Settings → Map data and under the results list wherever it covers the map's credits.** The results list covers the map's own credits there; a user-added Photon server credits its own host and OSM.
- 2026-11-26 **One recent search is removed by a long press on its row ("Remove from recent searches", also a TalkBack action); clearing all stays in Settings.** Rows already end with the distance, and a second trailing control would clutter a list tapped far more often than edited.
- 2026-11-25 **Recent searches are the 30 newest (text or picked place, one each, accents and case folded) in the no-backup folder; Clear search history asks first and shows the count.** They are never in an Android backup.
- 2026-12-01 **Result rows and recent-search rows let the name wrap to 2 lines and kind and address to 3.** At 200 % font one line each cut a recent place to "Conditorei schob…" and "Peak · 8143 Stallik…", losing its town, and the same place read differently in history than in results. (Replaces: only result rows wrap; recent rows keep one line each, to keep more of the history in view.)
- 2026-11-27 **Search rows show "Open · Closes 18:00" or "Closed · Opens Thu 10:00" from the hours an offline area keeps, read before the rows show; the clock ticks only while a result has hours.** Google Maps' rows answer "is it open" without opening each place, a row must not grow under the finger, and a ticking clock would recompose the map screen every minute for nothing.
- 2026-11-27 **A search pick moves the map once per pick, and results are fitted once per search, held in the app-scoped controllers.** Moving again after Settings or a rotation undid your pan; the same place picked again is a new pick.
- 2026-11-30 **Results list the places in view first ("In this area"), then "Elsewhere" with at least 5 of the 15 rows; titles only once some result is elsewhere.** A far exact match must stay findable without a scope switch, and a title over a list wholly in view says nothing.
- 2026-11-30 **The one-time fit of new results frames the in-view ones when there are any.** Zooming out to far results would leave the area you searched.

## This area, Everywhere and Search this area

- 2026-11-30 **The scope is two filter chips, "This area" and "Everywhere", neither picked by default; tapping the picked one unpicks it.** The default list already has both, and a third "both" chip would name the default.
- 2026-11-30 **A chip re-ranks the answers already in, asks nothing, moves no map, and holds until search closes.** The servers already answered both asks, and a map that jumps on a filter tap loses the place you look at.
- 2026-11-30 **The chips show only when a pick changes the list (some results in view and some elsewhere) or one is picked.** A control is shown only when it works, and with every result elsewhere "This area" would list nothing on screen.
- 2026-11-30 **"Everywhere" is score order alone, as one list without titles.** The titles would split a list you asked to be one.
- 2026-11-30 **With "This area" picked, a lone result does not open by itself, and closing its card returns to the list.** It is one of many places, and leaving search would drop the chips you just used.
- 2026-11-30 **A chip tap counts the text as fitted, and a chip row once used stays for that text until it is searched again; a tap while typing does not count.** The map must stay on the area the chips are about, and a vanishing row would leave no way back.
- 2026-11-30 **"Search this area" shows after any gesture of yours (pan, zoom, also during a fling) with results open, not after the app's own moves, My location or typed coordinates.** Only a move you steer changes the area you mean; Google Maps offers it on the first move.
- 2026-11-30 **Its tap asks the same text again at once for the map as it is, keeps the old rows until answers come, adds no recent search and does not fit the map.** You chose this view, and a fit would take it away.
- 2026-11-30 **The button is a 40 dp pill (48 dp touch target) under the bar and notices, centred over the map in view, hidden over a place card or page.** That is where Google Maps and Organic Maps put theirs.

## Category searches

- 2026-12-01 **A typed category ("cafe", "restaurants") marks every named place of that kind in view from the base map's tiles, not from more Photon or Overpass requests.** The tiles already hold them all (192 cafés in one Zürich tile against Photon's 10), so it costs no server and works offline.
- 2026-12-01 **The extra places get an 18 dp red badge with the category's glyph, and a tap picks the place as a result.** Google Maps shows smaller dots for places beyond its list; a badge should behave like a row.
- 2026-12-01 **A text is a category only when it is the whole text and matches a category label, tag value, plural or a short list of English words; mostly-unnamed kinds (toilets, parking, ATMs) are left out.** "cafe odeon" is a search for one place, and an unnamed point opens no page.
- 2026-12-01 **Category badges collide with each other and the base labels, ordered by OpenMapTiles rank.** One tile of Zürich's old town holds 532 named restaurants, which drawn overlapping cover most of it.
- 2026-12-01 **A category search with one result does not open it, and closing a card returns to the list.** The answer to "bakery" is the list and the badges.
- 2026-12-01 **A Bookmarked place gets no category badge.** The badge hid the Bookmark badge and opened the place as a search result.
- 2026-12-01 **The badges drawn in the area searched are also rows, after the results in view, up to 30 nearest its centre (not in Everywhere); each read adds to the rows until 30 are listed (a later nearer badge pushes none out; after Search this area the earlier rows compete with the new view's for its nearest 30), they keep their badges, and the rows stop changing once the user moves the map or picks a place.** "cafe" listed nothing while the map marked a dozen cafés; reading the drawn badges (not every place of the tiles) lists what the user sees; the map's own fit to the results draws other badges and must not take rows away; a list that changed under a pan would move the row about to be tapped ("Search this area" lists the new view's); Everywhere is the best matches wherever, and the badges are only the near ones.
- 2026-12-01 **A search for a kind of place lists This area without a tap (its chip shown picked) once the area searched has a result or a badge in it; with none there it lists the places elsewhere and the fit goes to them, and once fitted they stay listed when a later answer or badge finds one in the area; the badges "Search this area" keeps of the area before do not count; the chips show only when places elsewhere were left out; unpicking it lists both until the text is searched again, while Everywhere or a tapped This area hold for the texts searched next. (Replaces, for a kind of place: neither chip picked by default.)** Google Maps and Organic Maps answer "restaurants" with the ones on screen, and the map already marks every one in view, so rows "Elsewhere" only pushed the near ones down; an empty list in an empty area answers nothing; switching to This area after the fit would leave the map on pins it no longer draws; a default is no pick of the user's, so it must not narrow a name searched next.

## Offline search

- 2026-11-26 **Offline search reads the named places out of each area's zoom 14 vector tiles, not a place list from Overpass or a region file.** The tiles are already on the phone, with the same data as the map; public Overpass took 19-52 s for 2 km², and a region file needs hosting of its own. The tiles have no house numbers, so offline search has no addresses.
- 2026-11-26 **MapLibre's database is read through a plain file copy taken while nothing downloads, never opened by Android's SQLite.** MapLibre links its own SQLite, and a second SQLite in the process does not see its locks and could roll back a write in progress.
- 2026-11-26 **The index is the app's own SQLite (`offline-places.db`) with a word table and a prefix range, not FTS5.** Android's SQLite does not guarantee FTS5, and an indexed prefix range answers a city-sized area well under 100 ms.
- 2026-11-26 **The index starts a read only while no download or update check runs, also between a check's two style walks.** A check's walk keeps its area Ready while MapLibre writes tiles.
- 2026-11-26 **Offline places answer only when Photon is unreachable, in Photon's place, merged with Pinakes.** Both are OSM and would repeat each other's rows. The degraded line still says search is offline, as addresses and places outside the areas are missing.
- 2026-11-26 **An area's places are read again when its stored `newDataAt` changes; the reader takes the newest tile per source, x and y.** A display state misses updates that end fast or while the app is closed, and MapLibre keeps the release before's tiles linked.
- 2026-11-26 **Candidates are looked up by the typed word with the fewest index hits, exact name matches are kept before the cut.** The longest word is often the category ("restaurant krone"), and nearer prefix matches pushed a town out.
- 2026-11-26 **A place's district and town are checked on the candidates, not indexed.** Indexing them let a town's name fill the candidates with the shops in it and doubled the word table.
- 2026-11-26 **A word in more than 5,000 places is read within a growing box around the point.** Reading every place with a common word took 56-108 ms on the 60,000-place test city; 5,000, not 2,000, because a box that misses cost more than it saved.
- 2026-12-01 **Offline search also reads the matches in the map's view and hands the ranking up to 30 in view and 30 elsewhere, reading the view only when it is not already covered.** A circle around the centre misses an upright phone's places near its top and bottom, and reading the same places twice doubled a zoomed-out search.
