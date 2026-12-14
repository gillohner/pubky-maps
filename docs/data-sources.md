# Data sources and attribution

The app uses only public sources that need no key. Each one is credited where its data shows.

## Sources

- Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), available under the
  Open Database Licence.
- Map tiles and styles: [OpenFreeMap](https://openfreemap.org) (styles Liberty and Dark, built on
  [OpenMapTiles](https://www.openmaptiles.org/)), with [VersaTiles](https://versatiles.org) (Colorful
  and Colorful Dark) as the fallback.
- Search: [Photon](https://photon.komoot.io) by komoot (OpenStreetMap data), and Pinakes.
- Place details of offline areas: Overpass (OpenStreetMap data).
- Routes: [Valhalla](https://github.com/valhalla/valhalla) on [FOSSGIS](https://www.fossgis.de)' public
  server (OpenStreetMap data), credited under each route.
- Departures: Opendata.ch's [Transport API](https://transport.opendata.ch), from the Swiss national
  timetable on [opentransportdata.swiss](https://opentransportdata.swiss), credited under a stop's
  departures.
- Street-level photos: Panoramax (CC BY-SA 4.0, Etalab 2.0), credited under each photo.
- Pubky data: Pinakes (place cards with their own credits) and Nexus (Tags, Posts, counts).
- Icons: [Material icons](https://github.com/google/material-design-icons) (Apache-2.0).

## Where credits show

- The map always shows the credits of the style it draws.
- Settings → Map data lists every source of the map and of search.
- A route's credits (the routing server and "Report a map error") are in the map's Map data panel while it shows.
- A credit's "©" stays on the line of the name it goes with when a line wraps.

The server defaults, with each server's credit, are in
`shared/src/commonMain/kotlin/to/pubky/maps/config/ServerDefaults.kt`.
