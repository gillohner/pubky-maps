package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.CORRIDOR_LOOKAHEAD_METERS
import to.pubky.maps.search.MAX_CORRIDOR_RADIUS_METERS

/**
 * How far past the farthest place asked about a detour is measured to. The routing server's matrix
 * refuses paths over 150 km (FOSSGIS, error 154) and gives no time on some long ones, so measuring
 * to the destination left every row of a long trip without minutes; 15 km on, the way back to the
 * route has joined it again.
 */
internal const val DETOUR_REJOIN_METERS = 15_000.0

/**
 * The point of [route] where a detour via each of [candidates] is measured to: [DETOUR_REJOIN_METERS]
 * past the farthest of them along the route ahead of [startAlong] (metres from the route's start,
 * the user's place on it). Null when the end of the current leg (the next stop, or the destination)
 * is nearer (including when a leg ends at point 0), or when [currentLeg] or [Route.legs] does not
 * name a valid leg end: then the detour is measured to that stop or destination directly. [currentLeg]
 * is the leg guidance is on (the count of stops reached); when omitted on a multi-leg route, the
 * first unpassed leg end on the line counts.
 */
internal fun detourRejoinPoint(
    route: Route,
    startAlong: Double,
    candidates: List<GeoPoint>,
    currentLeg: Int? = null,
): GeoPoint? {
    val points = route.points
    if (points.size < 2 || candidates.isEmpty()) return null
    val along = cumulativeMeters(points)
    val legEnds = route.legs.map { it.endPointIndex }
    val legEndIndex =
        if (currentLeg != null) {
            legEnds.getOrNull(currentLeg)?.takeIf { it in 1..points.lastIndex } ?: return null
        } else {
            if (legEnds.any { it !in 0..points.lastIndex }) return null
            if (legEnds.isEmpty()) {
                points.lastIndex
            } else {
                val nextEnd =
                    legEnds.firstOrNull { along[it] > startAlong || (along[it] == 0.0 && startAlong <= 0.0) }
                        ?: return null
                if (nextEnd == 0) return null
                nextEnd
            }
        }
    val legEndAlong = along[legEndIndex]
    // Each candidate is put on the nearest piece of the line between the user and the leg's end,
    // within the corridor searched: a route that comes back past a place later is not taken there.
    val searchedUntil = startAlong + CORRIDOR_LOOKAHEAD_METERS + MAX_CORRIDOR_RADIUS_METERS
    val farthest =
        candidates.maxOf { candidate ->
            var bestOff = Double.MAX_VALUE
            var bestAlong = startAlong
            for (i in 0 until legEndIndex) {
                if (along[i + 1] < startAlong) continue
                if (along[i] > searchedUntil) break
                val (off, t) = distanceToSegmentMeters(candidate, points[i], points[i + 1])
                if (off < bestOff) {
                    bestOff = off
                    bestAlong = along[i] + t * (along[i + 1] - along[i])
                }
            }
            bestAlong
        }
    val targetAlong = maxOf(farthest, startAlong) + DETOUR_REJOIN_METERS
    if (targetAlong >= legEndAlong) return null
    var i = 0
    while (along[i + 1] < targetAlong) i++
    val segment = along[i + 1] - along[i]
    val t = if (segment <= 0.0) 0.0 else ((targetAlong - along[i]) / segment).coerceIn(0.0, 1.0)
    val a = points[i]
    val b = points[i + 1]
    return GeoPoint(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
}
