package to.pubky.maps.net

import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.prepareForm
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.preparePut
import io.ktor.client.statement.HttpReceivePipeline
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.Parameters
import io.ktor.http.charset
import io.ktor.http.contentLength
import io.ktor.util.AttributeKey
import io.ktor.util.pipeline.PipelinePhase
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.charsets.Charsets
import io.ktor.utils.io.charsets.decode
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Job
import okio.Buffer
import okio.IOException
import kotlin.concurrent.Volatile

/**
 * Size caps for HTTP response bodies across the Kotlin clients. Streaming calls enforce the exact
 * cap for their kind of answer via [readLimitedText] / [readLimitedBytes], and [ResponseSizeLimit]
 * enforces the client ceiling before Ktor buffers or forwards a response.
 */
object ResponseLimits {
    /** Metadata, single-place reverse geocoding, and single map-note answers (512 KiB; measured Photon reverse 487 B). */
    const val SMALL_JSON_BYTES: Long = 512L * 1024

    /**
     * Single-place or small-page API answers (Wikipedia, Mangrove, weather, departures, Panoramax, typed nexus)
     * (2 MiB; measured Zürich HB 40-departure stationboard 242,352 B, Panoramax Nantes fixture 70,200 B).
     */
    const val SMALL_API_BYTES: Long = 2L * 1024 * 1024

    /**
     * Search answers, place card batches, Overpass cell/category answers, and style/sprite JSONs
     * (4 MiB; measured central Paris 1/64° wheelchair Overpass cell 169,445 B, OpenFreeMap Liberty style 43,311 B).
     */
    const val SEARCH_AND_PLACE_BYTES: Long = 4L * 1024 * 1024

    /** Routing answers with route geometry and step lists (8 MiB; measured Valhalla Zürich–Paris route 84,583 B). */
    const val ROUTE_BYTES: Long = 8L * 1024 * 1024

    /**
     * Whole offline-area Overpass tag downloads (32 MiB; biggest 46×46 z14 area measured Paris 16,515,295 B,
     * Tokyo 13.8 MB, London 11.2 MB, Ruhr 10.5 MB).
     */
    const val OVERPASS_AREA_BYTES: Long = 32L * 1024 * 1024

    /**
     * Bulk feeds (BTC Map full place set) and default client ceiling including Coil images
     * (16 MiB; BTC Map full set ~4.3 MB uncompressed).
     */
    const val BULK_FEED_BYTES: Long = 16L * 1024 * 1024

    /**
     * Individual map styles, tiles, glyphs, and sprites loaded by OfflineMapResources
     * (16 MiB; OpenFreeMap Liberty style 43,311 B, Panoramax France coverage tile ~2.8 MB).
     */
    const val MAP_RESOURCE_BYTES: Long = 16L * 1024 * 1024
}

/**
 * Thrown when an HTTP response declares a `Content-Length` above [maxBytes] or streams more than
 * [maxBytes] body bytes. Subclasses [IOException] so [to.pubky.maps.search.ServerFallback] and
 * callers treat an oversized answer like an unusable server and move on to the next server.
 */
class ResponseTooLargeException(
    val actualBytes: Long,
    val maxBytes: Long,
) : IOException("HTTP response exceeded $maxBytes bytes ($actualBytes)")

/** Whether [this] or its cause chain contains a [ResponseTooLargeException]. */
fun Throwable.isResponseTooLarge(): Boolean = generateSequence(this) { it.cause }.take(8).any { it is ResponseTooLargeException }

/** Configuration for [ResponseSizeLimit]. */
class ResponseSizeLimitConfig {
    /** Default byte ceiling for responses on this client when the request sets no tighter limit. */
    var maxBytes: Long = ResponseLimits.BULK_FEED_BYTES
}

private val ResponseMaxBytesKey = AttributeKey<Long>("ResponseMaxBytes")
private val StreamCheckedKey = AttributeKey<Unit>("ResponseStreamChecked")
private val LimitPhase = PipelinePhase("ResponseSizeLimit")
private const val READ_CHUNK_BYTES = 16 * 1024

/** Sets a per-request response size cap in bytes for [ResponseSizeLimit]. */
fun HttpRequestBuilder.maxResponseBytes(maxBytes: Long) {
    attributes.put(ResponseMaxBytesKey, maxBytes)
}

/**
 * Enforces response size ceilings on an [HttpClient]:
 * 1. Rejects responses whose declared `Content-Length` exceeds the limit before Ktor's `SaveBody`
 *    plugin buffers anything into memory.
 * 2. Caps streaming `ByteReadChannel` transforms (such as Coil image fetches) at the limit when
 *    not already bounded by [readLimitedBytes] / [readLimitedText].
 */
val ResponseSizeLimit =
    createClientPlugin("ResponseSizeLimit", ::ResponseSizeLimitConfig) {
        val defaultMaxBytes = pluginConfig.maxBytes
        client.receivePipeline.insertPhaseBefore(HttpReceivePipeline.Phases.Before, LimitPhase)
        client.receivePipeline.intercept(LimitPhase) { response ->
            val maxBytes = response.call.attributes.getOrNull(ResponseMaxBytesKey) ?: defaultMaxBytes
            val declared = response.contentLength()
            if (declared != null && declared > maxBytes) {
                val error = ResponseTooLargeException(declared, maxBytes)
                response.call.attributes.put(StreamCheckedKey, Unit)
                cancelResponseStream(response, error)
                throw error
            }
            proceed()
        }
        transformResponseBody { response, content, requestedType ->
            if (requestedType.type == ByteReadChannel::class &&
                !response.call.attributes.contains(StreamCheckedKey)
            ) {
                val maxBytes = response.call.attributes.getOrNull(ResponseMaxBytesKey) ?: defaultMaxBytes
                LimitedByteReadChannel(response, content, maxBytes)
            } else {
                null
            }
        }
    }

/**
 * Pull-driven [ByteReadChannel] wrapper that enforces [maxBytes] as bytes are read by the
 * consumer, avoiding a background `writer` read-ahead buffer and surfacing [ResponseTooLargeException]
 * even if the consumer pauses between reads (Ktor's `ByteChannel.readAvailable` returns `-1` once
 * a background `writer` cancels the channel with a cause).
 */
@OptIn(InternalAPI::class)
private class LimitedByteReadChannel(
    private val response: HttpResponse,
    private val source: ByteReadChannel,
    private val maxBytes: Long,
) : ByteReadChannel {
    private val buffer = kotlinx.io.Buffer()
    private var totalRead = 0L

    @Volatile
    private var limitError: ResponseTooLargeException? = null

    override val closedCause: Throwable?
        get() = limitError ?: source.closedCause

    // Intentionally stays false when closedCause != null so Ktor's readAvailable/copyTo enter
    // readBuffer/awaitContent and throw closedCause instead of returning silent EOF (-1).
    override val isClosedForRead: Boolean
        get() = closedCause == null && buffer.exhausted() && source.isClosedForRead

    override val readBuffer: kotlinx.io.Source
        get() {
            drainSourceBuffer()
            return buffer
        }

    override suspend fun awaitContent(min: Int): Boolean {
        drainSourceBuffer()
        while (buffer.size < min) {
            if (!source.awaitContent(1)) {
                drainSourceBuffer()
                return buffer.size >= min
            }
            drainSourceBuffer()
        }
        return true
    }

    // buffer stays single-consumer owned (readBuffer is unsynchronized); drainSourceBuffer clears it
    // whenever closedCause is observed on the consumer path.
    override fun cancel(cause: Throwable?) {
        source.cancel(cause)
        if (cause != null) {
            response.coroutineContext[Job]?.cancel()
        }
    }

    private fun drainSourceBuffer() {
        limitError?.let {
            buffer.clear()
            throw it
        }
        source.closedCause?.let {
            buffer.clear()
            throw it
        }
        val src = source.readBuffer
        val remaining = (maxBytes - totalRead).coerceAtLeast(0L)
        val maxToRead = if (remaining == Long.MAX_VALUE) Long.MAX_VALUE else remaining + 1L
        val moved = src.readAtMostTo(buffer, maxToRead)
        if (moved <= 0L) return
        totalRead += moved
        if (totalRead > maxBytes) {
            val error = ResponseTooLargeException(totalRead, maxBytes)
            limitError = error
            buffer.clear()
            source.cancel(error)
            response.coroutineContext[Job]?.cancel()
            throw error
        }
    }
}

/**
 * Executes a streaming GET with [maxResponseBytes] set to [maxBytes], bypassing Ktor's automatic
 * `SaveBody` buffering so [handle] reads only what it needs from the response stream.
 */
suspend inline fun <T> HttpClient.getLimited(
    url: String,
    maxBytes: Long,
    crossinline block: HttpRequestBuilder.() -> Unit = {},
    crossinline handle: suspend (HttpResponse) -> T,
): T =
    prepareGet(url) {
        maxResponseBytes(maxBytes)
        block()
    }.execute { response -> handle(response) }

/**
 * Executes a streaming POST with [maxResponseBytes] set to [maxBytes], bypassing Ktor's automatic
 * `SaveBody` buffering.
 */
suspend inline fun <T> HttpClient.postLimited(
    url: String,
    maxBytes: Long,
    crossinline block: HttpRequestBuilder.() -> Unit = {},
    crossinline handle: suspend (HttpResponse) -> T,
): T =
    preparePost(url) {
        maxResponseBytes(maxBytes)
        block()
    }.execute { response -> handle(response) }

/**
 * Executes a streaming PUT with [maxResponseBytes] set to [maxBytes], bypassing Ktor's automatic
 * `SaveBody` buffering.
 */
suspend inline fun <T> HttpClient.putLimited(
    url: String,
    maxBytes: Long,
    crossinline block: HttpRequestBuilder.() -> Unit = {},
    crossinline handle: suspend (HttpResponse) -> T,
): T =
    preparePut(url) {
        maxResponseBytes(maxBytes)
        block()
    }.execute { response -> handle(response) }

/**
 * Executes a streaming form POST with [maxResponseBytes] set to [maxBytes], bypassing Ktor's
 * automatic `SaveBody` buffering.
 */
suspend inline fun <T> HttpClient.submitFormLimited(
    url: String,
    formParameters: Parameters,
    maxBytes: Long,
    crossinline block: HttpRequestBuilder.() -> Unit = {},
    crossinline handle: suspend (HttpResponse) -> T,
): T =
    prepareForm(url = url, formParameters = formParameters) {
        maxResponseBytes(maxBytes)
        block()
    }.execute { response -> handle(response) }

/** Streams this response's body up to [maxBytes] bytes, failing immediately if exceeded. */
suspend fun HttpResponse.readLimitedBytes(maxBytes: Long): ByteArray = readLimitedBuffer(maxBytes).readByteArray()

/**
 * Streams this response's body up to [maxBytes] bytes and decodes it with the response charset
 * (UTF-8 by default), failing immediately if exceeded.
 */
suspend fun HttpResponse.readLimitedText(maxBytes: Long): String {
    val buffer = readLimitedBuffer(maxBytes)
    val responseCharset = charset()
    if (responseCharset == null || responseCharset == Charsets.UTF_8) {
        return buffer.readUtf8()
    }
    val bytes = buffer.readByteArray()
    val kxBuffer = kotlinx.io.Buffer().apply { write(bytes, 0, bytes.size) }
    return responseCharset.newDecoder().decode(kxBuffer)
}

private suspend fun HttpResponse.readLimitedBuffer(maxBytes: Long): Buffer {
    call.attributes.put(StreamCheckedKey, Unit)
    val declared = contentLength()
    if (declared != null && declared > maxBytes) {
        val error = ResponseTooLargeException(declared, maxBytes)
        cancelResponseStream(this, error)
        throw error
    }
    val channel = bodyAsChannel()
    val out = Buffer()
    val buffer = ByteArray(READ_CHUNK_BYTES)
    while (true) {
        val read = channel.readAvailable(buffer, 0, buffer.size)
        if (read < 0) {
            channel.closedCause?.let { throw it }
            break
        }
        if (read == 0) continue
        if (out.size + read > maxBytes) {
            val error = ResponseTooLargeException(out.size + read, maxBytes)
            channel.cancel(error)
            coroutineContext[Job]?.cancel()
            throw error
        }
        out.write(buffer, 0, read)
    }
    return out
}

private suspend fun cancelResponseStream(
    response: HttpResponse,
    error: ResponseTooLargeException,
) {
    runCatching { response.bodyAsChannel().cancel(error) }
    response.coroutineContext[Job]?.cancel()
}
