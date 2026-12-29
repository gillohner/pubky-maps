package to.pubky.maps.net

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ImageLoadingTest {
    @AfterTest
    fun resetOfflineMode() {
        OfflineMode.set(false)
    }

    @Test
    fun crossOriginRedirectRefusedBeforeContactingTarget() =
        runTest {
            val visited = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    val url = request.url.toString()
                    visited += url
                    when (request.url.host) {
                        "files.mangrove.reviews" -> {
                            respond(
                                "",
                                HttpStatusCode.Found,
                                headersOf(HttpHeaders.Location, "https://tracker.example/pixel.png"),
                            )
                        }

                        else -> {
                            respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                        }
                    }
                }
            val client = sameOriginImageHttpClient("test", engine)
            try {
                assertFailsWith<CrossOriginRedirectException> {
                    client.get("https://files.mangrove.reviews/photo.png")
                }
                assertEquals(listOf("https://files.mangrove.reviews/photo.png"), visited)
            } finally {
                client.close()
            }
        }

    @Test
    fun sameOriginRedirectsAcrossAllRedirectStatusesSucceedAndPreservePath() =
        runTest {
            val statuses =
                listOf(
                    HttpStatusCode.MovedPermanently,
                    HttpStatusCode.Found,
                    HttpStatusCode.SeeOther,
                    HttpStatusCode.TemporaryRedirect,
                    HttpStatusCode.PermanentRedirect,
                )
            for (status in statuses) {
                val visited = mutableListOf<String>()
                val engine =
                    MockEngine { request ->
                        visited += request.url.toString()
                        when (request.url.encodedPath) {
                            "/old/photo.png" -> {
                                respond(
                                    "",
                                    status,
                                    headersOf(HttpHeaders.Location, "../v2/final.png?w=96"),
                                )
                            }

                            "/v2/final.png" -> {
                                respond(
                                    PNG_1X1,
                                    HttpStatusCode.OK,
                                    headersOf(HttpHeaders.ContentType, "image/png"),
                                )
                            }

                            else -> {
                                respond("", HttpStatusCode.NotFound)
                            }
                        }
                    }
                val client = sameOriginImageHttpClient("test", engine)
                try {
                    val response = client.get("https://files.mangrove.reviews/old/photo.png?token=old")
                    assertEquals(HttpStatusCode.OK, response.status)
                    assertContentEquals(PNG_1X1, response.readRawBytes())
                    assertEquals(
                        listOf(
                            "https://files.mangrove.reviews/old/photo.png?token=old",
                            "https://files.mangrove.reviews/v2/final.png?w=96",
                        ),
                        visited,
                    )
                } finally {
                    client.close()
                }
            }
        }

    @Test
    fun multiHopSecondCrossOriginRedirectAndSchemeDowngradeAreRefused() =
        runTest {
            val visited = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    visited += request.url.toString()
                    when (request.url.encodedPath) {
                        "/step1.png" -> {
                            respond(
                                "",
                                HttpStatusCode.Found,
                                headersOf(HttpHeaders.Location, "/step2.png"),
                            )
                        }

                        "/step2.png" -> {
                            respond(
                                "",
                                HttpStatusCode.MovedPermanently,
                                headersOf(HttpHeaders.Location, "https://other.example/steal.png"),
                            )
                        }

                        else -> {
                            respond(PNG_1X1, HttpStatusCode.OK)
                        }
                    }
                }
            val client = sameOriginImageHttpClient("test", engine)
            try {
                assertFailsWith<CrossOriginRedirectException> {
                    client.get("https://files.mangrove.reviews/step1.png")
                }
                assertEquals(
                    listOf(
                        "https://files.mangrove.reviews/step1.png",
                        "https://files.mangrove.reviews/step2.png",
                    ),
                    visited,
                )
            } finally {
                client.close()
            }
        }

    @Test
    fun schemeDowngradeAndPortChangeAndUserinfoAreRefused() =
        runTest {
            val badLocations =
                listOf(
                    "http://files.mangrove.reviews/downgrade.png",
                    "https://files.mangrove.reviews:8443/port.png",
                    "https://files.mangrove.reviews@evil.example/userinfo.png",
                    "//evil.example/protocol-relative.png",
                    "https://sub.files.mangrove.reviews/sub.png",
                )
            for (location in badLocations) {
                val visited = mutableListOf<String>()
                val engine =
                    MockEngine { request ->
                        visited += request.url.toString()
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, location))
                    }
                val client = sameOriginImageHttpClient("test", engine)
                try {
                    assertFailsWith<CrossOriginRedirectException>("Expected refusal for $location") {
                        client.get("https://files.mangrove.reviews/start.png")
                    }
                    assertEquals(listOf("https://files.mangrove.reviews/start.png"), visited)
                } finally {
                    client.close()
                }
            }
        }

    @Test
    fun multipleLocationHeadersMissingLocationAndTooManyHopsFail() =
        runTest {
            val multiEngine =
                MockEngine {
                    respond(
                        "",
                        HttpStatusCode.Found,
                        headersOf(
                            HttpHeaders.Location,
                            listOf("https://files.mangrove.reviews/a.png", "https://evil.example/b.png"),
                        ),
                    )
                }
            sameOriginImageHttpClient("test", multiEngine).use { client ->
                assertFailsWith<CrossOriginRedirectException> {
                    client.get("https://files.mangrove.reviews/start.png")
                }
            }

            val missingEngine = MockEngine { respond("", HttpStatusCode.Found) }
            sameOriginImageHttpClient("test", missingEngine).use { client ->
                assertFailsWith<CrossOriginRedirectException> {
                    client.get("https://files.mangrove.reviews/start.png")
                }
            }

            var hops = 0
            val loopEngine =
                MockEngine {
                    hops++
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/hop-$hops.png"))
                }
            sameOriginImageHttpClient("test", loopEngine).use { client ->
                assertFailsWith<CrossOriginRedirectException> {
                    client.get("https://files.mangrove.reviews/hop-0.png")
                }
                assertTrue(hops <= 6, "Expected hop limit to bound requests, saw $hops")
            }
        }

    @Test
    fun notModifiedPassesThroughWithoutRedirectFailureAndPostDoesNotRedirect() =
        runTest {
            val notModifiedEngine = MockEngine { respond("", HttpStatusCode.NotModified) }
            sameOriginImageHttpClient("test", notModifiedEngine).use { client ->
                val response = client.get("https://files.mangrove.reviews/cached.png")
                assertEquals(HttpStatusCode.NotModified, response.status)
            }

            val visited = mutableListOf<String>()
            val postEngine =
                MockEngine { request ->
                    visited += request.url.toString()
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://files.mangrove.reviews/after.png"))
                }
            sameOriginImageHttpClient("test", postEngine).use { client ->
                val response = client.post("https://files.mangrove.reviews/upload")
                assertEquals(HttpStatusCode.Found, response.status)
                assertEquals(listOf("https://files.mangrove.reviews/upload"), visited)
            }
        }

    @Test
    fun offlineModeRefusesInitialAndMidRedirectRequests() =
        runTest {
            var calls = 0
            val engine =
                MockEngine {
                    calls++
                    if (calls == 1) {
                        OfflineMode.set(true)
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/next.png"))
                    } else {
                        respond(PNG_1X1, HttpStatusCode.OK)
                    }
                }
            sameOriginImageHttpClient("test", engine).use { client ->
                assertFailsWith<OfflineModeException> {
                    client.get("https://files.mangrove.reviews/start.png")
                }
                assertEquals(1, calls)
            }

            calls = 0
            sameOriginImageHttpClient("test", engine).use { client ->
                assertFailsWith<OfflineModeException> {
                    client.get("https://files.mangrove.reviews/direct.png")
                }
                assertEquals(0, calls)
            }
        }

    @Test
    fun sameOriginRedirectPreservesExecutionContextAndCancelsOnParentCancellation() =
        runTest {
            val contexts = mutableListOf<Job>()
            val hop2Started = CompletableDeferred<Unit>()
            val hop2Cancelled = CompletableDeferred<Unit>()
            val engine =
                MockEngine { request ->
                    contexts += request.executionContext
                    when (request.url.encodedPath) {
                        "/hop1.png" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/hop2.png"))
                        }

                        else -> {
                            hop2Started.complete(Unit)
                            try {
                                CompletableDeferred<Nothing>().await()
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                hop2Cancelled.complete(Unit)
                                throw cancelled
                            }
                        }
                    }
                }
            sameOriginImageHttpClient("test", engine).use { client ->
                val job =
                    launch {
                        client.get("https://files.mangrove.reviews/hop1.png")
                    }
                hop2Started.await()
                assertEquals(2, contexts.size)
                assertSame(contexts[0], contexts[1])
                job.cancel()
                hop2Cancelled.await()
            }
        }

    @Test
    fun resolveSameOriginRedirectUrlHandlesVariantsAndRejectsBypass() {
        val base = "https://files.mangrove.reviews/a/b/photo.jpg?size=sm"
        assertEquals(
            "https://files.mangrove.reviews/a/other.jpg",
            resolveSameOriginRedirectUrl(base, "../other.jpg#frag"),
        )
        assertEquals(
            "https://files.mangrove.reviews/root.jpg?v=2",
            resolveSameOriginRedirectUrl(base, "/root.jpg?v=2"),
        )
        assertEquals(
            "https://files.mangrove.reviews/a/b/photo.jpg?size=lg",
            resolveSameOriginRedirectUrl(base, "?size=lg"),
        )
        assertEquals(
            "https://files.mangrove.reviews/a/b/next.jpg",
            resolveSameOriginRedirectUrl(base, "next.jpg"),
        )
        assertEquals(
            "https://files.mangrove.reviews/proto.jpg",
            resolveSameOriginRedirectUrl("https://files.mangrove.reviews:443/a.jpg", "//files.mangrove.reviews/proto.jpg"),
        )
        assertNull(resolveSameOriginRedirectUrl(base, "//tracker.example/x.jpg"))
        assertNull(resolveSameOriginRedirectUrl(base, "///tracker.example/x.jpg"))
        assertNull(resolveSameOriginRedirectUrl(base, "/\\tracker.example/x.jpg"))
        assertNull(resolveSameOriginRedirectUrl(base, "http://files.mangrove.reviews/x.jpg"))
        assertNull(resolveSameOriginRedirectUrl(base, "https://files.mangrove.reviews:8443/x.jpg"))
        assertNull(resolveSameOriginRedirectUrl(base, "https://files.mangrove.reviews@evil.example/x.jpg"))
        assertNull(resolveSameOriginRedirectUrl(base, "file:///etc/passwd"))
        assertNull(resolveSameOriginRedirectUrl(base, "   "))
        assertNull(resolveSameOriginRedirectUrl(base, "#only-fragment"))
    }

    @Test
    fun sameOriginRedirectsAllowUppercaseHost() =
        runTest {
            assertEquals(
                "https://files.mangrove.reviews/v2/photo.jpg",
                resolveSameOriginRedirectUrl("HTTPS://FILES.MANGROVE.REVIEWS/a/photo.jpg", "/v2/photo.jpg"),
            )
            assertEquals(
                "https://files.mangrove.reviews/v2/photo.jpg",
                resolveSameOriginRedirectUrl(
                    "HTTPS://FILES.MANGROVE.REVIEWS/a/photo.jpg",
                    "https://files.mangrove.reviews/v2/photo.jpg",
                ),
            )
            val visited = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    visited += request.url.toString()
                    when (request.url.encodedPath) {
                        "/old.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/mid.jpg"))
                        }

                        "/mid.jpg" -> {
                            respond(
                                "",
                                HttpStatusCode.MovedPermanently,
                                headersOf(HttpHeaders.Location, "https://FILES.MANGROVE.REVIEWS/final.jpg"),
                            )
                        }

                        else -> {
                            respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                        }
                    }
                }
            sameOriginImageHttpClient("test", engine).use { client ->
                val response = client.get("HTTPS://FILES.MANGROVE.REVIEWS/old.jpg")
                assertEquals(HttpStatusCode.OK, response.status)
                assertContentEquals(PNG_1X1, response.readRawBytes())
            }
            assertEquals(
                listOf(
                    "https://FILES.MANGROVE.REVIEWS/old.jpg",
                    "https://files.mangrove.reviews/mid.jpg",
                    "https://files.mangrove.reviews/final.jpg",
                ),
                visited,
            )
        }

    @Test
    fun publicPhotoRedirectsAllowPublicHttpsCrossHostAndRefuseLocalOrPlainHttp() =
        runTest {
            val visited = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    visited += request.url.toString()
                    when (request.url.toString()) {
                        "https://commons.wikimedia.org/wiki/Special:FilePath/A.jpg" -> {
                            respond(
                                "",
                                HttpStatusCode.Found,
                                headersOf(HttpHeaders.Location, "https://upload.wikimedia.org/a.jpg"),
                            )
                        }

                        "https://cdn.example/proto.jpg" -> {
                            respond(
                                "",
                                HttpStatusCode.TemporaryRedirect,
                                headersOf(HttpHeaders.Location, "//other-cdn.example/b.jpg"),
                            )
                        }

                        "https://cdn.example/rel.jpg" -> {
                            respond("", HttpStatusCode.MovedPermanently, headersOf(HttpHeaders.Location, "/v2/c.jpg"))
                        }

                        "https://cdn.example/hop1.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://other.example/hop2.jpg"))
                        }

                        "https://other.example/hop2.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://192.168.1.1/steal.jpg"))
                        }

                        else -> {
                            respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                        }
                    }
                }
            publicPhotoImageHttpClient("test", engine).use { client ->
                val wikimedia = client.get("https://commons.wikimedia.org/wiki/Special:FilePath/A.jpg")
                assertEquals(HttpStatusCode.OK, wikimedia.status)
                assertContentEquals(PNG_1X1, wikimedia.readRawBytes())

                val proto = client.get("https://cdn.example/proto.jpg")
                assertEquals(HttpStatusCode.OK, proto.status)
                assertContentEquals(PNG_1X1, proto.readRawBytes())

                val rel = client.get("https://cdn.example/rel.jpg")
                assertEquals(HttpStatusCode.OK, rel.status)
                assertContentEquals(PNG_1X1, rel.readRawBytes())

                visited.clear()
                assertFailsWith<UnsafePhotoRedirectException> {
                    client.get("https://cdn.example/hop1.jpg")
                }
                assertEquals(listOf("https://cdn.example/hop1.jpg", "https://other.example/hop2.jpg"), visited)

                visited.clear()
                for (badInitial in listOf(
                    "http://cdn.example/a.jpg",
                    "https://127.0.0.1/a.jpg",
                    "https://localhost/a.jpg",
                    "https://nas.local/a.jpg",
                    "https://192.168.1.1/a.jpg",
                )) {
                    assertFailsWith<UnsafePhotoRedirectException>("Expected initial refusal for $badInitial") {
                        client.get(badInitial)
                    }
                }
                assertEquals(emptyList(), visited)
            }

            val badRedirectTargets =
                listOf(
                    "http://upload.wikimedia.org/a.jpg",
                    "http://localhost/a.jpg",
                    "https://localhost/a.jpg",
                    "https://127.0.0.1/a.jpg",
                    "https://10.0.0.1/a.jpg",
                    "https://192.168.1.1/a.jpg",
                    "https://[::1]/a.jpg",
                    "https://nas.local/a.jpg",
                    "https://host.internal/a.jpg",
                    "https://router/a.jpg",
                    "https://a%2Elocalhost/a.jpg",
                    "https://user@other.example/a.jpg",
                    "file:///etc/passwd",
                    "//127.0.0.1/a.jpg",
                    "https://a..b.com/a.jpg",
                )
            for (location in badRedirectTargets) {
                val hopVisited = mutableListOf<String>()
                val hopEngine =
                    MockEngine { request ->
                        hopVisited += request.url.toString()
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, location))
                    }
                publicPhotoImageHttpClient("test", hopEngine).use { client ->
                    assertFailsWith<UnsafePhotoRedirectException>("Expected redirect refusal for $location") {
                        client.get("https://cdn.example/start.jpg")
                    }
                    assertEquals(listOf("https://cdn.example/start.jpg"), hopVisited)
                }
            }
        }

    @Test
    fun publicPhotoRedirectsAllowScopedLocalPanoramaxOriginOnlyOnItsOwnOrigin() =
        runTest {
            val visited = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    visited += request.url.toString()
                    when (request.url.toString()) {
                        "http://127.0.0.1:18492/thumb.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/v2/thumb.jpg"))
                        }

                        "http://127.0.0.1:18492/escape.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://127.0.0.1:9050/secret.jpg"))
                        }

                        "http://127.0.0.1:18492/to-lan.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://192.168.1.1/secret.jpg"))
                        }

                        "http://127.0.0.1:18492/to-public-then-local.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://cdn.example/public-bounce.jpg"))
                        }

                        "https://cdn.example/public-bounce.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://127.0.0.1:18492/secret.jpg"))
                        }

                        "http://127.0.0.1:18492/to-public-ok.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://cdn.example/public-ok.jpg"))
                        }

                        "https://cdn.example/public-to-local.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://127.0.0.1:18492/secret.jpg"))
                        }

                        else -> {
                            respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                        }
                    }
                }
            publicPhotoImageHttpClient("test", engine).use { client ->
                withContext(AllowedPhotoOriginElement("http://127.0.0.1:18492")) {
                    val ok = client.get("http://127.0.0.1:18492/thumb.jpg")
                    assertEquals(HttpStatusCode.OK, ok.status)
                    assertContentEquals(PNG_1X1, ok.readRawBytes())

                    val publicOk = client.get("http://127.0.0.1:18492/to-public-ok.jpg")
                    assertEquals(HttpStatusCode.OK, publicOk.status)
                    assertContentEquals(PNG_1X1, publicOk.readRawBytes())

                    visited.clear()
                    assertFailsWith<UnsafePhotoRedirectException> {
                        client.get("http://127.0.0.1:18492/escape.jpg")
                    }
                    assertEquals(listOf("http://127.0.0.1:18492/escape.jpg"), visited)

                    visited.clear()
                    assertFailsWith<UnsafePhotoRedirectException> {
                        client.get("http://127.0.0.1:18492/to-lan.jpg")
                    }
                    assertEquals(listOf("http://127.0.0.1:18492/to-lan.jpg"), visited)

                    visited.clear()
                    assertFailsWith<UnsafePhotoRedirectException> {
                        client.get("http://127.0.0.1:18492/to-public-then-local.jpg")
                    }
                    assertEquals(
                        listOf("http://127.0.0.1:18492/to-public-then-local.jpg", "https://cdn.example/public-bounce.jpg"),
                        visited,
                    )

                    visited.clear()
                    assertFailsWith<UnsafePhotoRedirectException> {
                        client.get("https://cdn.example/public-to-local.jpg")
                    }
                    assertEquals(listOf("https://cdn.example/public-to-local.jpg"), visited)
                }
            }
        }

    @Test
    fun publicPhotoRedirectsAllowSingleTrailingDotOnPublicHostAndRejectDoubleDot() =
        runTest {
            val visited = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    visited += request.url.toString()
                    when (request.url.toString()) {
                        "https://example.org./photo.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://cdn.example./next.jpg"))
                        }

                        "https://cdn.example./next.jpg" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/final.jpg"))
                        }

                        else -> {
                            respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                        }
                    }
                }
            publicPhotoImageHttpClient("test", engine).use { client ->
                val ok = client.get("https://example.org./photo.jpg")
                assertEquals(HttpStatusCode.OK, ok.status)
                assertContentEquals(PNG_1X1, ok.readRawBytes())
                assertEquals(
                    listOf(
                        "https://example.org./photo.jpg",
                        "https://cdn.example./next.jpg",
                        "https://cdn.example./final.jpg",
                    ),
                    visited,
                )

                for (badInitial in listOf(
                    "https://example.org../bad.jpg",
                    "https://localhost./bad.jpg",
                    "https://127.0.0.1./bad.jpg",
                )) {
                    assertFailsWith<UnsafePhotoRedirectException>("Expected initial refusal for $badInitial") {
                        client.get(badInitial)
                    }
                }
            }
            assertEquals(
                "https://example.org./b.jpg",
                resolvePublicPhotoRedirectUrl("https://example.org./a.jpg", "/b.jpg"),
            )
            assertEquals(
                "https://cdn.example./b.jpg",
                resolvePublicPhotoRedirectUrl("https://example.org./a.jpg", "https://cdn.example./b.jpg"),
            )
            assertNull(resolvePublicPhotoRedirectUrl("https://example.org./a.jpg", "https://example.org../b.jpg"))
            assertNull(resolvePublicPhotoRedirectUrl("https://example.org./a.jpg", "https://localhost./b.jpg"))
            assertNull(resolvePublicPhotoRedirectUrl("https://example.org./a.jpg", "https://127.0.0.1./b.jpg"))
            assertNull(
                resolvePublicPhotoRedirectUrl(
                    "https://cdn.example/a.jpg",
                    "http://127.0.0.1:18492/secret.jpg",
                    "http://127.0.0.1:18492",
                ),
            )
        }

    @Test
    fun resolvePublicPhotoRedirectUrlHandlesLongQueryStringsAndRejectsInvalidHosts() {
        val base = "https://commons.wikimedia.org/a/b/photo.jpg"
        val longQuery = "sig=" + "a".repeat(2500)
        assertEquals(
            "https://upload.wikimedia.org/final.jpg?$longQuery",
            resolvePublicPhotoRedirectUrl(base, "https://upload.wikimedia.org/final.jpg?$longQuery"),
        )
        assertNull(resolvePublicPhotoRedirectUrl(base, "https://127.0.0.1/a.jpg"))
        assertNull(resolvePublicPhotoRedirectUrl(base, "https://a..b.com/a.jpg"))
        assertEquals(
            "http://127.0.0.1:18492/b.jpg",
            resolvePublicPhotoRedirectUrl("http://127.0.0.1:18492/a.jpg", "/b.jpg", "http://127.0.0.1:18492"),
        )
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
