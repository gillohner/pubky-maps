package to.pubky.maps.routing

import kotlinx.datetime.LocalDateTime
import to.pubky.maps.config.CritAirSticker
import to.pubky.maps.config.GermanSticker
import to.pubky.maps.config.SpanishDgtLabel
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.BoundaryPolygon
import to.pubky.maps.place.GeoBox
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.distanceMeters
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/** Maximum routing requests sent per blocked crossing to search for a `through` bypass around a zone. */
internal const val MAX_EMISSION_BYPASS_ATTEMPTS = 4

/** Maximum travel-time multiplier over the direct route for automatically taking an LEZ bypass. */
internal const val MAX_EMISSION_BYPASS_AUTO_RATIO = 1.5

/** True when [VehicleProfile] carries enough emission or sticker details to trigger a Blocked zone. */
internal fun VehicleProfile.canBeBlockedByEmissionZone(): Boolean =
    (
        !isElectricOrHydrogen() &&
            (
                emissionClass != null ||
                    spanishDgtLabel == SpanishDgtLabel.None ||
                    ((isDiesel() || isPetrol() || isGas()) && spanishDgtLabel != SpanishDgtLabel.Zero)
            )
    ) ||
        (
            !hasGermanStickerExemption() &&
                (
                    germanSticker == GermanSticker.Yellow ||
                        germanSticker == GermanSticker.Red ||
                        germanSticker == GermanSticker.None
                )
        ) ||
        (critAirSticker != null && critAirSticker != CritAirSticker.CritAir0)

private const val BYPASS_BOX_SCALE = 1.25
private const val MIN_HALF_ZONE_DEG = 0.005
private const val MAX_BYPASS_LAT = 85.0
private const val OVERLAP_BUCKET_METERS = 500.0
private const val ZERO_OVERLAP_TOLERANCE_METERS = 100.0
private const val PARK_AND_RIDE_AREA_HALF_LAT_DEG = 0.045
private const val PARK_AND_RIDE_OUTWARD_METERS = 400.0
private const val METERS_PER_DEG_LAT = 111_320.0

private val BYPASS_DIRECTIONS: List<Pair<Double, Double>> =
    listOf(
        0.0 to BYPASS_BOX_SCALE,
        BYPASS_BOX_SCALE to BYPASS_BOX_SCALE,
        BYPASS_BOX_SCALE to 0.0,
        BYPASS_BOX_SCALE to -BYPASS_BOX_SCALE,
        0.0 to -BYPASS_BOX_SCALE,
        -BYPASS_BOX_SCALE to -BYPASS_BOX_SCALE,
        -BYPASS_BOX_SCALE to 0.0,
        -BYPASS_BOX_SCALE to BYPASS_BOX_SCALE,
    )

/**
 * Automatic or offered detour around one or more [EmissionZoneSeverity.Blocked] low emission zones
 * on a Car route.
 *
 * When [taken] is true, the bypass route is selected and the summary invites switching back to
 * [directRouteIndex] (`"Use the direct route"`). When [taken] is false (for instance because the
 * quickest detour exceeds `1.5` times the direct route's duration or the user switched back), the
 * direct route stays selected and [bypassRouteIndex] is offered (`"Use detour"`).
 */
data class RouteEmissionBypass(
    val avoidedZoneNames: List<String>,
    val extraSeconds: Double,
    val taken: Boolean,
    val directRouteIndex: Int,
    val bypassRouteIndex: Int,
    val bypassThroughPoints: List<RouteThroughPoint> = emptyList(),
)

/** Formats the one-line summary for [bypass] without ever claiming a route is allowed. */
fun emissionBypassSummaryText(bypass: RouteEmissionBypass): String {
    val zonePhrase = avoidedZonePhrase(bypass.avoidedZoneNames)
    val prefix = if (bypass.taken) "Avoids" else "Avoid"
    val extraMinutes = if (bypass.extraSeconds.isFinite()) (bypass.extraSeconds / 60.0).roundToInt() else 0
    return if (extraMinutes >= 1) {
        "$prefix $zonePhrase, +${durationText(extraMinutes * 60.0)}"
    } else {
        "$prefix $zonePhrase"
    }
}

private fun avoidedZonePhrase(names: List<String>): String {
    val clean = names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    return when (clean.size) {
        0 -> {
            "emission zone"
        }

        1 -> {
            val single = clean.single()
            if (single.endsWith("zone", ignoreCase = true)) single else "$single zone"
        }

        2 -> {
            "${clean[0]} and ${clean[1]} zones"
        }

        else -> {
            "${clean.size} emission zones"
        }
    }
}

/** True when any [EmissionZoneSeverity.Blocked] zone contains the route's destination. */
internal fun Directions.hasBlockedDestinationZone(): Boolean =
    mode == TravelMode.Car &&
        emissionZones.any { warning ->
            warning.severity == EmissionZoneSeverity.Blocked &&
                warning.details.any { it.crossing == ZoneCrossing.EndsInZone }
        }

/** Distinct [EmissionZone]s that block the vehicle at the route's destination. */
internal fun blockedDestinationZones(directions: Directions): List<EmissionZone> =
    if (directions.mode != TravelMode.Car) {
        emptyList()
    } else {
        directions.emissionZones
            .asSequence()
            .filter { it.severity == EmissionZoneSeverity.Blocked }
            .flatMap { it.details.asSequence() }
            .filter { it.crossing == ZoneCrossing.EndsInZone }
            .map { it.zone }
            .distinctBy { it.id }
            .toList()
    }

/** Distinct [RouteEmissionZoneDetail]s from [EmissionZoneSeverity.Blocked] warnings. */
internal fun blockedZoneDetails(warnings: List<RouteEmissionZoneWarning>): List<RouteEmissionZoneDetail> =
    warnings
        .asSequence()
        .filter { it.severity == EmissionZoneSeverity.Blocked }
        .flatMap { it.details.asSequence() }
        .distinctBy { it.zone.id }
        .toList()

/** Short display names of [EmissionZoneSeverity.Blocked] zones present in [directWarnings] but not in [candidateWarnings]. */
internal fun avoidedBlockedZoneNames(
    directWarnings: List<RouteEmissionZoneWarning>,
    candidateWarnings: List<RouteEmissionZoneWarning>,
): List<String> {
    val stillBlockedIds = blockedZoneDetails(candidateWarnings).mapTo(HashSet()) { it.zone.id }
    return blockedZoneDetails(directWarnings)
        .filter { it.zone.id !in stillBlockedIds }
        .map { it.shortName }
        .distinct()
}

/** True when [point] lies inside any polygon of [zones]. */
internal fun isPointInsideZones(
    point: GeoPoint,
    zones: List<EmissionZone>,
): Boolean = zones.any { zone -> zone.polygons.any { it.contains(point.lon, point.lat) } }

/**
 * True when all blocked zones on [route] are crossings only (start, destination, and all
 * intermediate break stops lie outside every blocked zone polygon).
 */
internal fun canBypassBlockedZones(
    waypoints: List<RouteWaypoint>,
    blockedDetails: List<RouteEmissionZoneDetail>,
): Boolean {
    if (blockedDetails.isEmpty()) return false
    if (blockedDetails.any { it.crossing != ZoneCrossing.Crosses }) return false
    val blockedZones = blockedDetails.map { it.zone }
    return waypoints.none { wp -> !wp.through && isPointInsideZones(wp.point, blockedZones) }
}

/**
 * Returns up to [MAX_EMISSION_BYPASS_ATTEMPTS] candidate invisible `through` points around the first
 * blocked zone crossed along [route], ordered nearest-side-first while preferring zero straight-line
 * overlap across the blocked zone.
 */
internal fun bypassCandidateThroughPoints(
    route: Route,
    stopsCount: Int,
    blockedZones: List<EmissionZone>,
): List<RouteThroughPoint> {
    if (route.points.size < 2 || blockedZones.isEmpty()) return emptyList()
    val legAndZone = firstCrossedLegAndZone(route, stopsCount, blockedZones) ?: return emptyList()
    val (legIndex, legPts, firstZone) = legAndZone
    val targetZones = overlappingZoneCluster(firstZone, blockedZones)
    val targetPolys = targetZones.flatMap { it.polygons }
    if (targetPolys.isEmpty()) return emptyList()

    var west = Double.POSITIVE_INFINITY
    var south = Double.POSITIVE_INFINITY
    var east = Double.NEGATIVE_INFINITY
    var north = Double.NEGATIVE_INFINITY
    for (poly in targetPolys) {
        if (poly.west < west) west = poly.west.toDouble()
        if (poly.south < south) south = poly.south.toDouble()
        if (poly.east > east) east = poly.east.toDouble()
        if (poly.north > north) north = poly.north.toDouble()
    }
    if (!west.isFinite() || !south.isFinite() || !east.isFinite() || !north.isFinite()) return emptyList()

    val cLat = (south + north) * 0.5
    val cLon = (west + east) * 0.5
    val hLat = maxOf((north - south) * 0.5, MIN_HALF_ZONE_DEG)
    val hLon = maxOf((east - west) * 0.5, MIN_HALF_ZONE_DEG)

    val legStart = legPts.first()
    val legEnd = legPts.last()
    val crossingPoints = crossedVerticesInZones(legPts, targetPolys)

    data class ScoredCandidate(
        val point: GeoPoint,
        val overlapMeters: Double,
        val distanceScore: Double,
    )

    val scored = ArrayList<ScoredCandidate>(BYPASS_DIRECTIONS.size)
    for ((dx, dy) in BYPASS_DIRECTIONS) {
        val lat = (cLat + dy * hLat).coerceIn(-MAX_BYPASS_LAT, MAX_BYPASS_LAT)
        val lon = wrapLongitude(cLon + dx * hLon)
        val pt = GeoPoint(lat, lon)
        if (isPointInsideZones(pt, blockedZones)) continue
        val overlap =
            polylineOverlapMeters(legStart, pt, targetPolys) +
                polylineOverlapMeters(pt, legEnd, targetPolys)
        val crossingDist =
            if (crossingPoints.isNotEmpty()) {
                crossingPoints.minOf { metersBetween(pt, it) }
            } else {
                metersBetween(pt, GeoPoint(cLat, cLon))
            }
        val detourDist = metersBetween(legStart, pt) + metersBetween(pt, legEnd)
        scored += ScoredCandidate(pt, overlap, crossingDist + detourDist)
    }

    return scored
        .sortedWith(
            compareBy<ScoredCandidate> { it.overlapMeters > ZERO_OVERLAP_TOLERANCE_METERS }
                .thenBy { (it.overlapMeters / OVERLAP_BUCKET_METERS).toInt() }
                .thenBy { it.distanceScore },
        ).take(MAX_EMISSION_BYPASS_ATTEMPTS)
        .map { RouteThroughPoint(it.point, legIndex) }
}

private fun firstCrossedLegAndZone(
    route: Route,
    stopsCount: Int,
    blockedZones: List<EmissionZone>,
): Triple<Int, List<GeoPoint>, EmissionZone>? {
    val legs = (0..stopsCount)
    for (legIdx in legs) {
        val range = legPointRange(route, legIdx, stopsCount)
        val legPts = route.points.subList(range.first, range.last + 1)
        if (legPts.size < 2) continue
        for (i in 0 until legPts.size - 1) {
            val a = legPts[i]
            val b = legPts[i + 1]
            for (zone in blockedZones) {
                if (zone.polygons.any { it.crossesSegment(a.lon, a.lat, b.lon, b.lat) }) {
                    return Triple(legIdx, legPts, zone)
                }
            }
        }
    }
    return null
}

private fun overlappingZoneCluster(
    seed: EmissionZone,
    allBlocked: List<EmissionZone>,
): List<EmissionZone> {
    if (allBlocked.size <= 1) return listOf(seed)
    val seedBounds = zoneBounds(seed) ?: return listOf(seed)
    return allBlocked.filter { other ->
        if (other.id == seed.id) return@filter true
        val b = zoneBounds(other) ?: return@filter false
        b.east >= seedBounds.west && b.west <= seedBounds.east && b.north >= seedBounds.south && b.south <= seedBounds.north
    }
}

private fun zoneBounds(zone: EmissionZone): GeoBox? {
    if (zone.polygons.isEmpty()) return null
    var west = Double.POSITIVE_INFINITY
    var south = Double.POSITIVE_INFINITY
    var east = Double.NEGATIVE_INFINITY
    var north = Double.NEGATIVE_INFINITY
    for (p in zone.polygons) {
        if (p.west < west) west = p.west.toDouble()
        if (p.south < south) south = p.south.toDouble()
        if (p.east > east) east = p.east.toDouble()
        if (p.north > north) north = p.north.toDouble()
    }
    return if (west.isFinite()) GeoBox(west, south, east, north) else null
}

private fun crossedVerticesInZones(
    legPts: List<GeoPoint>,
    polys: List<BoundaryPolygon>,
): List<GeoPoint> {
    val result = ArrayList<GeoPoint>()
    for (i in 0 until legPts.size - 1) {
        val a = legPts[i]
        val b = legPts[i + 1]
        for (poly in polys) {
            val range = poly.segmentOverlapRange(a.lon, a.lat, b.lon, b.lat) ?: continue
            val tMid = (range.first + range.second) * 0.5
            result +=
                GeoPoint(
                    a.lat + tMid * (b.lat - a.lat),
                    wrapLongitude(a.lon + tMid * shortestLonDelta(a.lon, b.lon)),
                )
            break
        }
    }
    return result
}

private fun polylineOverlapMeters(
    a: GeoPoint,
    b: GeoPoint,
    polys: List<BoundaryPolygon>,
): Double {
    val len = distanceMeters(a, b)
    if (len <= 0.0) return 0.0
    var maxFrac = 0.0
    for (poly in polys) {
        val range = poly.segmentOverlapRange(a.lon, a.lat, b.lon, b.lat) ?: continue
        val frac = (range.second - range.first).coerceIn(0.0, 1.0)
        if (frac > maxFrac) maxFrac = frac
    }
    return len * maxFrac
}

/**
 * Picks the [SearchArea] just outside [blockedZones] along the approach of [route] (or just
 * outside the nearest outer boundary point when the route begins inside the zone too) to search
 * for Park & Ride parking.
 */
internal fun parkAndRideSearchArea(
    directions: Directions,
    route: Route?,
    blockedZones: List<EmissionZone>,
): SearchArea {
    val destination =
        if (directions.reversed) {
            directions.from?.point ?: directions.position ?: route?.points?.lastOrNull() ?: directions.place
        } else {
            directions.place
        }
    val anchor =
        findLastOutsideRoutePoint(route, blockedZones)
            ?: findNearestOutsideBoundaryPoint(destination, blockedZones)
            ?: destination
    val cosLat = cos(anchor.lat * PI / 180.0).coerceAtLeast(0.1)
    val halfLon = (PARK_AND_RIDE_AREA_HALF_LAT_DEG / cosLat).coerceAtMost(1.0)
    val box =
        GeoBox(
            west = (anchor.lon - halfLon).coerceAtLeast(-180.0),
            south = (anchor.lat - PARK_AND_RIDE_AREA_HALF_LAT_DEG).coerceAtLeast(-89.9),
            east = (anchor.lon + halfLon).coerceAtMost(180.0),
            north = (anchor.lat + PARK_AND_RIDE_AREA_HALF_LAT_DEG).coerceAtMost(89.9),
        )
    return SearchArea(
        centre = anchor,
        zoom = 13.0,
        halfDiagonalMeters = distanceMeters(anchor, GeoPoint(box.north, box.east)),
        view = box,
    )
}

private fun findLastOutsideRoutePoint(
    route: Route?,
    blockedZones: List<EmissionZone>,
): GeoPoint? {
    val pts = route?.points.orEmpty()
    if (pts.isEmpty() || blockedZones.isEmpty()) return null
    var lastOutside: GeoPoint? = null
    for (pt in pts) {
        if (!isPointInsideZones(pt, blockedZones)) {
            lastOutside = pt
        }
    }
    return lastOutside
}

private fun findNearestOutsideBoundaryPoint(
    destination: GeoPoint,
    blockedZones: List<EmissionZone>,
): GeoPoint? {
    var bestBoundary: GeoPoint? = null
    var bestDist = Double.POSITIVE_INFINITY
    for (zone in blockedZones) {
        for (poly in zone.polygons) {
            val ring = poly.outer
            for (i in 0 until ring.count) {
                val pt = GeoPoint(ring.coords[2 * i + 1].toDouble(), ring.coords[2 * i].toDouble())
                val d = metersBetween(destination, pt)
                if (d < bestDist) {
                    bestDist = d
                    bestBoundary = pt
                }
            }
        }
    }
    val edge = bestBoundary ?: return null
    val dLat = edge.lat - destination.lat
    val dLon = shortestLonDelta(destination.lon, edge.lon)
    val cosLat = cos(edge.lat * PI / 180.0).coerceAtLeast(0.1)
    val normMeters = metersBetween(destination, edge).coerceAtLeast(1.0)
    val stepLat = (dLat / normMeters) * PARK_AND_RIDE_OUTWARD_METERS
    val stepLon = (dLon / normMeters) * PARK_AND_RIDE_OUTWARD_METERS
    val nudged =
        GeoPoint(
            (edge.lat + stepLat).coerceIn(-MAX_BYPASS_LAT, MAX_BYPASS_LAT),
            wrapLongitude(edge.lon + stepLon),
        )
    if (!isPointInsideZones(nudged, blockedZones)) return nudged
    val fallbackStepLat = PARK_AND_RIDE_OUTWARD_METERS / METERS_PER_DEG_LAT
    val fallbackStepLon = PARK_AND_RIDE_OUTWARD_METERS / (METERS_PER_DEG_LAT * cosLat)
    val candidates =
        listOf(
            GeoPoint((edge.lat + fallbackStepLat).coerceIn(-MAX_BYPASS_LAT, MAX_BYPASS_LAT), edge.lon),
            GeoPoint((edge.lat - fallbackStepLat).coerceIn(-MAX_BYPASS_LAT, MAX_BYPASS_LAT), edge.lon),
            GeoPoint(edge.lat, wrapLongitude(edge.lon + fallbackStepLon)),
            GeoPoint(edge.lat, wrapLongitude(edge.lon - fallbackStepLon)),
        )
    return candidates.firstOrNull { !isPointInsideZones(it, blockedZones) } ?: edge
}

/** Result of evaluating a direct route and searching for a `through`-point LEZ bypass when blocked. */
internal data class EmissionBypassSearchResult(
    val routes: List<Route>,
    val selectedIndex: Int,
    val bypass: RouteEmissionBypass?,
    val bypassPoints: List<RouteThroughPoint>,
    val selectedWarnings: List<RouteEmissionZoneWarning>,
    val alternativeOptions: List<AlternativeRouteOption>,
)

/**
 * Resolves the preferred Car route across [directRoute] + [returnedAlternatives] and, when the
 * direct route crosses a blocked zone with all endpoints/stops outside and no clear returned
 * alternative, tries up to [MAX_EMISSION_BYPASS_ATTEMPTS] `through`-point requests via
 * [queryBypassRoute].
 */
internal suspend fun resolveCarEmissionBypass(
    directRoute: Route,
    returnedAlternatives: List<Route>,
    waypoints: List<RouteWaypoint>,
    stopsCount: Int,
    vehicle: VehicleProfile,
    zones: List<EmissionZone>,
    nowAtPoint: (GeoPoint) -> LocalDateTime,
    allowAutoTake: Boolean,
    allowThroughSearch: Boolean,
    queryBypassRoute: suspend (List<RouteWaypoint>) -> Route?,
): EmissionBypassSearchResult {
    val initialRoutes = listOf(directRoute) + returnedAlternatives
    val initialWarnings = initialRoutes.map { evaluateRouteEmissionZones(it, vehicle, zones, nowAtPoint) }
    val directWarnings = initialWarnings[0]
    val preferredFromAlts = selectPreferredCarRouteIndex(initialWarnings)
    val blockedDirect = blockedZoneDetails(directWarnings)

    if (preferredFromAlts != 0) {
        val chosenIdx = if (allowAutoTake) preferredFromAlts else 0
        val chosenRoute = initialRoutes[preferredFromAlts]
        val avoidedNames = avoidedBlockedZoneNames(directWarnings, initialWarnings[preferredFromAlts])
        val bypass =
            RouteEmissionBypass(
                avoidedZoneNames = avoidedNames,
                extraSeconds = (chosenRoute.seconds - directRoute.seconds).coerceAtLeast(0.0),
                taken = allowAutoTake,
                directRouteIndex = 0,
                bypassRouteIndex = preferredFromAlts,
                bypassThroughPoints = emptyList(),
            )
        val blockedSet = initialWarnings.indices.filterTo(HashSet()) { routeHasBlockedEmissionZone(initialWarnings[it]) }
        val warningSet = initialWarnings.indices.filterTo(HashSet()) { initialWarnings[it].isNotEmpty() }
        val options = buildAlternativeOptions(TravelMode.Car, initialRoutes, chosenIdx, blockedSet, warningSet)
        return EmissionBypassSearchResult(
            routes = initialRoutes,
            selectedIndex = chosenIdx,
            bypass = bypass,
            bypassPoints = emptyList(),
            selectedWarnings = initialWarnings[chosenIdx],
            alternativeOptions = options,
        )
    }

    if (allowThroughSearch &&
        zones.isNotEmpty() &&
        routeHasBlockedEmissionZone(directWarnings) &&
        canBypassBlockedZones(waypoints, blockedDirect)
    ) {
        val blockedZones = blockedDirect.map { it.zone }
        val candidates = bypassCandidateThroughPoints(directRoute, stopsCount, blockedZones)
        var bestRoute: Route? = null
        var bestWarnings: List<RouteEmissionZoneWarning> = emptyList()
        var bestPoint: RouteThroughPoint? = null
        var bestNoCheck = false
        for (cand in candidates) {
            val candWaypoints = insertThroughPointIntoWaypoints(waypoints, stopsCount, cand)
            val candRoute = queryBypassRoute(candWaypoints) ?: continue
            val candWarnings = evaluateRouteEmissionZones(candRoute, vehicle, zones, nowAtPoint)
            if (routeHasBlockedEmissionZone(candWarnings)) continue
            val candNoCheck = !routeHasBlockedOrCheckEmissionZone(candWarnings)
            val better =
                bestRoute == null ||
                    (candNoCheck && !bestNoCheck) ||
                    (candNoCheck == bestNoCheck && candRoute.seconds < bestRoute.seconds)
            if (better) {
                bestRoute = candRoute
                bestWarnings = candWarnings
                bestPoint = cand
                bestNoCheck = candNoCheck
            }
        }
        if (bestRoute != null && bestPoint != null) {
            val snappedPoint = snapThroughPointsToRoute(bestRoute, listOf(bestPoint), stopsCount).singleOrNull() ?: bestPoint
            val withinRatio =
                !directRoute.seconds.isFinite() ||
                    directRoute.seconds <= 0.0 ||
                    bestRoute.seconds <= directRoute.seconds * MAX_EMISSION_BYPASS_AUTO_RATIO
            val taken = allowAutoTake && withinRatio
            val allRoutes = initialRoutes + bestRoute
            val allWarnings = initialWarnings + listOf(bestWarnings)
            val bypassIdx = allRoutes.lastIndex
            val chosenIdx = if (taken) bypassIdx else 0
            val avoidedNames = avoidedBlockedZoneNames(directWarnings, bestWarnings)
            val bypass =
                RouteEmissionBypass(
                    avoidedZoneNames = avoidedNames,
                    extraSeconds = (bestRoute.seconds - directRoute.seconds).coerceAtLeast(0.0),
                    taken = taken,
                    directRouteIndex = 0,
                    bypassRouteIndex = bypassIdx,
                    bypassThroughPoints = listOf(snappedPoint),
                )
            val blockedSet = allWarnings.indices.filterTo(HashSet()) { routeHasBlockedEmissionZone(allWarnings[it]) }
            val warningSet = allWarnings.indices.filterTo(HashSet()) { allWarnings[it].isNotEmpty() }
            val options = buildAlternativeOptions(TravelMode.Car, allRoutes, chosenIdx, blockedSet, warningSet)
            return EmissionBypassSearchResult(
                routes = allRoutes,
                selectedIndex = chosenIdx,
                bypass = bypass,
                bypassPoints = if (taken) listOf(snappedPoint) else emptyList(),
                selectedWarnings = allWarnings[chosenIdx],
                alternativeOptions = options,
            )
        }
    }

    val blockedSet = initialWarnings.indices.filterTo(HashSet()) { routeHasBlockedEmissionZone(initialWarnings[it]) }
    val warningSet = initialWarnings.indices.filterTo(HashSet()) { initialWarnings[it].isNotEmpty() }
    val options = buildAlternativeOptions(TravelMode.Car, initialRoutes, 0, blockedSet, warningSet)
    return EmissionBypassSearchResult(
        routes = initialRoutes,
        selectedIndex = 0,
        bypass = null,
        bypassPoints = emptyList(),
        selectedWarnings = directWarnings,
        alternativeOptions = options,
    )
}

internal fun insertThroughPointIntoWaypoints(
    waypoints: List<RouteWaypoint>,
    stopsCount: Int,
    point: RouteThroughPoint,
): List<RouteWaypoint> {
    val targetLeg = point.legIndex.coerceIn(0, stopsCount)
    var leg = 0
    val out = ArrayList<RouteWaypoint>(waypoints.size + 1)
    var inserted = false
    for (i in waypoints.indices) {
        val wp = waypoints[i]
        val isLast = i == waypoints.lastIndex
        val isBreakStop = !wp.through && i > 0 && !isLast
        if (!inserted && (isLast || (isBreakStop && leg == targetLeg))) {
            out += RouteWaypoint(point.point, through = true)
            inserted = true
        }
        out += wp
        if (isBreakStop) leg++
    }
    if (!inserted) out += RouteWaypoint(point.point, through = true)
    return out
}
