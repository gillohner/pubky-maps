package to.pubky.maps.routing

import to.pubky.maps.tracks.GPX_MIME_TYPE
import to.pubky.maps.tracks.GpxWaypoint
import to.pubky.maps.tracks.GpxWriter
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.gpxFileName
import to.pubky.maps.tracks.trimPlannedRouteForShare

/**
 * "To Kunsthaus by car", "From Kunsthaus on foot" (swapped, back to the user), "Hotel Adler to
 * Kunsthaus by bike", "Kunsthaus to Hotel Adler by bike" (from a chosen start, swapped): the name a
 * route to the place [placeName] gets as a GPX file, which way it goes and how.
 */
fun routeGpxName(
    placeName: String,
    directions: Directions,
): String {
    val start = directions.from?.name
    val way =
        when {
            start == null && !directions.reversed -> "To $placeName"
            start == null -> "From $placeName"
            !directions.reversed -> "$start to $placeName"
            else -> "$placeName to $start"
        }
    return "$way ${directions.mode.phrase}"
}

/** The directions have a found route with a line of two points or more, which [routeGpxFile] writes. */
val Directions.hasGpxLine: Boolean get() = ((status as? RouteStatus.Found)?.route?.points?.size ?: 0) >= 2

/** GPX waypoints (`<wpt>`) for the intermediate stops of [directions], in route order. */
fun routeGpxWaypoints(directions: Directions): List<GpxWaypoint> =
    directions.stops.map { stop ->
        GpxWaypoint(
            name = stop.name,
            point = stop.point,
            link = stop.osm?.url ?: stop.placeUri.takeIf { it.startsWith("https://") || it.startsWith("http://") },
        )
    }

/**
 * The found route of [directions] to the place [placeName] as a GPX file ([GpxWriter.track]) for
 * another app: a watch's or a bike computer's, another map app, a message. Intermediate stops
 * ([Directions.stops]) are included as GPX waypoints (`<wpt>`). Null while no route is found.
 */
fun routeGpxFile(
    placeName: String,
    directions: Directions,
    trimEnds: Boolean = false,
): SharedFile? {
    if (!directions.hasGpxLine) return null
    val route = (directions.status as RouteStatus.Found).route
    val name = routeGpxName(placeName, directions)
    val trimmed = trimPlannedRouteForShare(route.points, routeGpxWaypoints(directions), trimEnds) ?: return null
    return SharedFile(
        name = gpxFileName(name),
        mimeType = GPX_MIME_TYPE,
        text = GpxWriter.multiSegmentTrack(name, trimmed.lines, GpxWriter.OpenStreetMap, trimmed.waypoints),
    )
}
