package to.pubky.maps.routing

import androidx.compose.ui.graphics.Color
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import org.maplibre.spatialk.geojson.BoundingBox
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.fitBoundingBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.ui.MapColors
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Instant

/** Whether the user searches transit trips leaving at or arriving by [TransitTimeChoice.at]. */
enum class TransitTimeMode {
    DepartAt,
    ArriveBy,
}

/** When a public transport search starts or arrives; [at] null means "Now". */
data class TransitTimeChoice(
    val mode: TransitTimeMode = TransitTimeMode.DepartAt,
    val at: Instant? = null,
)

/** What kind of transport a leg of a transit trip uses. */
enum class TransitLegMode {
    Walk,
    Rail,
    HighSpeedRail,
    RegionalRail,
    Subway,
    Tram,
    Bus,
    Ferry,
    CableCar,
    Other,
    ;

    val isTransit: Boolean get() = this != Walk

    val shortLabel: String
        get() =
            when (this) {
                Walk -> "Walk"
                Rail, HighSpeedRail, RegionalRail -> "Train"
                Subway -> "Subway"
                Tram -> "Tram"
                Bus -> "Bus"
                Ferry -> "Ferry"
                CableCar -> "Cable car"
                Other -> "Transit"
            }
}

/** One stop or endpoint along a transit leg. */
data class TransitStopPoint(
    val name: String,
    val point: GeoPoint?,
    val track: String? = null,
    val scheduledTrack: String? = null,
    val time: Instant? = null,
    val scheduledTime: Instant? = null,
    val delayMinutes: Int? = null,
    val timeZoneId: String? = null,
    val cancelled: Boolean = false,
    val stopId: String? = null,
    val arrivalTime: Instant? = null,
    val scheduledArrivalTime: Instant? = null,
) {
    /** Scheduled time when present, else expected [time]. */
    val plannedTime: Instant? get() = scheduledTime ?: time

    /** Scheduled arrival time when present, else expected [arrivalTime] or [plannedTime]. */
    val plannedArrivalTime: Instant? get() = scheduledArrivalTime ?: arrivalTime ?: plannedTime

    /** Live departure time when available, else scheduled departure or arrival time. */
    val expectedTime: Instant? get() = time ?: scheduledTime

    /** Live arrival time when available, else expected departure or scheduled arrival time. */
    val expectedArrivalTime: Instant? get() = arrivalTime ?: time ?: scheduledArrivalTime ?: scheduledTime

    /** Whole minutes late (positive) or early (negative) when real-time data gives one; null otherwise. */
    val computedDelayMinutes: Int?
        get() =
            delayMinutes
                ?: run {
                    val actual = time ?: return@run null
                    val sched = scheduledTime ?: return@run null
                    val mins = ((actual - sched).inWholeSeconds / 60.0).roundToInt()
                    mins.takeIf { it != 0 }
                }

    /** Active track or platform (live/changed first, else scheduled). */
    val shownTrack: String? get() = track?.takeIf { it.isNotBlank() } ?: scheduledTrack?.takeIf { it.isNotBlank() }

    /** True when the live platform differs from the scheduled platform. */
    val platformChanged: Boolean
        get() =
            !track.isNullOrBlank() &&
                !scheduledTrack.isNullOrBlank() &&
                !track.equals(scheduledTrack, ignoreCase = true)

    /** Opens this stop as a map place page with a transit-stop category so departures load automatically. */
    fun toPlaceRef(mode: TransitLegMode? = null): PlaceRef? {
        val pt = point ?: return null
        val category =
            when (mode) {
                TransitLegMode.Bus -> "Bus stop"

                TransitLegMode.Tram -> "Tram stop"

                TransitLegMode.Ferry -> "Ferry terminal"

                TransitLegMode.Rail,
                TransitLegMode.HighSpeedRail,
                TransitLegMode.RegionalRail,
                TransitLegMode.Subway,
                TransitLegMode.CableCar,
                TransitLegMode.Walk,
                TransitLegMode.Other,
                null,
                -> "Station"
            }
        return PlaceRef(
            uri = "geo:${formatCoordinate(pt.lat)},${formatCoordinate(pt.lon)}",
            name = name,
            point = pt,
            osm = null,
            source = PlaceSource.Map,
            category = category,
        )
    }
}

/** One leg of a transit itinerary (either walking or riding a public transport vehicle). */
data class TransitLeg(
    val mode: TransitLegMode,
    val routeShortName: String?,
    val routeLongName: String?,
    val routeColorHex: String?,
    val routeTextColorHex: String?,
    val headsign: String?,
    val agencyName: String?,
    val from: TransitStopPoint,
    val to: TransitStopPoint,
    val durationSeconds: Long,
    val distanceMeters: Double?,
    val points: List<GeoPoint>,
    val intermediateStops: List<TransitStopPoint>,
    val realTime: Boolean,
    val cancelled: Boolean,
    val tripId: String? = null,
    val tripShortName: String? = null,
    val occupancy: TransitOccupancy? = null,
    val interlineWithPreviousLeg: Boolean = false,
) {
    val isTransit: Boolean get() = mode.isTransit

    /** Label shown inside the line badge; drops 5+ digit numeric internal feed IDs. */
    val badgeLabel: String
        get() {
            val short = routeShortName?.trim()?.takeIf { it.isNotEmpty() && !isInternalTransitRouteCode(it) }
            if (short != null) return short
            val long = routeLongName?.trim()?.takeIf { it.isNotEmpty() && it.length <= 12 && !isInternalTransitRouteCode(it) }
            return long ?: mode.shortLabel
        }

    /** Optional descriptive line or train name beyond [badgeLabel], e.g. `"Lexington Avenue Express"` or `"2640"`. */
    val lineDetailName: String?
        get() {
            val long = routeLongName?.trim()?.takeIf { it.isNotEmpty() && it != badgeLabel && !isInternalTransitRouteCode(it) }
            if (long != null) return long
            val trainNum =
                tripShortName
                    ?.trim()
                    ?.takeIf {
                        it.isNotEmpty() &&
                            it != badgeLabel &&
                            !isInternalTransitRouteCode(it) &&
                            mode in setOf(TransitLegMode.Rail, TransitLegMode.HighSpeedRail, TransitLegMode.RegionalRail)
                    }
            return trainNum?.let { "${mode.shortLabel} $it" }
        }

    /** Every stop along this leg in travel order: boarding, intermediate stops, alighting. */
    fun allStops(): List<TransitStopPoint> = listOf(from) + intermediateStops + listOf(to)

    /** Bounding box around this leg's geometry or endpoints. */
    fun boundingBox(): BoundingBox? = fitBoundingBox(points.ifEmpty { allStops().mapNotNull { it.point } })
}

/** SBB / Opendata.ch train occupancy levels (`1` = low, `2` = medium, `3` = high). */
data class TransitOccupancy(
    val firstClass: Int? = null,
    val secondClass: Int? = null,
) {
    val isKnown: Boolean get() = firstClass in 1..3 || secondClass in 1..3

    val hasMediumOrHigh: Boolean get() = (firstClass ?: 0) >= 2 || (secondClass ?: 0) >= 2
}

/** One public transport trip option returned by the planner. */
data class TransitItinerary(
    val id: String,
    val startTime: Instant,
    val endTime: Instant,
    val durationSeconds: Long,
    val transfers: Int,
    val legs: List<TransitLeg>,
    val occupancy: TransitOccupancy? = null,
) {
    val transitLegs: List<TransitLeg> get() = legs.filter { it.isTransit }
    val firstTransitLeg: TransitLeg? get() = transitLegs.firstOrNull()
    val initialWalk: TransitLeg? get() = legs.firstOrNull()?.takeIf { !it.isTransit }
    val hasCancelledLeg: Boolean get() = legs.any { it.isTransit && (it.cancelled || it.from.cancelled || it.to.cancelled) }
    val hasMissedConnection: Boolean get() = itineraryTransfers(this).any { it.missedConnection }
    val hasTightConnection: Boolean get() = itineraryTransfers(this).any { it.tightConnection }
    val isDisrupted: Boolean get() = hasCancelledLeg || hasMissedConnection

    val timeZoneId: String?
        get() = legs.firstNotNullOfOrNull { it.from.timeZoneId ?: it.to.timeZoneId }

    val allPoints: List<GeoPoint>
        get() =
            buildList {
                for (leg in legs) {
                    if (leg.points.isNotEmpty()) {
                        addAll(leg.points)
                    } else {
                        leg.from.point?.let(::add)
                        leg.to.point?.let(::add)
                    }
                }
            }

    /**
     * Door-to-door start and arrival times matching [durationSeconds]: uses the transit endpoint's
     * scheduled time when a transit leg is first/last, and when an initial or trailing walk leg is
     * present subtracts only the MOTIS real-time shift (`time - scheduledTime`) whenever a positive
     * `+N` delay badge is shown, so a `+N` always stands beside a planned time without double-counting
     * or shifting Opendata-only delays or early departures.
     */
    internal fun displayEndpoints(): Pair<Instant, Instant> {
        val firstTransit = firstTransitLeg
        val lastTransit = transitLegs.lastOrNull()
        val dep =
            if (legs.firstOrNull()?.isTransit == true) {
                firstTransit?.from?.plannedTime ?: startTime
            } else {
                val from = firstTransit?.from
                val depDelay = from?.computedDelayMinutes?.takeIf { it > 0 }
                val shift =
                    if (from != null && depDelay != null && from.time != null && from.scheduledTime != null) {
                        (from.time - from.scheduledTime).takeIf { it.isPositive() } ?: Duration.ZERO
                    } else {
                        Duration.ZERO
                    }
                startTime - shift
            }
        val arr =
            if (legs.lastOrNull()?.isTransit == true) {
                lastTransit?.to?.plannedArrivalTime ?: endTime
            } else {
                val to = lastTransit?.to
                val arrDelay = to?.computedDelayMinutes?.takeIf { it > 0 }
                val actualArr = to?.arrivalTime ?: to?.time
                val schedArr = to?.scheduledArrivalTime ?: to?.scheduledTime
                val shift =
                    if (to != null && arrDelay != null && actualArr != null && schedArr != null) {
                        (actualArr - schedArr).takeIf { it.isPositive() } ?: Duration.ZERO
                    } else {
                        Duration.ZERO
                    }
                endTime - shift
            }
        return dep to arr
    }

    fun boundingBox(): BoundingBox? = fitBoundingBox(allPoints)
}

/** A page of transit itineraries from [server], with cursors for Earlier and Later. */
data class TransitPlan(
    val itineraries: List<TransitItinerary>,
    val previousCursor: String? = null,
    val nextCursor: String? = null,
    val server: String,
    val enrichedBySwiss: Boolean = false,
) {
    /** Index of the earliest loaded later, non-disrupted, non-tight itinerary departing after [fromIndex]. */
    fun nextSaferOptionIndex(fromIndex: Int): Int? {
        val current = itineraries.getOrNull(fromIndex) ?: return null
        val currentDep = current.displayEndpoints().first
        return itineraries.indices.firstOrNull { idx ->
            val candidate = itineraries[idx]
            val candidateDep = candidate.displayEndpoints().first
            idx != fromIndex &&
                !candidate.isDisrupted &&
                !candidate.hasTightConnection &&
                (candidateDep > currentDep || (candidateDep == currentDep && idx > fromIndex))
        }
    }

    /** Index of the earliest non-disrupted itinerary departing at or after [fromIndex] (preferring non-tight), else any viable one. */
    fun nextViableOptionIndex(fromIndex: Int): Int? {
        nextSaferOptionIndex(fromIndex)?.let { return it }
        val current = itineraries.getOrNull(fromIndex) ?: return null
        val saferEarlier =
            itineraries.indices.firstOrNull { idx ->
                idx != fromIndex && !itineraries[idx].isDisrupted && !itineraries[idx].hasTightConnection
            }
        if (saferEarlier != null) return saferEarlier
        val after =
            itineraries.indices.firstOrNull { idx ->
                idx != fromIndex && !itineraries[idx].isDisrupted && itineraries[idx].startTime >= current.startTime
            }
        if (after != null) return after
        return itineraries.indices.firstOrNull { idx -> idx != fromIndex && !itineraries[idx].isDisrupted }
    }
}

/** Walking speed used to judge whether a transfer walk leaves enough time (`1.2 m/s`). */
private const val TIGHT_WALK_SPEED_MPS = 1.2

/** Change/transfer details between two consecutive transit legs ([fromLeg] -> [toLeg]). */
data class TransitTransferInfo(
    val fromLegIndex: Int,
    val toLegIndex: Int,
    val walkLeg: TransitLeg?,
    val changeMinutes: Int?,
    val missedConnection: Boolean,
    val tightConnection: Boolean = false,
    val walkMinutes: Int? = null,
    val stayOnBoard: Boolean = false,
)

private fun walkNeedSeconds(walk: TransitLeg): Double {
    val distance = walk.distanceMeters
    return if (distance != null && distance >= 0.0) {
        distance / TIGHT_WALK_SPEED_MPS
    } else {
        walk.durationSeconds.coerceAtLeast(0L).toDouble()
    }
}

/**
 * Computes transfer wait times, stay-on-board interlined pairs, missed connections, and tight
 * connections (`diffSec < walkNeedSec` where `walkNeedSec` is `distanceMeters / 1.2` or
 * `durationSeconds` without a distance, `0` without a walk leg) in [itinerary].
 */
fun itineraryTransfers(itinerary: TransitItinerary): List<TransitTransferInfo> {
    val legs = itinerary.legs
    val transitIndices = legs.indices.filter { legs[it].isTransit }
    if (transitIndices.size < 2) return emptyList()
    return buildList {
        for (k in 0 until transitIndices.lastIndex) {
            val fromIdx = transitIndices[k]
            val toIdx = transitIndices[k + 1]
            val prev = legs[fromIdx]
            val next = legs[toIdx]
            val prevArr = prev.to.expectedArrivalTime
            val nextDep = next.from.expectedTime
            val diffSec = if (prevArr != null && nextDep != null) (nextDep - prevArr).inWholeSeconds else null
            val changeMinutes = diffSec?.let { (it / 60.0).roundToInt() }
            if (next.interlineWithPreviousLeg) {
                add(
                    TransitTransferInfo(
                        fromLegIndex = fromIdx,
                        toLegIndex = toIdx,
                        walkLeg = null,
                        changeMinutes = changeMinutes,
                        missedConnection = false,
                        tightConnection = false,
                        walkMinutes = null,
                        stayOnBoard = true,
                    ),
                )
                continue
            }
            val betweenWalks = legs.subList(fromIdx + 1, toIdx).filter { !it.isTransit }
            val walk = betweenWalks.firstOrNull()
            val walkNeedSec = betweenWalks.sumOf(::walkNeedSeconds)
            val walkDurationSec = betweenWalks.sumOf { it.durationSeconds.coerceAtLeast(0L) }.toDouble()
            val missedThresholdSec = if (betweenWalks.isEmpty()) 0.0 else minOf(walkDurationSec, walkNeedSec)
            val anyCancelled = prev.cancelled || prev.to.cancelled || next.cancelled || next.from.cancelled
            val missed =
                !anyCancelled &&
                    diffSec != null &&
                    (diffSec < 0L || diffSec < missedThresholdSec)
            val walkMinutes =
                walk
                    ?.takeIf { it.durationSeconds >= 60L || (it.distanceMeters ?: 0.0) >= 50.0 }
                    ?.let { (it.durationSeconds / 60.0).roundToInt().coerceAtLeast(1) }
            val tight =
                !anyCancelled &&
                    !missed &&
                    diffSec != null &&
                    betweenWalks.isNotEmpty() &&
                    diffSec < walkNeedSec
            add(
                TransitTransferInfo(
                    fromLegIndex = fromIdx,
                    toLegIndex = toIdx,
                    walkLeg = walk,
                    changeMinutes = changeMinutes,
                    missedConnection = missed,
                    tightConnection = tight,
                    walkMinutes = walkMinutes,
                ),
            )
        }
    }
}

/** Full run of one transit vehicle from its origin to its terminus (`/api/v5/trip`). */
data class TransitTripRun(
    val tripId: String,
    val itinerary: TransitItinerary,
    val server: String,
) {
    val leg: TransitLeg? get() = itinerary.transitLegs.firstOrNull() ?: itinerary.legs.firstOrNull()
}

/** Result of loading a full vehicle run by `tripId`. */
sealed interface TransitTripRunAnswer {
    data class Found(
        val run: TransitTripRun,
    ) : TransitTripRunAnswer

    data object NotFound : TransitTripRunAnswer

    data object Unreachable : TransitTripRunAnswer
}

/** What the transit routing servers answered for one trip query. */
sealed interface TransitPlanAnswer {
    data class Found(
        val plan: TransitPlan,
    ) : TransitPlanAnswer

    data object NoTrips : TransitPlanAnswer

    data object Unreachable : TransitPlanAnswer
}

/** Whether [point] lies in the Swiss/Liechtenstein box covered by transport.opendata.ch. */
fun isInSwissTransitBox(point: GeoPoint): Boolean = point.lat in 45.81..47.81 && point.lon in 5.95..10.50

/** Whether [raw] looks like an internal numeric GTFS route ID rather than a rider-facing line name. */
internal fun isInternalTransitRouteCode(raw: String): Boolean = raw.length >= 5 && raw.all { it.isDigit() }

/** Maps MOTIS 2 `mode` strings to [TransitLegMode]. */
fun parseMotisLegMode(raw: String?): TransitLegMode =
    when (raw?.trim()?.uppercase()) {
        "WALK" -> TransitLegMode.Walk
        "HIGHSPEED_RAIL" -> TransitLegMode.HighSpeedRail
        "REGIONAL_RAIL", "REGIONAL_FAST_RAIL", "LONG_DISTANCE", "NIGHT_RAIL", "SUBURBAN" -> TransitLegMode.RegionalRail
        "RAIL", "MONORAIL" -> TransitLegMode.Rail
        "SUBWAY", "METRO" -> TransitLegMode.Subway
        "TRAM", "LIGHT_RAIL" -> TransitLegMode.Tram
        "BUS", "COACH", "TROLLEYBUS" -> TransitLegMode.Bus
        "FERRY" -> TransitLegMode.Ferry
        "CABLE_CAR", "GONDOLA", "FUNICULAR", "AERIAL_LIFT", "AREAL_LIFT" -> TransitLegMode.CableCar
        else -> TransitLegMode.Other
    }

/** Parses a MOTIS 2 `/api/v5/plan` JSON payload into [TransitPlan]. */
fun parseMotisPlan(
    json: String,
    server: String,
): TransitPlan = parseMotisPlan(json, server, MAX_ROUTE_POLYLINE_POINTS)

internal fun parseMotisPlan(
    json: String,
    server: String,
    maxPoints: Int,
): TransitPlan {
    val root = TransitJson.parseToJsonElement(json).jsonObject
    val prev = root.str("previousPageCursor")
    val next = root.str("nextPageCursor")
    val rawItineraries = root["itineraries"]?.jsonArray ?: throw IllegalArgumentException("Missing itineraries")
    val budget = PolylinePointBudget(maxPoints)
    val itineraries =
        rawItineraries.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            parseMotisItinerary(obj, budget = budget)
        }
    return TransitPlan(
        itineraries = itineraries,
        previousCursor = prev,
        nextCursor = next,
        server = server,
    )
}

/** Parses a MOTIS 2 `/api/v5/trip` JSON payload into [TransitTripRun], or null when invalid/empty. */
fun parseMotisTrip(
    json: String,
    tripId: String,
    server: String,
): TransitTripRun? = parseMotisTrip(json, tripId, server, MAX_ROUTE_POLYLINE_POINTS)

internal fun parseMotisTrip(
    json: String,
    tripId: String,
    server: String,
    maxPoints: Int,
): TransitTripRun? {
    val root = TransitJson.parseToJsonElement(json).jsonObject
    // A missing or non-array "legs" field is an invalid endpoint payload; fail over via ServerFallback.
    root["legs"]?.jsonArray ?: throw IllegalArgumentException("Missing legs")
    val budget = PolylinePointBudget(maxPoints)
    val itinerary = parseMotisItinerary(root, fallbackToEndpoints = false, budget = budget) ?: return null
    return TransitTripRun(tripId = tripId, itinerary = itinerary, server = server)
}

/** Finds the inclusive index range in [runStops] matching the rider's [boardedFrom]..[alightedTo] segment. */
fun findRideRangeInTripRun(
    runStops: List<TransitStopPoint>,
    boardedFrom: TransitStopPoint,
    alightedTo: TransitStopPoint,
): IntRange? {
    if (runStops.isEmpty()) return null
    val startIdx = findMatchingStopIndex(runStops, boardedFrom, searchFrom = 0) ?: return null
    val endIdx = findMatchingStopIndex(runStops, alightedTo, searchFrom = startIdx) ?: return null
    return if (endIdx >= startIdx) startIdx..endIdx else null
}

private fun findMatchingStopIndex(
    stops: List<TransitStopPoint>,
    target: TransitStopPoint,
    searchFrom: Int,
): Int? {
    val sub = stops.subList(searchFrom.coerceIn(0, stops.size), stops.size)
    val targetTime = target.plannedTime
    if (!target.stopId.isNullOrBlank()) {
        if (targetTime != null) {
            val byIdAndTime =
                sub.indexOfFirst { stop ->
                    stop.stopId == target.stopId &&
                        (stop.plannedTime?.let { abs((it - targetTime).inWholeSeconds) <= 120L } == true)
                }
            if (byIdAndTime >= 0) return searchFrom + byIdAndTime
        }
        val byId = sub.indexOfFirst { it.stopId == target.stopId }
        if (byId >= 0) return searchFrom + byId
    }
    val normTarget = target.name.trim().lowercase()
    val byNameAndTime =
        if (targetTime != null) {
            sub.indexOfFirst { stop ->
                stop.name.trim().lowercase() == normTarget &&
                    (stop.plannedTime?.let { abs((it - targetTime).inWholeSeconds) <= 120L } == true)
            }
        } else {
            -1
        }
    if (byNameAndTime >= 0) return searchFrom + byNameAndTime
    val byName = sub.indexOfFirst { it.name.trim().lowercase() == normTarget }
    return if (byName >= 0) searchFrom + byName else null
}

private fun parseMotisItinerary(
    obj: JsonObject,
    fallbackToEndpoints: Boolean = true,
    budget: PolylinePointBudget,
): TransitItinerary? {
    val startTime = obj.str("startTime")?.let(::parseInstantOrNull) ?: return null
    val endTime = obj.str("endTime")?.let(::parseInstantOrNull) ?: return null
    val duration = (obj.long("duration") ?: (endTime - startTime).inWholeSeconds).coerceAtLeast(0L)
    val transfers = obj.int("transfers") ?: 0
    val legs =
        (obj["legs"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let { legObj -> parseMotisLeg(legObj, fallbackToEndpoints, budget) } }
            .orEmpty()
    if (legs.isEmpty()) return null
    val id = buildItineraryId(startTime, endTime, legs)
    return TransitItinerary(
        id = id,
        startTime = startTime,
        endTime = endTime,
        durationSeconds = duration,
        transfers = transfers,
        legs = legs,
    )
}

private fun parseMotisLeg(
    obj: JsonObject,
    fallbackToEndpoints: Boolean = true,
    budget: PolylinePointBudget,
): TransitLeg? {
    val mode = parseMotisLegMode(obj.str("mode"))
    val from = (obj["from"] as? JsonObject)?.let(::parseMotisPlace) ?: return null
    val to = (obj["to"] as? JsonObject)?.let(::parseMotisPlace) ?: return null
    val duration = (obj.long("duration") ?: 0L).coerceAtLeast(0L)
    val distance = obj.double("distance")
    val geomObj = obj["legGeometry"] as? JsonObject
    val geomPoints = geomObj?.str("points")?.takeIf { it.isNotEmpty() }
    val precision = geomObj?.int("precision") ?: 6
    val decoded = geomPoints?.let { decodePolyline(it, precision, budget) }.orEmpty()
    val points =
        when {
            decoded.isNotEmpty() -> decoded
            fallbackToEndpoints -> listOfNotNull(from.point, to.point)
            else -> emptyList()
        }
    val stops =
        (obj["intermediateStops"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(::parseMotisPlace) }
            .orEmpty()
    return TransitLeg(
        mode = mode,
        routeShortName = obj.str("routeShortName"),
        routeLongName = obj.str("routeLongName"),
        routeColorHex = obj.str("routeColor")?.let(::normalizeHexColor),
        routeTextColorHex = obj.str("routeTextColor")?.let(::normalizeHexColor),
        headsign = obj.str("headsign"),
        agencyName = obj.str("agencyName"),
        from = from,
        to = to,
        durationSeconds = duration,
        distanceMeters = distance,
        points = points,
        intermediateStops = stops,
        realTime = obj.bool("realTime") == true,
        cancelled = obj.bool("cancelled") == true,
        tripId = obj.str("tripId"),
        tripShortName = obj.str("tripShortName"),
        interlineWithPreviousLeg = obj.bool("interlineWithPreviousLeg") == true,
    )
}

private fun parseMotisPlace(obj: JsonObject): TransitStopPoint? {
    val name = obj.str("name") ?: return null
    val lat = obj.double("lat")
    val lon = obj.double("lon")
    val point = if (lat != null && lon != null) geoPointOrNull(lat, lon) else null
    val arrival = obj.str("arrival")?.let(::parseInstantOrNull)
    val scheduledArrival = obj.str("scheduledArrival")?.let(::parseInstantOrNull)
    val time = obj.str("departure")?.let(::parseInstantOrNull) ?: arrival
    val scheduled = obj.str("scheduledDeparture")?.let(::parseInstantOrNull) ?: scheduledArrival
    return TransitStopPoint(
        name = name,
        point = point,
        track = obj.str("track"),
        scheduledTrack = obj.str("scheduledTrack"),
        time = time,
        scheduledTime = scheduled,
        timeZoneId = obj.str("tz"),
        cancelled = obj.bool("cancelled") == true,
        stopId = obj.str("stopId"),
        arrivalTime = arrival,
        scheduledArrivalTime = scheduledArrival,
    )
}

/** Deterministic ID for deduplicating itineraries across Earlier / Later pages. */
internal fun buildItineraryId(
    startTime: Instant,
    endTime: Instant,
    legs: List<TransitLeg>,
): String =
    buildString {
        append(startTime.epochSeconds)
        append('-')
        append(endTime.epochSeconds)
        for (leg in legs) {
            if (leg.isTransit) {
                append('|')
                append(leg.badgeLabel)
                append('@')
                append(leg.from.name)
            }
        }
    }

/** One Swiss connection from Opendata.ch `/v1/connections`, used to enrich MOTIS trips with occupancy, delay and platforms. */
data class SwissConnection(
    val departureEpoch: Long,
    val arrivalEpoch: Long,
    val capacity1st: Int?,
    val capacity2nd: Int?,
    val sections: List<SwissSection>,
)

data class SwissSection(
    val line: String,
    val departureEpoch: Long,
    val delayMinutes: Int?,
    val departurePlatform: String?,
    val arrivalPlatform: String?,
    val capacity1st: Int?,
    val capacity2nd: Int?,
)

/** Parses Opendata.ch `/v1/connections` JSON for occupancy, delay and platform enrichment. */
fun parseSwissConnections(json: String): List<SwissConnection> {
    val root = TransitJson.parseToJsonElement(json).jsonObject
    val connectionsEl = root["connections"]
    if (connectionsEl == null || connectionsEl is JsonNull) return emptyList()
    val connections = connectionsEl.jsonArray
    return connections.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val fromObj = obj["from"] as? JsonObject ?: return@mapNotNull null
        val toObj = obj["to"] as? JsonObject ?: return@mapNotNull null
        val depEpoch = fromObj.long("departureTimestamp") ?: return@mapNotNull null
        val arrEpoch = toObj.long("arrivalTimestamp") ?: return@mapNotNull null
        val sections =
            (obj["sections"] as? JsonArray)
                ?.mapNotNull { sEl ->
                    val sObj = sEl as? JsonObject ?: return@mapNotNull null
                    val journey = sObj["journey"] as? JsonObject ?: return@mapNotNull null
                    val dep = sObj["departure"] as? JsonObject ?: return@mapNotNull null
                    val arr = sObj["arrival"] as? JsonObject ?: return@mapNotNull null
                    val sDepEpoch = dep.long("departureTimestamp") ?: return@mapNotNull null
                    val depPrognosis = dep["prognosis"] as? JsonObject
                    val arrPrognosis = arr["prognosis"] as? JsonObject
                    val cat = journey.str("category").orEmpty()
                    val num = journey.str("number").orEmpty()
                    SwissSection(
                        line = "$cat$num",
                        departureEpoch = sDepEpoch,
                        delayMinutes = dep.int("delay"),
                        departurePlatform = depPrognosis?.str("platform") ?: dep.str("platform"),
                        arrivalPlatform = arrPrognosis?.str("platform") ?: arr.str("platform"),
                        capacity1st = depPrognosis?.int("capacity1st"),
                        capacity2nd = depPrognosis?.int("capacity2nd"),
                    )
                }.orEmpty()
        SwissConnection(
            departureEpoch = depEpoch,
            arrivalEpoch = arrEpoch,
            capacity1st = obj.int("capacity1st"),
            capacity2nd = obj.int("capacity2nd"),
            sections = sections,
        )
    }
}

/**
 * Matches [plan]'s itineraries with Opendata.ch [connections] by departure/arrival timestamps to attach
 * 1st/2nd class occupancy and fill any missing platform or delay values.
 */
fun enrichWithSwissConnections(
    plan: TransitPlan,
    connections: List<SwissConnection>,
): TransitPlan {
    if (connections.isEmpty() || plan.itineraries.isEmpty()) return plan
    var enrichedAny = false
    val updated =
        plan.itineraries.map { itinerary ->
            val firstTransit = itinerary.firstTransitLeg
            val lastTransit = itinerary.transitLegs.lastOrNull()
            val tripDepEpoch = firstTransit?.from?.plannedTime?.epochSeconds ?: itinerary.startTime.epochSeconds
            val tripArrEpoch = lastTransit?.to?.plannedTime?.epochSeconds ?: itinerary.endTime.epochSeconds
            val endEpoch = itinerary.endTime.epochSeconds
            val match =
                connections.firstOrNull { conn ->
                    val connDep = conn.sections.firstOrNull()?.departureEpoch ?: conn.departureEpoch
                    abs(connDep - tripDepEpoch) <= 120L &&
                        (abs(conn.arrivalEpoch - endEpoch) <= 240L || abs(conn.arrivalEpoch - tripArrEpoch) <= 240L)
                }
            if (match == null) {
                itinerary
            } else {
                val cap1 = match.capacity1st ?: match.sections.mapNotNull { it.capacity1st }.maxOrNull()
                val cap2 = match.capacity2nd ?: match.sections.mapNotNull { it.capacity2nd }.maxOrNull()
                val occ = TransitOccupancy(cap1?.takeIf { it in 1..3 }, cap2?.takeIf { it in 1..3 })
                var sectionIdx = 0
                val newLegs =
                    itinerary.legs.map { leg ->
                        if (!leg.isTransit) {
                            leg
                        } else {
                            val sec = match.sections.getOrNull(sectionIdx++)
                            if (sec != null &&
                                abs(sec.departureEpoch - (leg.from.plannedTime?.epochSeconds ?: sec.departureEpoch)) <= 180L
                            ) {
                                val legOcc =
                                    TransitOccupancy(
                                        sec.capacity1st?.takeIf { it in 1..3 },
                                        sec.capacity2nd?.takeIf { it in 1..3 },
                                    ).takeIf { it.isKnown }
                                leg.copy(
                                    from =
                                        leg.from.copy(
                                            track = leg.from.track ?: sec.departurePlatform,
                                            delayMinutes = leg.from.computedDelayMinutes ?: sec.delayMinutes,
                                        ),
                                    to = leg.to.copy(track = leg.to.track ?: sec.arrivalPlatform),
                                    realTime = leg.realTime || sec.delayMinutes != null,
                                    occupancy = legOcc ?: leg.occupancy,
                                )
                            } else {
                                leg
                            }
                        }
                    }
                if (occ.isKnown) enrichedAny = true
                itinerary.copy(
                    legs = newLegs,
                    occupancy = occ.takeIf { it.isKnown } ?: itinerary.occupancy,
                )
            }
        }
    return plan.copy(itineraries = updated, enrichedBySwiss = plan.enrichedBySwiss || enrichedAny)
}

/** Merges newly paged [incoming] itineraries before ([earlier] = true) or after existing [current] ones without duplicates. */
fun mergeTransitPlans(
    current: TransitPlan,
    incoming: TransitPlan,
    earlier: Boolean,
): TransitPlan {
    val existingIds = current.itineraries.mapTo(HashSet()) { it.id }
    val fresh = incoming.itineraries.filter { it.id !in existingIds }
    val combined = if (earlier) fresh + current.itineraries else current.itineraries + fresh
    return current.copy(
        itineraries = combined,
        previousCursor = if (earlier) incoming.previousCursor else current.previousCursor,
        nextCursor = if (earlier) current.nextCursor else incoming.nextCursor,
        enrichedBySwiss = current.enrichedBySwiss || incoming.enrichedBySwiss,
    )
}

/**
 * Bounding box of [leg] from the stop at [boardStopIndex] to the terminus, walking [leg.points]
 * sequentially through earlier stops so loop lines that pass the same stop twice split at the right pass.
 * Falls back to [leg.boundingBox] when [boardStopIndex] is null or out of range.
 */
fun fromStopToEndBounds(
    leg: TransitLeg,
    stops: List<TransitStopPoint>,
    boardStopIndex: Int?,
): BoundingBox? {
    if (boardStopIndex == null || boardStopIndex !in stops.indices || boardStopIndex == 0) {
        return leg.boundingBox()
    }
    val remainingStopPoints = stops.subList(boardStopIndex, stops.size).mapNotNull { it.point }
    if (leg.points.isEmpty()) {
        return fitBoundingBox(remainingStopPoints)
    }
    val splitIdx = findPolylineSplitIndex(leg.points, stops, boardStopIndex)
    val pts = leg.points.subList(splitIdx, leg.points.size) + remainingStopPoints
    return fitBoundingBox(pts)
}

private fun findPolylineSplitIndex(
    points: List<GeoPoint>,
    stops: List<TransitStopPoint>,
    targetStopIndex: Int,
): Int {
    var cursor = 0
    for (s in 0..targetStopIndex) {
        val target = stops[s].point ?: continue
        if (cursor >= points.lastIndex) break
        var bestIdx = cursor
        var bestDist = Double.POSITIVE_INFINITY
        var enteredApproach = false
        for (i in cursor..points.lastIndex) {
            val d = approxSquaredDeg(points[i], target)
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
            if (d <= APPROACH_RADIUS_SQ_DEG) {
                enteredApproach = true
            } else if (enteredApproach && d > LEAVE_RADIUS_SQ_DEG) {
                // Left the first close approach to this stop (important when a loop line returns later).
                break
            }
        }
        if (s == targetStopIndex) {
            cursor = bestIdx
        } else if (bestDist <= APPROACH_RADIUS_SQ_DEG) {
            cursor = (bestIdx + 1).coerceAtMost(points.lastIndex)
        }
    }
    return cursor
}

private fun approxSquaredDeg(
    a: GeoPoint,
    b: GeoPoint,
): Double {
    val dLat = a.lat - b.lat
    val rawDLon = abs(a.lon - b.lon)
    val dLon = (if (rawDLon > 180.0) 360.0 - rawDLon else rawDLon) * 0.65
    return dLat * dLat + dLon * dLon
}

// ~120 m squared and ~240 m squared in rough degrees for sequential stop-to-polyline matching.
private const val APPROACH_RADIUS_SQ_DEG = 0.0011 * 0.0011
private const val LEAVE_RADIUS_SQ_DEG = 0.0022 * 0.0022

/** Normalizes a 6-digit RGB hex string (stripping optional `#`) to lowercase 6-hex, or null if invalid. */
fun normalizeHexColor(raw: String): String? {
    val hex = raw.trim().removePrefix("#").lowercase()
    return hex.takeIf { it.length == 6 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
}

/** Parses 6-hex RGB into a Compose [Color] using channel floats (no Color literal). */
fun parseRgbHexColor(hex6: String): Color? {
    val clean = normalizeHexColor(hex6) ?: return null
    val r = clean.substring(0, 2).toIntOrNull(16) ?: return null
    val g = clean.substring(2, 4).toIntOrNull(16) ?: return null
    val b = clean.substring(4, 6).toIntOrNull(16) ?: return null
    return Color(red = r / 255f, green = g / 255f, blue = b / 255f)
}

/** Fallback line colour for a transit leg when the feed provides no `routeColor`. */
fun TransitLegMode.fallbackColor(): Color =
    when (this) {
        TransitLegMode.Walk -> MapColors.TransitWalk
        TransitLegMode.Rail, TransitLegMode.HighSpeedRail, TransitLegMode.RegionalRail -> MapColors.TransitRail
        TransitLegMode.Subway -> MapColors.TransitSubway
        TransitLegMode.Tram -> MapColors.TransitTram
        TransitLegMode.Bus -> MapColors.TransitBus
        TransitLegMode.Ferry -> MapColors.TransitFerry
        TransitLegMode.CableCar, TransitLegMode.Other -> MapColors.TransitRail
    }

/** Line colour for [leg] on the map and in badges (GTFS `routeColor` when valid, else mode fallback). */
fun transitLegColor(leg: TransitLeg): Color = leg.routeColorHex?.let(::parseRgbHexColor) ?: leg.mode.fallbackColor()

/**
 * Line colour for [leg] on [dark] surfaces: lifts dark colours (such as bus purple or dark GTFS
 * route colours) toward white so they meet at least a `3.5:1` contrast against [MapColors.TransitDarkSurface].
 */
fun transitLegColor(
    leg: TransitLeg,
    dark: Boolean,
): Color {
    val base = transitLegColor(leg)
    return if (dark) lightenForDarkSurface(base, minRatio = 3.5) else base
}

/** Walking timeline colour on [dark] surfaces (`>= 3.5:1` on [MapColors.TransitDarkSurface]). */
fun transitWalkColor(dark: Boolean): Color =
    if (dark) lightenForDarkSurface(MapColors.TransitWalk, minRatio = 3.5) else MapColors.TransitWalk

/** Canonical `#rrggbb` string for any Compose [Color]. */
internal fun Color.toHexRgb(): String {
    val r =
        (red * 255f)
            .roundToInt()
            .coerceIn(0, 255)
            .toString(16)
            .padStart(2, '0')
    val g =
        (green * 255f)
            .roundToInt()
            .coerceIn(0, 255)
            .toString(16)
            .padStart(2, '0')
    val b =
        (blue * 255f)
            .roundToInt()
            .coerceIn(0, 255)
            .toString(16)
            .padStart(2, '0')
    return "#$r$g$b"
}

/** Canonical `#rrggbb` key for grouping map layers by distinct line colour. */
fun transitLegColorKey(leg: TransitLeg): String {
    leg.routeColorHex?.let(::normalizeHexColor)?.let { return "#$it" }
    return leg.mode.fallbackColor().toHexRgb()
}

/** Background and high-contrast foreground colour pair for a transit line badge. */
fun transitBadgeColors(
    leg: TransitLeg,
    dark: Boolean = false,
): Pair<Color, Color> = transitBadgeColorsFor(transitLegColor(leg), dark)

/** Background and high-contrast foreground colour pair for a transit line badge with [raw] colour. */
fun transitBadgeColorsFor(
    raw: Color,
    dark: Boolean = false,
): Pair<Color, Color> {
    val bg = if (dark) lightenForDarkSurface(raw, minRatio = 3.0) else raw
    val bgLum = relativeLuminance(bg)
    val lightLum = relativeLuminance(MapColors.TransitBadgeLightText)
    val darkLum = relativeLuminance(MapColors.TransitBadgeDarkText)
    val lightRatio = (maxOf(bgLum, lightLum) + 0.05) / (minOf(bgLum, lightLum) + 0.05)
    val darkRatio = (maxOf(bgLum, darkLum) + 0.05) / (minOf(bgLum, darkLum) + 0.05)
    val fg = if (lightRatio >= darkRatio) MapColors.TransitBadgeLightText else MapColors.TransitBadgeDarkText
    return bg to fg
}

internal fun transitContrastRatio(
    a: Color,
    b: Color,
): Double {
    val la = relativeLuminance(a)
    val lb = relativeLuminance(b)
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

internal fun lightenForDarkSurface(
    color: Color,
    minRatio: Double,
    surface: Color = MapColors.TransitDarkSurface,
): Color {
    if (transitContrastRatio(color, surface) >= minRatio) return color
    var lo = 0f
    var hi = 1f
    repeat(18) {
        val mid = (lo + hi) * 0.5f
        val candidate =
            Color(
                red = color.red + (1f - color.red) * mid,
                green = color.green + (1f - color.green) * mid,
                blue = color.blue + (1f - color.blue) * mid,
                alpha = color.alpha,
            )
        if (transitContrastRatio(candidate, surface) >= minRatio) hi = mid else lo = mid
    }
    return Color(
        red = color.red + (1f - color.red) * hi,
        green = color.green + (1f - color.green) * hi,
        blue = color.blue + (1f - color.blue) * hi,
        alpha = color.alpha,
    )
}

private fun relativeLuminance(color: Color): Double {
    fun lin(c: Float): Double = if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    return 0.2126 * lin(color.red) + 0.7152 * lin(color.green) + 0.0722 * lin(color.blue)
}

/**
 * Formats a stop or platform [track] for [mode]: `"Stop C"` for bus, tram, ferry and cable car;
 * `"Pl. 11"` for trains and subways. Leaves labels that already carry `"Stop"` or `"Pl."` as is.
 */
fun formatPlatformLabel(
    track: String,
    mode: TransitLegMode,
): String {
    val trimmed = track.trim()
    val streetStop =
        mode == TransitLegMode.Bus ||
            mode == TransitLegMode.Tram ||
            mode == TransitLegMode.Ferry ||
            mode == TransitLegMode.CableCar
    return if (streetStop) {
        if (trimmed.startsWith("Stop ", ignoreCase = true)) trimmed else "Stop\u00A0$trimmed"
    } else {
        if (trimmed.startsWith("Pl.", ignoreCase = true) || trimmed.startsWith("Platform ", ignoreCase = true)) {
            trimmed
        } else {
            "Pl.\u00A0$trimmed"
        }
    }
}

/** Spoken platform/stop description for TalkBack (`"stop C"` vs `"platform 11"`). */
fun spokenPlatformLabel(
    track: String,
    mode: TransitLegMode,
): String {
    val trimmed = track.trim()
    val streetStop =
        mode == TransitLegMode.Bus ||
            mode == TransitLegMode.Tram ||
            mode == TransitLegMode.Ferry ||
            mode == TransitLegMode.CableCar
    return if (streetStop) "stop $trimmed" else "platform $trimmed"
}

/** Time zone for [timeZoneId], falling back to the phone's default zone. */
fun resolveTransitZone(timeZoneId: String?): TimeZone =
    timeZoneId?.let { runCatching { TimeZone.of(it) }.getOrNull() } ?: TimeZone.currentSystemDefault()

/** Formats [instant] in [zone] as `"20:09"`, or `"Sat 08:18"` when on a different calendar day from [reference]. */
fun formatTransitClock(
    instant: Instant,
    zone: TimeZone,
    reference: Instant? = null,
): String {
    val dt = instant.toLocalDateTime(zone)
    val hhmm = "${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}"
    if (reference == null) return hhmm
    val refDate = reference.toLocalDateTime(zone).date
    return if (dt.date == refDate) hhmm else "${shortWeekday(dt.dayOfWeek)} $hhmm"
}

/**
 * Formats a chosen departure/arrival time (`"Today 16:51"`, `"Tomorrow 08:18"`, or `"Mon 08:18"`).
 */
fun formatTransitTimeChoiceClock(
    instant: Instant,
    zone: TimeZone,
    now: Instant,
): String {
    val dt = instant.toLocalDateTime(zone)
    val hhmm = "${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}"
    val prefix = transitDayPrefix(dt.date, now.toLocalDateTime(zone).date, includeToday = true)
    return if (prefix != null) "$prefix $hhmm" else hhmm
}

/**
 * Formats trip header times (`"14:05 → 14:50"`, `"Today 16:51 → 17:45"`, `"Tomorrow 08:18 → 09:12"`,
 * `"23:40 → Sun 00:15"`). Shares [transitCardDayLabel] and [formatTransitClock] with the trip card
 * so over-midnight and future-day trips match everywhere.
 */
fun formatTransitHeaderTimes(
    departure: Instant,
    arrival: Instant,
    zone: TimeZone,
    now: Instant,
    explicitTime: Boolean = false,
): String {
    val depPrefix = transitCardDayLabel(departure, zone, now, explicitTime)
    val depClock = formatTransitClock(departure, zone, reference = null)
    val arrText = formatTransitClock(arrival, zone, reference = departure)
    val depPart = if (depPrefix != null) "$depPrefix $depClock" else depClock
    return "$depPart → $arrText"
}

/**
 * Relative day label for a trip card when departing on another day or noticeably later than [now]
 * (`"Today"`, `"Tomorrow"`, `"Mon"`, etc.), or null when leaving soon today.
 */
fun transitCardDayLabel(
    departure: Instant,
    zone: TimeZone,
    now: Instant,
    explicitTime: Boolean = false,
): String? {
    val refDate = now.toLocalDateTime(zone).date
    val depDate = departure.toLocalDateTime(zone).date
    val minsAhead = (departure - now).inWholeMinutes
    val sayToday = depDate == refDate && (minsAhead >= 60L || (explicitTime && minsAhead >= 15L))
    return transitDayPrefix(depDate, refDate, includeToday = sayToday)
}

private fun transitDayPrefix(
    date: LocalDate,
    refDate: LocalDate,
    includeToday: Boolean,
): String? =
    when (date) {
        refDate -> if (includeToday) "Today" else null
        refDate.plus(DatePeriod(days = 1)) -> "Tomorrow"
        else -> shortWeekday(date.dayOfWeek)
    }

private fun shortWeekday(day: DayOfWeek): String =
    when (day) {
        DayOfWeek.MONDAY -> "Mon"
        DayOfWeek.TUESDAY -> "Tue"
        DayOfWeek.WEDNESDAY -> "Wed"
        DayOfWeek.THURSDAY -> "Thu"
        DayOfWeek.FRIDAY -> "Fri"
        DayOfWeek.SATURDAY -> "Sat"
        DayOfWeek.SUNDAY -> "Sun"
    }

private fun parseInstantOrNull(raw: String): Instant? = runCatching { Instant.parse(raw.trim()) }.getOrNull()

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.contentOrNull
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

private val TransitJson = Json { ignoreUnknownKeys = true }
