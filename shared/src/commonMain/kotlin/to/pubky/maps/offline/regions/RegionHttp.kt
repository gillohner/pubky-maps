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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * Fetches exact byte ranges of a [RegionFile] over HTTP `Range` requests, trying the user's region
 * mirrors first and verifying the `Content-Range` total length against [RegionFile.size].
 */
class HttpRegionRangeFetch(
    createClient: () -> HttpClient,
) {
    private val client by lazy(createClient)
    private val lock = Mutex()
    private val preferredBySha = HashMap<String, String>()
    private val rejectedBySha = HashMap<String, MutableSet<String>>()
    private val etagByKey = HashMap<String, String>()

    /** Clears remembered bad mirrors so a user-triggered retry tries every mirror and origin again. */
    suspend fun clearFailures() {
        lock.withLock {
            preferredBySha.clear()
            rejectedBySha.clear()
            etagByKey.clear()
        }
    }

    /**
     * Marks [url] as rejected for [file] (e.g. after failing PMTiles header/tile parsing) so
     * subsequent reads fall back to the remaining mirrors or origin without racing concurrent reads.
     */
    suspend fun rejectMirror(
        file: RegionFile,
        url: String,
    ) {
        lock.withLock {
            rejectedBySha.getOrPut(file.sha256) { mutableSetOf() }.add(url)
            if (preferredBySha[file.sha256] == url) preferredBySha.remove(file.sha256)
            etagByKey.remove("${file.sha256}|$url")
        }
    }

    suspend fun readRange(
        file: RegionFile,
        mirrors: List<String>,
        offset: Long,
        length: Int,
    ): ByteArray = readRangeWithSource(file, mirrors, offset, length).first

    /** Reads an exact byte range and returns the bytes alongside the serving URL for error attribution. */
    suspend fun readRangeWithSource(
        file: RegionFile,
        mirrors: List<String>,
        offset: Long,
        length: Int,
    ): Pair<ByteArray, String> {
        require(length > 0 && offset >= 0 && offset <= file.size - length) {
            "Invalid range $offset..${offset + length - 1} for ${file.name} (${file.size})"
        }
        val base = (mirrors.mapNotNull { mirrorAddress(it, file.name) } + file.url).distinct()
        val candidates =
            lock.withLock {
                val rejected = rejectedBySha[file.sha256].orEmpty()
                val preferred = preferredBySha[file.sha256]
                val active = base.filter { it !in rejected }
                if (preferred != null && preferred in active) {
                    listOf(preferred) + active.filter { it != preferred }
                } else {
                    active
                }
            }
        var lastError: IOException? = null
        for (url in candidates) {
            val outcome = fetchFromUrl(url, file.size, offset, length)
            when (outcome) {
                is RangeOutcome.Bytes -> {
                    val etagMismatch =
                        lock.withLock {
                            val key = "${file.sha256}|$url"
                            val seen = etagByKey[key]
                            val etag = outcome.etag
                            if (seen != null && etag != null && seen != etag) {
                                rejectedBySha.getOrPut(file.sha256) { mutableSetOf() }.add(url)
                                if (preferredBySha[file.sha256] == url) preferredBySha.remove(file.sha256)
                                etagByKey.remove(key)
                                true
                            } else {
                                if (etag != null) etagByKey[key] = etag
                                preferredBySha[file.sha256] = url
                                false
                            }
                        }
                    if (!etagMismatch) return outcome.bytes to url
                }

                RangeOutcome.WrongFile -> {
                    lock.withLock {
                        rejectedBySha.getOrPut(file.sha256) { mutableSetOf() }.add(url)
                        if (preferredBySha[file.sha256] == url) preferredBySha.remove(file.sha256)
                        etagByKey.remove("${file.sha256}|$url")
                    }
                }

                is RangeOutcome.RetryableError -> {
                    lastError = outcome.error
                }
            }
        }
        throw lastError ?: IOException("No server could serve ${file.name}")
    }

    private sealed interface RangeOutcome {
        class Bytes(
            val bytes: ByteArray,
            val etag: String? = null,
        ) : RangeOutcome

        data object WrongFile : RangeOutcome

        class RetryableError(
            val error: IOException,
        ) : RangeOutcome
    }

    private suspend fun fetchFromUrl(
        url: String,
        fileSize: Long,
        offset: Long,
        length: Int,
    ): RangeOutcome =
        try {
            val end = offset + length - 1
            client
                .prepareGet(url) {
                    header(HttpHeaders.AcceptEncoding, "identity")
                    header(HttpHeaders.Range, "bytes=$offset-$end")
                }.execute { response ->
                    val etag = response.headers[HttpHeaders.ETag]?.trim()?.ifEmpty { null }
                    when (val status = response.status.value) {
                        206 -> {
                            val header = response.headers[HttpHeaders.ContentRange].orEmpty().trim()
                            val match = CONTENT_RANGE.matchEntire(header) ?: return@execute RangeOutcome.WrongFile
                            val start = match.groupValues[1].toLongOrNull()
                            val rangeEnd = match.groupValues[2].toLongOrNull()
                            val total = match.groupValues[3].toLongOrNull()
                            if (start != offset || rangeEnd != end || total != fileSize) {
                                return@execute RangeOutcome.WrongFile
                            }
                            RangeOutcome.Bytes(readExactBody(response, length) ?: return@execute RangeOutcome.WrongFile, etag)
                        }

                        200 -> {
                            if (offset != 0L || length.toLong() != fileSize) return@execute RangeOutcome.WrongFile
                            val contentLength = response.contentLength()
                            if (contentLength != null && contentLength != fileSize) return@execute RangeOutcome.WrongFile
                            RangeOutcome.Bytes(readExactBody(response, length) ?: return@execute RangeOutcome.WrongFile, etag)
                        }

                        404, 410, 416 -> {
                            RangeOutcome.WrongFile
                        }

                        429 -> {
                            RangeOutcome.RetryableError(IOException("The server is busy."))
                        }

                        in 500..599 -> {
                            RangeOutcome.RetryableError(IOException("The server failed (HTTP $status)."))
                        }

                        else -> {
                            RangeOutcome.WrongFile
                        }
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            RangeOutcome.RetryableError(e)
        } catch (e: Exception) {
            RangeOutcome.RetryableError(IOException("The server could not be reached.", e))
        }

    private suspend fun readExactBody(
        response: HttpResponse,
        expectedLength: Int,
    ): ByteArray? {
        val channel = response.bodyAsChannel()
        val out = ByteArray(expectedLength)
        var total = 0
        while (total < expectedLength) {
            val read = channel.readAvailable(out, total, expectedLength - total)
            if (read < 0) return null
            total += read
        }
        // Reject servers sending extra trailing bytes past the requested range.
        val extra = ByteArray(1)
        if (channel.readAvailable(extra, 0, 1) > 0) return null
        return out
    }

    private companion object {
        val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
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
