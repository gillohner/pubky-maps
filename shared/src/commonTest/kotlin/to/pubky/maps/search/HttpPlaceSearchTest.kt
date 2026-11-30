package to.pubky.maps.search

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.UserAgent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class HttpPlaceSearchTest {
    private class FakeClock(
        var now: Instant = Instant.fromEpochSeconds(1_800_000_000),
    ) : Clock {
        override fun now(): Instant = now
    }

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val requests = ArrayList<String>()
    private val userAgents = ArrayList<String?>()

    /** Serves by host: "ok" hosts answer the Kunsthaus fixture, others as [behaviour] says. */
    private fun search(
        photon: List<String>,
        pinakes: List<String>,
        clock: FakeClock = FakeClock(),
        behaviour: (host: String) -> String = { "ok" },
    ): HttpPlaceSearch {
        val engine =
            MockEngine { request ->
                requests += request.url.toString()
                userAgents += request.headers[HttpHeaders.UserAgent]
                when (behaviour(request.url.host)) {
                    "ok" -> {
                        val body =
                            if (request.url.encodedPath.endsWith(
                                    "/api",
                                )
                            ) {
                                Fixtures.read("kunsthaus.photon.json")
                            } else {
                                Fixtures.read("kunsthaus.pinakes.json")
                            }
                        respond(body, HttpStatusCode.OK, json)
                    }

                    "500" -> {
                        respondError(HttpStatusCode.InternalServerError)
                    }

                    "429" -> {
                        respond("{\"error\":\"slow down\"}", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30"))
                    }

                    "html" -> {
                        respond("<html>blocked</html>", HttpStatusCode.OK)
                    }

                    else -> {
                        throw okio.IOException("connection refused")
                    }
                }
            }
        val client = HttpClient(engine) { install(UserAgent) { agent = searchUserAgent("1.2.3") } }
        return HttpPlaceSearch(client, { photon }, { pinakes }, { "de" }, clock)
    }

    @Test
    fun bothSourcesAnswerWithTheAppsUserAgent() =
        runTest {
            val s = search(listOf("https://photon.test"), listOf("https://pinakes.test"))
            val photon = s.photon("kunsthaus", Fixtures.zurich)
            val pinakes = s.pinakes("kunsthaus", Fixtures.zurich, viewer = null)
            assertEquals("Kunsthaus", (photon as SourceAnswer.Answered).value.first().title)
            assertEquals("https://photon.test", photon.server)
            assertEquals("Kunsthaus", (pinakes as SourceAnswer.Answered).value.first().name)
            assertEquals(listOf<String?>("PubkyMaps/1.2.3", "PubkyMaps/1.2.3"), userAgents)
            assertTrue(requests[0].startsWith("https://photon.test/api?q=kunsthaus&lat=47.3769&lon=8.5417&zoom=13&limit=10&lang=de"))
            assertTrue(requests[1].startsWith("https://pinakes.test/v1/search?q=kunsthaus&type=Place"))
        }

    @Test
    fun aFailingServerHandsOverToTheNextOne() =
        runTest {
            for (failure in listOf("500", "down", "html")) {
                requests.clear()
                val s = search(listOf("https://bad.test", "https://good.test"), emptyList()) { if (it == "bad.test") failure else "ok" }
                val answer = s.photon("kunsthaus", Fixtures.zurich)
                assertEquals("https://good.test", (answer as SourceAnswer.Answered).server, failure)
                assertEquals(listOf("bad.test", "good.test"), requests.map { it.substringAfter("://").substringBefore('/') })
            }
        }

    @Test
    fun everyServerFailingIsUnreachable() =
        runTest {
            val s = search(listOf("https://a.test"), listOf("https://b.test", "https://c.test")) { "down" }
            assertIs<SourceAnswer.Unreachable>(s.photon("kunsthaus", Fixtures.zurich))
            assertIs<SourceAnswer.Unreachable>(s.pinakes("kunsthaus", Fixtures.zurich, null))
            assertEquals(3, requests.size)
        }

    @Test
    fun aServerThatSaidTooManyRequestsIsLeftAloneForItsRetryAfter() =
        runTest {
            val clock = FakeClock()
            var busy = true
            val s =
                search(emptyList(), listOf("https://busy.test", "https://spare.test"), clock) {
                    if (it == "busy.test" &&
                        busy
                    ) {
                        "429"
                    } else {
                        "ok"
                    }
                }
            assertEquals("https://spare.test", (s.pinakes("zoo", Fixtures.zurich, null) as SourceAnswer.Answered).server)
            busy = false
            requests.clear()
            clock.now += 20.seconds
            assertEquals("https://spare.test", (s.pinakes("zoo", Fixtures.zurich, null) as SourceAnswer.Answered).server)
            assertEquals(1, requests.size)
            clock.now += 11.seconds
            assertEquals("https://busy.test", (s.pinakes("zoo", Fixtures.zurich, null) as SourceAnswer.Answered).server)
        }

    @Test
    fun theServerListIsReadAtEverySearch() =
        runTest {
            var servers = listOf("https://one.test")
            val engine =
                MockEngine { request ->
                    requests += request.url.host
                    respond(Fixtures.read("zoo.photon.json"), HttpStatusCode.OK, json)
                }
            val s = HttpPlaceSearch(HttpClient(engine), { servers }, { emptyList() }, { "en" })
            s.photon("zoo", Fixtures.zurich)
            servers = listOf("https://two.test")
            s.photon("zoo", Fixtures.zurich)
            assertEquals(listOf("one.test", "two.test"), requests)
        }

    @Test
    fun theViewsRequestAsksEachSourceForTheBox() =
        runTest {
            val s = search(listOf("https://photon.test"), listOf("https://pinakes.test"))
            assertIs<SourceAnswer.Answered<*>>(s.photon("cafe", Fixtures.oldTownArea, within = Fixtures.oldTown))
            assertIs<SourceAnswer.Answered<*>>(s.pinakes("cafe", Fixtures.oldTownArea, viewer = null, within = Fixtures.oldTown))
            assertEquals(2, requests.size)
            assertTrue("bbox=8.5418%2C47.3692%2C8.5462%2C47.3758" in requests[0], requests[0])
            assertTrue("bbox=8.5418%2C47.3692%2C8.5462%2C47.3758" in requests[1] && "near=" !in requests[1], requests[1])
            // The near request has no box.
            requests.clear()
            s.photon("cafe", Fixtures.oldTownArea)
            assertTrue("bbox" !in requests.single())
        }

    @Test
    fun aPlaceInBothAnswersKeepsItsBetterPosition() {
        val view = Fixtures.photon("cafe-oldtown-view")
        val near = Fixtures.photon("cafe-oldtown")
        val merged = mergePhotonAnswers(view, near)
        // Café Zähringer: at 2 in the view's answer, at 8 in the near one.
        assertEquals(2, view.single { it.title == "Café Zähringer" }.rank)
        assertEquals(8, near.single { it.title == "Café Zähringer" }.rank)
        assertEquals(2, merged.single { it.title == "Café Zähringer" }.rank)
        // Café Wühre: tenth in the near answer, better than a twelfth in the view's.
        val wuehre = near.single { it.title == "Café Wühre" }
        assertEquals(9, wuehre.rank)
        assertEquals(9, mergePhotonAnswers(listOf(wuehre.copy(rank = 12)), near).first().rank)
        val card = Fixtures.pinakes("kunsthaus").first()
        val cards =
            mergePinakesAnswers(
                listOf(card.copy(rank = 3)),
                listOf(card.copy(rank = 0), card.copy(uri = "https://example.org/other", rank = 1)),
            )
        assertEquals(listOf(0, 1), cards.map { it.rank })
        assertEquals(listOf(card.uri, "https://example.org/other"), cards.map { it.uri })
    }

    @Test
    fun piecesOfOneStreetFromTheTwoAnswersAreOneStreet() {
        val piece = { id: Long, rank: Int ->
            PhotonPlace(
                osm = OsmId(OsmType.Way, id),
                name = "Niederdorfstrasse",
                point = GeoPoint(47.373, 8.544),
                osmKey = "highway",
                osmValue = "pedestrian",
                type = "street",
                street = null,
                houseNumber = null,
                postcode = "8001",
                city = "Zürich",
                state = null,
                country = null,
                rank = rank,
            )
        }
        assertEquals(1, mergePhotonAnswers(listOf(piece(1, 2)), listOf(piece(2, 0))).size)
    }
}
