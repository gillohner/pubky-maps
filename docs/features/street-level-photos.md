# Street-level photos

Street-level photos come from Panoramax, an open, federated photo service.
They show near the end of a place page, open in the app's photo viewer, and can be drawn as a
layer on the map.

## What you can do

- See up to six photos of a place on its page, after "Also on".
- Open a photo large; turn a 360° photo around; switch to the place's other photos.
- Open the photo in Panoramax' own viewer to walk the street.
- Switch on the **Street-level photos** layer to see where Panoramax has photos.

## Photos on the place page

The page shows Panoramax' photos that are:

- taken 3 to 40 m from the place's own point;
- with the place within 60° of where the camera looked, or 360° photos;
- nearest first, one per sequence (a walk or drive past takes many nearly equal frames);
- at most six, in a row that scrolls sideways.

Each photo shows who took it and the month, and is one TalkBack stop naming both. Under the row,
each licence of the photos shown (CC BY-SA 4.0, Etalab 2.0) opens its text. Each thumbnail loads from
the Panoramax instance that holds it.

A photo whose thumbnail does not load is left out, and so is the section without photos.

## The photo viewer

The viewer shows the photo large on a dark stage, using the instance's 2048 px copy.

- A flat photo is fitted whole. Its thumbnail stands in until the copy loads.
- A 360° photo is shown at the least size that covers the stage, turned so the place is in the
  middle (from where the photo was taken and where its camera looked), and can be dragged around.
- A 360° photo without a larger copy is shown flat, as Panoramax' thumbnail of a 360° photo is a
  crop of its front.

Under the photo (beside it on a phone on its side):

- who took it and when;
- its licence, which opens its text;
- **Open in Panoramax**: the instance's own viewer, to walk the street;
- the place's other photos to switch to, the one shown outlined.

Opened again after the app was closed, the viewer asks Panoramax for the place once more.

## Servers and requests

Photos come from the Panoramax server list: the federation's index `api.panoramax.xyz`, then the
OpenStreetMap France and IGN instances.

- Each place is asked once while the app runs. The answers for the last 32 places are kept; after an
  outage the next opening asks again.
- The server learns the point of each place opened.
- A page without its own point (a map view, a search centre) asks nothing.
- A point of your own asks nothing: typed coordinates, a dropped pin, or such a point bookmarked.
- When every server fails, the map's line of missing parts names street-level photos.

## Map layer

The **Layers** button (see [Map](map.md#layers)) opens a panel whose **Map details** have a
**Street-level photos** toggle. It is off until you turn it on, and the choice is kept in the
settings. In Offline mode or without a connection it is greyed out and the layer is not drawn.

When the layer is on:

- The map draws where Panoramax has photos as Panoramax' viewer does: an orange line along each
  sequence from zoom 7, and each photo's point from zoom 16.
- The layer is over the base map's roads and areas but under its labels, the route and pins.
- The credits name Panoramax.
- The Layers button says "Street-level photos on" (with any other layer you added).
- Taps on the lines go through to the map.

While the panel is open, the controls behind it are out of TalkBack's reach and the map's messages
show just above it.

### Where the tiles come from

The tiles come from the first server of the Panoramax list whose map style
(`/api/map/style.json`) names them over https. Plain http is allowed only on the phone itself, as
the app allows. The style is asked once per list while the app runs. MapLibre does not tell when
tiles fail, so a server whose style answered keeps the layer.

The server learns the tiles the map shows, as the map style's server does.

When no server answers, the map's line names street-level photos, and the panel's line of layers
it cannot reach names them with **Try again**. Switched off, nothing is asked and the line goes.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `place/StreetPhotos.kt`, `place/StreetPhotosSection.kt`: the place page's photos.
- `place/StreetPhotoViewer.kt`: the viewer.
- `place/StreetPhotoLayer.kt`, `map/StreetPhotoCoverage.kt`, `map/MapLayers.kt`: the map layer.

## Decisions

[Places](../decisions/places.md#street-level-photos)
