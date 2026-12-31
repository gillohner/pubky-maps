# Map links

Links from other map apps open in Pubky Maps. The map moves to the place, pins it and shows its
place page.

## What you can do

- Tap a `geo:`, `om://` or `cm://` link in another app.
- Tap a Google Maps, Apple Maps, Waze, OpenStreetMap, OsmAnd, Organic Maps, CoMaps or HERE web link,
  once you let the app open them.
- Share a link as text from another app's Share menu to Pubky Maps.
- Open or share a GPX file: its track and waypoints show on the map (see [Tracks](tracks.md)).
- Open a Google Maps (`origin=` / `waypoints=` / `/dir/`) or Apple Maps (`source=` /
  `waypoint=` / `daddr=`) directions link with a start or intermediate stops: Pubky Maps opens
  the destination and starts route planning with the start (when given), stops in order, and
  travel mode. The route's start and stops stay off Pinakes and Nexus.
- Open a place or a multi-stop route in another map app from the place page's **Open in** menu or
  the route sheet's **More** menu (see [Settings](settings-and-servers.md#open-in-other-apps)).

## How a link opens

- The map moves to the place, pins it, and shows it with its name, where it is and **Share**, as a
  place page. Share sends the name plus an openstreetmap.org link.
- The map moves there once per link opened: coming back from Settings keeps where you moved the
  map, and the same link opened again moves it again. A link opened after the phone stopped the app
  in the background moves the map too, also when the app comes back on another page or Android
  closed its screen meanwhile to free memory. A link that has not opened yet is dropped when the map
  screen closes for good, or when the app starts afresh (for example after you removed it from the
  recent apps): a later start never opens an old link.
- Short links (`maps.app.goo.gl`, `maps.apple/p/`) are followed by their redirect header only
  (except in [Offline mode](offline.md#offline-mode), which uses the link text alone and shows
  `"Short links need a connection"` without touching the network). While that sheet stays open,
  Pubky Maps keeps the shared text and asks once more when a connection returns or Offline mode
  is switched off (and stops once the sheet is closed or replaced).
- While a link or a route link's stops are still being resolved, the opening sheet ("Opening the link…") shows.
- The place's name and point come from Pinakes when it knows the link, else from the link text.
- Opening a link asks the Pinakes server list.
- The link you had stays the place's URI. Tags and Posts go on it.

## Code

- `core/map-links`: the Rust crate that reads and builds map links. Its
  [README](../../core/map-links/README.md) lists every format.
- The core exposes it to Kotlin (see [core/README.md](../../core/README.md)).
- `shared/src/commonMain/kotlin/to/pubky/maps/links/`: `MapLinks.kt`, `LinkedPlaces.kt`,
  `IncomingLinks.kt`, `OpenIn.kt`.

## Decisions

[Map links](../decisions/map-links.md)
