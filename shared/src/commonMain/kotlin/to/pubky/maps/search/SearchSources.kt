package to.pubky.maps.search

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.OfflineModeGate
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.ResponseSizeLimit
import to.pubky.maps.net.getLimited
import to.pubky.maps.net.isOfflineMode
import to.pubky.maps.net.postLimited
import to.pubky.maps.net.readLimitedText
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.GeoBox
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** What one source answered for one search. */
sealed interface SourceAnswer<out T> {
    /** [server] answered with [value]. */
    data class Answered<T>(
        val value: T,
        val server: String,
    ) : SourceAnswer<T>

    /** No server of the list answered usably. */
    data object Unreachable : SourceAnswer<Nothing>
}

/**
 * The two online sources of search, each asked through its server list: for places near the area's
 * centre, or with [within] only for those inside that box (the map in view, [SearchArea.viewToAsk]).
 */
interface PlaceSearch {
    suspend fun photon(
        query: String,
        area: SearchArea,
        within: GeoBox? = null,
    ): SourceAnswer<List<PhotonPlace>>

    suspend fun pinakes(
        query: String,
        area: SearchArea,
        viewer: String?,
        within: GeoBox? = null,
        filters: SearchFilters = SearchFilters(),
    ): SourceAnswer<PinakesAnswer>

    /** Queries Overpass for a typed or grid-selected category around [area]. */
    suspend fun overpassCategory(
        category: SearchCategory,
        area: SearchArea,
    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable

    /** Queries Overpass for [category] in near-to-far [bands] inside [box]. */
    suspend fun overpassCorridor(
        category: SearchCategory,
        bands: List<CorridorBand>,
        box: GeoBox,
        centre: GeoPoint,
    ): SourceAnswer<List<OfflinePlace>> =
        overpassCategory(
            category,
            SearchArea(
                centre = centre,
                zoom = 13.0,
                halfDiagonalMeters =
                    maxOf(
                        (bands.maxOfOrNull { it.radiusMeters } ?: 0).toDouble(),
                        distanceMeters(centre, GeoPoint(box.north, box.east)),
                    ),
                view = box,
            ),
        )

    /** Clears transient Overpass error cooldowns on user search (429 limits stay). */
    suspend fun resetOverpassErrors() {}
}

/** A server answered, but not with a usable answer. */
class SearchHttpException(
    val status: Int,
    val retryAfter: Duration?,
) : Exception("HTTP $status")

/**
 * Photon and Pinakes over HTTP. Each asks the servers of its list in order ([photonServers] and
 * [pinakesServers] are read at every search, so a settings change applies to the next one) and
 * moves to the next server when one fails: no connection, a timeout, an error status or an answer it
 * cannot read. A server that answered 429 (too many requests) is skipped until its Retry-After has
 * passed (60 s when it gave none, at most 10 min). A search for events ([isEventSearch]) asks Pinakes
 * for the events of the area ([pinakesEventsUrl]) and keeps those not over yet.
 */
class HttpPlaceSearch(
    private val client: HttpClient,
    private val photonServers: () -> List<String>,
    private val pinakesServers: () -> List<String>,
    /** The device language (ISO 639-1), for Photon's result language. */
    private val language: () -> String,
    private val clock: Clock = Clock.System,
    private val overpassServers: () -> List<String> = { emptyList() },
    private val overpassFallback: ServerFallback = ServerFallback(clock, backOffOnFailure = true),
    private val languagesFor: (SearchArea) -> List<String> = { area -> CountryLanguages.languagesForIfLoaded(area.centre, language()) },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : PlaceSearch {
    private val photonFallback = ServerFallback(clock)
    private val pinakesFallback = ServerFallback(clock)
    private val overpassCategorySearch = OverpassCategorySearch(client, overpassFallback, overpassServers, clock)

    override suspend fun overpassCategory(
        category: SearchCategory,
        area: SearchArea,
    ): SourceAnswer<List<OfflinePlace>> = overpassCategorySearch.search(category, area)

    override suspend fun overpassCorridor(
        category: SearchCategory,
        bands: List<CorridorBand>,
        box: GeoBox,
        centre: GeoPoint,
    ): SourceAnswer<List<OfflinePlace>> = overpassCategorySearch.searchCorridor(category, bands, box, centre)

    override suspend fun resetOverpassErrors() {
        overpassFallback.clearErrorCooldowns()
    }

    override suspend fun photon(
        query: String,
        area: SearchArea,
        within: GeoBox?,
    ): SourceAnswer<List<PhotonPlace>> =
        photonFallback.first(photonServers()) { server ->
            val json = getText(photonSearchUrl(server, query, area, photonLanguage(language()), within = within))
            withContext(Dispatchers.Default) { parsePhoton(json) }
        }

    override suspend fun pinakes(
        query: String,
        area: SearchArea,
        viewer: String?,
        within: GeoBox?,
        filters: SearchFilters,
    ): SourceAnswer<PinakesAnswer> {
        val tagSearch = parseTagSearch(query)
        val allTags = (tagSearch?.tags.orEmpty() + filters.tags).distinct().take(MAX_TAG_FILTERS)
        val text = if (tagSearch != null) tagSearch.text else query.trim().takeIf { !isEventSearch(it) }
        val eventsOnly = isEventSearch(query) || tagSearch?.eventsOnly == true || filters.type == SearchTypeFilter.Events
        if (eventsOnly) {
            return pinakesFallback.first(pinakesServers()) { server ->
                val json = getText(pinakesEventsUrl(server, area, within, tags = allTags, query = text, facet = TAG_FACET))
                val now = clock.now()
                withContext(Dispatchers.Default) {
                    val decoded = parsePinakesAnswer(json)
                    decoded.copy(items = decoded.items.filter { it.event?.upcomingAt(now) == true })
                }
            }
        }
        CategoryPresets.ensureLoaded(io)
        CountryLanguages.ensureLoaded(io)
        val category = text?.let { searchCategoryIfLoaded(it, languagesFor(area)) }
        val pinakesCategory = category?.takeIf { it.requiredFacts.isEmpty() }
        val hasTags = allTags.isNotEmpty()
        val type = if (filters.type == SearchTypeFilter.Places || !hasTags) "Place" else "Place,Event"
        val limit = if (hasTags) TAG_SEARCH_PER_ASK else RESULTS_PER_SOURCE
        return pinakesFallback.first(pinakesServers()) { server ->
            val now = clock.now()
            val decoded =
                if (pinakesCategory == null) {
                    val json =
                        getText(
                            pinakesSearchUrl(
                                server,
                                text.orEmpty(),
                                area,
                                viewer,
                                limit = limit,
                                within = within,
                                tags = allTags,
                                type = type,
                                facet = TAG_FACET,
                            ),
                        )
                    withContext(Dispatchers.Default) { parsePinakesAnswer(json) }
                } else {
                    pinakesCategory(server, pinakesCategory, area, viewer, within, allTags, type, limit)
                }
            if (hasTags && filters.type != SearchTypeFilter.Places) {
                decoded.copy(items = decoded.items.filter { it.event == null || it.event.upcomingAt(now) })
            } else {
                decoded
            }
        }
    }

    /**
     * Pinakes takes one category per search: a kind of several tags ("bar": bars and pubs) asks once
     * per tag, all of the same server, which answers for each or fails.
     */
    private suspend fun pinakesCategory(
        server: String,
        category: SearchCategory,
        area: SearchArea,
        viewer: String?,
        within: GeoBox?,
        tags: List<String>,
        type: String,
        limit: Int,
    ): PinakesAnswer {
        val answers =
            coroutineScope {
                category.tags
                    .map { tag ->
                        async {
                            val json =
                                getText(
                                    pinakesSearchUrl(
                                        server,
                                        "",
                                        area,
                                        viewer,
                                        limit = limit,
                                        within = within,
                                        category = tag,
                                        tags = tags,
                                        type = type,
                                        facet = TAG_FACET,
                                    ),
                                )
                            withContext(Dispatchers.Default) { parsePinakesAnswer(json) }
                        }
                    }.awaitAll()
            }
        return PinakesAnswer(
            items = mergeCategoryAnswers(answers.map { it.items }),
            tagFacets = mergeTagFacets(answers.map { it.tagFacets }),
        )
    }

    private companion object {
        const val TAG_FACET = "tags"
    }

    private suspend fun getText(url: String): String = client.getSearchText(url, ResponseLimits.SEARCH_AND_PLACE_BYTES)
}

/** Throws [SearchHttpException] (with `Retry-After` if present) when this response is not 2xx. */
internal fun HttpResponse.throwIfNotSuccess() {
    if (status.isSuccess()) return
    val retryAfter =
        headers[HttpHeaders.RetryAfter]
            ?.trim()
            ?.toLongOrNull()
            ?.seconds
    throw SearchHttpException(status.value, retryAfter)
}

/** Reads this response's text up to [maxBytes], throwing [SearchHttpException] when not 2xx. */
internal suspend fun HttpResponse.readSearchTextOrThrow(maxBytes: Long): String {
    throwIfNotSuccess()
    return readLimitedText(maxBytes)
}

/** Streaming GET returning text up to [maxBytes], or throwing [SearchHttpException] when not 2xx. */
internal suspend fun HttpClient.getSearchText(
    url: String,
    maxBytes: Long,
    accept: String? = "application/json",
    block: HttpRequestBuilder.() -> Unit = {},
): String =
    getLimited(url, maxBytes, block = {
        accept?.let { header(HttpHeaders.Accept, it) }
        block()
    }) { response ->
        response.readSearchTextOrThrow(maxBytes)
    }

/** Streaming JSON POST returning text up to [maxBytes], or throwing [SearchHttpException] when not 2xx. */
internal suspend fun HttpClient.postSearchText(
    url: String,
    json: String,
    maxBytes: Long,
): String =
    postLimited(url, maxBytes, block = {
        header(HttpHeaders.Accept, "application/json")
        contentType(ContentType.Application.Json)
        setBody(json)
    }) { response ->
        response.readSearchTextOrThrow(maxBytes)
    }

/**
 * Photon's answers for the view and near it as one list: the view's, then the near ones it does not
 * hold (the same OSM element, or a piece of the same street, see [parsePhoton]); a place in both keeps
 * its better position.
 */
internal fun mergePhotonAnswers(
    inView: List<PhotonPlace>,
    near: List<PhotonPlace>,
): List<PhotonPlace> {
    val rows = inView.toMutableList()
    for (place in near) {
        val i = rows.indexOfFirst { it.samePlaceAs(place) }
        if (i < 0) rows += place else rows[i] = rows[i].copy(rank = minOf(rows[i].rank, place.rank))
    }
    return rows
}

private fun PhotonPlace.samePlaceAs(other: PhotonPlace): Boolean =
    when {
        osm != null && osm == other.osm -> {
            true
        }

        type == "street" && other.type == "street" && name != null && other.name != null -> {
            normalizeForMatch(name) == normalizeForMatch(other.name) && city == other.city
        }

        else -> {
            osm == null && other.osm == null && title == other.title && point == other.point
        }
    }

/** Pinakes' answers for the view and near it as one list: the view's, then the near cards it does not hold. */
internal fun mergePinakesAnswers(
    inView: List<PinakesPlace>,
    near: List<PinakesPlace>,
): List<PinakesPlace> {
    val rows = inView.toMutableList()
    for (card in near) {
        val i = rows.indexOfFirst { it.uri == card.uri }
        if (i < 0) rows += card else rows[i] = rows[i].copy(rank = minOf(rows[i].rank, card.rank))
    }
    return rows
}

/** Result of trying a single server through [ServerFallback.attempt]. */
sealed interface ServerAttempt<out T> {
    data class Answered<T>(
        val value: T,
    ) : ServerAttempt<T>

    /** Skipped because the server is cooling down after a 429 response. */
    data object Skipped : ServerAttempt<Nothing>

    /** The request failed (network error, timeout, HTTP error, or unreadable answer). */
    data object Failed : ServerAttempt<Nothing>
}

/**
 * Marker for an empty/unmapped regional Overpass response that should hand over to the next server
 * without triggering error backoff for the server.
 */
internal open class UnmappedRegionException(
    message: String,
) : Exception(message)

/**
 * Tries a list of servers in order. Remembers which servers asked to be left alone (HTTP 429) and,
 * when [backOffOnFailure] is true, backs off exponentially on server/network errors (5xx, timeouts,
 * cut-off responses) until they succeed or cooldown expires; shared by the requests of one source.
 */
class ServerFallback(
    private val clock: Clock = Clock.System,
    private val backOffOnFailure: Boolean = false,
    private val hasNetwork: () -> Boolean = { true },
) {
    private val mutex = Mutex()
    private val rateLimitUntil = HashMap<String, Instant>()
    private val errorCoolingUntil = HashMap<String, Instant>()
    private val consecutiveErrors = HashMap<String, Int>()

    suspend fun <T> first(
        servers: List<String>,
        fetch: suspend (server: String) -> T,
    ): SourceAnswer<T> {
        for (server in servers) {
            when (val result = attempt(server) { fetch(server) }) {
                is ServerAttempt.Answered -> {
                    return SourceAnswer.Answered(result.value, server)
                }

                ServerAttempt.Skipped, ServerAttempt.Failed -> {}
            }
        }
        return SourceAnswer.Unreachable
    }

    /** Tries [server] once unless it is cooling down after a 429 or (when [backOffOnFailure]) error. */
    suspend fun <T> attempt(
        server: String,
        fetch: suspend () -> T,
    ): ServerAttempt<T> {
        if (isCooling(server)) return ServerAttempt.Skipped
        return try {
            val value = fetch()
            clearFailure(server)
            ServerAttempt.Answered(value)
        } catch (e: CancellationException) {
            throw e
        } catch (_: UnmappedRegionException) {
            ServerAttempt.Failed
        } catch (e: SearchHttpException) {
            if (e.status == HttpStatusCode.TooManyRequests.value) {
                coolDownRateLimit(server, e.retryAfter ?: DEFAULT_COOL_DOWN)
            } else if (backOffOnFailure) {
                coolDownError(server)
            }
            ServerAttempt.Failed
        } catch (e: Exception) {
            // No connection, Offline mode, timeout, unreadable answer: the next server.
            // Do not penalize servers when Offline mode blocked the request or the phone has no network.
            if (backOffOnFailure && !e.isOfflineMode() && hasNetwork()) coolDownError(server)
            ServerAttempt.Failed
        }
    }

    /** Clears transient error cooldowns on explicit user retry while keeping explicit 429 Retry-After limits. */
    suspend fun clearErrorCooldowns() =
        mutex.withLock {
            errorCoolingUntil.clear()
            consecutiveErrors.clear()
        }

    /**
     * Earliest time any server in [servers] can be tried again when every one of them is currently
     * cooling down (from a `429 Retry-After` or, when [backOffOnFailure], an error backoff); null
     * when [servers] is empty or at least one server may be tried now.
     */
    suspend fun nextAttemptAt(servers: List<String>): Instant? =
        mutex.withLock {
            val distinct = servers.distinct()
            if (distinct.isEmpty()) return@withLock null
            val now = clock.now()
            var earliest: Instant? = null
            for (server in distinct) {
                val rateUntil =
                    rateLimitUntil[server]?.takeIf { now < it } ?: run {
                        rateLimitUntil.remove(server)
                        null
                    }
                val errUntil =
                    errorCoolingUntil[server]?.takeIf { now < it } ?: run {
                        errorCoolingUntil.remove(server)
                        null
                    }
                val until =
                    when {
                        rateUntil != null && errUntil != null -> if (rateUntil > errUntil) rateUntil else errUntil
                        else -> rateUntil ?: errUntil
                    } ?: return@withLock null
                if (earliest == null || until < earliest) earliest = until
            }
            earliest
        }

    private suspend fun isCooling(server: String): Boolean =
        mutex.withLock {
            val now = clock.now()
            val rateUntil = rateLimitUntil[server]
            if (rateUntil != null) {
                if (now < rateUntil) return@withLock true
                rateLimitUntil.remove(server)
            }
            val errUntil = errorCoolingUntil[server]
            if (errUntil != null) {
                if (now < errUntil) return@withLock true
                errorCoolingUntil.remove(server)
            }
            false
        }

    private suspend fun clearFailure(server: String) =
        mutex.withLock {
            rateLimitUntil.remove(server)
            errorCoolingUntil.remove(server)
            consecutiveErrors.remove(server)
        }

    private suspend fun coolDownRateLimit(
        server: String,
        duration: Duration,
    ) = mutex.withLock {
        rateLimitUntil[server] = clock.now() + duration.coerceIn(MIN_RATE_LIMIT_COOL_DOWN, MAX_COOL_DOWN)
    }

    private suspend fun coolDownError(server: String) =
        mutex.withLock {
            val count = (consecutiveErrors[server] ?: 0) + 1
            consecutiveErrors[server] = count
            val factor = 1 shl (count - 1).coerceAtMost(4)
            val delay = (INITIAL_ERROR_COOL_DOWN * factor).coerceAtMost(MAX_COOL_DOWN)
            errorCoolingUntil[server] = clock.now() + delay
        }

    private companion object {
        val MIN_RATE_LIMIT_COOL_DOWN = 1.seconds
        val DEFAULT_COOL_DOWN = 60.seconds
        val INITIAL_ERROR_COOL_DOWN = 30.seconds
        val MAX_COOL_DOWN = 600.seconds
    }
}

/** Timeouts of one search request: a search that takes longer is no use while typing. */
private const val CONNECT_TIMEOUT_MS = 5_000L
private const val REQUEST_TIMEOUT_MS = 8_000L

/**
 * The HTTP client of search: the platform engine, the app's User-Agent (`PubkyMaps/<version>`, as
 * Photon's and Pinakes' operators ask clients to identify themselves), short timeouts.
 */
fun searchHttpClient(appVersion: String): HttpClient =
    HttpClient(searchHttpEngine()) {
        expectSuccess = false
        install(OfflineModeGate)
        install(ResponseSizeLimit) { maxBytes = ResponseLimits.BULK_FEED_BYTES }
        install(UserAgent) { agent = searchUserAgent(appVersion) }
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
        }
    }

fun searchUserAgent(appVersion: String): String = "PubkyMaps/$appVersion"
