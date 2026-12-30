package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint

/**
 * Shifts [points] when a stop is inserted at index [at]: legs from [at] upward move up by one,
 * keeping each point before the same stop (or on the destination leg) as before.
 */
internal fun throughPointsOnStopInserted(
    points: List<RouteThroughPoint>,
    at: Int,
): List<RouteThroughPoint> {
    if (points.isEmpty()) return points
    return points.map { tp -> if (tp.legIndex >= at) tp.copy(legIndex = tp.legIndex + 1) else tp }
}

/**
 * Shifts [points] when the stop at index [at] is removed: legs above [at] move down by one, so
 * points before the removed stop and points after it share the merged leg.
 */
internal fun throughPointsOnStopRemoved(
    points: List<RouteThroughPoint>,
    at: Int,
): List<RouteThroughPoint> {
    if (points.isEmpty()) return points
    return points.map { tp -> if (tp.legIndex > at) tp.copy(legIndex = tp.legIndex - 1) else tp }
}

/** Remaining stops, their active-route source indices (`-1` if prepended), and `through` points after progress. */
internal data class RemainingStopsAndThrough(
    val stops: List<RouteStop>,
    val stopSources: List<Int>,
    val throughPoints: List<RouteThroughPoint>,
)

/**
 * The stops and `through` points still ahead once stops with active-route source index `< [reachedBefore]`
 * were reached and the points at [passed] were passed: each reached stop (never newly prepended `-1`
 * entries, and never an already-removed earlier duplicate) and every point before it is dropped by its
 * own place in the lists, the passed points too, and each kept stop's new index maps the remaining
 * points' legs.
 */
internal fun stopsAndThroughAfterProgress(
    stops: List<RouteStop>,
    stopSources: List<Int>,
    points: List<RouteThroughPoint>,
    reachedBefore: Int,
    passed: List<GeoPoint>,
): RemainingStopsAndThrough {
    if (reachedBefore <= 0 && passed.isEmpty()) return RemainingStopsAndThrough(stops, stopSources, points)
    val newIndexOf = IntArray(stops.size) { -1 }
    var lastReached = -1
    val left = ArrayList<RouteStop>(stops.size)
    val leftSources = ArrayList<Int>(stops.size)
    for (i in stops.indices) {
        val source = stopSources[i]
        if (source in 0 until reachedBefore) {
            lastReached = i
        } else {
            newIndexOf[i] = left.size
            left.add(stops[i])
            leftSources.add(source)
        }
    }
    val passedLeft = passed.groupingBy { it }.eachCount().toMutableMap()
    val ahead =
        buildList(points.size) {
            for (tp in points) {
                val count = passedLeft[tp.point] ?: 0
                if (count > 0) {
                    passedLeft[tp.point] = count - 1
                    continue
                }
                if (tp.legIndex <= lastReached) continue
                val leg = tp.legIndex.coerceIn(0, stops.size)
                var k = leg
                while (k < stops.size && newIndexOf[k] < 0) k++
                val newLeg = if (k < stops.size) newIndexOf[k] else left.size
                add(tp.copy(legIndex = newLeg))
            }
        }
    return RemainingStopsAndThrough(left, leftSources, ahead)
}

/** [points] of a route with [stopsCount] stops on the route turned round: the other order and the mirrored leg. */
internal fun reversedThroughPoints(
    points: List<RouteThroughPoint>,
    stopsCount: Int,
): List<RouteThroughPoint> = points.reversed().map { it.copy(legIndex = (stopsCount - it.legIndex).coerceIn(0, stopsCount)) }

/**
 * The `through` points of [open] kept when another place takes the place's stead: those that lead
 * to a stop; the ones on the way to or from the place itself were drawn for that place and go.
 */
internal fun throughPointsForNewPlace(open: Directions?): List<RouteThroughPoint> =
    open?.throughPointsWithout(leg = if (open.reversed) 0 else open.stops.size).orEmpty()

/** The `through` points of [open] kept when it starts from another start: as [throughPointsForNewPlace], for the start's leg. */
internal fun throughPointsForNewStart(open: Directions?): List<RouteThroughPoint> =
    open?.throughPointsWithout(leg = if (open.reversed) open.stops.size else 0).orEmpty()

private fun Directions.throughPointsWithout(leg: Int): List<RouteThroughPoint> =
    if (mode == TravelMode.Transit) emptyList() else throughPoints.filter { it.legIndex != leg }
