# Tracks

A GPX file from another app shows its track on the map: a hike you downloaded, a ride a friend
sent, a route planned on a website.

## What you can do

- Open a `.gpx` file from a file manager, a browser's downloads or a messenger, and pick Pubky Maps.
- Share a GPX file to Pubky Maps from another app's Share menu.
- See the track's name and length in its card; tap **X** or Back to close it.

## How a track opens

- The map comes forward from any page. Once the file has a track, search and the open place close
  and the map fits the whole track above its card, once per file opened. Coming back from Settings keeps where you moved the
  map; the same file opened again fits it again.
- The track is a purple line with a darker edge, under a route's blue line and under every pin. Its
  parts (each recorded segment, each route of the file) are drawn apart; the gaps between them are
  no length.
- The card shows the track's name, its length ("Track · 12 km", "in 3 parts" when it has more than
  one) and "From a GPX file". The name is the file's own (`metadata/name`), else its first track's
  or route's, else the file's name without `.gpx`, else "Track".
- A place you tap, a search or directions show over the track; the track's card comes back when they
  close. The line stays until you close the track or open another file.
- The track is not kept: it is gone after the app is closed by the phone or by you.

## What is read

- The points of tracks (`trk`, `trkseg`, `trkpt`) and routes (`rte`, `rtept`) of GPX 1.0 and 1.1.
  Waypoints, times, heights and extensions are not read.
- A point outside the world's coordinates, or without them, is left out. A part with fewer than two
  points is left out.
- Files up to 10 MB (about 100,000 points). A larger file says "This file is too large to open".
- A file with no track to show (only waypoints, another kind of file) says "This file has no track
  Pubky Maps can show"; a file that cannot be read (moved, deleted) says so. A track already shown,
  search and the open place stay.
- Only files whose app calls them GPX (`application/gpx+xml`, `application/gpx`,
  `application/x-gpx+xml`) and hands them over as `content://` are offered to Pubky Maps.

## Code

- `shared/src/commonMain/kotlin/to/pubky/maps/tracks/`: `Gpx.kt` (the reader), `TrackFiles.kt` (the
  track shown, its messages), `TrackCard.kt`.
- `shared/src/commonMain/kotlin/to/pubky/maps/map/TrackLine.kt`: the line on the map and its fit.
- `androidApp/src/main/kotlin/to/pubky/maps/android/tracks/AndroidTrackReader.kt` reads the file;
  `links/AndroidLinks.kt` (`trackFileUri`) takes it from the intent.

## Decisions

[Tracks](../decisions/tracks.md)
