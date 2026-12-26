package to.pubky.maps.osm

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import to.pubky.maps.links.GeoPoint
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Notes on Ktor's real Android engine (the JDK's HttpURLConnection on this machine), against servers
 * on this machine: which failures leave the note on no server, so it may wait and go to the next one.
 */
class AndroidEngineOsmNotesTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private val pin = NoteTarget(GeoPoint(47.37689, 8.54169))
    private val closeAfter = mutableListOf<AutoCloseable>()

    @AfterTest
    fun cleanUp() {
        closeAfter.asReversed().forEach { runCatching { it.close() } }
    }

    /**
     * Notes through [servers], each request waiting [answerWaitMs] for its answer. A test that expects an
     * answer waits long ([ANSWER_WAIT_MS]): on a busy machine (a CI runner also running the app's
     * Robolectric tests) the local API server's answer can take seconds, and a short wait would turn the
     * note it took into [NoteAnswer.NoAnswer]. Only the test of a server that never answers waits less
     * ([SILENT_WAIT_MS]), as it waits the whole wait out.
     */
    private fun notes(
        vararg servers: String,
        answerWaitMs: Long = ANSWER_WAIT_MS,
    ): HttpOsmNotes {
        val client = osmHttpClient("test", connectTimeoutMs = 500, requestTimeoutMs = answerWaitMs).also(closeAfter::add)
        return HttpOsmNotes(client) { servers.toList() }
    }

    private fun url(port: Int) = "http://${loopback.hostAddress}:$port"

    /** A port nothing listens on: the connection is refused. */
    private fun closedPort(): Int = ServerSocket(0, 1, loopback).use { it.localPort }

    /** A server whose queue of connections is full, so a new connection is never taken and times out. */
    private fun fullPort(): Int {
        val server = ServerSocket(0, 1, loopback).also(closeAfter::add)
        val address = InetSocketAddress(loopback, server.localPort)
        repeat(16) {
            val socket = Socket().also(closeAfter::add)
            try {
                socket.connect(address, 200)
            } catch (e: SocketTimeoutException) {
                return server.localPort
            }
        }
        error("the queue of connections never filled")
    }

    /**
     * A server that takes the connection and the request and never answers; [tookNote] counts down once the
     * note's text (form-encoded in the request body) came in.
     */
    private fun silentPort(tookNote: CountDownLatch): Int {
        val server = ServerSocket(0, 50, loopback).also(closeAfter::add)
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val socket = server.accept().also(closeAfter::add)
                    thread(isDaemon = true) {
                        runCatching {
                            val input = socket.getInputStream()
                            val received = StringBuilder()
                            val chunk = ByteArray(4096)
                            while (true) {
                                val read = input.read(chunk)
                                if (read == -1) break
                                received.append(String(chunk, 0, read, Charsets.ISO_8859_1))
                                if (FORM_NOTE in received) tookNote.countDown()
                            }
                        }
                    }
                }
            }
        }
        return server.localPort
    }

    /** The OSM API's answer to a new note. */
    private fun apiPort(): Int {
        val server = HttpServer.create(InetSocketAddress(loopback, 0), 0)
        server.createContext("/api/0.6/notes.json") { exchange ->
            exchange.requestBody.readBytes()
            val body = """{"type":"Feature","properties":{"id":1}}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        closeAfter.add(AutoCloseable { server.stop(0) })
        return server.address.port
    }

    @Test
    fun aRefusedConnectionReachedNoServer() {
        assertEquals(NoteAnswer.Unreachable, runBlocking { notes(url(closedPort())).create(pin, NOTE) })
    }

    @Test
    fun aConnectTimeoutReachedNoServerAndHandsOverToTheNext() {
        val full = fullPort()
        assertEquals(NoteAnswer.Unreachable, runBlocking { notes(url(full)).create(pin, NOTE) })
        assertEquals(NoteAnswer.Sent, runBlocking { notes(url(full), url(apiPort())).create(pin, NOTE) })
    }

    @Test
    fun aServerThatTookTheNoteAndNeverAnsweredMayHaveIt() {
        val tookNote = CountDownLatch(1)
        val silent = silentPort(tookNote)
        assertEquals(
            NoteAnswer.NoAnswer,
            runBlocking { notes(url(silent), url(apiPort()), answerWaitMs = SILENT_WAIT_MS).create(pin, NOTE) },
        )
        // The client sends into the kernel's queue before the server's threads run, so on a busy machine they
        // can read the note after the client gave up: wait for them, bounded.
        assertTrue(
            tookNote.await(ANSWER_WAIT_MS, TimeUnit.MILLISECONDS),
            "the silent server never got the note, so the wait proved nothing",
        )
    }

    @Test
    fun osmHttpClientDoesNotFollowRedirectsWithBearerTokenAndTreats3xxAsUnreachable() {
        val targetHits = AtomicInteger(0)
        val target = HttpServer.create(InetSocketAddress(loopback, 0), 0)
        target.createContext("/") { exchange ->
            targetHits.incrementAndGet()
            exchange.requestBody.readBytes()
            val body = """{"type":"Feature","properties":{"id":99}}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        target.start()
        closeAfter.add(AutoCloseable { target.stop(0) })

        val redirector = HttpServer.create(InetSocketAddress(loopback, 0), 0)
        redirector.createContext("/") { exchange ->
            exchange.requestBody.readBytes()
            val location = "http://${loopback.hostAddress}:${target.address.port}${exchange.requestURI.rawPath}"
            exchange.responseHeaders.add("Location", location)
            exchange.sendResponseHeaders(307, -1)
            exchange.close()
        }
        redirector.start()
        closeAfter.add(AutoCloseable { redirector.stop(0) })

        val redirectUrl = url(redirector.address.port)
        val client = osmHttpClient("test", connectTimeoutMs = 500, requestTimeoutMs = ANSWER_WAIT_MS).also(closeAfter::add)
        val notesApi = HttpOsmNotes(client, { listOf(redirectUrl) }, auth = { OsmNoteAuth(redirectUrl, "secret-token") })
        val authApi = HttpOsmAuthClient(client)

        runBlocking {
            assertEquals(NoteAnswer.Unreachable, notesApi.create(pin, NOTE, signedIn = true))
            assertEquals(OsmUserResult.Unreachable, authApi.fetchUser(redirectUrl, "secret-token"))
            assertEquals(OsmTokenResult.Unreachable, authApi.exchangeCode(redirectUrl, "cid", "code", "verifier"))
        }
        assertEquals(0, targetHits.get())
    }
}

/** How long a request that should get its answer waits for it: far beyond a busy machine's stalls. */
private const val ANSWER_WAIT_MS = 30_000L

/**
 * How long the request to a server that never answers waits. The wait also covers connecting and sending
 * the note, so it stays well beyond a busy machine's stalls before the note goes out.
 */
private const val SILENT_WAIT_MS = 10_000L

private const val NOTE = "A bench is missing here."

/** [NOTE] as the form-encoded request body holds it. */
private const val FORM_NOTE = "A+bench+is+missing+here."
