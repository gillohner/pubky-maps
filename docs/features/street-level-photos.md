# Street view and street-level photos

Street view walks through Panoramax' street-level photos inside the app. Panoramax is an open,
federated photo service. Its photos show on a place page, its coverage on the map, and both open
street view.

## What you can do

- Switch on **Street view** in the Layers panel to see where Panoramax has photos, as blue lines.
- Tap a blue line or a photo's point on the map to open street view there.
- Tap one of a place's photos to open street view at it, looking at the place.
- In street view, look around a 360° photo, zoom, and walk: along the street the photos were taken
  on, and into other streets photographed close by.

## Photos on the place page

The page shows Panoramax' photos that are:

- taken 3 to 40 m from the place's own point;
- with the place within 60° of where the camera looked, or 360° photos;
- nearest first, one per sequence (a walk or drive past takes many nearly equal frames);
- at most six, in a row that scrolls sideways.

Each photo shows who took it (wrapping up to four lines; TalkBack reads the full name) and the month, and is one TalkBack stop naming
both. Under the row, each licence of the photos shown (CC BY-SA 4.0, Etalab 2.0) opens its text. Each
thumbnail loads from the Panoramax instance that holds it.

A photo whose thumbnail does not load is left out, and so is the section without photos.

## Street view

Street view fills the screen with one photo on a dark stage, using the instance's 2048 px copy.

- **Look around.** A 360° photo turns with a drag and zooms with a pinch (up to 4 times). It is
  shown unrolled, as tall as the stage (on a wide tablet as wide as it), so a phone shows about 80°
  of the turn. A flat photo is fitted whole, its thumbnail standing in until the larger copy loads,
  and zooms with a pinch; it looks where its camera looked.
- **Where it opens.** From a place's photo it looks at the place. From the map it looks where the
  photo's camera looked. A step keeps the direction you look in.
- **Walk.** Each step has a round arrow on the road, pointing where its photo was taken: the next and
  the previous photo of the sequence, and the nearest photo of each other sequence within 15 m (at
  most four, and none within 25° of an arrow already there, so two drives along one street show one
  arrow). An arrow outside the view stands at the edge of its side, and one behind you under the
  others; arrows that share such a spot stand side by side behind, or one over the other at an
  edge, up to under Back, then in a column further in. On a flat photo fitted with bars beside it
  (a phone on its side), an arrow in view stands over its direction in the photo. A tap on an arrow,
  or on the road (the lower half of the photo) within 30° of an arrow's direction, steps there. The old photo fades out as it grows a little, the new one fades in.
- **Where you are.** A 112 dp minimap at the bottom start shows the map the main map draws, north
  up at zoom 17, with a dot where the photo was taken and a cone as wide as the view (20° to 120°)
  where you look. It moves along with each step.
- **Credits.** A card beside the minimap names who took the photo (on one line; the place page's
  row wraps up to four lines), the month, "360° photo" for one, and its licence ("Panoramax,
  CC BY-SA 4.0"), which opens the licence's text. Its flag button, **Report**, opens the photo on
  the Panoramax instance that holds it, where it is reported.
- **While it loads.** Before the first photo: "Loading street view…". A step to a photo not known
  yet keeps the current photo until the new one is there.
- **When it fails.** No server answered for the first photo: "No Panoramax server could be reached."
  with **Try again**. A step that fails keeps the photo and shows "Couldn't reach Panoramax" with
  **Try again** at the top. A photo the first server that answers does not hold: "Panoramax has no
  photo here.", or over the current photo "That photo is gone".
- **Back** returns to the page or the map it was opened from, and stops what street view was asking.

### Steps without waiting

After each photo shows, street view asks for the photos of its next and previous steps and loads
their larger copies, and asks for the photos around it for the turns and loads theirs too. A step
or a turn to one of them shows it at once, its picture loaded. A cold step on the federation's index takes about 0.6 s (the photo's
answer about 0.15 s, its 2048 px copy about 0.4 s, measured on a wired connection); a step asked for
ahead takes no request.

The last 64 photos and their turns are kept for steps back, so a long walk does not grow the
memory. The pictures are in the app's image cache.

### TalkBack

- The photo is one stop: "Street view, photo by Koreller, Jul 2025, looking north-east". It is a
  polite live region, so a step or a turn is announced. Its actions **Turn left** and **Turn right**
  turn a 360° photo by 45°.
- Each arrow is a button that says which step it is, how far (in the active
  [Distance](settings-and-servers.md#map) unit) and which way: "Next photo, 6 m ahead",
  "Previous photo, 6 m behind", "Other street, 9 m to the right".
- The minimap says nothing of its own: the photo says which way you look.

### Remove animations

With Android's animator duration scale at 0, a step shows the new photo on the next frame, and the
minimap jumps.

## Servers and requests

Photos come from the Panoramax server list: the federation's index `api.panoramax.xyz`, then the
OpenStreetMap France and IGN instances.

- A place's photos are asked once while the app runs. The answers for the last 32 places are kept;
  after an outage the next opening asks again.
- The server learns the point of each place opened, each photo street view shows or asks ahead, a
  30 m box around each photo shown (for the turns), and the box around a tapped line.
- A page without its own point (a map view, a search centre) asks nothing.
- A point of your own asks nothing: typed coordinates, a dropped pin, or such a point bookmarked.
- When every server fails for a place page, the map's notice names street-level photos. Street view
  says its own failures on its screen and leaves the map's notice out.

## Map layer

The **Layers** button (see [Map](map.md#layers)) opens a panel with the detail **Street view**. It is
off until you turn it on, and the choice is kept in the settings.

When the layer is on:

- The map draws where Panoramax has photos as Google Maps draws its Street View layer, in blue:
  - from zoom 3 to 7, Panoramax' coverage grid as dots, stronger where there are more photos;
  - from zoom 7, a line along each sequence;
  - from zoom 16, each photo's point: a dot for a 360° photo, a dot with a cone towards where the
    camera looked for a flat one.
- The layer draws above the base map's fills, buildings, roads and bridges and under the street
  names, place names, route and pins after them (also over Satellite and in both light and dark
  themes; thin border lines that sit after street names in a dark style may cross over it).
- A tap on a line opens street view at the nearest photo of that sequence, looked for as far from
  the tap as the 16 dp a tap may miss by cover on the ground at the map's zoom, half again (at
  least 15 m, at most 2 km); a tap on a point opens that photo. A place under the tap (a Pubky
  place or a point of interest) opens first. A tap on neither goes through to the map.
- The credits chip and Map data panel name Panoramax.

The lines start at zoom 7 because Panoramax' tiles have them from zoom 6 only, and one such tile over
France is about 2.8 MB. The grid is read from the tiles of zoom 5 (about 0.1 MB) and drawn larger at
zoom 6 and 7, so the map never loads a tile of zoom 6.

While the panel is open, the controls behind it are out of TalkBack's reach and the map's messages
show just above it.

### Where the tiles come from

The tiles come from the first server of the Panoramax list whose map style
(`/api/map/style.json`) names them over https. Plain http is allowed only on the phone itself, as
the app allows. The style is asked once per list while the app runs. MapLibre does not tell when
tiles fail, so a server whose style answered keeps the layer.

The server learns the tiles the map shows, as the map style's server does.

When no server answers, the map's notice names street-level photos, and the panel says so with
**Try again**. Switched off, nothing is asked and the notice goes. Closing a place page, or a page
whose photos come, leaves the layer's outage on the map: only the layer's own answer or switching
it off takes it back.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `place/StreetPhotos.kt`, `place/StreetPhotosSection.kt`: the place page's photos, and reading
  Panoramax' answers.
- `place/StreetWalk.kt`: the walk (photos by id, the photos around one, turns, asking ahead).
- `place/StreetViewer.kt`: street view's screen; `map/StreetMinimap.kt`: its minimap.
- `place/StreetPhotoLayer.kt`, `map/StreetPhotoCoverage.kt`, `map/MapLayers.kt`: the map layer and
  its taps.

## Decisions

[Places](../decisions/places.md#street-level-photos)
