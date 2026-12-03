# Decisions: tracks

Format and how to add one: [README](README.md).

## Opening GPX files

- 2026-12-02 **A GPX file opened or shared from another app shows its track on the map with a card (name, length, Close).** Showing a file someone sent is the smallest useful part of GPX import.
- 2026-12-02 **The track shown is kept on the phone (the file as it came, in the no-backup folder) until it is closed or another file opens, and shows again in the next run without moving the map.** CoMaps and OsmAnd keep an imported file shown until the user hides it; losing it whenever the phone stops the app in the background meant asking the other app for the file again. One kept track needs no list: its card's Close deletes it. A file can mark someone's home, so it stays out of backups and off the homeserver. (Replaces: the track is held for the app's run only.)
- 2026-12-02 **The app is offered only for files typed `application/gpx+xml`, `application/gpx` or `application/x-gpx+xml`, as `content://`.** Taking `application/octet-stream` (what some file managers call a `.gpx`) would offer the app for every unknown file; `file://` needs a storage permission the app does not ask for.
- 2026-12-02 **GPX is read by a small reader in shared Kotlin (elements, attributes, entities, comments, CDATA), not Android's XML parser.** The reader is common to the app's platforms and tested on the JVM; GPX needs nothing more.
- 2026-12-02 **Files over 10 MB are refused before parsing.** About 100,000 points, a day's recording at one point a second; more would make the map's line slow to draw.

## On the map

- 2026-12-02 **A track is purple (#8E24AA, edge #4A148C), 4 dp, under a route's blue line and the pins.** It stands apart from a route's blue, the red pins and the teal Pubky places, and a route planned along it stays on top.
- 2026-12-02 **The map fits a track once per file opened, above its card (112 dp top, 304 dp bottom for a card with Directions to start, less on a low screen), and a file with a track or a waypoint closes search and the open place, as a map link does; a file with neither leaves them.** The user asked to see that file and its card must not hide behind a page, but a file that shows nothing must not take away what was open.
- 2026-12-02 **A file's waypoints are purple badges with a flag and their names, above the Pubky places and under the bookmarks; a tap opens a point page of its own ("Waypoint", asked of no server), and a file of waypoints only opens too.** Waypoints are half of what GPX files carry (the places of a trip, a geocache list), OsmAnd and Google My Maps show them with their names; the track's purple ties them to their file, the flag tells them from a bookmark's purple badge, and a file can mark someone's home, so no server is asked about it.
- 2026-12-02 **At most the first 1,000 waypoints of a file are shown.** A geocache or a POI export can hold tens of thousands, too many badges to draw or tap; 1,000 covers trip and hike files, and the line's points stay under their own 10 MB limit.
- 2026-12-03 **The track's card has a filled Directions to start button that opens the first point of the first line as a page of its own ("Track start", named as the track, asked of no server) and asks a route there in the same tap; none for a file of waypoints only.** Getting to the trailhead is the first thing to do with a hike from a file, and OsmAnd's track menu offers it too; it goes through a page, as a waypoint's Directions does, because directions belong to the page shown (its close, Start here, the route card and GPX share all work as for any place), and the start is never sent to a server but the routing one.
