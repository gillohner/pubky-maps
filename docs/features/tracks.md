# Tracks

A GPX file from another app shows its track and its waypoints on the map: a hike you downloaded,
a ride a friend sent, a route planned on a website, the places of a trip.

## What you can do

- Open a `.gpx` file from a file manager, a browser's downloads or a messenger, and pick Pubky Maps.
- Share a GPX file to Pubky Maps from another app's Share menu.
- See the track's name, its length, when a recorded track started and how long it took, how far it
  climbs and descends and its elevation profile in its sheet; drag the sheet down or press Back to
  close it (beside the map on a wide screen: **X**, which TalkBack calls "Close track", "Close
  waypoints" for a file of waypoints only).
- Touch or drag along the elevation profile (with TalkBack: swipe up or down on it) to see where
  that point of the track is on the map, how far along it is and how high. The map follows the
  point when it leaves the view.
- Tap a waypoint to open its page: its name and description from the file, its coordinates,
  Directions, Bookmark. A waypoint that is an OpenStreetMap place (each place of a Collection shared
  from Pubky Maps) opens that place's page, with its details, Tags and Posts.
- Tap **Start** on the sheet of any saved route or opened track with a line to begin turn-by-turn
  navigation along it (using the route's saved travel mode, or asking once for **Walk**, **Bike**,
  or **Car** in a scrollable dialog on an opened GPX track and remembering your choice while kept). Starting waits for a
  fresh (up to 5 s) precise (within 50 m) position—or shows `"Only approximate location is
  allowed"` immediately when only approximate location is allowed—before matching the track. Within
  50 m of the
  line it joins directly from the nearest point onward (or the start at a loop's trailhead); between
  50 m and 100 m it routes a short approach to that join point; farther away it routes to the start
  first and continues along the route in one guidance. Your place on the line follows you a short
  way at a time, so an out-and-back, a loop or a figure eight is followed on the part you are on.
  Off the route (after a gap in the signal, a shortcut), the app asks for no new route: tap
  **Continue from here** in the banner and it takes the route up at the nearest place, leading you
  there first when it is more than 50 m away ([Directions](directions.md#off-the-route)); until you
  first reach the line, leaving the approach leads back to its join point. When
  offline or when no road match is found, guidance follows
  the line itself without turn instructions, suppresses off-route warnings until you first reach
  the line, keeps straight segments across gaps between parts (noting `"This track has gaps; they
  are shown as straight lines."` when a gap exceeds 100 m), and says so in the banner; a road match
  that splits an out-and-back track into parts, stops more than 100 m from the track's end, or
  differs in length by more than a quarter falls back to following the line the same way.
- Tap **Directions to start** beside **Start** to get a route to where the track begins.
- Tap **More** (`⋮`) → **Reverse direction** to flip the track's start and end (also flipping its
  climb and elevation profile) without losing its saved route link.
- Tap the bookmark-add icon beside the buttons (TalkBack: "Keep track", "Keep
  waypoints", or "Kept in Routes") to keep the track under [You](you.md) → **Routes** (privately
  on your homeserver under `/priv/maps/v1/posts/` when signed in with **Typed posts (experimental)**
  on and the track has a line, else on this phone), or tap again to remove it with **Undo**. A
  private track opened from **Routes**, on this phone or another one signed in to the same pubky,
  shows as kept, so the same tap removes it instead of keeping it twice; a tap on Keep while
  kept routes are still loading waits until they settle and keeps the track only for the pubky
  signed in at the tap; a tap on a track shown as kept removes it at once, a phone copy whatever
  Experimental says. A
  track kept privately on your homeserver stores its simplified line, up to 98 waypoint coordinates
  and names, and totals (distance, duration, climb — keeping a zero side such as `↓ 0 m` when the
  other side climbs) without keeping segment breaks, per-point
  heights or timestamps, waypoint descriptions or links, extensions, or extra waypoints past 98.
  GPX files without timestamps are stored with `recorded = false` while keeping their climb on
  **You** / **Routes** and defaulting **Cut first and last 200 m** on when sharing from **Routes**. A
  file cut by 200 m carries the route's name as you see it, never the name, description or author
  inside the original file (its copyright stays); its waypoints outside the cut keep their names, descriptions and links.
- Tap the file icon beside the buttons (TalkBack: "Share track as GPX file", "Share
  waypoints as GPX file"): **Share as GPX file?** asks first and offers **Cut first and last
  200 m** (checked by default for any track with a line when long enough, disabled when too short)
  before handing the file to a friend or an app that leads you along it (OsmAnd, Komoot, a watch's
  app). When the file has no `<name>` inside (such as a private route opened from **Routes**),
  sharing it uncut writes the sheet's title as `<name>` inside the exported file while keeping the
  phone's copy unchanged.

## How a track opens

- The map comes forward from any page. Once the file has a track or a waypoint, search and the open
  place close and the map fits the whole track and its waypoints above its sheet, once per file opened. Coming back from Settings keeps where you moved the
  map; the same file opened again fits it again. A file opened after the phone stopped the app in
  the background is fitted too, also when the app comes back on another page.
- A file opened during navigation, or while you pick an area for offline maps, waits: navigation
  keeps running and the map keeps following you (or the area you frame). Once you end navigation or
  close the area picker, the place you were going to closes, the track's sheet shows and the map fits
  the track. A link from another app you open in the meantime ends navigation as usual and stays open;
  the track's sheet shows once you close it, and the map does not move to the track.
- The fit leaves out the sheet as tall as it is where it rests (a long name on two lines, a large
  font) with Layers, my location and the credits over it. On a small phone at a large font the track keeps
  at least 240 dp of the map, or half of it on a map lower than 480 dp, and the sheet may cover its
  lower end. On a wide screen the track is in the side panel and the fit leaves the panel's side.
- The track is a purple line with a darker edge, under a route's blue line and under every pin. Its
  parts (each recorded segment, each route of the file) are drawn apart; the gaps between them are
  no length.
- Each waypoint is a round purple badge with a flag, its name under it when the map has room and its
  style has labels (the badge stays when there is no room). Badges are above the Pubky places and under bookmarks and the open
  place's pin.
- A waypoint's page is a point of its own, as a dropped pin: "Waypoint" where a place's kind goes,
  named as the file names it, else by its coordinates. It is asked of no server.
- A waypoint whose link is an OpenStreetMap place's address (`https://www.openstreetmap.org/node/…`,
  `way/…` or `relation/…`, as Pubky Maps writes each place of a shared Collection) opens as that place,
  as a tap on it on the map would: its details, Tags and Posts are asked for, and Bookmark and Tag are
  of the place. The file's name shows until the place's card answers (also offline), the pin stays at
  the file's point, and when the card has no text of its own the file's description shows under
  **From the file** unless the loaded card already gives what it says (so a shared Collection's
  repeated `"Café · Napfgasse 4"` summary is hidden once the card answers). Other links are not opened.
- Its description shows under the buttons, where a place's text goes: the waypoint's `desc`, else
  its `cmt`. A Collection shared from Pubky Maps puts each place's summary there, so a Collection
  file opened in the app shows it again when offline or when the card lacks those details. HTML in it reads as text: its tags are dropped; a line
  break, paragraph, list item, heading, quote, table row or rule starts a new line (also when it is
  left open), an empty paragraph adds no blank line, and table cells are apart by a space. HTML's
  common entities read as their characters (`&eacute;` "é", `&#252;` "ü", `&ndash;` "–", `&#146;` "’"),
  also in a description without tags. Spaces and blank lines are kept to one, and a description
  longer than 2,000 characters ends at a word with "…" (without a space in its last 1,000, at the
  2,000th character, never inside an emoji, a flag or a letter and its accent). Only a
  description's first 64,000 characters in the file (its HTML with them) are read, so a file with a
  description of megabytes still opens at once.
- **Start** opens turn-by-turn guidance along the track's lines (matching the line onto roads via
  Valhalla `/trace_route` when online, or following the raw line without turns when offline or
  unmatched). Ending guidance cancels any running request and closes back to the track's sheet.
  Both the chosen travel mode and any **Reverse direction** state stay kept with the track across
  restarts.
- **Directions to start** opens the first point of the file's first track or route as a page of its
  own (the track's name, "Track start" where a place's kind goes, asked of no server, as a waypoint's)
  and asks for a route there from your location or the start you chose, as Directions on that page
  would. Closing the page brings the track's sheet back. A file of waypoints only has no such button.
- The sheet shows at its lowest stop the track's name and one line: its length ("Track · 12 km", "in 3 parts" when it has more than
  one, or miles/feet/yards from [Settings](settings-and-servers.md#map)), how long it took when the file has its times ("3 h 20 min"; TalkBack says "3 hours 20
  minutes"), how far it goes up and down when the file has its heights ("↑ 450 m ↓ 430 m", or `ft`
  when miles are active; TalkBack says "450 m up, 430 m down"), its waypoints ("· 4 waypoints"; "4 waypoints" alone for a file of waypoints only;
  "1000 of 1234 waypoints shown" for a file of more than the map shows) and "From a
  GPX file" under the profile at half. When the sheet says how long a track took, the start goes in front of that last line
  ("29 Nov 2026, 09:12 · From a GPX file"): the first time of its first part, in the phone's time
  zone. The name is the file's own (`metadata/name`), else its first track's or route's, else
  the file's name without `.gpx`, else "Track" ("Waypoints" for a file of waypoints only).
- A line of facts that wraps at a large font ends with the dot after a fact, so the next line never
  starts with "·"; the saved routes on Routes and You do the same (`factsLine` in `ui/FactsLine.kt`).
  Each number stays with its unit or word ("12 km", "in 3 parts", "4 waypoints", a route's "3 stops"),
  and the time stays whole ("1 h 35 min"), so a line never ends with "12" over "km".
- At half (the sheet's other stop, half the screen or as high as its content; tracks without heights open here so **Start** shows right away, and on short windows where the handle and header take more than half the sheet the header scrolls with the details once expanded—or at once when only one stop fits—so **Start** and the other buttons stay reachable), under the climb, the
  elevation profile: how high the track is from its start (left) to its end
  (right), a purple line filled below, between its lowest height (bottom line) and its highest (top
  line), both named at its right ("869 m", "408 m", or `ft` when miles are active in
  [Settings](settings-and-servers.md#map)). TalkBack reads it as "Elevation profile, lowest
  408 m, highest 869 m" (or `ft`). It shows when the sheet names a climb and the track has a length; the parts are drawn one after the
  other, as the gaps between them are no length.
- A touch on the profile marks that point: a line across the chart with a dot on the profile, how
  far along the track it is and how high at the chart's top, on the side away from the mark ("2.4 km ·
  729 m", or miles and feet under **Distance**), and a white dot ringed in purple on the track's line on the map. A drag runs the mark
  along the track; a finger past either end of the chart marks that end. The mark stays when the
  finger lifts or the phone turns, and goes with the sheet: a place, a search or directions opened over the track, Close
  or another file. TalkBack reads it after the chart's heights: "At 2.4 km, 729 m". The distance
  counts no gaps between the track's parts, as its length.
- When the mark leaves the map in view (under the search bar, under the sheet or off the screen, on
  a map zoomed into the track), the map pans, its zoom kept, so the mark is in the middle of the map
  above the sheet again, and again each time a longer drag takes it out. While the map moves (a
  track's fit, a fling) the mark waits for it to stop. A finger on the map stops the pan where it
  is; the mark's next move out of view pans again. A mark the phone kept over a turn does not move
  the map, and panning the map away from the mark leaves it there until the mark moves.
- With TalkBack, the profile is a slider: swipe up or down on it to move the mark a twentieth of the
  track forward or back; before the first mark it reads "No point marked", and the first swipe up
  marks a twentieth along.
- A place you tap, a search or directions show over the track; the track's sheet comes back when they
  close. The line stays until you close the track or open another file.
- The track stays on the phone until you close it or open another file: after the app was closed
  (by you or by the phone) it shows again with its sheet, and the map stays where you left it. A file
  opened as the app starts shows instead; one that shows nothing leaves the kept track. The track is
  never sent anywhere unless you share it, and is not in an Android backup.

## How a track is shared

- **Share as GPX file?** asks first before sending the file, warning that anyone you share it with
  can see its path and offering **Cut first and last 200 m** (`GPX_SHARE_TRIM_METERS`, checked by
  default for every track with a line whenever trimming leaves a line outside both 200 m end circles,
  disabled with "Too short to cut 200 m from both ends." otherwise; the dialog scrolls on short
  screens at large fonts). With trimming checked, both ends
  are cut until the line is both 200 m along and more than 200 m away from the original start and end
  as the crow flies, any later parts passing back inside those two 200 m circles are omitted as gaps
  between segments, and waypoints within 200 m of the original endpoints are omitted, while the file's
  own copyright (author, year and licence, such as OpenStreetMap's on a planned route opened from
  **Routes**) stays in the cut file; unchecked,
  Share hands over the GPX file as it came, all of it (times, extensions, waypoints past the first
  1,000), writing the sheet's title into `<name>` only when the file has none. It is named after the
  sheet's title (`Uetliberg.gpx`; characters file systems refuse become "-") and goes through the
  phone's share sheet, as a route's GPX does.
- The file is decoded from its BOM or XML encoding declaration (including Latin-1 / Windows-1252,
  UTF-16 and Japanese exports; a header naming `utf-16` on a plain UTF-8 file is ignored). When
  none is given, or the encoding is unknown, it reads as UTF-8 and falls back to Windows-1252; a
  file declared as UTF-8 (by header or BOM) whose non-ASCII bytes are nearly all valid UTF-8 keeps
  UTF-8 and replaces only broken bytes. It is kept and shared as UTF-8, with any non-UTF-8 XML
  encoding header updated to UTF-8. Points and times are not touched.
- The file is the copy kept on the phone, so a track shown again after the app was closed shares too.
  When the phone could not keep the copy (its storage full), Share says "This track could not be
  shared: the phone could not keep its file." A track closed, or another file opened, while its file
  is read is not shared.

## What is read

- The points of tracks (`trk`, `trkseg`, `trkpt`) and routes (`rte`, `rtept`) of GPX 1.0 and 1.1,
  and the file's waypoints (`wpt`) with their names and descriptions, the first 1,000 of them (the
  sheet counts the rest), and
  the first of a waypoint's links (GPX 1.1 `link href`, GPX 1.0 `url`) that is an OpenStreetMap
  place's address. Waypoints' heights and times, symbols, other links and extensions are not read.
- The climb comes from the points' heights (`ele`, the first of each point, between -500 and
  9,000 m). A height counts once it is 5 m or more above or below the last one counted, so a
  recording's jitter of a few metres adds nothing. Each part is counted on its own, the gaps
  between them are no climb. A point without a height is skipped; a part with fewer than two
  heights leaves the climb out, and so does a track that neither climbs nor descends.
- How long a track took comes from its points' times (`time`, the first of each point): from the
  first time of each part to its last, the parts added, the gaps between them not counted (a break
  in the recording). A time without a zone is read as UTC. It shows only when every part has two
  times or more, its last after its first and at most 7 days after it (a GPS receiver's first fix
  with a wrong date would read as years). Most planned routes have no times and show none; one whose
  app wrote the times it expects (Komoot, gpx.studio) shows how long those say.
- The profile is drawn from the same heights at 100 even steps along the track: each step the mean
  of the heights read in it, else the height between the points around it. Its lowest and highest
  heights are the lowest and highest read, so a short peak a step's mean flattens is still named.
  Each step is drawn at the middle of its part of the track, straight from one to the next and level
  for the half step at either end, and the mark reads its height from that line, so the height it
  names is the profile's at the distance it names.
- A point outside the world's coordinates, or without them, is left out. A part with fewer than two
  points is left out.
- A file that is not quite valid XML still reads: an element left open (a `<br>` or an `ele` without its
  end) ends where the element around it ends, an end tag in another case than its start (`<trkpt>` closed by
  `</TRKPT>`) ends it, and an end tag with nothing of its name open in any case is skipped, so the
  points and waypoints after it still show. HTML written as markup in a description, not as text,
  reads as the same HTML would as text.
- Files up to 10 MB (about 100,000 points). A larger file says "This file is too large to open".
- A file with neither a track nor a waypoint to show (another kind of file) says "This file has no
  track or waypoint Pubky Maps can show"; a file that cannot be read (moved, deleted) says so. A track already shown,
  search and the open place stay.
- Only files whose app calls them GPX (`application/gpx+xml`, `application/gpx`,
  `application/x-gpx+xml`) and hands them over as `content://` are offered to Pubky Maps.

## Code

- `shared/src/commonMain/kotlin/to/pubky/maps/tracks/`: `Gpx.kt` (the reader), `TrackFiles.kt` (the
  track shown, its messages), `KeptTrack.kt` (the track kept on the phone), `GpxTrim.kt` and
  `ShareGpxDialog.kt` (the confirmation dialog and 200 m end cut), `TrackCard.kt` (its sheet and
  panel), `ElevationChart.kt` (the sheet's elevation profile), `ProfileMark.kt` (the point a touch on
  it marks).
- `shared/src/commonMain/kotlin/to/pubky/maps/map/TrackLine.kt`: the line on the map, its fit and the
  profile's mark on it, kept in view;
  `TrackWaypoints.kt`: the waypoints' badges, the page a tap opens and the track's start.
- `androidApp/src/main/kotlin/to/pubky/maps/android/tracks/AndroidTrackReader.kt` reads the file;
  `links/AndroidLinks.kt` (`trackFileUri`) takes it from the intent.

## Decisions

[Tracks](../decisions/tracks.md)
