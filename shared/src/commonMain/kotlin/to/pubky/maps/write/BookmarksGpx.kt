package to.pubky.maps.write

import to.pubky.maps.tracks.GPX_MIME_TYPE
import to.pubky.maps.tracks.GpxWaypoint
import to.pubky.maps.tracks.GpxWriter
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.gpxFileName

/** The Bookmarked places as a GPX [file], and how many of them are [leftOut] of it for want of a point. */
data class BookmarksGpx(
    val file: SharedFile,
    val leftOut: Int,
)

/**
 * The bookmarked [places] as a GPX file of waypoints ([GpxWriter.waypoints]) for another app (OsmAnd,
 * CoMaps, a watch's, a GPS unit's), in the order the page lists them: each place once (one kept on the
 * phone and on the homeserver is one, with what either row knows), named as its row is (its link
 * in words when it has no name), with what and where it is as its description and its web link. A place whose point this phone does not know (bookmarked on another
 * device, its page never opened here) cannot be a waypoint and is counted in [BookmarksGpx.leftOut].
 * Null when no place has a point: there would be nothing in the file.
 */
fun bookmarksGpx(places: List<SavedRow>): BookmarksGpx? {
    // A place's rows (on the phone, on the homeserver) as one: what either of them knows.
    val byPlace = places.groupBy { it.place }
    val waypoints =
        byPlace.mapNotNull { (place, rows) ->
            val point = rows.firstNotNullOfOrNull { it.point } ?: return@mapNotNull null
            GpxWaypoint(
                name = rows.firstNotNullOfOrNull { row -> row.name?.takeIf { it.isNotBlank() } } ?: placeText(place),
                point = point,
                description = rows.firstNotNullOfOrNull { row -> row.summary?.takeIf { it.isNotBlank() } },
                link = place.takeIf { it.startsWith("https://") || it.startsWith("http://") },
            )
        }
    if (waypoints.isEmpty()) return null
    return BookmarksGpx(
        file =
            SharedFile(
                // Named as the page that shares it: "Bookmarked places.gpx".
                name = gpxFileName(BOOKMARKED_PLACES),
                mimeType = GPX_MIME_TYPE,
                // Most points are OpenStreetMap places' (searched, tapped on the map): its credit goes with them.
                text = GpxWriter.waypoints(BOOKMARKED_PLACES, waypoints, GpxWriter.OpenStreetMap),
            ),
        leftOut = byPlace.size - waypoints.size,
    )
}

/**
 * "2 Bookmarked places are not in the file: this phone does not know where they are.", said after the
 * share when [leftOut] places had no point; null when every place is in it.
 */
fun bookmarksLeftOutText(leftOut: Int): String? =
    when (leftOut) {
        0 -> null
        1 -> "1 Bookmarked place is not in the file: this phone does not know where it is."
        else -> "$leftOut Bookmarked places are not in the file: this phone does not know where they are."
    }
