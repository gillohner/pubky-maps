package to.pubky.maps.net

import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Verifies [sameOriginImageHttpClient] on Ktor's real Android engine against local loopback
 * sockets so platform redirect handling never bypasses same-origin enforcement.
 */
class ImageRedirectHostTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private val closeAfter = mutableListOf<AutoCloseable>()

    @AfterTest
    fun cleanUp() {
        closeAfter.asReversed().forEach { runCatching { it.close() } }
    }

    @Test
    fun realAndroidEngineFollowsSameOriginRedirectAndRefusesOtherOriginBeforeConnecting() =
        runBlocking {
            val targetHits = AtomicInteger(0)
            val targetServer =
                startHttpServer { _, out ->
                    targetHits.incrementAndGet()
                    val body = PNG_1X1
                    val headers =
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: image/png\r\n" +
                            "Content-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n"
                    out.write(headers.toByteArray())
                    out.write(body)
                }

            val sourceServer =
                startHttpServer { path, out ->
                    val reply =
                        when {
                            path == "/cross-port.png" -> {
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: http://${loopback.hostAddress}:${targetServer.localPort}/hit.png\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                            }

                            path == "/cross-host.png" -> {
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: http://localhost:${targetServer.localPort}/hit.png\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                            }

                            path == "/same-origin-1.png" -> {
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: /same-origin-2.png\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                            }

                            else -> {
                                val body = PNG_1X1
                                out.write(
                                    (
                                        "HTTP/1.1 200 OK\r\n" +
                                            "Content-Type: image/png\r\n" +
                                            "Content-Length: ${body.size}\r\n" +
                                            "Connection: close\r\n\r\n"
                                    ).toByteArray(),
                                )
                                out.write(body)
                                return@startHttpServer
                            }
                        }
                    out.write(reply.toByteArray())
                }

            val sourceBase = "http://${loopback.hostAddress}:${sourceServer.localPort}"
            val client = sameOriginImageHttpClient("test").also(closeAfter::add)

            val sameOrigin = client.get("$sourceBase/same-origin-1.png")
            assertEquals(HttpStatusCode.OK, sameOrigin.status)
            assertContentEquals(PNG_1X1, sameOrigin.readRawBytes())

            assertFailsWith<CrossOriginRedirectException> {
                client.get("$sourceBase/cross-port.png")
            }
            assertFailsWith<CrossOriginRedirectException> {
                client.get("$sourceBase/cross-host.png")
            }
            assertEquals(0, targetHits.get())
        }

    @Test
    fun realAndroidEngineEnforcesPublicPhotoRedirectsBeforeConnecting() =
        runBlocking {
            val targetHits = AtomicInteger(0)
            val targetServer =
                startHttpServer { _, out ->
                    targetHits.incrementAndGet()
                    val body = PNG_1X1
                    out.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: image/png\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "Connection: close\r\n\r\n"
                        ).toByteArray(),
                    )
                    out.write(body)
                }

            val sourceServer =
                startHttpServer { path, out ->
                    val reply =
                        when {
                            path == "/cross-port.png" -> {
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: http://${loopback.hostAddress}:${targetServer.localPort}/hit.png\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                            }

                            path == "/cross-host.png" -> {
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: http://localhost:${targetServer.localPort}/hit.png\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                            }

                            path == "/same-origin-1.png" -> {
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: /same-origin-2.png\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                            }

                            else -> {
                                val body = PNG_1X1
                                out.write(
                                    (
                                        "HTTP/1.1 200 OK\r\n" +
                                            "Content-Type: image/png\r\n" +
                                            "Content-Length: ${body.size}\r\n" +
                                            "Connection: close\r\n\r\n"
                                    ).toByteArray(),
                                )
                                out.write(body)
                                return@startHttpServer
                            }
                        }
                    out.write(reply.toByteArray())
                }

            val sourceBase = "http://${loopback.hostAddress}:${sourceServer.localPort}"
            val client = publicPhotoImageHttpClient("test").also(closeAfter::add)

            assertFailsWith<UnsafePhotoRedirectException> {
                client.get("$sourceBase/same-origin-1.png")
            }

            withContext(AllowedPhotoOriginElement(sourceBase)) {
                val sameOrigin = client.get("$sourceBase/same-origin-1.png")
                assertEquals(HttpStatusCode.OK, sameOrigin.status)
                assertContentEquals(PNG_1X1, sameOrigin.readRawBytes())

                assertFailsWith<UnsafePhotoRedirectException> {
                    client.get("$sourceBase/cross-port.png")
                }
                assertFailsWith<UnsafePhotoRedirectException> {
                    client.get("$sourceBase/cross-host.png")
                }
            }
            assertEquals(0, targetHits.get())
        }

    private fun startHttpServer(respond: (path: String, out: java.io.OutputStream) -> Unit): ServerSocket {
        val server = ServerSocket(0, 8, loopback).also(closeAfter::add)
        thread(isDaemon = true, name = "image-redirect-test-${server.localPort}") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    socket.use { client ->
                        val reader = client.getInputStream().bufferedReader()
                        val requestLine = reader.readLine() ?: return@use
                        val path = requestLine.split(' ').getOrNull(1) ?: "/"
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        respond(path, client.getOutputStream())
                        client.getOutputStream().flush()
                    }
                }
            }
        }
        return server
    }

    private companion object {
        val PNG_1X1 =
            byteArrayOf(
                137.toByte(),
                80,
                78,
                71,
                13,
                10,
                26,
                10,
                0,
                0,
                0,
                13,
                73,
                72,
                68,
                82,
                0,
                0,
                0,
                1,
                0,
                0,
                0,
                1,
                8,
                6,
                0,
                0,
                0,
                31,
                21,
                196.toByte(),
                137.toByte(),
                0,
                0,
                0,
                13,
                73,
                68,
                65,
                84,
                120,
                156.toByte(),
                99,
                248.toByte(),
                207.toByte(),
                192.toByte(),
                240.toByte(),
                31,
                0,
                5,
                0,
                1,
                255.toByte(),
                137.toByte(),
                153.toByte(),
                61,
                29,
                0,
                0,
                0,
                0,
                73,
                69,
                78,
                68,
                174.toByte(),
                66,
                96,
                130.toByte(),
            )
    }
}
