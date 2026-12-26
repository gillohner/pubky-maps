package to.pubky.maps.search

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.UserAgent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import to.pubky.maps.TestClock
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class HttpPlaceSearchTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val requests = ArrayList<String>()
    private val userAgents = ArrayList<String?>()
    private val recording = Mutex()

    /** Serves by host: "ok" hosts answer the Kunsthaus fixture, others as [behaviour] says. */
    private fun search(
        photon: List<String>,
        pinakes: List<String>,
        clock: TestClock = TestClock(),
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
                            } else if (request.url.parameters["type"] == "Event") {
                                Fixtures.read("events-zurich.pinakes.json")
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
            assertEquals(
                "Kunsthaus",
                (pinakes as SourceAnswer.Answered)
                    .value.items
                    .first()
                    .name,
            )
            assertEquals(listOf<String?>("PubkyMaps/1.2.3", "PubkyMaps/1.2.3"), userAgents)
            assertTrue(requests[0].startsWith("https://photon.test/api?q=kunsthaus&lat=47.3769&lon=8.5417&zoom=13&limit=10&lang=de"))
            assertTrue(requests[1].startsWith("https://pinakes.test/v1/search?q=kunsthaus&type=Place&facet=tags"))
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
            val clock = TestClock()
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

    /** A Pinakes that answers [bodies] by the search's `category`, an empty page without one; a [failing] category fails. */
    private fun categoryPinakes(
        bodies: Map<String, String>,
        failing: String? = null,
        servers: List<String> = listOf("https://pinakes.test"),
    ): HttpPlaceSearch {
        val engine =
            MockEngine { request ->
                // A kind of several tags asks for them at the same time.
                recording.withLock { requests += request.url.toString() }
                val category = request.url.parameters["category"]
                when {
                    category != null && category == failing && request.url.host == "pinakes.test" -> {
                        respondError(HttpStatusCode.ServiceUnavailable)
                    }

                    else -> {
                        respond(bodies[category] ?: """{"items":[],"cursor":null}""", HttpStatusCode.OK, json)
                    }
                }
            }
        return HttpPlaceSearch(HttpClient(engine), { emptyList() }, { servers }, { "en" })
    }

    @Test
    fun aSearchForAKindOfPlaceAsksPinakesForItsTagNotItsWord() =
        runTest {
            // Recorded: q=cafes found no place near Zürich, category=amenity/cafe these two.
            val s = categoryPinakes(mapOf("amenity/cafe" to Fixtures.read("cafes.pinakes.json")))
            val answer = s.pinakes("Cafés", Fixtures.zurich, viewer = null)
            assertEquals(listOf("Conditorei schober", "Henrici"), (answer as SourceAnswer.Answered).value.items.map { it.name })
            val asked = Url(requests.single()).parameters
            assertEquals("amenity/cafe", asked["category"])
            assertNull(asked["q"])
            assertEquals("Place", asked["type"])
            // Signed in, the people followed still rank higher: Pinakes boosts any search without `sort`.
            requests.clear()
            s.pinakes("Cafés", Fixtures.zurich, viewer = "o4dksfbqk85ogzdb5osziw6befigbuxmuxkuxq8434q89uj56uyy")
            val signedIn = Url(requests.single()).parameters
            assertEquals("amenity/cafe", signedIn["category"])
            assertEquals("following", signedIn["boost"])
            assertEquals("o4dksfbqk85ogzdb5osziw6befigbuxmuxkuxq8434q89uj56uyy", signedIn["viewer"])
        }

    @Test
    fun aKindOfSeveralTagsAsksForEachAndListsTheirCardsTogether() =
        runTest {
            val s =
                categoryPinakes(
                    mapOf(
                        "amenity/bar" to Fixtures.read("kunsthaus.pinakes.json"),
                        "amenity/pub" to Fixtures.read("conditorei-schober.pinakes.json"),
                    ),
                )
            val answer = s.pinakes("bars", Fixtures.oldTownArea, viewer = null, within = Fixtures.oldTown)
            val names = (answer as SourceAnswer.Answered).value.items.map { it.name }
            assertTrue("Kunsthaus" in names && "Conditorei schober" in names, names.toString())
            assertEquals(setOf("amenity/bar", "amenity/pub"), requests.map { Url(it).parameters["category"] }.toSet())
            assertTrue(requests.all { "bbox=" in it && "q=" !in it }, requests.toString())
        }

    @Test
    fun aKindWhoseTagFailsOnOneServerIsAskedOfTheNextOne() =
        runTest {
            val s =
                categoryPinakes(
                    mapOf("amenity/bar" to Fixtures.read("kunsthaus.pinakes.json")),
                    failing = "amenity/pub",
                    servers = listOf("https://pinakes.test", "https://spare.test"),
                )
            val answer = s.pinakes("bars", Fixtures.zurich, viewer = null)
            assertEquals("https://spare.test", (answer as SourceAnswer.Answered).server)
            assertEquals(listOf("Kunsthaus"), answer.value.items.map { it.name })
        }

    @Test
    fun aKindWhoseTagIsRefusedForTooManyRequestsLeavesThatServerAlone() =
        runTest {
            val engine =
                MockEngine { request ->
                    recording.withLock { requests += request.url.toString() }
                    if (request.url.host == "busy.test") {
                        respond("{\"error\":\"slow down\"}", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30"))
                    } else {
                        respond(Fixtures.read("cafes.pinakes.json"), HttpStatusCode.OK, json)
                    }
                }
            val s = HttpPlaceSearch(HttpClient(engine), { emptyList() }, { listOf("https://busy.test", "https://spare.test") }, { "en" })
            assertEquals("https://spare.test", (s.pinakes("cafes", Fixtures.zurich, null) as SourceAnswer.Answered).server)
            requests.clear()
            assertEquals("https://spare.test", (s.pinakes("cafes", Fixtures.zurich, null) as SourceAnswer.Answered).server)
            assertEquals(listOf("spare.test"), requests.map { Url(it).host })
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

    @Test
    fun aSearchForEventsAsksPinakesForTheAreasEventsAndKeepsThoseNotOver() =
        runTest {
            // 11 Nov 2026, 19:30 in Zürich: the meetup of 10 Nov is over, the Bitcoin meetup (19:00-22:00) under way.
            val search =
                search(
                    photon = listOf("https://photon.example"),
                    pinakes = listOf("https://down.example", "https://pinakes.example"),
                    clock = TestClock(Instant.parse("2026-11-11T18:30:00Z")),
                    behaviour = { host -> if (host == "down.example") "500" else "ok" },
                )
            val answer = search.pinakes(" Events ", Fixtures.zurich, viewer = "pk:viewer")
            assertIs<SourceAnswer.Answered<PinakesAnswer>>(answer)
            assertEquals("https://pinakes.example", answer.server, "a failing server hands over to the next")
            assertEquals(
                listOf(
                    "Bitcoin Meetup Zürich",
                    "Annett Louisan @ Volkshaus",
                    "Noah Kahan @ Hallenstadion",
                    "Bitcoin Meetup Zürich",
                    "Bitcoin Meetup Zürich",
                ),
                answer.value.items.map { it.name },
            )
            val asked = Url(requests.last())
            assertEquals("Event", asked.parameters["type"])
            assertEquals("now-1d", asked.parameters["from"])
            assertNull(asked.parameters["q"])
            assertNull(asked.parameters["viewer"], "sort=start takes no boost, so the viewer is not sent")
        }

    @Test
    fun aTagSearchAsksPinakesWithTagsTypesAndDropsEndedEvents() =
        runTest {
            val mixed =
                """
                {"items":[
                  {"uri":"https://www.openstreetmap.org/node/270803095","type":"CafeOrCoffeeShop","type_path":["Thing","Place","CafeOrCoffeeShop"],"name":"Conditorei schober","point":{"lat":47.37087,"lon":8.54182},"collections":3},
                  {"uri":"https://events.example/past","type":"Event","type_path":["Thing","Event"],"name":"Past Cupping","point":{"lat":47.371,"lon":8.542},"start":"2026-11-10T18:00:00Z","end":"2026-11-10T20:00:00Z"},
                  {"uri":"https://events.example/ended-start-only","type":"Event","type_path":["Thing","Event"],"name":"Morning Cupping","point":{"lat":47.371,"lon":8.542},"start":"2026-11-11T15:30:00Z"},
                  {"uri":"https://events.example/now-start-only","type":"Event","type_path":["Thing","Event"],"name":"Ongoing Cupping","point":{"lat":47.371,"lon":8.542},"start":"2026-11-11T17:30:00Z"},
                  {"uri":"https://events.example/future","type":"Event","type_path":["Thing","Event"],"name":"Future Cupping","point":{"lat":47.371,"lon":8.542},"start":"2026-12-20T18:00:00Z"}
                ],
                "facets":{"tags":[{"label":"coffee","count":2},{"label":"brunch","count":1}]}}
                """.trimIndent()
            val engine =
                MockEngine { request ->
                    requests += request.url.toString()
                    respond(mixed, HttpStatusCode.OK, json)
                }
            val s =
                HttpPlaceSearch(
                    HttpClient(engine),
                    { emptyList() },
                    { listOf("https://pinakes.example") },
                    { "en" },
                    TestClock(Instant.parse("2026-11-11T18:30:00Z")),
                )

            val single = s.pinakes("#coffee", Fixtures.zurich, viewer = "pk:viewer") as SourceAnswer.Answered
            assertEquals(listOf("Conditorei schober", "Ongoing Cupping", "Future Cupping"), single.value.items.map { it.name })
            assertEquals(listOf(PinakesTagFacet("coffee", 2), PinakesTagFacet("brunch", 1)), single.value.tagFacets)
            val u1 = Url(requests.last())
            assertEquals("coffee", u1.parameters["tags"])
            assertEquals("Place,Event", u1.parameters["type"])
            assertEquals("tags", u1.parameters["facet"])
            assertEquals("30", u1.parameters["limit"])
            assertNull(u1.parameters["q"])
            assertNull(u1.parameters["match"])
            assertEquals("pk:viewer", u1.parameters["viewer"])

            s.pinakes("#coffee #cake", Fixtures.zurich, viewer = null)
            val u2 = Url(requests.last())
            assertEquals("coffee,cake", u2.parameters["tags"])
            assertEquals("all", u2.parameters["match"])
            assertEquals("Place,Event", u2.parameters["type"])

            s.pinakes("cafes #coffee", Fixtures.zurich, viewer = null)
            val u3 = Url(requests.last())
            assertEquals("amenity/cafe", u3.parameters["category"])
            assertEquals("coffee", u3.parameters["tags"])
            assertNull(u3.parameters["q"])

            val eventsOnly = s.pinakes("events #coffee", Fixtures.zurich, viewer = "pk:viewer") as SourceAnswer.Answered
            val u4 = Url(requests.last())
            assertEquals("coffee", u4.parameters["tags"])
            assertEquals("Event", u4.parameters["type"])
            assertEquals("now-1d", u4.parameters["from"])
            assertEquals("start", u4.parameters["sort"])
            assertEquals("tags", u4.parameters["facet"])
            assertNull(u4.parameters["viewer"])
            assertEquals(listOf("Ongoing Cupping", "Future Cupping"), eventsOnly.value.items.map { it.name })
        }

    @Test
    fun filterChipsPassTagsAndTypeFiltersToPinakesAndMergeCategoryFacets() =
        runTest {
            val s = search(emptyList(), listOf("https://pinakes.example"), TestClock(Instant.parse("2026-11-11T18:30:00Z")))
            s.pinakes(
                "#coffee",
                Fixtures.zurich,
                viewer = "pk:viewer",
                filters = SearchFilters(type = SearchTypeFilter.Places, tags = listOf("brunch")),
            )
            val placesFiltered = Url(requests.last()).parameters
            assertEquals("coffee,brunch", placesFiltered["tags"])
            assertEquals("all", placesFiltered["match"])
            assertEquals("Place", placesFiltered["type"])
            assertEquals("tags", placesFiltered["facet"])

            s.pinakes(
                "zurich",
                Fixtures.zurich,
                viewer = "pk:viewer",
                filters = SearchFilters(type = SearchTypeFilter.Events, tags = listOf("meetup")),
            )
            val eventsFiltered = Url(requests.last()).parameters
            assertEquals("zurich", eventsFiltered["q"])
            assertEquals("meetup", eventsFiltered["tags"])
            assertEquals("Event", eventsFiltered["type"])
            assertEquals("now-1d", eventsFiltered["from"])
            assertEquals("start", eventsFiltered["sort"])
            assertEquals("tags", eventsFiltered["facet"])
            assertNull(eventsFiltered["viewer"])

            val cats =
                categoryPinakes(
                    mapOf(
                        "amenity/bar" to """{"items":[],"facets":{"tags":[{"label":"drinks","count":2},{"label":"live","count":1}]}}""",
                        "amenity/pub" to """{"items":[],"facets":{"tags":[{"label":"drinks","count":4},{"label":"patio","count":3}]}}""",
                    ),
                )
            requests.clear()
            val catAnswer =
                cats.pinakes(
                    "bars",
                    Fixtures.zurich,
                    viewer = null,
                    filters = SearchFilters(tags = listOf("patio")),
                ) as SourceAnswer.Answered
            assertEquals(
                listOf(PinakesTagFacet("drinks", 4), PinakesTagFacet("patio", 3), PinakesTagFacet("live", 1)),
                catAnswer.value.tagFacets,
            )
            assertTrue(requests.all { Url(it).parameters["tags"] == "patio" && Url(it).parameters["facet"] == "tags" })
        }

    @Test
    fun pinakesUsesLocalizedCategoryTagsAndOverpassCategoryQueriesServers() =
        runTest {
            val engine =
                MockEngine { request ->
                    requests += request.url.toString()
                    if (request.url.host == "overpass.test") {
                        respond(
                            content =
                                "node\t91\t52.5205\t13.4060\tBären-Apotheke\t\t\t\t\t\t\t\tpharmacy\n" +
                                    "probe\t\t\t\t25\t\t\t\t\t\t\t\t\n" +
                                    "end\t\t\t\t\t\t\t\t\t\t\t\t",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                        )
                    } else {
                        respond("""{"items":[]}""", HttpStatusCode.OK, json)
                    }
                }
            val client = HttpClient(engine)
            val s =
                HttpPlaceSearch(
                    client = client,
                    photonServers = { listOf("https://photon.test") },
                    pinakesServers = { listOf("https://pinakes.test") },
                    language = { "en" },
                    clock = TestClock(),
                    overpassServers = { listOf("https://overpass.test/api/interpreter") },
                    languagesFor = { area -> CountryLanguages.languagesFor(area.centre, "en") },
                    io = kotlinx.coroutines.Dispatchers.Unconfined,
                )
            val berlin = SearchArea(GeoPoint(52.52, 13.405), zoom = 14.0, halfDiagonalMeters = 1_500.0)
            s.pinakes("apotheke", berlin, viewer = null)
            assertEquals("amenity/pharmacy", Url(requests.last()).parameters["category"])

            val pharmacy = assertNotNull(searchCategoryOf("apotheke", listOf("de", "en")))
            val over = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(s.overpassCategory(pharmacy, berlin))
            assertEquals(listOf("Bären-Apotheke"), over.value.map { it.name })
        }
}
