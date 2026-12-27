package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.UserAgent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.search.normalizeForMatch
import to.pubky.maps.search.searchUserAgent
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Departures from the Swiss Transport API. `fixtures/transport` holds its real answers
 * (transport.opendata.ch, 2026-12-01 13:47 UTC) to the questions [transportLocationsUrl] and
 * [transportStationboardUrl] ask: the stops near the tram stop Bahnhofplatz/HB in Zürich, and the next
 * departures from it and from Zürich HB.
 */
class DeparturesTest {
    private fun fixture(name: String) = FileSystem.SYSTEM.read("src/commonTest/fixtures/transport/$name".toPath()) { readUtf8() }

    private val locations = fixture("locations-bahnhofplatz.json")
    private val bahnhofplatz = fixture("stationboard-bahnhofplatz.json")
    private val hb = fixture("stationboard-hb.json")
    private val tramStop = TransitStop("Bahnhofplatz/HB", GeoPoint(47.37717, 8.53951))
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    @Test
    fun theQuestionsAskForTheNearestStopsAndTheirNextDeparturesWithOnlyTheFieldsRead() {
        assertEquals(
            "https://transport.opendata.ch/v1/locations?x=47.37717&y=8.53951&type=station" +
                "&fields%5B%5D=stations%2Fid&fields%5B%5D=stations%2Fname&fields%5B%5D=stations%2Fdistance",
            transportLocationsUrl("https://transport.opendata.ch", tramStop.point),
        )
        val board = transportStationboardUrl("https://transport.opendata.ch", "8587348")
        assertTrue(
            board.startsWith("https://transport.opendata.ch/v1/stationboard?id=8587348&limit=12&fields%5B%5D=station%2Fname&"),
            board,
        )
        assertTrue("fields%5B%5D=stationboard%2Fstop%2Fprognosis%2Fplatform" in board, board)
        // A server address with a path keeps it, as an instance behind a proxy.
        assertTrue(
            transportLocationsUrl(
                "https://example.org/transport/",
                tramStop.point,
            ).startsWith("https://example.org/transport/v1/locations?"),
        )
    }

    @Test
    fun theStopsComeNearestFirstWithTheirDistance() {
        val stations = parseTransportStations(locations)
        assertEquals(10, stations.size)
        assertEquals(TransportStation("8587348", "Zürich, Bahnhofplatz/HB", 15.0), stations.first())
        assertEquals(TransportStation("8503000", "Zürich HB", 124.0), stations[2])
    }

    @Test
    fun theStopIsTheOneNamedAsThePlaceTheTimetablePuttingItsTownFirst() {
        val stations = parseTransportStations(locations)
        assertEquals("8587348", stationOf(stations, "Bahnhofplatz/HB")?.id)
        assertEquals("8587348", stationOf(stations, "Zürich, Bahnhofplatz/HB")?.id)
        // The railway station 124 m away, by its name: not the tram stop nearer the point.
        assertEquals("8503000", stationOf(stations, "Zürich HB")?.id)
        // Central's tram stop, not the Polybahn's station nearer the point that ends otherwise.
        val central =
            listOf(TransportStation("8503499", "Zürich Central (Polybahn)", 20.0), TransportStation("8588078", "Zürich, Central", 40.0))
        assertEquals("8588078", stationOf(central, "Central")?.id)
    }

    @Test
    fun aStopNamedOtherwiseIsThePlaceOnlyWhenRightBesideIt() {
        val stations = parseTransportStations(locations)
        // 15 m: the stop the map names otherwise, or a place without a name.
        assertEquals("8587348", stationOf(stations, "Tramhaltestelle")?.id)
        assertEquals("8587348", stationOf(stations, null)?.id)
        // Nothing within 50 m and none by the place's name: no other stop's departures.
        val far = stations.drop(1)
        assertNull(stationOf(far, "Tramhaltestelle"))
        // A stop of the place's name too far away to be it.
        assertNull(stationOf(listOf(TransportStation("1", "Zürich, Central", 900.0)), "Central"))
        assertNull(stationOf(emptyList(), "Central"))
    }

    @Test
    fun aStopsDeparturesComeWithLineDestinationTimeAndPlatform() {
        val tram = parseStationboard(bahnhofplatz)
        assertEquals("Zürich, Bahnhofplatz/HB", tram.stop)
        assertEquals(13, tram.departures.size)
        assertEquals(Departure("Tram 3", "Zürich, Klusplatz", 1796132820, mode = TransitLegMode.Tram), tram.departures.first())
        assertEquals("Bus 31", tram.departures[1].line)
        assertEquals(TransitLegMode.Bus, tram.departures[1].mode)
        val trains = parseStationboard(hb)
        assertEquals(
            Departure("S2", "Ziegelbrücke", 1796132820, platform = "32", mode = TransitLegMode.Rail),
            trains.departures.first(),
        )
        assertEquals(
            Departure("S19", "Effretikon", 1796132940, delay = 0, platform = "34", live = true, mode = TransitLegMode.Rail),
            trains.departures[3],
        )
        assertEquals(
            Departure("IR 36", "Zürich Flughafen", 1796133120, platform = "33", mode = TransitLegMode.Rail),
            trains.departures[6],
        )
    }

    @Test
    fun aDelayAndAChangedPlatformComeFromTheRealTimeData() {
        val answer =
            """{"station":{"name":"Zürich HB"},"stationboard":[
              {"stop":{"departureTimestamp":100,"delay":3,"platform":"33","prognosis":{"platform":"34"}},"category":"IC","number":"5","to":"Genève-Aéroport"},
              {"stop":{"departureTimestamp":200,"delay":null,"platform":"  ","prognosis":null},"category":"BAT","number":"","to":" Rapperswil "},
              {"stop":{"departureTimestamp":null},"category":"S","number":"3","to":"Aarau"},
              {"stop":{"departureTimestamp":300},"category":"S","number":"3","to":null},
              {"category":"S","number":"3","to":"Aarau"}]}"""
        val departures = parseStationboard(answer).departures
        assertEquals(
            listOf(
                Departure("IC 5", "Genève-Aéroport", 100, delay = 3, platform = "34", live = true, mode = TransitLegMode.Rail),
                Departure("BAT", "Rapperswil", 200, mode = TransitLegMode.Ferry),
            ),
            departures,
        )
        assertEquals(100L + 180, departures.first().expected)
    }

    @Test
    fun anAnswerThatIsNoTimetableIsRefused() {
        assertFailsWith<IllegalArgumentException> { parseTransportStations("""{"error":"x"}""") }
        assertFailsWith<IllegalArgumentException> { parseStationboard("""{"station":{}}""") }
    }

    @Test
    fun linesAreNamedAsTheStopsSignsNameThem() {
        assertEquals("Tram 4", lineName("T", "4"))
        assertEquals("Bus 31", lineName("B", "31"))
        assertEquals("Bus N1", lineName("BN", "N1"))
        assertEquals("S2", lineName("S", "2"))
        assertEquals("SN5", lineName("SN", "5"))
        assertEquals("IR 36", lineName("IR", "36"))
        assertEquals("EC", lineName("EC", null))
        assertEquals("12", lineName(null, "12"))
    }

    @Test
    fun aStopsPageListsTheDeparturesNotYetGoneInTheOrderTheyLeave() {
        val board =
            StopBoard(
                "Zürich HB",
                listOf(
                    Departure("S2", "Ziegelbrücke", 1020),
                    Departure("S7", "Winterthur", 1080, delay = 5),
                    Departure("S14", "Affoltern am Albis", 1140),
                    Departure("S19", "Effretikon", 960),
                ) + (1..10).map { Departure("S$it", "Uster", 2000L + it) },
            )
        val shown = shownDepartures(board, nowSeconds = 1070)
        // S2 left 50 s ago: still this minute. S19 is gone. S7 leaves 5 minutes late, after S14.
        assertEquals(listOf("S2", "S14", "S7", "S1", "S2", "S3"), shown.map { it.line })
        // Once the next minute of the clock begins, S2 is gone, as its "Now" is: also a time with seconds.
        assertEquals("S14", shownDepartures(board, nowSeconds = 1080).first().line)
        val halfPast = StopBoard("Zürich HB", listOf(Departure("Tram 4", "Tiefenbrunnen", 1050)))
        assertEquals(listOf("Tram 4"), shownDepartures(halfPast, nowSeconds = 1079).map { it.line })
        assertEquals(emptyList(), shownDepartures(halfPast, nowSeconds = 1080))
        assertEquals(MAX_DEPARTURES_SHOWN, shown.size)
    }

    @Test
    fun aDepartureSaysWhenItLeavesForTheEyeAndForTalkBack() {
        // 2026-12-01 13:47 UTC is 14:47 in Zürich.
        val s2 = Departure("S2", "Ziegelbrücke", 1796132820, delay = 2, platform = "32")
        assertEquals("14:47", clockTime(s2.planned, TIMETABLE_ZONE))
        // The timetable's zone keeps Zürich's summer time: 2026-07-01 10:00 UTC is 12:00 there.
        assertEquals("12:00", clockTime(1782900000, TIMETABLE_ZONE))
        assertEquals("5 min", minutesUntil(s2, 1796132820 - 3 * 60))
        assertNull(minutesUntil(s2, 1796132820 - 70 * 60))
        // The minutes between the clock times, whatever second of the minute it is: at 14:45:40 and
        // at 14:45:00 the S2 expected at 14:49 leaves in 4 min, and at 14:49:30 it leaves now.
        assertEquals("4 min", minutesUntil(s2, 1796132820 - 2 * 60 + 40))
        assertEquals("4 min", minutesUntil(s2, 1796132820 - 2 * 60))
        assertEquals("1 min", minutesUntil(s2, 1796132820 + 60 + 59))
        assertEquals("Now", minutesUntil(s2, 1796132820 + 2 * 60 + 30))
        assertEquals(
            "S2 to Ziegelbrücke at 14:47, 2 minutes late, platform 32, in 5 min",
            departureDescription(s2, 1796132820 - 3 * 60, TIMETABLE_ZONE),
        )
        assertEquals(
            "Tram 3 to Zürich, Klusplatz at 14:47, leaving now",
            departureDescription(Departure("Tram 3", "Zürich, Klusplatz", 1796132820, delay = 0), 1796132820, TIMETABLE_ZONE),
        )
        assertEquals(
            "Bus 31 to Zürich, Kienastenwies at 14:47, stop C, in 3 min",
            departureDescription(
                Departure("Bus 31", "Zürich, Kienastenwies", 1796132820, platform = "C", mode = TransitLegMode.Bus),
                1796132820 - 3 * 60,
                TIMETABLE_ZONE,
            ),
        )
    }

    @Test
    fun aStopIsKnownByItsCardOrTheKindTheMapOrSearchGaveIt() {
        assertTrue(isTransitStop("railway/tram_stop", emptyList(), null))
        assertTrue(isTransitStop("highway/bus_stop", emptyList(), null))
        assertTrue(isTransitStop("public_transport/station", emptyList(), null))
        assertTrue(isTransitStop(null, listOf("Thing", "Place", "CivicStructure", "TrainStation"), null))
        listOf("Tram stop", "Bus stop", "Station", "Halt", "Bus station", "Ferry terminal", "Stop position").forEach {
            assertTrue(isTransitStop(null, emptyList(), it), it)
        }
        // Airports and other places are asked nothing.
        assertFalse(isTransitStop("aeroway/aerodrome", listOf("Airport"), "Aerodrome"))
        assertFalse(isTransitStop("amenity/cafe", listOf("CafeOrCoffeeShop"), "Café"))
        assertFalse(isTransitStop(null, emptyList(), "Fire station"))
        assertFalse(isTransitStop(null, emptyList(), null))
    }

    @Test
    fun onlyStopsInTheTimetablesCountryAreAsked() {
        assertTrue(inTransportApiArea(GeoPoint(47.37717, 8.53951)))
        assertTrue(inTransportApiArea(GeoPoint(46.0037, 8.9511))) // Lugano
        assertTrue(inTransportApiArea(GeoPoint(47.1410, 9.5215))) // Vaduz
        assertFalse(inTransportApiArea(GeoPoint(48.1372, 11.5755))) // München
        assertFalse(inTransportApiArea(GeoPoint(45.4642, 9.19))) // Milano
    }

    private val requests = ArrayList<String>()

    /** The questions asked, as host and path. */
    private fun asked() = requests.map { it.substringBefore(' ') }

    /** Serves by host: "ok" the recorded answers, "none" no stop near, the others as named. */
    private fun api(
        servers: List<String>,
        behaviour: (host: String) -> String = { "ok" },
    ): HttpTransportApi {
        val engine =
            MockEngine { request ->
                requests += "${request.url.host}${request.url.encodedPath} ${request.headers[HttpHeaders.UserAgent]}"
                val path = request.url.encodedPath
                when (behaviour(request.url.host)) {
                    "ok" -> {
                        respond(if (path.endsWith("locations")) locations else bahnhofplatz, HttpStatusCode.OK, json)
                    }

                    "none" -> {
                        respond("""{"stations":[]}""", HttpStatusCode.OK, json)
                    }

                    "unknown" -> {
                        respond(
                            if (path.endsWith("locations")) locations else """{"station":null,"stationboard":[]}""",
                            HttpStatusCode.OK,
                            json,
                        )
                    }

                    "board-down" -> {
                        if (path.endsWith(
                                "locations",
                            )
                        ) {
                            respond(locations, HttpStatusCode.OK, json)
                        } else {
                            respondError(HttpStatusCode.BadGateway)
                        }
                    }

                    "page" -> {
                        respond("<html>Welcome</html>", HttpStatusCode.OK)
                    }

                    "busy" -> {
                        respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "60"))
                    }

                    "500" -> {
                        respondError(HttpStatusCode.InternalServerError)
                    }

                    else -> {
                        throw okio.IOException("connection refused")
                    }
                }
            }
        return HttpTransportApi(HttpClient(engine) { install(UserAgent) { agent = searchUserAgent("1.2.3") } }, { servers })
    }

    @Test
    fun theStopIsLookedUpThenItsDeparturesAskedOfTheSameServer() =
        runTest {
            val found = assertIs<DeparturesAnswer.Found>(api(listOf("https://transport.opendata.ch")).from(tramStop))
            assertEquals("Zürich, Bahnhofplatz/HB", found.board?.stop)
            assertEquals(13, found.board?.departures?.size)
            assertEquals(
                listOf("transport.opendata.ch/v1/locations PubkyMaps/1.2.3", "transport.opendata.ch/v1/stationboard PubkyMaps/1.2.3"),
                requests,
            )
        }

    @Test
    fun aFailingServerHandsOverToTheNextAlsoBetweenItsTwoQuestions() =
        runTest {
            val servers = listOf("https://down.test", "https://broken.test", "https://page.test", "https://half.test", "https://up.test")
            val behaviour = mapOf("broken.test" to "500", "page.test" to "page", "half.test" to "board-down", "up.test" to "ok")
            val found = assertIs<DeparturesAnswer.Found>(api(servers) { behaviour[it] ?: "down" }.from(tramStop))
            assertEquals(13, found.board?.departures?.size)
            assertEquals(
                listOf("down.test", "broken.test", "page.test", "half.test", "half.test", "up.test", "up.test"),
                requests.map { it.substringBefore('/') },
            )
        }

    @Test
    fun noStopThatIsThePlaceIsAnAnswerAndItsDeparturesAreNotAsked() =
        runTest {
            val a = api(listOf("https://a.test", "https://b.test")) { if (it == "a.test") "none" else "ok" }
            assertEquals(DeparturesAnswer.Found(null), a.from(tramStop))
            assertEquals(listOf("a.test/v1/locations"), asked())
        }

    @Test
    fun aBusyServerIsLeftAloneUntilItsRetryAfter() =
        runTest {
            val a = api(listOf("https://a.test", "https://b.test")) { if (it == "a.test") "busy" else "ok" }
            a.from(tramStop)
            a.from(tramStop)
            // The second time b.test is asked only for the departures of the stop it matched.
            assertEquals(listOf("a.test", "b.test", "b.test", "b.test"), requests.map { it.substringBefore('/') })
        }

    @Test
    fun aRefreshAsksOnlyForTheDeparturesOfTheStopMatchedBefore() =
        runTest {
            val a = api(listOf("https://a.test"))
            a.from(tramStop)
            val found = assertIs<DeparturesAnswer.Found>(a.from(tramStop))
            assertEquals("Zürich, Bahnhofplatz/HB", found.board?.stop)
            assertEquals(13, found.board?.departures?.size)
            assertEquals(listOf("a.test/v1/locations", "a.test/v1/stationboard", "a.test/v1/stationboard"), asked())
            // Another stop (or the same one renamed by its card) is matched again, and so is the first after it.
            a.from(tramStop.copy(name = "Zürich, Bahnhofplatz/HB"))
            a.from(tramStop)
            val match = listOf("a.test/v1/locations", "a.test/v1/stationboard")
            assertEquals(match + "a.test/v1/stationboard" + match + match, asked())
        }

    @Test
    fun aDeparturesQuestionFailingByTheKeptStopHandsOverAndTheStopIsKept() =
        runTest {
            var aDown = false
            val api = api(listOf("https://a.test", "https://b.test")) { if (it == "a.test" && aDown) "500" else "ok" }
            api.from(tramStop)
            aDown = true
            val found = assertIs<DeparturesAnswer.Found>(api.from(tramStop))
            assertEquals(13, found.board?.departures?.size)
            aDown = false
            api.from(tramStop)
            assertEquals(
                listOf(
                    "a.test/v1/locations",
                    "a.test/v1/stationboard",
                    // The kept stop's departures fail: b.test, which matched nothing yet, matches the stop.
                    "a.test/v1/stationboard",
                    "b.test/v1/locations",
                    "b.test/v1/stationboard",
                    // a.test answers again by the stop it kept.
                    "a.test/v1/stationboard",
                ),
                asked(),
            )
        }

    @Test
    fun aKeptStopTheServerNoLongerKnowsIsMatchedAgainAtOnce() =
        runTest {
            // The third question, the refresh's departures by the kept stop, names no station.
            val api = api(listOf("https://a.test")) { if (requests.size == 3) "unknown" else "ok" }
            api.from(tramStop)
            val found = assertIs<DeparturesAnswer.Found>(api.from(tramStop))
            assertEquals("Zürich, Bahnhofplatz/HB", found.board?.stop)
            assertEquals(13, found.board?.departures?.size)
            // The stop matched again is kept: the next refresh asks only its departures.
            api.from(tramStop)
            val match = listOf("a.test/v1/locations", "a.test/v1/stationboard")
            assertEquals(match + "a.test/v1/stationboard" + match + "a.test/v1/stationboard", asked())
        }

    @Test
    fun aMatchedStopWhoseDeparturesNameNoStationIsNotKept() =
        runTest {
            val api = api(listOf("https://a.test")) { "unknown" }
            val found = assertIs<DeparturesAnswer.Found>(api.from(tramStop))
            // The name the stop's match gave.
            assertEquals("Zürich, Bahnhofplatz/HB", found.board?.stop)
            assertEquals(emptyList(), found.board?.departures)
            api.from(tramStop)
            val match = listOf("a.test/v1/locations", "a.test/v1/stationboard")
            assertEquals(match + match, asked())
        }

    @Test
    fun noServerAnsweringIsUnreachable() =
        runTest {
            assertEquals(DeparturesAnswer.Unreachable, api(listOf("https://a.test", "https://b.test")) { "down" }.from(tramStop))
        }

    private val board = StopBoard("Zürich, Bahnhofplatz/HB", listOf(Departure("Tram 3", "Zürich, Klusplatz", 1796132820)))
    private val later = StopBoard("Zürich, Bahnhofplatz/HB", listOf(Departure("Tram 6", "Zürich, Zoo", 1796133120)))
    private val central = TransitStop("Central", GeoPoint(47.37684, 8.54394))

    @Test
    fun anOpenStopIsAskedAtOnceAndAgainEveryMinute() =
        runTest {
            var answer = board
            var asked = 0
            val controller =
                DeparturesController({
                    asked++
                    DeparturesAnswer.Found(answer)
                }, backgroundScope)
            watch(controller)
            controller.open(tramStop)
            assertEquals(DeparturesState(tramStop), controller.state.value)
            runCurrent()
            assertEquals(DeparturesState(tramStop, board, loading = false), controller.state.value)
            // A recomposition or a rotation opens it again: not asked again.
            controller.open(tramStop)
            runCurrent()
            assertEquals(1, asked)
            answer = later
            advanceTimeBy(DeparturesController.REFRESH)
            runCurrent()
            assertEquals(2, asked)
            assertEquals(DeparturesState(tramStop, later, loading = false), controller.state.value)
            controller.close()
            advanceTimeBy(DeparturesController.REFRESH * 3)
            runCurrent()
            assertEquals(2, asked)
            assertNull(controller.state.value)
        }

    @Test
    fun anOpenStopKeepsEveryVehicleSeenWhileItsRowsChange() =
        runTest {
            val tram = Departure("Tram 3", "Zürich, Klusplatz", 1796132820, mode = TransitLegMode.Tram)
            val bus = Departure("N1", "Zürich, Zoo", 1796133120, mode = TransitLegMode.Bus)
            var answer = StopBoard("Zürich, Bahnhofplatz/HB", listOf(tram, bus))
            val controller = DeparturesController({ DeparturesAnswer.Found(answer) }, backgroundScope)
            watch(controller)
            controller.open(tramStop)
            runCurrent()
            answer = StopBoard("Zürich, Bahnhofplatz/HB", listOf(tram))
            advanceTimeBy(DeparturesController.REFRESH)
            runCurrent()
            assertEquals(answer, controller.state.value?.board)
            assertEquals(setOf(TransitLegMode.Tram, TransitLegMode.Bus), controller.state.value?.modes)
            // Another stop starts with its own vehicles.
            controller.open(central)
            runCurrent()
            assertEquals(setOf(TransitLegMode.Tram), controller.state.value?.modes)
        }

    /** The page on screen: the map collects the departures. */
    private fun TestScope.watch(controller: DeparturesController): Job = backgroundScope.launch { controller.state.collect {} }

    @Test
    fun noOneLookingTheRefreshWaitsAndComesAsSoonAsTheMapIsBack() =
        runTest {
            var asked = 0
            val controller =
                DeparturesController({
                    asked++
                    DeparturesAnswer.Found(board)
                }, backgroundScope)
            val page = watch(controller)
            controller.open(tramStop)
            runCurrent()
            // The app goes to the background (or Settings opens): the map stops collecting.
            page.cancel()
            advanceTimeBy(DeparturesController.REFRESH * 5)
            runCurrent()
            assertEquals(1, asked)
            watch(controller)
            runCurrent()
            assertEquals(2, asked)
        }

    @Test
    fun aLaterAnswerWithNoStopKeepsTheDeparturesShown() =
        runTest {
            var answer = DeparturesAnswer.Found(board)
            val health = ServiceHealth()
            val controller = DeparturesController({ answer }, backgroundScope, health)
            watch(controller)
            controller.open(tramStop)
            runCurrent()
            answer = DeparturesAnswer.Found(null)
            advanceTimeBy(DeparturesController.REFRESH)
            runCurrent()
            assertEquals(DeparturesState(tramStop, board, loading = false, notUpdated = NotUpdated.NoStop), controller.state.value)
            assertEquals(emptySet(), health.missing.value)
            // And it goes on asking: the next answer with the stop is shown.
            answer = DeparturesAnswer.Found(later)
            advanceTimeBy(DeparturesController.REFRESH)
            runCurrent()
            assertEquals(DeparturesState(tramStop, later, loading = false), controller.state.value)
        }

    @Test
    fun anAnswerWithNoStopAfterAnOutageEndsTheOutageOnTheMap() =
        runTest {
            var answer: DeparturesAnswer = DeparturesAnswer.Found(board)
            val health = ServiceHealth()
            val controller = DeparturesController({ answer }, backgroundScope, health)
            watch(controller)
            controller.open(tramStop)
            runCurrent()
            answer = DeparturesAnswer.Unreachable
            advanceTimeBy(DeparturesController.REFRESH)
            runCurrent()
            assertEquals(setOf(ServicePart.Departures), health.missing.value)
            // A server answered, only not with this stop: the timetable is reached again.
            answer = DeparturesAnswer.Found(null)
            advanceTimeBy(DeparturesController.REFRESH)
            runCurrent()
            assertEquals(DeparturesState(tramStop, board, loading = false, notUpdated = NotUpdated.NoStop), controller.state.value)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun theSameStopRenamedByItsCardKeepsItsDeparturesWhileAskedAgain() =
        runTest {
            val second = CompletableDeferred<DeparturesAnswer>()
            var asked = 0
            val controller =
                DeparturesController({
                    asked++
                    if (asked == 1) DeparturesAnswer.Found(board) else second.await()
                }, backgroundScope)
            controller.open(TransitStop(null, tramStop.point))
            runCurrent()
            controller.open(tramStop)
            runCurrent()
            assertEquals(DeparturesState(tramStop, board, loading = false), controller.state.value)
            second.complete(DeparturesAnswer.Found(later))
            runCurrent()
            assertEquals(DeparturesState(tramStop, later, loading = false), controller.state.value)
            assertEquals(2, asked)
        }

    @Test
    fun aPlaceWithNoStopInTheTimetableIsNotAskedAgain() =
        runTest {
            var asked = 0
            val controller =
                DeparturesController({
                    asked++
                    DeparturesAnswer.Found(null)
                }, backgroundScope)
            controller.open(tramStop)
            runCurrent()
            assertEquals(DeparturesState(tramStop, null, loading = false), controller.state.value)
            advanceTimeBy(DeparturesController.REFRESH * 3)
            runCurrent()
            controller.open(tramStop)
            runCurrent()
            assertEquals(1, asked)
        }

    @Test
    fun theAnswerForAStopLeftIsNotShownForTheNext() =
        runTest {
            val first = CompletableDeferred<DeparturesAnswer>()
            val controller =
                DeparturesController(
                    { if (it == tramStop) first.await() else DeparturesAnswer.Found(later) },
                    backgroundScope,
                )
            controller.open(tramStop)
            runCurrent()
            controller.open(central)
            runCurrent()
            first.complete(DeparturesAnswer.Found(board))
            runCurrent()
            assertEquals(DeparturesState(central, later, loading = false), controller.state.value)
        }

    @Test
    fun anOutageKeepsTheDeparturesShownIsNamedOnTheMapAndTheNextOpeningAsksAgain() =
        runTest {
            val health = ServiceHealth()
            var answer: DeparturesAnswer = DeparturesAnswer.Found(board)
            var asked = 0
            val controller =
                DeparturesController({
                    asked++
                    answer
                }, backgroundScope, health)
            watch(controller)
            controller.open(tramStop)
            runCurrent()
            answer = DeparturesAnswer.Unreachable
            advanceTimeBy(DeparturesController.REFRESH)
            runCurrent()
            assertEquals(DeparturesState(tramStop, board, loading = false, notUpdated = NotUpdated.Unreachable), controller.state.value)
            assertEquals(setOf(ServicePart.Departures), health.missing.value)
            answer = DeparturesAnswer.Found(later)
            // Opened again (the page left and came back): asked at once.
            controller.open(tramStop)
            runCurrent()
            assertEquals(3, asked)
            assertEquals(DeparturesState(tramStop, later, loading = false), controller.state.value)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun noAnswerAtAllEndsTheLoading() =
        runTest {
            val health = ServiceHealth()
            val controller = DeparturesController({ DeparturesAnswer.Unreachable }, backgroundScope, health)
            controller.open(tramStop)
            runCurrent()
            assertEquals(DeparturesState(tramStop, null, loading = false, notUpdated = NotUpdated.Unreachable), controller.state.value)
            assertEquals(setOf(ServicePart.Departures), health.missing.value)
        }

    @Test
    fun aFailureOutsideTheServersEndsTheLoadingAndTheNextOpeningAsksAgain() =
        runTest {
            var asked = 0
            val controller =
                DeparturesController({
                    asked++
                    if (asked == 1) throw IllegalStateException("settings unreadable")
                    DeparturesAnswer.Found(board)
                }, backgroundScope)
            controller.open(tramStop)
            runCurrent()
            assertEquals(DeparturesState(tramStop, null, loading = false, notUpdated = NotUpdated.Unreachable), controller.state.value)
            controller.open(tramStop)
            runCurrent()
            assertEquals(DeparturesState(tramStop, board, loading = false), controller.state.value)
        }

    @Test
    fun closingOrAPlaceThatIsNoStopShowsNone() =
        runTest {
            val controller = DeparturesController({ DeparturesAnswer.Found(board) }, backgroundScope)
            controller.open(tramStop)
            runCurrent()
            controller.open(null)
            assertNull(controller.state.value)
        }

    @Test
    fun departuresUserAgentCarriesVersionAndContactUrl() {
        assertEquals("PubkyMaps/0.4.0 (+https://github.com/gillohner/pubky-maps)", departuresUserAgent("0.4.0"))
    }

    @Test
    fun motisUrlsCoverStopsNearPointAtAllLatitudesAndAskStoptimes() {
        val berlinUrl = motisStopsUrl("https://api.transitous.org", GeoPoint(52.52679, 13.36942))
        assertTrue(berlinUrl.startsWith("https://api.transitous.org/api/v1/map/stops?"), berlinUrl)
        assertTrue("min=" in berlinUrl && "max=" in berlinUrl, berlinUrl)
        val osloUrl = motisStopsUrl("https://api.transitous.org", GeoPoint(59.9111, 10.7528))
        val minParam = osloUrl.substringAfter("min=").substringBefore('&').replace("%2C", ",")
        val maxParam = osloUrl.substringAfter("max=").substringBefore('&').replace("%2C", ",")
        val dLat = maxParam.substringBefore(',').toDouble() - minParam.substringBefore(',').toDouble()
        val dLon = maxParam.substringAfter(',').toDouble() - minParam.substringAfter(',').toDouble()
        // At 60 deg N cosine halves longitude degree length, so lon span is roughly 2x lat span.
        assertTrue(dLon > dLat * 1.8, "Expected cosine-adjusted lon span at 60N: dLat=$dLat dLon=$dLon")

        assertEquals(
            "https://api.transitous.org/api/v1/stoptimes?stopId=nl-OpenOV_4195239&n=12",
            motisStoptimesUrl("https://api.transitous.org", "nl-OpenOV_4195239"),
        )
    }

    @Test
    fun motisMatchesStopsAcrossTheWorldRenamesAndMergesParentPlatforms() {
        // Berlin: Hauptbahnhof abbreviation matches "Berlin Hbf", parentId merges platforms, mixed live/scheduled.
        val berlinPoint = GeoPoint(52.5267897, 13.3694193)
        val berlinStops = parseMotisStops(fixture("motis-stops-berlin.json"), berlinPoint)
        val berlinCandidates = motisCandidates(berlinStops, "Berlin Hauptbahnhof")
        assertTrue(berlinCandidates.size < berlinStops.size, "Grouped by parentId")
        // Closest feed entry wins tier 0; all 4 nl-OpenOV platforms merge into a single nl-OpenOV_4195239 candidate.
        assertEquals("sk-zsr_8011160", berlinCandidates.first().id)
        assertEquals(1, berlinCandidates.count { it.parentId == "nl-OpenOV_stoparea:574118" })
        assertEquals("nl-OpenOV_4195239", berlinCandidates.single { it.parentId == "nl-OpenOV_stoparea:574118" }.id)
        val berlinBoard = parseMotisStoptimes(fixture("motis-stoptimes-berlin.json"))
        assertEquals("Europe/Berlin", berlinBoard.timeZoneId)
        assertFalse(berlinBoard.departures.first().live) // M8 realTime=false
        assertNull(berlinBoard.departures.first().delay)
        val m10 = berlinBoard.departures[1]
        assertTrue(m10.live)
        assertEquals(1, m10.delay)
        val u5 = berlinBoard.departures[2]
        assertTrue(u5.live)
        assertEquals(0, u5.delay)
        assertEquals("2 (U5)", u5.platform)
        val earlyM5 = berlinBoard.departures[5]
        assertTrue(earlyM5.live)
        assertEquals(-1, earlyM5.delay)

        // Tokyo: non-Latin/Latin pair "東京 Tōkyō" matches both "東京" and "Tokyo", parentId merges 4 platforms.
        val tokyoPoint = GeoPoint(35.6812546, 139.766706)
        val tokyoStops = parseMotisStops(fixture("motis-stops-tokyo.json"), tokyoPoint)
        assertEquals("jp-tokyo-rail_Tokyo", motisCandidates(tokyoStops, "東京").single().parentId)
        assertEquals("jp-tokyo-rail_Tokyo", motisCandidates(tokyoStops, "Tokyo").single().parentId)
        val tokyoBoard = parseMotisStoptimes(fixture("motis-stoptimes-tokyo.json"))
        assertEquals("Asia/Tokyo", tokyoBoard.timeZoneId)
        assertFalse(tokyoBoard.departures.any { it.live })

        // Bangkok: semicolon bilingual "BTS สยาม;BTS Siam" matches Thai or English name; headsign splits nicely.
        val bkkPoint = GeoPoint(13.7456236, 100.5342199)
        val bkkStops = parseMotisStops(fixture("motis-stops-bangkok.json"), bkkPoint)
        assertEquals("th-th-namtang_12", motisCandidates(bkkStops, "สยาม").first().id)
        assertEquals("th-th-namtang_12", motisCandidates(bkkStops, "Siam").first().id)
        val bkkBoard = parseMotisStoptimes(fixture("motis-stoptimes-bangkok.json"))
        assertEquals("Asia/Bangkok", bkkBoard.timeZoneId)
        assertEquals("Sukhumvit", bkkBoard.departures.first().line)
        assertEquals("BTS เคหะฯ / BTS Kheha", bkkBoard.departures.first().to)

        // New York: ordinal Street normalization + standalone null-parentId feeds kept distinct.
        val nycPoint = GeoPoint(40.7517716, -73.9768249)
        val nycStops = parseMotisStops(fixture("motis-stops-nyc.json"), nycPoint)
        val nycCandidates = motisCandidates(nycStops, "Grand Central–42nd Street")
        assertTrue(nycCandidates.any { it.parentId == "us-ny-MTA-NYCSubway_723" })
        assertTrue(nycCandidates.any { it.id == "us-Megabus_2332573" && it.parentId == null })
        assertTrue(nycCandidates.any { it.id == "us-ny-MetroNorth_1" && it.parentId == null })
        val nycBoard = parseMotisStoptimes(fixture("motis-stoptimes-nyc.json"))
        assertEquals("America/New_York", nycBoard.timeZoneId)

        // Sydney: exact match "Circular Quay" beats Young St Stand D, tz preserved.
        val sydPoint = GeoPoint(-33.8613593, 151.2107193)
        val sydStops = parseMotisStops(fixture("motis-stops-sydney.json"), sydPoint)
        assertEquals("au-nsw-Transport-for-New-South-Wales-complete_2000147", motisCandidates(sydStops, "Circular Quay").first().id)
        val sydBoard = parseMotisStoptimes(fixture("motis-stoptimes-sydney.json"))
        assertEquals("Australia/Sydney", sydBoard.timeZoneId)
        assertTrue(sydBoard.departures.first().live)
        assertFalse(sydBoard.departures[1].live)
    }

    @Test
    fun motisRejectsWrongOrFarStopsAndDropsCancelledDepartures() {
        val centre = GeoPoint(51.5032, -0.1123) // London Waterloo
        val raw =
            """[
              {"stopId":"too-far","name":"Waterloo","lat":51.5080,"lon":-0.1123,"tz":"Europe/London"},
              {"stopId":"other-65m","name":"Addington Street","lat":51.50378,"lon":-0.1123,"tz":"Europe/London"},
              {"stopId":"polybahn","name":"Waterloo (Pier)","lat":51.5033,"lon":-0.1123,"tz":"Europe/London"},
              {"stopId":"generic","name":"Station","lat":51.5045,"lon":-0.1123,"tz":"Europe/London"},
              {"stopId":"rail-1","name":"London Waterloo","parentId":"rail","lat":51.5035,"lon":-0.1123,"tz":"Europe/London"},
              {"stopId":"rail-2","name":"London Waterloo","parentId":"rail","lat":51.5036,"lon":-0.1124,"tz":"Europe/London"}
            ]"""
        val stops = parseMotisStops(raw, centre)
        val londonCandidates = motisCandidates(stops, "Waterloo")
        assertEquals("rail-1", londonCandidates.firstOrNull { it.parentId == "rail" }?.id)
        assertFalse(londonCandidates.any { it.id == "too-far" })
        assertFalse(londonCandidates.any { it.id == "other-65m" })
        assertFalse(londonCandidates.any { it.id == "generic" })

        // Out-of-range coordinates on one stop record skip that stop without throwing on the whole feed.
        val withBadCoords =
            parseMotisStops(
                """[
                  {"stopId":"bad-lat","name":"Bad","lat":95.0,"lon":0.0},
                  {"stopId":"ok","name":"Waterloo","lat":51.5032,"lon":-0.1123}
                ]""",
                centre,
            )
        assertEquals(listOf("ok"), withBadCoords.map { it.id })

        // Cancelled trip, semicolon-only headsign, empty track fallback to scheduledTrack:
        val stoptimes =
            """{"place":{"name":"London Waterloo","tz":"Europe/London"},"stopTimes":[
              {"place":{"scheduledDeparture":"2026-12-25T12:00:00Z","departure":"2026-12-25T12:00:00Z"},"headsign":"Reading","routeShortName":"SWR","realTime":false,"cancelled":true},
              {"place":{"scheduledDeparture":"2026-12-25T12:02:00Z","departure":"2026-12-25T12:02:00Z"},"headsign":" ; ","routeShortName":"SWR","realTime":false,"cancelled":false},
              {"place":{"scheduledDeparture":"2026-12-25T12:05:00Z","departure":"2026-12-25T12:06:00Z","track":"","scheduledTrack":"4A"},"headsign":"Woking","displayName":"SWR","realTime":true,"cancelled":false}
            ]}"""
        val parsed = parseMotisStoptimes(stoptimes)
        assertEquals(1, parsed.departures.size)
        assertEquals("Woking", parsed.departures.single().to)
        assertEquals(1, parsed.departures.single().delay)
        assertEquals("4A", parsed.departures.single().platform)
        assertTrue(parsed.departures.single().live)
    }

    @Test
    fun motisStopsAndStartsAcrossAllRemainingWorldCitiesAndSkipsEmptyStops() =
        runTest {
            val defaultServers = { ServerDefaults.lists[Service.Departures] }
            val asked = ArrayList<Pair<String, String>>()
            val engine =
                MockEngine { request ->
                    asked += request.url.host to (request.headers[HttpHeaders.UserAgent] ?: "")
                    val path = request.url.encodedPath
                    val url = request.url.toString()
                    when {
                        request.url.host == "transport.opendata.ch" -> {
                            // Lucerne: Opendata.ch answers inside Swiss box.
                            if (path.endsWith(
                                    "locations",
                                )
                            ) {
                                respond(locations, HttpStatusCode.OK, json)
                            } else {
                                respond(hb, HttpStatusCode.OK, json)
                            }
                        }

                        request.url.host == "api.transitous.org" && path.endsWith("map/stops") -> {
                            when {
                                // Dubai: empty stops
                                "25.1" in url -> {
                                    respond("[]", HttpStatusCode.OK, json)
                                }

                                // Sydney / Sao Paulo / Nairobi / London
                                "-33.86" in url -> {
                                    respond(
                                        """[
                                          {"stopId":"empty-stand","name":"Circular Quay","lat":-33.8614,"lon":151.2107,"tz":"Australia/Sydney"},
                                          {"stopId":"syd-live","name":"Circular Quay","lat":-33.8616,"lon":151.2110,"parentId":"p-syd","tz":"Australia/Sydney"}
                                        ]""",
                                        HttpStatusCode.OK,
                                        json,
                                    )
                                }

                                "-23.5" in url -> {
                                    respond(
                                        """[{"stopId":"sp-luz","name":"Estação da Luz","lat":-23.535,"lon":-46.635,"tz":"America/Sao_Paulo"}]""",
                                        HttpStatusCode.OK,
                                        json,
                                    )
                                }

                                "-1.29" in url -> {
                                    respond(
                                        """[{"stopId":"nbo-1","name":"Nairobi","lat":-1.291,"lon":36.828,"tz":"Africa/Nairobi"}]""",
                                        HttpStatusCode.OK,
                                        json,
                                    )
                                }

                                else -> {
                                    respond(
                                        """[{"stopId":"lon-wat","name":"London Waterloo","lat":51.503,"lon":-0.112,"parentId":"wat","tz":"Europe/London"}]""",
                                        HttpStatusCode.OK,
                                        json,
                                    )
                                }
                            }
                        }

                        request.url.host == "api.transitous.org" && path.endsWith("stoptimes") -> {
                            val stopId = request.url.parameters["stopId"]
                            when (stopId) {
                                "empty-stand" -> {
                                    respond(
                                        """{"place":{"name":"Circular Quay","tz":"Australia/Sydney"},"stopTimes":[]}""",
                                        HttpStatusCode.OK,
                                        json,
                                    )
                                }

                                "syd-live" -> {
                                    respond(fixture("motis-stoptimes-sydney.json"), HttpStatusCode.OK, json)
                                }

                                "sp-luz" -> {
                                    respond(
                                        """{"place":{"name":"Estação da Luz","tz":"America/Sao_Paulo"},"stopTimes":[{"place":{"scheduledDeparture":"2026-12-25T15:00:00Z","departure":"2026-12-25T15:00:00Z"},"headsign":"Tucuruvi","displayName":"L1","realTime":false}]}""",
                                        HttpStatusCode.OK,
                                        json,
                                    )
                                }

                                "nbo-1" -> {
                                    respond(
                                        """{"place":{"name":"Nairobi","tz":"Africa/Nairobi"},"stopTimes":[{"place":{"scheduledDeparture":"2026-12-25T15:00:00Z","departure":"2026-12-25T15:00:00Z"},"headsign":"Syokimau","displayName":"NRB","realTime":false}]}""",
                                        HttpStatusCode.OK,
                                        json,
                                    )
                                }

                                else -> {
                                    respond(
                                        """{"place":{"name":"London Waterloo","tz":"Europe/London"},"stopTimes":[{"place":{"scheduledDeparture":"2026-12-25T15:00:00Z","departure":"2026-12-25T15:00:00Z"},"headsign":"Guildford","displayName":"SWR","realTime":true}]}""",
                                        HttpStatusCode.OK,
                                        json,
                                    )
                                }
                            }
                        }

                        else -> {
                            respondError(HttpStatusCode.NotFound)
                        }
                    }
                }
            val departures =
                HttpDepartures(
                    HttpClient(engine) { install(UserAgent) { agent = departuresUserAgent("0.4.0") } },
                    defaultServers,
                )

            // 1. Lucerne: Opendata.ch answers inside Switzerland without calling Transitous.
            val lucerne = assertIs<DeparturesAnswer.Found>(departures.from(TransitStop("Bahnhofplatz/HB", GeoPoint(47.0502, 8.3103))))
            assertEquals(ServerDefaults.opendataChTimetable, lucerne.board?.credit)
            assertFalse(asked.any { it.first == "api.transitous.org" })

            // 2. London outside Switzerland: Opendata.ch is NOT called; Transitous credits transitous.org/sources/.
            asked.clear()
            val london = assertIs<DeparturesAnswer.Found>(departures.from(TransitStop("Waterloo", GeoPoint(51.503, -0.112))))
            assertFalse(asked.any { it.first == "transport.opendata.ch" })
            assertEquals("Europe/London", london.board?.timeZoneId)
            assertEquals(ServerDefaults.transitous, london.board?.credit)
            assertTrue(asked.all { it.second == "PubkyMaps/0.4.0 (+https://github.com/gillohner/pubky-maps)" })

            // 3. Sydney: skips empty-stand and takes syd-live.
            val sydney = assertIs<DeparturesAnswer.Found>(departures.from(TransitStop("Circular Quay", GeoPoint(-33.86136, 151.21072))))
            assertEquals("Australia/Sydney", sydney.board?.timeZoneId)
            assertTrue(sydney.board?.departures?.isNotEmpty() == true)

            // 4. São Paulo + Nairobi: diacritics and African tz handled.
            val saoPaulo = assertIs<DeparturesAnswer.Found>(departures.from(TransitStop("Luz", GeoPoint(-23.535, -46.635))))
            assertEquals("America/Sao_Paulo", saoPaulo.board?.timeZoneId)
            val nairobi = assertIs<DeparturesAnswer.Found>(departures.from(TransitStop("Nairobi", GeoPoint(-1.291, 36.828))))
            assertEquals("Africa/Nairobi", nairobi.board?.timeZoneId)

            // 5. Dubai: empty stops -> Found(null) (no error).
            val dubai = assertIs<DeparturesAnswer.Found>(departures.from(TransitStop("Dubai Mall", GeoPoint(25.197, 55.279))))
            assertNull(dubai.board)
        }

    @Test
    fun mixedServerFallbackBorderTownsAndMotis404Refresh() =
        runTest {
            val urlsAsked = ArrayList<String>()
            var transportBehavior = "empty"
            var motisStoptimeCalls = 0
            val konstanz = TransitStop("Konstanz Bahnhof", GeoPoint(47.6603, 9.1758))
            val konstanzStops =
                """[{"stopId":"konstanz-1","name":"Konstanz","lat":47.6603,"lon":9.1758,"tz":"Europe/Berlin"}]"""
            val engine =
                MockEngine { request ->
                    urlsAsked += "${request.url.host}${request.url.encodedPath}"
                    when (request.url.host) {
                        "transport.opendata.ch" -> {
                            when (transportBehavior) {
                                "empty" -> {
                                    respond("""{"stations":[]}""", HttpStatusCode.OK, json)
                                }

                                "500" -> {
                                    respondError(HttpStatusCode.InternalServerError)
                                }

                                else -> {
                                    respond(
                                        if (request.url.encodedPath.endsWith("locations")) locations else hb,
                                        HttpStatusCode.OK,
                                        json,
                                    )
                                }
                            }
                        }

                        "api.transitous.org" -> {
                            if (request.url.encodedPath.endsWith("map/stops")) {
                                respond(konstanzStops, HttpStatusCode.OK, json)
                            } else {
                                motisStoptimeCalls++
                                if (motisStoptimeCalls == 2) {
                                    // Refresh gets 404 unknown feed id -> forget & re-match.
                                    respondError(HttpStatusCode.NotFound)
                                } else {
                                    respond(fixture("motis-stoptimes-berlin.json"), HttpStatusCode.OK, json)
                                }
                            }
                        }

                        else -> {
                            respondError(HttpStatusCode.NotFound)
                        }
                    }
                }
            var servers = ServerDefaults.lists[Service.Departures]
            val client = HttpClient(engine)
            val api = HttpDepartures(client) { servers }

            // Inside border area (Konstanz/Annecy): Opendata.ch answers empty -> falls over to MOTIS!
            val fallbackBoard = assertIs<DeparturesAnswer.Found>(api.from(konstanz))
            assertEquals("Europe/Berlin", fallbackBoard.board?.timeZoneId)
            assertEquals(ServerDefaults.transitous, fallbackBoard.board?.credit)

            // Refresh on MOTIS asks stoptimes directly; on 404 it forgets and re-matches via map/stops!
            urlsAsked.clear()
            transportBehavior = "500"
            val refreshed = assertIs<DeparturesAnswer.Found>(api.from(konstanz))
            assertEquals("Europe/Berlin", refreshed.board?.timeZoneId)
            assertEquals(
                listOf(
                    "transport.opendata.ch/v1/locations",
                    "api.transitous.org/api/v1/stoptimes",
                    "api.transitous.org/api/v1/map/stops",
                    "api.transitous.org/api/v1/stoptimes",
                ),
                urlsAsked,
            )

            // Outside Swiss box when user removed Transitous (only Opendata.ch left) -> Found(null), 0 requests!
            urlsAsked.clear()
            servers = listOf(ServerDefaults.lists[Service.Departures].first())
            val berlinOnlyOpendata = api.from(TransitStop("Hauptbahnhof", GeoPoint(52.526, 13.369)))
            assertEquals(DeparturesAnswer.Found(null), berlinOnlyOpendata)
            assertTrue(urlsAsked.isEmpty(), "Should make 0 calls when no configured server covers the area")
        }

    @Test
    fun borderEmptyTransportApiDoesNotMaskMotisOutage() =
        runTest {
            val engine =
                MockEngine { request ->
                    when (request.url.host) {
                        "transport.opendata.ch" -> respond("""{"stations":[]}""", HttpStatusCode.OK, json)
                        "api.transitous.org" -> respondError(HttpStatusCode.InternalServerError)
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            val api = HttpDepartures(HttpClient(engine)) { ServerDefaults.lists[Service.Departures] }
            assertEquals(
                DeparturesAnswer.Unreachable,
                api.from(TransitStop("Konstanz Bahnhof", GeoPoint(47.6603, 9.1758))),
            )
        }

    @Test
    fun controllerCachesAcrossReopenAndInvalidatesWhenServerListChanges() =
        runTest {
            var now = Instant.fromEpochSeconds(1_000_000)
            val clock =
                object : Clock {
                    override fun now(): Instant = now
                }
            var serverConfigVersion = 1
            var asked = 0
            val pending = CompletableDeferred<DeparturesAnswer>()
            val controller =
                DeparturesController(
                    source = {
                        asked++
                        if (asked == 1) pending.await() else DeparturesAnswer.Found(board)
                    },
                    scope = backgroundScope,
                    clock = clock,
                    cacheKey = { serverConfigVersion },
                )
            watch(controller)
            controller.open(tramStop)
            runCurrent()
            // Calling open again while the initial request is in flight does not cancel or duplicate it.
            controller.open(tramStop)
            runCurrent()
            assertEquals(1, asked)
            pending.complete(DeparturesAnswer.Found(board))
            runCurrent()

            // Close and reopen 20 s later: cached board appears immediately without a network call.
            controller.close()
            now += Duration.parse("20s")
            controller.open(tramStop)
            runCurrent()
            assertEquals(1, asked)
            assertEquals(DeparturesState(tramStop, board, loading = false), controller.state.value)

            // Wait remaining 40 s for scheduled refresh -> refreshes once at 60 s total age.
            advanceTimeBy(40_000)
            now += Duration.parse("40s")
            runCurrent()
            assertEquals(2, asked)

            // Changing server list invalidates cache immediately on reopen.
            controller.close()
            serverConfigVersion = 2
            controller.open(tramStop)
            runCurrent()
            assertEquals(3, asked)

            // An empty stop answer (Found(null)) is also cached across close/reopen within REFRESH, then asked again after REFRESH.
            val emptyController =
                DeparturesController(
                    source = {
                        asked++
                        DeparturesAnswer.Found(null)
                    },
                    scope = backgroundScope,
                    clock = clock,
                )
            emptyController.open(central)
            runCurrent()
            assertEquals(4, asked)
            emptyController.close()
            now += Duration.parse("20s")
            emptyController.open(central)
            runCurrent()
            assertEquals(4, asked)
            emptyController.close()
            now += Duration.parse("45s")
            emptyController.open(central)
            runCurrent()
            assertEquals(5, asked)
        }

    @Test
    fun motisStopsUrlAtAntimeridianStaysOrderedAndSecondMotisServerActsAsFallback() =
        runTest {
            val fijiUrl = motisStopsUrl("https://api.transitous.org", GeoPoint(-18.14, 179.999))
            val minLon =
                fijiUrl
                    .substringAfter("min=")
                    .substringBefore('&')
                    .replace("%2C", ",")
                    .substringAfter(',')
                    .toDouble()
            val maxLon =
                fijiUrl
                    .substringAfter("max=")
                    .substringBefore('&')
                    .replace("%2C", ",")
                    .substringAfter(',')
                    .toDouble()
            assertTrue(minLon <= maxLon, "Expected minLon <= maxLon near +180: min=$minLon max=$maxLon")

            val engine =
                MockEngine { request ->
                    when (request.url.host) {
                        "local.motis.test" -> {
                            respond("[]", HttpStatusCode.OK, json)
                        }

                        "api.transitous.org" -> {
                            if (request.url.encodedPath.endsWith("map/stops")) {
                                respond(
                                    """[{"stopId":"tokyo-1","name":"東京 Tōkyō","lat":35.6813,"lon":139.767,"tz":"Asia/Tokyo"}]""",
                                    HttpStatusCode.OK,
                                    json,
                                )
                            } else {
                                respond(fixture("motis-stoptimes-tokyo.json"), HttpStatusCode.OK, json)
                            }
                        }

                        else -> {
                            respondError(HttpStatusCode.NotFound)
                        }
                    }
                }
            val customSettings =
                (
                    to.pubky.maps.config.AppSettings().withServerAdded(
                        Service.Departures,
                        "https://local.motis.test",
                        "Local MOTIS",
                        to.pubky.maps.config.DeparturesApi.Motis,
                    ) as to.pubky.maps.config.AppSettings.AddServerResult.Added
                ).settings.withServerMovedTo(Service.Departures, "https://local.motis.test", 0)
            val api = HttpDepartures(HttpClient(engine)) { customSettings.servers[Service.Departures] }
            val result = assertIs<DeparturesAnswer.Found>(api.from(TransitStop("東京", GeoPoint(35.6812546, 139.766706))))
            assertEquals("Asia/Tokyo", result.board?.timeZoneId)
            assertEquals(ServerDefaults.transitous, result.board?.credit)
        }

    @Test
    fun motisDropsNotAllowedPickupRowsAndSkipsCandidatesLeftEmpty() =
        runTest {
            // Recorded Alexanderplatz stoptimes rows (de-VBB_de:11000:900100003::3): NOT_ALLOWED drops off only.
            val alexStoptimes =
                """{
                  "place":{"name":"S+U Alexanderplatz Bhf (Berlin)","tz":"Europe/Berlin"},
                  "stopTimes":[
                    {"mode":"REGIONAL_RAIL","routeId":"de-DELFI_de:VBB:12072477|R-Bahn|RE7:_106","displayName":"RE7 (3730)","routeShortName":"RE7 (3730)","headsign":"Senftenberg, Busbahnhof","realTime":true,"cancelled":false,"place":{"tz":"Europe/Berlin","scheduledDeparture":"2026-12-25T18:02:00Z","departure":"2026-12-25T18:02:00Z","pickupType":"NOT_ALLOWED"}},
                    {"mode":"METRO","routeId":"de-VBB_10162_109","displayName":"S7","routeShortName":"S7","headsign":"S Ahrensfelde Bhf (Berlin)","realTime":true,"cancelled":false,"place":{"tz":"Europe/Berlin","scheduledDeparture":"2026-12-25T18:05:00Z","departure":"2026-12-25T18:05:00Z","pickupType":"NORMAL"}},
                    {"mode":"SUBWAY","routeId":"de-VBB_17514_400","displayName":"U2","routeShortName":"U2","headsign":"U Theodor-Heuss-Platz (Berlin)","realTime":false,"cancelled":false,"place":{"tz":"Europe/Berlin","scheduledDeparture":"2026-12-25T18:07:00Z","departure":"2026-12-25T18:07:00Z"}}
                  ]
                }"""
            val parsed = parseMotisStoptimes(alexStoptimes)
            assertEquals(listOf("S7", "U2"), parsed.departures.map { it.line })

            // When all rows at the first candidate have pickupType == "NOT_ALLOWED", it counts as empty and the next candidate is tried.
            val setDownOnly =
                """{
                  "place":{"name":"S+U Alexanderplatz Bhf (Berlin)","tz":"Europe/Berlin"},
                  "stopTimes":[
                    {"mode":"REGIONAL_RAIL","displayName":"RE7 (3730)","headsign":"Senftenberg, Busbahnhof","realTime":true,"cancelled":false,"place":{"tz":"Europe/Berlin","scheduledDeparture":"2026-12-25T18:02:00Z","departure":"2026-12-25T18:02:00Z","pickupType":"NOT_ALLOWED"}}
                  ]
                }"""
            val stopsJson =
                """[
                  {"stopId":"alex-drop-only","name":"S+U Alexanderplatz Bhf (Berlin)","lat":52.52149,"lon":13.41358,"tz":"Europe/Berlin","modes":["REGIONAL_RAIL"]},
                  {"stopId":"alex-boarding","name":"U Alexanderplatz (Berlin) [Tram]","lat":52.52160,"lon":13.41370,"tz":"Europe/Berlin","modes":["TRAM"]}
                ]"""
            val askedIds = ArrayList<String>()
            val engine =
                MockEngine { request ->
                    if (request.url.encodedPath.endsWith("map/stops")) {
                        respond(stopsJson, HttpStatusCode.OK, json)
                    } else {
                        val stopId = request.url.parameters["stopId"].orEmpty()
                        askedIds += stopId
                        if (stopId == "alex-drop-only") {
                            respond(setDownOnly, HttpStatusCode.OK, json)
                        } else {
                            respond(fixture("motis-stoptimes-berlin.json"), HttpStatusCode.OK, json)
                        }
                    }
                }
            val api = HttpDepartures(HttpClient(engine)) { listOf(ServerDefaults.lists[Service.Departures].last()) }
            val result =
                assertIs<DeparturesAnswer.Found>(
                    api.from(TransitStop("Alexanderplatz", GeoPoint(52.52149, 13.41358), StopKind.Rail)),
                )
            assertEquals(listOf("alex-drop-only", "alex-boarding"), askedIds)
            assertEquals(12, result.board?.departures?.size)
        }

    @Test
    fun motisFoldsStreetAvenueCompassGermanCompoundsAndBerlinAffixesWithoutChangingNormalizeForMatch() {
        // normalizeForMatch is shared with region search files and must stay unchanged.
        assertEquals("5th avenue 59th street", normalizeForMatch("5th Avenue–59th Street"))
        assertEquals("berlin friedrichstrasse", normalizeForMatch("Berlin Friedrichstraße"))
        assertEquals("s u alexanderplatz bhf berlin", normalizeForMatch("S+U Alexanderplatz Bhf (Berlin)"))
        assertEquals("east 14th st saint marks pl", normalizeForMatch("East 14th St & Saint Marks Pl"))

        // 1. NYC "3rd Avenue" (L train) matches "3 Av" before closer bus stop "E 14 ST/3 AV".
        val thirdAvePoint = GeoPoint(40.732849, -73.986122)
        val thirdAveStops =
            parseMotisStops(
                """[
                  {"stopId":"bus-e14-3av","name":"E 14 ST/3 AV","lat":40.73285,"lon":-73.98612,"modes":["BUS"]},
                  {"stopId":"sub-3av","name":"3 Av","parentId":"L05","lat":40.73299,"lon":-73.98625,"modes":["SUBWAY"]}
                ]""",
                thirdAvePoint,
            )
        assertEquals("sub-3av", motisCandidates(thirdAveStops, "3rd Avenue", StopKind.Rail).first().id)

        // 2. NYC "5th Avenue–59th Street" matches "5 Av/59 St" instead of bus stop "5 AV/E 60 ST".
        val fifthAvePoint = GeoPoint(40.764811, -73.973347)
        val fifthAveStops =
            parseMotisStops(
                """[
                  {"stopId":"bus-5av-60","name":"5 AV/E 60 ST","lat":40.76481,"lon":-73.97335,"modes":["BUS"]},
                  {"stopId":"sub-5av-59","name":"5 Av/59 St","parentId":"R13","lat":40.76495,"lon":-73.97345,"modes":["SUBWAY"]}
                ]""",
                fifthAvePoint,
            )
        assertEquals("sub-5av-59", motisCandidates(fifthAveStops, "5th Avenue–59th Street", StopKind.Rail).first().id)

        // 3. NYC "6th Avenue" matches "6 Av" instead of closer subway stop "14th Street" or bus stop "6 AV/ W 14 ST".
        val sixthAvePoint = GeoPoint(40.737335, -73.996786)
        val sixthAveStops =
            parseMotisStops(
                """[
                  {"stopId":"sub-14th","name":"14th Street","lat":40.73734,"lon":-73.99679,"modes":["SUBWAY"]},
                  {"stopId":"bus-6av-14","name":"6 AV/ W 14 ST","lat":40.73740,"lon":-73.99680,"modes":["BUS"]},
                  {"stopId":"sub-6av","name":"6 Av","parentId":"L02","lat":40.73760,"lon":-73.99695,"modes":["SUBWAY"]}
                ]""",
                sixthAvePoint,
            )
        assertEquals("sub-6av", motisCandidates(sixthAveStops, "6th Avenue", StopKind.Rail).first().id)

        // 4. NYC "Lexington Avenue–53rd Street" matches "Lexington Av/53 St".
        val lexPoint = GeoPoint(40.757552, -73.969055)
        val lexStops =
            parseMotisStops(
                """[
                  {"stopId":"bus-3av-55","name":"3 AV/E 55 ST","lat":40.75755,"lon":-73.96906,"modes":["BUS"]},
                  {"stopId":"sub-lex-53","name":"Lexington Av/53 St","parentId":"F11","lat":40.75820,"lon":-73.96950,"modes":["SUBWAY"]}
                ]""",
                lexPoint,
            )
        assertEquals("sub-lex-53", motisCandidates(lexStops, "Lexington Avenue–53rd Street", StopKind.Rail).first().id)

        // Other folded classes and compass directions match exactly across abbreviations.
        assertEquals(stopNameVariants("Times Square"), stopNameVariants("Times Sq"))
        assertEquals(stopNameVariants("Abbey Road"), stopNameVariants("Abbey Rd"))
        assertEquals(stopNameVariants("Queens Boulevard"), stopNameVariants("Queens Blvd"))
        assertEquals(stopNameVariants("Saint Marks Place"), stopNameVariants("St. Marks Pl"))
        assertEquals(stopNameVariants("East 14th Street"), stopNameVariants("E 14 St"))
        assertEquals(stopNameVariants("West 4th Street"), stopNameVariants("W 4 St"))
        assertEquals(stopNameVariants("North 7th Street"), stopNameVariants("N 7 St"))
        assertEquals(stopNameVariants("South 4th Street"), stopNameVariants("S 4 St"))
        assertEquals(stopNameVariants("South Main Street"), stopNameVariants("S Main St"))
        assertEquals(stopNameVariants("South Main Street NW"), stopNameVariants("S Main St NW"))
        assertEquals(stopNameVariants("U Street NW"), stopNameVariants("U St NW"))
        assertEquals(stopNameVariants("U Street"), stopNameVariants("U St"))
        assertEquals(stopNameVariants("Bellevue"), stopNameVariants("S Bellevue"))

        // Berlin Friedrichstraße: compound -straße/-str. (including inside A/B names) and Berlin feed affixes.
        val friedrichPoint = GeoPoint(52.5202, 13.3869)
        val friedrichStops =
            parseMotisStops(
                """[
                  {"stopId":"bus-doro","name":"Berlin, Dorotheenstr./Friedrichstr.","lat":52.5202,"lon":13.3869,"modes":["BUS"]},
                  {"stopId":"rail-fried","name":"S+U Friedrichstr. Bhf (Berlin)","parentId":"fried","lat":52.5209,"lon":13.3872,"modes":["REGIONAL_RAIL"]}
                ]""",
                friedrichPoint,
            )
        val friedCandidates = motisCandidates(friedrichStops, "Berlin Friedrichstraße", StopKind.Rail)
        assertEquals(listOf("rail-fried", "bus-doro"), friedCandidates.map { it.id })
        assertTrue("berlin dorotheen st friedrich st" in stopNameVariants("Berlin, Dorotheenstr./Friedrichstr."))
        assertTrue("friedrich st" in stopNameVariants("S+U Friedrichstr. Bhf (Berlin)"))

        // Alexanderplatz: Berlin S+U/U/(Berlin)/[Tram]/Bhf stops match tier 0 ahead of FlixBus "Berlin Alexanderplatz".
        val alexPoint = GeoPoint(52.5215, 13.4135)
        val alexStops =
            parseMotisStops(
                """[
                  {"stopId":"coach-alex","name":"Berlin Alexanderplatz","lat":52.5215,"lon":13.4135,"modes":["COACH"]},
                  {"stopId":"tram-alex","name":"U Alexanderplatz (Berlin) [Tram]","lat":52.5217,"lon":13.4136,"modes":["TRAM"]},
                  {"stopId":"rail-alex","name":"S+U Alexanderplatz Bhf (Berlin)","parentId":"alex","lat":52.5218,"lon":13.4138,"modes":["REGIONAL_RAIL"]}
                ]""",
                alexPoint,
            )
        val alexCandidates = motisCandidates(alexStops, "Alexanderplatz", StopKind.Rail)
        assertEquals(listOf("tram-alex", "rail-alex", "coach-alex"), alexCandidates.map { it.id })

        // Generic-name guard holds after folding: names folding to a single generic word never match by boundary.
        val guardCentre = GeoPoint(52.52, 13.41)
        val guardStops =
            parseMotisStops(
                """[
                  {"stopId":"gen-station","name":"U Station (Berlin)","lat":52.5210,"lon":13.41,"modes":["SUBWAY"]},
                  {"stopId":"gen-av","name":"Avenue","lat":52.5210,"lon":13.41,"modes":["BUS"]},
                  {"stopId":"gen-sq","name":"Square","lat":52.5210,"lon":13.41,"modes":["BUS"]},
                  {"stopId":"gen-rd","name":"Road","lat":52.5210,"lon":13.41,"modes":["BUS"]},
                  {"stopId":"gen-blvd","name":"Boulevard","lat":52.5210,"lon":13.41,"modes":["BUS"]},
                  {"stopId":"gen-pl","name":"Place","lat":52.5210,"lon":13.41,"modes":["BUS"]},
                  {"stopId":"gen-st","name":"Saint","lat":52.5210,"lon":13.41,"modes":["BUS"]},
                  {"stopId":"gen-east","name":"East","lat":52.5210,"lon":13.41,"modes":["BUS"]},
                  {"stopId":"gen-park","name":"Park","lat":52.5210,"lon":13.41,"modes":["BUS"]},
                  {"stopId":"gen-bhf","name":"S+U Bhf (Berlin)","lat":52.5210,"lon":13.41,"modes":["BUS"]},
                  {"stopId":"real-station","name":"Central Station","lat":52.5212,"lon":13.41,"modes":["REGIONAL_RAIL"]}
                ]""",
                guardCentre,
            )
        assertEquals(listOf("real-station"), motisCandidates(guardStops, "Central Station", StopKind.Rail).map { it.id })
        assertTrue(motisCandidates(guardStops, "East 14th St", StopKind.Rail).isEmpty())
        assertTrue(motisCandidates(guardStops, "Saint Paul", StopKind.Rail).isEmpty())
        assertTrue(motisCandidates(guardStops, "Times Square", StopKind.Rail).isEmpty())
        assertTrue(motisCandidates(guardStops, "3rd Avenue", StopKind.Rail).isEmpty())
        assertTrue(motisCandidates(guardStops, "Abbey Road", StopKind.Rail).isEmpty())
        assertTrue(motisCandidates(guardStops, "Queens Boulevard", StopKind.Rail).isEmpty())
        assertTrue(motisCandidates(guardStops, "Saint Marks Place", StopKind.Rail).isEmpty())
        assertTrue(motisCandidates(guardStops, "Bryant Park", StopKind.Rail).isEmpty())

        // 5. NYC "42nd Street–Bryant Park" folds park/pk to match "42 St-Bryant Pk".
        assertEquals(stopNameVariants("42nd Street–Bryant Park"), stopNameVariants("42 St-Bryant Pk"))
        val bryantPoint = GeoPoint(40.754222, -73.984569)
        val bryantStops =
            parseMotisStops(
                """[
                  {"stopId":"bus-bryant-130m","name":"W 42 St/6 Av","lat":40.75525,"lon":-73.98400,"modes":["BUS"]},
                  {"stopId":"sub-bryant","name":"42 St-Bryant Pk","parentId":"D16","lat":40.75450,"lon":-73.98450,"modes":["SUBWAY"]}
                ]""",
                bryantPoint,
            )
        assertEquals("sub-bryant", motisCandidates(bryantStops, "42nd Street–Bryant Park", StopKind.Rail).first().id)
    }

    @Test
    fun motisNamedMatchPrefersFittingModesBeforeMismatchedExactName() {
        val leicesterPoint = GeoPoint(51.5113, -0.1281)
        val leicesterStops =
            parseMotisStops(
                """[
                  {"stopId":"bus-leicester","name":"Leicester Square","lat":51.51146,"lon":-0.12810,"modes":["BUS"]},
                  {"stopId":"sub-leicester","name":"Leicester Square Underground Station","lat":51.51170,"lon":-0.12810,"modes":["SUBWAY"]}
                ]""",
                leicesterPoint,
            )
        // London "Leicester Square" (railway=station): boundary-matched SUBWAY at 44 m beats exact-name BUS at 18 m.
        assertEquals(
            listOf("sub-leicester", "bus-leicester"),
            motisCandidates(leicesterStops, "Leicester Square", StopKind.Rail).map { it.id },
        )
        // Same two stops for a bus stop place: exact-name BUS comes first.
        assertEquals(
            listOf("bus-leicester", "sub-leicester"),
            motisCandidates(leicesterStops, "Leicester Square", StopKind.Bus).map { it.id },
        )
        // A rail place with only a fitting name in BUS (and an unrelated TRAM within 50 m) still gets the named BUS stop first.
        val busOnlyStops =
            parseMotisStops(
                """[
                  {"stopId":"tram-beside","name":"Charing Cross","lat":51.51145,"lon":-0.12810,"modes":["TRAM"]},
                  {"stopId":"bus-leicester","name":"Leicester Square","lat":51.51220,"lon":-0.12810,"modes":["BUS"]}
                ]""",
                leicesterPoint,
            )
        assertEquals(
            listOf("bus-leicester", "tram-beside"),
            motisCandidates(busOnlyStops, "Leicester Square", StopKind.Rail).map { it.id },
        )
        // Same comparator chooses inside a parentId group: fitting boundary-matched platform beats mismatched exact-name platform.
        val grouped =
            parseMotisStops(
                """[
                  {"stopId":"p-bus-exact","name":"Leicester Square","parentId":"leicester","lat":51.51146,"lon":-0.12810,"modes":["BUS"]},
                  {"stopId":"p-sub-boundary","name":"Leicester Square Underground Station","parentId":"leicester","lat":51.51170,"lon":-0.12810,"modes":["SUBWAY"]}
                ]""",
                leicesterPoint,
            )
        assertEquals("p-sub-boundary", motisCandidates(grouped, "Leicester Square", StopKind.Rail).single().id)
    }

    @Test
    fun motisFallbackWithin50mPrefersModesFittingThePlaceKind() {
        val centre = GeoPoint(40.7373, -73.9968)
        val stops =
            parseMotisStops(
                """[
                  {"stopId":"bus-10m","name":"W 14 St & 6 Ave","lat":40.73735,"lon":-73.9968,"modes":["BUS"]},
                  {"stopId":"sub-35m","name":"14th Street","lat":40.73760,"lon":-73.9968,"modes":["SUBWAY"]},
                  {"stopId":"tram-40m","name":"14th St Light Rail","lat":40.73765,"lon":-73.9968,"modes":["TRAM"]}
                ]""",
                centre,
            )
        // Railway/subway place whose name doesn't match any candidate prefers subway/tram before closer bus stop.
        assertEquals(
            listOf("sub-35m", "tram-40m", "bus-10m"),
            motisCandidates(stops, "Fulton Mall Entrance", StopKind.Rail).map { it.id },
        )
        // Bus stop whose name doesn't match prefers BUS first.
        assertEquals(
            listOf("bus-10m", "sub-35m", "tram-40m"),
            motisCandidates(stops, "Fulton Mall Bus Stop", StopKind.Bus).map { it.id },
        )
        // Shared parentId prefers the platform with matching modes.
        val grouped =
            parseMotisStops(
                """[
                  {"stopId":"p-bus","name":"Hub","parentId":"hub","lat":40.73732,"lon":-73.9968,"modes":["BUS"]},
                  {"stopId":"p-rail","name":"Hub","parentId":"hub","lat":40.73750,"lon":-73.9968,"modes":["REGIONAL_FAST_RAIL"]}
                ]""",
                centre,
            )
        assertEquals("p-rail", motisCandidates(grouped, "Other", StopKind.Rail).single().id)
    }

    @Test
    fun clockTimeAndTalkBackIncludeShortWeekdayOnAnotherCalendarDay() {
        // NYC: "E 42nd St & Park Ave" on Fri 2026-12-25 12:50 EST (17:50 UTC) -> Sat 08:18 EST (2026-12-26 13:18 UTC).
        val nyZone = TimeZone.of("America/New_York")
        val nyNow = Instant.parse("2026-12-25T17:50:00Z").epochSeconds
        val nyTomorrow = Instant.parse("2026-12-26T13:18:00Z").epochSeconds
        val nySameDay = Instant.parse("2026-12-25T18:05:00Z").epochSeconds
        assertEquals("Sat 08:18", clockTime(nyTomorrow, nyZone, nyNow))
        assertEquals("13:05", clockTime(nySameDay, nyZone, nyNow))
        val nyDep = Departure("42nd St", "E 42nd St & 3rd Ave", nyTomorrow)
        assertEquals(
            "42nd St to E 42nd St & 3rd Ave at Sat 08:18",
            departureDescription(nyDep, nyNow, nyZone),
        )

        // Zürich at night: Fri 2026-12-25 23:50 CET (22:50 UTC) -> Sat 00:05 CET (23:05 UTC).
        val zurichNow = Instant.parse("2026-12-25T22:50:00Z").epochSeconds
        val zurichAfterMidnight = Instant.parse("2026-12-25T23:05:00Z").epochSeconds
        val zurichBeforeMidnight = Instant.parse("2026-12-25T22:55:00Z").epochSeconds
        assertEquals("Sat 00:05", clockTime(zurichAfterMidnight, TIMETABLE_ZONE, zurichNow))
        assertEquals("23:55", clockTime(zurichBeforeMidnight, TIMETABLE_ZONE, zurichNow))
        val s2 = Departure("S2", "Ziegelbrücke", zurichAfterMidnight, platform = "32")
        assertEquals(
            "S2 to Ziegelbrücke at Sat 00:05, platform 32, in 15 min",
            departureDescription(s2, zurichNow, TIMETABLE_ZONE),
        )
    }

    @Test
    fun motisReplacesInternalNumericRouteIdWithModeWord() {
        val stoptimes =
            """{
              "place":{"name":"三越前","tz":"Asia/Tokyo"},
              "stopTimes":[
                {"mode":"REGIONAL_FAST_RAIL","routeId":"jp-japan-rail_458530","displayName":"458530","routeShortName":"458530","tripShortName":"","headsign":"中央林間","realTime":false,"cancelled":false,"place":{"scheduledDeparture":"2026-12-25T15:00:00Z","departure":"2026-12-25T15:00:00Z"}},
                {"mode":"SUBWAY","routeId":"jp-tokyo-metro:12345","displayName":"12345","routeShortName":"12345","headsign":"渋谷","realTime":false,"cancelled":false,"place":{"scheduledDeparture":"2026-12-25T15:05:00Z","departure":"2026-12-25T15:05:00Z"}},
                {"mode":"REGIONAL_RAIL","routeId":"us-ny-MetroNorth_9627","displayName":"9627","routeShortName":"9627","headsign":"Southeast","realTime":false,"cancelled":false,"place":{"scheduledDeparture":"2026-12-25T15:10:00Z","departure":"2026-12-25T15:10:00Z"}},
                {"mode":"REGIONAL_RAIL","routeId":"jp-japan-rail_912345","displayName":"12345","routeShortName":"12345","headsign":"長津田","realTime":false,"cancelled":false,"place":{"scheduledDeparture":"2026-12-25T15:15:00Z","departure":"2026-12-25T15:15:00Z"}}
              ]
            }"""
        val departures = parseMotisStoptimes(stoptimes).departures
        assertEquals(listOf("Train", "Subway", "9627", "12345"), departures.map { it.line })
        assertEquals(
            listOf(
                TransitLegMode.RegionalRail,
                TransitLegMode.Subway,
                TransitLegMode.RegionalRail,
                TransitLegMode.RegionalRail,
            ),
            departures.map { it.mode },
        )
    }

    @Test
    fun motisStoptimesParsesVehicleModesAndTalkBackNamesUnprefixedLines() {
        val stoptimes =
            """{
              "place":{"name":"Amsterdam, Dam","tz":"Europe/Brussels"},
              "stopTimes":[
                {"mode":"TRAM","routeShortName":"17","headsign":"Centraal Station","realTime":true,"place":{"scheduledDeparture":"2026-12-26T06:11:00Z","departure":"2026-12-26T06:11:00Z"}},
                {"mode":"LIGHT_RAIL","routeShortName":"51","headsign":"Isolatorweg","realTime":false,"place":{"scheduledDeparture":"2026-12-26T06:15:00Z","departure":"2026-12-26T06:15:00Z"}},
                {"mode":"TROLLEYBUS","routeShortName":"3","headsign":"Station","realTime":false,"place":{"scheduledDeparture":"2026-12-26T06:20:00Z","departure":"2026-12-26T06:20:00Z"}},
                {"mode":"FERRY","routeShortName":"F3","headsign":"Buiksloterweg","realTime":false,"place":{"scheduledDeparture":"2026-12-26T06:25:00Z","departure":"2026-12-26T06:25:00Z"}}
              ]
            }"""
        val departures = parseMotisStoptimes(stoptimes).departures
        assertEquals(
            listOf(TransitLegMode.Tram, TransitLegMode.Tram, TransitLegMode.Bus, TransitLegMode.Ferry),
            departures.map { it.mode },
        )
        val now = Instant.parse("2026-12-26T06:09:00Z").epochSeconds
        val brussels = TimeZone.of("Europe/Brussels")
        assertEquals(
            "Tram 17 to Centraal Station at 07:11, live, in 2 min",
            departureDescription(departures.first(), now, brussels),
        )
        // A line that already starts with its vehicle word does not repeat it.
        assertEquals(
            "Tram 3 to Zürich, Klusplatz at 07:11, in 2 min",
            departureDescription(Departure("Tram 3", "Zürich, Klusplatz", now + 120, mode = TransitLegMode.Tram), now, brussels),
        )
        assertEquals(
            "Metro to U Turmstr. at 07:11, in 2 min",
            departureDescription(Departure("Metro", "U Turmstr.", now + 120, mode = TransitLegMode.Subway), now, brussels),
        )
        assertEquals(
            "Monorail to Haneda at 07:11, in 2 min",
            departureDescription(Departure("Monorail", "Haneda", now + 120, mode = TransitLegMode.Rail), now, brussels),
        )
        assertEquals(
            "Funicular to Polybahn at 07:11, in 2 min",
            departureDescription(Departure("Funicular", "Polybahn", now + 120, mode = TransitLegMode.CableCar), now, brussels),
        )
    }

    @Test
    fun aStopWhoseKindChangesWhenItsCardArrivesDoesNotAskTwice() =
        runTest {
            var now = Instant.fromEpochSeconds(1_000_000)
            val clock =
                object : Clock {
                    override fun now(): Instant = now
                }
            val damPoint = GeoPoint(52.3735765, 4.8915153)
            val damBus = TransitStop("Dam", damPoint, StopKind.Bus)
            val damCombined = TransitStop("Dam", damPoint, null)
            val damRail = TransitStop("Dam", damPoint, StopKind.Rail)
            val askedStops = mutableListOf<TransitStop>()
            val pending = CompletableDeferred<DeparturesAnswer>()
            val controller =
                DeparturesController(
                    source = { stop ->
                        askedStops += stop
                        if (askedStops.size == 1) pending.await() else DeparturesAnswer.Found(later)
                    },
                    scope = backgroundScope,
                    clock = clock,
                )
            watch(controller)

            // Card arrives while the initial request is still in flight and changes StopKind.Bus -> null.
            controller.open(damBus)
            runCurrent()
            controller.open(damCombined)
            runCurrent()
            assertEquals(listOf(damBus), askedStops)
            assertEquals(DeparturesState(damCombined, loading = true), controller.state.value)

            pending.complete(DeparturesAnswer.Found(board))
            runCurrent()
            assertEquals(listOf(damBus), askedStops)
            assertEquals(DeparturesState(damCombined, board, loading = false), controller.state.value)

            // Card/details changing kind again once cached (or reopening within REFRESH) does not ask twice.
            controller.open(damRail)
            runCurrent()
            assertEquals(listOf(damBus), askedStops)
            assertEquals(DeparturesState(damRail, board, loading = false), controller.state.value)

            controller.close()
            now += Duration.parse("20s")
            controller.open(damBus)
            runCurrent()
            assertEquals(listOf(damBus), askedStops)
            assertEquals(DeparturesState(damBus, board, loading = false), controller.state.value)

            // Scheduled 60 s refresh uses the latest stop kind.
            controller.open(damRail)
            advanceTimeBy(40_000)
            now += Duration.parse("40s")
            runCurrent()
            assertEquals(listOf(damBus, damRail), askedStops)
            assertEquals(DeparturesState(damRail, later, loading = false), controller.state.value)

            // An empty answer (Found(null)) also avoids asking twice when only kind changes within REFRESH,
            // both while open and across close/reopen.
            var emptyAsked = 0
            val emptyController =
                DeparturesController(
                    source = {
                        emptyAsked++
                        DeparturesAnswer.Found(null)
                    },
                    scope = backgroundScope,
                    clock = clock,
                )
            val emptyBus = TransitStop("Desert", GeoPoint(25.2, 55.3), StopKind.Bus)
            val emptyRail = TransitStop("Desert", GeoPoint(25.2, 55.3), StopKind.Rail)
            val emptyCombined = TransitStop("Desert", GeoPoint(25.2, 55.3), null)
            emptyController.open(emptyBus)
            runCurrent()
            emptyController.open(emptyRail)
            runCurrent()
            assertEquals(1, emptyAsked)
            assertEquals(DeparturesState(emptyRail, null, loading = false), emptyController.state.value)
            emptyController.close()
            now += Duration.parse("20s")
            emptyController.open(emptyCombined)
            runCurrent()
            assertEquals(1, emptyAsked)
            assertEquals(DeparturesState(emptyCombined, null, loading = false), emptyController.state.value)

            // A kind change arriving while a 60 s background refresh is in flight also reuses that refresh.
            val refreshPending = CompletableDeferred<DeparturesAnswer>()
            val refreshStops = mutableListOf<TransitStop>()
            val refreshController =
                DeparturesController(
                    source = { stop ->
                        refreshStops += stop
                        if (refreshStops.size == 1) DeparturesAnswer.Found(board) else refreshPending.await()
                    },
                    scope = backgroundScope,
                    clock = clock,
                )
            watch(refreshController)
            refreshController.open(damBus)
            runCurrent()
            advanceTimeBy(DeparturesController.REFRESH)
            now += DeparturesController.REFRESH
            runCurrent()
            assertEquals(listOf(damBus, damBus), refreshStops)
            refreshController.open(damCombined)
            runCurrent()
            assertEquals(2, refreshStops.size)
            refreshPending.complete(DeparturesAnswer.Found(later))
            runCurrent()
            assertEquals(2, refreshStops.size)
            assertEquals(DeparturesState(damCombined, later, loading = false), refreshController.state.value)

            // An Unreachable outage still retries when reopened, even if kind also changed.
            var outageAsked = 0
            val outageController =
                DeparturesController(
                    source = {
                        outageAsked++
                        if (outageAsked == 1) DeparturesAnswer.Unreachable else DeparturesAnswer.Found(board)
                    },
                    scope = backgroundScope,
                    clock = clock,
                )
            outageController.open(damBus)
            runCurrent()
            assertEquals(NotUpdated.Unreachable, outageController.state.value?.notUpdated)
            outageController.open(damCombined)
            runCurrent()
            assertEquals(2, outageAsked)
            assertEquals(DeparturesState(damCombined, board, loading = false), outageController.state.value)
        }

    @Test
    fun passListRunSyncsWhenStopKindChanges() =
        runTest {
            var now = Instant.fromEpochSeconds(1_000_000)
            val clock =
                object : Clock {
                    override fun now(): Instant = now
                }
            val damPoint = GeoPoint(52.3735765, 4.8915153)
            val damBus = TransitStop("Dam", damPoint, StopKind.Bus)
            val damCombined = TransitStop("Dam", damPoint, null)
            val stopA = TransitStopPoint("Dam", damPoint, scheduledTime = Instant.fromEpochSeconds(1_000_060))
            val stopB = TransitStopPoint("Centraal", GeoPoint(52.378, 4.900), scheduledTime = Instant.fromEpochSeconds(1_000_360))
            val initialDep =
                Departure("17", "Centraal", planned = 1_000_060L, mode = TransitLegMode.Tram, passList = listOf(stopA, stopB))
            val delayedDep = initialDep.copy(delay = 3)
            val initialBoard = StopBoard("Dam", listOf(initialDep), api = DeparturesApi.TransportApi)
            val updatedBoard = StopBoard("Dam", listOf(delayedDep), api = DeparturesApi.TransportApi)
            var fetches = 0
            val controller =
                DeparturesController(
                    source = {
                        fetches++
                        DeparturesAnswer.Found(if (fetches == 1) initialBoard else updatedBoard)
                    },
                    scope = backgroundScope,
                    clock = clock,
                )
            watch(controller)
            controller.open(damBus)
            runCurrent()
            controller.selectDeparture(damBus, initialBoard, initialDep)
            runCurrent()
            controller.open(damCombined)
            runCurrent()
            advanceTimeBy(DeparturesController.REFRESH)
            now += DeparturesController.REFRESH
            runCurrent()
            assertEquals(2, fetches)
            assertEquals(
                3,
                controller.runState.value
                    ?.departure
                    ?.delay,
            )
        }

    @Test
    fun httpDeparturesKeepsMatchedStopAcrossKindChangeOnRefresh() =
        runTest {
            val damPoint = GeoPoint(52.3735765, 4.8915153)
            var stopsCalls = 0
            var stoptimesCalls = 0
            val engine =
                MockEngine { request ->
                    when {
                        request.url.encodedPath.endsWith("map/stops") -> {
                            stopsCalls++
                            respond(
                                """[{"stopId":"dam-tram","name":"Dam","lat":52.37357,"lon":4.89151,"modes":["TRAM","BUS"],"tz":"Europe/Amsterdam"}]""",
                                HttpStatusCode.OK,
                                json,
                            )
                        }

                        request.url.encodedPath.endsWith("stoptimes") -> {
                            stoptimesCalls++
                            respond(
                                """{"place":{"name":"Dam","tz":"Europe/Amsterdam"},"stopTimes":[{"mode":"TRAM","routeShortName":"17","headsign":"Centraal Station","realTime":true,"place":{"scheduledDeparture":"2026-12-26T06:11:00Z","departure":"2026-12-26T06:11:00Z"}}]}""",
                                HttpStatusCode.OK,
                                json,
                            )
                        }

                        else -> {
                            respondError(HttpStatusCode.NotFound)
                        }
                    }
                }
            val api =
                HttpDepartures(HttpClient(engine)) {
                    listOf(ServerEntry("Transitous", "https://api.transitous.org", departuresApi = DeparturesApi.Motis))
                }
            val first = api.from(TransitStop("Dam", damPoint, StopKind.Bus))
            val second = api.from(TransitStop("Dam", damPoint, null))
            assertTrue(first is DeparturesAnswer.Found && first.board != null)
            assertTrue(second is DeparturesAnswer.Found && second.board != null)
            assertEquals(1, stopsCalls)
            assertEquals(2, stoptimesCalls)
        }

    @Test
    fun aCancelledRefreshFinishingAfterANextStopStartsDoesNotDropKindReuse() =
        runTest {
            var now = Instant.fromEpochSeconds(1_000_000)
            val clock =
                object : Clock {
                    override fun now(): Instant = now
                }
            val damPoint = GeoPoint(52.3735765, 4.8915153)
            val damBus = TransitStop("Dam", damPoint, StopKind.Bus)
            val damRenamedBus = TransitStop("Dam, Centrum", damPoint, StopKind.Bus)
            val damRenamedRail = TransitStop("Dam, Centrum", damPoint, StopKind.Rail)
            val askedStops = mutableListOf<TransitStop>()
            val refresh1Started = CompletableDeferred<Unit>()
            val refresh1Pending = CompletableDeferred<DeparturesAnswer>()
            val refresh1Cleanup = CompletableDeferred<Unit>()
            val nextFetchStarted = CompletableDeferred<Unit>()
            val nextFetchPending = CompletableDeferred<DeparturesAnswer>()
            val controller =
                DeparturesController(
                    source = { stop ->
                        askedStops += stop
                        when (askedStops.size) {
                            1 -> {
                                DeparturesAnswer.Found(board)
                            }

                            2 -> {
                                try {
                                    refresh1Started.complete(Unit)
                                    refresh1Pending.await()
                                } finally {
                                    withContext(NonCancellable) {
                                        refresh1Cleanup.await()
                                    }
                                }
                            }

                            3 -> {
                                nextFetchStarted.complete(Unit)
                                nextFetchPending.await()
                            }

                            else -> {
                                DeparturesAnswer.Found(later)
                            }
                        }
                    },
                    scope = backgroundScope,
                    clock = clock,
                )
            watch(controller)

            controller.open(damBus)
            runCurrent()
            assertEquals(DeparturesState(damBus, board, loading = false), controller.state.value)

            // Wait for the 60 s background refresh of the first stop to enter source.from().
            advanceTimeBy(DeparturesController.REFRESH)
            now += DeparturesController.REFRESH
            runCurrent()
            assertTrue(refresh1Started.isCompleted)
            assertEquals(listOf(damBus, damBus), askedStops)

            // Change the stop (same point, new spelling keeps loading = false) while the refresh runs.
            controller.open(damRenamedBus)
            runCurrent()
            assertTrue(nextFetchStarted.isCompleted)
            assertEquals(listOf(damBus, damBus, damRenamedBus), askedStops)

            // Let the cancelled refresh's finally run after the next job has set fetchingStop.
            refresh1Cleanup.complete(Unit)
            runCurrent()

            // Changing only the stop's kind must still reuse the in-flight request for the new stop.
            controller.open(damRenamedRail)
            runCurrent()
            assertEquals(listOf(damBus, damBus, damRenamedBus), askedStops)

            nextFetchPending.complete(DeparturesAnswer.Found(later))
            runCurrent()
            assertEquals(listOf(damBus, damBus, damRenamedBus), askedStops)
            assertEquals(DeparturesState(damRenamedRail, later, loading = false), controller.state.value)
        }

    @Test
    fun parseStationboardIgnoresOutOfRangePassListTimestampsAndCoordinates() {
        val json =
            """
            {
              "station": {"name": "Zürich HB", "coordinate": {"x": 47.3779, "y": 8.5402}},
              "stationboard": [
                {
                  "category": "S",
                  "number": "99",
                  "to": "Bad Planned",
                  "stop": {"departureTimestamp": 9223372036854775807, "delay": 0, "platform": "1"}
                },
                {
                  "category": "S",
                  "number": "2",
                  "to": "Ziegelbrücke",
                  "stop": {"departureTimestamp": 1766700000, "delay": 2147483647, "platform": "11"},
                  "passList": [
                    {
                      "station": {"id": "8503000", "name": "Bad Timestamp", "coordinate": {"x": 95.0, "y": 8.5}},
                      "departureTimestamp": 9223372036854775807,
                      "arrivalTimestamp": -9223372036854775807,
                      "delay": 2147483647
                    },
                    {
                      "station": {"id": "8503002", "name": "Extreme Delay", "coordinate": {"x": 47.37, "y": 8.54}},
                      "departureTimestamp": 1766700120,
                      "delay": 2147483647
                    },
                    {
                      "station": {"id": "8503001", "name": "Zürich Stadelhofen", "coordinate": {"x": 47.3666, "y": 8.5485}},
                      "departureTimestamp": 1766700180,
                      "delay": 2
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        val parsed = parseStationboard(json)
        assertEquals(1, parsed.departures.size)
        val departure = parsed.departures.single()
        assertNull(departure.delay)
        assertEquals(1766700000L, departure.expected)
        val passList = departure.passList
        assertEquals(3, passList.size)
        assertNull(passList[0].point)
        assertNull(passList[0].scheduledTime)
        assertNull(passList[0].time)
        assertNull(passList[0].delayMinutes)
        assertNull(passList[1].delayMinutes)
        assertEquals(Instant.fromEpochSeconds(1766700120), passList[1].scheduledTime)
        assertEquals(passList[1].scheduledTime, passList[1].time)
        assertEquals(GeoPoint(47.3666, 8.5485), passList[2].point)
        assertEquals(Instant.fromEpochSeconds(1766700300), passList[2].time)
    }
}
