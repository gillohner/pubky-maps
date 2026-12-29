package to.pubky.maps.routing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint

internal const val HEAVY_TONNES_THRESHOLD = 3.5
internal const val TALL_CAR_HEIGHT_METERS = 2.0
internal const val CLASS_3_HEIGHT_METERS = 3.0
internal const val MIN_TOLLED_COUNTRY_KM = 0.5
internal const val MIN_ALL_ROADS_COUNTRY_KM = 0.5
internal const val MIN_STEP_NON_VIGNETTE_KM = 0.5
private const val MAX_MERGE_GAP_POINTS = 100
private const val MAX_MERGE_GAP_METERS = 5_000.0
private const val TOLLED_SLICE_PADDING_POINTS = 2
private const val UNKNOWN_COUNTRY_KEY = "?"

/** Countries whose motorway tolls for vehicles up to 3.5 t mean `"Motorway vignette needed"` (no `"Toll"` on steps). */
internal val VIGNETTE_COUNTRIES = setOf("CH", "CZ", "SK", "SI", "HU")

/**
 * Countries where Valhalla's toll flag can represent either a motorway vignette or a section/bridge
 * toll (`AT` Brenner/Tauern/Felbertauern, `RO`/`BG`/`MD` Danube bridges), shown as
 * `"Vignette or toll needed"` without step `"Toll"` tags.
 */
internal val VIGNETTE_OR_TOLL_COUNTRIES = setOf("AT", "RO", "BG", "MD")

/** Countries omitted from per-step `"Toll"` tags because road tolls there are covered by vignettes or listed rules. */
internal val NO_STEP_TOLL_COUNTRIES = VIGNETTE_COUNTRIES + VIGNETTE_OR_TOLL_COUNTRIES

/** Edge-based country and step toll breakdown returned by `/trace_attributes`. */
data class RouteTollGeo(
    val routeCountries: Set<String> = emptySet(),
    val tolledCountries: Set<String> = emptySet(),
    val nonVignetteTollSteps: Set<Int>? = null,
)

/** One encoded polyline slice of [Route.points] within server point and distance caps. */
internal data class TraceTollSlice(
    val range: IntRange,
    val encodedPolyline: String,
)

/** Whether a route in [mode] with [vehicle] should query `/trace_attributes` on the same routing server. */
internal fun shouldTraceTolls(
    mode: TravelMode,
    vehicle: VehicleProfile?,
    route: Route,
): Boolean {
    if (mode != TravelMode.Car || route.points.size < 2) return false
    return route.hasToll || (vehicle?.weightTonnes ?: 0.0) > HEAVY_TONNES_THRESHOLD
}

/**
 * Single muted toll line for a Car [route], or null while `/trace_attributes` is in flight or when
 * no toll/vehicle rule applies. Country-specific vehicle rules keep un-covered tolled countries
 * visible (`" · Includes tolls"` / vignette) instead of hiding tolls elsewhere.
 */
fun routeTollLine(
    directions: Directions,
    route: Route,
): String? {
    if (directions.mode != TravelMode.Car || directions.tollsPending) return null
    val notices = ArrayList<String>(4)
    val covered = HashSet<String>(4)
    appendVehicleTollNotices(
        vehicle = directions.vehicle,
        route = route,
        routeCountries = directions.routeCountries,
        tolledCountries = directions.tolledCountries,
        notices = notices,
        coveredTolled = covered,
    )
    val heavy = (directions.vehicle?.weightTonnes ?: 0.0) > HEAVY_TONNES_THRESHOLD
    val unavoided = directions.vehicle?.avoidTolls == true
    val uncoveredTolled = directions.tolledCountries - covered
    if (route.hasToll && (uncoveredTolled.isNotEmpty() || notices.isEmpty())) {
        notices += generalTollLine(uncoveredTolled, heavy, unavoided)
    }
    return notices.joinToString(" · ").ifEmpty { null }
}

private fun generalTollLine(
    tolledCountries: Set<String>,
    heavy: Boolean,
    unavoided: Boolean,
): String {
    val allList1 = tolledCountries.isNotEmpty() && tolledCountries.all { it in VIGNETTE_COUNTRIES }
    val allList1Or2 = tolledCountries.isNotEmpty() && tolledCountries.all { it in NO_STEP_TOLL_COUNTRIES }
    return when {
        allList1 && !heavy -> {
            if (unavoided) "Motorway vignette needed — could not avoid" else "Motorway vignette needed"
        }

        allList1Or2 && !heavy -> {
            if (unavoided) "Vignette or toll needed — could not avoid" else "Vignette or toll needed"
        }

        unavoided -> {
            "Tolls on route — could not avoid"
        }

        else -> {
            "Includes tolls"
        }
    }
}

/**
 * Whether [step] at [index] in [directions] should carry a `"Toll"` tag: false outside Car mode,
 * while `/trace_attributes` is pending, when `!step.toll`, or when `/trace_attributes` failed/was
 * unavailable. Only steps with at least 0.5 km or half of the step tolled outside [NO_STEP_TOLL_COUNTRIES]
 * return true.
 */
fun isStepTolled(
    directions: Directions,
    index: Int,
    step: RouteStep,
): Boolean {
    if (directions.mode != TravelMode.Car || !step.toll || directions.tollsPending) return false
    return directions.nonVignetteTollSteps?.let { index in it } ?: false
}

/**
 * Concise on-device toll rules triggered by [vehicle] dimensions/weight/kind in the countries
 * crossed by [route] (with [tolledCountries] used where tolls apply only to tolled road spans).
 */
fun routeVehicleTollNotices(
    vehicle: VehicleProfile?,
    route: Route,
    routeCountries: Set<String>,
    tolledCountries: Set<String> = if (route.hasToll) routeCountries else emptySet(),
): List<String> {
    val notices = ArrayList<String>(4)
    appendVehicleTollNotices(vehicle, route, routeCountries, tolledCountries, notices, HashSet(4))
    return notices
}

/** Returns precomputed vehicle toll notices for [directions] and [route]. */
fun routeVehicleTollNotices(
    directions: Directions,
    route: Route,
): List<String> {
    if (directions.mode != TravelMode.Car || directions.tollsPending) return emptyList()
    return routeVehicleTollNotices(directions.vehicle, route, directions.routeCountries, directions.tolledCountries)
}

private fun appendVehicleTollNotices(
    vehicle: VehicleProfile?,
    route: Route,
    routeCountries: Set<String>,
    tolledCountries: Set<String>,
    notices: MutableList<String>,
    coveredTolled: MutableSet<String>,
) {
    if (vehicle == null) return
    val weight = vehicle.weightTonnes ?: 0.0
    val height = vehicle.heightMeters ?: 0.0
    val heavy = weight > HEAVY_TONNES_THRESHOLD
    if (!heavy && height <= TALL_CAR_HEIGHT_METERS) return
    if (heavy && "CH" in routeCountries) {
        notices += "Over 3.5 t: Swiss heavy vehicle charge applies"
        coveredTolled += "CH"
    }
    if (heavy && route.hasToll && "AT" in tolledCountries) {
        notices += "Over 3.5 t: GO-Box or toll needed in Austria"
        coveredTolled += "AT"
    }
    if (route.hasToll && "FR" in tolledCountries) {
        if (height >= CLASS_3_HEIGHT_METERS || heavy) {
            notices += "Tolls, class 3 in France"
            coveredTolled += "FR"
        } else if (height > TALL_CAR_HEIGHT_METERS) {
            notices += "Tolls, class 2 in France"
            coveredTolled += "FR"
        }
    }
    if (heavy && vehicle.kind == VehicleKind.Van) {
        if ("DE" in routeCountries) {
            notices += "Over 3.5 t van: German truck toll may apply"
            coveredTolled += "DE"
        }
        if ("BE" in routeCountries) {
            notices += "Over 3.5 t van: Belgian truck toll may apply"
            coveredTolled += "BE"
        }
    }
}

/**
 * Builds the `/trace_attributes` polyline slices for [route]: full legs when [vehicle] is over 3.5 t
 * or when `hasToll` has no per-step flags, otherwise only the tolled steps' stretches, each split
 * within [MAX_TRACE_POINTS] and [MAX_TRACE_METERS].
 */
internal fun buildTraceTollSlices(
    route: Route,
    vehicle: VehicleProfile?,
    maxPoints: Int = MAX_TRACE_POINTS,
    maxMeters: Double = MAX_TRACE_METERS,
): List<TraceTollSlice> {
    val points = route.points
    if (points.size < 2) return emptyList()
    val legSpans = legPointRanges(route)
    val heavy = (vehicle?.weightTonnes ?: 0.0) > HEAVY_TONNES_THRESHOLD
    val hasTolledSteps = route.steps.any { it.toll }
    val rawRanges =
        if (heavy || !hasTolledSteps) {
            legSpans
        } else {
            val tolled = collectTolledStepRanges(route, legSpans)
            tolled.ifEmpty { legSpans }
        }
    val slices = ArrayList<TraceTollSlice>(rawRanges.size)
    for (range in rawRanges) {
        for (chunk in splitTraceRange(points, range.first, range.last, maxPoints, maxMeters)) {
            slices += TraceTollSlice(chunk, encodePolyline6(points.subList(chunk.first, chunk.last + 1)))
        }
    }
    return slices
}

private fun legPointRanges(route: Route): List<IntRange> {
    val lastIdx = route.points.lastIndex
    if (lastIdx < 1) return emptyList()
    if (route.legs.isEmpty()) return listOf(0..lastIdx)
    val ranges = ArrayList<IntRange>(route.legs.size)
    var start = 0
    for (leg in route.legs) {
        val end = leg.endPointIndex.coerceIn(start, lastIdx)
        if (end > start) ranges += start..end
        start = end
    }
    return ranges.ifEmpty { listOf(0..lastIdx) }
}

private fun collectTolledStepRanges(
    route: Route,
    legSpans: List<IntRange>,
): List<IntRange> {
    val points = route.points
    val legs = route.legs
    val spansByLeg =
        if (legs.isNotEmpty() && legs.size == legSpans.size) {
            legs.indices.map { legIdx ->
                val legRange = legSpans[legIdx]
                val stepRange = legs[legIdx].stepRange
                collectStepsInRange(route.steps, stepRange, legRange)
            }
        } else {
            listOf(collectStepsInRange(route.steps, route.steps.indices, 0..points.lastIndex))
        }
    val merged = ArrayList<IntRange>()
    for (legSteps in spansByLeg) {
        var current: IntRange? = null
        for (stepSpan in legSteps) {
            val prev = current
            if (prev == null) {
                current = stepSpan
            } else if (shouldMergeTollSpans(points, prev, stepSpan)) {
                current = prev.first..maxOf(prev.last, stepSpan.last)
            } else {
                merged += prev
                current = stepSpan
            }
        }
        current?.let { merged += it }
    }
    return merged
}

private fun collectStepsInRange(
    steps: List<RouteStep>,
    stepIndices: IntRange,
    pointBounds: IntRange,
): List<IntRange> {
    val out = ArrayList<IntRange>()
    for (i in stepIndices) {
        val step = steps.getOrNull(i) ?: continue
        if (!step.toll) continue
        // Include a couple of leading/trailing points so edge_walk has incoming direction context
        // at motorway ramp/fork maneuvers rather than starting on an ambiguous split vertex.
        val rawStart = step.shapeIndex.coerceIn(pointBounds.first, pointBounds.last)
        val rawNext = if (i + 1 in stepIndices) steps[i + 1].shapeIndex else pointBounds.last
        val rawEnd = rawNext.coerceIn(rawStart, pointBounds.last)
        if (rawEnd <= rawStart) continue
        val start = (rawStart - TOLLED_SLICE_PADDING_POINTS).coerceAtLeast(pointBounds.first)
        val end = (rawEnd + TOLLED_SLICE_PADDING_POINTS).coerceAtMost(pointBounds.last)
        out += start..end
    }
    return out
}

private fun shouldMergeTollSpans(
    points: List<GeoPoint>,
    first: IntRange,
    second: IntRange,
): Boolean {
    if (second.first <= first.last) return true
    if (second.first - first.last > MAX_MERGE_GAP_POINTS) return false
    var gapMeters = 0.0
    for (i in first.last until second.first) {
        gapMeters += metersBetween(points[i], points[i + 1])
        if (gapMeters > MAX_MERGE_GAP_METERS) return false
    }
    return true
}

/** Splits [start]..[end] into overlapping sub-ranges within [maxPoints] and [maxMeters], skipping single segments past [maxMeters]. */
internal fun splitTraceRange(
    points: List<GeoPoint>,
    start: Int,
    end: Int,
    maxPoints: Int = MAX_TRACE_POINTS,
    maxMeters: Double = MAX_TRACE_METERS,
): List<IntRange> {
    if (maxPoints < 2 || maxMeters <= 0.0 || points.size < 2) return emptyList()
    val s = start.coerceIn(0, points.lastIndex)
    val e = end.coerceIn(s, points.lastIndex)
    if (e <= s) return emptyList()
    val out = ArrayList<IntRange>()
    var chunkStart = s
    var accMeters = 0.0
    for (i in (s + 1)..e) {
        val segMeters = metersBetween(points[i - 1], points[i])
        if (!segMeters.isFinite() || segMeters > maxMeters) {
            if (chunkStart < i - 1) {
                out += chunkStart..(i - 1)
            }
            chunkStart = i
            accMeters = 0.0
            continue
        }
        val tooManyPoints = (i - chunkStart + 1) >= maxPoints
        val tooFar = i > chunkStart + 1 && (accMeters + segMeters) > maxMeters
        if (tooFar) {
            out += chunkStart..(i - 1)
            chunkStart = i - 1
            accMeters = segMeters
        } else if (tooManyPoints) {
            out += chunkStart..i
            if (i == e) {
                chunkStart = e
                break
            }
            chunkStart = i
            accMeters = 0.0
        } else {
            accMeters += segMeters
        }
    }
    if (chunkStart < e) {
        out += chunkStart..e
    }
    return out
}

/**
 * Aggregates global-indexed `/trace_attributes` [edges] for [route]:
 * - [RouteTollGeo.routeCountries] keeps every country with at least 0.5 km traced.
 * - [RouteTollGeo.tolledCountries] keeps every country with at least 0.5 km of tolled road (or the
 *   single country with the highest tolled length when none reaches 0.5 km).
 * - [RouteTollGeo.nonVignetteTollSteps] keeps step indices where at least 0.5 km or half of the
 *   step is tolled outside [NO_STEP_TOLL_COUNTRIES].
 */
internal fun analyzeTraceTolls(
    route: Route,
    edges: List<ValhallaTraceEdge>,
): RouteTollGeo {
    if (edges.isEmpty()) return RouteTollGeo()
    val allKmByCountry = LinkedHashMap<String, Double>()
    val tolledKmByCountry = LinkedHashMap<String, Double>()
    for (edge in edges) {
        val cc = edge.countryCode
        if (cc != null) {
            allKmByCountry[cc] = (allKmByCountry[cc] ?: 0.0) + edge.lengthKm
        }
        if (edge.toll) {
            val key = cc ?: UNKNOWN_COUNTRY_KEY
            tolledKmByCountry[key] = (tolledKmByCountry[key] ?: 0.0) + edge.lengthKm
        }
    }
    val routeCountries =
        allKmByCountry
            .filterValues { it >= MIN_ALL_ROADS_COUNTRY_KM }
            .keys
            .toCollection(LinkedHashSet())
    val qualifiedTolled =
        tolledKmByCountry
            .filterValues { it >= MIN_TOLLED_COUNTRY_KM }
            .keys
            .toCollection(LinkedHashSet())
    if (qualifiedTolled.isEmpty() && tolledKmByCountry.isNotEmpty()) {
        tolledKmByCountry.maxByOrNull { it.value }?.key?.let { qualifiedTolled += it }
    }
    val nonVignetteSteps = LinkedHashSet<Int>()
    val points = route.points
    if (route.hasToll && points.size >= 2) {
        val legs = route.legs
        val legSpans = legPointRanges(route)
        val hasLegRanges = legs.isNotEmpty() && legs.size == legSpans.size
        route.steps.forEachIndexed { index, step ->
            if (!step.toll) return@forEachIndexed
            val stepBounds =
                if (hasLegRanges) {
                    val legIdx = legs.indexOfFirst { index in it.stepRange }
                    if (legIdx >= 0) {
                        val b = legSpans[legIdx]
                        val s = step.shapeIndex.coerceIn(b.first, b.last)
                        val next = if (index + 1 in legs[legIdx].stepRange) route.steps[index + 1].shapeIndex else b.last
                        s..next.coerceIn(s, b.last)
                    } else {
                        val s = step.shapeIndex.coerceIn(0, points.lastIndex)
                        val next = route.steps.getOrNull(index + 1)?.shapeIndex ?: points.lastIndex
                        s..next.coerceIn(s, points.lastIndex)
                    }
                } else {
                    val s = step.shapeIndex.coerceIn(0, points.lastIndex)
                    val next = route.steps.getOrNull(index + 1)?.shapeIndex ?: points.lastIndex
                    s..next.coerceIn(s, points.lastIndex)
                }
            if (stepBounds.last <= stepBounds.first) return@forEachIndexed
            var nonListTolledKm = 0.0
            for (edge in edges) {
                if (!edge.toll || edge.countryCode in NO_STEP_TOLL_COUNTRIES) continue
                if (edge.endShapeIndex <= stepBounds.first || edge.beginShapeIndex >= stepBounds.last) continue
                val span = edge.endShapeIndex - edge.beginShapeIndex
                val overlap = minOf(edge.endShapeIndex, stepBounds.last) - maxOf(edge.beginShapeIndex, stepBounds.first)
                val fraction = if (span > 0) overlap.toDouble() / span else 1.0
                nonListTolledKm += edge.lengthKm * fraction
            }
            val stepKm = step.meters / 1_000.0
            if (nonListTolledKm >= MIN_STEP_NON_VIGNETTE_KM || (stepKm > 0.0 && nonListTolledKm >= stepKm * 0.5)) {
                nonVignetteSteps += index
            }
        }
    }
    return RouteTollGeo(
        routeCountries = routeCountries,
        tolledCountries = qualifiedTolled,
        nonVignetteTollSteps = nonVignetteSteps,
    )
}

/**
 * Slices [route], queries `/trace_attributes` sequentially on the same [server] via [traceClient],
 * and parses/aggregates edge toll attributes off the caller's thread on [work].
 */
internal suspend fun computeTraceTolls(
    route: Route,
    server: String,
    vehicle: VehicleProfile?,
    traceClient: TollTraceRouting,
    work: CoroutineDispatcher,
): RouteTollGeo? {
    val slices = withContext(work) { buildTraceTollSlices(route, vehicle) }
    if (slices.isEmpty()) return null
    val allEdges = ArrayList<ValhallaTraceEdge>()
    for (slice in slices) {
        val json = traceClient.traceAttributes(server, slice.encodedPolyline) ?: return null
        val mapped =
            withContext(work) {
                runCatching { parseValhallaTraceAttributes(json) }.getOrNull()?.edges?.map { edge ->
                    edge.copy(
                        beginShapeIndex = slice.range.first + edge.beginShapeIndex,
                        endShapeIndex = slice.range.first + edge.endShapeIndex,
                    )
                }
            } ?: return null
        allEdges += mapped
    }
    return withContext(work) { analyzeTraceTolls(route, allEdges) }
}
