# Map

The map fills the screen. You can pan, zoom, turn and tilt it, show your own position, open
points of interest and the places people referenced on Pubky, and switch on extra layers.

## What you can do

- See an online OpenStreetMap map in light or dark: as the phone, or as picked in Settings →
  Display → Theme (see [Settings](settings-and-servers.md#display)).
- Show your location with the my-location button. The app asks for the permission only then.
- See a compass while the map is turned.
- Tap a point of interest or a Pubky place to open its [place page](places.md).
- Long-press anywhere to drop a pin (see [Place pages](places.md#dropped-pins)).
- Open the **Layers** panel to switch on street-level photo coverage.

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
style stays in place, it is made again each time the map comes to rest, so the highlights and the
points of interest the app adds come back without another style. A rest while the read runs counts:
a read that fails then is made again as soon as it ends, without the user moving the map.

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

## Pubky places on the map

The map shows the places people referenced on Pubky: places someone tagged, posted about or put in
a collection. They come from Pinakes, from zoom 12, clustered.

- Places only in Pinakes' catalogues (every point of interest of OpenStreetMap) are left out
  (`referenced=true`).
- Where an area holds more than the map takes, the most active are kept.
- The layer asks Pinakes for the referenced places of the view grown by half and widened to a
  1/16° grid, at most 1,000 places. MapLibre clusters them.
- When no Pinakes server answers, the map's status line says so. Places of
  [downloaded areas](offline.md#pubky-places-of-an-area) still show.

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
The other Pubky places stay teal dots.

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
name beside it. (The map lays out its labels a moment after the place stops being a dot.)

A tap on a Pubky place's dot, a bookmark's badge or a search result's pin opens that place, also
when its list changed just before the map drew it again: the area's places read again after a pan,
another bookmark removed, the results read again. A Pubky place's dot still drawn after the place
became a highlight opens that place from as far as any dot is hit (16 dp from its point along each
axis), not only within the 12 dp a highlighted node's point counts, and also when the place is a
way or a relation. Another dot at the tap that is still a dot wins over it. A dot whose place left
the area's places (read again after a pan), or a badge or pin no longer in its list (a removed
bookmark), opens nothing by itself; the tap goes on as above.

## Layers

The **Layers** button sits above my location wherever my location does not ride on a results or
place sheet: on the map alone, with a place card, or beside a tablet's panel. It opens a panel at
the bottom with one switch, **Street-level photos**. See
[Street-level photos](street-level-photos.md#map-layer).

## Credits and the status line

The map always shows the credits of the style it draws (see
[Data sources](../data-sources.md)). When a service is missing because every server of its list
failed, the map names it in a line at the top (see
[Settings and servers](settings-and-servers.md#when-a-service-is-missing)). The line wraps instead
of cutting a part off, so with several parts missing or at a large font every part stays readable.
A phone's results or place sheet raised over that line and "The map could not load" covers them;
TalkBack then skips them too, and reads them again once the sheet is lowered. A short place page
ends below them even at its top, so TalkBack still reads them there.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `map/MapScreen.kt`, `map/MapRoute.kt`: the map screen and its live map.
- `map/LastMapView.kt`: the stored view.
- `map/MapPoiDensity.kt`, `map/PoiDensity.kt`: point-of-interest zooms per style.
- `map/MapPlacesLayer.kt`, `map/MapPubkyPois.kt`, `map/StyleIcons.kt`: Pubky places and highlights.
- `map/MapTap.kt`: which place a tap opens.
- `map/MapLayers.kt`, `map/StyleFallback.kt`: layers panel, style list fallback.

## Decisions

[Map and tiles](../decisions/map-and-tiles.md)
