package to.pubky.maps.routing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import kotlin.math.abs

/** Gaps up to this length inside OSM tunnel tagging merge into one continuous tunnel. */
private const val MERGE_TUNNEL_GAP_METERS = 25.0

/** Minimum tunnel length kept after mapping edge indices to route points. */
private const val MIN_TUNNEL_LENGTH_METERS = 1.0

/** Road-speed equality tolerance when merging adjacent speed spans (m/s). */
private const val SPEED_MERGE_EPSILON_MPS = 0.05

/** One contiguous tunnel stretch along a [Route], in cumulative route metres. */
data class RouteTunnel(
    val startAlong: Double,
    val endAlong: Double,
)

/** One road-speed cap along a [Route], in cumulative route metres and m/s. */
data class RouteSpeedSpan(
    val startAlong: Double,
    val endAlong: Double,
    val speedMps: Double,
)

/** Extracted tunnel stretches and per-edge speed caps for one [Route]. */
data class RouteTunnels(
    val tunnels: List<RouteTunnel> = emptyList(),
    val speedSpans: List<RouteSpeedSpan> = emptyList(),
) {
    /** Returns the tunnel containing [along], or null if outside every tunnel. */
    fun tunnelAt(along: Double): RouteTunnel? = tunnels.firstOrNull { along >= it.startAlong - 0.5 && along < it.endAlong - 0.5 }

    /** Returns the next tunnel starting after [along], or null if none lies ahead. */
    fun nextTunnelAhead(along: Double): RouteTunnel? = tunnels.firstOrNull { it.startAlong > along }

    /** Returns the road speed cap (m/s) at [along], or null if unknown for that stretch. */
    fun speedAt(along: Double): Double? = spanAt(along)?.speedMps

    internal fun spanAt(along: Double): RouteSpeedSpan? {
        if (speedSpans.isEmpty()) return null
        var lo = 0
        var hi = speedSpans.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val span = speedSpans[mid]
            when {
                along < span.startAlong -> hi = mid - 1
                along >= span.endAlong && mid < speedSpans.lastIndex -> lo = mid + 1
                else -> return span.takeIf { along >= it.startAlong && along <= it.endAlong }
            }
        }
        return null
    }
}

/** Combined output of one `/trace_attributes` pass over a route. */
internal data class RouteTraceResult(
    val tollGeo: RouteTollGeo?,
    val tunnels: RouteTunnels,
    val allSlicesSucceeded: Boolean = true,
)

/**
 * Slices all legs of [route] within [maxPoints] and [maxMeters] so one `/trace_attributes` pass
 * covers both toll classification and every tunnel along the route.
 */
internal fun buildTraceRouteSlices(
    route: Route,
    maxPoints: Int = MAX_TRACE_POINTS,
    maxMeters: Double = MAX_TRACE_METERS,
): List<TraceTollSlice> {
    if (route.points.size < 2) return emptyList()
    val legSpans = legPointRanges(route)
    val slices = ArrayList<TraceTollSlice>(legSpans.size)
    for (range in legSpans) {
        for (chunk in splitTraceRange(route.points, range.first, range.last, maxPoints, maxMeters)) {
            slices += TraceTollSlice(chunk, encodePolyline6(route.points.subList(chunk.first, chunk.last + 1)))
        }
    }
    return slices
}

/** Extracts merged tunnel spans and per-edge road speed caps for [route] from [edges]. */
internal fun extractRouteTunnels(
    route: Route,
    edges: List<ValhallaTraceEdge>,
): RouteTunnels {
    if (route.points.size < 2 || edges.isEmpty()) return RouteTunnels()
    val along = cumulativeMeters(route.points)
    val lastIdx = along.lastIndex
    val rawTunnels = ArrayList<RouteTunnel>()
    val rawSpeeds = ArrayList<RouteSpeedSpan>()
    val sortedEdges =
        edges.sortedWith(compareBy<ValhallaTraceEdge> { it.beginShapeIndex }.thenBy { it.endShapeIndex })

    for (edge in sortedEdges) {
        val sIdx = edge.beginShapeIndex.coerceIn(0, lastIdx)
        val eIdx = edge.endShapeIndex.coerceIn(sIdx, lastIdx)
        val startAlong = along[sIdx]
        val endAlong = along[eIdx]
        if (endAlong <= startAlong) continue

        if (edge.speedKmh.isFinite() && edge.speedKmh > 0.0) {
            val speedMps = edge.speedKmh / 3.6
            val prev = rawSpeeds.lastOrNull()
            if (prev != null &&
                startAlong <= prev.endAlong + 0.5 &&
                abs(prev.speedMps - speedMps) <= SPEED_MERGE_EPSILON_MPS
            ) {
                rawSpeeds[rawSpeeds.lastIndex] = prev.copy(endAlong = maxOf(prev.endAlong, endAlong))
            } else if (prev == null || endAlong > prev.endAlong) {
                val clippedStart = if (prev != null) maxOf(startAlong, prev.endAlong) else startAlong
                if (endAlong > clippedStart) {
                    rawSpeeds += RouteSpeedSpan(clippedStart, endAlong, speedMps)
                }
            }
        }

        if (edge.tunnel) {
            val prev = rawTunnels.lastOrNull()
            if (prev != null && startAlong <= prev.endAlong + MERGE_TUNNEL_GAP_METERS) {
                rawTunnels[rawTunnels.lastIndex] = prev.copy(endAlong = maxOf(prev.endAlong, endAlong))
            } else {
                rawTunnels += RouteTunnel(startAlong, endAlong)
            }
        }
    }

    val tunnels = rawTunnels.filter { it.endAlong - it.startAlong >= MIN_TUNNEL_LENGTH_METERS }
    return RouteTunnels(tunnels = tunnels, speedSpans = rawSpeeds)
}

/**
 * Advances from [startAlong] up to [maxAlong] over [dtSeconds] along [route] at [userSpeedMps],
 * capping speed per road edge from [routeTunnels] (or step/route speed if edge speeds are absent).
 */
internal fun advanceAlongRoute(
    route: Route,
    startAlong: Double,
    dtSeconds: Double,
    userSpeedMps: Double,
    routeTunnels: RouteTunnels,
    maxAlong: Double,
): Double {
    if (dtSeconds <= 0.0 || userSpeedMps <= 0.0 || startAlong >= maxAlong) {
        return startAlong.coerceAtMost(maxAlong)
    }
    var along = startAlong
    var remainingTime = dtSeconds
    walkRouteSpeedSpans(route, startAlong, maxAlong, routeTunnels, userSpeedMps) { spanStart, spanEnd, effectiveSpeed ->
        val dist = (spanEnd - spanStart).coerceAtLeast(0.0)
        val timeNeeded = dist / effectiveSpeed
        if (remainingTime <= timeNeeded) {
            along = spanStart + effectiveSpeed * remainingTime
            remainingTime = 0.0
            false
        } else {
            along = spanEnd
            remainingTime -= timeNeeded
            remainingTime > 1e-6
        }
    }
    return along.coerceIn(startAlong, maxAlong)
}

internal fun timeToReachAlong(
    route: Route,
    startAlong: Double,
    targetAlong: Double,
    userSpeedMps: Double,
    routeTunnels: RouteTunnels,
): Double {
    if (targetAlong <= startAlong || userSpeedMps <= 0.0) return 0.0
    var totalSeconds = 0.0
    walkRouteSpeedSpans(route, startAlong, targetAlong, routeTunnels, userSpeedMps) { spanStart, spanEnd, effectiveSpeed ->
        totalSeconds += (spanEnd - spanStart).coerceAtLeast(0.0) / effectiveSpeed
        true
    }
    return totalSeconds
}

private inline fun walkRouteSpeedSpans(
    route: Route,
    startAlong: Double,
    maxAlong: Double,
    routeTunnels: RouteTunnels,
    userSpeedMps: Double,
    onSegment: (segStart: Double, segEnd: Double, effectiveSpeed: Double) -> Boolean,
) {
    var along = startAlong
    val spans = routeTunnels.speedSpans
    var spanIdx = spans.indexOfFirst { it.endAlong > along }
    if (spanIdx < 0) spanIdx = spans.size
    val fallbackCap = fallbackRouteSpeedMps(route)

    while (along < maxAlong - 1e-4) {
        val span = spans.getOrNull(spanIdx)
        val capMps: Double
        val nextBoundary: Double
        when {
            span == null -> {
                capMps = stepSpeedAt(route, along) ?: fallbackCap ?: userSpeedMps
                nextBoundary = maxAlong
            }

            along < span.startAlong - 1e-4 -> {
                capMps = stepSpeedAt(route, along) ?: fallbackCap ?: userSpeedMps
                nextBoundary = minOf(span.startAlong, maxAlong)
            }

            else -> {
                capMps = span.speedMps
                nextBoundary = minOf(span.endAlong, maxAlong)
                spanIdx += 1
            }
        }
        val effectiveSpeed = minOf(userSpeedMps, capMps)
        if (effectiveSpeed <= 0.0) break
        if (nextBoundary - along <= 1e-6) {
            along = maxOf(along, nextBoundary)
            continue
        }
        if (!onSegment(along, nextBoundary, effectiveSpeed)) break
        along = nextBoundary
    }
}

private fun stepSpeedAt(
    route: Route,
    alongMeters: Double,
): Double? {
    if (route.steps.isEmpty() || route.points.size < 2) return null
    val cum = cumulativeMeters(route.points)
    var activeStep: RouteStep? = null
    for (step in route.steps) {
        val idx = step.shapeIndex.coerceIn(0, cum.lastIndex)
        if (cum[idx] <= alongMeters) activeStep = step else break
    }
    val step = activeStep ?: return null
    return if (step.seconds > 0.0 && step.meters > 0.0) step.meters / step.seconds else null
}

private fun fallbackRouteSpeedMps(route: Route): Double? =
    if (route.seconds > 0.0 && route.meters > 0.0) route.meters / route.seconds else null

/**
 * Slices [route], queries `/trace_attributes` once per slice sequentially on [server], and
 * computes toll metadata (when [includeTolls]) plus tunnel spans and road speeds off-thread on [work].
 * For [TravelMode.Walk], if `walk_or_snap` answers with a different number of points than sent, no
 * tunnels are taken from it. If a slice fails on a tolled Car route, toll notices fall back to
 * tracing only the tolled stretches so existing toll rules are preserved.
 */
internal suspend fun computeRouteTraceAttributes(
    route: Route,
    mode: TravelMode,
    server: String,
    includeTolls: Boolean,
    traceClient: TollTraceRouting,
    work: CoroutineDispatcher,
    vehicle: VehicleProfile? = null,
): RouteTraceResult? {
    val slices = withContext(work) { buildTraceRouteSlices(route) }
    if (slices.isEmpty()) return null
    val allEdges = ArrayList<ValhallaTraceEdge>()
    val succeededRanges = ArrayList<IntRange>(slices.size)
    var anySliceFailed = false
    for (slice in slices) {
        val json = traceClient.traceAttributes(server, slice.encodedPolyline, mode)
        if (json == null) {
            anySliceFailed = true
            continue
        }
        val parsed = withContext(work) { runCatching { parseValhallaTraceAttributes(json) }.getOrNull() }
        if (parsed == null) {
            anySliceFailed = true
            continue
        }
        val sentCount = slice.range.last - slice.range.first + 1
        val localLast = sentCount - 1
        if (mode == TravelMode.Walk) {
            val mismatchedWalkCount =
                (parsed.shapePointCount != null && parsed.shapePointCount != sentCount) ||
                    (parsed.shapePointCount == null && parsed.edges.any { it.endShapeIndex > localLast })
            if (mismatchedWalkCount) {
                return RouteTraceResult(tollGeo = null, tunnels = RouteTunnels(), allSlicesSucceeded = true)
            }
        }
        allEdges += mapSliceEdges(parsed.edges, slice.range)
        succeededRanges += slice.range
    }

    val tollGeo =
        if (!includeTolls) {
            null
        } else if (!anySliceFailed) {
            withContext(work) { analyzeTraceTolls(route, allEdges) }
        } else {
            resolvePartialTollGeo(route, mode, server, traceClient, work, vehicle, allEdges, succeededRanges)
        }

    if (tollGeo == null && allEdges.isEmpty()) return null
    val tunnels = withContext(work) { extractRouteTunnels(route, allEdges) }
    return RouteTraceResult(
        tollGeo = tollGeo,
        tunnels = tunnels,
        allSlicesSucceeded = !anySliceFailed,
    )
}

private fun mapSliceEdges(
    edges: List<ValhallaTraceEdge>,
    range: IntRange,
): List<ValhallaTraceEdge> =
    edges.map { edge ->
        val begin = (range.first + edge.beginShapeIndex).coerceIn(range.first, range.last)
        val end = (range.first + edge.endShapeIndex).coerceIn(begin, range.last)
        edge.copy(beginShapeIndex = begin, endShapeIndex = end)
    }

private suspend fun resolvePartialTollGeo(
    route: Route,
    mode: TravelMode,
    server: String,
    traceClient: TollTraceRouting,
    work: CoroutineDispatcher,
    vehicle: VehicleProfile?,
    allEdges: List<ValhallaTraceEdge>,
    succeededRanges: List<IntRange>,
): RouteTollGeo? {
    val tollSlices = withContext(work) { buildTraceTollSlices(route, vehicle) }
    if (tollSlices.isEmpty()) return null
    val allCovered =
        tollSlices.all { ts ->
            succeededRanges.any { s -> ts.range.first >= s.first && ts.range.last <= s.last }
        }
    if (allCovered) {
        return withContext(work) { analyzeTraceTolls(route, allEdges) }
    }
    val heavy = (vehicle?.weightTonnes ?: 0.0) > HEAVY_TONNES_THRESHOLD
    if (heavy || !route.steps.any { it.toll }) return null
    val fallbackEdges = ArrayList<ValhallaTraceEdge>()
    for (ts in tollSlices) {
        val covered = succeededRanges.any { s -> ts.range.first >= s.first && ts.range.last <= s.last }
        if (covered) {
            fallbackEdges += allEdges.filter { it.endShapeIndex > ts.range.first && it.beginShapeIndex < ts.range.last }
            continue
        }
        val json = traceClient.traceAttributes(server, ts.encodedPolyline, mode) ?: return null
        val parsed = withContext(work) { runCatching { parseValhallaTraceAttributes(json) }.getOrNull() } ?: return null
        fallbackEdges += mapSliceEdges(parsed.edges, ts.range)
    }
    return withContext(work) { analyzeTraceTolls(route, fallbackEdges) }
}

/** Distance-weighted geo helper exposed for tests and offline/cache helpers. */
internal fun Route.totalMetersByGeometry(): Double = if (points.size >= 2) cumulativeMeters(points).last() else meters.coerceAtLeast(0.0)

internal fun tunnelLocationPoint(
    route: Route,
    alongMeters: Double,
): GeoPoint? = if (route.points.size >= 2) pointAtAlong(route, alongMeters) else null
