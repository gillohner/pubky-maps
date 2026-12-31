package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Where the user is on a route while it guides them ([Directions.guiding]): the next step to do
 * ([nextStep], an index in the route's steps; null past the last one) and how far ahead it is
 * ([toNextStep]), how much of the route is left ([metersLeft], [secondsLeft]), how far the user is
 * from its line ([offBy]) and whether that is off the route ([offRoute]) or at its end ([arrived]).
 * The user's position is put [along] the line, on its piece [segment] (from its point [segment] to
 * the next); [onRouteAlong] is where they were last on the route ([along], or the last one before
 * they went off it), where the next position is looked for first; [ahead] the way the line goes
 * from there, for the map's bearing (degrees clockwise from north).
 */
data class RouteProgress(
    val segment: Int,
    val along: Double,
    val offBy: Double,
    val offRoute: Boolean,
    val arrived: Boolean,
    val nextStep: Int?,
    val toNextStep: Double,
    val metersLeft: Double,
    val secondsLeft: Double,
    val ahead: Double,
    val onRouteAlong: Double = along,
)

/** How far from a route's line a position is off the route: about a street's width and a GPS fix's error. */
internal const val OFF_ROUTE_METERS = 50.0

/** How close to a route's end the user has arrived. */
internal const val ARRIVED_METERS = 25.0

/** How far along the line the map looks for the way ahead: a short piece of line has no clear bearing. */
private const val AHEAD_METERS = 20.0

/** Stretches of line about this much farther from the user than the nearest one are as near. */
private const val SAME_DISTANCE_METERS = 5.0

/** Within a stretch of line, places this much farther than its nearest are as near (the two ends of a turn). */
private const val TIE_METERS = 0.5

internal const val EARTH_RADIUS_METERS = 6_371_000.0

/**
 * The user's progress at [position] along [route], where they were last on it [previousAlong]
 * metres from its start ([RouteProgress.onRouteAlong]; 0 at the start). The position is put on the
 * nearest point of the line; of stretches of line about as near ([SAME_DISTANCE_METERS]), on the one
 * closest along the line to where the user was: a route that comes back along a street (there and
 * back, a loop) is taken for the part the user is on, and one fix that jumped ahead is undone by the
 * next. Off the route past [OFF_ROUTE_METERS], or the fix's own [accuracyMeters] when it is worse (a
 * fix that may be 80 m off is not taken for a wrong turn); off the route, where the user was stays
 * the place to look from. The time left is the route's time for the share of its length that is
 * left (Valhalla's time is for the whole route).
 */
fun routeProgress(
    route: Route,
    position: GeoPoint,
    previousAlong: Double = 0.0,
    accuracyMeters: Double? = null,
): RouteProgress {
    val points = route.points
    val along = cumulativeMeters(points)
    val offs = (0 until points.size - 1).map { offSegment(position, points[it], points[it + 1]) }

    fun alongOf(i: Int) = along[i] + offs[i].second * (along[i + 1] - along[i])
    val near = offs.minOf { it.first } + SAME_DISTANCE_METERS
    // The nearest place of each stretch of line about as near as the nearest of all (of two as near
    // in it, the one closer to where the user was), and of those the one closest to where they were.
    var best = -1
    var i = 0
    while (i < offs.size) {
        if (offs[i].first > near) {
            i++
            continue
        }
        var nearest = i
        var j = i
        while (j < offs.size && offs[j].first <= near) {
            val closer = offs[j].first < offs[nearest].first - TIE_METERS
            val asNear = offs[j].first <= offs[nearest].first + TIE_METERS
            if (closer || (asNear && abs(alongOf(j) - previousAlong) < abs(alongOf(nearest) - previousAlong))) nearest = j
            j++
        }
        if (best < 0 || abs(alongOf(nearest) - previousAlong) < abs(alongOf(best) - previousAlong)) best = nearest
        i = j
    }
    val bestOff = offs[best].first
    val bestAlong = alongOf(best)
    val total = along.last()
    val left = (total - bestAlong).coerceAtLeast(0.0)
    val next = route.steps.indexOfFirst { it.shapeIndex > best }.takeIf { it >= 0 }
    val toNext = next?.let { (along[route.steps[it].shapeIndex.coerceAtMost(points.size - 1)] - bestAlong).coerceAtLeast(0.0) } ?: left
    val offLimit = maxOf(OFF_ROUTE_METERS, accuracyMeters ?: 0.0)
    val offRoute = bestOff > offLimit
    return RouteProgress(
        segment = best,
        along = bestAlong,
        onRouteAlong = if (offRoute) previousAlong else bestAlong,
        offBy = bestOff,
        offRoute = offRoute,
        arrived = left < ARRIVED_METERS && bestOff <= offLimit,
        nextStep = next,
        toNextStep = toNext,
        metersLeft = left,
        secondsLeft = if (total > 0) route.seconds * left / total else 0.0,
        ahead = bearingAhead(points, along, best, bestAlong),
    )
}

/**
 * Computes on-route [RouteProgress] for an estimated distance [alongMeters] along [route], never
 * marking the route off-route or arrived (arrival requires a real position).
 */
internal fun routeProgressAtAlong(
    route: Route,
    alongMeters: Double,
): RouteProgress {
    val along = cumulativeMeters(route.points)
    val clampedAlong = alongMeters.coerceIn(0.0, along.last())
    return progressOnLine(route, along, segmentAtAlong(along, clampedAlong), clampedAlong, offBy = 0.0, offRoute = false, arrived = false)
}

/**
 * The [RouteProgress] at [at] metres along [route], on its [segment], [offBy] metres from the user;
 * [along] is the line's distances, kept by the caller so a long line is not measured again.
 */
internal fun progressOnLine(
    route: Route,
    along: DoubleArray,
    segment: Int,
    at: Double,
    offBy: Double,
    offRoute: Boolean,
    arrived: Boolean,
): RouteProgress {
    val points = route.points
    val total = along.last()
    val left = (total - at).coerceAtLeast(0.0)
    val next = route.steps.indexOfFirst { it.shapeIndex > segment }.takeIf { it >= 0 }
    val toNext = next?.let { (along[route.steps[it].shapeIndex.coerceAtMost(points.size - 1)] - at).coerceAtLeast(0.0) } ?: left
    return RouteProgress(
        segment = segment,
        along = at,
        offBy = offBy,
        offRoute = offRoute,
        arrived = arrived,
        nextStep = next,
        toNextStep = toNext,
        metersLeft = left,
        secondsLeft = if (total > 0) route.seconds * left / total else 0.0,
        ahead = bearingAhead(points, along, segment, at),
    )
}

/** Returns the interpolated [GeoPoint] at [alongMeters] along [route]. */
internal fun pointAtAlong(
    route: Route,
    alongMeters: Double,
): GeoPoint {
    val points = route.points
    val along = cumulativeMeters(points)
    val clampedAlong = alongMeters.coerceIn(0.0, along.last())
    val segment = segmentAtAlong(along, clampedAlong)
    return pointAt(points, along, segment, clampedAlong)
}

private fun segmentAtAlong(
    along: DoubleArray,
    clampedAlong: Double,
): Int {
    val lastSeg = along.size - 2
    for (i in 0 until lastSeg) {
        if (along[i + 1] > along[i] && clampedAlong < along[i + 1]) return i
    }
    return lastSeg
}

/** The distance from the start of [points] to each of them, along the line. */
internal fun cumulativeMeters(points: List<GeoPoint>): DoubleArray {
    val along = DoubleArray(points.size)
    for (i in 1 until points.size) along[i] = along[i - 1] + metersBetween(points[i - 1], points[i])
    return along
}

/** Projection of a point onto a polyline: [alongMeters] from line start, [offMeters] perpendicular distance, [totalMeters] line length, and [closestPoint] on the line. */
internal data class LineProjection(
    val alongMeters: Double,
    val offMeters: Double,
    val totalMeters: Double,
    val closestPoint: GeoPoint,
)

/** Projects [point] onto the closest segment of [points] (which must have at least 2 points). */
internal fun projectOnLine(
    points: List<GeoPoint>,
    point: GeoPoint,
): LineProjection {
    val along = cumulativeMeters(points)
    var bestIdx = 0
    var bestDist = Double.MAX_VALUE
    var bestT = 0.0
    for (i in 0 until points.size - 1) {
        val (dist, t) = offSegment(point, points[i], points[i + 1])
        if (dist < bestDist) {
            bestDist = dist
            bestIdx = i
            bestT = t
        }
    }
    val alongMeters = along[bestIdx] + bestT * (along[bestIdx + 1] - along[bestIdx])
    val closest = interpolateGeoPoint(points[bestIdx], points[bestIdx + 1], bestT)
    return LineProjection(alongMeters = alongMeters, offMeters = bestDist, totalMeters = along.last(), closestPoint = closest)
}

/** The distance between [a] and [b] on a plane around them: exact enough within a city block. */
internal fun metersBetween(
    a: GeoPoint,
    b: GeoPoint,
): Double {
    val (x, y) = planar(b, a)
    return sqrt(x * x + y * y)
}

/** How far [p] is from the segment [a]-[b], and where on it the nearest point is (0 at [a], 1 at [b]). */
internal fun distanceToSegmentMeters(
    p: GeoPoint,
    a: GeoPoint,
    b: GeoPoint,
): Pair<Double, Double> = offSegment(p, a, b)

/** Allocation-free fraction along [a]-[b] (0 at [a], 1 at [b]) of the point nearest [p]. */
internal fun segmentClosestFraction(
    p: GeoPoint,
    a: GeoPoint,
    b: GeoPoint,
): Double {
    val radians = PI / 180.0
    val scaleLat = radians * EARTH_RADIUS_METERS
    val scaleLon = scaleLat * cos(a.lat * radians)
    val bx = shortestLonDelta(a.lon, b.lon) * scaleLon
    val by = (b.lat - a.lat) * scaleLat
    val px = shortestLonDelta(a.lon, p.lon) * scaleLon
    val py = (p.lat - a.lat) * scaleLat
    val length2 = bx * bx + by * by
    return if (length2 == 0.0) 0.0 else ((px * bx + py * by) / length2).coerceIn(0.0, 1.0)
}

/** Allocation-free planar distance in metres from [p] to the point at fraction [t] on [a]-[b]. */
internal fun metersToSegmentPoint(
    p: GeoPoint,
    a: GeoPoint,
    b: GeoPoint,
    t: Double,
): Double {
    val clamped = t.coerceIn(0.0, 1.0)
    val lat = (a.lat + clamped * (b.lat - a.lat)).coerceIn(-90.0, 90.0)
    val lon = wrapLongitude(a.lon + clamped * shortestLonDelta(a.lon, b.lon))
    val radians = PI / 180.0
    val x = shortestLonDelta(p.lon, lon) * radians * EARTH_RADIUS_METERS * cos(p.lat * radians)
    val y = (lat - p.lat) * radians * EARTH_RADIUS_METERS
    return sqrt(x * x + y * y)
}

/** How far [p] is from the segment [a]-[b], and where on it the nearest point is (0 at [a], 1 at [b]). */
private fun offSegment(
    p: GeoPoint,
    a: GeoPoint,
    b: GeoPoint,
): Pair<Double, Double> {
    val (bx, by) = planar(b, a)
    val (px, py) = planar(p, a)
    val length2 = bx * bx + by * by
    val t = if (length2 == 0.0) 0.0 else ((px * bx + py * by) / length2).coerceIn(0.0, 1.0)
    val dx = px - t * bx
    val dy = py - t * by
    return sqrt(dx * dx + dy * dy) to t
}

/** [p] in metres east and north of [origin], wrapping across the antimeridian. */
internal fun planar(
    p: GeoPoint,
    origin: GeoPoint,
): Pair<Double, Double> {
    val radians = PI / 180
    val dLon = ((p.lon - origin.lon + 540.0) % 360.0) - 180.0
    val x = dLon * radians * EARTH_RADIUS_METERS * cos(origin.lat * radians)
    val y = (p.lat - origin.lat) * radians * EARTH_RADIUS_METERS
    return x to y
}

/** The bearing from the user's point on the line ([at], on [segment]) to the line [AHEAD_METERS] further on. */
private fun bearingAhead(
    points: List<GeoPoint>,
    along: DoubleArray,
    segment: Int,
    at: Double,
): Double {
    val here = pointAt(points, along, segment, at)
    var i = segment
    while (i < points.size - 2 && along[i + 1] < at + AHEAD_METERS) i++
    val there = pointAt(points, along, i, minOf(at + AHEAD_METERS, along[i + 1]))
    val (x, y) =
        if (here == there) {
            planar(points[segment + 1], points[segment])
        } else {
            planar(there, here)
        }
    if (x == 0.0 && y == 0.0) return 0.0
    return (atan2(x, y) * 180 / PI + 360) % 360
}

/** Interpolates between [a] and [b] at fraction [t] in `[0, 1]`, wrapping longitude across the antimeridian. */
internal fun interpolateGeoPoint(
    a: GeoPoint,
    b: GeoPoint,
    t: Double,
): GeoPoint {
    val clamped = t.coerceIn(0.0, 1.0)
    if (clamped == 0.0) return a
    if (clamped == 1.0) return b
    return GeoPoint(
        (a.lat + clamped * (b.lat - a.lat)).coerceIn(-90.0, 90.0),
        wrapLongitude(a.lon + clamped * shortestLonDelta(a.lon, b.lon)),
    )
}

/** The point [at] metres along the line, on its [segment]. */
private fun pointAt(
    points: List<GeoPoint>,
    along: DoubleArray,
    segment: Int,
    at: Double,
): GeoPoint {
    val a = points[segment]
    val b = points[segment + 1]
    val length = along[segment + 1] - along[segment]
    val t = if (length == 0.0) 0.0 else ((at - along[segment]) / length).coerceIn(0.0, 1.0)
    return interpolateGeoPoint(a, b, t)
}

/**
 * How many leading stops of [stops] have been reached at [position] and [progress] along [route],
 * starting from at least [alreadyReached]: a stop is reached once [RouteProgress.onRouteAlong]
 * reaches its leg's end point on the line, or while it is the next stop when [position] comes
 * within [OFF_ROUTE_METERS] of its point (e.g. parking beside the street).
 */
internal fun reachedStopCount(
    route: Route,
    stops: List<RouteStop>,
    position: GeoPoint,
    progress: RouteProgress,
    alreadyReached: Int,
): Int {
    if (stops.isEmpty() || alreadyReached >= stops.size) return alreadyReached.coerceAtMost(stops.size)
    val hasLegEnds = route.legs.size == stops.size + 1 && route.points.size >= 2
    val along by lazy(LazyThreadSafetyMode.NONE) { cumulativeMeters(route.points) }
    var reached = alreadyReached.coerceAtLeast(0)
    while (reached < stops.size) {
        val passedLegEnd =
            if (hasLegEnds) {
                val endIndex = route.legs[reached].endPointIndex
                endIndex in 1..route.points.lastIndex && progress.onRouteAlong >= along[endIndex]
            } else {
                false
            }
        val nearNextStop = metersBetween(position, stops[reached].point) <= OFF_ROUTE_METERS
        if (!passedLegEnd && !nearNextStop) break
        reached += 1
    }
    return reached
}

/**
 * How many leading [throughPoints] have already been passed during guidance, starting from at least
 * [alreadyPassed] (so a passed `through` point is never gone back to on a reroute): a `through` point
 * is passed once its leg finishes ([reachedStops] > `tp.legIndex`), or on the active leg once
 * [RouteProgress.onRouteAlong] passes its snapped distance along that leg or [position] comes within
 * [OFF_ROUTE_METERS] of it.
 */
internal fun passedThroughCount(
    route: Route,
    throughPoints: List<RouteThroughPoint>,
    stopsCount: Int,
    position: GeoPoint,
    progress: RouteProgress,
    reachedStops: Int,
    alreadyPassed: Int,
): Int {
    if (throughPoints.isEmpty() || alreadyPassed >= throughPoints.size) return alreadyPassed.coerceAtMost(throughPoints.size)
    val along by lazy(LazyThreadSafetyMode.NONE) { cumulativeMeters(route.points) }
    var passed = alreadyPassed.coerceAtLeast(0)
    while (passed < throughPoints.size) {
        val tp = throughPoints[passed]
        if (tp.legIndex < reachedStops) {
            passed += 1
            continue
        }
        if (tp.legIndex > reachedStops) break
        val nearPoint = metersBetween(position, tp.point) <= OFF_ROUTE_METERS
        val passedOnRoute =
            if (route.points.size >= 2) {
                val range = legPointRange(route, tp.legIndex, stopsCount)
                val legPts = route.points.subList(range.first, range.last + 1)
                val legAlong = if (legPts.size >= 2) projectOnLine(legPts, tp.point).alongMeters else 0.0
                val tpAlong = along[range.first] + legAlong
                progress.onRouteAlong >= tpAlong
            } else {
                false
            }
        if (!nearPoint && !passedOnRoute) break
        passed += 1
    }
    return passed
}

/** Point index range in [Route.points] belonging to [legIndex] (0-based across [stopsCount] + 1 legs). */
internal fun legPointRange(
    route: Route,
    legIndex: Int,
    stopsCount: Int,
): IntRange {
    if (route.points.size < 2) return 0..0
    if (route.legs.size == stopsCount + 1 && legIndex in route.legs.indices) {
        val start =
            if (legIndex == 0) {
                0
            } else {
                route.legs[legIndex - 1].endPointIndex.coerceIn(0, route.points.lastIndex)
            }
        val end = route.legs[legIndex].endPointIndex.coerceIn(start, route.points.lastIndex)
        if (end > start) return start..end
    }
    return 0..route.points.lastIndex
}

/** Snaps each [RouteThroughPoint] onto the closest road point of its leg on [route]. */
internal fun snapThroughPointsToRoute(
    route: Route,
    throughPoints: List<RouteThroughPoint>,
    stopsCount: Int,
): List<RouteThroughPoint> {
    if (throughPoints.isEmpty() || route.points.size < 2) return throughPoints
    return throughPoints.map { tp ->
        val range = legPointRange(route, tp.legIndex, stopsCount)
        val legPts = route.points.subList(range.first, range.last + 1)
        if (legPts.size >= 2) tp.copy(point = projectOnLine(legPts, tp.point).closestPoint) else tp
    }
}

/** How much nearer another leg must be than a moved `through` point's own leg before the point changes leg. */
internal const val THROUGH_LEG_SWITCH_METERS = 50.0

/**
 * Computes the leg index and insertion position in [existing] for a new `through` point near [point]
 * on [route]. A moved point passes its old leg as [keepLeg]: it stays on it unless another leg is
 * nearer by [THROUGH_LEG_SWITCH_METERS], so on a road that runs beside itself (out and back) a dot
 * dragged a little does not jump to the other way.
 */
internal fun throughPointInsertion(
    route: Route,
    stopsCount: Int,
    existing: List<RouteThroughPoint>,
    point: GeoPoint,
    keepLeg: Int? = null,
): Pair<Int, Int> {
    if (route.points.size < 2) return 0 to existing.size
    val proj = projectOnLine(route.points, point)
    val along = cumulativeMeters(route.points)
    val nearestLeg =
        if (route.legs.size == stopsCount + 1 && stopsCount > 0) {
            route.legs.indices
                .firstOrNull { i ->
                    val endIdx = route.legs[i].endPointIndex.coerceIn(0, route.points.lastIndex)
                    proj.alongMeters <= along[endIdx] + 0.5
                }?.coerceIn(0, stopsCount) ?: stopsCount
        } else {
            0
        }
    val legIndex =
        if (keepLeg != null && keepLeg in 0..stopsCount && keepLeg != nearestLeg) {
            val own = legPointRange(route, keepLeg, stopsCount)
            val ownPts = route.points.subList(own.first, own.last + 1)
            val ownOff = if (ownPts.size >= 2) projectOnLine(ownPts, point).offMeters else Double.MAX_VALUE
            if (ownOff <= proj.offMeters + THROUGH_LEG_SWITCH_METERS) keepLeg else nearestLeg
        } else {
            nearestLeg
        }
    val range = legPointRange(route, legIndex, stopsCount)
    val legPts = route.points.subList(range.first, range.last + 1)
    val newLegAlong = if (legPts.size >= 2) projectOnLine(legPts, point).alongMeters else proj.alongMeters
    var insertIdx = 0
    for (tp in existing) {
        if (tp.legIndex < legIndex) {
            insertIdx++
        } else if (tp.legIndex == legIndex) {
            val tpAlong = if (legPts.size >= 2) projectOnLine(legPts, tp.point).alongMeters else 0.0
            if (tpAlong <= newLegAlong) insertIdx++ else break
        } else {
            break
        }
    }
    return legIndex to insertIdx
}

/**
 * The intermediate stop that [stepIndex] in [route] arrives at, or null when [stepIndex] is not
 * the arrival step of an intermediate leg (the last leg arrives at the route's final destination).
 */
internal fun intermediateStopForStep(
    directions: Directions,
    route: Route,
    stepIndex: Int,
): RouteStop? {
    val step = route.steps.getOrNull(stepIndex) ?: return null
    if (step.turn != Turn.Arrive || route.legs.size <= 1) return null
    val legIndex = route.legs.indexOfFirst { stepIndex in it.stepRange }
    if (legIndex < 0 || legIndex >= route.legs.lastIndex) return null
    return directions.stops.getOrNull(legIndex)
}
