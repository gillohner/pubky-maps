package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routes.simplifyRoutePoints
import to.pubky.maps.ui.FACT_SEPARATOR
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.time.ComparableTimeMark
import kotlin.time.DurationUnit

/** Distance from a saved route's line within which navigation starts directly along the line. */
internal const val NEAR_SAVED_LINE_METERS = 100.0

/** Small prefix tolerance at the start of a saved line before slicing to the nearest point. */
internal const val START_SNAP_METERS = 50.0

/** How far behind the last place on the line the next position is looked for (GPS jitter). */
internal const val SAVED_PROGRESS_BACK_METERS = 50.0

/** How far ahead of the last place the next position is looked for, per metre the user moved from it. */
internal const val SAVED_PROGRESS_AHEAD_FACTOR = 1.5

/** How far ahead of the last place the next position is looked for on top of the distance moved. */
internal const val SAVED_PROGRESS_BASE_AHEAD_METERS = 30.0

/** The fastest the place moves ahead per second since the last position taken on the line (a fast car). */
internal const val SAVED_MAX_SPEED_MPS = 70.0

/** A position less accurate than this changes nothing on a saved route. */
internal const val SAVED_GOOD_ACCURACY_METERS = 50.0

/** Places this much farther than the nearest place of the line are as near, for Continue from here. */
internal const val CONTINUE_SAME_METERS = 25.0

/** Gap between track parts above which line-only guidance notes straight-line gaps. */
internal const val PART_GAP_NOTICE_METERS = 100.0

/** Notice added to line-only banner text when a multi-part track has gaps longer than [PART_GAP_NOTICE_METERS]. */
internal const val PART_GAP_NOTICE_TEXT = "This track has gaps; they are shown as straight lines."

/** Maximum distance from a matched route's end to the track's last point before falling back to line-only. */
internal const val MAX_MATCH_END_GAP_METERS = 100.0

/** Maximum relative length difference between a matched route and the track before falling back to line-only. */
internal const val MAX_MATCH_LENGTH_DELTA_FRACTION = 0.25

/**
 * Whether a road-matched [route] covers the whole flattened track [line]: no split [alternatives],
 * ending within [MAX_MATCH_END_GAP_METERS] of the track's last point, and with length within
 * [MAX_MATCH_LENGTH_DELTA_FRACTION] of the track's length.
 */
internal fun matchedRouteCoversTrack(
    route: Route,
    line: List<GeoPoint>,
    alternatives: List<Route> = emptyList(),
): Boolean {
    if (alternatives.isNotEmpty() || route.points.size < 2 || line.size < 2) return false
    if (metersBetween(route.points.last(), line.last()) > MAX_MATCH_END_GAP_METERS) return false
    val trackMeters = cumulativeMeters(line).last()
    if (trackMeters <= 0.0) return route.meters <= MAX_MATCH_END_GAP_METERS
    return abs(route.meters - trackMeters) <= trackMeters * MAX_MATCH_LENGTH_DELTA_FRACTION
}

/** State describing an active navigation session started from a saved route or opened GPX track. */
data class SavedRouteTarget(
    val trackTitle: String,
    val line: List<GeoPoint>,
    /** Full matched (or line-only fallback) saved route from start to end, used for off-route rejoin. */
    val targetRoute: Route? = null,
    /** Length in metres of any approach or rejoin leg prepended before [targetRoute]. */
    val approachMeters: Double = 0.0,
    /** Distance along [targetRoute] where [targetRoute] was sliced after joining or rejoining. */
    val joinedAlongMeters: Double = 0.0,
    /** True when following the raw polyline without turn instructions (offline, unreachable, or unmatched). */
    val lineOnly: Boolean = false,
    /** Short notice shown in the guidance banner while [lineOnly] is true. */
    val lineOnlyNote: String? = null,
    /** True once the user was on the saved line itself (past any first approach leg). */
    val reachedLine: Boolean = false,
) {
    /** Whether leaving the route asks a new approach by itself: only the first approach, before the line was reached. */
    val leadsBackByItself: Boolean get() = !reachedLine && (!lineOnly || approachMeters > 0.0)
}

/** Result of flattening multi-part track lines, including whether any gap between parts exceeds [PART_GAP_NOTICE_METERS]. */
internal data class FlattenedTrackLine(
    val points: List<GeoPoint>,
    val hasLongPartGap: Boolean = false,
)

private fun isValidWgs84(pt: GeoPoint): Boolean = pt.lat.isFinite() && pt.lon.isFinite() && pt.lat in -90.0..90.0 && pt.lon in -180.0..180.0

/** Quickly checks in O(1) amortised work whether [lines] holds at least two valid WGS84 points, returning the last valid point. */
internal fun lastValidTrackPointIfEnough(lines: List<List<GeoPoint>>): GeoPoint? {
    var count = 0
    for (segment in lines) {
        for (pt in segment) {
            if (!isValidWgs84(pt)) continue
            count++
            if (count >= 2) break
        }
        if (count >= 2) break
    }
    if (count < 2) return null
    for (segIdx in lines.indices.reversed()) {
        val segment = lines[segIdx]
        for (ptIdx in segment.indices.reversed()) {
            val pt = segment[ptIdx]
            if (isValidWgs84(pt)) return pt
        }
    }
    return null
}

/**
 * Flattens multi-segment track [lines] into a single valid WGS84 polyline, dropping consecutive
 * duplicates and reporting whether any gap between consecutive parts exceeds [PART_GAP_NOTICE_METERS].
 */
internal fun flattenTrackLinesWithGaps(lines: List<List<GeoPoint>>): FlattenedTrackLine {
    val out = ArrayList<GeoPoint>()
    var prevPartEnd: GeoPoint? = null
    var hasLongGap = false
    for (segment in lines) {
        var partStart: GeoPoint? = null
        var partEnd: GeoPoint? = null
        for (pt in segment) {
            if (!isValidWgs84(pt)) continue
            if (partStart == null) partStart = pt
            partEnd = pt
            if (out.isEmpty() || out.last() != pt) out += pt
        }
        if (prevPartEnd != null && partStart != null && metersBetween(prevPartEnd, partStart) > PART_GAP_NOTICE_METERS) {
            hasLongGap = true
        }
        if (partEnd != null) prevPartEnd = partEnd
    }
    return if (out.size >= 2) FlattenedTrackLine(out, hasLongGap) else FlattenedTrackLine(emptyList(), false)
}

/** Maximum points kept in a line-only fallback route, matching `/trace_route`'s trace cap. */
internal const val MAX_LINE_ONLY_POINTS = MAX_TRACE_POINTS

/**
 * Simplifies dense polylines past [maxPoints] while preserving start, end, and shape turns,
 * keeping [points] unchanged if simplification collapses the line to zero length.
 */
internal fun simplifyLineOnlyPoints(
    points: List<GeoPoint>,
    maxPoints: Int = MAX_LINE_ONLY_POINTS,
): List<GeoPoint> {
    require(points.size >= 2) { "A line-only route needs at least two points" }
    if (points.size <= maxPoints || maxPoints < 2) return points
    val simplified = simplifyRoutePoints(points) { it.size <= maxPoints }
    if (simplified.size < 2) return points
    val simplifiedMeters = cumulativeMeters(simplified).last()
    if (!simplifiedMeters.isFinite() || simplifiedMeters <= 0.0) return points
    return simplified
}

/**
 * Scales [alongMeters] measured along [fromRoute] onto [toRoute] by their cumulative polyline
 * lengths so progress on a simplified line-only track maps proportionally onto a full or
 * road-matched route on retry.
 */
internal fun scaleSavedAlong(
    alongMeters: Double,
    fromRoute: Route?,
    toRoute: Route,
): Double {
    if (!alongMeters.isFinite() || alongMeters <= 0.0) return 0.0
    if (fromRoute == null || fromRoute === toRoute) return alongMeters
    if (fromRoute.points.size < 2 || toRoute.points.size < 2) return alongMeters
    val fromLength = cumulativeMeters(fromRoute.points).last()
    val toLength = cumulativeMeters(toRoute.points).last()
    if (!fromLength.isFinite() || !toLength.isFinite() || fromLength <= 0.0 || toLength <= 0.0) return alongMeters
    return (alongMeters * toLength / fromLength).coerceIn(0.0, toLength)
}

/** Builds a turn-free [Route] directly from [points] for [mode] when offline or map-matching fails. */
internal fun buildLineOnlyRoute(
    points: List<GeoPoint>,
    mode: TravelMode,
): Route {
    val routePoints = simplifyLineOnlyPoints(points)
    val meters = cumulativeMeters(routePoints).last().coerceAtLeast(0.0)
    val seconds = meters / defaultSpeedMetersPerSecond(mode)
    return Route(
        points = routePoints,
        seconds = seconds,
        meters = meters,
        steps = emptyList(),
        legs = listOf(RouteLeg(seconds = seconds, meters = meters, endPointIndex = routePoints.lastIndex)),
    )
}

private fun defaultSpeedMetersPerSecond(mode: TravelMode): Double =
    when (mode) {
        TravelMode.Walk -> 1.35
        TravelMode.Bike -> 4.5
        TravelMode.Car, TravelMode.Transit -> 15.0
    }

/** Plain explanation shown in the guidance banner when following the raw track line without turns. */
internal fun lineOnlyReasonText(
    answer: RouteAnswer?,
    offlineMode: Boolean,
    hasLongPartGap: Boolean = false,
): String {
    val base =
        when {
            offlineMode -> "Offline${FACT_SEPARATOR}following the line without turns"
            answer is RouteAnswer.NoRoute -> "Couldn't match to roads${FACT_SEPARATOR}following the line"
            else -> "No routing server${FACT_SEPARATOR}following the line"
        }
    return if (hasLongPartGap) "$base. $PART_GAP_NOTICE_TEXT" else base
}

/**
 * Slices [route] from [alongMeters] onward, remapping step indices and remaining meters/seconds
 * while keeping turn instructions along the remaining path.
 */
internal fun sliceRouteFrom(
    route: Route,
    alongMeters: Double,
): Route {
    val points = route.points
    if (points.size < 2 || alongMeters <= 0.0) return route
    val along = cumulativeMeters(points)
    val total = along.last()
    if (total <= 0.0 || alongMeters >= total) return terminalZeroRoute(route)
    var seg = 0
    while (seg < points.size - 2 && along[seg + 1] <= alongMeters) seg++
    val segLen = along[seg + 1] - along[seg]
    val t = if (segLen > 0.0) ((alongMeters - along[seg]) / segLen).coerceIn(0.0, 1.0) else 0.0
    val startPt = interpolateGeoPoint(points[seg], points[seg + 1], t)
    val tail = points.subList(seg + 1, points.size)
    val prependStart = startPt != tail.first()
    val slicedPoints =
        buildList(tail.size + 1) {
            if (prependStart) add(startPt)
            addAll(tail)
        }
    if (slicedPoints.size < 2) return terminalZeroRoute(route)
    val firstKeptOrigIndex = seg + 1
    val indexShift = firstKeptOrigIndex - if (prependStart) 1 else 0
    val remainingSteps =
        route.steps.mapNotNull { step ->
            if (step.shapeIndex < firstKeptOrigIndex) {
                null
            } else {
                val shifted = (step.shapeIndex - indexShift).coerceIn(0, slicedPoints.lastIndex)
                step.copy(shapeIndex = shifted)
            }
        }
    val remainingMeters = (total - alongMeters).coerceAtLeast(0.0)
    val remainingSeconds = if (total > 0.0) route.seconds * (remainingMeters / total) else 0.0
    return Route(
        points = slicedPoints,
        seconds = remainingSeconds,
        meters = remainingMeters,
        steps = remainingSteps,
        legs =
            listOf(
                RouteLeg(
                    seconds = remainingSeconds,
                    meters = remainingMeters,
                    stepRange = remainingSteps.indices,
                    endPointIndex = slicedPoints.lastIndex,
                ),
            ),
        hasToll = route.hasToll,
        hasHighway = route.hasHighway,
        hasFerry = route.hasFerry,
        hasHighwayKnown = route.hasHighwayKnown,
    )
}

private fun terminalZeroRoute(route: Route): Route {
    val end = route.points.last()
    val endPoints = listOf(end, end)
    val arriveStep = route.steps.lastOrNull()
    return if (arriveStep != null) {
        route.copy(
            points = endPoints,
            meters = 0.0,
            seconds = 0.0,
            steps = listOf(arriveStep.copy(shapeIndex = endPoints.lastIndex, meters = 0.0, seconds = 0.0)),
            legs = listOf(RouteLeg(seconds = 0.0, meters = 0.0, stepRange = 0..0, endPointIndex = endPoints.lastIndex)),
        )
    } else {
        Route(
            points = endPoints,
            seconds = 0.0,
            meters = 0.0,
            steps = emptyList(),
            legs = listOf(RouteLeg(seconds = 0.0, meters = 0.0, endPointIndex = endPoints.lastIndex)),
            hasToll = route.hasToll,
            hasHighway = route.hasHighway,
            hasFerry = route.hasFerry,
            hasHighwayKnown = route.hasHighwayKnown,
        )
    }
}

/**
 * Joins an [approach] route (leading from the user's position to the saved line) with [saved] (the
 * remaining saved route), omitting the approach's final "Arrive" announcement so guidance flows
 * continuously into [saved].
 */
internal fun combineApproachAndSavedRoute(
    approach: Route,
    saved: Route,
): Route {
    if (approach.points.size < 2) return saved
    if (saved.points.size < 2) return approach
    val joinedAtJunction = approach.points.last() == saved.points.first()
    val offset = if (joinedAtJunction) approach.points.size - 1 else approach.points.size
    val points =
        buildList(approach.points.size + saved.points.size) {
            addAll(approach.points)
            addAll(if (joinedAtJunction) saved.points.drop(1) else saved.points)
        }
    val approachSteps =
        if (approach.steps.lastOrNull()?.turn == Turn.Arrive) {
            if (saved.steps.isNotEmpty()) {
                approach.steps.dropLast(1)
            } else {
                val last = approach.steps.last()
                approach.steps.dropLast(1) + last.copy(instruction = "Continue onto the route.", turn = Turn.Straight, spoken = null)
            }
        } else {
            approach.steps
        }
    val savedSteps = saved.steps.map { it.copy(shapeIndex = (it.shapeIndex + offset).coerceIn(0, points.lastIndex)) }
    val steps = approachSteps + savedSteps
    val approachLeg =
        RouteLeg(
            seconds = approach.seconds,
            meters = approach.meters,
            stepRange = approachSteps.indices,
            endPointIndex = approach.points.lastIndex,
            hasToll = approach.hasToll,
        )
    val savedLegStart = approachSteps.size
    val savedLegs =
        if (saved.legs.isEmpty()) {
            listOf(
                RouteLeg(
                    seconds = saved.seconds,
                    meters = saved.meters,
                    stepRange = savedLegStart until steps.size,
                    endPointIndex = points.lastIndex,
                    hasToll = saved.hasToll,
                ),
            )
        } else {
            saved.legs.map { leg ->
                RouteLeg(
                    seconds = leg.seconds,
                    meters = leg.meters,
                    stepRange =
                        if (leg.stepRange.isEmpty()) {
                            savedLegStart until savedLegStart
                        } else {
                            (leg.stepRange.first + savedLegStart)..(leg.stepRange.last + savedLegStart)
                        },
                    endPointIndex =
                        if (leg.endPointIndex >=
                            0
                        ) {
                            (leg.endPointIndex + offset).coerceAtMost(points.lastIndex)
                        } else {
                            points.lastIndex
                        },
                    hasToll = leg.hasToll,
                )
            }
        }
    return Route(
        points = points,
        seconds = approach.seconds + saved.seconds,
        meters = approach.meters + saved.meters,
        steps = steps,
        legs = listOf(approachLeg) + savedLegs,
        hasToll = approach.hasToll || saved.hasToll,
        hasHighway = approach.hasHighway || saved.hasHighway,
        hasFerry = approach.hasFerry || saved.hasFerry,
        hasHighwayKnown = approach.hasHighwayKnown && saved.hasHighwayKnown,
    )
}

/**
 * The user's place on a saved route's active [route] between positions, [startAlong] metres along it
 * at [startMark]. One rule ([locate]); the line's distances are measured once, and a position looks
 * only at the line's segments inside its window.
 */
internal class SavedLineLocator(
    val route: Route,
    startAlong: Double = 0.0,
    startMark: ComparableTimeMark? = null,
) {
    private val points = route.points
    private val along = cumulativeMeters(points)
    private val total = along.last()

    /** The place, in metres along [route]; it never goes back. */
    var place: Double = startAlong.coerceIn(0.0, total)
        private set
    private var placeMark: ComparableTimeMark? = startMark

    /** Segments of the line the positions so far looked at, for the test of the work per position. */
    internal var segmentsLooked: Long = 0
        private set

    private var matchSegment = 0
    private var matchAlong = 0.0
    private var matchOff = 0.0

    /**
     * The user's [position] (within [accuracyMeters]), measured at [fixMark] on the time since boot:
     * null when it is less accurate than [SAVED_GOOD_ACCURACY_METERS], which changes nothing. Else it
     * is looked for from [SAVED_PROGRESS_BACK_METERS] behind the place to the lesser of
     * [SAVED_PROGRESS_AHEAD_FACTOR] times its distance from the place and [SAVED_MAX_SPEED_MPS] times
     * the seconds since the last position taken, plus [SAVED_PROGRESS_BASE_AHEAD_METERS], ahead.
     * Within [OFF_ROUTE_METERS] of the line there, the place moves to it, never back ([SavedLineFix.onLine];
     * arrival only then). Else the place stays and the progress is held there.
     */
    fun locate(
        position: GeoPoint,
        accuracyMeters: Double?,
        fixMark: ComparableTimeMark,
    ): SavedLineFix? {
        if (accuracyMeters != null && accuracyMeters > SAVED_GOOD_ACCURACY_METERS) return null
        val placePoint = pointOnLine(place)
        val moved = metersBetween(placePoint, position)
        val seconds = placeMark?.let { (fixMark - it).toDouble(DurationUnit.SECONDS).coerceAtLeast(0.0) }
        val ahead = minOf(moved * SAVED_PROGRESS_AHEAD_FACTOR, seconds?.let { it * SAVED_MAX_SPEED_MPS } ?: Double.MAX_VALUE)
        val found = findNearestInWindow(position, place - SAVED_PROGRESS_BACK_METERS, place + ahead + SAVED_PROGRESS_BASE_AHEAD_METERS)
        if (!found || matchOff > OFF_ROUTE_METERS) {
            return SavedLineFix(held(metersBetween(position, placePoint)), onLine = false)
        }
        if (matchAlong > place) place = matchAlong
        placeMark = fixMark
        val segment = if (place == matchAlong) matchSegment else segmentAt(place)
        val progress = progressOnLine(route, along, segment, place, matchOff, offRoute = false, arrived = total - place < ARRIVED_METERS)
        return SavedLineFix(progress, onLine = true)
    }

    /** The progress at the place, [offBy] metres from the user, never off the route or arrived. */
    fun held(offBy: Double): RouteProgress = progressOnLine(route, along, segmentAt(place), place, offBy, offRoute = false, arrived = false)

    /**
     * Streams the nearest place of the line to [position] between [from] and [to] metres along
     * into [matchSegment], [matchAlong], and [matchOff] without per-segment heap allocations. Of
     * stretches of line about as near as the nearest (within 5 m), the one closest along to the
     * place; within a stretch, of places as near (the two sides of a turn), the first at or after
     * the place.
     */
    private fun findNearestInWindow(
        position: GeoPoint,
        from: Double,
        to: Double,
    ): Boolean {
        val start = from.coerceIn(0.0, total)
        val end = to.coerceIn(start, total)
        val firstSeg = segmentAt(start)
        var lastSeg = firstSeg - 1
        var minOff = Double.POSITIVE_INFINITY
        var i = firstSeg
        while (i < points.size - 1 && along[i] <= end) {
            segmentsLooked++
            val t = segmentInWindowT(position, i, start, end)
            val off = metersToSegmentPoint(position, points[i], points[i + 1], t)
            if (off < minOff) minOff = off
            lastSeg = i
            i++
        }
        if (lastSeg < firstSeg) return false
        val near = minOff + WINDOW_SAME_METERS
        var hasBest = false
        var bestSeg = 0
        var bestAlong = 0.0
        var bestOff = 0.0
        var inRun = false
        var pickSeg = 0
        var pickAlong = 0.0
        var pickOff = 0.0
        for (k in firstSeg..lastSeg) {
            val t = segmentInWindowT(position, k, start, end)
            val off = metersToSegmentPoint(position, points[k], points[k + 1], t)
            if (off <= near) {
                val segAlong = along[k] + t * (along[k + 1] - along[k])
                if (!inRun) {
                    inRun = true
                    pickSeg = k
                    pickAlong = segAlong
                    pickOff = off
                } else {
                    val closer = off < pickOff - WINDOW_TIE_METERS
                    val asNear = off <= pickOff + WINDOW_TIE_METERS
                    if (closer || (asNear && pickAlong < place && segAlong > pickAlong)) {
                        pickSeg = k
                        pickAlong = segAlong
                        pickOff = off
                    }
                }
            }
            if (inRun && (off > near || k == lastSeg)) {
                if (!hasBest || abs(pickAlong - place) < abs(bestAlong - place)) {
                    hasBest = true
                    bestSeg = pickSeg
                    bestAlong = pickAlong
                    bestOff = pickOff
                }
                inRun = false
            }
        }
        if (!hasBest) return false
        matchSegment = bestSeg
        matchAlong = bestAlong
        matchOff = bestOff
        return true
    }

    private fun segmentInWindowT(
        position: GeoPoint,
        segment: Int,
        start: Double,
        end: Double,
    ): Double {
        val length = along[segment + 1] - along[segment]
        val minT = if (length > 0.0) ((start - along[segment]) / length).coerceIn(0.0, 1.0) else 0.0
        val maxT = if (length > 0.0) ((end - along[segment]) / length).coerceIn(minT, 1.0) else 0.0
        return segmentClosestFraction(position, points[segment], points[segment + 1]).coerceIn(minT, maxT)
    }

    private fun segmentAt(at: Double): Int {
        // The last segment that starts at or before [at] (binary search: the line can be 15,000 points).
        var lo = 0
        var hi = points.size - 2
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (along[mid] <= at) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun pointOnLine(at: Double): GeoPoint {
        val i = segmentAt(at)
        val length = along[i + 1] - along[i]
        return interpolateGeoPoint(points[i], points[i + 1], if (length > 0.0) (at - along[i]) / length else 0.0)
    }
}

/** Stretches of line about this much farther than the nearest in a saved route's window are as near. */
private const val WINDOW_SAME_METERS = 5.0

/** Within a stretch, places this much farther than its nearest are as near (the two sides of a turn). */
private const val WINDOW_TIE_METERS = 0.5

/** A position on a saved route: the [progress], and whether it was on the line in its window ([onLine]). */
internal data class SavedLineFix(
    val progress: RouteProgress,
    val onLine: Boolean,
)

/** A place on a line: [along] metres from its start, [off] metres from the position, at [point]. */
internal data class LinePlace(
    val along: Double,
    val off: Double,
    val point: GeoPoint,
)

private const val REVERSAL_ARM_METERS = 25.0
private const val REVERSAL_COS = -0.5

/**
 * Where Continue from here takes up a saved [route] for a user at [position] who was last on it
 * [lastAlong] metres along: one look along the whole line for the nearest place. Contiguous runs
 * of segments within [CONTINUE_SAME_METERS] of the nearest distance are grouped into passes
 * (splitting when the line leaves that band at a vertex or reverses direction at a turn), keeping
 * the nearest point of each pass. Then the first pass after [lastAlong] (from
 * [SAVED_PROGRESS_BACK_METERS] behind it, as the window: somebody who stepped aside is still on the
 * pass they were on), else the one closest before it. The route's last [NEAR_SAVED_LINE_METERS],
 * which would end it at once (a loop back at its trailhead), are taken only when nearer along than
 * the place before.
 */
internal fun continuePlaceOnLine(
    route: Route,
    position: GeoPoint,
    lastAlong: Double,
): LinePlace {
    val points = route.points
    val along = cumulativeMeters(points)
    val places =
        (0 until points.size - 1).map { i ->
            val t = distanceToSegmentMeters(position, points[i], points[i + 1]).second
            val point = interpolateGeoPoint(points[i], points[i + 1], t)
            LinePlace(along[i] + t * (along[i + 1] - along[i]), metersBetween(position, point), point)
        }
    val near = places.minOf { it.off } + CONTINUE_SAME_METERS
    val passes = ArrayList<LinePlace>()
    var i = 0
    while (i < places.size) {
        if (places[i].off > near) {
            i++
            continue
        }
        val runStart = i
        var best = places[i]
        while (i + 1 < places.size &&
            places[i + 1].off <= near &&
            metersBetween(position, points[i + 1]) <= near &&
            !reversesAtVertex(points, along, places, runStart, i + 1, near, position)
        ) {
            i++
            if (places[i].off < best.off) best = places[i]
        }
        passes += best
        i++
    }
    val from = lastAlong - SAVED_PROGRESS_BACK_METERS
    val after = passes.firstOrNull { it.along >= from }
    val before = passes.lastOrNull { it.along < from } ?: return checkNotNull(after)
    val endsAtOnce =
        after != null && after.along >= along.last() - NEAR_SAVED_LINE_METERS && after.along - lastAlong > lastAlong - before.along
    return if (after == null || endsAtOnce) before else after
}

private fun reversesAtVertex(
    points: List<GeoPoint>,
    along: DoubleArray,
    places: List<LinePlace>,
    runStart: Int,
    vertex: Int,
    near: Double,
    position: GeoPoint,
): Boolean {
    val origin = points[vertex]
    val segIn = planar(origin, points[vertex - 1])
    val segOut = planar(points[vertex + 1], origin)
    val runDir = planar(origin, points[runStart])
    val dotSeg = segIn.first * segOut.first + segIn.second * segOut.second
    val dotRun = runDir.first * segOut.first + runDir.second * segOut.second
    if (dotSeg > 0.0 && dotRun >= 0.0) return false

    var back = vertex - 1
    while (back > runStart && along[vertex] - along[back] < REVERSAL_ARM_METERS) back--
    val inVec = planar(origin, points[back])
    val inLen = hypot(inVec.first, inVec.second)
    if (inLen == 0.0) return false

    var fwdSeg = vertex
    while (fwdSeg + 1 < places.size &&
        along[fwdSeg + 1] - along[vertex] < REVERSAL_ARM_METERS &&
        places[fwdSeg + 1].off <= near &&
        metersBetween(position, points[fwdSeg + 1]) <= near
    ) {
        fwdSeg++
    }
    val outVec = planar(points[fwdSeg + 1], origin)
    val outLen = hypot(outVec.first, outVec.second)
    if (outLen == 0.0) return false

    val cos = (inVec.first * outVec.first + inVec.second * outVec.second) / (inLen * outLen)
    return cos <= REVERSAL_COS
}
