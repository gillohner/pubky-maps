package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.use
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.getLimited
import to.pubky.maps.net.readLimitedBytes
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.throwIfNotSuccess
import kotlin.concurrent.Volatile
import kotlin.time.Clock

private const val NDW_DEFAULT_FILE = "charging_point_locations.geojson.gz"
private const val CACHE_DATA_FILE = "ndw-chargers.geojson.gz"
private const val CACHE_META_FILE = "ndw-chargers.meta.json"
private const val REFRESH_TTL_MS: Long = 5L * 60L * 1000L
private const val METERED_REFRESH_TTL_MS: Long = 15L * 60L * 1000L
private const val FAILURE_COOLDOWN_MS: Long = 2L * 60L * 1000L
private const val FETCH_TIMEOUT_MS: Long = 60_000L

private val SUPPORTED_CHARGER_STATUS_COUNTRIES = setOf("NL")

/** Result of loading the live charger index for an area or route. */
data class ChargerStatusLoadResult(
    val index: ChargerStatusIndex? = null,
    /** True when the area is in a supported country and no cached or live data could be loaded online. */
    val failed: Boolean = false,
)

/** Lookup surface used by Search, AlongRouteSearch, and PlacePageController. */
interface ChargerStatusLookup {
    /** True when [area] touches a country with a live charger status feed (`"NL"`). */
    suspend fun touchesSupportedCountry(area: SearchArea): Boolean

    /** True when any point in [points] lies in a country with a live charger status feed (`"NL"`). */
    suspend fun touchesSupportedCountry(points: List<GeoPoint>): Boolean

    /** Loads the live charger index when [area] touches a supported country without sending phone coordinates. */
    suspend fun loadIndexForArea(area: SearchArea): ChargerStatusLoadResult

    /** Loads the live charger index when [points] touch a supported country without sending phone coordinates. */
    suspend fun loadIndexForPoints(points: List<GeoPoint>): ChargerStatusLoadResult

    /** Looks up live status for an opened EV charging station or [PlaceSource.ChargerStatus] pin. */
    suspend fun lookupForPlace(
        place: PlaceRef,
        facts: Map<String, String>? = null,
    ): LiveChargerStatus?
}

/** Result of requesting a live charger status feed from a server. */
sealed interface ChargerFeedResponse {
    data class Body(
        val bytes: ByteArray,
        val server: ServerEntry,
        val etag: String? = null,
        val lastModified: String? = null,
    ) : ChargerFeedResponse

    data class NotModified(
        val server: ServerEntry,
        val etag: String? = null,
        val lastModified: String? = null,
    ) : ChargerFeedResponse
}

/** Network source for a live charger status feed. */
interface ChargerStatusSource {
    suspend fun fetchFeed(
        servers: List<ServerEntry>,
        etag: String? = null,
        lastModified: String? = null,
    ): SourceAnswer<ChargerFeedResponse>
}

/** Disk cache metadata kept beside the gzipped charger feed. */
@Serializable
data class ChargerStatusCacheMeta(
    val fetchedAtMs: Long,
    val serverUrl: String,
    val sourceName: String,
    val sourceUrl: String,
    val etag: String? = null,
    val lastModified: String? = null,
)

/** Disk cache under `noBackupFilesDir/charger-status/`. */
interface ChargerStatusDiskCache {
    fun readMeta(): ChargerStatusCacheMeta?

    fun readFeedBytes(): ByteArray?

    fun write(
        bytes: ByteArray,
        meta: ChargerStatusCacheMeta,
    )

    fun writeMeta(meta: ChargerStatusCacheMeta)
}

/** Resolves the download URL for a [Service.ChargerStatus] [serverUrl]. */
internal fun chargerStatusFeedUrl(serverUrl: String): String {
    val trimmed = serverUrl.trimEnd('/')
    val path = trimmed.substringBefore('#').substringBefore('?').trimEnd('/')
    return if (
        path.endsWith(".gz", ignoreCase = true) ||
        path.endsWith(".geojson", ignoreCase = true) ||
        path.endsWith(".json", ignoreCase = true)
    ) {
        trimmed
    } else {
        URLBuilder(trimmed)
            .apply { appendPathSegments(NDW_DEFAULT_FILE) }
            .buildString()
    }
}

/** HTTP implementation of [ChargerStatusSource] using [ServerFallback] across `Service.ChargerStatus`. */
class HttpChargerStatusSource(
    private val client: HttpClient,
    private val fallback: ServerFallback = ServerFallback(backOffOnFailure = true),
) : ChargerStatusSource {
    override suspend fun fetchFeed(
        servers: List<ServerEntry>,
        etag: String?,
        lastModified: String?,
    ): SourceAnswer<ChargerFeedResponse> {
        val byUrl = LinkedHashMap<String, ServerEntry>(servers.size)
        val urls =
            servers.map { entry ->
                val url = chargerStatusFeedUrl(entry.url)
                byUrl[url] = entry
                url
            }
        return fallback.first(urls) { url ->
            val entry = byUrl[url] ?: ServerEntry(url, url)
            client.getLimited(url, ResponseLimits.BULK_FEED_BYTES, {
                timeout { requestTimeoutMillis = FETCH_TIMEOUT_MS }
                if (!etag.isNullOrBlank()) header(HttpHeaders.IfNoneMatch, etag)
                if (!lastModified.isNullOrBlank()) header(HttpHeaders.IfModifiedSince, lastModified)
            }) { response ->
                val nextEtag = response.headers[HttpHeaders.ETag]?.trim()?.takeIf { it.isNotEmpty() } ?: etag
                val nextLastMod = response.headers[HttpHeaders.LastModified]?.trim()?.takeIf { it.isNotEmpty() } ?: lastModified
                when {
                    response.status == HttpStatusCode.NotModified -> {
                        ChargerFeedResponse.NotModified(entry, nextEtag, nextLastMod)
                    }

                    response.status.isSuccess() -> {
                        val bytes = response.readLimitedBytes(ResponseLimits.BULK_FEED_BYTES)
                        ChargerFeedResponse.Body(bytes, entry, nextEtag, nextLastMod)
                    }

                    else -> {
                        response.throwIfNotSuccess()
                        throw IOException("HTTP ${response.status.value}")
                    }
                }
            }
        }
    }
}

/** Okio [ChargerStatusDiskCache] writing atomically inside [dir]. */
class FileChargerStatusDiskCache(
    private val fileSystem: FileSystem,
    private val dir: Path,
) : ChargerStatusDiskCache {
    override fun readMeta(): ChargerStatusCacheMeta? {
        val path = dir / CACHE_META_FILE
        if (!fileSystem.exists(path)) return null
        return runCatching {
            val text = fileSystem.read(path) { readUtf8() }
            MetaJson.decodeFromString(ChargerStatusCacheMeta.serializer(), text)
        }.getOrNull()
    }

    override fun readFeedBytes(): ByteArray? {
        val path = dir / CACHE_DATA_FILE
        if (!fileSystem.exists(path)) return null
        return runCatching { fileSystem.read(path) { readByteArray() } }.getOrNull()
    }

    override fun write(
        bytes: ByteArray,
        meta: ChargerStatusCacheMeta,
    ) {
        fileSystem.createDirectories(dir)
        val tmpData = dir / "$CACHE_DATA_FILE.tmp"
        val finalData = dir / CACHE_DATA_FILE
        fileSystem.write(tmpData) { write(bytes) }
        fileSystem.atomicMove(tmpData, finalData)
        writeMeta(meta)
    }

    override fun writeMeta(meta: ChargerStatusCacheMeta) {
        fileSystem.createDirectories(dir)
        val tmpMeta = dir / "$CACHE_META_FILE.tmp"
        val finalMeta = dir / CACHE_META_FILE
        fileSystem.write(tmpMeta) { writeUtf8(MetaJson.encodeToString(ChargerStatusCacheMeta.serializer(), meta)) }
        fileSystem.atomicMove(tmpMeta, finalMeta)
    }

    private companion object {
        val MetaJson = Json { ignoreUnknownKeys = true }
    }
}

private data class CachedChargerIndex(
    val index: ChargerStatusIndex,
    val meta: ChargerStatusCacheMeta?,
)

/**
 * Privacy-preserving repository for live EV charger availability (Netherlands NDW GeoJSON first).
 *
 * Only downloads the national dataset when the queried map area, route, or opened charging station
 * touches `"NL"`. Never sends coordinates or queries to the server; caches parsed data in memory and
 * raw `.geojson.gz` bytes on disk with a 5-minute Wi-Fi / 15-minute metered TTL, `ETag` /
 * `If-Modified-Since` revalidation, and a failure cooldown so NDW is never hammered. In [OfflineMode],
 * reads only the local disk cache.
 */
class ChargerStatusRepository(
    private val source: ChargerStatusSource,
    private val cache: ChargerStatusDiskCache?,
    private val servers: () -> List<ServerEntry>,
    private val openFeedSource: (ByteArray) -> BufferedSource,
    private val offlineMode: () -> Boolean = { OfflineMode.on },
    private val isMetered: () -> Boolean = { false },
    private val clock: Clock = Clock.System,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val work: CoroutineDispatcher = Dispatchers.Default,
    private val downloadScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val countryOf: suspend (GeoPoint) -> String? = { point ->
        CountryLanguages.ensureLoaded(io)
        CountryLanguages.countryCodeOf(point)
    },
    private val nearbyOsmChargers: suspend (GeoPoint) -> List<OsmChargerCandidate> = { emptyList() },
    private val refreshTtlMs: Long = REFRESH_TTL_MS,
    private val meteredRefreshTtlMs: Long = METERED_REFRESH_TTL_MS,
    private val failureCooldownMs: Long = FAILURE_COOLDOWN_MS,
) : ChargerStatusLookup {
    private val mutex = Mutex()

    @Volatile
    private var memoryCache: CachedChargerIndex? = null
    private var lastFailureAtMs: Long = Long.MIN_VALUE
    private var activeLoad: Deferred<ChargerStatusLoadResult>? = null

    /** Releases the in-memory index under memory pressure; disk cache remains available to reload. */
    fun trimMemory() {
        memoryCache = null
    }

    private fun currentRefreshTtlMs(): Long = if (isMetered()) meteredRefreshTtlMs else refreshTtlMs

    override suspend fun touchesSupportedCountry(area: SearchArea): Boolean {
        val samples =
            buildList {
                add(area.centre)
                area.view?.let { box ->
                    add(GeoPoint(box.south, box.west))
                    add(GeoPoint(box.south, box.east))
                    add(GeoPoint(box.north, box.west))
                    add(GeoPoint(box.north, box.east))
                }
            }
        return touchesSupportedCountry(samples)
    }

    override suspend fun touchesSupportedCountry(points: List<GeoPoint>): Boolean =
        withContext(work) {
            for (point in points) {
                val code = countryOf(point)
                if (code != null && code.uppercase() in SUPPORTED_CHARGER_STATUS_COUNTRIES) {
                    return@withContext true
                }
            }
            false
        }

    override suspend fun loadIndexForArea(area: SearchArea): ChargerStatusLoadResult {
        if (!touchesSupportedCountry(area)) return ChargerStatusLoadResult()
        return loadIndex()
    }

    override suspend fun loadIndexForPoints(points: List<GeoPoint>): ChargerStatusLoadResult {
        if (!touchesSupportedCountry(points)) return ChargerStatusLoadResult()
        return loadIndex()
    }

    override suspend fun lookupForPlace(
        place: PlaceRef,
        facts: Map<String, String>?,
    ): LiveChargerStatus? {
        val point = place.point ?: return null
        val activeFacts = facts ?: place.facts
        val isCharger =
            place.source == PlaceSource.ChargerStatus ||
                isChargingStation(category = place.category, facts = activeFacts)
        if (!isCharger) return null
        val code = withContext(work) { countryOf(point) }
        if (code == null || code.uppercase() !in SUPPORTED_CHARGER_STATUS_COUNTRIES) return null
        val index = loadIndex().index ?: return null
        val stationId = place.uri.removePrefix("charger:ndw:").takeIf { place.source == PlaceSource.ChargerStatus }
        val nearby = if (stationId != null) emptyList() else nearbyOsmChargers(point)
        val targetKey = place.osm?.url ?: "pt:${point.lat},${point.lon}"
        return withContext(work) {
            matchSingleCharger(
                point = point,
                name = place.name,
                operator = activeFacts["operator"],
                brand = activeFacts["brand"],
                stationId = stationId,
                nearbyOsmCandidates = nearby,
                targetKey = targetKey,
                index = index,
            )
        }
    }

    private suspend fun loadIndex(): ChargerStatusLoadResult {
        val now = clock.now().toEpochMilliseconds()
        val offline = offlineMode()
        val ttlMs = currentRefreshTtlMs()
        memoryCache?.let { hot ->
            if (offline || now - hot.index.fetchedAtMs in 0L until ttlMs) {
                return ChargerStatusLoadResult(index = hot.index, failed = false)
            }
        }

        val deferred =
            mutex.withLock {
                val lockNow = clock.now().toEpochMilliseconds()
                val lockOffline = offlineMode()
                val lockTtl = currentRefreshTtlMs()
                memoryCache?.let { hot ->
                    if (lockOffline || lockNow - hot.index.fetchedAtMs in 0L until lockTtl) {
                        return@withLock CompletableDeferred(ChargerStatusLoadResult(index = hot.index, failed = false))
                    }
                }
                activeLoad?.takeIf { it.isActive }
                    ?: downloadScope
                        .async { performLoad() }
                        .also { activeLoad = it }
            }
        return deferred.await()
    }

    private suspend fun performLoad(): ChargerStatusLoadResult {
        try {
            val now = clock.now().toEpochMilliseconds()
            val offline = offlineMode()
            val ttlMs = currentRefreshTtlMs()
            var cached = memoryCache

            if (cached == null && cache != null) {
                val diskMeta = withContext(io) { cache.readMeta() }
                if (diskMeta != null) {
                    val diskBytes = withContext(io) { cache.readFeedBytes() }
                    val parsed = if (diskBytes != null) parseFeed(diskBytes, diskMeta) else null
                    if (parsed != null) {
                        cached = CachedChargerIndex(parsed, diskMeta)
                        memoryCache = cached
                    }
                }
            }

            if (offline) {
                return ChargerStatusLoadResult(index = cached?.index, failed = false)
            }
            if (cached != null && now - cached.index.fetchedAtMs in 0L until ttlMs) {
                return ChargerStatusLoadResult(index = cached.index, failed = false)
            }
            if (now - lastFailureAtMs in 0L until failureCooldownMs) {
                return ChargerStatusLoadResult(index = cached?.index, failed = cached == null)
            }

            val activeServers = servers()
            if (activeServers.isEmpty()) {
                return ChargerStatusLoadResult(index = cached?.index, failed = cached == null)
            }

            val condMeta = cached?.meta
            return when (
                val ans = source.fetchFeed(activeServers, etag = condMeta?.etag, lastModified = condMeta?.lastModified)
            ) {
                is SourceAnswer.Answered -> {
                    when (val resp = ans.value) {
                        is ChargerFeedResponse.NotModified -> {
                            val existing = cached?.index
                            if (existing != null) {
                                val nextMeta =
                                    ChargerStatusCacheMeta(
                                        fetchedAtMs = now,
                                        serverUrl = resp.server.url,
                                        sourceName = sourceAttributionName(resp.server),
                                        sourceUrl = sourceAttributionUrl(resp.server),
                                        etag = resp.etag,
                                        lastModified = resp.lastModified,
                                    )
                                withContext(io) { runCatching { cache?.writeMeta(nextMeta) } }
                                val refreshed =
                                    existing.withFetchedAt(
                                        fetchedAtMs = now,
                                        sourceName = nextMeta.sourceName,
                                        sourceUrl = nextMeta.sourceUrl,
                                    )
                                memoryCache = CachedChargerIndex(refreshed, nextMeta)
                                ChargerStatusLoadResult(index = refreshed, failed = false)
                            } else {
                                lastFailureAtMs = now
                                ChargerStatusLoadResult(index = null, failed = true)
                            }
                        }

                        is ChargerFeedResponse.Body -> {
                            val nextMeta =
                                ChargerStatusCacheMeta(
                                    fetchedAtMs = now,
                                    serverUrl = resp.server.url,
                                    sourceName = sourceAttributionName(resp.server),
                                    sourceUrl = sourceAttributionUrl(resp.server),
                                    etag = resp.etag,
                                    lastModified = resp.lastModified,
                                )
                            val parsed = parseFeed(resp.bytes, nextMeta)
                            if (parsed != null) {
                                withContext(io) { runCatching { cache?.write(resp.bytes, nextMeta) } }
                                memoryCache = CachedChargerIndex(parsed, nextMeta)
                                ChargerStatusLoadResult(index = parsed, failed = false)
                            } else {
                                lastFailureAtMs = now
                                ChargerStatusLoadResult(index = cached?.index, failed = cached == null)
                            }
                        }
                    }
                }

                SourceAnswer.Unreachable -> {
                    lastFailureAtMs = now
                    ChargerStatusLoadResult(index = cached?.index, failed = cached == null)
                }
            }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    activeLoad = null
                }
            }
        }
    }

    private suspend fun parseFeed(
        bytes: ByteArray,
        meta: ChargerStatusCacheMeta,
    ): ChargerStatusIndex? =
        try {
            withContext(work) {
                openFeedSource(bytes).use { source ->
                    parseNdwChargerGeoJsonStream(
                        source = source,
                        fetchedAtMs = meta.fetchedAtMs,
                        sourceName = meta.sourceName,
                        sourceUrl = meta.sourceUrl,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private fun sourceAttributionName(entry: ServerEntry): String =
        entry.attribution.firstOrNull()?.chipLabel
            ?: entry.attribution.firstOrNull()?.label
            ?: entry.name.takeIf { it.isNotBlank() }
            ?: ServerDefaults.ndwChargers.chipLabel
            ?: ServerDefaults.ndwChargers.label

    private fun sourceAttributionUrl(entry: ServerEntry): String =
        entry.attribution.firstOrNull()?.url
            ?: httpLink(entry.url)
            ?: ServerDefaults.ndwChargers.url
}
