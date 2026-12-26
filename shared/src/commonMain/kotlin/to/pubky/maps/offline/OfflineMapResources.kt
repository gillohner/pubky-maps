package to.pubky.maps.offline

import io.ktor.client.HttpClient
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.fromHttpToGmtDate
import io.ktor.http.toHttpDate
import io.ktor.util.date.GMTDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.maplibre.compose.resource.MapResourceError
import org.maplibre.compose.resource.MapResourceKind
import org.maplibre.compose.resource.MapResourceLoad
import org.maplibre.compose.resource.MapResourceLoadRequest
import org.maplibre.compose.resource.MapResourceProvider
import org.maplibre.compose.resource.MapResourceRequest
import to.pubky.maps.config.AerialBorderColor
import to.pubky.maps.config.aerialBorderColorOf
import to.pubky.maps.config.isBlankAerialTileCandidate
import to.pubky.maps.config.isMissingAs400AerialTileCandidate
import to.pubky.maps.config.isRasterTileUrl
import to.pubky.maps.config.isWmsTileUrl
import to.pubky.maps.map.isRasterTileContentType
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.ResponseSizeLimit
import to.pubky.maps.net.getLimited
import to.pubky.maps.net.readLimitedBytes
import to.pubky.maps.search.searchHttpEngine
import to.pubky.maps.search.searchUserAgent
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Loads the map's resources while an offline map downloads ([downloading]), so the download keeps
 * to [OfflineLimits]: at most [OfflineLimits.PARALLEL_REQUESTS] of its requests at a time, each with
 * the app's User-Agent. MapLibre's own client sends up to 20 at once and cannot be told which
 * requests are a download's before it loads them, so while a download runs this provider loads
 * every http(s) resource, the map's own without a limit. Otherwise it loads only the map's styles
 * (so an offline area's style can keep its cached copy, below), tiles from regional aerial WMTS
 * sources ([isBlankAerialTileCandidate]) so solid edge-connected border areas are turned into
 * transparent PNGs or `NoContent` off the main thread, WMS tile requests ([isWmsTileUrl]) so
 * HTTP 200 non-image responses (such as XML `ServiceExceptionReport` errors) fail as
 * [MapResourceError.Server] instead of being cached as tiles, and regional aerial sources
 * ([isMissingAs400AerialTileCandidate]) whose HTTP 400 missing-tile responses become cached
 * `NoContent` so they fall through to Sentinel-2 without being asked again; MapLibre loads the
 * rest itself. A download's request that gets new data from the map server is told to
 * [fetchedNewData].
 *
 * The style of an offline area ([keepsCopy]) whose server cannot be reached (no connection to it, a
 * timeout, a 5xx or 429 answer) keeps the copy MapLibre has cached: an expired copy MapLibre gave the
 * map already is answered as unchanged, one it held back to revalidate first (served
 * `must-revalidate`) is given as it is. MapLibre's own client answers with the error, and an error
 * fails a style until the map has changed it (its layers added), even after its cached copy drew:
 * the map then moves on to the next style of the server list, whose tiles are not on the phone, and
 * draws nothing. A style expires a day after it was fetched (OpenFreeMap's max-age), so without this
 * an offline map is blank a day after its download whenever the phone has a network but not the map
 * server. Any other style fails as before, so the map hands over to the next server, whose tiles it
 * can fetch. Tiles stay with MapLibre's own client: a tile that fails does not fail the style.
 *
 * A map request whose cached copy is still fresh is not fetched: MapLibre has given the map that
 * copy already, and its own client would ask the server only once the copy expires. MapLibre hands
 * a provider every network request at once, also these, so without this every new map (a theme
 * switch or rotation recreates it) would ask again for its cached style. It is
 * answered as unchanged with the copy's own dates, which keeps its expiry in the cache; unlike
 * MapLibre's own client, nothing asks again when the copy expires, only the next load of it.
 *
 * A map's style request whose cached copy MapLibre held back (`priorData`, served `must-revalidate`)
 * uses shorter connect, socket and request timeouts first instead of [offlineHttpClient]'s download
 * timeouts, without waiting on [keepsCopy] first (so a cold-start load never blocks on listing
 * packs). When that request fails as unreachable, an offline area's style draws its kept copy; any
 * other style that timed out tries once more with the client's own timeouts before failing and
 * handing over to the next server (other unreachable failures such as a refused connection, 5xx or
 * 429 fail after the first try).
 *
 * The client is made by [createClient] on the first request this provider fetches, which MapLibre
 * runs on a background thread: the provider is set up on the main thread at app start, before the
 * map, and a start whose cached style is fresh fetches nothing here.
 *
 * While Offline mode is on ([offlineMode]) the provider takes every http(s) request of the map and
 * answers it as a failed connection, so neither it nor MapLibre's own client asks a server; a custom
 * area's download still fetches.
 *
 * A request for one of the map files kept on the phone ([local]) is answered from them and never
 * reaches the network. MapLibre keeps what a provider answers in its map cache, so each answer is
 * marked as expired: the next request for it comes here again, and a pack replaced by a newer one is
 * not hidden by the cache's copy of the old one's tiles. A file is also marked `must-revalidate`, so
 * MapLibre never draws the cache's copy before this answers; an empty tile cannot be
 * (maplibre-compose's `NoContent` has no such flag), so for a moment the cache's empty copy may draw
 * where a newly downloaded pack has a tile, until this answers with it.
 */
class OfflineMapResources(
    createClient: () -> HttpClient,
    private val downloading: () -> Boolean,
    private val clock: Clock = Clock.System,
    private val fetchedNewData: () -> Unit = {},
    private val keepsCopy: suspend (url: String) -> Boolean = { false },
    private val local: LocalMapFiles? = null,
    /** Whether Offline mode is on ([to.pubky.maps.net.OfflineMode]): then no map request leaves the phone. */
    private val offlineMode: () -> Boolean = { OfflineMode.on },
    /** Strips solid edge-connected border areas on regional WMTS tiles off the main thread. */
    private val aerialTileFilter: (url: String, bytes: ByteArray) -> AerialTileFilter = ::defaultAerialTileFilter,
    /** Optional URL rewrite used only by benchmark builds to serve fixture tiles behind built-in entries. */
    private val rewriteUrl: ((String) -> String?)? = null,
) : MapResourceProvider {
    private val client by lazy(createClient)
    private val downloads = Semaphore(OfflineLimits.PARALLEL_REQUESTS)

    override fun accepts(request: MapResourceRequest): Boolean = accepts(request.url, request.kind)

    internal fun accepts(
        url: String,
        kind: MapResourceKind,
    ): Boolean =
        local?.holds(url) == true ||
            (
                (url.startsWith("https://") || url.startsWith("http://")) &&
                    (
                        kind == MapResourceKind.Style ||
                            downloading() ||
                            offlineMode() ||
                            (
                                kind == MapResourceKind.Tile &&
                                    (
                                        isBlankAerialTileCandidate(url) ||
                                            isWmsTileUrl(url) ||
                                            isMissingAs400AerialTileCandidate(url) ||
                                            rewriteUrl?.invoke(url) != null
                                    )
                            )
                    )
            )

    override suspend fun load(request: MapResourceLoadRequest): MapResourceLoad =
        load(
            offline = request.usage == MapResourceLoadRequest.Usage.Offline,
            url = request.url,
            priorEtag = request.priorEtag,
            priorModified = request.priorModified,
            priorExpires = request.priorExpires,
            priorData = request.priorData,
            range = request.range,
            style = request.kind == MapResourceKind.Style,
            tile = request.kind == MapResourceKind.Tile,
        )

    /**
     * A download's request ([offline]) waits for one of the download's few connections. A map's
     * request for an offline area's style with a cached copy (its [priorData] when MapLibre has not
     * given it to the map yet, else only its etag or dates) keeps that copy when the server cannot
     * answer. When [style] is true and [priorData] is present on a map's request, shorter timeouts
     * apply so the map does not wait on a dead server for a download's full timeout before drawing.
     */
    internal suspend fun load(
        offline: Boolean,
        url: String,
        priorEtag: String? = null,
        priorModified: Instant? = null,
        priorExpires: Instant? = null,
        priorData: ByteArray? = null,
        range: LongRange? = null,
        style: Boolean = true,
        tile: Boolean = !style,
    ): MapResourceLoad {
        if (local?.holds(url) == true) return onPhone(local.read(url))
        // Offline mode: the map asks no server. A custom area's download, which the user started, still
        // goes, and a custom area's style is answered from its kept copy, as without a connection.
        if (offlineMode() && !offline) {
            val failed = MapResourceLoad.Failed(MapResourceError.Connection, "Offline mode is on")
            return if (keepsCopy(url)) keptCopy(failed, priorEtag, priorModified, priorExpires, priorData) else failed
        }
        val shortTimeout = !offline && style && priorData != null
        if (!offline) {
            if (priorExpires != null && priorExpires > clock.now()) return MapResourceLoad.NotModified(priorModified, priorExpires)
            val result = fetch(url, priorEtag, priorModified, priorData, range, shortTimeout, tile)
            val load = result.load
            if (load !is MapResourceLoad.Failed || load.reason !in UNREACHABLE) return load
            if (keepsCopy(url)) return keptCopy(load, priorEtag, priorModified, priorExpires, priorData)
            if (shortTimeout && result.timedOut) {
                return fetch(url, priorEtag, priorModified, priorData, range, shortTimeout = false, tile = tile).load
            }
            return load
        }
        return downloads
            .withPermit {
                fetch(url, priorEtag, priorModified, priorData, range, shortTimeout = false, tile = tile).load
            }.also { if (it is MapResourceLoad.Bytes) fetchedNewData() }
    }

    /** The copy MapLibre keeps of an offline area's style, in place of [failed]; [failed] when it has none. */
    private fun keptCopy(
        failed: MapResourceLoad,
        priorEtag: String?,
        priorModified: Instant?,
        priorExpires: Instant?,
        priorData: ByteArray?,
    ): MapResourceLoad =
        when {
            // Held back because it must be revalidated first (MapLibre's isUsable).
            priorData != null -> {
                MapResourceLoad.Bytes(priorData, priorEtag, mustRevalidate = true, priorModified, priorExpires)
            }

            priorEtag != null || priorModified != null || priorExpires != null -> {
                MapResourceLoad.NotModified(
                    priorModified,
                    priorExpires,
                )
            }

            else -> {
                failed
            }
        }

    /** A file kept on the phone, as an answer that MapLibre's map cache never gives in its place. */
    private fun onPhone(file: LocalMapFile): MapResourceLoad =
        when (file) {
            is LocalMapFile.Bytes -> MapResourceLoad.Bytes(file.bytes, mustRevalidate = true, expires = clock.now())
            LocalMapFile.Empty -> MapResourceLoad.NoContent(expires = clock.now())
            LocalMapFile.Missing -> MapResourceLoad.Failed(MapResourceError.NotFound, "Not on the phone")
        }

    private data class FetchResult(
        val load: MapResourceLoad,
        val timedOut: Boolean = false,
    )

    /** One request, answered as MapLibre's own client would: the body with its cache headers, or why not. */
    private suspend fun fetch(
        url: String,
        priorEtag: String?,
        priorModified: Instant?,
        priorData: ByteArray?,
        range: LongRange?,
        shortTimeout: Boolean,
        tile: Boolean,
    ): FetchResult {
        val targetUrl = rewriteUrl?.invoke(url) ?: url
        val load =
            try {
                client.getLimited(targetUrl, ResponseLimits.MAP_RESOURCE_BYTES, block = {
                    priorEtag?.let { header(HttpHeaders.IfNoneMatch, it) }
                    priorModified?.let { header(HttpHeaders.IfModifiedSince, GMTDate(it.toEpochMilliseconds()).toHttpDate()) }
                    range?.let { header(HttpHeaders.Range, "bytes=${it.first}-${it.last}") }
                    if (shortTimeout) {
                        timeout {
                            connectTimeoutMillis = STYLE_WITH_COPY_CONNECT_TIMEOUT_MS
                            requestTimeoutMillis = STYLE_WITH_COPY_REQUEST_TIMEOUT_MS
                            socketTimeoutMillis = STYLE_WITH_COPY_REQUEST_TIMEOUT_MS
                        }
                    }
                }) { response ->
                    val modified = response.date(HttpHeaders.LastModified)
                    val expires = response.expires()
                    // As MapLibre reads Cache-Control (http_header.cpp): no-cache does not hold a copy back.
                    val mustRevalidate = response.cacheControl().any { it == "must-revalidate" }
                    when (val status = response.status.value) {
                        200, 206 -> {
                            if (tile && isRasterTileUrl(url)) {
                                val contentType = response.headers[HttpHeaders.ContentType].orEmpty()
                                if (!isRasterTileContentType(contentType)) {
                                    return@getLimited MapResourceLoad.Failed(
                                        MapResourceError.Server,
                                        "The map server did not return a tile ($contentType)",
                                    )
                                }
                            }
                            val bytes = response.readLimitedBytes(ResponseLimits.MAP_RESOURCE_BYTES)
                            val filtered =
                                if (isBlankAerialTileCandidate(url)) {
                                    withContext(Dispatchers.Default) { aerialTileFilter(url, bytes) }
                                } else {
                                    AerialTileFilter.Keep
                                }
                            when (filtered) {
                                AerialTileFilter.Empty -> {
                                    MapResourceLoad.NoContent(modified, expires)
                                }

                                is AerialTileFilter.TransparentPng -> {
                                    MapResourceLoad.Bytes(
                                        bytes = filtered.bytes,
                                        etag = response.headers[HttpHeaders.ETag],
                                        mustRevalidate = mustRevalidate,
                                        modified = modified,
                                        expires = expires,
                                    )
                                }

                                AerialTileFilter.Keep -> {
                                    MapResourceLoad.Bytes(
                                        bytes = bytes,
                                        etag = response.headers[HttpHeaders.ETag],
                                        mustRevalidate = mustRevalidate,
                                        modified = modified,
                                        expires = expires,
                                    )
                                }
                            }
                        }

                        // The map has no copy yet (it was held back to revalidate): unchanged, it is the data,
                        // as MapLibre's own client answers (online_file_source.cpp).
                        304 if priorData != null -> {
                            MapResourceLoad.Bytes(
                                bytes = priorData,
                                etag = response.headers[HttpHeaders.ETag] ?: priorEtag,
                                mustRevalidate = mustRevalidate,
                                modified = modified ?: priorModified,
                                expires = expires,
                            )
                        }

                        204 -> {
                            MapResourceLoad.NoContent(modified, expires)
                        }

                        304 -> {
                            MapResourceLoad.NotModified(modified, expires)
                        }

                        400 if tile && isMissingAs400AerialTileCandidate(url) -> {
                            val now = clock.now()
                            MapResourceLoad.NoContent(
                                modified = modified,
                                expires = expires?.takeIf { it > now } ?: (now + MISSING_AERIAL_TILE_CACHE_AGE),
                            )
                        }

                        404 -> {
                            MapResourceLoad.Failed(MapResourceError.NotFound, "Not found", modified = modified, expires = expires)
                        }

                        429 -> {
                            val retryAfter =
                                response.headers[HttpHeaders.RetryAfter]
                                    ?.trim()
                                    ?.toLongOrNull()
                                    ?.let { clock.now() + it.seconds }
                            MapResourceLoad.Failed(MapResourceError.RateLimit, "The map server is busy", retryAfter)
                        }

                        in 500..599 -> {
                            MapResourceLoad.Failed(MapResourceError.Server, "The map server failed (HTTP $status)")
                        }

                        else -> {
                            MapResourceLoad.Failed(MapResourceError.Other, "The map server refused (HTTP $status)")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return FetchResult(
                    MapResourceLoad.Failed(MapResourceError.Connection, e.message ?: "No connection"),
                    timedOut = isTimeout(e),
                )
            }
        return FetchResult(load)
    }

    private fun isTimeout(e: Throwable): Boolean {
        var current: Throwable? = e
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is HttpRequestTimeoutException ||
                current is ConnectTimeoutException ||
                current is SocketTimeoutException ||
                isPlatformTimeout(current)
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    private fun HttpResponse.cacheControl(): List<String> =
        headers
            .getAll(HttpHeaders.CacheControl)
            .orEmpty()
            .flatMap { it.split(',') }
            .map { it.trim().lowercase() }

    /** From max-age, else the Expires header. */
    private fun HttpResponse.expires(): Instant? {
        val maxAge = cacheControl().firstOrNull { it.startsWith("max-age=") }?.removePrefix("max-age=")?.toLongOrNull()
        return maxAge?.let { clock.now() + it.seconds } ?: date(HttpHeaders.Expires)
    }

    private fun HttpResponse.date(name: String): Instant? =
        headers[name]?.let { runCatching { Instant.fromEpochMilliseconds(it.fromHttpToGmtDate().timestamp) }.getOrNull() }

    private companion object {
        /** Connect timeout for a map style that already has a held-back cached copy (`priorData`). */
        const val STYLE_WITH_COPY_CONNECT_TIMEOUT_MS = 2_000L

        /** Request and socket timeout for a map style that already has a held-back cached copy. */
        const val STYLE_WITH_COPY_REQUEST_TIMEOUT_MS = 3_000L

        /** Maximum cause-chain depth inspected when classifying a timeout. */
        const val MAX_CAUSE_DEPTH = 16

        /** Failures that say nothing about the cached copy: the server did not answer for it. */
        val UNREACHABLE = setOf(MapResourceError.Connection, MapResourceError.Server, MapResourceError.RateLimit)

        /**
         * Cache duration when a regional aerial source answers HTTP 400 without caching headers for
         * a missing outback tile, matching Queensland's 12-hour `max-age=43200`.
         */
        val MISSING_AERIAL_TILE_CACHE_AGE = 12.hours
    }
}

internal expect fun isPlatformTimeout(e: Throwable): Boolean

/** Outcome of checking a regional WMTS aerial tile for solid edge-connected border areas. */
sealed interface AerialTileFilter {
    /** Tile has no solid edge-connected border (keep the original JPEG bytes unchanged). */
    data object Keep : AerialTileFilter

    /** Whole tile is solid border colour (return `NoContent` so layers underneath show). */
    data object Empty : AerialTileFilter

    /** Partly blank border stripped to transparent alpha in PNG [bytes], keeping interior whites intact. */
    class TransparentPng(
        val bytes: ByteArray,
    ) : AerialTileFilter
}

private fun defaultAerialTileFilter(
    url: String,
    bytes: ByteArray,
): AerialTileFilter = aerialBorderColorOf(url)?.let { filterAerialTileBorder(bytes, it) } ?: AerialTileFilter.Keep

expect fun filterAerialTileBorder(
    bytes: ByteArray,
    borderColor: AerialBorderColor,
): AerialTileFilter

/** The client of offline downloads: the app's User-Agent, timeouts for a tile on a slow connection. */
fun offlineHttpClient(appVersion: String): HttpClient =
    HttpClient(searchHttpEngine()) {
        expectSuccess = false
        install(ResponseSizeLimit) { maxBytes = ResponseLimits.MAP_RESOURCE_BYTES }
        install(UserAgent) { agent = searchUserAgent(appVersion) }
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            requestTimeoutMillis = 30_000
        }
    }
