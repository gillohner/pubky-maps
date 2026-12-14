package to.pubky.maps.offline.regions

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpRegionFetchTest {
    private val file = ByteArray(1_000) { (it * 7).toByte() }
    private val requests = mutableListOf<HttpRequestData>()

    private class Collected : PartSink {
        var bytes = ByteArray(0)
        var restarts = 0

        override suspend fun restart() {
            restarts++
            bytes = ByteArray(0)
        }

        override suspend fun write(
            bytes: ByteArray,
            count: Int,
        ) {
            this.bytes += bytes.copyOf(count)
        }
    }

    private fun fetcher(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): HttpRegionFetch =
        HttpRegionFetch {
            HttpClient(
                MockEngine { request ->
                    requests += request
                    handler(request)
                },
            ) { expectSuccess = false }
        }

    /** A server that honours ranges, as GitHub's release files do. */
    private fun MockRequestHandleScope.ranged(request: HttpRequestData): HttpResponseData {
        val range =
            request.headers[HttpHeaders.Range] ?: return respond(file, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "1000"))
        val from = range.removePrefix("bytes=").removeSuffix("-").toInt()
        return respond(
            file.copyOfRange(from, file.size),
            HttpStatusCode.PartialContent,
            headersOf(HttpHeaders.ContentRange, "bytes $from-999/1000"),
        )
    }

    @Test
    fun fetchesAWholeFile() =
        runTest {
            val sink = Collected()
            assertEquals(FetchResult.Done, fetcher { ranged(it) }.fetch("https://packs.example/a", 0, 1_000, sink))
            assertTrue(file.contentEquals(sink.bytes))
            assertNull(requests.single().headers[HttpHeaders.Range])
            // Never compressed on the way: the length must be the file's.
            assertEquals("identity", requests.single().headers[HttpHeaders.AcceptEncoding])
        }

    @Test
    fun asksForTheRestOfAFile() =
        runTest {
            val sink = Collected()
            assertEquals(FetchResult.Done, fetcher { ranged(it) }.fetch("https://packs.example/a", 400, 1_000, sink))
            assertEquals("bytes=400-", requests.single().headers[HttpHeaders.Range])
            assertTrue(file.copyOfRange(400, 1_000).contentEquals(sink.bytes))
            assertEquals(0, sink.restarts)
        }

    @Test
    fun aServerWithoutRangesSendsTheFileFromItsStart() =
        runTest {
            val sink = Collected()
            val result =
                fetcher { respond(file, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "1000")) }
                    .fetch("https://packs.example/a", 400, 1_000, sink)
            assertEquals(FetchResult.Done, result)
            assertEquals(1, sink.restarts)
            assertTrue(file.contentEquals(sink.bytes))
        }

    @Test
    fun passesOverAnAddressWithAnotherFile() =
        runTest {
            // Another size, said before a byte is kept.
            for (offset in listOf(0L, 400L)) {
                val sink = Collected()
                val result = fetcher { ranged(it) }.fetch("https://packs.example/a", offset, 1_200, sink)
                assertIs<FetchResult.Unavailable>(result)
                assertEquals(false, result.gone)
                assertEquals(0, sink.bytes.size)
            }
            // A range that does not start where asked.
            val shifted =
                fetcher { respond(file, HttpStatusCode.PartialContent, headersOf(HttpHeaders.ContentRange, "bytes 0-999/1000")) }
                    .fetch("https://packs.example/a", 400, 1_000, Collected())
            assertIs<FetchResult.Unavailable>(shifted)
            // No Content-Range at all on a 206.
            assertIs<FetchResult.Unavailable>(
                fetcher { respond(file, HttpStatusCode.PartialContent) }.fetch("https://packs.example/a", 400, 1_000, Collected()),
            )
            // The range starts beyond the server's file.
            assertIs<FetchResult.Unavailable>(
                fetcher {
                    respondError(
                        HttpStatusCode.RequestedRangeNotSatisfiable,
                    )
                }.fetch("https://packs.example/a", 400, 1_000, Collected()),
            )
        }

    @Test
    fun neverKeepsMoreThanTheFilesSize() =
        runTest {
            // No length said, and a body longer than the file.
            val sink = Collected()
            val result = fetcher { respond(ByteArray(5_000), HttpStatusCode.OK) }.fetch("https://packs.example/a", 0, 1_000, sink)
            assertIs<FetchResult.Unavailable>(result)
            assertTrue(sink.bytes.size <= 1_000)
        }

    @Test
    fun tellsGoneFromBusy() =
        runTest {
            suspend fun resultOf(status: HttpStatusCode) =
                fetcher { respondError(status) }.fetch("https://packs.example/a", 0, 1_000, Collected())
            assertEquals(FetchResult.Unavailable("The file is no longer on the server.", gone = true), resultOf(HttpStatusCode.NotFound))
            assertEquals(true, (resultOf(HttpStatusCode.Gone) as FetchResult.Unavailable).gone)
            assertEquals(false, (resultOf(HttpStatusCode.Forbidden) as FetchResult.Unavailable).gone)
            assertIs<FetchResult.Error>(resultOf(HttpStatusCode.TooManyRequests))
            assertIs<FetchResult.Error>(resultOf(HttpStatusCode.BadGateway))
        }

    @Test
    fun aBrokenConnectionIsAnErrorNotACrash() =
        runTest {
            assertEquals(
                FetchResult.Error("The connection was lost."),
                fetcher { throw IOException("reset") }.fetch("https://packs.example/a", 0, 1_000, Collected()),
            )
            assertEquals(
                FetchResult.Error("The server could not be reached."),
                fetcher { throw IllegalStateException("no route") }.fetch("https://packs.example/a", 0, 1_000, Collected()),
            )
        }

    @Test
    fun fetchesTheListAndRefusesOneThatIsTooLarge() =
        runTest {
            val client = HttpClient(MockEngine { respond("""{"manifest":"{}","signature":""}""") }) { expectSuccess = false }
            assertEquals("""{"manifest":"{}","signature":""}""", fetchManifest(client, "https://a.example/regions.json").decodeToString())
            val missing = HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }) { expectSuccess = false }
            assertFailsWith<IOException> { fetchManifest(missing, "https://a.example/regions.json") }
            val huge = HttpClient(MockEngine { respond(ByteArray(MAX_MANIFEST_BYTES + 1)) }) { expectSuccess = false }
            assertFailsWith<IOException> { fetchManifest(huge, "https://a.example/regions.json") }
        }
}
