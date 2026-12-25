package to.pubky.maps.routing

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.OfflineModeGate
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.searchHttpEngine
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Plans public transport trips between two points and optionally loads the full run of one trip. */
fun interface TransitRouting {
    suspend fun plan(
        from: GeoPoint,
        to: GeoPoint,
        time: TransitTimeChoice,
        pageCursor: String?,
    ): TransitPlanAnswer

    suspend fun plan(
        from: GeoPoint,
        to: GeoPoint,
        time: TransitTimeChoice,
        pageCursor: String?,
        bypassCache: Boolean,
    ): TransitPlanAnswer = plan(from, to, time, pageCursor)

    suspend fun trip(
        tripId: String,
        preferredServer: String? = null,
    ): TransitTripRunAnswer = TransitTripRunAnswer.Unreachable

    suspend fun trip(
        tripId: String,
        preferredServer: String?,
        bypassCache: Boolean,
    ): TransitTripRunAnswer = trip(tripId, preferredServer)
}

/**
 * MOTIS 2 (`/api/v5/plan`) over HTTP, with optional Swiss occupancy/delay enrichment via
 * Opendata.ch (`/v1/connections`) when both endpoints lie in Switzerland.
 *
 * Respects Transitous' usage policy:
 * - Contact `User-Agent` (`PubkyMaps/<version> (+https://github.com/gillohner/pubky-maps)`).
 * - Asks once per search, never while typing or panning.
 * - Caches successful plans in memory for [cacheTtl] (2 min) so switching mode tabs or reopening
 *   the same place does not re-query the server.
 */
class HttpTransitRouting(
    private val client: HttpClient,
    private val servers: () -> List<String>,
    private val swissServers: () -> List<String> = { emptyList() },
    private val clock: Clock = Clock.System,
    private val cacheTtl: Duration = 120.seconds,
    private val offlineMode: () -> Boolean = { OfflineMode.on },
) : TransitRouting {
    private val fallback = ServerFallback(clock)
    private val cacheMutex = Mutex()
    private val cache = LinkedHashMap<CacheKey, CachedPlan>()
    private val tripCache = LinkedHashMap<TripCacheKey, CachedTripRun>()

    override suspend fun plan(
        from: GeoPoint,
        to: GeoPoint,
        time: TransitTimeChoice,
        pageCursor: String?,
    ): TransitPlanAnswer = plan(from, to, time, pageCursor, bypassCache = false)

    override suspend fun plan(
        from: GeoPoint,
        to: GeoPoint,
        time: TransitTimeChoice,
        pageCursor: String?,
        bypassCache: Boolean,
    ): TransitPlanAnswer {
        if (offlineMode()) return TransitPlanAnswer.Unreachable
        val serverList = servers()
        if (serverList.isEmpty()) return TransitPlanAnswer.Unreachable
        val now = clock.now()
        val key = cacheKey(from, to, time, pageCursor, serverList)
        if (!bypassCache) {
            cacheMutex.withLock {
                val hit = cache[key]
                if (hit != null && now - hit.storedAt < cacheTtl) {
                    return hit.answer
                }
            }
        }
        val answer = fetchPlan(from, to, time, pageCursor, serverList)
        if (answer is TransitPlanAnswer.Found || answer is TransitPlanAnswer.NoTrips) {
            cacheMutex.withLock {
                if (!cache.containsKey(key) && cache.size >= MAX_CACHED_PLANS) {
                    val oldest = cache.keys.firstOrNull()
                    if (oldest != null) cache.remove(oldest)
                }
                cache[key] = CachedPlan(now, answer)
            }
        }
        return answer
    }

    override suspend fun trip(
        tripId: String,
        preferredServer: String?,
    ): TransitTripRunAnswer = trip(tripId, preferredServer, bypassCache = false)

    override suspend fun trip(
        tripId: String,
        preferredServer: String?,
        bypassCache: Boolean,
    ): TransitTripRunAnswer {
        if (offlineMode()) return TransitTripRunAnswer.Unreachable
        val cleanId = tripId.trim()
        if (cleanId.isEmpty()) return TransitTripRunAnswer.NotFound
        val serverList = servers()
        if (serverList.isEmpty()) return TransitTripRunAnswer.Unreachable
        val orderedServers =
            if (preferredServer != null && preferredServer in serverList) {
                listOf(preferredServer) + serverList.filter { it != preferredServer }
            } else {
                serverList
            }
        val now = clock.now()
        val key = TripCacheKey(cleanId, serverList)
        if (!bypassCache) {
            cacheMutex.withLock {
                val hit = tripCache[key]
                if (hit != null && now - hit.storedAt < cacheTtl) {
                    return hit.answer
                }
            }
        }
        val answer =
            when (
                val fetched =
                    fallback.first(orderedServers) { server ->
                        val response =
                            client.get(motisTripUrl(server, cleanId)) {
                                header(HttpHeaders.Accept, "application/json")
                            }
                        if (response.status.value == 404) {
                            return@first null
                        }
                        if (!response.status.isSuccess()) {
                            val retryAfter =
                                response.headers[HttpHeaders.RetryAfter]
                                    ?.trim()
                                    ?.toLongOrNull()
                                    ?.seconds
                            throw SearchHttpException(response.status.value, retryAfter)
                        }
                        val body = response.bodyAsText()
                        withContext(Dispatchers.Default) { parseMotisTrip(body, cleanId, server) }
                    }
            ) {
                is SourceAnswer.Answered -> fetched.value?.let(TransitTripRunAnswer::Found) ?: TransitTripRunAnswer.NotFound
                SourceAnswer.Unreachable -> TransitTripRunAnswer.Unreachable
            }
        if (answer is TransitTripRunAnswer.Found || answer is TransitTripRunAnswer.NotFound) {
            cacheMutex.withLock {
                if (!tripCache.containsKey(key) && tripCache.size >= MAX_CACHED_TRIPS) {
                    val oldest = tripCache.keys.firstOrNull()
                    if (oldest != null) tripCache.remove(oldest)
                }
                tripCache[key] = CachedTripRun(now, answer)
            }
        }
        return answer
    }

    private suspend fun fetchPlan(
        from: GeoPoint,
        to: GeoPoint,
        time: TransitTimeChoice,
        pageCursor: String?,
        serverList: List<String>,
    ): TransitPlanAnswer =
        coroutineScope {
            val swissJob =
                if (pageCursor == null && isInSwissTransitBox(from) && isInSwissTransitBox(to)) {
                    async { fetchSwissConnections(from, to, time) }
                } else {
                    null
                }
            val answer =
                fallback.first(serverList) { server ->
                    val url = motisPlanUrl(server, from, to, time, pageCursor)
                    val response =
                        client.get(url) {
                            header(HttpHeaders.Accept, "application/json")
                        }
                    if (!response.status.isSuccess()) {
                        val retryAfter =
                            response.headers[HttpHeaders.RetryAfter]
                                ?.trim()
                                ?.toLongOrNull()
                                ?.seconds
                        throw SearchHttpException(response.status.value, retryAfter)
                    }
                    val body = response.bodyAsText()
                    withContext(Dispatchers.Default) { parseMotisPlan(body, server) }
                }
            val plan =
                when (answer) {
                    is SourceAnswer.Answered -> {
                        answer.value
                    }

                    SourceAnswer.Unreachable -> {
                        swissJob?.cancel()
                        return@coroutineScope TransitPlanAnswer.Unreachable
                    }
                }
            if (plan.itineraries.isEmpty()) {
                swissJob?.cancel()
                return@coroutineScope TransitPlanAnswer.NoTrips
            }
            val swiss =
                try {
                    swissJob?.await().orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    emptyList()
                }
            val enriched = withContext(Dispatchers.Default) { enrichWithSwissConnections(plan, swiss) }
            TransitPlanAnswer.Found(enriched)
        }

    private suspend fun fetchSwissConnections(
        from: GeoPoint,
        to: GeoPoint,
        time: TransitTimeChoice,
    ): List<SwissConnection> {
        val candidates =
            swissServers().filter { url ->
                val host = ServerUrl.hostOf(url)?.lowercase()
                host != null && host != TRANSITOUS_HOST
            }
        if (candidates.isEmpty()) return emptyList()
        for (server in candidates) {
            val parsed =
                try {
                    val response =
                        client.get(swissConnectionsUrl(server, from, to, time)) {
                            header(HttpHeaders.Accept, "application/json")
                        }
                    if (!response.status.isSuccess()) {
                        null
                    } else {
                        val body = response.bodyAsText()
                        withContext(Dispatchers.Default) { parseSwissConnections(body) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            if (parsed != null) return parsed
        }
        return emptyList()
    }

    private fun cacheKey(
        from: GeoPoint,
        to: GeoPoint,
        time: TransitTimeChoice,
        pageCursor: String?,
        serverList: List<String>,
    ): CacheKey {
        // Explicit times bucket by minute; "Depart now" omits wall-clock time so the 2-min cache TTL holds across minute rollovers.
        val bucket = time.at?.epochSeconds?.floorDiv(60)
        return CacheKey(
            fromLat = (from.lat * 10_000).roundToInt(),
            fromLon = (from.lon * 10_000).roundToInt(),
            toLat = (to.lat * 10_000).roundToInt(),
            toLon = (to.lon * 10_000).roundToInt(),
            mode = time.mode,
            minuteBucket = bucket,
            pageCursor = pageCursor,
            servers = serverList,
        )
    }

    private data class CacheKey(
        val fromLat: Int,
        val fromLon: Int,
        val toLat: Int,
        val toLon: Int,
        val mode: TransitTimeMode,
        val minuteBucket: Long?,
        val pageCursor: String?,
        val servers: List<String>,
    )

    private data class CachedPlan(
        val storedAt: Instant,
        val answer: TransitPlanAnswer,
    )

    private data class TripCacheKey(
        val tripId: String,
        val servers: List<String>,
    )

    private data class CachedTripRun(
        val storedAt: Instant,
        val answer: TransitTripRunAnswer,
    )

    private companion object {
        const val MAX_CACHED_PLANS = 20
        const val MAX_CACHED_TRIPS = 32
        const val TRANSITOUS_HOST = "api.transitous.org"
    }
}

/** Builds a MOTIS 2 `/api/v5/trip` URL for the full vehicle run of [tripId]. */
fun motisTripUrl(
    server: String,
    tripId: String,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("api", "v5", "trip")
            parameters.append("tripId", tripId)
        }.buildString()

/** Builds a MOTIS 2 `/api/v5/plan` URL. */
fun motisPlanUrl(
    server: String,
    from: GeoPoint,
    to: GeoPoint,
    time: TransitTimeChoice = TransitTimeChoice(),
    pageCursor: String? = null,
    numItineraries: Int = DEFAULT_TRANSIT_ITINERARIES,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("api", "v5", "plan")
            parameters.append("fromPlace", "${from.lat},${from.lon}")
            parameters.append("toPlace", "${to.lat},${to.lon}")
            parameters.append("numItineraries", "$numItineraries")
            time.at?.let { parameters.append("time", it.toString()) }
            if (time.mode == TransitTimeMode.ArriveBy) parameters.append("arriveBy", "true")
            pageCursor?.let { parameters.append("pageCursor", it) }
        }.buildString()

/** Builds an Opendata.ch `/v1/connections` URL asking only for occupancy, platforms, delays and section times. */
fun swissConnectionsUrl(
    server: String,
    from: GeoPoint,
    to: GeoPoint,
    time: TransitTimeChoice = TransitTimeChoice(),
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("v1", "connections")
            parameters.append("from", "${from.lat},${from.lon}")
            parameters.append("to", "${to.lat},${to.lon}")
            parameters.append("limit", "6")
            time.at?.let { instant ->
                val dt = instant.toLocalDateTime(TimeZone.of("Europe/Zurich"))
                val date =
                    "${dt.year.toString().padStart(4, '0')}-" +
                        "${dt.month.number.toString().padStart(2, '0')}-" +
                        dt.day.toString().padStart(2, '0')
                val clock = "${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}"
                parameters.append("date", date)
                parameters.append("time", clock)
                if (time.mode == TransitTimeMode.ArriveBy) parameters.append("isArrivalTime", "1")
            }
            listOf(
                "connections/from/departureTimestamp",
                "connections/to/arrivalTimestamp",
                "connections/capacity1st",
                "connections/capacity2nd",
                "connections/sections/journey/category",
                "connections/sections/journey/number",
                "connections/sections/departure/departureTimestamp",
                "connections/sections/departure/delay",
                "connections/sections/departure/platform",
                "connections/sections/departure/prognosis/platform",
                "connections/sections/departure/prognosis/capacity1st",
                "connections/sections/departure/prognosis/capacity2nd",
                "connections/sections/arrival/platform",
                "connections/sections/arrival/prognosis/platform",
            ).forEach { parameters.append("fields[]", it) }
        }.buildString()

/** Contact User-Agent required by Transitous' usage policy. */
fun transitUserAgent(appVersion: String): String = "PubkyMaps/${appVersion.trim().ifEmpty { "0.0" }} (+${ServerDefaults.APP_SOURCE_URL})"

private const val DEFAULT_TRANSIT_ITINERARIES = 5
private const val TRANSIT_CONNECT_TIMEOUT_MS = 5_000L
private const val TRANSIT_REQUEST_TIMEOUT_MS = 15_000L

/** HTTP client for public transport routing with contact User-Agent and OfflineModeGate. */
fun transitHttpClient(appVersion: String): HttpClient =
    HttpClient(searchHttpEngine()) {
        expectSuccess = false
        install(OfflineModeGate)
        install(UserAgent) { agent = transitUserAgent(appVersion) }
        install(HttpTimeout) {
            connectTimeoutMillis = TRANSIT_CONNECT_TIMEOUT_MS
            requestTimeoutMillis = TRANSIT_REQUEST_TIMEOUT_MS
        }
    }
