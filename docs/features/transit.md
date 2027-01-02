# Public transport directions

The **Transit** tab in the route panel plans public transport trips worldwide from your position or
a chosen start to any place.

## What you can do

- Tap **Transit** in the route panel to see upcoming trains, subways, trams, buses and ferries.
- Choose **Depart at** or **Arrive by** with a day and time, or reset to **Now**.
- Tap **Earlier** or **Later** to load earlier or later connections.
- Tap any trip in the list—or tap the preview card when the sheet is pulled down—to open its
  detailed trip page; drag the sheet down and swipe left or right between cards to preview routes
  on the map.
- On the trip page, fold open intermediate stops on any leg, tap a leg or stop to move the map
  there, open any stop's place page (with its departures), tap a line or train name to see the
  whole run of that train, or tap **Start** to follow the trip live.

## Trip list and map preview

- On a phone, the sheet opens halfway up when trips arrive so you can read the trip list and see the
  selected trip on the map together. Dragging the sheet down shows one swipeable trip card over the
  bottom edge so most of the map stays in view.
- Each box-free trip row shows planned door-to-door start and arrival times in the stop's local time zone
  (including initial and trailing walks so the times match the duration and **Arrive by** shows
  when you reach the destination, with a day label when on another day or departing an hour or more
  later, matching the trip header across midnight with `"Sun 00:15"`), real-time delay in red,
  duration and number of changes, coloured line badges, walking time to the stop, boarding platform
  (`Stop C` for bus/tram/ferry, `Pl. 11` for trains) and a small people icon when 1st or 2nd class
  occupancy is medium or high (read aloud in full by TalkBack); when times and delays leave too
  little room on one line (narrow split-screen windows or large fonts), duration and changes move
  cleanly onto a line below the departure-to-arrival times (with the arrow pointing toward arrival
  in both left-to-right and right-to-left layouts) instead of truncating. Inline icons across the trip list
  and trip page (mode badges, walk badges, leg chevrons, occupancy, tight-change warning, timeline
  walk/transfer icons and stop-list chevron) scale with the font size. Fields that a feed does not
  provide
  (such as platforms outside Switzerland/Germany or occupancy outside Switzerland) are left out.
- The selected trip is drawn on the map with dashed walking legs, transit legs in each line's own
  colour (lightened in dark mode for contrast) over a light or dark casing, small circles for
  intermediate stops and larger rings for boarding, alighting and transfer stops.
- In Offline mode, the sheet says `"Transit needs a connection"` with **Turn off Offline mode**. When
  the timetable has no service between the ends, it says `"No transit trips found"`. The **Depart
  at / Arrive by** time control stays visible in both states so you can choose another time or
  switch back to **Now**.

## Trip page and full vehicle run

- The trip header shows the trip's times (including `"Today …"` when departing later and
  `"Tomorrow …"` or weekday on another day, using the same day/clock rules as the trip card across
  midnight), total duration and changes; a continuous, box-free vertical timeline connects dotted
  walking/transfer segments with solid coloured transit lines.
- Each leg lists its boarding and alighting times (with real-time delays in red), direction
  (`→ headsign`), line badge and train/line name, a small people icon on train legs with medium or
  high occupancy, and boarding/alighting platform (`Stop C` for bus/tram/ferry, `Pl. 11` for trains,
  highlighting changed platforms in red).
- Transfers between transit legs show the change wait time and any transfer walk distance and time,
  or `"Stay on board"` when continuing on the same vehicle (`interlineWithPreviousLeg`). Walking
  distances follow [Distance](settings-and-servers.md#map) in Settings (`m`/`km`, `ft`/`mi` or
  `yd`/`mi`).
- Cancelled transit legs and missed connections (arriving after the next leg departs or with less
  time than the smaller of the planner's walk duration and `distance / 1.2 m/s`) are flagged in red
  on the trip card, on the affected transfer, and in a banner at the top of the trip page with a
  one-tap **Next option** button (or **Load later trips** when no later option is loaded yet).
- Tight connections (not cancelled, missed, or stay-on-board, and with shorter change time than the
  transfer walk needs at `1.2 m/s`, or the leg's walk duration when no distance is given) show
  `"Tight change"` with a warning icon in the normal text colour on the trip card, and on the trip
  page show `"Tight: 4 min for 330 m"` on the affected change row with a plain **Next safer trip**
  button underneath when a later safer trip is already loaded.
- Legs with intermediate stops show a plain-text `<N> stops` toggle (collapsed by default) listing
  every intermediate stop with arrival/departure times and platforms.
- Tapping a leg's line badge row opens the full vehicle run from `/api/v5/trip` (cached in
  memory for two minutes), draws its full route on the map (or `"Stops only"` with no invented line
  when `/api/v5/trip` omits geometry), and shows the operator name and every stop with **Board**
  and **Get off** around the segment you ride; on narrow screens or large fonts, the line title and
  destination (`→ headsign`) wrap onto multiple lines and stack below the line badge when needed so
  long headsigns stay readable without mid-word breaks. The same `/api/v5/trip` reader and full-run
  timeline also serve vehicle runs opened from a stop's
  [Departures](departures.md#viewing-a-departures-route-and-stops). Tapping a stop's name opens
  that stop's place page; tapping a stop's time/dot focuses the stop on the map; tapping a ride
  duration, walk or transfer focuses it on the map.
- On a narrow window at a large font (narrower than about 330 dp at 200 %, 285 dp at 150 % or
  255 dp at 130 %, as a split screen), the trip page's times go on their own line above each stop
  and walk instead of in a column beside the line, so the stops, rides and changes use that width
  and keep their words whole ("Missed connection", "23 min · Non-stop"); an intermediate stop's
  times read `21:12–21:14`, and tapping a time still focuses its stop on the map. A stop the
  timetable gives no time for has no time line: its dot is then the map button, a full finger
  wide, and its name starts a little further in. A vehicle's whole run, from a trip or from a
  stop's departures, does the same, so "Zug Bahnhofplatz" is never cut to "Zug Bahnhofpl…". A phone
  360 dp or wider keeps the time column at every font size.
- A walk's distance never splits from its unit when its line wraps: "3 min walk (190 m)" moves
  "(190 m)" to the next line whole, never "(190" over "m)"; the same holds for "Walk 3 min (180 m)"
  and "Tight: 4 min for 330 m".
- Times and change counts keep their numbers too: a trip card's and the trip page's "1 h 5 min ·
  1 change", a ride's "23 min · Non-stop", a walk's "Walk 3 min" and a change's "5 min change ·
  3 min walk" break only between facts or words, never "3" over "min" or "1" over "change"
  ("1 h 5 min" may still break between "1 h" and "5 min").
- A line tapped on the map keeps its stop count whole in the same way: "SBB CFF FFS · 2 stops in
  view" wraps as "SBB CFF FFS ·" over "2 stops in view" (or after "stops"), never "· 2" over
  "stops in view".

## Following a trip

- Tap **Start** in the trip page header to follow the selected trip live on the map.
- The top banner shows the next step (walking distance to a stop, boarding time and platform,
  next stop along the ride, or transfer), highlights the next stop on the map, and shows a
  **"Get off at the next stop"** notice when approaching your alighting stop (after the last
  intermediate stop, or within 1 km / 3 min on a non-stop leg).
- Progress tracks your GPS position along each leg and falls back to the trip's live timetable
  when no fix is available (such as underground). With voice guidance on, key milestones
  (boarding, **"Get off at the next stop"**, transfers, disruptions, and arrival) are spoken once
  per leg.
- While the trip page or live trip following is open on screen (and not in Offline mode), remaining
  transit legs refresh every 60 seconds via `/api/v5/trip` (or `/api/v5/plan` when legs have no
  trip ID) for live delays, platform changes, and cancellations. Live refreshes and clock ticks
  pause when the app leaves the screen and resume immediately on return (refreshing at once if the
  last answer is over 60 seconds old).
- When a live delay causes a missed connection, a leg is cancelled, or a departure passes while
  still at the boarding stop, the app automatically searches `/api/v5/plan` from your position for
  the next viable trip, or shows a red banner with **Re-plan** to retry on demand.
- **Back** or **End** stops following and returns to the trip page.

## Servers and caching

- Trips come from the **Transit routes** server list (Settings → Server lists → Directions), using
  [Transitous](https://transitous.org) (`/api/v5/plan`) by default with a contact `User-Agent` and
  a visible link to `https://transitous.org/sources/` (**Timetable: Transitous sources**) under the trips.
- When both ends lie in Switzerland (`45.81°..47.81° N`, `5.95°..10.50° E`), the app also asks the
  **Departures** list's Transport API server (`/v1/connections`) in parallel for 1st/2nd class
  occupancy and fallback platforms/delays, and credits it under the trips (**Occupancy:
  opentransportdata.swiss**). Each attribution credit link in the trip list, trip page, and
  vehicle run is a 48 dp minimum touch target, and a credit that does not fit on one line breaks
  between words or after the dot of a host name ("opentransportdata." / "swiss"), never between two
  letters, unless that part alone is wider than the line (below about 270 dp at 200 %).
- The app asks once per search, never while typing or panning, and caches answers in memory for two
  minutes so switching between mode tabs does not re-query the server.

## Code

- `shared/src/commonMain/kotlin/to/pubky/maps/routing/Transit.kt`: trip models, MOTIS 2 and
  Opendata.ch parsers, transfer/missed-connection detection, full-run parsing and contrast-checked line badges.
- `shared/src/commonMain/kotlin/to/pubky/maps/routing/TransitGuidance.kt`: `TransitProgress`,
  GPS + clock step tracking (`"Get off at the next stop"`), and live `/api/v5/trip` / `/api/v5/plan` merging.
- `shared/src/commonMain/kotlin/to/pubky/maps/routing/TransitClient.kt`: `HttpTransitRouting`
  (`/api/v5/plan` and `/api/v5/trip`), 2-minute memory caches, contact User-Agent, `OfflineModeGate` and `ResponseSizeLimit`.
- `shared/src/commonMain/kotlin/to/pubky/maps/routing/TransitViews.kt`: `TransitTripList`,
  `TransitPreviewPager`, `TransitTimeHeader`, `TransitTimeDialog`, `TransitTripDetailView` and `TransitTripRunView`.
- `shared/src/commonMain/kotlin/to/pubky/maps/map/TransitRouteLine.kt`: map layers for walk legs,
  coloured transit lines, stops and focused stop highlights.

## Decisions

[Directions](../decisions/directions.md#public-transport)
