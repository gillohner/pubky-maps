package to.pubky.maps.routing

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.METERS_PER_MILE
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.tracks.canTrimGpxEnds
import kotlin.math.round

/** How the user travels: by car, by bike, on foot (Valhalla), or by public transport (MOTIS / Transitous). */
enum class TravelMode(
    val costing: String,
) {
    Car("auto"),
    Bike("bicycle"),
    Walk("pedestrian"),
    Transit("transit"),
}

/** One leg of a route (between two consecutive stops): how long it takes, how long it is, its slice of [Route.steps], its end point index in [Route.points], and whether it uses tolled roads. */
data class RouteLeg(
    val seconds: Double,
    val meters: Double,
    val stepRange: IntRange = 0 until 0,
    val endPointIndex: Int = -1,
    val hasToll: Boolean = false,
)

/** A route: its line from start to end, how long it takes and how long it is, its [steps] in order, its [legs], and whether any part uses tolled roads, motorways, or ferries. */
data class Route(
    val points: List<GeoPoint>,
    val seconds: Double,
    val meters: Double,
    val steps: List<RouteStep> = emptyList(),
    val legs: List<RouteLeg> = emptyList(),
    val hasToll: Boolean = false,
    val hasHighway: Boolean = false,
    val hasFerry: Boolean = false,
    val hasHighwayKnown: Boolean = false,
) {
    /** True when trimming 200 m from both ends still leaves a non-empty line outside the end circles. */
    val canTrimEnds: Boolean by lazy { canTrimGpxEnds(listOf(points)) }
}

/**
 * One step of a route: what to do there ([instruction], the routing server's sentence, "Turn right
 * onto Museumstrasse."), which way it goes ([turn], for its icon), how far the route then goes
 * until the next step ([meters], 0 at the end) and how long that takes ([seconds]), where on the
 * route's line it is ([at], the map shows it there when the step is tapped; [shapeIndex], the index
 * of that point in [Route.points], where guidance takes it as the next step to do until the user is
 * past it), what guidance says aloud for it ([spoken]; null when the server wrote nothing to say),
 * and whether this stretch uses a toll road ([toll]).
 */
data class RouteStep(
    val instruction: String,
    val turn: Turn,
    val meters: Double,
    val at: GeoPoint,
    val shapeIndex: Int = 0,
    val seconds: Double = 0.0,
    val spoken: SpokenStep? = null,
    val toll: Boolean = false,
)

/**
 * The routing server's sentences to say aloud for a step, written for a voice (Valhalla's verbal
 * instructions): [alert] well before it ("Turn right onto Museumstrasse."), [before] just before it,
 * with the step after when that one comes soon ("Turn right onto Museumstrasse. Then Bear right onto
 * Bahnhofquai."), [after] once the user did it ("Continue for 400 meters."). Each may be missing.
 */
data class SpokenStep(
    val alert: String?,
    val before: String?,
    val after: String?,
)

/** Which way a route step goes. */
enum class Turn {
    Depart,
    Straight,
    SlightLeft,
    Left,
    SharpLeft,
    UTurnLeft,
    SlightRight,
    Right,
    SharpRight,
    UTurnRight,

    /** Keep left at a fork, or take a ramp or an exit on the left. */
    KeepLeft,
    KeepRight,
    Merge,
    Roundabout,
    Ferry,
    Arrive,
}

/** What Valhalla's maneuver [type] (its `Maneuver.Type`) means for the step's icon. */
fun valhallaTurn(type: Int): Turn =
    when (type) {
        1, 2, 3 -> Turn.Depart

        4, 5, 6 -> Turn.Arrive

        9 -> Turn.SlightRight

        10 -> Turn.Right

        11 -> Turn.SharpRight

        12 -> Turn.UTurnRight

        13 -> Turn.UTurnLeft

        14 -> Turn.SharpLeft

        15 -> Turn.Left

        16 -> Turn.SlightLeft

        18, 20, 23 -> Turn.KeepRight

        19, 21, 24 -> Turn.KeepLeft

        25, 37, 38 -> Turn.Merge

        26, 27 -> Turn.Roundabout

        28, 29 -> Turn.Ferry

        // Continue, becomes, straight ramps, stay straight, elevators, steps, buildings, and types newer than this list.
        else -> Turn.Straight
    }

/** Why a routing server found no route, as Valhalla's error codes say. */
enum class NoRouteReason {
    /** Longer than the server routes for this mode (Valhalla 150-158, e.g. 100 km on foot on FOSSGIS). */
    TooFar,

    /** No road or path the mode can use near the start or the end (Valhalla 171-172). */
    NoRoadNear,

    /** The two ends are not connected for this mode (Valhalla 170, 442/443, and any other refusal). */
    NotConnected,

    /** Public transport server answered cleanly with no trips between these places. */
    NoTransitTrips,
}

/**
 * One location sent to Valhalla's `/route` request: a stop or endpoint (`type = "break"`, [through] = false),
 * or an intermediate shaping point (`type = "through"`, [through] = true) that keeps legs intact.
 */
data class RouteWaypoint(
    val point: GeoPoint,
    val through: Boolean = false,
)

/**
 * Valhalla's route request through [points] in order (start, any intermediate break stops, end) for
 * [mode]: the line and its turn instructions, in English as every other text of the app. When
 * [mode] is [TravelMode.Car] and [vehicle] carries size limits or road avoid options, sends
 * `costing_options.auto` with them.
 */
fun valhallaRouteBody(
    points: List<GeoPoint>,
    mode: TravelMode,
    units: DistanceUnit = DistanceUnit.Kilometres,
    vehicle: VehicleProfile = VehicleProfile.Default,
    alternates: Int = 0,
): String = valhallaRouteWaypointsBody(points.map { RouteWaypoint(it) }, mode, units, vehicle, alternates)

/**
 * Valhalla's route request through [waypoints] (`break` endpoints/stops and `through` shaping points)
 * for [mode]. Alternatives are requested only for two-point road routes without intermediate waypoints.
 */
fun valhallaRouteWaypointsBody(
    waypoints: List<RouteWaypoint>,
    mode: TravelMode,
    units: DistanceUnit = DistanceUnit.Kilometres,
    vehicle: VehicleProfile = VehicleProfile.Default,
    alternates: Int = 0,
): String {
    require(waypoints.size >= 2) { "A route needs at least two points" }
    return buildJsonObject {
        putJsonArray("locations") {
            for (waypoint in waypoints) {
                addJsonObject {
                    put("lat", waypoint.point.lat)
                    put("lon", waypoint.point.lon)
                    put("type", if (waypoint.through) "through" else "break")
                }
            }
        }
        put("costing", mode.costing)
        putVehicleCostingOptions(mode, vehicle)
        put("units", units.valhallaUnit)
        put("directions_type", "instructions")
        put("language", "en-US")
        put("shape_format", "polyline6")
        if (alternates > 0 && waypoints.size == 2 && mode != TravelMode.Transit) {
            put("alternates", alternates)
        }
    }.toString()
}

/** Valhalla's route request from [from] to [to] for [mode]. */
fun valhallaRouteBody(
    from: GeoPoint,
    to: GeoPoint,
    mode: TravelMode,
    units: DistanceUnit = DistanceUnit.Kilometres,
    vehicle: VehicleProfile = VehicleProfile.Default,
): String = valhallaRouteBody(listOf(from, to), mode, units, vehicle)

private fun JsonObjectBuilder.putVehicleCostingOptions(
    mode: TravelMode,
    vehicle: VehicleProfile,
) {
    if (mode != TravelMode.Car) return
    val sanitized = vehicle.sanitized()
    if (!sanitized.hasRoutingOptions) return
    putJsonObject("costing_options") {
        putJsonObject(mode.costing) {
            sanitized.heightMeters?.let { put("height", it) }
            sanitized.widthMeters?.let { put("width", it) }
            sanitized.lengthMeters?.let { put("length", it) }
            sanitized.weightTonnes?.let { put("weight", it) }
            if (sanitized.avoidTolls) put("use_tolls", 0.0)
            if (sanitized.avoidFerries) put("use_ferry", 0.0)
            if (sanitized.avoidMotorways) put("use_highways", 0.0)
        }
    }
}

/** Valhalla's `/optimized_route` answer: the computed [route] and each location's [originalIndices]. */
data class OptimizedValhallaRoute(
    val route: Route,
    val originalIndices: List<Int>,
)

/**
 * Reads Valhalla's route answer: every leg's line, summary and steps in order (a step without a
 * sentence is left out), the trip's time and length. A step is where its maneuver begins on its
 * leg's line (`begin_shape_index`, the line's end when the index is past it).
 */
fun parseValhallaRoute(
    json: String,
    units: DistanceUnit = DistanceUnit.Kilometres,
): Route = parseValhallaOptimizedRoute(json, units).route

/**
 * Reads Valhalla's `/trace_route` answer: returns the matched [Route], or `null` when Valhalla
 * split the track into `alternates` (for example, an out-and-back track in Car or Bike mode).
 */
fun parseValhallaTraceRoute(
    json: String,
    units: DistanceUnit = DistanceUnit.Kilometres,
): Route? {
    val response = ValhallaJson.decodeFromString(ValhallaRouteResponse.serializer(), json)
    if (response.alternates.orEmpty().any { it?.trip != null }) return null
    val budget = PolylinePointBudget(MAX_ROUTE_POLYLINE_POINTS)
    return requireNotNull(parseValhallaTrip(response.trip, units, response.units, budget, requireTwoPoints = true)) {
        "A route needs two points"
    }.route
}

/**
 * Reads Valhalla's `/optimized_route` answer: the [Route] plus each waypoint's `original_index` in
 * the returned [OptimizedValhallaRoute.originalIndices].
 */
fun parseValhallaOptimizedRoute(
    json: String,
    units: DistanceUnit = DistanceUnit.Kilometres,
): OptimizedValhallaRoute = parseValhallaOptimizedRoute(json, units, MAX_ROUTE_POLYLINE_POINTS)

/**
 * Reads Valhalla's route answer alongside any usable alternative routes (`alternates`), filtering
 * out alternatives that exceed 1.5x travel time or share over 80% of the way. All decoded lines
 * share [MAX_ROUTE_POLYLINE_POINTS].
 */
fun parseValhallaRouteWithAlternatives(
    json: String,
    units: DistanceUnit = DistanceUnit.Kilometres,
): ValhallaRouteWithAlternatives = parseValhallaRouteWithAlternatives(json, units, MAX_ROUTE_POLYLINE_POINTS)

internal fun parseValhallaRouteWithAlternatives(
    json: String,
    units: DistanceUnit = DistanceUnit.Kilometres,
    maxPoints: Int = MAX_ROUTE_POLYLINE_POINTS,
): ValhallaRouteWithAlternatives {
    val response = ValhallaJson.decodeFromString(ValhallaRouteResponse.serializer(), json)
    val budget = PolylinePointBudget(maxPoints)
    val primary =
        requireNotNull(parseValhallaTrip(response.trip, units, response.units, budget, requireTwoPoints = true)) {
            "A route needs two points"
        }.route
    val rawAlternatives =
        response.alternates.orEmpty().mapNotNull { alt ->
            val altTrip = alt?.trip ?: return@mapNotNull null
            if (altTrip.legs.none { it.shape.isNotEmpty() }) return@mapNotNull null
            parseValhallaTrip(altTrip, units, alt.units ?: response.units, budget, requireTwoPoints = false)?.route
        }
    return ValhallaRouteWithAlternatives(
        route = primary,
        alternatives = filterRouteAlternatives(primary, rawAlternatives),
    )
}

internal fun parseValhallaOptimizedRoute(
    json: String,
    units: DistanceUnit = DistanceUnit.Kilometres,
    maxPoints: Int = MAX_ROUTE_POLYLINE_POINTS,
): OptimizedValhallaRoute {
    val response = ValhallaJson.decodeFromString(ValhallaRouteResponse.serializer(), json)
    val budget = PolylinePointBudget(maxPoints)
    return requireNotNull(parseValhallaTrip(response.trip, units, response.units, budget, requireTwoPoints = true)) {
        "A route needs two points"
    }
}

private fun parseValhallaTrip(
    trip: ValhallaTrip,
    units: DistanceUnit,
    responseUnits: String?,
    budget: PolylinePointBudget,
    requireTwoPoints: Boolean = true,
): OptimizedValhallaRoute? {
    val metersPerUnit =
        when (trip.units ?: responseUnits) {
            "miles" -> METERS_PER_MILE
            "kilometers" -> 1_000.0
            else -> units.valhallaMetersPerUnit
        }
    val points = ArrayList<GeoPoint>()
    val steps = ArrayList<RouteStep>()
    val legs = ArrayList<RouteLeg>()
    for (leg in trip.legs) {
        val line = decodePolyline(leg.shape, precision = 6, budget = budget)
        if (line.isEmpty()) continue
        // A leg starts where the one before it ended.
        val joined = points.isNotEmpty() && line.first() == points.last()
        val offset = if (joined) points.size - 1 else points.size
        points += if (joined) line.drop(1) else line
        val startStep = steps.size
        for (maneuver in leg.maneuvers) {
            if (maneuver.instruction.isBlank()) continue
            val index = maneuver.beginShapeIndex.coerceIn(0, line.size - 1)
            steps +=
                RouteStep(
                    instruction = maneuver.instruction.trim(),
                    turn = valhallaTurn(maneuver.type),
                    meters = maneuver.length * metersPerUnit,
                    at = line[index],
                    shapeIndex = offset + index,
                    seconds = maneuver.time,
                    spoken = maneuver.spoken(),
                    toll = maneuver.toll,
                )
        }
        val legSeconds =
            leg.summary?.time
                ?: if (trip.legs.size == 1) trip.summary.time else leg.maneuvers.sumOf { it.time }
        val legMeters =
            leg.summary?.length?.times(metersPerUnit)
                ?: if (trip.legs.size == 1) trip.summary.length * metersPerUnit else leg.maneuvers.sumOf { it.length * metersPerUnit }
        val legHasToll = (leg.summary?.hasToll == true) || leg.maneuvers.any { it.toll }
        legs +=
            RouteLeg(
                seconds = legSeconds,
                meters = legMeters,
                stepRange = startStep until steps.size,
                endPointIndex = points.lastIndex,
                hasToll = legHasToll,
            )
    }
    if (points.size < 2) {
        if (requireTwoPoints) throw IllegalArgumentException("A route needs two points")
        return null
    }
    val hasToll = trip.summary.hasToll || legs.any { it.hasToll } || steps.any { it.toll }
    val hasHighway = (trip.summary.hasHighway == true) || trip.legs.any { it.summary?.hasHighway == true }
    val hasHighwayKnown = trip.summary.hasHighway != null || trip.legs.any { it.summary?.hasHighway != null }
    val hasFerry = trip.summary.hasFerry || trip.legs.any { it.summary?.hasFerry == true } || steps.any { it.turn == Turn.Ferry }
    val route =
        Route(
            points = points,
            seconds = trip.summary.time,
            meters = trip.summary.length * metersPerUnit,
            steps = steps,
            legs = legs,
            hasToll = hasToll,
            hasHighway = hasHighway,
            hasFerry = hasFerry,
            hasHighwayKnown = hasHighwayKnown,
        ).also { it.canTrimEnds }
    val indices = trip.locations.mapNotNull { it.originalIndex }
    return OptimizedValhallaRoute(route, indices)
}

/** Valhalla's error code of a refused request, or null when [json] is not one. */
fun valhallaErrorCode(json: String): Int? =
    runCatching { ValhallaJson.decodeFromString(ValhallaError.serializer(), json).errorCode }.getOrNull()

/**
 * What Valhalla's error [code] means for the user, or null when [code] is a request or server
 * error rather than a refusal between these places (so the client hands over to the next server).
 */
fun noRouteReason(code: Int): NoRouteReason? =
    when {
        code < 150 || code in 160..164 || code in 200..299 || code in 400..424 || code >= 500 -> null
        code in 150..158 -> NoRouteReason.TooFar
        code in 171..172 -> NoRouteReason.NoRoadNear
        else -> NoRouteReason.NotConnected
    }

/**
 * Maximum total decoded polyline points accepted in one routing or public transport answer across
 * all legs and itineraries (measured real answers: 1,423 km Hamburg–Nice car route = 21,949 points;
 * 6-itinerary Tromsø–Palermo transit plan = 325,287 points; 8-itinerary Stockholm–Rome = 228,502
 * points).
 */
internal const val MAX_ROUTE_POLYLINE_POINTS = 500_000
private const val MAX_POLYLINE_VARINT_SHIFT = 60

/** Tracks cumulative decoded polyline points across all legs and itineraries of one response. */
internal class PolylinePointBudget(
    val maxPoints: Int = MAX_ROUTE_POLYLINE_POINTS,
) {
    private var remaining = maxPoints.coerceAtLeast(0)

    fun consumePoint() {
        if (remaining <= 0) {
            throw IllegalArgumentException("Route line exceeds $maxPoints points")
        }
        remaining--
    }
}

/**
 * Decodes an encoded polyline with 6 decimals (Valhalla's `polyline6`): latitude then longitude, each
 * the difference to the point before. A truncated string ends at its last whole point, and lines
 * past [MAX_ROUTE_POLYLINE_POINTS] or with invalid varints fail with [IllegalArgumentException].
 */
fun decodePolyline6(encoded: String): List<GeoPoint> = decodePolyline(encoded, precision = 6)

/** Encodes [points] as a 6-decimal Valhalla `polyline6` string. */
internal fun encodePolyline6(points: List<GeoPoint>): String {
    val out = StringBuilder(points.size * 6)
    var lastLat = 0L
    var lastLon = 0L

    fun writeSigned(value: Long) {
        var v = if (value < 0) (value shl 1).inv() else value shl 1
        while (v >= 0x20) {
            out.append(((0x20 or (v and 0x1f).toInt()) + 63).toChar())
            v = v shr 5
        }
        out.append((v.toInt() + 63).toChar())
    }
    for (point in points) {
        val lat = round(point.lat * 1_000_000.0).toLong()
        val lon = round(point.lon * 1_000_000.0).toLong()
        writeSigned(lat - lastLat)
        writeSigned(lon - lastLon)
        lastLat = lat
        lastLon = lon
    }
    return out.toString()
}

/**
 * Decodes an encoded polyline with [precision] decimals (6 for Valhalla and MOTIS 2, 5 or 7 on
 * some MOTIS deployments): latitude then longitude, each the difference to the point before.
 * A truncated string ends at its last whole point, out-of-range coordinates are clamped, and lines
 * past [MAX_ROUTE_POLYLINE_POINTS] or with invalid varints fail with [IllegalArgumentException].
 */
fun decodePolyline(
    encoded: String,
    precision: Int = 6,
): List<GeoPoint> = decodePolyline(encoded, precision = precision, budget = PolylinePointBudget())

internal fun decodePolyline(
    encoded: String,
    precision: Int = 6,
    budget: PolylinePointBudget,
): List<GeoPoint> {
    var scale = 1.0
    repeat(precision.coerceIn(1, 9)) { scale *= 10.0 }
    val points = ArrayList<GeoPoint>()
    var index = 0
    var lat = 0L
    var lon = 0L

    fun next(): Long? {
        var result = 0L
        var shift = 0
        while (index < encoded.length) {
            val b = encoded[index++].code - 63
            if (b !in 0..63) {
                throw IllegalArgumentException("Invalid polyline character")
            }
            if (shift > MAX_POLYLINE_VARINT_SHIFT || (shift == MAX_POLYLINE_VARINT_SHIFT && b > 0x0f)) {
                throw IllegalArgumentException("Polyline varint is too long")
            }
            result = result or ((b and 0x1f).toLong() shl shift)
            shift += 5
            if (b < 0x20) return if (result and 1L != 0L) (result ushr 1).inv() else result ushr 1
        }
        return null
    }
    while (index < encoded.length) {
        val dLat = next() ?: break
        val dLon = next() ?: break
        budget.consumePoint()
        lat += dLat
        lon += dLon
        val pLat = (lat / scale).coerceIn(-90.0, 90.0)
        val pLon = (lon / scale).coerceIn(-180.0, 180.0)
        points += GeoPoint(pLat, pLon)
    }
    return points
}

/**
 * Reads Valhalla's time-distance matrix answer (`sources_to_targets`): returns a 2D list of travel
 * times in seconds `[sourceIndex][targetIndex]`, with null where a cell had no route.
 */
fun parseValhallaMatrixTimes(json: String): List<List<Double?>> =
    ValhallaJson
        .decodeFromString(ValhallaMatrixResponse.serializer(), json)
        .sourcesToTargets
        .map { row -> row.map { it.time } }

/** Valhalla's `/sources_to_targets` matrix request from [sources] to [targets] for [mode]. */
fun valhallaMatrixBody(
    sources: List<GeoPoint>,
    targets: List<GeoPoint>,
    mode: TravelMode,
    vehicle: VehicleProfile = VehicleProfile.Default,
): String {
    require(sources.isNotEmpty() && targets.isNotEmpty()) { "A matrix needs sources and targets" }
    return buildJsonObject {
        putJsonArray("sources") {
            for (point in sources) {
                addJsonObject {
                    put("lat", point.lat)
                    put("lon", point.lon)
                }
            }
        }
        putJsonArray("targets") {
            for (point in targets) {
                addJsonObject {
                    put("lat", point.lat)
                    put("lon", point.lon)
                }
            }
        }
        put("costing", mode.costing)
        putVehicleCostingOptions(mode, vehicle)
        put("units", "kilometers")
    }.toString()
}

/** Maximum polyline points sent in one `/trace_attributes` request (server cap is 16,000). */
internal const val MAX_TRACE_POINTS = 15_000

/** Maximum path length in metres sent in one `/trace_attributes` request (server cap is 1,000 km). */
internal const val MAX_TRACE_METERS = 800_000.0

/** One road edge decoded from Valhalla `/trace_attributes`. */
data class ValhallaTraceEdge(
    val toll: Boolean,
    val lengthKm: Double,
    val beginShapeIndex: Int,
    val endShapeIndex: Int,
    val countryCode: String?,
    val tunnel: Boolean = false,
    val speedKmh: Double = 0.0,
)

/** Decoded edges from one Valhalla `/trace_attributes` response, with shape indices relative to its slice. */
data class ValhallaTraceAttributes(
    val edges: List<ValhallaTraceEdge>,
    val shapePointCount: Int? = null,
)

/**
 * Valhalla's `/trace_attributes` request for edge-level tunnel flags, road speeds, and (for Car)
 * toll flags and country codes. Uses `walk_or_snap` for [TravelMode.Walk] where `edge_walk` can
 * reject pedestrian shortcuts, and `edge_walk` for Car and Bike.
 */
fun valhallaTraceAttributesBody(
    encodedPolyline: String,
    mode: TravelMode = TravelMode.Car,
): String =
    buildJsonObject {
        put("encoded_polyline", encodedPolyline)
        put("costing", mode.costing)
        put("shape_match", if (mode == TravelMode.Walk) "walk_or_snap" else "edge_walk")
        put("units", "kilometers")
        putJsonObject("filters") {
            put("action", "include")
            putJsonArray("attributes") {
                if (mode == TravelMode.Car) {
                    add("edge.toll")
                    add("edge.end_node.admin_index")
                    add("node.admin_index")
                    add("admin.country_code")
                }
                add("edge.tunnel")
                add("edge.length")
                add("edge.speed")
                add("edge.begin_shape_index")
                add("edge.end_shape_index")
                if (mode == TravelMode.Walk) {
                    add("shape")
                }
            }
        }
    }.toString()

/** Reads Valhalla's `/trace_attributes` JSON response into [ValhallaTraceAttributes]. */
fun parseValhallaTraceAttributes(json: String): ValhallaTraceAttributes {
    val response = ValhallaJson.decodeFromString(ValhallaTraceResponse.serializer(), json)
    val rawEdges = requireNotNull(response.edges) { "Missing edges in trace_attributes response" }
    val kmPerUnit = if (response.units == "miles") METERS_PER_MILE / 1_000.0 else 1.0
    val edges =
        rawEdges.map { edge ->
            val country =
                edge.endNode
                    ?.adminIndex
                    ?.let { response.admins.getOrNull(it)?.countryCode }
                    ?.trim()
                    ?.uppercase()
                    ?.takeIf { it.isNotEmpty() }
            val speedKmh = (edge.speed.takeIf { it.isFinite() } ?: 0.0).coerceAtLeast(0.0) * kmPerUnit
            ValhallaTraceEdge(
                toll = edge.toll,
                lengthKm = edge.length.coerceAtLeast(0.0) * kmPerUnit,
                beginShapeIndex = edge.beginShapeIndex.coerceAtLeast(0),
                endShapeIndex = edge.endShapeIndex.coerceAtLeast(edge.beginShapeIndex.coerceAtLeast(0)),
                countryCode = country,
                tunnel = edge.tunnel,
                speedKmh = speedKmh,
            )
        }
    val shapePointCount = response.shape?.let { decodePolyline6(it).size }
    return ValhallaTraceAttributes(edges, shapePointCount)
}

/**
 * Downsamples [points] to at most [maxPoints] while always keeping the first point, the last
 * point, and every index in [stopIndices] (returning the remapped kept points and stop indices).
 */
internal fun downsampleTraceShape(
    points: List<GeoPoint>,
    stopIndices: Set<Int> = emptySet(),
    maxPoints: Int = MAX_TRACE_POINTS,
): Pair<List<GeoPoint>, Set<Int>> {
    if (points.size <= maxPoints || maxPoints < 2) {
        val validStops = stopIndices.filter { it in 1 until points.lastIndex }.toSet()
        return points to validStops
    }
    val required = linkedSetOf(0, points.lastIndex)
    for (idx in stopIndices) {
        if (idx in 1 until points.lastIndex) required += idx
    }
    val kept = linkedSetOf<Int>()
    kept.addAll(required)
    val budget = (maxPoints - required.size).coerceAtLeast(0)
    if (budget > 0) {
        val step = (points.lastIndex.toDouble()) / (budget + 1)
        for (i in 1..budget) {
            kept += (i * step).toInt().coerceIn(0, points.lastIndex)
        }
    }
    val sorted = kept.sorted()
    val remappedStops = HashSet<Int>()
    val out = ArrayList<GeoPoint>(sorted.size)
    for (origIdx in sorted) {
        val newIdx = out.size
        out += points[origIdx]
        if (origIdx in stopIndices && origIdx in 1 until points.lastIndex) {
            remappedStops += newIdx
        }
    }
    return out to remappedStops
}

/**
 * Valhalla's `/trace_route` request matching [points] onto the road/path network for [mode]. Uses
 * compact `encoded_polyline` when [stopIndices] has no intermediate stops, else builds a `shape`
 * array keeping [stopIndices] (plus first and last points) as `"break"` locations and intermediate
 * points as `"via"`. Downsamples past [MAX_TRACE_POINTS].
 */
fun valhallaTraceRouteBody(
    points: List<GeoPoint>,
    mode: TravelMode,
    units: DistanceUnit = DistanceUnit.Kilometres,
    vehicle: VehicleProfile = VehicleProfile.Default,
    shapeMatch: String = "map_snap",
    stopIndices: Set<Int> = emptySet(),
): String {
    require(points.size >= 2) { "A trace route needs at least two points" }
    require(mode != TravelMode.Transit) { "Trace route does not support Transit" }
    val (shapePoints, keptStops) = downsampleTraceShape(points, stopIndices)
    return buildJsonObject {
        if (keptStops.isEmpty()) {
            put("encoded_polyline", encodePolyline6(shapePoints))
        } else {
            putJsonArray("shape") {
                for (i in shapePoints.indices) {
                    val pt = shapePoints[i]
                    addJsonObject {
                        put("lat", pt.lat)
                        put("lon", pt.lon)
                        val isBreak = i == 0 || i == shapePoints.lastIndex || i in keptStops
                        put("type", if (isBreak) "break" else "via")
                    }
                }
            }
        }
        put("costing", mode.costing)
        putVehicleCostingOptions(mode, vehicle)
        put("shape_match", shapeMatch)
        putJsonObject("trace_options") {
            put("search_radius", TRACE_SEARCH_RADIUS_METERS)
        }
        put("units", units.valhallaUnit)
        put("directions_type", "instructions")
        put("language", "en-US")
        put("shape_format", "polyline6")
    }.toString()
}

private const val TRACE_SEARCH_RADIUS_METERS = 50

private val ValhallaJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class ValhallaTraceResponse(
    val units: String? = null,
    val shape: String? = null,
    val admins: List<ValhallaTraceAdmin> = emptyList(),
    val edges: List<ValhallaTraceEdgeDto>? = null,
)

@Serializable
private data class ValhallaTraceAdmin(
    @SerialName("country_code") val countryCode: String? = null,
)

@Serializable
private data class ValhallaTraceEdgeDto(
    val toll: Boolean = false,
    val tunnel: Boolean = false,
    val length: Double = 0.0,
    val speed: Double = 0.0,
    @SerialName("begin_shape_index") val beginShapeIndex: Int = 0,
    @SerialName("end_shape_index") val endShapeIndex: Int = 0,
    @SerialName("end_node") val endNode: ValhallaTraceNodeDto? = null,
)

@Serializable
private data class ValhallaTraceNodeDto(
    @SerialName("admin_index") val adminIndex: Int? = null,
)

@Serializable
private data class ValhallaMatrixResponse(
    @SerialName("sources_to_targets") val sourcesToTargets: List<List<ValhallaMatrixCell>> = emptyList(),
)

@Serializable
private data class ValhallaMatrixCell(
    val time: Double? = null,
)

@Serializable
private data class ValhallaRouteResponse(
    val trip: ValhallaTrip,
    val units: String? = null,
    val alternates: List<ValhallaAlternate?>? = null,
)

@Serializable
private data class ValhallaAlternate(
    val trip: ValhallaTrip? = null,
    val units: String? = null,
)

@Serializable
private data class ValhallaTrip(
    val legs: List<ValhallaLeg> = emptyList(),
    val summary: ValhallaSummary,
    val units: String? = null,
    val locations: List<ValhallaTripLocation> = emptyList(),
)

@Serializable
private data class ValhallaTripLocation(
    @SerialName("original_index") val originalIndex: Int? = null,
)

@Serializable
private data class ValhallaLeg(
    val shape: String = "",
    val maneuvers: List<ValhallaManeuver> = emptyList(),
    val summary: ValhallaSummary? = null,
)

@Serializable
private data class ValhallaManeuver(
    val type: Int = 0,
    val instruction: String = "",
    /** Kilometres or miles, as the response or request units specify. */
    val length: Double = 0.0,
    /** Seconds from this maneuver to the next. */
    val time: Double = 0.0,
    /** Where the maneuver begins: the index of its point in its leg's [ValhallaLeg.shape]. */
    @SerialName("begin_shape_index") val beginShapeIndex: Int = 0,
    @SerialName("verbal_transition_alert_instruction") val verbalAlert: String? = null,
    @SerialName("verbal_pre_transition_instruction") val verbalBefore: String? = null,
    @SerialName("verbal_post_transition_instruction") val verbalAfter: String? = null,
    val toll: Boolean = false,
) {
    fun spoken(): SpokenStep? {
        val spoken = SpokenStep(verbalAlert.sentence(), verbalBefore.sentence(), verbalAfter.sentence())
        return spoken.takeIf { it.alert != null || it.before != null || it.after != null }
    }

    private fun String?.sentence(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
}

@Serializable
private data class ValhallaSummary(
    val time: Double,
    val length: Double,
    @SerialName("has_toll") val hasToll: Boolean = false,
    @SerialName("has_highway") val hasHighway: Boolean? = null,
    @SerialName("has_ferry") val hasFerry: Boolean = false,
)

@Serializable
private data class ValhallaError(
    @SerialName("error_code") val errorCode: Int,
)
