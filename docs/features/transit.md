# Public transport directions

The **Transit** tab in the route panel plans public transport trips worldwide from your position or
a chosen start to any place.

## What you can do

- Tap **Transit** in the route panel to see upcoming trains, subways, trams, buses and ferries.
- Choose **Depart at** or **Arrive by** with a day and time, or reset to **Now**.
- Tap **Earlier** or **Later** to load earlier or later connections.
- Tap any trip in the list—or drag the sheet down and swipe left or right between cards—to preview
  its route on the map.

## Trip list and map preview

- On a phone, the sheet opens halfway up when trips arrive so you can read the trip list and see the
  selected trip on the map together. Dragging the sheet down shows one swipeable trip card over the
  bottom edge so most of the map stays in view.
- Each trip card shows planned departure and arrival times in the stop's local time zone (with the
  short weekday on another day), real-time delay in red, duration and number of changes, coloured
  line badges, walking time to the stop, boarding platform and 1st/2nd class occupancy where known.
  Fields that a feed does not provide (such as platforms outside Switzerland/Germany or occupancy
  outside Switzerland) are left out.
- The selected trip is drawn on the map with dashed walking legs, transit legs in each line's own
  colour over a light or dark casing, small circles for intermediate stops and larger rings for
  boarding, alighting and transfer stops.
- In Offline mode, the sheet says `"Transit needs a connection"` with **Turn off Offline mode**. When
  the timetable has no service between the ends, it says `"No transit trips found"`.

## Servers and caching

- Trips come from the **Transit routes** server list (Settings → Server lists → Directions), using
  [Transitous](https://transitous.org) (`/api/v5/plan`) by default with a contact `User-Agent` and
  a visible link to `https://transitous.org/sources/`.
- When both ends lie in Switzerland (`45.81°..47.81° N`, `5.95°..10.50° E`), the app also asks the
  **Departures** list's Transport API server (`/v1/connections`) in parallel for 1st/2nd class
  occupancy and fallback platforms/delays.
- The app asks once per search, never while typing or panning, and caches answers in memory for two
  minutes so switching between mode tabs does not re-query the server.

## Code

- `shared/src/commonMain/kotlin/to/pubky/maps/routing/Transit.kt`: trip models, MOTIS 2 and
  Opendata.ch parsers, occupancy enrichment and contrast-checked line badges.
- `shared/src/commonMain/kotlin/to/pubky/maps/routing/TransitClient.kt`: `HttpTransitRouting`, 2-minute
  memory cache, contact User-Agent and `OfflineModeGate`.
- `shared/src/commonMain/kotlin/to/pubky/maps/routing/TransitViews.kt`: `TransitTripList`,
  `TransitPreviewPager`, `TransitTimeHeader` and `TransitTimeDialog`.
- `shared/src/commonMain/kotlin/to/pubky/maps/map/TransitRouteLine.kt`: map layers for walk legs,
  coloured transit lines and stops.

## Decisions

[Directions](../decisions/directions.md#public-transport)
