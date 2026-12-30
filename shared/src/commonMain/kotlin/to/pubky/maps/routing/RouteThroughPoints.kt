package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint

/**
 * [points], laid on the legs of [oldStops], on the legs of [newStops]: a point keeps the stop it
 * leads to (the first stop at or after its leg that is still there), and leads to the end when none
 * of those stops is left. Stops are matched in order, so a stop removed, reached or put in between
 * moves only the points it changes. Every change of the stops that keeps the points goes through here.
 */
internal fun remapThroughLegs(
    oldStops: List<RouteStop>,
    newStops: List<RouteStop>,
    points: List<RouteThroughPoint>,
): List<RouteThroughPoint> {
    if (points.isEmpty()) return points
    val newIndexOf = IntArray(oldStops.size) { -1 }
    var cursor = 0
    for (i in oldStops.indices) {
        var j = cursor
        while (j < newStops.size && newStops[j] != oldStops[i]) j++
        if (j < newStops.size) {
            newIndexOf[i] = j
            cursor = j + 1
        }
    }
    return points.map { tp ->
        val leg = tp.legIndex.coerceIn(0, oldStops.size)
        var k = leg
        while (k < oldStops.size && newIndexOf[k] < 0) k++
        tp.copy(legIndex = if (k < oldStops.size) newIndexOf[k] else newStops.size)
    }
}

/**
 * The stops and `through` points still ahead once [reached] of [stops] were reached and the points
 * at [passed] were passed: each reached stop and every point before it is dropped by its own place
 * in the lists (not by a count), the passed points too, and the rest keep the stop they lead to.
 */
internal fun stopsAndThroughAfterProgress(
    stops: List<RouteStop>,
    points: List<RouteThroughPoint>,
    reached: List<RouteStop>,
    passed: List<GeoPoint>,
): Pair<List<RouteStop>, List<RouteThroughPoint>> {
    if (reached.isEmpty() && passed.isEmpty()) return stops to points
    val reachedLeft = reached.groupingBy { it }.eachCount().toMutableMap()
    var lastReached = -1
    val left =
        buildList(stops.size) {
            stops.forEachIndexed { i, stop ->
                val count = reachedLeft[stop] ?: 0
                if (count > 0) {
                    reachedLeft[stop] = count - 1
                    lastReached = i
                } else {
                    add(stop)
                }
            }
        }
    val passedLeft = passed.groupingBy { it }.eachCount().toMutableMap()
    val ahead =
        points.filter { tp ->
            val count = passedLeft[tp.point] ?: 0
            when {
                count > 0 -> {
                    passedLeft[tp.point] = count - 1
                    false
                }

                else -> {
                    tp.legIndex > lastReached
                }
            }
        }
    return left to remapThroughLegs(stops, left, ahead)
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
