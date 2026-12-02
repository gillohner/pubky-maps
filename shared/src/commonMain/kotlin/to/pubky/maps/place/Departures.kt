package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.TRANSIT_TAGS
import to.pubky.maps.search.categoryOf
import to.pubky.maps.search.normalizeForMatch
import to.pubky.maps.search.placeKindOf
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.seconds

/** A public transport stop whose departures a place page shows: its name on the map and its point. */
data class TransitStop(
    val name: String?,
    val point: GeoPoint,
)

/** One departure from a stop, as the timetable gives it. */
data class Departure(
    /** The line as the stop's signs name it: "S2", "IR 36", "Tram 4", "Bus 31". */
    val line: String,
    /** Where it goes ("Zürich, Klusplatz"). */
    val to: String,
    /** When it leaves by the timetable, in seconds since 1970. */
    val planned: Long,
    /** How many minutes late it is expected to leave; null when there is no real-time data. */
    val delay: Int? = null,
    /** The platform or stand it leaves from (a changed one when the real-time data gives it); null when none is named. */
    val platform: String? = null,
) {
    /** When it is expected to leave: the timetable's time and the delay, in seconds since 1970. */
    val expected: Long get() = planned + (delay ?: 0).coerceAtLeast(0) * 60L
}

/** The departures of the stop the timetable matched to a place. */
data class StopBoard(
    /** The stop's name in the timetable ("Zürich, Bahnhofplatz/HB"). */
    val stop: String,
    val departures: List<Departure>,
)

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

/**
 * The Swiss Transport API (transport.opendata.ch, the national timetable and its real-time data from
 * opentransportdata.swiss) over HTTP: asks the servers of the list in order ([servers] is read at every
 * question) for the stops near the place, takes the one that is the place ([stationOf]) and asks the
 * same server for its next departures. A failing server (no connection, timeout, error status, an
 * answer it cannot read; a 429 is skipped until its Retry-After) hands over to the next.
 *
 * The stop each server matched is kept for the last stop asked, so its refreshes ask only for the
 * departures: one question a minute instead of two. A server whose departures question fails hands
 * over to the next and keeps its stop; one that does not know the kept stop (no station in its
 * answer) matches it again at once.
 */
class HttpTransportApi(
    private val client: HttpClient,
    private val servers: () -> List<String>,
) : Departures {
    private val fallback = ServerFallback()

    /** The stop each server matched to [MatchedStations.stop], the last stop asked. */
    @Volatile
    private var matched = MatchedStations(null, emptyMap())

    override suspend fun from(stop: TransitStop): DeparturesAnswer {
        if (matched.stop != stop) matched = MatchedStations(stop, emptyMap())
        return when (val answer = fallback.first(servers()) { server -> boardOf(server, stop) }) {
            is SourceAnswer.Answered -> DeparturesAnswer.Found(answer.value)
            SourceAnswer.Unreachable -> DeparturesAnswer.Unreachable
        }
    }

    /** [stop]'s departures from [server], by the stop it matched before or else by matching it now; null when it has none. */
    private suspend fun boardOf(
        server: String,
        stop: TransitStop,
    ): StopBoard? {
        val kept = matched.takeIf { it.stop == stop }?.byServer?.get(server)
        if (kept != null) {
            // A failure hands over to the next server and keeps the stop: matching again would find the same.
            val departures = stationboard(server, kept)
            // A station the server does not know (`"station": null`) is asked for by place again.
            if (departures.stop != null) return StopBoard(departures.stop, departures.departures)
            forget(stop, server)
        }
        val stations = withContext(Dispatchers.Default) { parseTransportStations(get(transportLocationsUrl(server, stop.point))) }
        val station = stationOf(stations, stop.name) ?: return null
        val departures = stationboard(server, station)
        // Kept only when its departures name it, so a refresh never asks three questions.
        if (departures.stop != null) {
            matched.takeIf { it.stop == stop }?.let { matched = it.copy(byServer = it.byServer + (server to station)) }
        }
        return StopBoard(departures.stop ?: station.name, departures.departures)
    }

    private suspend fun stationboard(
        server: String,
        station: TransportStation,
    ): StationboardAnswer = withContext(Dispatchers.Default) { parseStationboard(get(transportStationboardUrl(server, station.id))) }

    private fun forget(
        stop: TransitStop,
        server: String,
    ) {
        matched.takeIf { it.stop == stop }?.let { matched = it.copy(byServer = it.byServer - server) }
    }

    private data class MatchedStations(
        val stop: TransitStop?,
        val byServer: Map<String, TransportStation>,
    )

    private suspend fun get(url: String): String {
        val response = client.get(url)
        if (!response.status.isSuccess()) {
            val retryAfter = response.headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()
            throw SearchHttpException(response.status.value, retryAfter?.seconds)
        }
        return response.bodyAsText()
    }
}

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
                "stationboard/category",
                "stationboard/number",
                "stationboard/to",
                "stationboard/stop/departureTimestamp",
                "stationboard/stop/delay",
                "stationboard/stop/platform",
                "stationboard/stop/prognosis/platform",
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

/** What a `/v1/stationboard` answer holds: the stop's name and its departures in the answer's order. */
data class StationboardAnswer(
    val stop: String?,
    val departures: List<Departure>,
)

/** Reads the Transport API's `/v1/stationboard` answer, leaving out a departure without a time or a destination. */
fun parseStationboard(json: String): StationboardAnswer {
    val root = TransportJson.parseToJsonElement(json).jsonObject
    val board = root["stationboard"]?.jsonArray ?: throw IllegalArgumentException("Not a Transport API stationboard answer")
    val departures =
        board.mapNotNull { element ->
            val journey = element as? JsonObject ?: return@mapNotNull null
            val stop = journey["stop"] as? JsonObject ?: return@mapNotNull null
            val planned = (stop["departureTimestamp"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val to = journey.string("to")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val platform =
                ((stop["prognosis"] as? JsonObject)?.string("platform") ?: stop.string("platform"))?.trim()?.takeIf { it.isNotEmpty() }
            Departure(
                line = lineName(journey.string("category"), journey.string("number")),
                to = to,
                planned = planned,
                delay = (stop["delay"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull(),
                platform = platform,
            )
        }
    return StationboardAnswer((root["station"] as? JsonObject)?.string("name")?.trim()?.takeIf { it.isNotEmpty() }, departures)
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

/** What the map and search call a stop's kind, from the same tags [placeKindOf] counts as transit. */
private val TRANSIT_CATEGORIES: Set<String> =
    (
        TRANSIT_TAGS.filterKeys { it != "aeroway" }.flatMap { (key, values) -> values.map { key to it } } +
            listOf("station", "stop_position", "platform", "stop_area").map { "public_transport" to it }
    ).mapNotNull { (key, value) -> categoryOf(key, value, photonType = null) }.toSet()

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
)

/** Why a stop's departures were not updated. */
enum class NotUpdated {
    /** No server of the list answered (or the question could not be asked). */
    Unreachable,

    /** A server answered with no stop for the place, while its departures were shown. */
    NoStop,
}

/**
 * The departures of the open stop, for the life of the process (a rotation keeps them): [open] asks
 * [source] for a stop and asks again every [REFRESH] while it stays open and its [state] is collected
 * (the screen is on and shows the map), as the timetable's real-time data changes (the API asks apps to
 * cache what they can; it updates its delays every 30 s); a refresh missed meanwhile is asked as soon
 * as it is collected again. Every server failing marks [ServicePart.Departures] in [health] and keeps
 * the departures shown; an answer clears it. A stop opened again after a failure is asked at once.
 */
class DeparturesController(
    private val source: Departures,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
) {
    private val mutableState = MutableStateFlow<DeparturesState?>(null)
    val state: StateFlow<DeparturesState?> = mutableState.asStateFlow()

    private var job: Job? = null

    /** Shows the departures of [stop]; null closes them. */
    fun open(stop: TransitStop?) {
        if (stop == null) return close()
        val current = mutableState.value
        if (current?.stop == stop && current.notUpdated == null) return
        job?.cancel()
        // The same stop renamed (its card came with the timetable's spelling) keeps its departures while asked again.
        mutableState.value = current?.takeIf { it.stop.point == stop.point }?.copy(stop = stop) ?: DeparturesState(stop)
        job =
            scope.launch {
                while (true) {
                    val answer =
                        try {
                            source.from(stop)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Not a server's failure (the fallback takes those, e.g. the list could not
                            // be read): asked again at the next opening, the app goes on.
                            mutableState.value = mutableState.value?.copy(loading = false, notUpdated = NotUpdated.Unreachable)
                            return@launch
                        }
                    val shown = mutableState.value?.board
                    when {
                        answer is DeparturesAnswer.Found && (answer.board != null || shown == null) -> {
                            mutableState.value = DeparturesState(stop, answer.board, loading = false)
                            health?.recovered(ServicePart.Departures)
                            // A place with no stop in the timetable stays without one.
                            if (answer.board == null) return@launch
                        }

                        // A server that has no stop for a place whose departures were shown (one further
                        // down the list, or a moment's empty answer) is not believed over the ones shown;
                        // it answered, so an outage named before is over.
                        answer is DeparturesAnswer.Found -> {
                            mutableState.value = mutableState.value?.copy(loading = false, notUpdated = NotUpdated.NoStop)
                            health?.recovered(ServicePart.Departures)
                        }

                        else -> {
                            mutableState.value = mutableState.value?.copy(loading = false, notUpdated = NotUpdated.Unreachable)
                            health?.failed(ServicePart.Departures)
                        }
                    }
                    delay(REFRESH)
                    // Asked again only while someone looks: not while the app is in the background or
                    // the map is off screen (Settings), whose collectors stop.
                    mutableState.subscriptionCount.first { it > 0 }
                }
            }
    }

    fun close() {
        job?.cancel()
        job = null
        mutableState.value = null
    }

    companion object {
        /** How often an open stop's departures are asked again. */
        val REFRESH = 60.seconds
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
