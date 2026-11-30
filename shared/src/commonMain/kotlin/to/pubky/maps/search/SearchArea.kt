package to.pubky.maps.search

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The part of the map a search is about: the map's [centre] and [zoom], [halfDiagonalMeters], the
 * distance from the centre to a corner of the visible map, and [view], the visible map itself (null
 * while the map has no size yet or when it spans the antimeridian, which no box can say). [view] is
 * all of the map, also where a results sheet or panel covers it (the fit of the results then brings
 * those places into the open part) and, on a tilted map, out to its far edge.
 */
data class SearchArea(
    val centre: GeoPoint,
    val zoom: Double,
    val halfDiagonalMeters: Double,
    val view: GeoBox? = null,
) {
    /**
     * How far around the centre Pinakes looks: three screens' worth, at least 10 km (a city) and at
     * most Pinakes' own limit of 200 km. Photon has no radius; it only prefers results near the centre.
     */
    val pinakesRadiusMeters: Int
        get() = (halfDiagonalMeters * PINAKES_SCREENS).coerceIn(MIN_PINAKES_RADIUS, MAX_PINAKES_RADIUS).roundToInt()

    /**
     * The view as search asks each source for it, besides near its centre: only up to a region's size
     * (100 km from the centre to a corner, a phone at about zoom 8). Wider, the places near the centre
     * are mostly the view's already, a second request would only double Photon's load (its public
     * server asks for fair use), and Pinakes would be asked for a box far beyond its 200 km radius.
     */
    val viewToAsk: GeoBox?
        get() = view?.takeIf { halfDiagonalMeters <= MAX_VIEW_TO_ASK }

    /** The distance at which a result counts half as near as one at the centre (see [SearchRanking]). */
    val proximityScaleMeters: Double
        get() = halfDiagonalMeters.coerceIn(MIN_PROXIMITY_SCALE, MAX_PROXIMITY_SCALE)

    private companion object {
        const val PINAKES_SCREENS = 3.0
        const val MIN_PINAKES_RADIUS = 10_000.0
        const val MAX_PINAKES_RADIUS = 200_000.0
        const val MIN_PROXIMITY_SCALE = 1_000.0
        const val MAX_PROXIMITY_SCALE = 1_000_000.0
        const val MAX_VIEW_TO_ASK = 100_000.0
    }
}

/**
 * The points of [results] the map frames once they come in for the [area] searched: those inside its
 * view when any are, so the area searched stays the one shown; else those near its centre; else
 * (the map was elsewhere) those near the best result.
 */
fun pointsToFit(
    results: List<SearchResult>,
    area: SearchArea,
): List<GeoPoint> {
    val inView = results.filter { it.inView == true }.mapNotNull { it.place.point }
    if (inView.isNotEmpty()) return inView
    val points = results.mapNotNull { it.place.point }
    val first = points.firstOrNull() ?: return emptyList()
    return points.filter { distanceMeters(area.centre, it) <= area.pinakesRadiusMeters }.ifEmpty {
        points.filter { distanceMeters(first, it) <= area.pinakesRadiusMeters }
    }
}

private const val EARTH_RADIUS_METERS = 6_371_008.8

/** The great-circle distance between two points, in metres. */
fun distanceMeters(
    a: GeoPoint,
    b: GeoPoint,
): Double {
    val lat1 = a.lat.toRadians()
    val lat2 = b.lat.toRadians()
    val dLat = lat2 - lat1
    val dLon = (b.lon - a.lon).toRadians()
    val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
    return 2 * EARTH_RADIUS_METERS * asin(sqrt(h.coerceIn(0.0, 1.0)))
}

private fun Double.toRadians(): Double = this * kotlin.math.PI / 180.0

/** "350 m", "1.2 km", "12 km": how far a place is, rounded as map apps round it. */
fun formatDistance(meters: Double): String =
    when {
        // Below 995 m, so 998 m does not round to "1000 m".
        meters < 995 -> {
            "${(meters / 10).roundToInt() * 10} m"
        }

        meters < 9_950 -> {
            val tenths = (meters / 100).roundToInt()
            if (tenths % 10 == 0) "${tenths / 10} km" else "${tenths / 10}.${tenths % 10} km"
        }

        else -> {
            "${(meters / 1_000).roundToInt()} km"
        }
    }
