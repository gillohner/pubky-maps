# Map

The map fills the screen. You can pan, zoom, turn and tilt it, show your own position, open
points of interest and the places people referenced on Pubky, and switch on extra layers.

## What you can do

- See an online OpenStreetMap map in light or dark: as the phone, or as picked in Settings →
  Map → Theme (see [Settings](settings-and-servers.md#map)).
- Show your location with **My location**, and let the map follow you. The app asks for the
  permission only then.
- Turn the map north up with the compass, which shows while the map is turned or tilted.
- Tap a point of interest or a Pubky place to open its [place page](places.md).
- Long-press anywhere to drop a pin (see [Place pages](places.md#dropped-pins)).
- Tap the empty map to close an open place sheet.
- Open the **Layers** panel to switch on [street view](street-level-photos.md) coverage, and tap it to walk the street.
- Tap the credits to see every source of what the map shows in **Map data**.

## Opening view

The map opens where you left it: centre, zoom, turn and tilt. The first start opens on the whole
world.

- The view is stored on the phone only, in the no-backup folder (`map-view.json`).
- It is stored once the camera has rested for a second, and also when the map leaves the screen.
- When the map leaves the screen, the app stores where your own gesture had the map, also mid-pan
  or mid-fling. It does not store a view that the app's own move to a place passes through.

## Points of interest

The app draws the base map's own points of interest from lower zooms than the styles do. Which
layers hold points of interest is read once the style is in place. When that read fails while the
style stays in place, it is made again each time the map comes to rest, as are the edits that draw
the style's own points of interest from lower zooms, so the highlights, the points of interest the
app adds and those from lower zooms come back without another style. A rest while the read or the
edits run counts: what fails then is made again as soon as it ends, without the user moving the map.
Edits that failed part way through a layer are finished the same way; after three refusals on a
layer, the app leaves it as the last try left it and goes on to the remaining layers.

### OpenFreeMap Liberty (light, OpenMapTiles tiles)

Liberty shows ranks 1-6 from zoom 15, 7-19 from 16 and the rest from 17. The rank orders the
points of each cell of a tile, stations and schools first.

The app keeps the style's own layers and changes them each time a style is in place:

| Zoom | What shows |
| --- | --- |
| 15 | Named points of a rank under 20 (stations, schools, landmarks, then shops) |
| 16 | Every named point (restaurants, cafés, shops) |
| 17 | Unnamed points (parkings, fountains), with a smaller icon |
| 18 | Street furniture (waste baskets, benches, bicycle and motorcycle parkings, gates, bollards), whatever its rank |

Apart from the street furniture, no point shows later than Liberty has it. The app sets the rank
as the layers' `symbol-sort-key`, so collisions keep the most important points, and a name with no
room leaves its icon on the map.

### OpenFreeMap Dark and other OpenMapTiles styles without points of interest

OpenFreeMap's dark style draws no points of interest, though its tiles hold them. On it, and on any
style of OpenMapTiles' schema that draws none, the app adds Liberty's four point-of-interest layers
with the zooms above. They use the same icons (both styles load OpenFreeMap's sprite) and names in
grey, under the style's road names.

### VersaTiles (Shortbread tiles)

VersaTiles' styles have no rank and fade their points in: icons are invisible at zoom 16 and pale
from 17, names show only from 18 and pale. On them the app draws, in the style's own icons and
greys:

- every named point opaque from zoom 16 with its name (in each layer, named ones placed first);
- unnamed points from 17 with a smaller icon;
- street furniture (benches, waste baskets, fire hydrants, surveillance cameras) from 18.

## Fuel prices on the map

From zoom 15 (`Double.reaches(15)`), when the map rests in a country with station-level official
fuel price feeds (`fr`, `es`, `it`, `at`, `pt`, `si`, `hr`, `dk`, `is`, `mx`, and Western Australia in `au`, up to 60 nearest stations in view),
stations holding a fresh price draw a pump-icon price pill (`€1.679`, `13.49 kr`, `232.1 ISK`, `A$1.677` or `MX$23.99`, scaled up to
`1.3x` font scale) over the map, while tapping a pill opens the station's page.

- The shown grade comes from **Settings → My vehicle**, else the fuel grade last picked in Search or
  along-route search (saved on the phone off the main thread), else `Diesel`, `Petrol 95` or `E10`.
  When an EV plug is set in **My vehicle** without a fuel type, or when the chosen vehicle fuel is
  absent from the stations in view, no ambient price pills draw.
- The cheapest fresh station in view (compared across currencies) uses the app's primary colour and
  wins label collisions first; stations with older prices, country-wide prices only (`lu`,
  `be`, `tw`), or outside supported countries show no pill and no missing-price notice.
- Pills hide while search result pins, along-route results, a collection/bookmarks map, or an area
  picker are active, and an open station's red pin suppresses its own nearby pill while keeping the
  in-view cheapest highlight accurate.
- **Map data** credits each shown feed while pills are on the map; in Offline mode or without a
  connection, only cached country files on the phone are read.
- Nothing is asked for while the map shows typed coordinates, a dropped pin or an opened `geo:`
  point you have not moved from yet, as for the other layers; Luxembourg, Belgium and Taiwan (country-wide
  prices only) are never asked for by the map, nor anything when **My vehicle** is electric.
- A country file that is loading keeps loading when you pan on, and every view shares it; with
  Offline mode on or no connection, a search or a station's page shows the phone's copy at once
  instead of waiting for it. A missing file, a bad checksum or a file that cannot be read is not
  asked for again for 5 minutes. After no answer or a server error the server backs off (from
  30 seconds, longer after more failures) and is asked again after that, or as soon as the
  connection returns; after a `429` it waits for its `Retry-After` (60 seconds without one, at
  most 10 minutes), connection or not. Moving the map never sends a request per move. A fuel search or a
  station's page meanwhile shows the station without prices, as when the feed cannot be reached.

## Pubky places on the map

The map shows the places people referenced on Pubky: places someone tagged, posted about or put in
a collection. They come from Pinakes, from zoom 12, clustered.

- Places only in Pinakes' catalogues (every point of interest of OpenStreetMap) are left out
  (`referenced=true`).
- Where an area holds more than the map takes, the most active are kept.
- The layer asks Pinakes for the referenced places of the view grown by half and widened to a
  1/16° grid (keeping up to 16 recently fetched areas for 5 minutes so panning back asks nothing
  again), at most 1,000 places (two pages of 500; fewer from a Pinakes with smaller pages, see
  [Settings](settings-and-servers.md)). MapLibre clusters them up to zoom 15 into teal group badges
  showing the place mark and count (`2`–`99`, or `99+`, scaling up to 1.3× with font size); tapping
  a group zooms until it opens up. Unclustered places without a base-map highlight stay small teal
  dots below zoom 15 and show 20 dp circular teal badges with their kind's icon from zoom 15.
- A single Pinakes refusal waits (`Retry-After` on HTTP 429, or 2 s on another error) and asks once
  more automatically while keeping places already on the map; only when the second try fails too
  does the map's notice say "Can't reach Pubky places" (and `Pubky places` become unreachable when no
  fallback shows). Offline or in Offline mode, it asks nothing, cancels pending waits and raises
  no notice (resuming once back online); off-screen it skips background asks and waits while an
  explicit **Try again** still asks once right away. Once reachable again, an automatic retry
  (`Retry-After`, or 5 s, 15 s, 30 s, 60 s while online with the map open) updates the map and
  clears the notice by itself without moving the map.
- When no Pinakes server answers after the retry, the map's notice says "Can't reach Pubky places". When signed in,
  the layer asks the homeservers of people you follow directly (bounded, for `geo:` pins and places
  whose coordinates are in the place cache; background retries keep the followed scan's cooldown while
  **Try again** forces a fresh read), and also shows places of
  [downloaded areas](offline.md#pubky-places-of-an-area); the missing-services list says which
  fallback is shown and what is missing.

### Highlighted places

A Pubky place that the map itself has as a point of interest (a café, a museum, a station) is
drawn highlighted instead of as a dot:

- From zoom 12 for stations, halts and ferry terminals. These are nearly the only points of
  interest the map's tiles hold before zoom 14.
- The map's own icon for it in a teal ring, read from the map style's files. The icon is tinted
  teal where the style colours its icons itself.
- A teal badge with an icon of its kind where the style has no icon for it.
- Its name in teal under it.

Highlighted places are placed before the map's own labels, at whatever zoom the map would show
that point. Zoomed out below 14 they come after the names of towns and districts, which stay. Each
is drawn even where two of them meet; a name with no room is left out. Tapping one opens its page.
The other Pubky places show as small teal dots below zoom 15 and 20 dp kind badges from zoom 15.

How it works: `map/MapPubkyPois.kt` asks the base map's loaded tiles which of the Pubky places
they hold. It uses MapLibre's `querySourceFeatures` on the style's point-of-interest layer, or on
its schema's layer when the style draws none, by the tile feature id `osm id × 10 + kind`. It does
this each time the map is idle from zoom 12, and once more when the map came to rest while its
first read ran, since the tiles drawn then may hold more of them. It draws those places from the
base map's own source, filtered by those ids. Below zoom 14 the highlights go under the style's
lowest layer of place names; from 14 over every layer.

## Taps on the map

A tap on the map's own points of interest opens the one whose point is nearest to the tap:

1. Of those whose icon or name covers the tap's point.
2. Else of those that touch the 12 dp around it.

So a tap on a name opens that place, not the neighbour whose icon is next to the name.

A highlighted place's point within 12 dp of the tap (either way) counts too when the place is an
OSM node. So a highlighted place whose ring is not drawn yet opens itself, not a neighbour's icon or
name beside it. (The map lays out its labels a moment after the place stops being a dot.) Only
highlights whose base style source is currently drawn count on a tap, so a highlight left out while
switching styles cannot open unseen.

A tap on a Pubky place's dot, a bookmark's badge or a search result's pin opens that place, also
when its list changed just before the map drew it again: the area's places read again after a pan,
another bookmark removed, the results read again. A Pubky place's dot still drawn after the place
became a highlight opens that place from as far as any dot is hit (16 dp from its point along each
axis), not only within the 12 dp a highlighted node's point counts, and also when the place is a
way or a relation. Another dot at the tap that is still a dot wins over it. A dot whose place left
the area's places (read again after a pan), or a badge or pin no longer in its list (a removed
bookmark), opens nothing by itself; the tap goes on as above.

## Controls

The idle map has 5 tap targets and 2 texts:

| Control | Where | What it does |
| --- | --- | --- |
| Search bar | Top, 16 dp from the edges and the status bar; 56 dp high | Opens search ([Search](search.md)). Its hint is "Search" |
| You | At the search bar's end | Opens [You](you.md) (which holds Settings). Your profile avatar when signed in; a red dot while an update is ready |
| Layers | Bottom end, over My location | Opens the [Layers](#layers) panel |
| My location | Bottom end, 16 dp from the edges | Moves the map to you and follows you |
| Credits | Bottom start, 16 dp from the edges | Opens [Map data](#credits-and-map-data) |

The round buttons are 48 dp, on one vertical axis, 12 dp apart. From the top: the compass, the zoom
buttons, Layers, My location. While the search field has focus or holds text, Back and clear take
the place of the magnifier, the offline icon and You.

- **Compass**: shows while the map is turned or tilted. Its needle points north; a tap turns the map
  north up and flat.
- **Scale bar**: at the bottom start, 8 dp over the credits, while the zoom changes and 1.5 s after,
  in the active [Distance](settings-and-servers.md#map) unit (kilometres/metres, miles/feet or
  miles/yards).
- **Zoom buttons**: one 48 x 96 dp pill over Layers. Off by default; on with Settings → Map →
  **Zoom buttons**, and always while an assistive service is on.
- **My location**: the map moves to you and then follows each new position, until you move the map
  or the app moves it elsewhere (a search, a place, a route). A finger, or another move of the
  app, that comes during that first move leaves the map where it went, and nothing follows. The zoom buttons and the
  compass keep it following. While it follows, the icon is filled
  and TalkBack says "Following".
- **Offline icon**: a `cloud_off` icon in the search bar, before You, while the phone has no
  connection or Offline mode is on; the hint says "Search offline". A tap opens the offline sheet
  ([Offline maps](offline.md#on-the-map)); where the app has no regions (iOS for now) it says "No
  connection. The map shows what this phone has kept." in a snackbar.

An assistive service is on when touch exploration is on (TalkBack), or an enabled accessibility
service can perform gestures (Switch Access, Voice Access). A password manager's service does not
count.

The phone has no connection when Android has no default network, or its default network cannot
reach the internet (it lacks `NET_CAPABILITY_INTERNET`). A network Android has not validated (behind
a captive portal) counts as a connection; a server that does not answer is a missing service.

### When the controls show

| When | What happens |
| --- | --- |
| Idle map, panning or zooming | The search bar, You, Layers, My location, the zoom buttons (when on), the compass (while turned), the credits and the notices always show: nothing fades on a pan or hides on an empty map tap |
| You tap the map where there is no place or street-level photo | Closes an open place sheet (outside route planning), or does nothing |
| A results, place, route or track sheet is under its top stop | Layers, My location, the zoom buttons, the compass and the credits ride on the sheet's top edge, 12 dp over it |
| The sheet rises over half | They fade over the 64 dp before their top would reach under the search bar, and are left out from there up; when the sheet rests in that span, they settle cleanly to hidden (under half opacity) or fully shown |
| Route planning | The route panel takes the search bar's place; Layers, My location, the zoom buttons, the compass and the credits ride on the route sheet |
| Guidance | The banner takes the search bar's place. Over the bar at the bottom: the credits at its start; at its end the voice's round button, and Re-centre over it once you moved the map. No Layers and no compass |
| Area picker | Only the picker's bar and card, and the credits under the card |

A control riding on a rising sheet takes no tap from under half its opacity and TalkBack does not reach it. Fully faded under a full-height sheet, it is not drawn.

### Motion

The search bar slides with `Motion.spatial()`, and a changed icon (My location starting to follow) cross-fades and grows from 80 %. The Layers and Map data panels are sheets at the bottom (`ui/MapSheet.kt`): they rise from the bottom edge with the sheet spring, at most 640 dp wide and centred. Map data is one height, and its 32 % shade fades in with it. Layers has no shade and stops at half the screen (lower when its content is shorter); a drag up, a tap on its handle or TalkBack's Expand raises it to its content's height. A drag down, Back or TalkBack's Close on their handle slides them out (a tap on Map data's shade too); they have no Close button.

Every move the app makes with the camera has its animation (`map/CameraMoves.kt`):

| Move | Animation |
| --- | --- |
| To a place in view (its point is on the map) | `Motion.cameraToPlace`: eased, 350 ms |
| To a place out of view, within three map widths or heights of the middle | `Motion.cameraFly(far = false)`: zooms out, moves, zooms in, 600 ms |
| To a place further away | `Motion.cameraFly(far = true)`: 1200 ms |
| To a fit: results, a route, a track, an area | `Motion.cameraToFit`: eased, 500 ms |
| A step from where the camera is: a zoom button, a cluster, a mark kept in view, north up, following you or the route | `Motion.cameraToPlace` |

Route planning and guidance move with the same tokens ([Directions](directions.md)): the route
panel slides down into the search bar's place as the bar fades out, the route's line draws in, the
guidance banner and bar slide in and out, and the next turn slides up as the old one fades.

With Android's animations removed every camera move is a jump, and the controls and panels show their
end state on their first frame.

## Layers

The **Layers** button sits above My location on the map, riding on a peeking or half sheet on a
phone and beside a wide screen's panel; it leaves only under a full-height sheet, a full-screen
page, guidance or the area picker. It opens **Map layers**, a
sheet over the bottom half of the map with no shade (a panel at most 640 wide on a wide screen): the
map above shows at once what a switch does and moves under your finger while the panel is open. Drag
it up or scroll for the rest; while open, it keeps that raised height across screen rotation and
content changes, and reopens at half after closing. In a short window (split screen, a large font)
it never stops lower
than its handle and title. Whatever opens while it is up closes it, so two sheets never stack: a
place, another place, Directions or a departure's run opened or closed (a pin, a line or a button
tapped above it), a link's place once it is read,
the search (including tapping the search field over open results on a wide screen), the offline sheet,
Map data, the list of missing parts, a foraging forecast or a place's post composer:

1. **Map type**: three little maps side by side (wrapping to two columns, or one horizontal row per
   type on very narrow screens at large fonts, so no label breaks mid-word), one picked.
   **Default** is the base map alone.
   **Terrain** shades the hills over the base map's fills, buildings, roads and bridges, under
   the labels after them (thin border lines that sit after street names in a dark style may cross
   over Terrain). **Satellite** draws national
   and regional aerial orthophotos where they exist (swisstopo SWISSIMAGE, Flanders, Veneto from
   zoom 14, Lombardy, Gothenburg, ACT Canberra, New South Wales, Queensland, Melbourne, Toronto,
   São Paulo, Rio de Janeiro and Curitiba to zoom 20; IGN France, basemap.at, all 16 German
   states—with Hesse from zoom 16 and the other 15 from zoom 12—PDOK Netherlands, PNOA Spain,
   Poland GUGiK, South Tyrol, Stockholm and Tasmania to zoom 19; Japan
   GSI and Finland MML to zoom 18; USGS to zoom 16; each bounded to stepped region boxes declared
   only where they overlap a buffered view area from zoom 10.5 and drawn from its `minZoom`; IGN
   France, Flanders, NRW, Bavaria, Berlin, Hamburg, Bremen, basemap.at, ACT Canberra and New South
   Wales sit above broader neighbouring layers so
   transparent or filtered border tiles let adjacent sharp photos through, while New South Wales
   sits above Queensland so border towns keep NSW imagery) over Sentinel-2 cloudless imagery of
   2016 (zooms 0–15 globally, falling through on failed, missing—including Queensland HTTP 400
   outback tiles cached as empty for 12 hours—or blank/partly-blank border tiles whose
   solid opaque edge-connected border colour—plus a 2 px fringe around that cleared border to strip
   JPEG ringing dots, including USGS zoom-12, Finland MML, Stockholm, Melbourne, São Paulo and
   Rio de Janeiro white borders, and Poland ORTO, Veneto and ACT Canberra black borders, traversing
   already-transparent edges onto adjacent opaque wedges while leaving transparent PNGs untouched—is
   made transparent while interior whites and shadows stay opaque, and WMS HTTP 200 non-image
   responses fail as server errors rather than being cached; credits and the quiet "No sharper
   imagery here" note follow the actual drawn tile zoom, which is one zoom deeper than map zoom
   at 256 dp tiles and two zooms deeper at 128 dp tiles on 2x+ phones from map zoom 10.5, so the
   note shows past zoom 14 only where only Sentinel-2 is drawn, such as in London and the UK,
   most of Italy, Denmark, mainland Norway, Nairobi, Bangkok, Dubai, Perth, Adelaide, Montreal,
   Ottawa, Vancouver
   and most of Brazil; because coverage uses bounding rectangles rather than exact borders, each
   source except New South Wales is also asked for a strip beyond its border so every town of its
   region sits inside; adjacent border strips and cross-border corner towns fall through on
   transparent, stripped or 404 tiles to neighbouring or global imagery without showing the note;
   New South Wales's server returns opaque upscaled imagery outside the state rather than
   transparent tiles, so its six stepped boxes follow the border to leave neighbouring Victorian
   towns on Sentinel-2; small border places outside a tighter national box can still show
   Sentinel-2 with the note), with a hybrid overlay built from the style's layers: fills,
   buildings and land cover are hidden so the imagery sits over them at full brightness, with thin
   light see-through roads with a soft dark casing (motorways and main roads stronger, small
   streets from zoom 15), borders, white labels with a dark halo for places, streets and water,
   POI icons and names, and Pubky places, Bookmarks and route lines on top (the same in light and
   dark themes; restored when switched off).
2. **On the map**: one toggle per layer, four to a row on a phone (fewer on a narrow phone or at a
   large font, each row filled edge to edge, or one horizontal row per toggle on narrow screens at
   large fonts so no label or status breaks mid-word).
   **Pubky places** and **Bookmarks** are on until you turn them off; **Street view**,
   **Transit** (trains, subways, light rail, trams, buses and ferries with tappable lines and
   stops), **Cycling** (signed cycle routes), and
   **Hiking** (signed hiking trails and mountain trail difficulty from `sac_scale` at zoom 14+) are
   off until you turn them on.
3. **Highlight places**: **Bitcoin** (places that take bitcoin), **Vegan**, **Wheelchair access**,
   **Outdoor essentials** (drinking water, toilets, shelters and picnic sites), and **Motorhomes**
   (caravan sites, campsites, dump stations and water points), off until you turn them on.
   **Emission zones** appears here when Settings → **My vehicle** sets **Emissions and stickers** details or an electric or hydrogen fuel (or
   while it is switched on). Offline mode is in Settings → Offline maps
   and behind the search bar's offline icon rather than in this panel.
4. **Themes**: **Nature**, opening the Nature theme on the map (showing `"Open"` while active, or `"Pinned"` when pinned to the normal map).

| Layer | Drawn | Source (server list) |
| --- | --- | --- |
| Terrain | Hillshade from elevation tiles, to zoom 12 worldwide and up to zoom 17 in some countries (Mapterhorn), or zoom 15 worldwide (AWS fallback), drawn larger beyond | Terrain map: Mapterhorn, then AWS Terrain Tiles |
| Satellite | National and regional aerial orthophotos inside their coverage boxes (from zoom 12, or 14 in Veneto and 16 in Hesse; to zoom 20 in Switzerland, Flanders, Veneto, Lombardy, Gothenburg, ACT Canberra, New South Wales, Queensland, Melbourne, Toronto, São Paulo, Rio de Janeiro and Curitiba; 19 in France, all 16 German states, Austria, the Netherlands, Spain, Poland, South Tyrol, Stockholm and Tasmania; 18 in Japan and Finland; 16 in the US) over Sentinel-2 globally (to zoom 15, drawn larger beyond) | Satellite map: IGN France, Flanders, all 16 German states, Veneto, South Tyrol, Lombardy, Finland (MML), Stockholm, Gothenburg, basemap.at, swisstopo, PDOK, PNOA, Poland (GUGiK), Japan (GSI), ACT Canberra, New South Wales, Queensland, Melbourne, Tasmania, Toronto, São Paulo, Rio de Janeiro, Curitiba, USGS, then Sentinel-2 cloudless 2016 by EOX |
| Pubky places, Bookmarks | Highlighted base-map POIs, cluster badges to zoom 15, small teal dots below zoom 15 and 20 dp kind badges from zoom 15; purple bookmark badges | Pinakes, and the phone |
| Street view | [Street view](street-level-photos.md#map-layer): blue coverage, a tap opens street view | Street-level photos (Panoramax) |
| Transit | Vector lines by mode/OSM `colour` (ferries dashed, buses/trolleybuses from zoom 13 in region packs and zoom 14 outside them; dark colours lifted on dark and Satellite maps), upright `ref` corridor labels (higher modes placed before buses, night buses last, ferries show their name or nothing), stop symbols and names from base-map zooms (`z13` stations and ferry piers, `z14` trams/hubs, `z15` buses in packs; symbols from `z14` outside packs, with a dedicated blue ferry badge for ferry piers in light, dark and Satellite) replacing base map transit icons while keeping Pubky teal rings, tappable stops opening their canonical OpenStreetMap element with Departures, and tappable lines opening the line sheet & single-chip corridor switcher (outside published packs, stops come in exact relation order on tap from `relation(<id>)`) | Downloaded region packs, Offline regions list (streamed via HTTP Range), Place details and map layers (Overpass `z14+` fallback outside published regions), or a user-set Transit layer raster list |
| Cycling | Tiles at 90 % opacity, to zoom 18 | Cycling layer: Waymarked Trails |
| Hiking | Tiles at 90 % opacity to zoom 18, plus yellow (T0–T1), red (T2–T3) and blue (T4–T6) `sac_scale` trail lines from zoom 14 ([below](#hiking)) | Hiking layer: Waymarked Trails, and Place details and map layers: Overpass online |
| Bitcoin | Small amber dots below zoom 16 (from zoom 14 for kept regions and areas, plus amber group badges with the Bitcoin sign and count to zoom 14), amber badges from zoom 16 ([below](#bitcoin)) | Bitcoin layer: BTC Map, and your regions and areas offline |
| Vegan | Dark green, green and yellow dots from zoom 14, badges from zoom 16 ([below](#vegan)) | Place details and map layers: Overpass online, and your regions and areas offline |
| Wheelchair access | Green, yellow and red dots from zoom 14, badges from zoom 16 ([below](#wheelchair-access)) | Place details and map layers: Overpass online, and your regions and areas offline |
| Outdoor essentials | Blue badges from zoom 15 ([below](#outdoor-essentials)) | The base map's own tiles: no server of its own |
| Motorhomes | Small slate-teal, pine and brown dots from zoom 11, badges from zoom 14 ([below](#motorhomes)) | Place details and map layers: Overpass online, and your regions and areas offline |
| Emission zones | Bundled low emission and urban-toll polygons from zoom 9 under transit, cycling, hiking and street-view overlays, coloured red (blocked), amber (check/sticker/hours/toll/unset motorhome or van weight) or green (allowed) for your vehicle, refreshing on clock ticks and app resume; tap a zone for rules, hours, official link and **My vehicle** | Bundled offline boundaries (`routing/lez.tsv.gz`: UBA, BNZFE, NDW, Atlas ZBE/DGT, London Datastore, OpenStreetMap) |
| Nature (theme / pinned) | Tinted 0.1° heat cells (zoom 10–13), centre badges from zoom 10, forest leaf-type badges from zoom 14, and ~1 km Pubky finds from zoom 12 ([below](#nature-theme-and-foraging)) | Foraging forecast: Open-Meteo, Place details and map layers: Overpass, and Places: Pinakes |

- The choice is kept in the settings, and the map opens with it the next time (an older saved
  Trail conditions choice carries over to Hiking). Switching on a layer keeps the panel open and
  asks or checks the map behind it at once.
- When an active layer draws nothing in the current view, its tile in the panel shows why ("Zoom in",
  "Loading…", "None here", "Needs connection", or "Can't reach"), and TalkBack announces the full
  reason. On the map, at most one chip for the layer switched on last says why ("Zoom in to see
  …", where a tap zooms to that level; "Loading …" once a check takes more than half a second; "No
  … here", where a tap goes to the nearest place the phone knows; "… needs a connection once"; or
  "Can't reach …"), and goes away for good once anything of that layer draws, when you swipe it
  away, or when the app starts again. While the map settles, the panel tile and chip keep what
  they showed instead of flashing "Loading".
- Each tile layer is drawn from the first server of its list that serves a tile ([Settings and
  servers](settings-and-servers.md)); Terrain, custom Transit tiles, Cycling, Hiking (including its `sac_scale`
  trail lines) and Street view all draw above every fill, building, road and bridge of the base map
  (and Transit, Cycling, Hiking and Street view over Satellite too) and under the street and
  place names after them (labels a dark style puts lower, such as water names, stay readable
  through them, and thin border lines that follow street names may cross over an overlay), in both
  light and dark themes. Vector **Transit** stops anchor below street names and lines adjust stroke
  colours and dark/light casings for readability over light, dark and Satellite maps. Outside
  published `.transit.pmtiles` region packs (when the **Transit layer** server list keeps its default),
  **Transit** waits for the region catalog when online before falling back from zoom 14 to
  [Place details and map layers](settings-and-servers.md#server-lists)
  (Overpass per 1/64° grid cell via `foreach.r`, serialized with Overpass badge and trail layers,
  cached 7 days in up to 128 memory cells and 256 shared disk cells, requiring the probe and end markers and normalizing hex and CSS
  named colours) without contacting OpenRailwayMap; the layer keeps showing "Loading transit" until
  every cell in view has arrived, and tapping a line opens its sheet immediately and asks Overpass
  once for that relation's `stop*` (or `platform*` when fewer `stop*` nodes exist) node members in
  exact order (cached 7 days on the phone, showing "Loading stops…", "Stops could not be loaded."
  with **Try again** when a server omits `elements`, includes a `remark`, fails, or doesn't know the line, or "Stops need a connection." when unavailable without guessing). Offline
  outside packs, any cached 7-day Overpass cells draw or the notice says "Transit needs a
  connection". A user-replaced **Transit layer** tile list continues to draw custom raster tiles. Bitcoin draws from the phone, Outdoor essentials from the base map's tiles,
  Wheelchair access, Vegan and Motorhomes from Overpass online or from your regions and areas offline (below),
  Hiking's `sac_scale` trail lines from Overpass online from zoom 14, and Nature's foraging
  forecast from Open-Meteo online from zoom 10 (with forest leaf types from Overpass from zoom 14).
  A layer's credit shows
  in **Map data** while it is drawn (Overpass Transit credits OpenStreetMap). A layer that is off asks nothing. Pubky places off also stops
  asking Pinakes for the places in view.
- When no server of a layer's list answers, one line under the toggles names every such layer
  ("Can't reach the terrain map and the hiking layer") with **Try again**, and the map's notice
  says "Can't reach map layers" (street-level photos keep their own "Can't reach street-level
  photos", Bitcoin "Can't reach the Bitcoin layer", Wheelchair access "Can't reach wheelchair
  access", Vegan "Can't reach the vegan layer", Motorhomes "Can't reach the motorhomes layer",
  Hiking's Overpass trail lines "Can't reach trail conditions" and Nature's foraging forecast,
  with its forest leaf types, "Can't reach the foraging forecast") until a server answers or the
  layer is switched off. For Nature, the panel line names the forecast only while Nature is pinned,
  and the notice stays until Nature is closed and not pinned. Each raster and elevation server carries its own pixel tile size, zoom range, and
  (where bounded) coverage boxes: on 2x+ phone screens, `512 px` Mapterhorn
  elevation tiles declare `256 dp` and `256 px` AWS/Satellite imagery declare `128 dp` so
  MapLibre draws sharply (at the cost of four times the tiles for `256 px` Satellite/AWS sources,
  cached on disk across opens), while custom [Transit](settings-and-servers.md#server-lists) raster
  tiles (such as OpenRailwayMap) and Waymarked Trails stay capped at `256 dp` so baked labels and route shields remain readable. Bitcoin counts as missing only while the phone has none of BTC Map's places: with
  a BTC Map list on the phone it keeps drawing that one, and with kept OpenStreetMap places in
  view it still draws those while reporting that BTC Map could not be reached.
- In Offline mode or without a connection, what needs a connection (Terrain, Satellite,
  Street view, Cycling, Hiking) is greyed out, asks nothing and
  is not drawn (the **Nature** tile stays tappable: its sheet says forecasts need a connection), and
  one line says why: "Greyed-out layers need a connection." The choice stays, and the map draws it
  again with the connection. Pubky places (of your regions and areas), Bookmarks, Bitcoin (the
  list on the phone, plus your regions and areas), Outdoor essentials (in your regions and areas),
  Wheelchair access (in your regions and areas), Vegan (in your regions and areas) and Motorhomes (in your regions and areas) stay.
- The Layers button is tinted while the map draws differently from how it starts (another map
  type, or a layer that is off by default switched on, once it is on the map (its tiles or places
  drawn): not while its servers are asked or when none answered). TalkBack reads that state:
  "Terrain, Hiking on".
- A picked map type's frame and name turn to the accent colour; a toggle that is on fills with its
  layer's colour, its icon turning white with a cross-fade and a scale from 0.8. New tiles fade in
  over 300 ms. With animations removed every change shows at once and tiles do not fade.
- TalkBack reads a map type as a radio button and a detail as a switch, the panel by its title,
  "Map type", "On the map" and "Highlight places" as headings, a greyed-out layer with its choice
  and why ("On, needs a connection"), and the
  line of layers it cannot reach as it appears.

### Bitcoin

Turn on **Bitcoin** to see the places that [BTC Map](https://btcmap.org) lists as taking bitcoin
(the OpenStreetMap places tagged for it, some 30,000 worldwide) together with OpenStreetMap
places tagged `currency:XBT`, `payment:lightning`, `payment:lightning_contactless` or
`payment:onchain` in your downloaded [regions](offline.md) and custom offline areas that BTC Map
lacks: small amber dots for unclustered places below zoom 16 (from zoom 14 for places kept only in OpenStreetMap), amber group badges with the Bitcoin sign and count (`2`–`99`, or `99+`) where BTC Map's places crowd until zoom 14, and an amber badge with the Bitcoin sign on each place from zoom 16.

- The first time you turn it on, the app fetches the whole list (about 4 MB) and keeps it on the
  phone; after that it asks only for what changed (some 20 kB a day). It checks whether the list is
  a day old when the map shows the layer: when you turn it on, open the map, change its servers or
  the connection comes back (also after a try that failed).
- From zoom 14, when the map rests, the layer also reads your downloaded regions' search files and
  custom areas' kept details for places tagged in OpenStreetMap that BTC Map lacks (newest fetch
  winning per element), with no network request. They credit OpenStreetMap in **Map data**.
- Without a connection and with no list on the phone yet (and none of those places in view), the
  Layers panel says "The Bitcoin layer needs a connection once to get its places." With places in a
  downloaded region or area in view, those places draw at once even before BTC Map's list is on
  the phone.
- The request names no place or area, so the server never learns where you look.
- The map draws from the phone, so the layer works in Offline mode and without a connection once
  the list is in (and in downloaded regions and areas even without it).
- A tap on a badge or unclustered dot opens the place's page; a tap on a group zooms until it opens up.
- The list on the phone is kept when you turn the layer off.

### Outdoor essentials

Turn on **Outdoor essentials** to see where you can drink, find a toilet, wait out the rain or
have a picnic. From zoom 15 each place gets a small blue badge with its sign:

| Badge | Marks | In the tiles |
| --- | --- | --- |
| Water drop | Drinking water | `subclass=drinking_water` (OpenMapTiles), `amenity=drinking_water` (Shortbread) |
| WC | Toilets | `toilets`, `amenity=toilets` |
| Roof | Shelter | `shelter`, `amenity=shelter` |
| Parasol and seats | Picnic site | `picnic_site`, `tourism=picnic_site` |

- The places come from the base map's own tiles (OpenStreetMap data), so the layer asks no server,
  tells none where you look, and draws in Offline mode wherever a region or area is on the phone.
- The base map itself shows these places, nearly all without a name, only from zoom 17.
- Where they crowd, the badges give way to each other: drinking water first, then toilets, shelters
  and picnic sites.
  Street and place names come first: a badge in their way is left out until you zoom in. A badge
  hides the base map's icons under it, except the VersaTiles maps' stop icons. Pubky places and
  Bookmarks keep their own badge, over it.
- Tapping a badge opens the place's page, named by its kind ("Drinking water") when it has no name.
- Benches are not marked: the OpenMapTiles tiles (the default style and every region) hold none.

### Wheelchair access

Turn on **Wheelchair access** to see, as small coloured dots from zoom 14 and as badges with the
wheelchair sign from zoom 16, how wheelchair users get into the places in view, as OpenStreetMap says
it (`wheelchair=yes`, `limited` or `no`), in Wheelmap's colours: green for accessible, yellow for
partly accessible, red for not.

- Marked: named places (shops, cafés, stations, stops, museums, buildings), and public toilets
  with or without a name (unnamed public toilets come from Overpass online). Streets, paths and platforms mapped as a line or an area (a train's
  platform) are not, nor a stop's position on the road, nor train and bus routes.
- When the map rests with a connection and Offline mode off, the app asks the Overpass list (using `dresel.systems`'s Geofabrik continent endpoint for the cell's country, deferring it behind global servers over open sea or before country boundaries finish loading) for each 1/64° cell of the grid in view (about 1.2 by 1.7 km in Zürich; 1 to 4 cells on a phone at zoom 16, capped at the 9 nearest the centre from zoom 14), the cell at the centre first, one at a time; each cell's dots or badges show as its answer comes. Zürich's busiest cell has some 1,850 places (about 100 kB, 1 to 7 s). Cells are kept in memory (up to 128) and on the phone (`overpass-cache.db`, up to 256 cells across Overpass layers) for 7 days, so going back or restarting asks nothing. While Overpass has not answered a cell yet, or when no server answers, the layer draws the wheelchair places kept in your downloaded [regions](offline.md) and custom offline areas there, newest fetch winning per element.
- A server that holds no map of the cell (no street in it) hands over to the next without cooling down; servers that fail online or rate-limit back off exponentially (30 s up to 10 min; error cooldowns clear on Try again, when a search starts, and when the phone regains a connection).
- In Offline mode and without a connection, the layer draws from the downloaded regions' search
  files and custom areas' kept details without asking Overpass or reporting an outage.
- Where they crowd, the badges give way to each other: accessible places first, then partly, then
  not; zooming in shows those that gave way. Street and place names and the Pubky places'
  highlights come first: a badge in their way is left out until you zoom in. A badge hides the base
  map's icons and names under it, its own place's among them, except the VersaTiles maps' stop
  icons (a stop's badge does not show there). Pubky places and Bookmarks are drawn over the badges.
  With Outdoor essentials on too, a toilet whose access is known shows its wheelchair badge.
- **Map data** credits OpenStreetMap while the badges are drawn.
- A tap on a dot or badge opens the place's page. When Pinakes has no card with the place's OpenStreetMap
  details, the page still says "Wheelchair accessible", "Partly wheelchair accessible" or "Not
  wheelchair accessible" from your regions and areas or from the layer's answer.
- After two failed cell fetches in a row while a failed cell remains in view online, the layer reports its outage to `ServiceHealth`; a single isolated cell failure keeps no persistent background notice up when other cells draw places. When nothing of the active layer is drawn in view and a cell in view failed, its panel tile and notice show "Can't reach …" with **Try again**. A failed cell backs off exponentially (1 min up to 16 min) and is asked again when the map rests there after its wait, at Try again, or when you turn the layer off and on.
- The layer asks nothing while the page of typed coordinates or a dropped pin is open and you have
  not moved the map, as the Pubky places layer: those points never leave the phone.

### Vegan

Turn on **Vegan** to see, as small coloured dots from zoom 14 and as badges with a leaf sign from
zoom 16, named places that cater for vegans as OpenStreetMap says it (`diet:vegan=only`, `yes` or
`limited`): dark green for vegan-only, green for vegan options, and yellow for limited options.

- Online with Offline mode off, the layer asks Overpass per 1/64° grid cell in view the same way
  [Wheelchair access](#wheelchair-access) does, keeping up to 128 cells in memory (and 256 across
  Overpass layers on the phone) for 7 days, and falls back to the `diet:vegan` tags kept in your
  downloaded [regions](offline.md) and custom offline areas while cells load or fail (newest fetch
  winning per element). In Offline mode and without a connection it draws only those kept details
  without asking Overpass or reporting an outage.
- Where they crowd, vegan-only places win over vegan options, and those over limited options.
  Street and place names and the Pubky places' highlights stay above them.
- **Map data** credits OpenStreetMap while the badges are drawn.
- A tap on a dot or badge opens the place's page, which says "Vegan only", "Vegan options" or "Limited
  vegan options" under Details from the card, from your regions and areas, or from the layer's
  answer.
- After two failed cell fetches in a row while a failed cell remains in view online, the map's notice
  says "Can't reach the vegan layer" and the panel says the same with **Try again**.
- The layer asks nothing while the page of typed coordinates or a dropped pin is open and you have
  not moved the map.

### Motorhomes

Turn on **Motorhomes** to see, as small coloured dots from zoom 11 and badges from zoom 14, caravan and motorhome sites (`tourism=caravan_site`, slate-teal), campsites (`tourism=camp_site`, pine), sanitary dump stations (`amenity=sanitary_dump_station`, brown RV badge) and motorhome water points (`amenity=water_point`, brown water-drop badge), including unnamed sites and service points online and places whose `tourism` or `amenity` tag is a `;` list such as `caravan_site;camp_site` or `parking;sanitary_dump_station`. Public taps and agricultural `amenity=water_point` nodes are left out unless tagged for vehicles (`motorhome`, `caravans` or `caravan` other than `no`) or located next to a caravan site, campsite or dump station (within 50 m in Overpass, or 100 m from their centre offline).

- Online with Offline mode off, the layer asks Overpass per 1/8° grid cell in view from zoom 11 (up to 12 cells nearest the centre), caching up to 128 cells in memory and 256 across Overpass layers on disk for 7 days, and falls back to the regions' search files and custom offline areas while cells load or fail (newest fetch winning per element, including sites without extra detail tags; current region files hold named places until region packs add unnamed service points and full motorhome tags). In Offline mode and without a connection it draws only those kept places without asking Overpass or reporting an outage.
- Where badges meet at zoom 14+, caravan sites win over campsites, dump stations and water points; street names and Pubky highlights stay above them. **Map data** credits OpenStreetMap while drawn.
- Tapping a dot or badge opens the place's page with motorhome/caravan access, fee, power supply, fresh/drinking water, dump station features, max length, max height and season under Details.
- After two failed cell fetches in a row while a failed cell remains in view online, the map's notice
  says "Can't reach the motorhomes layer" and the panel says the same with **Try again**.

### Hiking

Turn on **Hiking** to see signed hiking trails (Waymarked Trails tiles to zoom 18) and, from zoom
14, hiking paths rated with OpenStreetMap's Swiss Alpine Club difficulty scale (`sac_scale`):
yellow for strolling and T1 hiking paths, red for T2–T3 mountain trails, and blue for T4–T6 alpine
routes, drawn above base-map roads and fills and under labels, routes and pins.

- Online with Offline mode off, from zoom 14 the layer also asks Overpass (`Place details and map
  layers`) per 1/64° grid cell in view (nearest the centre first, up to 9 cells, kept 7 days in up
  to 128 memory cells and 256 shared disk cells), serialized through one shared Overpass queue so
  concurrent Overpass layers never send duplicate simultaneous queries. In Offline mode or without
  a connection, Hiking is greyed out and asks nothing.
- **Map data** credits Waymarked Trails while its tiles draw and OpenStreetMap while `sac_scale`
  trail lines are drawn.
- Tapping a trail line opens its OpenStreetMap page at that point, showing its difficulty grade,
  trail visibility and surface under Details when tagged.
- When no Waymarked Trails server answers, the panel says "Can't reach the hiking layer"; when
  Waymarked Trails draws and Overpass trail conditions fail for a cell in view online, the map's
  notice and the panel say "Can't reach trail conditions" with **Try again**.

### Nature theme and Foraging

Open **Nature** from **Map layers → Themes** or from the search grid to enter the Nature theme
frame:

- A **Nature** bar replaces the search bar with **Close** (returns to the normal map as it was) and
  **Pin** (keeps the foraging forecast, woodland leaf-type badges and ~1 km Pubky finds drawn on
  the normal map after closing).
- While the theme is open, the map shows the foraging layers over your chosen map type while other
  places, pins and overlays step back.
- A bottom sheet (or side panel on wide screens) holds today's **Foraging forecast** for the area
  at the map's centre or any tapped badge, including zoom-in, offline and retry prompts alongside
  in-season species and local picking rules. "Zoom in" follows the map's zoom at once; when the
  forecast is over and none came for the spot (after 5 s at most if the map never asked), the sheet
  says "No forecast here".
- A tapped cell, forest or find shows in that same sheet (never in a second one over it) with
  **Back to area forecast**; Back takes you there first, and a second Back closes Nature.
- Nature closes, with what you tapped, when directions, navigation, the offline area picker, search,
  a track or a collection opens, and when you switch a layer of the normal map in **Map layers**:
  your own layers (Pubky places, Bookmarks, emission zones, fuel prices) draw again at once. While
  Nature is open the **Map layers** button does not name the layers it keeps off the map.
- With typed coordinates or a dropped pin open, Nature asks nothing for the local picking rules,
  as the layer asks nothing.

While **Nature** is open or pinned, from zoom 10 you see a mushroom fruiting forecast per 0.1° grid cell (about
11 km north–south): tinted heat cells and a forest badge at each cell's centre coloured from olive
(Low) and amber (Fair) to orange-red (Good) and crimson (Peak). The heat tint fades out between
zoom 12 and 13 as one cell fills the screen, while the centre badge stays visible at street zooms.

- Online with Offline mode off, when the map rests at zoom 10 or closer, the app asks the
  [Foraging forecast](settings-and-servers.md#server-lists) server list (Open-Meteo) once for all
  uncached 0.1° cell centres in view (up to 96 cells per view, filling phones and tablets from zoom
  10, kept 6 hours in memory up to 256 cells), requesting the last 14 days of rain and mean/minimum
  temperature.
- Each cell's score combines soaking rain (4–10 days ago and the last 5 days), 7-day mean and
  minimum temperature (with a frost penalty), and the hemisphere-adjusted calendar season of four
  temperate mushroom groups (Chanterelle, Porcini, Morel, Oyster mushroom).
- In Offline mode or without a connection the layer asks nothing; the Nature sheet says why.
- From zoom 14, once the 0.1° heat tint has faded out, the app also asks the [Place details and
  map layers](settings-and-servers.md#server-lists) server list (Overpass) per 1/64° grid cell in
  view (nearest the centre first, up to 9 cells, kept 7 days in up to 128 memory cells and 256
  shared disk cells) for tagged
  woodlands (`landuse=forest` or `natural=wood` with `leaf_type=broadleaved`, `needleleaved`, or
  `mixed`). Every forest touching a cell stays (including large forests whose centre lies outside
  the cell), drawn once per element across cells as a 20 dp badge under street names (broadleaf
  green with a leaf glyph, conifer pine green and mixed olive-green with forest trees), yielding to
  each other where crowded.
- From zoom 12, the layer also queries the [Places](settings-and-servers.md#server-lists) server
  list (Pinakes) across the expanded 1/16° view grid for places tagged with foraging terms
  (`foraging`, `mushroom`, `chanterelle`, `porcini`, `morel`), reads Nexus taggers for those tags
  via `by_ids` so several people tagging the same place add up, and merges any recent typed
  `Found` posts (within 12 months when experimental typed posts are on). Every shown find is
  snapped to a 0.01° grid cell (about 1.1 km north–south) and drawn as a tinted grid square with a
  centre tag badge under street names; like the rest of Nature's foraging forecast, it is off in Offline
  mode or without a connection. A foraging tag placed directly on an exact pin or node elsewhere
  remains public at that resource, while Nature draws and opens everything rounded to
  ~1 km.
- Tapping a 0.01° grid badge opens **Foraging forecast** for that find area about 1 km across (**View area**
  opens its public `geo:` place page where community Tags and Posts collect). The 0.1° cell sheet
  lists loaded grid finds under **Finds on Pubky** (with **Try again** if Pubky places could not be
  reached, stacking cleanly below on narrow or large-font screens) and offers **Share a find**; the
  forest sheet offers the same **Share a find** beside **View place**. The sheet and the picker
  name no grid: they say "Forecast for an area about 11 km across", "3 finds in 2 areas of about
  1 km, not their exact spots" ("not its exact spot" for one find) and "An area about 1 km
  across, not a find's exact spot", each size
  in the distance unit of Settings (about 6.8 mi and 0.6 mi in miles), and the weather as "Rain in
  the last 14 days: 42 mm, 14 mm of it in the last 5 days · Last 7 days: average 14 °C, low 8 °C".
  The temperatures follow the phone's temperature unit (Android 14's Regional preferences, else the
  region: °F in the US and its territories, the Bahamas, Belize, the Cayman Islands and Palau), and
  the rain is in inches to a tenth ("1.7 in") when Settings' distance is miles with feet, else in
  millimetres; the local picking rules say they are for the middle of
  the surrounding forecast area. Both share actions open a map picker showing the 0.01° square under the map's centre (starting at your location when known and
  inside the cell), evaluate local picking rules for the picked square, wrap **Cancel** and
  **Share here** when needed at large font sizes, and disable **Share here** when Settings →
  Local rules → **Mushroom picking bans** is on and picking is closed. With **Mushroom picking
  bans** off, the picker keeps the rule and shows "Sharing is on although picking is banned today"
  (or "at night") with a **Change** link to that page.
- **Map data** and the forecast sheet credit Open-Meteo (CC BY 4.0) while shown, and credit
  OpenStreetMap while forest leaf types are shown; at large fonts on narrow split screens each
  attribution row puts its link icon underneath when a word or host does not fit beside it.
- Tapping a 0.1° cell's centre badge opens **Foraging forecast**, showing the 14-day rain and 7-day
  temperature summary, any forest leaf types loaded in that cell (`"Forests loaded here: …"`, counted
  once per element), in-season species with their habitat and scores (matching species listed first
  when forest data is loaded, stacking each score cleanly under full-width species and habitat lines
  when a line wraps at large font sizes), verified local picking rules for the region at the cell's
  centre
  (noting that another canton or country can start inside the ~11 km cell; closed days, night
  restrictions, daily limits, protected areas and, in Switzerland, VAPKO inspection advice), and
  **"Forecast, not a guarantee. Never eat any wild mushroom unless you are certain of its identity."**
- Tapping a woodland badge at zoom 14 or closer opens **Foraging forecast** for that forest (its
  name and leaf type, rated by the best in-season species that matches its leaf type when weather
  data is available, in-season species sorted with species matching that forest type first, local
  picking rules, and **View place** to open its OpenStreetMap page).
- When a cell is tapped online, the app looks up the country and state/canton of that 0.1° cell's
  centre once per session via Search (Photon `/reverse`). The local rule itself is always shown,
  whether **Mushroom picking bans** is on or off. When Settings → Local rules → **Mushroom picking
  bans** is on (the default) and local law closes picking today or at night, the sheet highlights
  **Picking closed today** (or **Picking closed at night**) and mutes the rating pill; turning
  **Mushroom picking bans** off shows the same rule under "Sharing is on although picking is banned
  today" (or "at night") with a **Change** link to Settings → Local rules → **Mushroom picking
  bans**, without marking the sheet closed or disabling **Share here**.
  When Photon cannot be reached or the app has no rule for that region, the general reminder stays.
- When no Open-Meteo server answers for a cell in view, or two Overpass forest cell fetches fail in
  a row at zoom 14 or closer, the map's notice says "Can't reach the foraging forecast" and the panel
  says the same with **Try again**.
- The layer asks nothing while the page of typed coordinates or a dropped pin is open and you have
  not moved the map.

## Credits and Map data

The map always shows the copyright credits of the style and imagery it draws, from their
server-list entries, as one chip: "© OpenMapTiles © OpenStreetMap" on the default style
("contributors" is left out), joined by the short credit of each active map type or overlay
("© Mapterhorn", "Terrain Tiles", "© swisstopo", "USGS", "Sentinel-2 by EOX", "OpenRailwayMap",
"Waymarked Trails", "Panoramax", "BTC Map", "Open-Meteo", or a custom overlay server's name), or
every credit when none is a copyright or named chip credit. Each credit stays on one line whenever it
fits at the normal font size, while a longer custom credit wraps between its words instead of breaking
mid-word: where a credit is wider than the chip can grow (the largest font on a split screen), the
chip's text gets just small enough for it, never smaller than at the normal font size, and both the
credits chip and any wrapped "No sharper imagery here" pill hug their longest wrapped line. TalkBack reads it as "Map data" with
its credits. A tap opens **Map data**, a panel at the bottom with every credit of what the map
shows in full, each a link: the map's style and layers, search's sources while results are on the
map, the routing server's while a route is on it, and last **Report a map error**; at large fonts on
narrow split screens a row puts its link icon under the text when a word or host does not fit
beside it. The panel reaches at most under the status bar; on a short screen (a phone in landscape,
the largest font) its rows scroll under its title. See [Data sources](../data-sources.md).

The results, the route sheet and guidance show no credits of their own; the route sheet's **More**
opens Map data too. A search page that covers the whole map names its results' sources under them.

## When the map cannot load

The map tries the styles of its list in order (Settings → Map → map styles). When every one of them
fails, the map is blank and its notice says "The map could not load" with **Retry**
([Notices](#notices)).

- You do not have to tap Retry: the map tries the list again by itself, after 2 s, 5 s, 15 s and
  30 s, then once a minute, until a style loads. A map opened before the phone had a signal draws
  once it has one. The notice stays while it tries.
- It tries only while the map is on screen and the phone has a connection. When the connection
  comes back, or you come back to the map from another page or app, the next try is 2 s later.
- Without a connection the notice is "No map of this area on this phone" (a tap opens Offline maps),
  and with downloaded regions the phone draws them instead (see
  [Offline maps](offline.md#the-maps-style-without-a-network)).

## Notices

The map says one thing at a time, in one chip under the search bar: under the route panel during
route planning, under the banner during guidance, and at the top centre of the map beside a wide
screen's panel. A chip has an icon, a short text and at most one action. Its text fits one line at
the normal font and wraps, never cut, at a larger one. A chip whose tap opens something (the list of
missing parts, Offline maps) or moves the map (zoom in, go to nearest) ends with a chevron; a chip
with a named action (**Retry**, **Allow**, **Turn on**, **Try again**, **Install**) keeps that
action beside its text while the message fits on one line, and places it underneath at the end when
the message wraps.

| Priority | When | Chip | A tap |
| --- | --- | --- | --- |
| 1 | No map style could load, with a connection and Offline mode off | "The map could not load", in the error colours | **Retry** asks the style list again |
| 1 | In Offline mode or without a connection the phone has no map of the view, and the download chip does not apply. This includes a map whose styles failed without a connection | "No map of this area on this phone" | Opens Offline maps. Without a connection the map also comes back by itself once the connection does |
| 1 | A route guides you and the map cannot follow | Why ([Following you](directions.md#following-you)) | **Allow** or **Turn on** opens the setting that helps |
| 2 | In Offline mode or without a connection, the region of the view is not on the phone | The download chip ([Offline maps](offline.md#on-the-map)) | Downloads, or opens Offline maps |
| 3 | Results are open and you moved the map | "Search this area" | Searches the view ([Search](search.md#search-this-area)) |
| 4 (first) | The layer switched on last is on and draws nothing (until it draws, is dismissed, or the app restarts) | "Zoom in to see …", "Loading …", "No … here", "… needs a connection once", or "Can't reach …" | Zooms to its minimum zoom, moves to the nearest known place, or retries |
| 4 (else) | A service is missing, or the active layer's outage is the only missing service (or was dismissed there) | One part: its own text. More than one: "Some services can't be reached" | Opens the list of missing parts |
| 5 | An update is ready | "Update ready" | Installs it ([Updates](updates.md#where-a-found-update-shows)) |

- A chip waits while one of a higher priority shows, and shows when that one leaves. "Search this
  area" is an action, so it also shows under a priority 1 chip, 8 dp under it.
- A priority 1 chip says why the map is blank or cannot follow you: it cannot be put away. A build without regions keeps the older sentence without a connection: "The map
  could not load. Check your connection." with **Retry**.
- A swipe to the side puts away a chip of priority 2 ("Download …"), 4 or 5; TalkBack has the action
  Dismiss. A download chip stays away for that region, and the update chip, until the app starts
  again. The missing-services chip stays away only for the parts missing at that moment: another part
  that goes missing raises it again, and so does a part that answers and later goes missing again.
- In Offline mode or without a connection, no missing service is named: the offline icon in the
  search bar says it once.
- The chip names ten parts: "Can't reach your homeserver", "Can't reach Pubky places", "Can't
  reach street-level photos", "Can't reach map layers" (a [map layer](#layers) you chose), "Can't
  reach the Bitcoin layer", "Can't reach wheelchair access", "Can't reach the vegan layer",
  "Can't reach the motorhomes layer",
  "Can't reach trail conditions" and "Can't reach the foraging forecast". A failed search says so in its
  results, a failed route in the route sheet, a stop's missing departures on its page, and each
  only there. While the open results say that Pubky places do not answer, the chip leaves them out
  too.
- The list of missing parts is a sheet like Layers: each part in its own words and **Try again**,
  which asks each part's servers again at once: your homeserver (as when the connection comes back),
  the Pubky places of the view (further out than zoom 12, or before the map has rested anywhere, one
  small area at the view's centre, drawn nowhere, only to hear whether Pinakes answers), and the
  street-level photos of the open place or of the map's layer, and each map layer whose list had no
  server answering (the part waits until every one of those lists has answered, then leaves or
  stays with "Still no answer"). While they are asked the button says
  "Trying again…" (30 s at most). A part that answers leaves the list, and once none is left the
  sheet closes; tapping **Try again** while Pinakes is waiting on `429 Retry-After` leaves the
  cooldown untouched and shows "Busy, trying again shortly", while a part still missing after its
  answer leaves the line "Still no answer" under the button.
- A part that nothing on screen needs any more is taken back: closing the place whose street-level
  photos failed, or turning the photo layer off, takes "Can't reach street-level photos" away, and
  Try again takes back a part none of whose owners has anything to ask. Each owner takes back only
  its own outage: with the photo layer on and no server answering it, closing a place page (or one
  whose photos come) keeps "Can't reach street-level photos" on the map.
- An answer to something you just did (a failed write, "Copied", location refused) is a snackbar at
  the bottom, over the active sheet, search page, area picker, guidance or topmost open modal
  panel (above a modal panel while there is room under the status bar, else at its bottom), not a
  chip.
- A phone's results or place sheet raised over a chip covers it, and TalkBack skips it then. A short
  place page ends below the chip even at its top, so TalkBack still reads it there.

### Motion and TalkBack

- A chip comes in with a fade and a slide down by 8 dp (`Motion.effects()`), and leaves with a quick
  fade (`Motion.effectsFast()`). One that takes another's place cross-fades with it while the chip
  takes its new size (`Motion.spatialFast()`); a download's percent changes in place.
- With Android's animations removed, a chip shows and leaves at once.
- A new chip is a polite live region; a download's percent is not read out. A chip's tap says what
  it does ("Show what is missing", "Install", "Download", "Open offline maps").

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `map/MapScreen.kt`, `map/MapRoute.kt`, `map/MapRouteOverlays.kt`: the map screen, its live map, and its split style-layer and overlay hosts.
- `map/MapNotices.kt`: which notice shows, the chip, and the list of missing parts.
- `map/MapChrome.kt`: whether the map is turned or tilted, and when the zoom buttons show.
- `map/CameraMoves.kt`: every camera move with its animation, and following your location.
- `map/MapData.kt`: the credits chip and the Map data panel.
- `net/Connection.kt`: whether the phone has a connection.
- `map/LastMapView.kt`: the stored view.
- `map/MapPoiDensity.kt`, `map/PoiDensity.kt`: point-of-interest zooms per style.
- `map/MapPlacesLayer.kt`, `map/MapPubkyPois.kt`, `map/MapPlacesPins.kt`, `map/MapFuelPins.kt`, `map/ClusterPinPainter.kt`, `map/StyleIcons.kt`: Pubky places, highlights, single-pin kind badges, ambient zoom-15+ fuel price pills, and bitmap cluster badges.
- `map/MapTap.kt`: which place a tap opens.
- `map/MapLayers.kt`, `map/MapLayerStatus.kt`, `map/StyleFallback.kt`, `map/MapRetry.kt`: layers panel, per-layer active status and map notice messages, style list fallback,
  the list tried again by itself.
- `map/TransitVectorLayer.kt`, `map/TransitOverpassMap.kt`, `map/TransitVectorRouteSheet.kt`, `place/TransitOverpass.kt`: passenger vector transit layer (`transit_routes`, `transit_stops`), `z14+` Overpass fallback outside published regions, tap handling and route/corridor sheet.
- `config/ServerConfig.kt`, `config/ServerDefaults.kt`, `config/SatelliteImagery.kt`, `map/SatelliteOverlay.kt`, `map/LayerTilesOnMap.kt`: per-server raster tile size/zoom/coverage specs (`RasterTileSpec`), Satellite aerial layers and the hybrid overlay built from the loaded style's layers.
- `place/BitcoinPlaces.kt`, `map/BitcoinPins.kt`: the Bitcoin layer's list on the phone and its badges.
- `place/WheelchairPlaces.kt`, `map/WheelchairPins.kt`: the wheelchair access layer's cells from Overpass online, its offline reads from regions and areas, and its badges.
- `place/OverpassCells.kt`, `place/VeganPlaces.kt`, `map/VeganPins.kt`: shared Overpass cell grid and the vegan layer.
- `place/MotorhomePlaces.kt`, `map/MotorhomePins.kt`: the Motorhomes Overpass cell layer, offline reader and badges.
- `place/TrailConditions.kt`, `map/TrailLines.kt`: Overpass 1/64° `sac_scale` trail difficulty lines and Details.
- `place/ForagingForecast.kt`, `place/ForagingForests.kt`, `place/ForagingFinds.kt`, `place/ForagingRules.kt`, `map/ForagingPins.kt`, `map/ThemeFrame.kt`: Nature theme frame (`ThemeBar`, `natureThemeSlot`), Open-Meteo 0.1° foraging forecast, heat cells, Overpass 1/64° woodland leaf types, S2 0.01° Pubky foraging finds, local picking rules and sheet.

## Decisions

[Map and tiles](../decisions/map-and-tiles.md)
