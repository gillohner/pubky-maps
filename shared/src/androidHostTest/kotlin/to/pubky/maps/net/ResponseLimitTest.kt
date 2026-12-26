package to.pubky.maps.net

import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.copyTo
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.runBlocking
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.ElementDetails
import to.pubky.maps.offline.OverpassPlaceDetails
import to.pubky.maps.offline.overpassHttpClient
import to.pubky.maps.osm.HttpOsmNotes
import to.pubky.maps.osm.NoteAnswer
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.osmHttpClient
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.HttpPlaceData
import to.pubky.maps.routing.HttpRouting
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.routingHttpClient
import to.pubky.maps.search.Fixtures
import to.pubky.maps.search.HttpPlaceSearch
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.searchHttpClient
import to.pubky.maps.typed.HttpTypedNexus
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.channels.Channels
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Local loopback HTTP tests on Ktor's Android engine proving oversized answers (both declared with
 * Content-Length and streamed as chunked HTTP) are cut off at the per-kind byte limit and fall
 * back to the next server without reading the full stream into memory.
 */
class ResponseLimitTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private val closeAfter = mutableListOf<AutoCloseable>()

    @AfterTest
    fun cleanUp() {
        closeAfter.asReversed().forEach { runCatching { it.close() } }
    }

    private fun url(port: Int) = "http://${loopback.hostAddress}:$port"

    /**
     * Starts a local HTTP server that answers every request with [totalBytes] (either declared via
     * Content-Length or chunked HTTP when [chunked] is true), pacing writes with a bounded
     * token bucket (4 MiB/s, 32 KiB max burst) so Linux loopback kernel buffers cannot absorb
     * megabytes ahead of the client during parallel test load or brief GC pauses.
     */
    private fun oversizedServer(
        totalBytes: Long,
        chunked: Boolean,
        bytesSent: AtomicLong,
        disconnected: AtomicBoolean = AtomicBoolean(false),
        closedLatch: CountDownLatch = CountDownLatch(1),
        contentType: String = "application/json",
    ): Int {
        val server = ServerSocket(0, 16, loopback).also(closeAfter::add)
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val socket = server.accept().also(closeAfter::add)
                    socket.sendBufferSize = 16 * 1024
                    thread(isDaemon = true) {
                        try {
                            val input = socket.getInputStream()
                            val headerBuf = ByteArray(8192)
                            var headerText = ""
                            while ("\r\n\r\n" !in headerText) {
                                val n = input.read(headerBuf)
                                if (n <= 0) break
                                headerText += String(headerBuf, 0, n, Charsets.ISO_8859_1)
                            }
                            val out = socket.getOutputStream()
                            val headers =
                                buildString {
                                    append("HTTP/1.1 200 OK\r\n")
                                    append("Content-Type: $contentType\r\n")
                                    append("Connection: close\r\n")
                                    if (chunked) {
                                        append("Transfer-Encoding: chunked\r\n")
                                    } else {
                                        append("Content-Length: $totalBytes\r\n")
                                    }
                                    append("\r\n")
                                }
                            out.write(headers.toByteArray(Charsets.US_ASCII))
                            out.flush()
                            val chunk = ByteArray(16 * 1024) { ' '.code.toByte() }
                            val chunkIntervalNs = (chunk.size.toLong() * 1_000_000_000L) / STREAM_BYTES_PER_SEC
                            val maxLagNs = chunkIntervalNs
                            var nextSendNs = System.nanoTime() + if (chunked) 0L else chunkIntervalNs
                            var remaining = totalBytes
                            while (remaining > 0) {
                                val now = System.nanoTime()
                                val waitNs = nextSendNs - now
                                if (waitNs >= 1_000_000L) {
                                    Thread.sleep(waitNs / 1_000_000L, (waitNs % 1_000_000L).toInt())
                                }
                                val afterWait = System.nanoTime()
                                if (afterWait - nextSendNs > maxLagNs) {
                                    nextSendNs = afterWait - maxLagNs
                                }
                                val n = minOf(chunk.size.toLong(), remaining).toInt()
                                if (chunked) {
                                    writeChunk(out, chunk, n)
                                } else {
                                    out.write(chunk, 0, n)
                                }
                                out.flush()
                                bytesSent.addAndGet(n.toLong())
                                remaining -= n
                                nextSendNs += (n.toLong() * 1_000_000_000L) / STREAM_BYTES_PER_SEC
                            }
                            if (chunked) {
                                out.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                                out.flush()
                            }
                        } catch (_: Exception) {
                            disconnected.set(true)
                        } finally {
                            closedLatch.countDown()
                        }
                    }
                }
            }
        }
        return server.localPort
    }

    private fun jsonServer(
        body: String,
        contentType: String = "application/json",
    ): Int {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val server = ServerSocket(0, 16, loopback).also(closeAfter::add)
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val socket = server.accept().also(closeAfter::add)
                    thread(isDaemon = true) {
                        runCatching {
                            val input = socket.getInputStream()
                            val headerBuf = ByteArray(8192)
                            var headerText = ""
                            while ("\r\n\r\n" !in headerText) {
                                val n = input.read(headerBuf)
                                if (n <= 0) break
                                headerText += String(headerBuf, 0, n, Charsets.ISO_8859_1)
                            }
                            val out = socket.getOutputStream()
                            val headers =
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: $contentType\r\n" +
                                    "Content-Length: ${bytes.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                            out.write(headers.toByteArray(Charsets.US_ASCII))
                            out.write(bytes)
                            out.flush()
                        }
                    }
                }
            }
        }
        return server.localPort
    }

    private fun writeChunk(
        out: OutputStream,
        data: ByteArray,
        len: Int,
    ) {
        out.write(Integer.toHexString(len).toByteArray(Charsets.US_ASCII))
        out.write("\r\n".toByteArray(Charsets.US_ASCII))
        out.write(data, 0, len)
        out.write("\r\n".toByteArray(Charsets.US_ASCII))
    }

    @Test
    fun chunkedOversizedSearchAnswerStopsAtCapAndHandsOver() =
        runBlocking {
            val sent = AtomicLong(0)
            val disconnected = AtomicBoolean(false)
            val closedLatch = CountDownLatch(1)
            val hugePort =
                oversizedServer(
                    totalBytes = 32L * 1024 * 1024,
                    chunked = true,
                    bytesSent = sent,
                    disconnected = disconnected,
                    closedLatch = closedLatch,
                )
            val okPort = jsonServer(Fixtures.read("kunsthaus.photon.json"))
            val client = searchHttpClient("test").also(closeAfter::add)
            val search =
                HttpPlaceSearch(
                    client = client,
                    photonServers = { listOf(url(hugePort), url(okPort)) },
                    pinakesServers = { emptyList() },
                    language = { "en" },
                )
            val answer = search.photon("kunsthaus", SearchArea(GeoPoint(47.3769, 8.5417), zoom = 14.0, halfDiagonalMeters = 1_500.0))
            val answered = assertIs<SourceAnswer.Answered<List<PhotonPlace>>>(answer)
            assertEquals(url(okPort), answered.server)
            assertTrue(answered.value.isNotEmpty())
            assertTrue(closedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(disconnected.get(), "Expected oversized server socket to be closed by client")
            assertTrue(
                sent.get() >= ResponseLimits.SEARCH_AND_PLACE_BYTES,
                "Expected client to read up to the 4 MiB cap before failing over, but server wrote only ${sent.get()} bytes",
            )
            assertTrue(
                sent.get() < 10L * 1024 * 1024,
                "Expected client to stop reading near 4 MiB cap, but server wrote ${sent.get()} bytes",
            )
        }

    @Test
    fun stalledChunkedReaderStillStopsNearCapWithoutOverrunningLoopbackBuffer() =
        runBlocking {
            val sent = AtomicLong(0)
            val disconnected = AtomicBoolean(false)
            val closedLatch = CountDownLatch(1)
            val hugePort =
                oversizedServer(
                    totalBytes = 32L * 1024 * 1024,
                    chunked = true,
                    bytesSent = sent,
                    disconnected = disconnected,
                    closedLatch = closedLatch,
                )
            val client = searchHttpClient("test").also(closeAfter::add)
            var totalRead = 0L
            var stalled = false
            val thrown =
                assertFails {
                    client
                        .prepareGet(url(hugePort)) {
                            maxResponseBytes(ResponseLimits.SEARCH_AND_PLACE_BYTES)
                        }.execute { response ->
                            val channel = response.bodyAsChannel()
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = channel.readAvailable(buf, 0, buf.size)
                                if (read < 0) break
                                totalRead += read
                                if (!stalled && totalRead >= 3_900_000L) {
                                    stalled = true
                                    kotlinx.coroutines.delay(1_000)
                                }
                            }
                        }
                }
            assertTrue(thrown.isResponseTooLarge(), "Expected ResponseTooLargeException in cause chain, got $thrown")
            assertTrue(closedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(disconnected.get(), "Expected oversized server socket to be closed by client")
            assertTrue(
                sent.get() < 10L * 1024 * 1024,
                "Expected server to stop well under 10 MiB during a 1000 ms reader stall, but wrote ${sent.get()} bytes",
            )
        }

    @Test
    fun declaredContentLengthOverCapStopsBeforeBodyIsReadAndHandsOver() =
        runBlocking {
            val sent = AtomicLong(0)
            val disconnected = AtomicBoolean(false)
            val closedLatch = CountDownLatch(1)
            val hugePort =
                oversizedServer(
                    totalBytes = 32L * 1024 * 1024,
                    chunked = false,
                    bytesSent = sent,
                    disconnected = disconnected,
                    closedLatch = closedLatch,
                )
            val okPort = jsonServer(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"))
            val client = routingHttpClient("test").also(closeAfter::add)
            val routing = HttpRouting(client, servers = { listOf(url(hugePort), url(okPort)) })
            val answer = routing.route(listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3702, 8.5486)), TravelMode.Walk)
            val found = assertIs<RouteAnswer.Found>(answer)
            assertEquals(url(okPort), found.server)
            assertTrue(closedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(disconnected.get(), "Expected oversized routing socket to be closed before reading 32 MiB")
            assertTrue(
                sent.get() < 4L * 1024 * 1024,
                "Expected client to reject declared Content-Length early, but server wrote ${sent.get()} bytes",
            )
        }

    @Test
    fun oversizedPlaceDataAndTypedNexusAndOsmNotesStopAtCap() =
        runBlocking {
            val sentPlace = AtomicLong(0)
            val sentNexus = AtomicLong(0)
            val sentNote = AtomicLong(0)
            val placeClosed = CountDownLatch(1)
            val nexusClosed = CountDownLatch(1)
            val noteClosed = CountDownLatch(1)
            val hugePlacePort =
                oversizedServer(totalBytes = 32L * 1024 * 1024, chunked = true, bytesSent = sentPlace, closedLatch = placeClosed)
            val hugeNexusPort =
                oversizedServer(totalBytes = 32L * 1024 * 1024, chunked = true, bytesSent = sentNexus, closedLatch = nexusClosed)
            val hugeNotePort =
                oversizedServer(totalBytes = 32L * 1024 * 1024, chunked = true, bytesSent = sentNote, closedLatch = noteClosed)

            val searchClient = searchHttpClient("test").also(closeAfter::add)
            val placeData = HttpPlaceData(searchClient, { listOf(url(hugePlacePort)) }, { listOf(url(hugePlacePort)) })
            assertEquals(
                SourceAnswer.Unreachable,
                placeData.placesIn(GeoBox(8.5, 47.3, 8.6, 47.4), cursor = null),
            )
            assertTrue(placeClosed.await(5, TimeUnit.SECONDS))
            assertTrue(
                sentPlace.get() < 10L * 1024 * 1024,
                "Expected place cap to stop reading early, server wrote ${sentPlace.get()} bytes",
            )

            val typedNexus = HttpTypedNexus(searchClient) { listOf(url(hugeNexusPort)) }
            assertEquals(SourceAnswer.Unreachable, typedNexus.posts("https://example.org", 10))
            assertTrue(nexusClosed.await(5, TimeUnit.SECONDS))
            assertTrue(
                sentNexus.get() < 8L * 1024 * 1024,
                "Expected typed nexus cap to stop reading early, server wrote ${sentNexus.get()} bytes",
            )

            val noteClient = osmHttpClient("test").also(closeAfter::add)
            val notes = HttpOsmNotes(noteClient) { listOf(url(hugeNotePort)) }
            assertIs<NoteAnswer.Failed>(notes.create(NoteTarget(GeoPoint(47.3769, 8.5417)), "Test"))
            assertTrue(noteClosed.await(5, TimeUnit.SECONDS))
            assertTrue(
                sentNote.get() < 4L * 1024 * 1024,
                "Expected osm notes cap to stop reading early, server wrote ${sentNote.get()} bytes",
            )
        }

    @Test
    fun directStreamingChannelThroughClientPluginIsAlsoCapped() =
        runBlocking {
            val sent = AtomicLong(0)
            val closedLatch = CountDownLatch(1)
            val hugePort =
                oversizedServer(
                    totalBytes = 32L * 1024 * 1024,
                    chunked = true,
                    bytesSent = sent,
                    closedLatch = closedLatch,
                    contentType = "image/jpeg",
                )
            val client = searchHttpClient("test").also(closeAfter::add)
            val thrown =
                assertFails {
                    client
                        .prepareGet(url(hugePort)) {
                            maxResponseBytes(256 * 1024L)
                        }.execute { response ->
                            val channel = response.bodyAsChannel()
                            val buf = ByteArray(16 * 1024)
                            while (channel.readAvailable(buf, 0, buf.size) >= 0) {
                                // Keep draining like Coil's network fetcher until capped.
                            }
                        }
                }
            assertTrue(thrown.isResponseTooLarge(), "Expected ResponseTooLargeException in cause chain, got $thrown")
            assertTrue(closedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(
                sent.get() < 4L * 1024 * 1024,
                "Expected plugin channel cap to stop near 256 KiB, server wrote ${sent.get()} bytes",
            )

            // Verify JVM WritableByteChannel copyTo (Coil's KtorNetworkResponseBody path) is also capped.
            val copySent = AtomicLong(0)
            val copyClosedLatch = CountDownLatch(1)
            val copyHugePort =
                oversizedServer(
                    totalBytes = 32L * 1024 * 1024,
                    chunked = true,
                    bytesSent = copySent,
                    closedLatch = copyClosedLatch,
                    contentType = "image/jpeg",
                )
            val copyThrown =
                assertFails {
                    client
                        .prepareGet(url(copyHugePort)) {
                            maxResponseBytes(256 * 1024L)
                        }.execute { response ->
                            response.bodyAsChannel().copyTo(Channels.newChannel(OutputStream.nullOutputStream()))
                        }
                }
            assertTrue(
                copyThrown.isResponseTooLarge(),
                "Expected copyTo(WritableByteChannel) to throw ResponseTooLargeException, got $copyThrown",
            )
            assertTrue(copyClosedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(
                copySent.get() < 4L * 1024 * 1024,
                "Expected copyTo(WritableByteChannel) to stop near 256 KiB, server wrote ${copySent.get()} bytes",
            )

            // Also verify the client's default ResponseSizeLimit ceiling without a per-request override.
            val defaultSent = AtomicLong(0)
            val defaultClosedLatch = CountDownLatch(1)
            val defaultHugePort =
                oversizedServer(
                    totalBytes = 8L * 1024 * 1024,
                    chunked = true,
                    bytesSent = defaultSent,
                    closedLatch = defaultClosedLatch,
                )
            val defaultClient = osmHttpClient("test").also(closeAfter::add)
            val defaultThrown =
                assertFails {
                    defaultClient.prepareGet(url(defaultHugePort)).execute { response ->
                        val channel = response.bodyAsChannel()
                        val buf = ByteArray(16 * 1024)
                        while (channel.readAvailable(buf, 0, buf.size) >= 0) {
                            // Keep draining until the default 512 KiB ceiling closes the stream.
                        }
                    }
                }
            assertTrue(defaultThrown.isResponseTooLarge(), "Expected default client cap to throw, got $defaultThrown")
            assertTrue(defaultClosedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(
                defaultSent.get() < 4L * 1024 * 1024,
                "Expected default 512 KiB ceiling to stop reading early, server wrote ${defaultSent.get()} bytes",
            )
        }

    @Test
    fun overpassAreaDetailsAcceptsAbove16MibAndRejectsAbove32Mib() =
        runBlocking {
            val sent = AtomicLong(0)
            val disconnected = AtomicBoolean(false)
            val closedLatch = CountDownLatch(1)
            val hugePort =
                oversizedServer(
                    totalBytes = 34L * 1024 * 1024,
                    chunked = false,
                    bytesSent = sent,
                    disconnected = disconnected,
                    closedLatch = closedLatch,
                    contentType = "text/csv",
                )
            val body17Mib = seventeenMibOverpassDetailsBody()
            val okPort = jsonServer(body17Mib, contentType = "text/csv")

            val client = overpassHttpClient("test").also(closeAfter::add)
            val source = OverpassPlaceDetails(client, { listOf(url(hugePort), url(okPort)) })
            val answer = source.detailsIn(AreaBounds(south = 47.3, west = 8.5, north = 47.4, east = 8.6))
            val answered = assertIs<SourceAnswer.Answered<List<ElementDetails>>>(answer)
            assertEquals(url(okPort), answered.server)
            assertEquals(1, answered.value.size)
            assertTrue(closedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(disconnected.get(), "Expected >32 MiB Overpass socket to be closed early")
            assertTrue(
                sent.get() < 4L * 1024 * 1024,
                "Expected >32 MiB Overpass answer to be rejected at Content-Length, server wrote ${sent.get()} bytes",
            )

            // Also verify overpassHttpClient's default ResponseSizeLimit ceiling without maxResponseBytes().
            var ceilingReadBytes = 0L
            client.prepareGet(url(okPort)).execute { response ->
                val channel = response.bodyAsChannel()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = channel.readAvailable(buf, 0, buf.size)
                    if (n < 0) break
                    ceilingReadBytes += n
                }
            }
            assertEquals(body17Mib.length.toLong(), ceilingReadBytes)
            val ceilingThrown =
                assertFails {
                    client.prepareGet(url(hugePort)).execute { response ->
                        val channel = response.bodyAsChannel()
                        val buf = ByteArray(16 * 1024)
                        while (channel.readAvailable(buf, 0, buf.size) >= 0) {
                            // Keep draining until rejected.
                        }
                    }
                }
            assertTrue(ceilingThrown.isResponseTooLarge(), "Expected overpassHttpClient ceiling to reject 34 MiB, got $ceilingThrown")
        }

    private companion object {
        const val STREAM_BYTES_PER_SEC = 4L * 1024 * 1024
    }
}
