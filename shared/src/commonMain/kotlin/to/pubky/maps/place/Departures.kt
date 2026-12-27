package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.OfflineModeGate
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.ResponseSizeLimit
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitMapFocus
import to.pubky.maps.routing.TransitRouting
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TransitTripRunAnswer
import to.pubky.maps.routing.normalizeHexColor
import to.pubky.maps.routing.parseMotisLegMode
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerAttempt
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.TRANSIT_TAGS
import to.pubky.maps.search.categoryOf
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.getSearchText
import to.pubky.maps.search.normalizeForMatch
import to.pubky.maps.search.placeKindOf
import to.pubky.maps.search.schemaTypeLabel
import to.pubky.maps.search.searchHttpEngine
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Broad mode of a transit stop on the map, used to prefer matching MOTIS `modes` when names do not match. */
enum class StopKind { Rail, Bus, Ferry }

private val DEFAULT_STOP_VALUES = setOf("yes")

/** Vehicle types a street-level transit stop can serve, in display order (`"Tram and bus stop"`). */
enum class StopVehicle(
    val osmKey: String,
    val label: String,
    internal val acceptedValues: Set<String> = DEFAULT_STOP_VALUES,
) {
    Tram("tram", "tram"),
    LightRail("light_rail", "light rail"),
    Bus("bus", "bus"),
    Trolleybus("trolleybus", "trolleybus"),
    Subway("subway", "subway"),
    Train("train", "train"),
    Monorail("monorail", "monorail"),
    Funicular("funicular", "funicular"),
    CableCar("aerialway", "cable car", setOf("yes", "station")),
    Ferry("ferry", "ferry"),
    ;

    /** Whether [this] and [other] share a street-level vehicle family (MOTIS merges trolleybuses into `BUS`). */
    internal fun matches(other: StopVehicle): Boolean = this == other || (this in BUS_VEHICLES && other in BUS_VEHICLES)

    private companion object {
        val BUS_VEHICLES = setOf(Bus, Trolleybus)
    }
}

/** A public transport stop whose departures a place page shows: its name on the map, its point and its broad mode. */
data class TransitStop(
    val name: String?,
    val point: GeoPoint,
    val kind: StopKind? = null,
) {
    /** Whether [other] names the same stop at the same point (regardless of [kind]). */
    internal fun samePlace(other: TransitStop): Boolean = name == other.name && point == other.point
}

/** One departure from a stop, as the timetable gives it. */
data class Departure(
    /** The line as the stop's signs name it: "S2", "IR 36", "Tram 4", "Bus 31". */
    val line: String,
    /** Where it goes ("Zürich, Klusplatz"). */
    val to: String,
    /** When it leaves by the timetable, in seconds since 1970. */
    val planned: Long,
    /** How many minutes late (or negative when early) it is expected to leave; null when unknown. */
    val delay: Int? = null,
    /** The platform or stand it leaves from (a changed one when the real-time data gives it); null when none is named. */
    val platform: String? = null,
    /** True when the timetable reports live real-time data for this departure. */
    val live: Boolean = false,
    /** Vehicle mode reported by the timetable (`TRAM`, `BUS`, `RAIL`, ...), or null when unknown. */
    val mode: TransitLegMode? = null,
    /** MOTIS trip identifier for loading the full vehicle run (`/api/v5/trip`), when known. */
    val tripId: String? = null,
    /** Normalized 6-digit hex line colour from the feed, when present. */
    val routeColorHex: String? = null,
    /** Normalized 6-digit hex text colour for the line badge, when present. */
    val routeTextColorHex: String? = null,
    /** Stops along the run from Opendata.ch `passList` when no MOTIS `tripId` is present. */
    val passList: List<TransitStopPoint> = emptyList(),
    /** Raw headsign from MOTIS when present. */
    val headsign: String? = null,
    /** Timetable stop ID of this departure row at the board stop, when given. */
    val boardStopId: String? = null,
    /** Timetable stop name of this departure row at the board stop, when given. */
    val boardStopName: String? = null,
    /** Coordinates of this departure row's boarding stop, when given. */
    val boardStopPoint: GeoPoint? = null,
) {
    /** When it is expected to leave: the timetable's time and the delay, in seconds since 1970. */
    val expected: Long get() = planned + (delay ?: 0).coerceAtLeast(0) * 60L
}

/** The departures of the stop the timetable matched to a place. */
data class StopBoard(
    /** The stop's name in the timetable ("Zürich, Bahnhofplatz/HB"). */
    val stop: String,
    val departures: List<Departure>,
    /** IANA time zone ID reported by the timetable server (e.g. "Asia/Tokyo"), or null. */
    val timeZoneId: String? = null,
    /** Timetable source credit for the server that answered, or null for the default credit. */
    val credit: AttributionLink? = null,
    /** Base URL of the server that answered this board. */
    val server: String? = null,
    /** Timetable protocol used by [server]. */
    val api: DeparturesApi? = null,
    /** Matched stop ID on [server]. */
    val stopId: String? = null,
    /** Matched stop coordinates on [server]. */
    val stopPoint: GeoPoint? = null,
)

/** Result of looking up a Swiss Transport API departure on MOTIS (`/api/v1/stoptimes`). */
sealed interface MotisTripMatch {
    data class Found(
        val tripId: String,
        val server: String,
    ) : MotisTripMatch

    data object NotFound : MotisTripMatch

    data object Unreachable : MotisTripMatch
}

/** What the timetable servers answered for one stop. */
sealed interface DeparturesAnswer {
    /** A server answered; [board] is null when it has no stop that is the place (none near, or none by its name). */
    data class Found(
        val board: StopBoard?,
    ) : DeparturesAnswer

    /** No server of the list answered. */
    data object Unreachable : DeparturesAnswer
}

/** The next departures from a public transport stop. */
fun interface Departures {
    suspend fun from(stop: TransitStop): DeparturesAnswer
}

/** Timeouts of a departure request: short enough not to stall a stop's page. */
private const val CONNECT_TIMEOUT_MS = 5_000L
private const val REQUEST_TIMEOUT_MS = 8_000L

/**
 * User-Agent sent to timetable servers (`PubkyMaps/<version> (+https://github.com/gillohner/pubky-maps)`),
 * carrying app name, version and contact URL as Transitous' API policy requires.
 */
fun departuresUserAgent(appVersion: String): String = "PubkyMaps/$appVersion (+${ServerDefaults.APP_SOURCE_URL})"

/**
 * HTTP client for departures: the platform engine, [OfflineModeGate], the response size cap, the
 * contact User-Agent, and short timeouts.
 */
fun departuresHttpClient(appVersion: String): HttpClient =
    HttpClient(searchHttpEngine()) {
        expectSuccess = false
        install(OfflineModeGate)
        install(ResponseSizeLimit) { maxBytes = ResponseLimits.SMALL_API_BYTES }
        install(UserAgent) { agent = departuresUserAgent(appVersion) }
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
        }
    }

/**
 * Public transport departures over HTTP across [servers] in order (read on every question): each
 * server speaks either [DeparturesApi.TransportApi] (covering only [inTransportApiArea]; skipped
 * outside without a network call) or [DeparturesApi.Motis] (worldwide MOTIS 2 / Transitous API).
 *
 * A failing server (no connection, timeout, error status, unreadable answer; 429 cooled until
 * Retry-After) hands over to the next. If a Transport API server answers inside its border box with
 * no stop, later MOTIS servers are still asked; a second server of the same protocol is skipped once
 * that protocol found no stop. Kept stop IDs avoid repeating the stop lookup on 60 s refreshes.
 */
class HttpDepartures private constructor(
    private val client: HttpClient,
    private val servers: () -> List<ServerEntry>,
    private val extraMotisServers: () -> List<String>,
) : Departures {
    constructor(
        client: HttpClient,
        servers: () -> List<ServerEntry>,
    ) : this(client, servers, { emptyList() })

    companion object {
        fun withExtraMotisServers(
            client: HttpClient,
            servers: () -> List<ServerEntry>,
            extraMotisServers: () -> List<String>,
        ): HttpDepartures = HttpDepartures(client, servers, extraMotisServers)

        private const val HTTP_NOT_FOUND = 404
        private const val MAX_MOTIS_PROBES = 5

        fun defaultCreditFor(
            entry: ServerEntry,
            api: DeparturesApi,
        ): AttributionLink =
            when (api) {
                DeparturesApi.TransportApi -> {
                    ServerDefaults.opendataChTimetable
                }

                DeparturesApi.Motis -> {
                    val host =
                        to.pubky.maps.config.ServerUrl
                            .hostOf(entry.url)
                    if (host == "api.transitous.org" || host?.endsWith(".transitous.org") == true) {
                        ServerDefaults.transitous
                    } else {
                        AttributionLink(entry.name.ifBlank { host ?: entry.url }, entry.url)
                    }
                }
            }
    }

    private val fallback = ServerFallback()
    private val matchedMutex = Mutex()

    /** The stop each server matched to [MatchedStations.stop], the last stop asked. */
    private var matched = MatchedStations(null, emptyMap())

    override suspend fun from(stop: TransitStop): DeparturesAnswer {
        resetIfStopChanged(stop)
        val entries = servers()
        val answeredEmpty = HashSet<DeparturesApi>()
        var skippedByArea = false
        var hadApplicableServer = false
        var hadFailure = false
        for (entry in entries) {
            val api = entry.departuresApi ?: DeparturesApi.Motis
            if (api == DeparturesApi.TransportApi && !inTransportApiArea(stop.point)) {
                skippedByArea = true
                continue
            }
            // All Opendata.ch Transport API mirrors share one Swiss dataset; custom MOTIS instances may cover distinct feeds.
            if (api == DeparturesApi.TransportApi && api in answeredEmpty) continue
            hadApplicableServer = true
            when (val attempt = fallback.attempt(entry.url) { boardOf(entry, api, stop) }) {
                is ServerAttempt.Answered -> {
                    val board = attempt.value
                    if (board != null) {
                        val credit = entry.attribution.firstOrNull() ?: defaultCreditFor(entry, api)
                        return DeparturesAnswer.Found(board.copy(credit = credit, server = entry.url, api = api))
                    }
                    answeredEmpty += api
                }

                ServerAttempt.Skipped, ServerAttempt.Failed -> {
                    hadFailure = true
                }
            }
        }
        return if (!hadFailure && (answeredEmpty.isNotEmpty() || (!hadApplicableServer && skippedByArea))) {
            DeparturesAnswer.Found(null)
        } else {
            DeparturesAnswer.Unreachable
        }
    }

    /**
     * Looks up a Swiss Transport API [departure] on configured MOTIS servers by stop, line,
     * direction and planned minute, returning [MotisTripMatch.Found] only on a single unambiguous match.
     */
    suspend fun findMotisTrip(
        stop: TransitStop,
        board: StopBoard,
        departure: Departure,
    ): MotisTripMatch {
        val motisUrls =
            (
                servers()
                    .filter { (it.departuresApi ?: DeparturesApi.Motis) == DeparturesApi.Motis }
                    .map { it.url } + extraMotisServers()
            ).distinct()
        if (motisUrls.isEmpty()) return MotisTripMatch.Unreachable
        val lookupPoint = board.stopPoint ?: stop.point
        val lookupName = stop.name ?: board.stop
        val aroundTime = Instant.fromEpochSeconds(departure.planned - 60L)
        var hadAnswer = false
        for (server in motisUrls) {
            when (
                val attempt =
                    fallback.attempt(server) {
                        matchTripOnMotisServer(server, lookupPoint, lookupName, stop.kind, departure, aroundTime)
                    }
            ) {
                is ServerAttempt.Answered -> {
                    hadAnswer = true
                    when (val outcome = attempt.value) {
                        is MotisMatchOutcome.Unique -> {
                            return MotisTripMatch.Found(outcome.tripId, server)
                        }

                        MotisMatchOutcome.Ambiguous -> {
                            return MotisTripMatch.NotFound
                        }

                        MotisMatchOutcome.None -> {}
                    }
                }

                ServerAttempt.Skipped, ServerAttempt.Failed -> {}
            }
        }
        return if (hadAnswer) MotisTripMatch.NotFound else MotisTripMatch.Unreachable
    }

    private suspend fun matchTripOnMotisServer(
        server: String,
        point: GeoPoint,
        stopName: String?,
        kind: StopKind?,
        departure: Departure,
        aroundTime: Instant,
    ): MotisMatchOutcome {
        val stops = withContext(Dispatchers.Default) { parseMotisStops(get(motisStopsUrl(server, point)), point) }
        val candidates = motisCandidates(stops, stopName, kind)
        val triedStopIds = HashSet<String>()
        for (candidate in candidates.take(MAX_MOTIS_PROBES)) {
            for (stopId in listOfNotNull(candidate.id, candidate.parentId)) {
                if (!triedStopIds.add(stopId)) continue
                val answer =
                    try {
                        motisStoptimes(server, stopId, aroundTime)
                    } catch (e: SearchHttpException) {
                        if (e.status == HTTP_NOT_FOUND) continue else throw e
                    }
                when (val outcome = matchMotisDepartureTrip(answer.departures, departure)) {
                    is MotisMatchOutcome.Unique -> return outcome
                    MotisMatchOutcome.Ambiguous -> return MotisMatchOutcome.Ambiguous
                    MotisMatchOutcome.None -> Unit
                }
            }
        }
        return MotisMatchOutcome.None
    }

    private suspend fun boardOf(
        entry: ServerEntry,
        api: DeparturesApi,
        stop: TransitStop,
    ): StopBoard? =
        when (api) {
            DeparturesApi.TransportApi -> transportApiBoard(entry.url, stop)
            DeparturesApi.Motis -> motisBoard(entry.url, stop)
        }

    /** [stop]'s departures from a Transport API [server], reusing or refreshing its matched station. */
    private suspend fun transportApiBoard(
        server: String,
        stop: TransitStop,
    ): StopBoard? {
        val key = ServerKey(DeparturesApi.TransportApi, server)
        val kept = keptStop(stop, key) as? KeptStop.Transport
        if (kept != null) {
            // A failure hands over to the next server and keeps the stop: matching again would find the same.
            val departures = stationboard(server, kept.station)
            // A station the server does not know (`"station": null`) is asked for by place again.
            if (departures.stop != null) {
                return StopBoard(
                    stop = departures.stop,
                    departures = departures.departures,
                    stopId = kept.station.id,
                    stopPoint = departures.stopPoint ?: stop.point,
                )
            }
            forget(stop, key)
        }
        val stations = withContext(Dispatchers.Default) { parseTransportStations(get(transportLocationsUrl(server, stop.point))) }
        val station = stationOf(stations, stop.name) ?: return null
        val departures = stationboard(server, station)
        // Kept only when its departures name it, so a refresh never asks three questions.
        if (departures.stop != null) keep(stop, key, KeptStop.Transport(station))
        return StopBoard(
            stop = departures.stop ?: station.name,
            departures = departures.departures,
            stopId = station.id,
            stopPoint = departures.stopPoint ?: stop.point,
        )
    }

    /** [stop]'s departures from a MOTIS 2 [server], skipping candidates without departures. */
    private suspend fun motisBoard(
        server: String,
        stop: TransitStop,
    ): StopBoard? {
        val key = ServerKey(DeparturesApi.Motis, server)
        val kept = keptStop(stop, key) as? KeptStop.Motis
        if (kept != null) {
            try {
                val answer = motisStoptimes(server, kept.stop.id)
                return StopBoard(
                    stop = answer.stop ?: kept.stop.name,
                    departures = answer.departures,
                    timeZoneId = answer.timeZoneId ?: kept.stop.timeZoneId,
                    stopId = kept.stop.id,
                    stopPoint = kept.stop.point,
                )
            } catch (e: SearchHttpException) {
                // Unknown feed/stop ID on refresh (HTTP 404): forget it and match the stop again.
                if (e.status == HTTP_NOT_FOUND) forget(stop, key) else throw e
            }
        }
        val stops = withContext(Dispatchers.Default) { parseMotisStops(get(motisStopsUrl(server, stop.point)), stop.point) }
        val candidates = motisCandidates(stops, stop.name, stop.kind)
        for (candidate in candidates.take(MAX_MOTIS_PROBES)) {
            val answer =
                try {
                    motisStoptimes(server, candidate.id)
                } catch (e: SearchHttpException) {
                    if (e.status == HTTP_NOT_FOUND) continue else throw e
                }
            if (answer.departures.isEmpty()) continue
            keep(stop, key, KeptStop.Motis(candidate))
            return StopBoard(
                stop = answer.stop ?: candidate.name,
                departures = answer.departures,
                timeZoneId = answer.timeZoneId ?: candidate.timeZoneId,
                stopId = candidate.id,
                stopPoint = candidate.point,
            )
        }
        return null
    }

    private suspend fun stationboard(
        server: String,
        station: TransportStation,
    ): StationboardAnswer = withContext(Dispatchers.Default) { parseStationboard(get(transportStationboardUrl(server, station.id))) }

    private suspend fun motisStoptimes(
        server: String,
        stopId: String,
        time: Instant? = null,
    ): MotisStoptimesAnswer = withContext(Dispatchers.Default) { parseMotisStoptimes(get(motisStoptimesUrl(server, stopId, time))) }

    private suspend fun resetIfStopChanged(stop: TransitStop) =
        matchedMutex.withLock {
            if (matched.stop?.samePlace(stop) != true) {
                matched = MatchedStations(stop, emptyMap())
            } else if (matched.stop != stop) {
                matched = matched.copy(stop = stop)
            }
        }

    private suspend fun keptStop(
        stop: TransitStop,
        key: ServerKey,
    ): KeptStop? = matchedMutex.withLock { matched.takeIf { it.stop?.samePlace(stop) == true }?.byServer?.get(key) }

    private suspend fun keep(
        stop: TransitStop,
        key: ServerKey,
        kept: KeptStop,
    ) = matchedMutex.withLock {
        matched.takeIf { it.stop?.samePlace(stop) == true }?.let { matched = it.copy(byServer = it.byServer + (key to kept)) }
    }

    private suspend fun forget(
        stop: TransitStop,
        key: ServerKey,
    ) = matchedMutex.withLock {
        matched.takeIf { it.stop?.samePlace(stop) == true }?.let { matched = it.copy(byServer = it.byServer - key) }
    }

    private data class ServerKey(
        val api: DeparturesApi,
        val server: String,
    )

    private sealed interface KeptStop {
        data class Transport(
            val station: TransportStation,
        ) : KeptStop

        data class Motis(
            val stop: MotisStop,
        ) : KeptStop
    }

    private data class MatchedStations(
        val stop: TransitStop?,
        val byServer: Map<ServerKey, KeptStop>,
    )

    private suspend fun get(url: String): String = client.getSearchText(url, ResponseLimits.SMALL_API_BYTES, accept = null)
}

/** Convenience wrapper when all servers speak Opendata.ch's Transport API. */
class HttpTransportApi(
    client: HttpClient,
    servers: () -> List<String>,
) : Departures by HttpDepartures(
        client = client,
        servers = { servers().map { url -> ServerEntry(url, url, departuresApi = DeparturesApi.TransportApi) } },
    )

/**
 * The Transport API's stops nearest [point], nearest first with their distance in metres (its
 * coordinates are named the other way round: `x` the latitude, `y` the longitude). Only the fields the
 * app reads are asked for, as the API asks of its users.
 */
fun transportLocationsUrl(
    server: String,
    point: GeoPoint,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("v1", "locations")
            parameters.append("x", "${point.lat}")
            parameters.append("y", "${point.lon}")
            parameters.append("type", "station")
            listOf("id", "name", "distance").forEach { parameters.append("fields[]", "stations/$it") }
        }.buildString()

/** The next [DEPARTURES_ASKED] departures from the stop [id], with only the fields the app reads. */
fun transportStationboardUrl(
    server: String,
    id: String,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("v1", "stationboard")
            parameters.append("id", id)
            parameters.append("limit", "$DEPARTURES_ASKED")
            listOf(
                "station/name",
                "station/coordinate",
                "stationboard/category",
                "stationboard/number",
                "stationboard/to",
                "stationboard/stop/departureTimestamp",
                "stationboard/stop/delay",
                "stationboard/stop/platform",
                "stationboard/stop/prognosis/platform",
                "stationboard/passList/station/id",
                "stationboard/passList/station/name",
                "stationboard/passList/station/coordinate",
                "stationboard/passList/arrivalTimestamp",
                "stationboard/passList/departureTimestamp",
                "stationboard/passList/delay",
                "stationboard/passList/platform",
                "stationboard/passList/prognosis/platform",
            ).forEach { parameters.append("fields[]", it) }
        }.buildString()

/** A stop of the Transport API: its id (the national DiDok number), name and distance from the point asked, in metres. */
data class TransportStation(
    val id: String,
    val name: String,
    val distance: Double?,
)

/** Reads the Transport API's `/v1/locations` answer, leaving out a stop without an id or a name. */
fun parseTransportStations(json: String): List<TransportStation> {
    val root = TransportJson.parseToJsonElement(json).jsonObject
    val stations = root["stations"]?.jsonArray ?: throw IllegalArgumentException("Not a Transport API locations answer")
    return stations.mapNotNull { element ->
        val station = element as? JsonObject ?: return@mapNotNull null
        val id = station.string("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val name = station.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        TransportStation(id, name, (station["distance"] as? JsonPrimitive)?.doubleOrNull)
    }
}

/**
 * The stop of [stations] that is the place named [name]: the nearest within [NAMED_STOP_M] whose name
 * is the place's (the timetable puts the town first, "Zürich, Central" for the map's "Central", so one
 * name ending the other counts), else the nearest within [NEAREST_STOP_M] (a stop the map names
 * otherwise, or a place with no name). Null when none is, so a place on the map is not shown another
 * stop's departures.
 */
fun stationOf(
    stations: List<TransportStation>,
    name: String?,
): TransportStation? {
    val near = stations.filter { it.distance != null }.sortedBy { it.distance }
    val wanted = name?.let(::normalizeForMatch)?.takeIf { it.isNotEmpty() }
    if (wanted != null) {
        near
            .firstOrNull { station ->
                val own = normalizeForMatch(station.name)
                station.distance!! <= NAMED_STOP_M && (own == wanted || own.endsWith(" $wanted") || wanted.endsWith(" $own"))
            }?.let { return it }
    }
    return near.firstOrNull()?.takeIf { it.distance!! <= NEAREST_STOP_M }
}

/** What a `/v1/stationboard` answer holds: the stop's name, point and its departures in the answer's order. */
data class StationboardAnswer(
    val stop: String?,
    val departures: List<Departure>,
    val stopPoint: GeoPoint? = null,
)

/** Reads the Transport API's `/v1/stationboard` answer, leaving out a departure without a time or a destination. */
fun parseStationboard(json: String): StationboardAnswer {
    val root = TransportJson.parseToJsonElement(json).jsonObject
    val board = root["stationboard"]?.jsonArray ?: throw IllegalArgumentException("Not a Transport API stationboard answer")
    val departures =
        board.mapNotNull { element ->
            val journey = element as? JsonObject ?: return@mapNotNull null
            val stop = journey["stop"] as? JsonObject ?: return@mapNotNull null
            val planned =
                epochSecondsOrNull((stop["departureTimestamp"] as? JsonPrimitive)?.longOrNull)?.epochSeconds ?: return@mapNotNull null
            val to = journey.string("to")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val platform =
                ((stop["prognosis"] as? JsonObject)?.string("platform") ?: stop.string("platform"))?.trim()?.takeIf { it.isNotEmpty() }
            val delay =
                (stop["delay"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.takeIf {
                    it in -MAX_DEPARTURE_DELAY_MIN..MAX_DEPARTURE_DELAY_MIN
                }
            val category = journey.string("category")
            val passList = parseStationboardPassList(journey["passList"] as? JsonArray)
            Departure(
                line = lineName(category, journey.string("number")),
                to = to,
                planned = planned,
                delay = delay,
                platform = platform,
                live = delay != null,
                mode = transportApiDepartureMode(category),
                passList = passList,
            )
        }
    val stationObj = root["station"] as? JsonObject
    return StationboardAnswer(
        stop = stationObj?.string("name")?.trim()?.takeIf { it.isNotEmpty() },
        departures = departures,
        stopPoint = parseTransportCoordinate(stationObj?.get("coordinate") as? JsonObject),
    )
}

private fun parseStationboardPassList(passList: JsonArray?): List<TransitStopPoint> {
    if (passList == null) return emptyList()
    return passList.mapNotNull { element ->
        val entry = element as? JsonObject ?: return@mapNotNull null
        val station = entry["station"] as? JsonObject ?: return@mapNotNull null
        val name = station.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val point = parseTransportCoordinate(station["coordinate"] as? JsonObject)
        val schedDep = epochSecondsOrNull((entry["departureTimestamp"] as? JsonPrimitive)?.longOrNull)
        val schedArr = epochSecondsOrNull((entry["arrivalTimestamp"] as? JsonPrimitive)?.longOrNull)
        val delay =
            (entry["delay"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.takeIf {
                it in
                    -MAX_DEPARTURE_DELAY_MIN..MAX_DEPARTURE_DELAY_MIN
            }
        val expDep = schedDep?.let { if (delay != null) it + delay.minutes else it }
        val expArr = schedArr?.let { if (delay != null) it + delay.minutes else it }
        val schedPlatform = entry.string("platform")?.trim()?.takeIf { it.isNotEmpty() }
        val progPlatform = (entry["prognosis"] as? JsonObject)?.string("platform")?.trim()?.takeIf { it.isNotEmpty() }
        TransitStopPoint(
            name = name,
            point = point,
            track = progPlatform ?: schedPlatform,
            scheduledTrack = schedPlatform,
            time = expDep ?: expArr,
            scheduledTime = schedDep ?: schedArr,
            delayMinutes = delay,
            timeZoneId = "Europe/Zurich",
            stopId = station.string("id")?.trim()?.takeIf { it.isNotEmpty() },
            arrivalTime = expArr,
            scheduledArrivalTime = schedArr,
        )
    }
}

private fun epochSecondsOrNull(seconds: Long?): Instant? =
    seconds?.takeIf { it in 0L..MAX_TRANSIT_EPOCH_SECONDS }?.let(Instant::fromEpochSeconds)

private const val MAX_TRANSIT_EPOCH_SECONDS = 253_402_300_799L
private const val MAX_DEPARTURE_DELAY_MIN = 10_080

private fun parseTransportCoordinate(coord: JsonObject?): GeoPoint? {
    if (coord == null) return null
    val lat = (coord["x"] as? JsonPrimitive)?.doubleOrNull ?: return null
    val lon = (coord["y"] as? JsonPrimitive)?.doubleOrNull ?: return null
    return geoPointOrNull(lat, lon)
}

/**
 * A line as the stops' signs and the SBB app name it: a tram or bus by its kind and number ("Tram 4",
 * "Bus 31"), an S-Bahn as one word ("S2", night "SN5"), other trains and boats by category and number
 * ("IR 36", "BAT 3"); a category alone when there is no number.
 */
fun lineName(
    category: String?,
    number: String?,
): String {
    val kind = category?.trim().orEmpty()
    val no = number?.trim().orEmpty()
    val word =
        when (kind) {
            "T" -> "Tram"
            "B", "BN" -> "Bus"
            else -> kind
        }
    return when {
        no.isEmpty() -> word
        word.isEmpty() -> no
        kind == "S" || kind == "SN" -> "$kind$no"
        else -> "$word $no"
    }
}

private val TransportJson = Json { ignoreUnknownKeys = true }

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

/** MOTIS 2 stops within ~[MOTIS_SEARCH_M] of [point], sorted north-south / east-west as a `min`/`max` box. */
fun motisStopsUrl(
    server: String,
    point: GeoPoint,
): String {
    val dLat = MOTIS_SEARCH_M / METRES_PER_DEGREE
    val cosLat = cos(point.lat * PI / 180.0).coerceAtLeast(MIN_COS_LAT)
    val dLon = dLat / cosLat
    val minLat = (point.lat - dLat).coerceAtLeast(-90.0)
    val maxLat = (point.lat + dLat).coerceAtMost(90.0)
    val minLon = (point.lon - dLon).coerceAtLeast(-180.0)
    val maxLon = (point.lon + dLon).coerceAtMost(180.0)
    return URLBuilder(server)
        .apply {
            appendPathSegments("api", "v1", "map", "stops")
            parameters.append("min", "$minLat,$minLon")
            parameters.append("max", "$maxLat,$maxLon")
        }.buildString()
}

/** Next [DEPARTURES_ASKED] departures from one MOTIS 2 stop [stopId], optionally anchored near [time]. */
fun motisStoptimesUrl(
    server: String,
    stopId: String,
    time: Instant? = null,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("api", "v1", "stoptimes")
            parameters.append("stopId", stopId)
            parameters.append("n", "$DEPARTURES_ASKED")
            time?.let { parameters.append("time", it.toString()) }
        }.buildString()

/** A stop from MOTIS 2's `/api/v1/map/stops`. */
data class MotisStop(
    val id: String,
    val name: String,
    val point: GeoPoint,
    val parentId: String? = null,
    val timeZoneId: String? = null,
    val distance: Double = 0.0,
    val modes: Set<String> = emptySet(),
)

/** Reads MOTIS 2 `/api/v1/map/stops`, computing distance in metres from [around]. */
fun parseMotisStops(
    json: String,
    around: GeoPoint,
): List<MotisStop> {
    val stops = TransportJson.parseToJsonElement(json).jsonArray
    return stops.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val id = obj.string("stopId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val name = obj.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val lat = (obj["lat"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
        val lon = (obj["lon"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
        val point = geoPointOrNull(lat, lon) ?: return@mapNotNull null
        val modes =
            (obj["modes"] as? JsonArray)
                ?.mapNotNull {
                    (it as? JsonPrimitive)
                        ?.contentOrNull
                        ?.trim()
                        ?.uppercase()
                        ?.takeIf { mode -> mode.isNotEmpty() }
                }?.toSet()
                .orEmpty()
        MotisStop(
            id = id,
            name = name,
            point = point,
            parentId = obj.string("parentId")?.trim()?.takeIf { it.isNotEmpty() },
            timeZoneId = obj.string("tz")?.trim()?.takeIf { it.isNotEmpty() },
            distance = distanceMeters(around, point),
            modes = modes,
        )
    }
}

/**
 * Ranks MOTIS stops that match [name] within [NAMED_STOP_M] or lie within [NEAREST_STOP_M],
 * merging platforms sharing a non-null [MotisStop.parentId] into the best-matching platform while
 * keeping standalone stops (`parentId == null`) distinct. Named matches (exact or boundary) come
 * before stops within [NEAREST_STOP_M]; within named matches and within [NEAREST_STOP_M], stops
 * whose [MotisStop.modes] fit [kind] or are unknown come before mismatched modes, then exact before
 * boundary matches, fitting before unknown modes, and nearest distance.
 */
fun motisCandidates(
    stops: List<MotisStop>,
    name: String?,
    kind: StopKind? = null,
): List<MotisStop> {
    val wantedVariants = stopNameVariants(name)

    data class Scored(
        val stop: MotisStop,
        val tier: Int,
        val modeRank: Int,
    )
    val candidateOrder =
        compareBy<Scored> { if (it.tier == 2) 1 else 0 }
            .thenBy { if (it.modeRank == 2) 1 else 0 }
            .thenBy { it.tier }
            .thenBy { it.modeRank }
            .thenBy { it.stop.distance }
    val scored =
        stops.mapNotNull { stop ->
            if (stop.distance > NAMED_STOP_M) return@mapNotNull null
            val ownVariants = stopNameVariants(stop.name)
            val tier =
                when {
                    wantedVariants.isNotEmpty() && ownVariants.any { own -> own in wantedVariants } -> 0

                    wantedVariants.isNotEmpty() &&
                        ownVariants.any { own -> wantedVariants.any { wanted -> boundaryNameMatch(own, wanted) } } -> 1

                    stop.distance <= NEAREST_STOP_M -> 2

                    else -> return@mapNotNull null
                }
            Scored(stop, tier, modeRank(kind, stop.modes))
        }
    val mergedByParent = LinkedHashMap<String, Scored>()
    val ungrouped = ArrayList<Scored>()
    for (item in scored) {
        val parent = item.stop.parentId
        if (parent == null) {
            ungrouped += item
        } else {
            val prev = mergedByParent[parent]
            if (prev == null || candidateOrder.compare(item, prev) < 0) {
                mergedByParent[parent] = item
            }
        }
    }
    return (mergedByParent.values + ungrouped)
        .sortedWith(candidateOrder)
        .map { it.stop }
}

private val RAIL_SUBWAY_TRAM_MODES =
    setOf(
        "SUBWAY",
        "METRO",
        "TRAM",
        "LIGHT_RAIL",
        "MONORAIL",
        "RAIL",
        "REGIONAL_RAIL",
        "REGIONAL_FAST_RAIL",
        "SUBURBAN",
        "HIGHSPEED_RAIL",
        "LONG_DISTANCE",
        "NIGHT_RAIL",
        "FUNICULAR",
    )
private val BUS_MODES = setOf("BUS", "COACH", "TROLLEYBUS")
private val FERRY_MODES = setOf("FERRY")

private fun modeRank(
    kind: StopKind?,
    modes: Set<String>,
): Int {
    if (kind == null) return 0
    if (modes.isEmpty()) return 1
    val fits =
        when (kind) {
            StopKind.Rail -> modes.any { it in RAIL_SUBWAY_TRAM_MODES }
            StopKind.Bus -> modes.any { it in BUS_MODES }
            StopKind.Ferry -> modes.any { it in FERRY_MODES }
        }
    return if (fits) 0 else 2
}

private val GENERIC_STOP_NAMES =
    setOf(
        "station",
        "stop",
        "bus",
        "tram",
        "bf",
        "st",
        "av",
        "sq",
        "rd",
        "blvd",
        "pl",
        "pk",
        "e",
        "w",
        "n",
        "s",
        "u",
    )

private fun boundaryNameMatch(
    own: String,
    wanted: String,
): Boolean {
    if (own.endsWith(" $wanted") && wanted !in GENERIC_STOP_NAMES) return true
    if (wanted.endsWith(" $own") && own !in GENERIC_STOP_NAMES) return true
    if (own.startsWith("$wanted ") && wanted !in GENERIC_STOP_NAMES) return true
    if (wanted.startsWith("$own ") && own !in GENERIC_STOP_NAMES) return true
    return false
}

private val BERLIN_TRAILING = Regex("(?:\\s*(?:\\(berlin\\)|\\[tram\\]))+$", RegexOption.IGNORE_CASE)
private val BERLIN_LEADING_SU = Regex("^s\\+u\\s+", RegexOption.IGNORE_CASE)
private val BERLIN_LEADING_U = Regex("^u\\s+", RegexOption.IGNORE_CASE)
private val BERLIN_LEADING_S = Regex("^s\\s+", RegexOption.IGNORE_CASE)
private val BHF_TOKEN = Regex("\\bbhf\\b", RegexOption.IGNORE_CASE)
private val ENGLISH_STREET_TAILS =
    setOf("st", "street", "av", "ave", "avenue", "rd", "road", "blvd", "boulevard", "pl", "place", "sq", "square", "pk", "park")

private fun stripBerlinAdditions(segment: String): String {
    val withoutTrailing = segment.replace(BERLIN_TRAILING, "").trim()
    val isBerlinTagged = withoutTrailing.length != segment.trim().length || BHF_TOKEN.containsMatchIn(withoutTrailing)
    return when {
        BERLIN_LEADING_SU.containsMatchIn(withoutTrailing) -> {
            withoutTrailing.replace(BERLIN_LEADING_SU, "").trim()
        }

        BERLIN_LEADING_U.containsMatchIn(withoutTrailing) -> {
            val rest = withoutTrailing.replace(BERLIN_LEADING_U, "").trim()
            val words = normalizeForMatch(rest).split(' ').filter { it.isNotEmpty() }
            if (!isBerlinTagged && words.firstOrNull() in ENGLISH_STREET_TAILS) withoutTrailing else rest
        }

        BERLIN_LEADING_S.containsMatchIn(withoutTrailing) -> {
            val rest = withoutTrailing.replace(BERLIN_LEADING_S, "").trim()
            val words = normalizeForMatch(rest).split(' ').filter { it.isNotEmpty() }
            val looksLikeSouthAddress =
                !isBerlinTagged &&
                    words.isNotEmpty() &&
                    (words.first().first().isDigit() || words.any { it in ENGLISH_STREET_TAILS })
            if (looksLikeSouthAddress) withoutTrailing else rest
        }

        else -> {
            withoutTrailing
        }
    }
}

/** Normalized variants for a transit stop name (splitting `;`, handling non-Latin + Latin pairs and station abbreviations). */
internal fun stopNameVariants(name: String?): Set<String> {
    val raw = name?.trim()?.takeIf { it.isNotEmpty() } ?: return emptySet()
    val variants = LinkedHashSet<String>()
    for (part in raw.split(';')) {
        val segment = stripBerlinAdditions(part.trim())
        if (segment.isEmpty()) continue
        addNormalizedVariant(variants, segment)
        addBilingualSplits(variants, segment)
    }
    return variants
}

private fun addBilingualSplits(
    out: MutableSet<String>,
    segment: String,
) {
    val words = segment.split(' ').filter { it.isNotEmpty() }
    if (words.size < 2) return
    val nonLatinPrefixCount = words.indexOfFirst { !containsNonLatinLetter(it) }.let { if (it < 0) words.size else it }
    if (nonLatinPrefixCount in 1 until words.size) {
        val rest = words.subList(nonLatinPrefixCount, words.size)
        if (rest.all { !containsNonLatinLetter(it) }) {
            addNormalizedVariant(out, words.subList(0, nonLatinPrefixCount).joinToString(" "))
            addNormalizedVariant(out, rest.joinToString(" "))
        }
    }
    val nonLatinWords = words.filter { containsNonLatinLetter(it) }
    if (nonLatinWords.isNotEmpty() && nonLatinWords.size < words.size) {
        addNormalizedVariant(out, nonLatinWords.joinToString(" "))
    }
}

private fun containsNonLatinLetter(word: String): Boolean = word.any { it.isLetter() && it > '\u024F' }

private fun addNormalizedVariant(
    out: MutableSet<String>,
    raw: String,
) {
    val base = normalizeForMatch(raw)
    if (base.isEmpty()) return
    val folded = foldStopTokens(base)
    if (folded.isNotEmpty()) out += folded
}

private fun foldStopTokens(normalized: String): String {
    val tokens = ArrayList<String>()
    for (token in normalized.split(' ')) {
        if (token.isEmpty() || token == "bhf") continue
        when {
            token == "hauptbahnhof" -> {
                tokens += "hbf"
            }

            token == "bahnhof" -> {
                tokens += "bf"
            }

            token == "street" || token == "strasse" || token == "str" || token == "saint" || token == "st" -> {
                tokens += "st"
            }

            token == "avenue" || token == "ave" || token == "av" -> {
                tokens += "av"
            }

            token == "square" || token == "sq" -> {
                tokens += "sq"
            }

            token == "road" || token == "rd" -> {
                tokens += "rd"
            }

            token == "boulevard" || token == "blvd" -> {
                tokens += "blvd"
            }

            token == "place" || token == "pl" -> {
                tokens += "pl"
            }

            token == "park" || token == "pk" -> {
                tokens += "pk"
            }

            token == "east" -> {
                tokens += "e"
            }

            token == "west" -> {
                tokens += "w"
            }

            token == "north" -> {
                tokens += "n"
            }

            token == "south" -> {
                tokens += "s"
            }

            token.endsWith("strasse") && token.length > "strasse".length -> {
                tokens += token.removeSuffix("strasse")
                tokens += "st"
            }

            token.endsWith("str") && token.length > "str".length -> {
                tokens += token.removeSuffix("str")
                tokens += "st"
            }

            token.endsWith("th") || token.endsWith("nd") || token.endsWith("rd") || token.endsWith("st") -> {
                val stem = token.dropLast(2)
                tokens += if (stem.isNotEmpty() && stem.all { it.isDigit() }) stem else token
            }

            else -> {
                tokens += token
            }
        }
    }
    return tokens.joinToString(" ")
}

/** Parsed MOTIS 2 `/api/v1/stoptimes` answer: stop name, IANA zone and non-cancelled departures. */
data class MotisStoptimesAnswer(
    val stop: String?,
    val timeZoneId: String?,
    val departures: List<Departure>,
)

/** Reads MOTIS 2 `/api/v1/stoptimes`, skipping cancelled trips or items without a valid time or destination. */
fun parseMotisStoptimes(json: String): MotisStoptimesAnswer {
    val root = TransportJson.parseToJsonElement(json).jsonObject
    val times = root["stopTimes"]?.jsonArray ?: throw IllegalArgumentException("Not a MOTIS stoptimes answer")
    val rootPlace = root["place"] as? JsonObject
    val rootTz = rootPlace?.string("tz")?.trim()?.takeIf { it.isNotEmpty() }
    var firstItemTz: String? = null
    val departures =
        times.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            if (item.bool("cancelled") == true || item.bool("tripCancelled") == true) return@mapNotNull null
            val place = item["place"] as? JsonObject ?: return@mapNotNull null
            if (place.string("pickupType")?.trim() == "NOT_ALLOWED") return@mapNotNull null
            if (firstItemTz == null) firstItemTz = place.string("tz")?.trim()?.takeIf { it.isNotEmpty() }
            val scheduled = parseMotisTimestamp(place.string("scheduledDeparture"))
            val expected = parseMotisTimestamp(place.string("departure"))
            val planned = scheduled ?: expected ?: return@mapNotNull null
            val rawTo =
                item.string("headsign")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: (item["tripTo"] as? JsonObject)?.string("name")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
            val to = formatHeadsign(rawTo).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val rawLine =
                listOf(item.string("displayName"), item.string("routeShortName"), item.string("tripShortName"))
                    .firstNotNullOfOrNull { it?.trim()?.takeIf { name -> name.isNotEmpty() } }
                    ?: return@mapNotNull null
            val line =
                if (isInternalRouteNumber(rawLine, item.string("routeId"))) {
                    motisModeLabel(item.string("mode")) ?: rawLine
                } else {
                    rawLine
                }
            val live = item.bool("realTime") == true
            val delay =
                if (live && scheduled != null && expected != null) {
                    (expected - scheduled).floorDiv(60).toInt()
                } else {
                    null
                }
            val platform =
                place.string("track")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: place.string("scheduledTrack")?.trim()?.takeIf { it.isNotEmpty() }
            val mode = parseMotisDepartureMode(item.string("mode"))
            val stopLat = (place["lat"] as? JsonPrimitive)?.doubleOrNull
            val stopLon = (place["lon"] as? JsonPrimitive)?.doubleOrNull
            val stopPoint = if (stopLat != null && stopLon != null) geoPointOrNull(stopLat, stopLon) else null
            Departure(
                line = line,
                to = to,
                planned = planned,
                delay = delay,
                platform = platform,
                live = live,
                mode = mode,
                tripId = item.string("tripId")?.trim()?.takeIf { it.isNotEmpty() },
                routeColorHex = item.string("routeColor")?.let(::normalizeHexColor),
                routeTextColorHex = item.string("routeTextColor")?.let(::normalizeHexColor),
                headsign = item.string("headsign")?.trim()?.takeIf { it.isNotEmpty() },
                boardStopId = place.string("stopId")?.trim()?.takeIf { it.isNotEmpty() },
                boardStopName =
                    place
                        .string("name")
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let(::formatHeadsign),
                boardStopPoint = stopPoint,
            )
        }
    return MotisStoptimesAnswer(
        stop =
            rootPlace
                ?.string("name")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let(::formatHeadsign),
        timeZoneId = rootTz ?: firstItemTz,
        departures = departures,
    )
}

private fun parseMotisTimestamp(iso: String?): Long? {
    val text = iso?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { Instant.parse(text).epochSeconds }.getOrNull()
}

private fun formatHeadsign(raw: String): String =
    if (';' in raw) {
        raw
            .split(';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" / ")
    } else {
        raw
    }

private fun isInternalRouteNumber(
    line: String,
    routeId: String?,
): Boolean {
    if (line.length < 5 || !line.all { it in '0'..'9' }) return false
    val id = routeId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return id == line || (id.endsWith(line) && !id[id.length - line.length - 1].isDigit())
}

private fun motisModeLabel(mode: String?): String? =
    when (mode?.trim()?.uppercase()) {
        "RAIL", "REGIONAL_RAIL", "REGIONAL_FAST_RAIL", "SUBURBAN", "HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL" -> "Train"
        "SUBWAY" -> "Subway"
        "METRO" -> "Metro"
        "TRAM", "LIGHT_RAIL" -> "Tram"
        "BUS", "COACH", "TROLLEYBUS" -> "Bus"
        "FERRY" -> "Ferry"
        "MONORAIL" -> "Monorail"
        "FUNICULAR" -> "Funicular"
        "CABLE_CAR", "GONDOLA", "AERIAL_LIFT", "AREAL_LIFT" -> "Cable car"
        else -> null
    }

/**
 * Whether a place is a public transport stop whose departures are worth asking for: by its Pinakes card's
 * OpenStreetMap category (`railway/tram_stop`) or schema.org type, else by the kind of place the map or
 * search named it ("Tram stop", "Bus stop", "Station"). Airports are left out: the timetable has their
 * railway stations, which are stops of their own on the map.
 */
fun isTransitStop(
    cardCategory: String?,
    cardTypes: List<String>,
    category: String?,
): Boolean {
    if (cardCategory != null) {
        val key = cardCategory.substringBefore('/')
        val value = cardCategory.substringAfter('/', "").ifEmpty { null }
        if (key != "aeroway" && placeKindOf(key, value, photonType = null) == PlaceKind.Transit) return true
    }
    if (cardTypes.any { it in TRANSIT_TYPES }) return true
    return category != null && category in TRANSIT_CATEGORIES
}

private val TRANSIT_TYPES = setOf("BusStop", "BusStation", "TrainStation", "SubwayStation")

/** Broad mode of a transit stop on the map ([StopKind]), or null when unknown/generic. */
fun stopKindOf(
    cardCategory: String?,
    cardTypes: List<String>,
    category: String?,
    facts: Map<String, String>? = null,
): StopKind? {
    val vehicles = stopVehiclesFromFacts(facts)
    // A station stays a rail station whatever else stops there, unless its only tagged vehicle is an aerialway.
    if (cardCategory == "railway/station" || cardCategory == "railway/halt") return StopKind.Rail
    if (cardCategory == null && cardTypes.isEmpty() && category in STATION_CATEGORIES && vehicles != listOf(StopVehicle.CableCar)) {
        return StopKind.Rail
    }
    if (vehicles.isNotEmpty()) {
        val hasRail =
            vehicles.any {
                it == StopVehicle.Tram ||
                    it == StopVehicle.LightRail ||
                    it == StopVehicle.Subway ||
                    it == StopVehicle.Train ||
                    it == StopVehicle.Monorail ||
                    it == StopVehicle.Funicular
            }
        val hasBus = vehicles.any { it == StopVehicle.Bus || it == StopVehicle.Trolleybus }
        val hasFerry = vehicles.any { it == StopVehicle.Ferry }
        val families = listOf(hasRail, hasBus, hasFerry).count { it }
        return when {
            families > 1 -> null
            hasRail -> StopKind.Rail
            hasBus -> StopKind.Bus
            hasFerry -> StopKind.Ferry
            else -> null
        }
    }
    if (cardCategory != null) {
        val key = cardCategory.substringBefore('/')
        val value = cardCategory.substringAfter('/', "").ifEmpty { null }
        when {
            key == "railway" -> return StopKind.Rail
            key == "aerialway" -> return null
            key == "highway" && value == "bus_stop" -> return StopKind.Bus
            key == "amenity" && value == "bus_station" -> return StopKind.Bus
            key == "amenity" && value == "ferry_terminal" -> return StopKind.Ferry
        }
    }
    if (cardTypes.any { it == "TrainStation" || it == "SubwayStation" }) return StopKind.Rail
    if (cardTypes.any { it == "BusStop" || it == "BusStation" }) return StopKind.Bus
    return when (category) {
        in RAIL_CATEGORIES -> StopKind.Rail
        in BUS_CATEGORIES -> StopKind.Bus
        "Ferry terminal" -> StopKind.Ferry
        else -> null
    }
}

/**
 * Vehicle types tagged in OSM [facts] (`tram`, `light_rail`, `bus`, `trolleybus`, `subway`, `train`,
 * `monorail`, `funicular`, `ferry` = `yes`, and `aerialway` = `yes`/`station`).
 */
fun stopVehiclesFromFacts(facts: Map<String, String>?): List<StopVehicle> {
    if (facts.isNullOrEmpty()) return emptyList()
    return StopVehicle.entries.filter { vehicle ->
        val value = facts[vehicle.osmKey]?.trim()?.lowercase()
        value != null && value in vehicle.acceptedValues
    }
}

/** Maps a MOTIS 2 departure `mode` string to a [TransitLegMode], or null when absent or unrecognised. */
fun parseMotisDepartureMode(raw: String?): TransitLegMode? {
    if (raw.isNullOrBlank()) return null
    val parsed = parseMotisLegMode(raw)
    return parsed.takeUnless { it == TransitLegMode.Other || it == TransitLegMode.Walk }
}

/** Maps a Swiss Transport API journey `category` (e.g. `"T"`, `"B"`, `"S"`, `"BAT"`) to a [TransitLegMode]. */
fun transportApiDepartureMode(category: String?): TransitLegMode? =
    when (category?.trim()?.uppercase()) {
        "T" -> TransitLegMode.Tram
        "B", "BN" -> TransitLegMode.Bus
        "M", "M1", "M2" -> TransitLegMode.Subway
        "BAT", "FAE", "SHIP" -> TransitLegMode.Ferry
        "PB", "FUN", "GB", "SL" -> TransitLegMode.CableCar
        in SWISS_RAIL_CATEGORIES -> TransitLegMode.Rail
        else -> null
    }

private val SWISS_RAIL_CATEGORIES =
    setOf(
        "S",
        "SN",
        "IR",
        "IC",
        "ICE",
        "EC",
        "RE",
        "R",
        "RB",
        "EXT",
        "PE",
        "ARZ",
        "TGV",
        "RJX",
        "NJ",
        "EN",
        "GEX",
        "BEX",
        "VAE",
        "TER",
        "REX",
    )

private val STATION_CATEGORIES = setOf("Station", "Halt")
private val RAIL_CATEGORIES =
    setOf(
        "Station",
        "Halt",
        "Stop",
        "Tram stop",
        "Subway entrance",
        "Subway",
        "Light rail",
        "Monorail",
        "Funicular",
        "Train station",
        "Subway station",
    )
private val BUS_CATEGORIES = setOf("Bus stop", "Bus station")

/** What the map and search call a stop's kind, from the same tags [placeKindOf] counts as transit. */
private val TRANSIT_CATEGORIES: Set<String> =
    (
        TRANSIT_TAGS.filterKeys { it != "aeroway" }.flatMap { (key, values) -> values.map { key to it } } +
            listOf("station", "stop_position", "platform", "stop_area").map { "public_transport" to it }
    ).mapNotNull { (key, value) -> categoryOf(key, value, photonType = null) }.toSet() +
        TRANSIT_TYPES.mapNotNull(::schemaTypeLabel)

/**
 * Whether the Transport API may cover [point]: the box around Switzerland and Liechtenstein, which
 * takes in border towns (Konstanz, Lörrach, Annecy) too; there a stop the Swiss timetable holds (a
 * line across the border) has its departures, another has none ([stationOf] finds no stop that is it).
 */
fun inTransportApiArea(point: GeoPoint): Boolean = point.lat in 45.81..47.81 && point.lon in 5.95..10.50

/** The departures of the open stop and what the timetable answered for it. */
data class DeparturesState(
    val stop: TransitStop,
    /** The stop's departures; null until a server answered, or when it has no stop that is the place. */
    val board: StopBoard? = null,
    /** No server has answered yet. */
    val loading: Boolean = true,
    /** Why the last question left [board] as it was; null when it brought the board shown. */
    val notUpdated: NotUpdated? = null,
    /** Every vehicle mode seen here while the stop is open, so its kind does not change back as rows leave. */
    val modes: Set<TransitLegMode> = board.vehicleModes(),
)

private fun StopBoard?.vehicleModes(): Set<TransitLegMode> = this?.departures.orEmpty().mapNotNullTo(mutableSetOf()) { it.mode }

/** Why a stop's departures were not updated. */
enum class NotUpdated {
    /** No server of the list answered (or the question could not be asked). */
    Unreachable,

    /** A server answered with no stop for the place, while its departures were shown. */
    NoStop,
}

/** Outcome of matching a Swiss departure against a MOTIS stoptimes board. */
internal sealed interface MotisMatchOutcome {
    data class Unique(
        val tripId: String,
    ) : MotisMatchOutcome

    data object Ambiguous : MotisMatchOutcome

    data object None : MotisMatchOutcome
}

/**
 * Finds the unique MOTIS departure in [candidates] matching [target] by planned minute, line and
 * compatible mode, and destination. Returns [MotisMatchOutcome.Ambiguous] when two or more
 * distinct `tripId`s fit so the caller can fall back to the Swiss `passList` instead of guessing.
 */
internal fun matchMotisDepartureTrip(
    candidates: List<Departure>,
    target: Departure,
): MotisMatchOutcome {
    val targetMinute = target.planned.floorDiv(60)
    val matchingIds = LinkedHashSet<String>()
    for (candidate in candidates) {
        val tripId = candidate.tripId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        if (candidate.planned.floorDiv(60) != targetMinute) continue
        if (!departureLinesMatch(target.line, target.mode, candidate.line, candidate.mode)) continue
        if (!departureDirectionsMatch(target.to, candidate.to)) continue
        matchingIds += tripId
    }
    return when (matchingIds.size) {
        0 -> MotisMatchOutcome.None
        1 -> MotisMatchOutcome.Unique(matchingIds.single())
        else -> MotisMatchOutcome.Ambiguous
    }
}

private fun departureLinesMatch(
    targetLine: String,
    targetMode: TransitLegMode?,
    candidateLine: String,
    candidateMode: TransitLegMode?,
): Boolean {
    if (!modesCompatibleForMatch(targetMode, candidateMode)) return false
    val tVariants = lineMatchTokens(targetLine, targetMode)
    val cVariants = lineMatchTokens(candidateLine, candidateMode)
    return tVariants.any { it in cVariants }
}

private fun lineMatchTokens(
    raw: String,
    mode: TransitLegMode?,
): Set<String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return emptySet()
    val tokens = LinkedHashSet<String>()

    fun addFolded(s: String) {
        val folded = s.lowercase().replace(" ", "").replace("-", "")
        if (folded.isNotEmpty()) tokens += folded
    }

    addFolded(trimmed)
    // Strip trailing train-number disambiguators such as "RE9 (4842)" when matching against "RE 9".
    val parenIdx = trimmed.indexOf(" (")
    if (parenIdx > 0 && trimmed.endsWith(")")) {
        addFolded(trimmed.substring(0, parenIdx))
    }
    // Opendata.ch prefixes local tram/bus numbers ("Tram 3", "Bus 31") where MOTIS uses "3", "31".
    val lower = trimmed.lowercase()
    when {
        lower.startsWith("tram ") && (mode == null || mode == TransitLegMode.Tram) -> addFolded(trimmed.drop(5))
        lower.startsWith("bus ") && (mode == null || mode == TransitLegMode.Bus) -> addFolded(trimmed.drop(4))
    }
    return tokens
}

private fun modesCompatibleForMatch(
    a: TransitLegMode?,
    b: TransitLegMode?,
): Boolean {
    if (a == null || b == null || a == TransitLegMode.Other || b == TransitLegMode.Other) return true
    if (a == b) return true
    val railGroup = setOf(TransitLegMode.Rail, TransitLegMode.HighSpeedRail, TransitLegMode.RegionalRail, TransitLegMode.Subway)
    if (a in railGroup && b in railGroup) return true
    if ((a == TransitLegMode.Tram && b == TransitLegMode.Rail) || (a == TransitLegMode.Rail && b == TransitLegMode.Tram)) return true
    return false
}

private fun departureDirectionsMatch(
    targetTo: String,
    candidateTo: String,
): Boolean {
    val a = stopNameVariants(targetTo)
    val b = stopNameVariants(candidateTo)
    if (a.isEmpty() || b.isEmpty()) return false
    if (a.any { it in b }) return true
    return a.any { va -> b.any { vb -> boundaryNameMatch(va, vb) } }
}

/**
 * Finds the stop index in [stops] corresponding to this departure at [stop] / [board].
 * Prefers stops whose scheduled/expected time is within 2 minutes of [departure.planned], so loop
 * lines passing the same stop twice pick the exact pass being tapped.
 */
fun findBoardStopIndex(
    stops: List<TransitStopPoint>,
    stop: TransitStop,
    board: StopBoard,
    departure: Departure,
): Int? {
    if (stops.isEmpty()) return null
    val stopIds = listOfNotNull(departure.boardStopId, board.stopId).toSet()
    val nameVariants =
        buildSet {
            departure.boardStopName?.let { addAll(stopNameVariants(it)) }
            addAll(stopNameVariants(board.stop))
            stop.name?.let { addAll(stopNameVariants(it)) }
        }
    val refPoint = departure.boardStopPoint ?: board.stopPoint ?: stop.point

    data class Candidate(
        val index: Int,
        val tier: Int,
        val timeDeltaSec: Long,
        val distMeters: Double,
    )

    val matches = ArrayList<Candidate>()
    for (i in stops.indices) {
        val sp = stops[i]
        val tier =
            when {
                sp.stopId != null && sp.stopId in stopIds -> {
                    0
                }

                nameVariants.isNotEmpty() &&
                    stopNameVariants(sp.name).let { own ->
                        own.any { it in nameVariants } ||
                            own.any { o -> nameVariants.any { w -> boundaryNameMatch(o, w) } }
                    } -> {
                    1
                }

                else -> {
                    val d = sp.point?.let { distanceMeters(it, refPoint) } ?: Double.POSITIVE_INFINITY
                    if (d <= BOARD_STOP_MATCH_M) 2 else continue
                }
            }
        val stopTime = (sp.plannedTime ?: sp.expectedTime ?: sp.plannedArrivalTime ?: sp.expectedArrivalTime)?.epochSeconds
        val delta = stopTime?.let { abs(it - departure.planned) } ?: Long.MAX_VALUE
        val dist = sp.point?.let { distanceMeters(it, refPoint) } ?: Double.POSITIVE_INFINITY
        matches += Candidate(i, tier, delta, dist)
    }
    if (matches.isEmpty()) return null
    val order =
        compareBy<Candidate> { if (it.timeDeltaSec <= BOARD_TIME_WINDOW_SEC) 0 else 1 }
            .thenBy { it.tier }
            .thenBy { it.timeDeltaSec }
            .thenBy { it.distMeters }
    return matches.minWithOrNull(order)?.index
}

/** Builds a shape-free [TransitLeg] from a Swiss Transport API departure's [passList]. */
fun passListToTransitLeg(departure: Departure): TransitLeg? {
    val stops = departure.passList
    if (stops.size < 2) return null
    val first = stops.first()
    val last = stops.last()
    val firstSec = (first.expectedTime ?: first.plannedTime)?.epochSeconds ?: departure.planned
    val lastSec = (last.expectedArrivalTime ?: last.expectedTime ?: last.plannedTime)?.epochSeconds ?: firstSec
    return TransitLeg(
        mode = departure.mode ?: TransitLegMode.Rail,
        routeShortName = departure.line,
        routeLongName = null,
        routeColorHex = departure.routeColorHex,
        routeTextColorHex = departure.routeTextColorHex,
        headsign = departure.headsign ?: departure.to,
        agencyName = null,
        from = first,
        to = last,
        durationSeconds = (lastSec - firstSec).coerceAtLeast(0L),
        distanceMeters = null,
        points = emptyList(),
        intermediateStops = if (stops.size > 2) stops.subList(1, stops.lastIndex) else emptyList(),
        realTime = departure.live || stops.any { (it.delayMinutes ?: 0) != 0 },
        cancelled = false,
        tripId = departure.tripId,
    )
}

/** Stable identifier for one departure row across 60 s board refreshes. */
data class DepartureTapKey(
    val line: String,
    val to: String,
    val planned: Long,
    val tripId: String?,
) {
    companion object {
        fun of(departure: Departure): DepartureTapKey =
            DepartureTapKey(
                line = departure.line,
                to = departure.to,
                planned = departure.planned,
                tripId = departure.tripId,
            )
    }
}

/** Why tapping a departure could not open a vehicle run. */
enum class DepartureRunFailure {
    /** Offline mode is on or no network connection is available. */
    Offline,

    /** The timetable server could not be reached. */
    Unreachable,

    /** No trip or stop list is available for this departure. */
    NotFound,
}

/** Inline feedback attached to one tapped departure row while loading or when a lookup fails. */
data class DepartureRowNotice(
    val stop: TransitStop,
    val key: DepartureTapKey,
    val loading: Boolean,
    val failure: DepartureRunFailure? = null,
)

/** Full vehicle run opened by tapping a departure on a stop's place page. */
data class DepartureRunState(
    val hostStop: TransitStop,
    val hostBoard: StopBoard,
    val departure: Departure,
    val key: DepartureTapKey,
    val itinerary: TransitItinerary,
    val leg: TransitLeg,
    /** Index in [leg.allStops] corresponding to this stop's departure (earlier stops are dimmed). */
    val boardStopIndex: Int?,
    /** False when only stop dots are available without a polyline geometry (e.g. Swiss `passList` fallback). */
    val hasShape: Boolean,
    val tripId: String?,
    val server: String?,
    val focusedStop: TransitMapFocus.Stop? = null,
    val focusedMovedForTap: Int = 0,
    val fittedRunKey: String? = null,
    val notUpdated: Boolean = false,
) {
    val mapKey: String get() = tripId ?: "passlist:${hostBoard.stopId ?: hostStop.name}:${key.line}:${key.planned}"
}

/** Snapshot of an open departure run for process-death or Back-stack restoration. */
data class DepartureRunRestore(
    val hostStop: TransitStop,
    val hostBoard: StopBoard,
    val departure: Departure,
    val leg: TransitLeg,
    val boardStopIndex: Int?,
    val hasShape: Boolean,
    val tripId: String?,
    val server: String?,
    val fittedRunKey: String?,
    val focusedPoint: GeoPoint? = null,
    val focusedName: String? = null,
)

/**
 * The departures of the open stop, for the life of the process (a rotation keeps them): [open] asks
 * [source] for a stop (or reuses a fresh cached answer within [REFRESH] for the same [cacheKey]) and
 * asks again every [REFRESH] while it stays open and its [state] is collected (the screen is on and
 * shows the map), as the timetable's real-time data changes; a refresh missed meanwhile is asked as
 * soon as it is collected again. Every server failing marks [ServicePart.Departures] in [health] and
 * keeps the departures shown; an answer clears it. A stop opened again after a failure is asked at once.
 */
class DeparturesController(
    private val source: Departures,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
    private val clock: Clock = Clock.System,
    private val cacheKey: () -> Any? = { Unit },
    private val transit: TransitRouting? = null,
    private val findMotisTrip: (suspend (TransitStop, StopBoard, Departure) -> MotisTripMatch)? = null,
    private val offlineMode: () -> Boolean = { OfflineMode.on },
) {
    private val mutableState = MutableStateFlow<DeparturesState?>(null)
    val state: StateFlow<DeparturesState?> = mutableState.asStateFlow()

    private val mutableRunState = MutableStateFlow<DepartureRunState?>(null)
    val runState: StateFlow<DepartureRunState?> = mutableRunState.asStateFlow()

    private val mutableRowNotice = MutableStateFlow<DepartureRowNotice?>(null)
    val rowNotice: StateFlow<DepartureRowNotice?> = mutableRowNotice.asStateFlow()

    private val cached = LinkedHashMap<StopCacheKey, CachedBoard>()
    private var lastCacheKey: Any? = null
    private var activeStop: TransitStop? = null
    private var fetchingStop: TransitStop? = null
    private var fetchingJob: Job? = null

    private var job: Job? = null
    private var runFetchJob: Job? = null
    private var runRefreshJob: Job? = null
    private var runSelectionSeq = 0L
    private var focusTaps = 0

    /** Shows the departures of [stop]; null closes the board without closing an open vehicle run. */
    fun open(stop: TransitStop?) {
        if (stop == null) return closeBoard()
        val existingNotice = mutableRowNotice.value
        if (existingNotice != null) {
            if (!existingNotice.stop.samePlace(stop)) {
                runFetchJob?.cancel()
                mutableRowNotice.value = null
            } else if (existingNotice.stop != stop) {
                mutableRowNotice.value = existingNotice.copy(stop = stop)
            }
        }
        val key = cacheKey()
        val keyChanged = lastCacheKey != key
        val current = mutableState.value
        val now = clock.now()
        val stopKey = stop.cacheKey()
        val entry = if (keyChanged) null else cached[stopKey]?.takeIf { it.key == key && (now - it.fetchedAt) < REFRESH }
        if (!keyChanged && current != null && current.stop.samePlace(stop) && current.notUpdated == null) {
            val inFlight = (current.loading || fetchingStop?.samePlace(stop) == true) && job?.isActive == true
            val cachedAlive = entry != null && (entry.state.board == null || job?.isActive == true)
            if (inFlight || cachedAlive) {
                activeStop = stop
                if (current.stop != stop) {
                    mutableState.value = current.copy(stop = stop)
                    if (entry != null) {
                        cached[stopKey] = entry.copy(state = entry.state.copy(stop = stop))
                    }
                }
                return
            }
        }
        if (keyChanged) {
            cached.clear()
            lastCacheKey = key
        }
        job?.cancel()
        activeStop = stop
        fetchingJob = null
        fetchingStop = null
        if (entry != null) {
            val updatedState = entry.state.copy(stop = stop)
            mutableState.value = updatedState
            cached[stopKey] = entry.copy(state = updatedState)
            if (updatedState.board == null) return
            val waitRemaining = (REFRESH - (now - entry.fetchedAt)).coerceAtLeast(kotlin.time.Duration.ZERO)
            job = scope.launch { runRefreshLoop(key, initialDelay = waitRemaining) }
            return
        }
        // The same stop renamed (its card came with the timetable's spelling) keeps its departures while asked again.
        mutableState.value = current?.takeIf { it.stop.point == stop.point }?.copy(stop = stop) ?: DeparturesState(stop)
        job = scope.launch { runRefreshLoop(key, initialDelay = null) }
    }

    /**
     * Opens the full vehicle run for [departure] tapped on [board] at [stop]. Shows an inline notice
     * on that row while loading or if offline / unreachable / unavailable, leaving the board visible.
     */
    fun selectDeparture(
        stop: TransitStop,
        board: StopBoard,
        departure: Departure,
    ) {
        val tapKey = DepartureTapKey.of(departure)
        val seq = ++runSelectionSeq
        runFetchJob?.cancel()
        val tripId = departure.tripId?.trim()?.takeIf { it.isNotEmpty() }
        if (tripId != null) {
            if (offlineMode()) {
                mutableRowNotice.value = DepartureRowNotice(stop, tapKey, loading = false, failure = DepartureRunFailure.Offline)
                return
            }
            val routing = transit
            if (routing == null) {
                mutableRowNotice.value = DepartureRowNotice(stop, tapKey, loading = false, failure = DepartureRunFailure.Unreachable)
                return
            }
            mutableRowNotice.value = DepartureRowNotice(stop, tapKey, loading = true)
            runFetchJob =
                scope.launch {
                    val answer =
                        try {
                            routing.trip(tripId, preferredServer = board.server, bypassCache = false)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            TransitTripRunAnswer.Unreachable
                        }
                    if (seq != runSelectionSeq) return@launch
                    when (answer) {
                        is TransitTripRunAnswer.Found -> {
                            val leg = answer.run.leg
                            val stops = leg?.allStops().orEmpty()
                            if (leg == null || stops.isEmpty()) {
                                mutableRowNotice.value =
                                    DepartureRowNotice(stop, tapKey, loading = false, failure = DepartureRunFailure.NotFound)
                                return@launch
                            }
                            openLoadedRun(
                                stop = stop,
                                board = board,
                                departure = departure,
                                tapKey = tapKey,
                                itinerary = answer.run.itinerary,
                                leg = leg,
                                tripId = tripId,
                                server = answer.run.server,
                            )
                        }

                        TransitTripRunAnswer.NotFound -> {
                            mutableRowNotice.value =
                                DepartureRowNotice(stop, tapKey, loading = false, failure = DepartureRunFailure.NotFound)
                        }

                        TransitTripRunAnswer.Unreachable -> {
                            mutableRowNotice.value =
                                DepartureRowNotice(stop, tapKey, loading = false, failure = DepartureRunFailure.Unreachable)
                        }
                    }
                }
            return
        }

        // Swiss Transport API or MOTIS row without tripId: attempt unambiguous MOTIS match, else passList stops.
        val hasPassList = departure.passList.isNotEmpty()
        if (offlineMode()) {
            if (hasPassList) {
                openPassListFallback(stop, board, departure, tapKey)
            } else {
                mutableRowNotice.value = DepartureRowNotice(stop, tapKey, loading = false, failure = DepartureRunFailure.Offline)
            }
            return
        }
        val matcher = findMotisTrip
        val routing = transit
        if (matcher != null && routing != null) {
            mutableRowNotice.value = DepartureRowNotice(stop, tapKey, loading = true)
            runFetchJob =
                scope.launch {
                    val match =
                        try {
                            matcher.invoke(stop, board, departure)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            MotisTripMatch.Unreachable
                        }
                    if (seq != runSelectionSeq) return@launch
                    if (match is MotisTripMatch.Found) {
                        val answer =
                            try {
                                routing.trip(match.tripId, preferredServer = match.server, bypassCache = false)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                TransitTripRunAnswer.Unreachable
                            }
                        if (seq != runSelectionSeq) return@launch
                        if (answer is TransitTripRunAnswer.Found) {
                            val leg = answer.run.leg
                            val stops = leg?.allStops().orEmpty()
                            if (leg != null && stops.isNotEmpty()) {
                                openLoadedRun(
                                    stop = stop,
                                    board = board,
                                    departure = departure,
                                    tapKey = tapKey,
                                    itinerary = answer.run.itinerary,
                                    leg = leg,
                                    tripId = match.tripId,
                                    server = answer.run.server,
                                )
                                return@launch
                            }
                        }
                    }
                    if (hasPassList) {
                        openPassListFallback(stop, board, departure, tapKey)
                    } else {
                        val failure =
                            if (match is MotisTripMatch.Unreachable) {
                                DepartureRunFailure.Unreachable
                            } else {
                                DepartureRunFailure.NotFound
                            }
                        mutableRowNotice.value = DepartureRowNotice(stop, tapKey, loading = false, failure = failure)
                    }
                }
            return
        }
        if (hasPassList) {
            openPassListFallback(stop, board, departure, tapKey)
        } else {
            mutableRowNotice.value = DepartureRowNotice(stop, tapKey, loading = false, failure = DepartureRunFailure.NotFound)
        }
    }

    private fun passListItineraryId(
        stop: TransitStop,
        board: StopBoard,
        departure: Departure,
    ): String {
        val stopKey = board.stopId ?: stop.name
        return "passlist:$stopKey:${departure.line}:${departure.planned}"
    }

    private fun openPassListFallback(
        stop: TransitStop,
        board: StopBoard,
        departure: Departure,
        tapKey: DepartureTapKey,
    ) {
        val leg = passListToTransitLeg(departure)
        if (leg == null) {
            mutableRowNotice.value = DepartureRowNotice(stop, tapKey, loading = false, failure = DepartureRunFailure.NotFound)
            return
        }
        val firstTime = leg.from.plannedTime ?: Instant.fromEpochSeconds(departure.planned)
        val lastTime = leg.to.plannedArrivalTime ?: leg.to.plannedTime ?: firstTime
        val itinerary =
            TransitItinerary(
                id = passListItineraryId(stop, board, departure),
                startTime = firstTime,
                endTime = lastTime,
                durationSeconds = leg.durationSeconds,
                transfers = 0,
                legs = listOf(leg),
            )
        openLoadedRun(
            stop = stop,
            board = board,
            departure = departure,
            tapKey = tapKey,
            itinerary = itinerary,
            leg = leg,
            tripId = null,
            server = null,
        )
    }

    private fun openLoadedRun(
        stop: TransitStop,
        board: StopBoard,
        departure: Departure,
        tapKey: DepartureTapKey,
        itinerary: TransitItinerary,
        leg: TransitLeg,
        tripId: String?,
        server: String?,
    ) {
        val stops = leg.allStops()
        val boardIndex = findBoardStopIndex(stops, stop, board, departure)
        mutableRowNotice.value = null
        val run =
            DepartureRunState(
                hostStop = stop,
                hostBoard = board,
                departure = departure,
                key = tapKey,
                itinerary = itinerary,
                leg = leg,
                boardStopIndex = boardIndex,
                hasShape = leg.points.size >= 2,
                tripId = tripId,
                server = server,
            )
        mutableRunState.value = run
        startRunRefreshLoop(run, refreshAtOnce = false)
    }

    /** Restores an open departure run (from Back stack or after process death) and resumes 60 s refreshes. */
    fun restoreRun(restore: DepartureRunRestore) {
        runSelectionSeq++
        runFetchJob?.cancel()
        mutableRowNotice.value = null
        val firstTime = restore.leg.from.plannedTime ?: Instant.fromEpochSeconds(restore.departure.planned)
        val lastTime = restore.leg.to.plannedArrivalTime ?: restore.leg.to.plannedTime ?: firstTime
        val itinerary =
            TransitItinerary(
                id = restore.tripId ?: passListItineraryId(restore.hostStop, restore.hostBoard, restore.departure),
                startTime = firstTime,
                endTime = lastTime,
                durationSeconds = restore.leg.durationSeconds,
                transfers = 0,
                legs = listOf(restore.leg),
            )
        val tapKey = DepartureTapKey.of(restore.departure)
        val focused =
            restore.focusedPoint?.let { pt ->
                focusTaps += 1
                TransitMapFocus.Stop(pt, restore.focusedName.orEmpty(), focusTaps)
            }
        val restored =
            DepartureRunState(
                hostStop = restore.hostStop,
                hostBoard = restore.hostBoard,
                departure = restore.departure,
                key = tapKey,
                itinerary = itinerary,
                leg = restore.leg,
                boardStopIndex = restore.boardStopIndex,
                hasShape = restore.hasShape,
                tripId = restore.tripId,
                server = restore.server,
                focusedStop = focused,
                focusedMovedForTap = focused?.tapCount ?: 0,
                fittedRunKey = restore.fittedRunKey,
            )
        mutableRunState.value = restored
        startRunRefreshLoop(restored, refreshAtOnce = restore.tripId != null)
    }

    private fun startRunRefreshLoop(
        initial: DepartureRunState,
        refreshAtOnce: Boolean,
    ) {
        runRefreshJob?.cancel()
        val seq = runSelectionSeq
        runRefreshJob =
            scope.launch {
                var lastFetchedAt = if (refreshAtOnce) clock.now() - REFRESH else clock.now()
                while (true) {
                    val elapsed = clock.now() - lastFetchedAt
                    val remaining = (REFRESH - elapsed).coerceAtLeast(kotlin.time.Duration.ZERO)
                    if (remaining > kotlin.time.Duration.ZERO) delay(remaining)
                    mutableRunState.subscriptionCount.first { it > 0 }
                    if (seq != runSelectionSeq) return@launch
                    val current = mutableRunState.value ?: return@launch
                    if (current.key != initial.key || !current.hostStop.samePlace(initial.hostStop)) return@launch
                    if (offlineMode()) {
                        val hasLeft =
                            current.tripId == null &&
                                clock.now().epochSeconds.floorDiv(60) > current.departure.expected.floorDiv(60)
                        mutableRunState.value = current.copy(notUpdated = !hasLeft)
                        lastFetchedAt = clock.now()
                        continue
                    }
                    val tripId = current.tripId
                    if (tripId != null && transit != null) {
                        val answer =
                            try {
                                transit.trip(tripId, preferredServer = current.server, bypassCache = true)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                TransitTripRunAnswer.Unreachable
                            }
                        if (seq != runSelectionSeq) return@launch
                        val nowRun = mutableRunState.value ?: return@launch
                        if (nowRun.key != current.key || !nowRun.hostStop.samePlace(current.hostStop)) return@launch
                        lastFetchedAt = clock.now()
                        when (answer) {
                            is TransitTripRunAnswer.Found -> {
                                val leg = answer.run.leg
                                val stops = leg?.allStops().orEmpty()
                                if (leg != null && stops.isNotEmpty()) {
                                    mutableRunState.value =
                                        nowRun.copy(
                                            itinerary = answer.run.itinerary,
                                            leg = leg,
                                            boardStopIndex =
                                                findBoardStopIndex(stops, nowRun.hostStop, nowRun.hostBoard, nowRun.departure),
                                            hasShape = leg.points.size >= 2,
                                            server = answer.run.server,
                                            notUpdated = false,
                                        )
                                } else {
                                    mutableRunState.value = nowRun.copy(notUpdated = true)
                                }
                            }

                            TransitTripRunAnswer.NotFound, TransitTripRunAnswer.Unreachable -> {
                                mutableRunState.value = nowRun.copy(notUpdated = true)
                            }
                        }
                    } else {
                        if (job?.isActive == true && mutableState.value?.stop?.samePlace(current.hostStop) == true) {
                            lastFetchedAt = clock.now()
                            continue
                        }
                        val boardAnswer =
                            try {
                                source.from(current.hostStop)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                DeparturesAnswer.Unreachable
                            }
                        if (seq != runSelectionSeq) return@launch
                        val nowRun = mutableRunState.value ?: return@launch
                        if (nowRun.key != current.key || !nowRun.hostStop.samePlace(current.hostStop)) return@launch
                        lastFetchedAt = clock.now()
                        syncPassListRunFromBoard(current.hostStop, boardAnswer)
                    }
                }
            }
    }

    /** Moves the map to [stop] while a departure run is open and highlights it in the list and map. */
    fun focusRunStop(stop: TransitStopPoint) {
        val point = stop.point ?: return
        val current = mutableRunState.value ?: return
        focusTaps += 1
        mutableRunState.value = current.copy(focusedStop = TransitMapFocus.Stop(point, stop.name, focusTaps))
    }

    /** Marks that the map fitted [runKey] so rotations/re-renders do not refit over user pans. */
    fun markRunFitted(runKey: String) {
        val current = mutableRunState.value ?: return
        if (current.mapKey == runKey && current.fittedRunKey != runKey) {
            mutableRunState.value = current.copy(fittedRunKey = runKey)
        }
    }

    /** Marks that the map handled the focus move for [tapCount]. */
    fun markRunFocusMoved(tapCount: Int) {
        val current = mutableRunState.value ?: return
        if (current.focusedStop?.tapCount == tapCount && current.focusedMovedForTap != tapCount) {
            mutableRunState.value = current.copy(focusedMovedForTap = tapCount)
        }
    }

    /** Closes the currently open departure run without touching the open stop's departures board. */
    fun closeRun() {
        runSelectionSeq++
        runFetchJob?.cancel()
        runFetchJob = null
        runRefreshJob?.cancel()
        runRefreshJob = null
        mutableRunState.value = null
        mutableRowNotice.value = null
    }

    private suspend fun runRefreshLoop(
        key: Any?,
        initialDelay: kotlin.time.Duration?,
    ) {
        val loopJob = currentCoroutineContext()[Job]
        if (initialDelay != null) {
            delay(initialDelay)
            mutableState.subscriptionCount.first { it > 0 }
        }
        while (true) {
            val requestedStop = activeStop ?: return
            val stopKey = requestedStop.cacheKey()
            val answer =
                try {
                    fetchingJob = loopJob
                    fetchingStop = requestedStop
                    source.from(requestedStop)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    // Not a server's failure (the fallback takes those, e.g. the list could not
                    // be read): asked again at the next opening, the app goes on.
                    cached.remove(stopKey)
                    mutableState.value = mutableState.value?.copy(loading = false, notUpdated = NotUpdated.Unreachable)
                    return
                } finally {
                    if (loopJob != null && fetchingJob === loopJob) {
                        fetchingJob = null
                        fetchingStop = null
                    }
                }
            currentCoroutineContext().ensureActive()
            val currentStop = activeStop ?: requestedStop
            val currentKey = currentStop.cacheKey()
            val before = mutableState.value
            val shown = before?.board
            when {
                answer is DeparturesAnswer.Found && (answer.board != null || shown == null) -> {
                    val modes = before?.modes.orEmpty() + answer.board.vehicleModes()
                    val next = DeparturesState(currentStop, answer.board, loading = false, modes = modes)
                    mutableState.value = next
                    putCache(currentKey, CachedBoard(key, clock.now(), next))
                    health?.recovered(ServicePart.Departures)
                    syncPassListRunFromBoard(currentStop, answer)
                    // A place with no stop in the timetable stays without one.
                    if (answer.board == null) return
                }

                // A server that has no stop for a place whose departures were shown (one further
                // down the list, or a moment's empty answer) is not believed over the ones shown;
                // it answered, so an outage named before is over.
                answer is DeparturesAnswer.Found -> {
                    cached.remove(currentKey)
                    mutableState.value = mutableState.value?.copy(loading = false, notUpdated = NotUpdated.NoStop)
                    health?.recovered(ServicePart.Departures)
                    syncPassListRunFromBoard(currentStop, answer)
                }

                else -> {
                    cached.remove(currentKey)
                    mutableState.value = mutableState.value?.copy(loading = false, notUpdated = NotUpdated.Unreachable)
                    health?.failed(ServicePart.Departures)
                    syncPassListRunFromBoard(currentStop, answer)
                }
            }
            delay(REFRESH)
            // Asked again only while someone looks: not while the app is in the background or
            // the map is off screen (Settings), whose collectors stop.
            mutableState.subscriptionCount.first { it > 0 }
        }
    }

    private fun putCache(
        key: StopCacheKey,
        entry: CachedBoard,
    ) {
        cached.remove(key)
        cached[key] = entry
        while (cached.size > MAX_CACHED_BOARDS) {
            val oldest = cached.keys.firstOrNull() ?: break
            cached.remove(oldest)
        }
    }

    private fun syncPassListRunFromBoard(
        stop: TransitStop,
        answer: DeparturesAnswer,
    ) {
        val nowRun = mutableRunState.value ?: return
        if (nowRun.tripId != null || !nowRun.hostStop.samePlace(stop)) return
        val hasLeft = clock.now().epochSeconds.floorDiv(60) > nowRun.departure.expected.floorDiv(60)
        val freshBoard = (answer as? DeparturesAnswer.Found)?.board
        val freshDep =
            freshBoard
                ?.departures
                ?.firstOrNull {
                    it.line == nowRun.departure.line &&
                        it.to == nowRun.departure.to &&
                        it.planned == nowRun.departure.planned
                }
        val freshLeg =
            if (freshBoard != null && freshDep != null && freshDep.passList.size >= 2) {
                passListToTransitLeg(freshDep)
            } else {
                null
            }
        if (freshBoard != null && freshLeg != null && freshDep != null) {
            val firstTime = freshLeg.from.plannedTime ?: Instant.fromEpochSeconds(freshDep.planned)
            val lastTime = freshLeg.to.plannedArrivalTime ?: freshLeg.to.plannedTime ?: firstTime
            mutableRunState.value =
                nowRun.copy(
                    hostBoard = freshBoard,
                    departure = freshDep,
                    itinerary =
                        nowRun.itinerary.copy(
                            startTime = firstTime,
                            endTime = lastTime,
                            durationSeconds = freshLeg.durationSeconds,
                            legs = listOf(freshLeg),
                        ),
                    leg = freshLeg,
                    boardStopIndex = findBoardStopIndex(freshLeg.allStops(), nowRun.hostStop, freshBoard, freshDep),
                    notUpdated = false,
                )
        } else {
            mutableRunState.value = nowRun.copy(notUpdated = !hasLeft)
        }
    }

    /** Closes the open departures board without touching an open vehicle run. */
    fun closeBoard() {
        job?.cancel()
        job = null
        activeStop = null
        fetchingJob = null
        fetchingStop = null
        mutableState.value = null
    }

    fun close() {
        closeBoard()
        closeRun()
    }

    private data class StopCacheKey(
        val name: String?,
        val point: GeoPoint,
    )

    private fun TransitStop.cacheKey(): StopCacheKey = StopCacheKey(name, point)

    private data class CachedBoard(
        val key: Any?,
        val fetchedAt: Instant,
        val state: DeparturesState,
    )

    companion object {
        /** How often an open stop's departures are asked again. */
        val REFRESH = 60.seconds
        private const val MAX_CACHED_BOARDS = 16
    }
}

/**
 * The departures a stop's page lists at [nowSeconds]: those not yet gone (one leaving in this minute
 * of the clock stays, as its "Now" does), in the order they leave, at most [MAX_DEPARTURES_SHOWN].
 */
fun shownDepartures(
    board: StopBoard,
    nowSeconds: Long,
): List<Departure> =
    board.departures
        .filter { it.expected.floorDiv(60) >= nowSeconds.floorDiv(60) }
        .sortedBy { it.expected }
        .take(MAX_DEPARTURES_SHOWN)

/** At most this many departures on a stop's page: a busy station's next quarter of an hour. */
const val MAX_DEPARTURES_SHOWN = 6

/** Asked for more than shown, so the list stays full for a few minutes between two questions. */
private const val DEPARTURES_ASKED = 12

/** A stop the timetable names as the place may lie this far from the map's point (a large station's middle). */
private const val NAMED_STOP_M = 300.0

/** A stop named otherwise is the place only this near (a platform's point beside the stop's). */
private const val NEAREST_STOP_M = 50.0

private const val MOTIS_SEARCH_M = 350.0
private const val BOARD_STOP_MATCH_M = 350.0
private const val BOARD_TIME_WINDOW_SEC = 120L
private const val METRES_PER_DEGREE = 111_132.0
private const val MIN_COS_LAT = 0.1
