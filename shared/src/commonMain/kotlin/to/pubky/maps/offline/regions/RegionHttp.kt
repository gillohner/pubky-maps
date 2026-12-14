package to.pubky.maps.offline.regions

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.UserAgent
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import okio.IOException
import to.pubky.maps.search.searchHttpEngine
import to.pubky.maps.search.searchUserAgent

/**
 * The client of the region downloads: the app's User-Agent, and no limit on a whole request (a
 * region is hundreds of megabytes) but one on connecting and on a silence in the middle.
 */
fun regionHttpClient(appVersion: String): HttpClient =
    HttpClient(searchHttpEngine()) {
        expectSuccess = false
        install(UserAgent) { agent = searchUserAgent(appVersion) }
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 30_000
            requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
        }
    }

/**
 * Fetches region files over HTTP with range requests. The server's own words are checked before a
 * byte is kept: a whole file must have the manifest's size, and a range must start where asked and
 * belong to a file of that size, so an address that holds another build's file is passed over at
 * once instead of after downloading it.
 */
class HttpRegionFetch(
    createClient: () -> HttpClient,
) : RegionFetch {
    private val client by lazy(createClient)

    override suspend fun fetch(
        url: String,
        offset: Long,
        size: Long,
        sink: PartSink,
    ): FetchResult =
        try {
            client
                .prepareGet(url) {
                    // Without this a server may compress the body, and its length is then not the file's.
                    header(HttpHeaders.AcceptEncoding, "identity")
                    if (offset > 0) header(HttpHeaders.Range, "bytes=$offset-")
                }.execute { response -> read(response, offset, size, sink) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PartWriteException) {
            throw e
        } catch (e: IOException) {
            FetchResult.Error("The connection was lost.")
        } catch (e: Exception) {
            // Ktor's own failures (a timeout, a refused connection) are not all IOExceptions.
            FetchResult.Error("The server could not be reached.")
        }

    private suspend fun read(
        response: HttpResponse,
        offset: Long,
        size: Long,
        sink: PartSink,
    ): FetchResult {
        when (val status = response.status.value) {
            200 -> {
                val length = response.contentLength()
                if (length != null && length != size) return FetchResult.Unavailable(OTHER_FILE)
                // The server ignored the range: the file comes from its start.
                if (offset > 0) sink.restart()
            }

            206 -> {
                val range = CONTENT_RANGE.matchEntire(response.headers[HttpHeaders.ContentRange].orEmpty().trim())
                val start = range?.groupValues?.get(1)?.toLongOrNull()
                val total = range?.groupValues?.get(2)?.toLongOrNull()
                if (start != offset || total != size) return FetchResult.Unavailable(OTHER_FILE)
            }

            404, 410 -> {
                return FetchResult.Unavailable("The file is no longer on the server.", gone = true)
            }

            // The range starts beyond this server's file: it holds another one.
            416 -> {
                return FetchResult.Unavailable(OTHER_FILE)
            }

            429 -> {
                return FetchResult.Error("The server is busy.")
            }

            in 500..599 -> {
                return FetchResult.Error("The server failed (HTTP $status).")
            }

            else -> {
                return FetchResult.Unavailable("The server refused the download (HTTP $status).")
            }
        }
        val channel = response.bodyAsChannel()
        val buffer = ByteArray(BUFFER_BYTES)
        var left = size - if (response.status.value == 206) offset else 0
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read < 0) break
            if (read == 0) continue
            // Never more than the file's size, whatever the server sends.
            if (read > left) return FetchResult.Unavailable(OTHER_FILE)
            sink.write(buffer, read)
            left -= read
        }
        return FetchResult.Done
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        const val OTHER_FILE = "The server has another file than the list of regions names."
        val CONTENT_RANGE = Regex("bytes (\\d+)-\\d+/(\\d+)")
    }
}

/**
 * GETs the manifest at [url], at most [MAX_MANIFEST_BYTES] of it; throws when the server cannot be
 * reached or does not answer with the file.
 */
suspend fun fetchManifest(
    client: HttpClient,
    url: String,
): ByteArray =
    client.prepareGet(url).execute { response ->
        if (response.status.value != 200) throw IOException("HTTP ${response.status.value}")
        val length = response.contentLength()
        if (length != null && length > MAX_MANIFEST_BYTES) throw IOException("The list of regions is too large")
        val channel = response.bodyAsChannel()
        val out = okio.Buffer()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read < 0) break
            out.write(buffer, 0, read)
            if (out.size > MAX_MANIFEST_BYTES) throw IOException("The list of regions is too large")
        }
        out.readByteArray()
    }
