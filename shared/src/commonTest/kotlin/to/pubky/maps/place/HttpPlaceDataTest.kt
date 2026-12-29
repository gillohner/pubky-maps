package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import to.pubky.maps.TestClock
import to.pubky.maps.search.PinakesLimits
import to.pubky.maps.search.SourceAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class HttpPlaceDataTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val zurich = GeoBox(8.5375, 47.3625, 8.55, 47.375)

    @Test
    fun theMapAsksOnlyForPlacesSomeoneReferencedOnPubkyMostActiveFirst() =
        runTest {
            val asked = ArrayList<Url>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url
                        respond(PlaceFixtures.read("pinakes-bbox-zurich.json"), HttpStatusCode.OK, json)
                    },
                )
            val data = HttpPlaceData(client, { listOf("https://pinakes.example.org") }, { emptyList() })

            val answer = data.placesIn(zurich, cursor = "next")

            assertIs<SourceAnswer.Answered<MapPlacesPage>>(answer)
            val query = asked.single().parameters
            assertEquals("Place", query["type"])
            // Pinakes' catalogues hold every OSM point of interest; only referenced ones are Pubky places.
            assertEquals("true", query["referenced"])
            // At the cap, the most active places are the ones kept.
            assertEquals("activity", query["sort"])
            assertEquals("8.5375,47.3625,8.55,47.375", query["bbox"])
            assertEquals("next", query["cursor"])
        }

    @Test
    fun aPinakesThatRefusesTheFilterIsNeverAskedWithoutIt() =
        runTest {
            val asked = ArrayList<Url>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url
                        if (request.url.host == "old.example.org") {
                            respond("""{"error":"a query parameter could not be read"}""", HttpStatusCode.BadRequest, json)
                        } else {
                            respond(PlaceFixtures.read("pinakes-bbox-zurich.json"), HttpStatusCode.OK, json)
                        }
                    },
                )
            val data =
                HttpPlaceData(
                    client,
                    { listOf("https://old.example.org", "https://pinakes.example.org") },
                    { emptyList() },
                )

            val answer = data.placesIn(zurich, cursor = null)

            assertIs<SourceAnswer.Answered<MapPlacesPage>>(answer)
            assertEquals("https://pinakes.example.org", answer.server)
            // The next server is asked, with the filter: an unfiltered answer would badge every point of interest.
            assertEquals(listOf("old.example.org", "pinakes.example.org"), asked.map { it.host })
            assertEquals(listOf("true", "true"), asked.map { it.parameters["referenced"] })
        }

    @Test
    fun cardsAreAskedTogetherInOneLookup() =
        runTest {
            val asked = ArrayList<Pair<Url, String>>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url to request.body.toByteArray().decodeToString()
                        respond(PlaceFixtures.read("pinakes-lookup-zurich.json"), HttpStatusCode.OK, json)
                    },
                )
            val data = HttpPlaceData(client, { listOf("https://pinakes.example.org") }, { emptyList() })
            val museum = "https://www.openstreetmap.org/relation/3768127"
            val cafe = "https://www.openstreetmap.org/node/270803095"

            val answer = data.cards(listOf(museum, cafe, museum))

            assertIs<SourceAnswer.Answered<List<PlaceCardInfo>>>(answer)
            assertEquals(4, answer.value.size)
            val (url, body) = asked.single()
            assertEquals("/v1/resources/lookup", url.encodedPath)
            // Each link once.
            assertEquals("""{"uris":["$museum","$cafe"]}""", body)
        }

    @Test
    fun aServerWithASmallerLookupLimitGetsTheLinksInTurnsOfItsSize() =
        runTest {
            val asked = ArrayList<Pair<String, Int>>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        val body = request.body.toByteArray().decodeToString()
                        val links =
                            Json
                                .parseToJsonElement(body)
                                .jsonObject
                                .getValue("uris")
                                .jsonArray
                        asked += request.url.host to links.size
                        val limit = if (request.url.host == "small.example.org") 2 else LOOKUP_BATCH
                        if (links.size > limit) {
                            respond("""{"error":"too many uris"}""", HttpStatusCode.BadRequest, json)
                        } else {
                            respond(PlaceFixtures.read("pinakes-lookup-zurich.json"), HttpStatusCode.OK, json)
                        }
                    },
                )
            val data =
                HttpPlaceData(
                    client,
                    { listOf("https://small.example.org", "https://pinakes.example.org") },
                    { emptyList() },
                    pinakesLimits = { server -> if (server == "https://small.example.org") PinakesLimits(lookup = 2) else null },
                )
            val links = (1..5).map { "https://www.openstreetmap.org/node/$it" }

            val answer = data.cards(links)

            // Three lookups of the server's size, not one it refuses and hands to the next server.
            assertIs<SourceAnswer.Answered<List<PlaceCardInfo>>>(answer)
            assertEquals("https://small.example.org", answer.server)
            assertEquals(listOf("small.example.org" to 2, "small.example.org" to 2, "small.example.org" to 1), asked)
            assertEquals(3 * 4, answer.value.size, "the cards of every turn")
        }

    @Test
    fun aTurnThatFailsHandsTheWholeLookupToTheNextServer() =
        runTest {
            val asked = ArrayList<Pair<String, Int>>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        val body = request.body.toByteArray().decodeToString()
                        val links =
                            Json
                                .parseToJsonElement(body)
                                .jsonObject
                                .getValue("uris")
                                .jsonArray
                        asked += request.url.host to links.size
                        if (request.url.host == "small.example.org" && asked.size > 1) {
                            respond("", HttpStatusCode.TooManyRequests)
                        } else {
                            respond(PlaceFixtures.read("pinakes-lookup-zurich.json"), HttpStatusCode.OK, json)
                        }
                    },
                )
            val data =
                HttpPlaceData(
                    client,
                    { listOf("https://small.example.org", "https://pinakes.example.org") },
                    { emptyList() },
                    pinakesLimits = { server -> if (server == "https://small.example.org") PinakesLimits(lookup = 2) else null },
                )

            val answer = data.cards((1..5).map { "https://www.openstreetmap.org/node/$it" })

            // No half answer: the next server is asked for every link, in one lookup of the app's size.
            assertIs<SourceAnswer.Answered<List<PlaceCardInfo>>>(answer)
            assertEquals("https://pinakes.example.org", answer.server)
            assertEquals(listOf("small.example.org" to 2, "small.example.org" to 2, "pinakes.example.org" to 5), asked)
            assertEquals(4, answer.value.size)
        }

    @Test
    fun aPageLimitAboveTheAppsOwnPageChangesNothing() =
        runTest {
            val asked = ArrayList<Url>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url
                        respond(PlaceFixtures.read("pinakes-bbox-zurich.json"), HttpStatusCode.OK, json)
                    },
                )
            val data =
                HttpPlaceData(
                    client,
                    { listOf("https://pinakes.example.org") },
                    { emptyList() },
                    pinakesLimits = { PinakesLimits(searchPage = 10_000) },
                )

            data.placesIn(zurich, cursor = null)

            assertEquals("500", asked.single().parameters["limit"])
        }

    @Test
    fun theMapAsksForPagesOfTheServersSize() =
        runTest {
            val asked = ArrayList<Url>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url
                        respond(PlaceFixtures.read("pinakes-bbox-zurich.json"), HttpStatusCode.OK, json)
                    },
                )
            val data =
                HttpPlaceData(
                    client,
                    { listOf("https://pinakes.example.org") },
                    { emptyList() },
                    pinakesLimits = { PinakesLimits(searchPage = 100) },
                )

            data.placesIn(zurich, cursor = null)

            assertEquals("100", asked.single().parameters["limit"])
        }

    @Test
    fun aLookupTheFirstServerRefusesIsAskedOfTheNext() =
        runTest {
            val asked = ArrayList<String>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url.host
                        if (request.url.host == "old.example.org") {
                            respond("", HttpStatusCode.NotFound)
                        } else {
                            respond(PlaceFixtures.read("pinakes-lookup-zurich.json"), HttpStatusCode.OK, json)
                        }
                    },
                )
            val data =
                HttpPlaceData(
                    client,
                    { listOf("https://old.example.org", "https://pinakes.example.org") },
                    { emptyList() },
                )

            val answer = data.cards(listOf("https://www.openstreetmap.org/relation/3768127"))

            // A Pinakes without the lookup route (404) is no answer: an empty list would name nothing.
            assertIs<SourceAnswer.Answered<List<PlaceCardInfo>>>(answer)
            assertEquals("https://pinakes.example.org", answer.server)
            assertEquals(listOf("old.example.org", "pinakes.example.org"), asked)
        }

    @Test
    fun aLinkIsReadOnDemandWithOnePost() =
        runTest {
            val asked = ArrayList<Pair<Url, String>>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url to request.body.toByteArray().decodeToString()
                        respond(PlaceFixtures.read("pinakes-resolve-cafe8.json"), HttpStatusCode.OK, json)
                    },
                )
            val data = HttpPlaceData(client, { listOf("https://pinakes.example.org") }, { emptyList() })
            val cafe = "https://www.openstreetmap.org/node/10297992469"

            val answer = data.resolve(cafe)

            assertIs<SourceAnswer.Answered<PlaceCardInfo?>>(answer)
            assertEquals("Café 8", answer.value?.name)
            val (url, body) = asked.single()
            assertEquals("/v1/resolve", url.encodedPath)
            assertEquals("""{"uri":"$cafe"}""", body)
        }

    @Test
    fun aRefusedLinkIsNoCardAndAFailingServerHandsOver() =
        runTest {
            val asked = ArrayList<String>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url.host
                        when (request.url.host) {
                            "refusing.example.org" -> respond("""{"error":"Invalid URI: no scheme"}""", HttpStatusCode.BadRequest, json)
                            "down.example.org" -> respond("", HttpStatusCode.BadGateway)
                            "old.example.org" -> respond("", HttpStatusCode.NotFound)
                            else -> respond(PlaceFixtures.read("pinakes-resolve-cafe8.json"), HttpStatusCode.OK, json)
                        }
                    },
                )
            val refusing =
                HttpPlaceData(client, { listOf("https://refusing.example.org", "https://pinakes.example.org") }, { emptyList() })
            val refused = refusing.resolve("notalink")
            assertIs<SourceAnswer.Answered<PlaceCardInfo?>>(refused)
            assertEquals(null, refused.value)
            assertEquals(listOf("refusing.example.org"), asked, "a refused link is not offered to the next server")

            // A server that fails, or an older one without reads on demand (404), hands over to the next.
            asked.clear()
            val servers = listOf("https://down.example.org", "https://old.example.org", "https://pinakes.example.org")
            val failing = HttpPlaceData(client, { servers }, { emptyList() })
            val answer = failing.resolve("https://www.openstreetmap.org/node/10297992469")
            assertIs<SourceAnswer.Answered<PlaceCardInfo?>>(answer)
            assertEquals("https://pinakes.example.org", answer.server)
            assertEquals("Café 8", answer.value?.name)
            assertEquals(listOf("down.example.org", "old.example.org", "pinakes.example.org"), asked)
        }

    @Test
    fun anOpenStreetMapElementIsReadOnlyByServersThatSayTheyReadThem() =
        runTest {
            val asked = ArrayList<String>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url.host
                        when (request.url.host) {
                            // What a Pinakes without an OpenStreetMap reader answers.
                            "web-only.example.org" -> {
                                respond("""{"error":"no resolver available for this URI"}""", HttpStatusCode.BadRequest, json)
                            }

                            else -> {
                                respond(PlaceFixtures.read("pinakes-resolve-cafe8.json"), HttpStatusCode.OK, json)
                            }
                        }
                    },
                )
            val resolves =
                mapOf(
                    "https://web-only.example.org" to setOf("web", "geo"),
                    "https://pinakes.example.org" to setOf("web", "osm"),
                )
            val servers = listOf("https://web-only.example.org", "https://older.example.org", "https://pinakes.example.org")
            val cafe = "https://www.openstreetmap.org/node/10297992469"

            // Asked, the first would refuse the element as a broken link and end the read without a card.
            val answer = HttpPlaceData(client, { servers }, { emptyList() }, pinakesResolves = resolves::get).resolve(cafe)
            assertIs<SourceAnswer.Answered<PlaceCardInfo?>>(answer)
            assertEquals("Café 8", answer.value?.name)
            assertEquals("https://older.example.org", answer.server, "one whose info names no kinds is asked")
            assertEquals(listOf("older.example.org"), asked)

            asked.clear()
            val named =
                HttpPlaceData(client, { servers - "https://older.example.org" }, { emptyList() }, pinakesResolves = resolves::get)
            assertEquals("https://pinakes.example.org", (named.resolve(cafe) as SourceAnswer.Answered).server)
            assertEquals(listOf("pinakes.example.org"), asked)

            // With no server that reads them nothing is asked, and the page has no card.
            asked.clear()
            val none =
                HttpPlaceData(
                    client,
                    { listOf("https://web-only.example.org") },
                    { emptyList() },
                    pinakesResolves = resolves::get,
                )
            assertEquals(SourceAnswer.Unreachable, none.resolve(cafe))
            assertEquals(emptyList(), asked)
        }

    @Test
    fun aServerThatRefusesMoreReadsOnDemandStillAnswersCardReads() =
        runTest {
            val asked = ArrayList<String>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url.encodedPath
                        if (request.url.encodedPath == "/v1/resolve") {
                            respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "60"))
                        } else {
                            respond(PlaceFixtures.read("pinakes-card-schober.json"), HttpStatusCode.OK, json)
                        }
                    },
                )
            val data = HttpPlaceData(client, { listOf("https://pinakes.example.org") }, { emptyList() })

            assertEquals(SourceAnswer.Unreachable, data.resolve("https://www.openstreetmap.org/node/10297992469"))
            // Its rate limit for reads on demand cools only those down.
            assertEquals(SourceAnswer.Unreachable, data.resolve("https://www.openstreetmap.org/node/10297992469"))
            assertIs<SourceAnswer.Answered<PlaceCardInfo?>>(data.card(listOf("https://www.openstreetmap.org/node/270803095")))
            assertEquals(listOf("/v1/resolve", "/v1/resources/by-uri"), asked)
        }

    @Test
    fun aCardReadThatFindsOnlyAFailedReadOnDemandIsNoCard() =
        runTest {
            val client = HttpClient(MockEngine { respond(PlaceFixtures.read("pinakes-resolve-missing.json"), HttpStatusCode.OK, json) })
            val data = HttpPlaceData(client, { listOf("https://pinakes.example.org") }, { emptyList() })

            val answer = data.card(listOf("https://www.openstreetmap.org/node/3815076017"))

            // Pinakes kept its read of an element that no longer exists: the page asks again instead of showing an empty card.
            assertIs<SourceAnswer.Answered<PlaceCardInfo?>>(answer)
            assertEquals(null, answer.value)
        }

    @Test
    fun pinakesRetryAtReflectsRateLimitCooldownAndClearsWhenExpiredOrRecovered() =
        runTest {
            val clock = TestClock()
            var status = HttpStatusCode.TooManyRequests
            var retryAfter: String? = "15"
            var hits = 0
            val client =
                HttpClient(
                    MockEngine {
                        hits++
                        if (status == HttpStatusCode.TooManyRequests) {
                            val headers = retryAfter?.let { headersOf(HttpHeaders.RetryAfter, it) } ?: headersOf()
                            respond("", status, headers)
                        } else {
                            respond(PlaceFixtures.read("pinakes-bbox-zurich.json"), status, json)
                        }
                    },
                )
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { listOf("https://pinakes.example.org") },
                    nexusServers = { emptyList() },
                    clock = clock,
                )

            assertNull(data.pinakesRetryAt())
            assertEquals(SourceAnswer.Unreachable, data.placesIn(zurich, cursor = null))
            assertEquals(clock.now + 15.seconds, data.pinakesRetryAt())

            // While cooling down, placesIn skips the server without hitting the wire.
            assertEquals(SourceAnswer.Unreachable, data.placesIn(zurich, cursor = null))
            assertEquals(1, hits)

            // Once Retry-After expires, pinakesRetryAt() is null and recovery clears it cleanly.
            clock.now += 15.seconds
            assertNull(data.pinakesRetryAt())
            status = HttpStatusCode.OK
            assertIs<SourceAnswer.Answered<MapPlacesPage>>(data.placesIn(zurich, cursor = null))
            assertEquals(2, hits)
            assertNull(data.pinakesRetryAt())

            // Missing Retry-After header falls back to the 60 s default cooldown.
            status = HttpStatusCode.TooManyRequests
            retryAfter = null
            assertEquals(SourceAnswer.Unreachable, data.placesIn(zurich, cursor = null))
            assertEquals(clock.now + 60.seconds, data.pinakesRetryAt())
        }
}
