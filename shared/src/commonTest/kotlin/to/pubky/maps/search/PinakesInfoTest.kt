package to.pubky.maps.search

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.ServerCheck
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class PinakesInfoTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val requests = ArrayList<String>()

    /** A client whose every request is answered by [answer]. */
    private fun client(answer: suspend MockRequestHandleScope.() -> HttpResponseData) =
        HttpClient(
            MockEngine { request ->
                requests += "${request.method.value} ${request.url} ${request.headers[HttpHeaders.Accept]}"
                answer()
            },
        )

    private fun infoWith(shape: Int) =
        Fixtures.read("info.pinakes.json").replace("\"api_shape\": 2", "\"api_shape\": $shape").also {
            check(it.contains("\"api_shape\": $shape"))
        }

    @Test
    fun theRecordedInfoOfTheDevelopmentServerIsRead() {
        val info = parsePinakesInfo(Fixtures.read("info.pinakes.json"))

        assertEquals("0.2.0", info.version)
        assertEquals(PINAKES_API_SHAPE, info.apiShape)
        assertEquals(PinakesLimits(lookup = 500, searchPage = 500), info.limits)
        assertEquals(
            setOf("web", "pubky", "geo", "osm", "event", "calendar", "media", "isbn", "doi", "nostr", "activitypub", "official"),
            info.resolves,
        )
    }

    @Test
    fun theKindsOfLinkAServerReadsOnDemandAreReadAndAnAnswerWithoutThemSaysNothing() {
        val base = """"version":"0.3.0","api_shape":2"""
        assertEquals(null, parsePinakesInfo("{$base}").resolves, "an older Pinakes names none")
        assertEquals(null, parsePinakesInfo("""{$base,"resolves":null}""").resolves)
        assertEquals(null, parsePinakesInfo("""{$base,"resolves":"osm"}""").resolves, "no list")
        assertEquals(emptySet(), parsePinakesInfo("""{$base,"resolves":[]}""").resolves, "it reads none")
        assertEquals(setOf("osm", "web"), parsePinakesInfo("""{$base,"resolves":[" OSM ","web",3,null,{"kind":"geo"}]}""").resolves)
    }

    @Test
    fun aServerIsAskedToReadALinkOfAKindItNamesOrWhenItNamesNone() {
        assertEquals(true, mayResolve(null, PINAKES_RESOLVES_OSM))
        assertEquals(true, mayResolve(setOf("web", "osm"), PINAKES_RESOLVES_OSM))
        assertEquals(false, mayResolve(setOf("web"), PINAKES_RESOLVES_OSM))
        assertEquals(false, mayResolve(emptySet(), PINAKES_RESOLVES_OSM))
    }

    @Test
    fun limitsTheAppCannotUseAreLeftOutAndTheServerIsStillRead() {
        val base = """"version":"0.3.0","api_shape":2"""
        assertEquals(PinakesLimits(), parsePinakesInfo("{$base}").limits, "an older Pinakes names no limits")
        assertEquals(PinakesLimits(), parsePinakesInfo("""{$base,"limits":null}""").limits)
        assertEquals(PinakesLimits(), parsePinakesInfo("""{$base,"limits":[100]}""").limits)
        assertEquals(
            PinakesLimits(lookup = 100),
            parsePinakesInfo("""{$base,"limits":{"lookup":100,"search_page":0}}""").limits,
        )
        assertEquals(
            PinakesLimits(searchPage = 50),
            parsePinakesInfo("""{$base,"limits":{"lookup":"100","search_page":50}}""").limits,
        )
        assertEquals(PinakesLimits(), parsePinakesInfo("""{$base,"limits":{"lookup":-1,"search_page":2.5}}""").limits)
    }

    @Test
    fun anAnswerWithoutAVersionOrACardShapeIsNoInfo() {
        assertFailsWith<IllegalArgumentException> { parsePinakesInfo("""{"api_shape":2}""") }
        assertFailsWith<IllegalArgumentException> { parsePinakesInfo("""{"version":"0.2.0"}""") }
        assertFailsWith<IllegalArgumentException> { parsePinakesInfo("""{"version":" ","api_shape":2}""") }
        assertFailsWith<IllegalArgumentException> { parsePinakesInfo("<html>Photon</html>") }
    }

    @Test
    fun theInfoIsAskedUnderTheServersOwnPath() {
        assertEquals("https://pinakes.test/v1/info", pinakesInfoUrl("https://pinakes.test"))
        assertEquals("https://pinakes.test/v1/info", pinakesInfoUrl("https://pinakes.test/"))
        assertEquals("https://example.org/pinakes/v1/info", pinakesInfoUrl("https://example.org/pinakes"))
    }

    @Test
    fun aPinakesInTheShapeTheAppReadsIsAccepted() =
        runTest {
            val check =
                checkPinakesServer(client { respond(Fixtures.read("info.pinakes.json"), HttpStatusCode.OK, json) }, "https://pinakes.test")

            assertEquals(ServerCheck.Accepted, check)
            assertEquals(listOf("GET https://pinakes.test/v1/info application/json"), requests)
        }

    @Test
    fun aPinakesInAnotherCardShapeIsRefusedWithItsVersionAndShape() =
        runTest {
            for (shape in listOf(1, 3)) {
                val check = checkPinakesServer(client { respond(infoWith(shape), HttpStatusCode.OK, json) }, "https://pinakes.test")

                assertEquals(
                    ServerCheck.Refused(
                        "This Pinakes (version 0.2.0) sends places in a form Pubky Maps cannot read (card shape $shape, not 2).",
                    ),
                    check,
                )
            }
        }

    @Test
    fun anAddressThatAnswersAsSomethingElseIsRefused() =
        runTest {
            val notPinakes = ServerCheck.Refused("This address does not answer as a Pinakes server.")
            // Photon's or a web site's 404, a web page, JSON of another service.
            assertEquals(notPinakes, checkPinakesServer(client { respondError(HttpStatusCode.NotFound) }, "https://photon.test"))
            assertEquals(notPinakes, checkPinakesServer(client { respond("<html>Hello</html>", HttpStatusCode.OK) }, "https://web.test"))
            assertEquals(
                notPinakes,
                checkPinakesServer(client { respond("""{"features":[]}""", HttpStatusCode.OK, json) }, "https://photon.test"),
            )
            assertEquals(notPinakes, checkPinakesServer(client { respondError(HttpStatusCode.Forbidden) }, "https://closed.test"))
        }

    @Test
    fun anAddressThatDoesNotAnswerIsUnreachableAndMayBeAddedAnyway() =
        runTest {
            val noAnswer = checkPinakesServer(client { throw okio.IOException("connection refused") }, "https://down.test")
            assertEquals(ServerCheck.Unreachable("No answer from this address. Check it, or add it anyway."), noAnswer)

            for (status in listOf(HttpStatusCode.ServiceUnavailable, HttpStatusCode.TooManyRequests, HttpStatusCode.RequestTimeout)) {
                val check = checkPinakesServer(client { respondError(status) }, "https://busy.test")
                val unreachable = assertIs<ServerCheck.Unreachable>(check)
                assertEquals(
                    "This server answered with an error (HTTP ${status.value}). Try again later, or add it anyway.",
                    unreachable.reason,
                )
            }
        }

    @Test
    fun theInfoReadSaysWhatTheServerAnswered() =
        runTest {
            val other = readPinakesInfo(client { respond(infoWith(3), HttpStatusCode.OK, json) }, "https://pinakes.test")
            assertIs<PinakesInfoRead.Read>(other)
            assertEquals(PinakesInfo("0.2.0", 3, PinakesLimits(lookup = 500, searchPage = 500)), other.info.copy(resolves = null))
            assertEquals(true, other.info.resolves?.contains(PINAKES_RESOLVES_OSM), "what it reads on demand is read too")
            assertEquals(listOf("GET https://pinakes.test/v1/info application/json"), requests)

            assertEquals(PinakesInfoRead.NotPinakes, readPinakesInfo(client { respondError(HttpStatusCode.NotFound) }, "https://old.test"))
            assertEquals(
                PinakesInfoRead.Unreachable(status = 503),
                readPinakesInfo(client { respondError(HttpStatusCode.ServiceUnavailable) }, "https://busy.test"),
            )
            assertEquals(
                PinakesInfoRead.Unreachable(status = null),
                readPinakesInfo(client { throw okio.IOException("connection refused") }, "https://down.test"),
            )
        }
}
