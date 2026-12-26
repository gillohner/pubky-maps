package to.pubky.maps.write

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.tracks.GPX_MIME_TYPE
import to.pubky.maps.tracks.GpxWaypoint
import to.pubky.maps.tracks.GpxWriter
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.gpxFileName

/** The Bookmarked places or a collection as a GPX [file], and how many of its places are [leftOut] of it for want of a point. */
data class PlacesGpx(
    val file: SharedFile,
    val leftOut: Int,
)

/**
 * The bookmarked [places] as a GPX file of waypoints ([GpxWriter.waypoints]) for another app (OsmAnd,
 * CoMaps, a watch's, a GPS unit's), in the order the page lists them: each place once (one kept on the
 * phone and on the homeserver is one, with what either row knows), named as its row is (its link
 * in words when it has no name), with what and where it is as its description and its web link. A
 * place whose point this phone does not know (bookmarked on another device, its page never opened
 * here) cannot be a waypoint and is counted in [PlacesGpx.leftOut].
 * Null when no place has a point: there would be nothing in the file.
 */
fun bookmarksGpx(places: List<SavedRow>): PlacesGpx? = placesGpx(BOOKMARKED_PLACES, places)

/**
 * The collection [list] as a GPX file, as [bookmarksGpx] writes the Bookmarked places: its places in
 * the page's order, named and described as its rows are ([state] names the places of a homeserver
 * collection), at [collectionPoint]; its name is the file's and its description the file's. A place
 * the collection holds twice is one waypoint. Null when no place has a point.
 */
fun collectionGpx(
    list: OwnList,
    state: SavedScreenState,
): PlacesGpx? =
    placesGpx(
        list.name,
        list.items.map { place ->
            SavedRow(
                place,
                list.names[place] ?: state.names[place],
                list.kept,
                point = collectionPoint(place, list, state),
                summary = state.summaries[place],
            )
        },
        description = list.description,
    )

/**
 * Where [place] in the collection [list] is, as far as this phone knows: the point the collection
 * kept for it (one on this phone), the account's ([SavedScreenState.points]), a bookmark's of the
 * same place, else the point its `geo:` link names. Null when none says.
 */
internal fun collectionPoint(
    place: String,
    list: OwnList,
    state: SavedScreenState,
): GeoPoint? =
    collectionPointOf(
        place = place,
        list = list,
        accountPoints = state.points,
        savedPoint = { p -> state.places.firstNotNullOfOrNull { row -> row.point.takeIf { row.place == p } } },
    )

/**
 * Where [place] in the collection [list] is, as far as this phone knows: the point the collection
 * kept for it (one on this phone), the account's ([accountPoints]), a bookmark's of the same
 * place ([savedPoint]), else the point its `geo:` link names. Null when none says.
 */
internal fun collectionPointOf(
    place: String,
    list: OwnList,
    accountPoints: Map<String, GeoPoint>,
    savedPoint: (String) -> GeoPoint?,
): GeoPoint? =
    list.points[place]
        ?: accountPoints[place]
        ?: savedPoint(place)
        ?: geoLinkPoint(place)

/** The file named [title] (with its [description]) of [places] that have a point; null when none has one. */
private fun placesGpx(
    title: String,
    places: List<SavedRow>,
    description: String? = null,
): PlacesGpx? {
    // A place's rows (on the phone, on the homeserver; a collection holding it twice) as one: what either of them knows.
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
    return PlacesGpx(
        file =
            SharedFile(
                // Named as the page that shares it: "Bookmarked places.gpx", "Coffee in Zürich.gpx".
                name = gpxFileName(title, fallback = "Collection"),
                mimeType = GPX_MIME_TYPE,
                // Most points are OpenStreetMap places' (searched, tapped on the map): its credit goes with them.
                text = GpxWriter.waypoints(title, waypoints, GpxWriter.OpenStreetMap, description),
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

/** As [bookmarksLeftOutText], for a collection's file: "2 places in this collection are not in the file: …". */
fun collectionLeftOutText(leftOut: Int): String? =
    when (leftOut) {
        0 -> null
        1 -> "1 place in this collection is not in the file: this phone does not know where it is."
        else -> "$leftOut places in this collection are not in the file: this phone does not know where they are."
    }
