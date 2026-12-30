package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Default number of alternative routes asked of Valhalla when planning a 2-point road route. */
const val DEFAULT_ROUTE_ALTERNATIVES = 2

/** Drop an alternative that takes more than 1.5 times the primary route's travel time. */
internal const val MAX_ALTERNATIVE_TIME_RATIO = 1.5

/** Drop an alternative that shares more than 80% of its length with an already-kept route. */
internal const val MAX_ALTERNATIVE_SHARED_FRACTION = 0.80

/** Distance within which two road routes count as following the same corridor (handles divided carriageways). */
internal const val ALTERNATIVE_OVERLAP_TOLERANCE_METERS = 35.0

private const val GRID_CELL_LAT_DEG = 0.002
private const val MAX_CELLS_PER_SEGMENT = 25L
private const val MAX_CANDIDATE_SAMPLES = 800
private const val MIN_SAMPLE_STEP_METERS = 35.0
private const val LABEL_CANDIDATE_SAMPLES = 31
private const val LABEL_START_FRACTION = 0.15
private const val LABEL_END_FRACTION = 0.85
private const val MAX_REFERENCE_POINTS_FOR_LABEL = 120
private const val TAP_CLOSER_RATIO = 0.85
private const val TAP_PRIME_SAMPLES = 128

/** Validated primary and alternative routes parsed from one Valhalla `/route` response. */
data class ValhallaRouteWithAlternatives(
    val route: Route,
    val alternatives: List<Route>,
)

/** Whether an unselected car alternative differs in low-emission-zone blocking from the chosen route. */
enum class AlternativeEmissionNote {
    /** This unselected alternative crosses a zone that blocks the user's vehicle, while the chosen route does not. */
    BlockedZone,

    /** This unselected alternative avoids blocked emission zones while the currently selected route enters one. */
    AvoidsBlockedZone,
}

/** One unselected alternative route with its map label placement and short label text. */
data class AlternativeRouteOption(
    val routeIndex: Int,
    val route: Route,
    val labelPoint: GeoPoint,
    val timeText: String,
    val noMotorway: Boolean,
    val emissionNote: AlternativeEmissionNote? = null,
)

/**
 * Drops alternatives from [candidates] that exceed [MAX_ALTERNATIVE_TIME_RATIO] times [primary]'s
 * duration or share more than [MAX_ALTERNATIVE_SHARED_FRACTION] of their length with [primary] or
 * an earlier kept alternative.
 */
fun filterRouteAlternatives(
    primary: Route,
    candidates: List<Route>,
): List<Route> {
    if (candidates.isEmpty() || primary.points.size < 2) return emptyList()
    val kept = ArrayList<Route>(1 + candidates.size)
    kept += primary
    val accepted = ArrayList<Route>(candidates.size)
    for (candidate in candidates) {
        if (!candidate.seconds.isFinite() || candidate.seconds <= 0.0 || candidate.points.size < 2) continue
        if (primary.seconds.isFinite() && primary.seconds > 0.0 &&
            candidate.seconds > primary.seconds * MAX_ALTERNATIVE_TIME_RATIO
        ) {
            continue
        }
        val redundant = kept.any { existing -> sharedRouteFraction(existing, candidate) > MAX_ALTERNATIVE_SHARED_FRACTION }
        if (redundant) continue
        kept += candidate
        accepted += candidate
    }
    return accepted
}

/**
 * Fraction of [candidate]'s path length (`0.0..1.0`) that stays within [toleranceMeters] of
 * [kept]'s polyline. Uses a spatial grid over [kept]'s segments so long routes check in linear time.
 */
internal fun sharedRouteFraction(
    kept: Route,
    candidate: Route,
    toleranceMeters: Double = ALTERNATIVE_OVERLAP_TOLERANCE_METERS,
): Double {
    val keptPoints = kept.points
    val candPoints = candidate.points
    if (keptPoints.size < 2 || candPoints.size < 2) return 0.0

    val midLat = ((keptPoints.first().lat + keptPoints.last().lat) * 0.5).coerceIn(-85.0, 85.0)
    val rawLonCellDeg = (GRID_CELL_LAT_DEG / cos(midLat * PI / 180.0).coerceAtLeast(0.1)).coerceAtMost(1.0)
    val lonCellsPerWrap = ceil(360.0 / rawLonCellDeg).toInt().coerceAtLeast(1)
    val lonCellDeg = 360.0 / lonCellsPerWrap
    val grid = HashMap<Long, MutableList<Int>>()
    val longSegments = ArrayList<Int>()

    fun lonCell(lon: Double): Int {
        val shifted = wrapLongitude(lon) + 180.0
        val idx = floor(shifted / lonCellDeg).toInt()
        return ((idx % lonCellsPerWrap) + lonCellsPerWrap) % lonCellsPerWrap
    }

    for (j in 0 until keptPoints.size - 1) {
        val a = keptPoints[j]
        val b = keptPoints[j + 1]
        if (a == b) continue
        if (abs(b.lon - a.lon) > 180.0) {
            longSegments += j
            continue
        }
        val minLc = floor(minOf(a.lat, b.lat) / GRID_CELL_LAT_DEG).toInt()
        val maxLc = floor(maxOf(a.lat, b.lat) / GRID_CELL_LAT_DEG).toInt()
        val minLg = floor((wrapLongitude(minOf(a.lon, b.lon)) + 180.0) / lonCellDeg).toInt()
        val maxLg = floor((wrapLongitude(maxOf(a.lon, b.lon)) + 180.0) / lonCellDeg).toInt()
        val count = (maxLc - minLc + 1L) * (maxLg - minLg + 1L)
        if (count in 1L..MAX_CELLS_PER_SEGMENT) {
            for (lc in minLc..maxLc) {
                for (lg in minLg..maxLg) {
                    val wrappedLg = ((lg % lonCellsPerWrap) + lonCellsPerWrap) % lonCellsPerWrap
                    grid.getOrPut(packCell(lc, wrappedLg)) { ArrayList(2) }.add(j)
                }
            }
        } else {
            longSegments += j
        }
    }

    val candidateAlong = cumulativeMeters(candPoints)
    val candidateTotal = candidateAlong.last()
    if (!candidateTotal.isFinite() || candidateTotal <= 0.0) return 0.0
    val sampleStep = maxOf(MIN_SAMPLE_STEP_METERS, candidateTotal / MAX_CANDIDATE_SAMPLES)

    var totalWeight = 0.0
    var sharedWeight = 0.0
    for (i in 0 until candPoints.size - 1) {
        val a = candPoints[i]
        val b = candPoints[i + 1]
        val segLen = candidateAlong[i + 1] - candidateAlong[i]
        if (segLen <= 0.0) continue
        val steps = ceil(segLen / sampleStep).toInt().coerceIn(1, 200)
        val weight = segLen / steps
        val dLon = shortestLonDelta(a.lon, b.lon)
        for (step in 0 until steps) {
            val t = (step + 0.5) / steps
            val sample = GeoPoint(a.lat + t * (b.lat - a.lat), wrapLongitude(a.lon + t * dLon))
            val lc = floor(sample.lat / GRID_CELL_LAT_DEG).toInt()
            val lg = lonCell(sample.lon)
            var hit = false
            outer@ for (dLat in -1..1) {
                for (dLonCell in -1..1) {
                    val neighborLg = ((lg + dLonCell) % lonCellsPerWrap + lonCellsPerWrap) % lonCellsPerWrap
                    val bucket = grid[packCell(lc + dLat, neighborLg)] ?: continue
                    for (segIndex in bucket) {
                        if (distanceToSegmentMeters(sample, keptPoints[segIndex], keptPoints[segIndex + 1]).first <= toleranceMeters) {
                            hit = true
                            break@outer
                        }
                    }
                }
            }
            if (!hit) {
                for (segIndex in longSegments) {
                    if (distanceToSegmentMeters(sample, keptPoints[segIndex], keptPoints[segIndex + 1]).first <= toleranceMeters) {
                        hit = true
                        break
                    }
                }
            }
            totalWeight += weight
            if (hit) sharedWeight += weight
        }
    }
    return if (totalWeight > 0.0) (sharedWeight / totalWeight).coerceIn(0.0, 1.0) else 0.0
}

private fun packCell(
    latCell: Int,
    lonCell: Int,
): Long = (latCell.toLong() shl 32) or (lonCell.toLong() and 0xffffffffL)

/**
 * Builds map display options for every unselected route in [routes] relative to the currently
 * selected route at [selectedIndex].
 */
fun buildAlternativeOptions(
    mode: TravelMode,
    routes: List<Route>,
    selectedIndex: Int,
    blockedRouteIndices: Set<Int> = emptySet(),
    warningRouteIndices: Set<Int> = blockedRouteIndices,
): List<AlternativeRouteOption> {
    if (routes.size <= 1 || selectedIndex !in routes.indices) return emptyList()
    val selected = routes[selectedIndex]
    val selectedMinutes = displayedRouteMinutes(selected.seconds)
    val selectedBlocked = mode == TravelMode.Car && selectedIndex in blockedRouteIndices
    val anyMotorway =
        mode == TravelMode.Car &&
            routes.any { it.hasHighwayKnown && it.hasHighway }
    val usedLabelPoints = ArrayList<GeoPoint>(routes.size - 1)
    val options = ArrayList<AlternativeRouteOption>(routes.size - 1)
    for ((index, route) in routes.withIndex()) {
        if (index == selectedIndex || route.points.size < 2) continue
        val altMinutes = displayedRouteMinutes(route.seconds)
        val diffMinutes = altMinutes - selectedMinutes
        val noMotorway = anyMotorway && route.hasHighwayKnown && !route.hasHighway
        val altBlocked = mode == TravelMode.Car && index in blockedRouteIndices
        val altHasWarning = mode == TravelMode.Car && (altBlocked || index in warningRouteIndices)
        val emissionNote =
            when {
                mode != TravelMode.Car -> null
                !selectedBlocked && altBlocked -> AlternativeEmissionNote.BlockedZone
                selectedBlocked && !altHasWarning -> AlternativeEmissionNote.AvoidsBlockedZone
                else -> null
            }
        val timeText =
            when {
                diffMinutes > 0 -> "+${durationText(diffMinutes * 60.0)}"
                diffMinutes < 0 -> "-${durationText((-diffMinutes) * 60.0)}"
                noMotorway || emissionNote != null -> ""
                else -> "Same time"
            }
        val otherPoints =
            routes
                .filterIndexed { otherIdx, _ -> otherIdx != index }
                .map { sampleVertices(it.points, MAX_REFERENCE_POINTS_FOR_LABEL) }
        val labelPoint = alternativeLabelPoint(route.points, otherPoints, usedLabelPoints)
        usedLabelPoints += labelPoint
        options +=
            AlternativeRouteOption(
                routeIndex = index,
                route = route,
                labelPoint = labelPoint,
                timeText = timeText,
                noMotorway = noMotorway,
                emissionNote = emissionNote,
            )
    }
    return options
}

/** Multi-line pill label for [option] (for example `"+12 min"`, `"+12 min\nNo motorway"`, or `"-4 min\nEmission zone"`). */
fun alternativeRouteLabelText(option: AlternativeRouteOption): String {
    val zoneLabel = option.emissionNote?.label()
    val tags =
        listOfNotNull(
            if (option.noMotorway) "No motorway" else null,
            zoneLabel,
        ).joinToString(" · ")
    return when {
        tags.isEmpty() -> option.timeText
        option.timeText.isEmpty() -> tags
        else -> "${option.timeText}\n$tags"
    }
}

internal fun AlternativeEmissionNote.label(): String =
    when (this) {
        AlternativeEmissionNote.BlockedZone -> "Emission zone"
        AlternativeEmissionNote.AvoidsBlockedZone -> "Avoids zone"
    }

/**
 * Chooses a point in the middle 15%–85% of [points] that sits farthest from [otherRoutes] and
 * [usedLabels], placing each callout on the divergent portion of its alternative route.
 */
internal fun alternativeLabelPoint(
    points: List<GeoPoint>,
    otherRoutes: List<List<GeoPoint>>,
    usedLabels: List<GeoPoint>,
): GeoPoint {
    if (points.size < 2) return points.first()
    val along = cumulativeMeters(points)
    val total = along.last()
    if (!total.isFinite() || total <= 0.0) return points[points.size / 2]

    var bestPoint = pointAtFraction(points, along, 0.5)
    var bestScore = Double.NEGATIVE_INFINITY
    var segmentHint = 0
    for (i in 0 until LABEL_CANDIDATE_SAMPLES) {
        val t = LABEL_START_FRACTION + (LABEL_END_FRACTION - LABEL_START_FRACTION) * i / (LABEL_CANDIDATE_SAMPLES - 1)
        val target = total * t
        while (segmentHint < points.size - 2 && along[segmentHint + 1] < target) segmentHint++
        val segLen = along[segmentHint + 1] - along[segmentHint]
        val frac = if (segLen > 0.0) ((target - along[segmentHint]) / segLen).coerceIn(0.0, 1.0) else 0.0
        val a = points[segmentHint]
        val b = points[segmentHint + 1]
        val candidate =
            GeoPoint(
                a.lat + frac * (b.lat - a.lat),
                wrapLongitude(a.lon + frac * shortestLonDelta(a.lon, b.lon)),
            )

        var minRouteDist = Double.POSITIVE_INFINITY
        for (other in otherRoutes) {
            for (j in 0 until other.size - 1) {
                val d = distanceToSegmentMeters(candidate, other[j], other[j + 1]).first
                if (d < minRouteDist) minRouteDist = d
            }
        }
        var minLabelDist = Double.POSITIVE_INFINITY
        for (used in usedLabels) {
            val d = metersBetween(candidate, used)
            if (d < minLabelDist) minLabelDist = d
        }
        val separation = minOf(minRouteDist, minLabelDist * 1.5)
        // Prefer points near the middle of the route when separation is nearly equal.
        val centerBias = (1.0 - abs(t - 0.5)) * 1e-3
        val score = separation + centerBias
        if (score > bestScore) {
            bestScore = score
            bestPoint = candidate
        }
    }
    return bestPoint
}

private fun pointAtFraction(
    points: List<GeoPoint>,
    along: DoubleArray,
    fraction: Double,
): GeoPoint {
    val target = along.last() * fraction.coerceIn(0.0, 1.0)
    var seg = 0
    while (seg < points.size - 2 && along[seg + 1] < target) seg++
    val segLen = along[seg + 1] - along[seg]
    val t = if (segLen > 0.0) ((target - along[seg]) / segLen).coerceIn(0.0, 1.0) else 0.0
    val a = points[seg]
    val b = points[seg + 1]
    return GeoPoint(
        a.lat + t * (b.lat - a.lat),
        wrapLongitude(a.lon + t * shortestLonDelta(a.lon, b.lon)),
    )
}

private fun sampleVertices(
    points: List<GeoPoint>,
    maxCount: Int,
): List<GeoPoint> {
    if (points.size <= maxCount) return points
    val result = ArrayList<GeoPoint>(maxCount)
    val last = points.lastIndex
    for (i in 0 until maxCount) {
        val index = (i.toLong() * last / (maxCount - 1)).toInt()
        result += points[index]
    }
    return result
}

/**
 * Whether a map tap at [tap] is clearly on the divergent portion of [alternativePoints] rather than
 * on the shared trunk or dual carriageway covered by [selectedPoints].
 */
internal fun isTapCloserToAlternative(
    tap: GeoPoint,
    selectedPoints: List<GeoPoint>,
    alternativePoints: List<GeoPoint>,
): Boolean {
    if (alternativePoints.size < 2) return false
    if (selectedPoints.size < 2) return true
    val distSelected = minDistanceToPolylineMeters(tap, selectedPoints)
    if (distSelected <= ALTERNATIVE_OVERLAP_TOLERANCE_METERS) return false
    val distAlt = minDistanceToPolylineMeters(tap, alternativePoints)
    return distAlt < distSelected * TAP_CLOSER_RATIO
}

/**
 * Picks the closest alternative in [candidates] that is clearly on its own divergent road rather
 * than within [ALTERNATIVE_OVERLAP_TOLERANCE_METERS] of [selectedPoints], measuring each polyline
 * at most once per tap.
 */
internal fun pickTappedAlternative(
    tap: GeoPoint,
    selectedPoints: List<GeoPoint>,
    candidates: List<AlternativeRouteOption>,
): AlternativeRouteOption? {
    if (candidates.isEmpty()) return null
    if (selectedPoints.size < 2) return candidates.firstOrNull { it.route.points.size >= 2 }
    val distSelected = minDistanceToPolylineMeters(tap, selectedPoints)
    if (distSelected <= ALTERNATIVE_OVERLAP_TOLERANCE_METERS) return null
    val threshold = distSelected * TAP_CLOSER_RATIO
    var bestOption: AlternativeRouteOption? = null
    var bestDist = Double.POSITIVE_INFINITY
    for (option in candidates) {
        if (option.route.points.size < 2) continue
        val distAlt = minDistanceToPolylineMeters(tap, option.route.points)
        if (distAlt < threshold && distAlt < bestDist) {
            bestDist = distAlt
            bestOption = option
        }
    }
    return bestOption
}

internal fun minDistanceToPolylineMeters(
    point: GeoPoint,
    polyline: List<GeoPoint>,
): Double {
    if (polyline.size < 2) return Double.POSITIVE_INFINITY
    val radians = PI / 180.0
    val metersPerDegLat = EARTH_RADIUS_METERS * radians
    val cosLat = cos(point.lat * radians).coerceAtLeast(0.05)
    val metersPerDegLon = metersPerDegLat * cosLat

    var bestDistSq = Double.POSITIVE_INFINITY
    val stride = (polyline.size / TAP_PRIME_SAMPLES).coerceAtLeast(1)
    var k = 0
    while (k < polyline.size) {
        val v = polyline[k]
        val dx = shortestLonDelta(point.lon, v.lon) * metersPerDegLon
        val dy = (v.lat - point.lat) * metersPerDegLat
        val dSq = dx * dx + dy * dy
        if (dSq < bestDistSq) bestDistSq = dSq
        k += stride
    }

    val initMeters = sqrt(bestDistSq)
    var bestLatDeg = initMeters / metersPerDegLat + 1e-6
    val initCos = cos(minOf(89.0, abs(point.lat) + bestLatDeg) * radians).coerceAtLeast(0.05)
    var bestLonDeg = initMeters / (metersPerDegLat * initCos) + 1e-6
    val checkLonBox = abs(point.lon) < 170.0

    for (i in 0 until polyline.size - 1) {
        val a = polyline[i]
        val b = polyline[i + 1]
        val maxLat = maxOf(a.lat, b.lat)
        val minLat = minOf(a.lat, b.lat)
        if (point.lat - bestLatDeg > maxLat || point.lat + bestLatDeg < minLat) continue
        if (checkLonBox && bestLonDeg < 10.0 && abs(a.lon) < 170.0 && abs(b.lon) < 170.0) {
            val maxLon = maxOf(a.lon, b.lon)
            val minLon = minOf(a.lon, b.lon)
            if (point.lon - bestLonDeg > maxLon || point.lon + bestLonDeg < minLon) continue
        }
        val dSq =
            if (abs(b.lon - a.lon) > 180.0) {
                val d = distanceToSegmentMeters(point, a, b).first
                d * d
            } else {
                val aCosLat = cos(a.lat * radians)
                val bx = shortestLonDelta(a.lon, b.lon) * radians * EARTH_RADIUS_METERS * aCosLat
                val by = (b.lat - a.lat) * metersPerDegLat
                val px = shortestLonDelta(a.lon, point.lon) * radians * EARTH_RADIUS_METERS * aCosLat
                val py = (point.lat - a.lat) * metersPerDegLat
                val len2 = bx * bx + by * by
                val t = if (len2 == 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
                val dx = px - t * bx
                val dy = py - t * by
                dx * dx + dy * dy
            }
        if (dSq < bestDistSq) {
            bestDistSq = dSq
            val bestM = sqrt(bestDistSq)
            bestLatDeg = bestM / metersPerDegLat + 1e-6
            val conservativeCos = cos(minOf(89.0, abs(point.lat) + bestLatDeg) * radians).coerceAtLeast(0.05)
            bestLonDeg = bestM / (metersPerDegLat * conservativeCos) + 1e-6
        }
    }
    return sqrt(bestDistSq)
}

internal fun wrapLongitude(lon: Double): Double = (((lon + 180.0) % 360.0) + 360.0) % 360.0 - 180.0

internal fun shortestLonDelta(
    fromLon: Double,
    toLon: Double,
): Double = (((toLon - fromLon + 180.0) % 360.0) + 360.0) % 360.0 - 180.0

private fun displayedRouteMinutes(seconds: Double): Int {
    if (!seconds.isFinite()) return 1
    return (seconds / 60.0).roundToInt().coerceAtLeast(1)
}
