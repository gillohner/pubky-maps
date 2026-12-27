package to.pubky.maps.place

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.DepartureActiveHost
import to.pubky.maps.map.DepartureActiveHostSaver
import to.pubky.maps.map.DepartureBackEntry
import to.pubky.maps.map.DepartureBackStackSaver
import to.pubky.maps.map.DeparturePendingScroll
import to.pubky.maps.map.DepartureRunRestoreSaver
import to.pubky.maps.map.DepartureStopBucket
import to.pubky.maps.map.MapRouteUiState
import to.pubky.maps.map.SavedCameraView
import to.pubky.maps.map.departureRunStopFeatures
import to.pubky.maps.map.popDepartureBackStack
import to.pubky.maps.map.toRestore
import to.pubky.maps.map.transitLegFeatures
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitPlanAnswer
import to.pubky.maps.routing.TransitRouting
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TransitTimeChoice
import to.pubky.maps.routing.TransitTripRun
import to.pubky.maps.routing.TransitTripRunAnswer
import to.pubky.maps.routing.fromStopToEndBounds
import to.pubky.maps.routing.parseMotisTrip
import to.pubky.maps.schedulerClock
import to.pubky.maps.ui.SheetStop
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class DepartureRunTest {
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
    private val damPoint = GeoPoint(52.3731, 4.8926)
    private val damStop = TransitStop("Dam", damPoint, StopKind.Rail)

    @Test
    fun motisStoptimesParsesTripIdModeRouteColorsAndStopPoint() {
        val raw =
            """{
              "place":{"name":"Amsterdam, Dam","tz":"Europe/Amsterdam"},
              "stopTimes":[
                {
                  "place":{
                    "name":"Amsterdam, Dam",
                    "stopId":"nl-OpenOV_4228747",
                    "lat":52.3731,
                    "lon":4.8926,
                    "tz":"Europe/Amsterdam",
                    "scheduledDeparture":"2026-12-26T06:11:00Z",
                    "departure":"2026-12-26T06:12:00Z",
                    "track":"A"
                  },
                  "mode":"TRAM",
                  "realTime":true,
                  "headsign":"Centraal Station",
                  "routeColor":"C62828",
                  "routeTextColor":"#FFFFFF",
                  "routeShortName":"17",
                  "displayName":"17",
                  "tripId":"nl-trip-17-0711",
                  "cancelled":false
                }
              ]
            }"""
        val dep = parseMotisStoptimes(raw).departures.single()
        assertEquals("17", dep.line)
        assertEquals("Centraal Station", dep.to)
        assertEquals(TransitLegMode.Tram, dep.mode)
        assertEquals("nl-trip-17-0711", dep.tripId)
        assertEquals("c62828", dep.routeColorHex)
        assertEquals("ffffff", dep.routeTextColorHex)
        assertEquals("nl-OpenOV_4228747", dep.boardStopId)
        assertEquals("Amsterdam, Dam", dep.boardStopName)
        assertEquals(GeoPoint(52.3731, 4.8926), dep.boardStopPoint)
        assertEquals(1, dep.delay)
    }

    @Test
    fun stationboardParsesPassListAndStationCoordinate() {
        val raw =
            """{
              "station":{"name":"Zürich, Bahnhofplatz/HB","coordinate":{"type":"WGS84","x":47.37717,"y":8.53951}},
              "stationboard":[
                {
                  "category":"T",
                  "number":"3",
                  "to":"Zürich, Klusplatz",
                  "stop":{"departureTimestamp":1798283460,"delay":2,"platform":"B","prognosis":{"platform":"B"}},
                  "passList":[
                    {"station":{"id":"8587348","name":"Zürich, Bahnhofplatz/HB","coordinate":{"x":47.37717,"y":8.53951}},"arrivalTimestamp":null,"departureTimestamp":1798283460,"delay":2,"platform":"B","prognosis":{"platform":"B"}},
                    {"station":{"id":"8588078","name":"Zürich, Central","coordinate":{"x":47.3767,"y":8.5440}},"arrivalTimestamp":1798283580,"departureTimestamp":1798283580,"delay":2,"platform":null,"prognosis":{"platform":null}},
                    {"station":{"id":"8591234","name":"Zürich, Klusplatz","coordinate":{"x":47.3672,"y":8.5671}},"arrivalTimestamp":1798284120,"departureTimestamp":null,"delay":1,"platform":null,"prognosis":{"platform":null}}
                  ]
                }
              ]
            }"""
        val ans = parseStationboard(raw)
        assertEquals(GeoPoint(47.37717, 8.53951), ans.stopPoint)
        val dep = ans.departures.single()
        assertEquals(TransitLegMode.Tram, dep.mode)
        assertEquals(3, dep.passList.size)
        assertEquals("8587348", dep.passList[0].stopId)
        assertEquals(GeoPoint(47.3767, 8.5440), dep.passList[1].point)
        assertEquals(2, dep.passList[1].delayMinutes)
        assertEquals("B", dep.passList[0].shownTrack)
    }

    @Test
    fun tapDepartureLoadsTripRunAndRefreshesEvery60SecondsOnlyWhileCollected() =
        runTest {
            var tripCalls = 0
            val runStops =
                listOf(
                    TransitStopPoint(
                        "Osdorp",
                        GeoPoint(52.356, 4.789),
                        time = Instant.parse("2026-12-26T05:50:00Z"),
                        scheduledTime = Instant.parse("2026-12-26T05:50:00Z"),
                        stopId = "s0",
                    ),
                    TransitStopPoint(
                        "Amsterdam, Dam",
                        damPoint,
                        time = Instant.parse("2026-12-26T06:11:00Z"),
                        scheduledTime = Instant.parse("2026-12-26T06:11:00Z"),
                        stopId = "s1",
                    ),
                    TransitStopPoint(
                        "Centraal Station",
                        GeoPoint(52.3791, 4.9003),
                        arrivalTime = Instant.parse("2026-12-26T06:17:00Z"),
                        scheduledArrivalTime = Instant.parse("2026-12-26T06:17:00Z"),
                        stopId = "s2",
                    ),
                )
            val leg =
                TransitLeg(
                    mode = TransitLegMode.Tram,
                    routeShortName = "17",
                    routeLongName = null,
                    routeColorHex = null,
                    routeTextColorHex = null,
                    headsign = "Centraal Station",
                    agencyName = "GVB",
                    from = runStops.first(),
                    to = runStops.last(),
                    durationSeconds = 1620L,
                    distanceMeters = null,
                    points = listOf(runStops[0].point!!, runStops[1].point!!, runStops[2].point!!),
                    intermediateStops = listOf(runStops[1]),
                    realTime = true,
                    cancelled = false,
                    tripId = "trip-17",
                )
            val board =
                StopBoard(
                    stop = "Amsterdam, Dam",
                    departures =
                        listOf(
                            Departure(
                                line = "17",
                                to = "Centraal Station",
                                planned = Instant.parse("2026-12-26T06:11:00Z").epochSeconds,
                                mode = TransitLegMode.Tram,
                                tripId = "trip-17",
                                boardStopId = "s1",
                                boardStopPoint = damPoint,
                            ),
                            Departure(
                                line = "2",
                                to = "Nieuw Sloten",
                                planned = Instant.parse("2026-12-26T06:14:00Z").epochSeconds,
                                mode = TransitLegMode.Tram,
                                tripId = "trip-2",
                            ),
                        ),
                    server = "https://motis.test",
                    api = DeparturesApi.Motis,
                    stopId = "s1",
                    stopPoint = damPoint,
                )
            val routing =
                object : TransitRouting {
                    override suspend fun plan(
                        from: GeoPoint,
                        to: GeoPoint,
                        time: TransitTimeChoice,
                        pageCursor: String?,
                    ) = TransitPlanAnswer.Unreachable

                    override suspend fun trip(
                        tripId: String,
                        preferredServer: String?,
                        bypassCache: Boolean,
                    ): TransitTripRunAnswer {
                        tripCalls += 1
                        val updatedLeg =
                            if (tripCalls >= 2) {
                                leg.copy(
                                    intermediateStops =
                                        listOf(runStops[1].copy(delayMinutes = 3)),
                                )
                            } else {
                                leg
                            }
                        return TransitTripRunAnswer.Found(
                            TransitTripRun(
                                tripId = tripId,
                                itinerary =
                                    TransitItinerary(
                                        id = tripId,
                                        startTime = runStops.first().plannedTime!!,
                                        endTime = runStops.last().plannedArrivalTime!!,
                                        durationSeconds = 1620L,
                                        transfers = 0,
                                        legs = listOf(updatedLeg),
                                    ),
                                server = preferredServer ?: "https://motis.test",
                            ),
                        )
                    }
                }
            val clock = schedulerClock(Instant.parse("2026-12-26T06:09:00Z").toEpochMilliseconds())
            val controller =
                DeparturesController(
                    source = Departures { DeparturesAnswer.Found(board) },
                    scope = backgroundScope,
                    clock = clock,
                    transit = routing,
                    offlineMode = { false },
                )

            // Opening the board fetches zero /trip runs for shown rows.
            controller.open(damStop)
            runCurrent()
            assertEquals(0, tripCalls)

            // Tapping one row fetches /trip once and opens the run at boardStopIndex = 1.
            controller.selectDeparture(damStop, board, board.departures.first())
            runCurrent()
            assertEquals(1, tripCalls)
            val run = controller.runState.value
            assertNotNull(run)
            assertEquals(1, run.boardStopIndex)
            assertTrue(run.hasShape)

            // Passed stop (0) is dimmed; boarded stop (1) is marked; upcoming (2) is major; line has geometry.
            val allStops = run.leg.allStops()
            assertEquals(1, departureRunStopFeatures(allStops, run.boardStopIndex, DepartureStopBucket.Dimmed).features.size)
            assertEquals(1, departureRunStopFeatures(allStops, run.boardStopIndex, DepartureStopBucket.Board).features.size)
            assertEquals(1, departureRunStopFeatures(allStops, run.boardStopIndex, DepartureStopBucket.UpcomingMajor).features.size)
            assertEquals(1, transitLegFeatures(run.itinerary).features.size)

            // No collector -> 60 s refresh pauses in the background.
            advanceTimeBy(120_000)
            runCurrent()
            assertEquals(1, tripCalls)

            // While collected on screen -> refreshes and updates live delay.
            val collectJob = backgroundScope.launch { controller.runState.collect {} }
            runCurrent()
            assertEquals(2, tripCalls)
            assertEquals(
                3,
                controller.runState.value
                    ?.leg
                    ?.intermediateStops
                    ?.single()
                    ?.delayMinutes,
            )

            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(3, tripCalls)
            collectJob.cancel()
            controller.closeRun()
        }

    @Test
    fun loopLinePassingStopTwicePicksExactPassAndSplitsBoundsSequentially() {
        val stopX = GeoPoint(47.370, 8.530)
        val stopA = GeoPoint(47.375, 8.540)
        val stopB = GeoPoint(47.382, 8.545)
        val firstPass = Instant.parse("2026-12-26T08:10:00Z")
        val secondPass = Instant.parse("2026-12-26T08:30:00Z")
        val stops =
            listOf(
                TransitStopPoint(
                    "X",
                    stopX,
                    time = Instant.parse("2026-12-26T08:00:00Z"),
                    scheduledTime = Instant.parse("2026-12-26T08:00:00Z"),
                    stopId = "sx",
                ),
                TransitStopPoint("A", stopA, time = firstPass, scheduledTime = firstPass, stopId = "sa"),
                TransitStopPoint(
                    "B",
                    stopB,
                    time = Instant.parse("2026-12-26T08:20:00Z"),
                    scheduledTime = Instant.parse("2026-12-26T08:20:00Z"),
                    stopId = "sb",
                ),
                TransitStopPoint("A", stopA, time = secondPass, scheduledTime = secondPass, stopId = "sa"),
                TransitStopPoint(
                    "X",
                    stopX,
                    arrivalTime = Instant.parse("2026-12-26T08:40:00Z"),
                    scheduledArrivalTime = Instant.parse("2026-12-26T08:40:00Z"),
                    stopId = "sx",
                ),
            )
        val leg =
            TransitLeg(
                mode = TransitLegMode.Bus,
                routeShortName = "10",
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = "Loop",
                agencyName = null,
                from = stops.first(),
                to = stops.last(),
                durationSeconds = 2400L,
                distanceMeters = null,
                points = listOf(stopX, stopA, stopB, stopA, stopX),
                intermediateStops = stops.subList(1, stops.lastIndex),
                realTime = false,
                cancelled = false,
            )
        val stop = TransitStop("A", stopA, StopKind.Bus)
        val board = StopBoard("A", emptyList(), stopId = "sa", stopPoint = stopA)
        val dep1 = Departure("Bus 10", "Loop", firstPass.epochSeconds, boardStopId = "sa", boardStopPoint = stopA)
        val dep2 = Departure("Bus 10", "Loop", secondPass.epochSeconds, boardStopId = "sa", boardStopPoint = stopA)

        assertEquals(1, findBoardStopIndex(stops, stop, board, dep1))
        assertEquals(3, findBoardStopIndex(stops, stop, board, dep2))

        // From second pass (idx 3) to end (idx 4) excludes Stop B at 47.382.
        val secondPassBounds = fromStopToEndBounds(leg, stops, 3)
        assertNotNull(secondPassBounds)
        assertTrue(secondPassBounds.north <= 47.376, "Expected north <= 47.376 without Stop B, got ${secondPassBounds.north}")
        // From first pass (idx 1) to end includes Stop B at 47.382.
        val firstPassBounds = fromStopToEndBounds(leg, stops, 1)
        assertNotNull(firstPassBounds)
        assertTrue(firstPassBounds.north >= 47.381)
    }

    @Test
    fun swissMatchMatchesUniqueTripAcrossMidnightAndRefusesWhenTwoTripsFit() =
        runTest {
            val plannedMidnight = Instant.parse("2026-12-27T00:15:00Z").epochSeconds
            val target = Departure("Tram 3", "Zürich, Klusplatz", plannedMidnight, mode = TransitLegMode.Tram)
            val motisUnique =
                listOf(
                    Departure("3", "Klusplatz", plannedMidnight, mode = TransitLegMode.Tram, tripId = "motis-3-unique"),
                    Departure("3", "Albisrieden", plannedMidnight, mode = TransitLegMode.Tram, tripId = "motis-3-other"),
                    Departure("Bus 3", "Klusplatz", plannedMidnight, mode = TransitLegMode.Bus, tripId = "motis-bus-3"),
                )
            assertEquals(MotisMatchOutcome.Unique("motis-3-unique"), matchMotisDepartureTrip(motisUnique, target))

            // Two distinct tripIds fitting the same line, direction and minute -> Ambiguous.
            val motisTwo =
                listOf(
                    Departure("3", "Klusplatz", plannedMidnight, mode = TransitLegMode.Tram, tripId = "motis-3-a"),
                    Departure("3", "Zürich, Klusplatz", plannedMidnight, mode = TransitLegMode.Tram, tripId = "motis-3-b"),
                )
            assertEquals(MotisMatchOutcome.Ambiguous, matchMotisDepartureTrip(motisTwo, target))

            // Full HttpDepartures Swiss match -> ambiguous falls back to passList without invented line.
            val zhPoint = GeoPoint(47.37717, 8.53951)
            val zhStop = TransitStop("Bahnhofplatz/HB", zhPoint, StopKind.Rail)
            val passList =
                listOf(
                    TransitStopPoint("Zürich, Bahnhofplatz/HB", zhPoint, scheduledTime = Instant.fromEpochSeconds(plannedMidnight)),
                    TransitStopPoint(
                        "Zürich, Klusplatz",
                        GeoPoint(47.3672, 8.5671),
                        scheduledArrivalTime =
                            Instant.fromEpochSeconds(plannedMidnight + 600),
                    ),
                )
            val swissDep = Departure("Tram 3", "Zürich, Klusplatz", plannedMidnight, mode = TransitLegMode.Tram, passList = passList)
            val swissBoard =
                StopBoard(
                    "Zürich, Bahnhofplatz/HB",
                    listOf(swissDep),
                    server = "https://transport.test",
                    api = DeparturesApi.TransportApi,
                    stopId = "8587348",
                    stopPoint = zhPoint,
                )

            var responseMode = "ambiguous"
            val engine =
                MockEngine { request ->
                    when (request.url.encodedPath) {
                        "/api/v1/map/stops" -> {
                            respond(
                                """[{"stopId":"ch-hb","name":"Zürich, Bahnhofplatz/HB","lat":47.37717,"lon":8.53951,"modes":["TRAM"]}]""",
                                HttpStatusCode.OK,
                                jsonHeaders,
                            )
                        }

                        "/api/v1/stoptimes" -> {
                            val body =
                                if (responseMode == "ambiguous") {
                                    """{"place":{"name":"Zürich, Bahnhofplatz/HB","tz":"Europe/Zurich"},"stopTimes":[
                                      {"mode":"TRAM","displayName":"3","headsign":"Klusplatz","tripId":"t-a","realTime":false,"cancelled":false,"place":{"scheduledDeparture":"2026-12-27T00:15:00Z","departure":"2026-12-27T00:15:00Z"}},
                                      {"mode":"TRAM","displayName":"3","headsign":"Klusplatz","tripId":"t-b","realTime":false,"cancelled":false,"place":{"scheduledDeparture":"2026-12-27T00:15:00Z","departure":"2026-12-27T00:15:00Z"}}
                                    ]}"""
                                } else {
                                    """{"place":{"name":"Zürich, Bahnhofplatz/HB","tz":"Europe/Zurich"},"stopTimes":[
                                      {"mode":"TRAM","displayName":"3","headsign":"Klusplatz","tripId":"t-unique","realTime":false,"cancelled":false,"place":{"scheduledDeparture":"2026-12-27T00:15:00Z","departure":"2026-12-27T00:15:00Z"}}
                                    ]}"""
                                }
                            respond(body, HttpStatusCode.OK, jsonHeaders)
                        }

                        else -> {
                            respondError(HttpStatusCode.NotFound)
                        }
                    }
                }
            val httpDepartures =
                HttpDepartures(HttpClient(engine)) {
                    listOf(
                        ServerEntry("Transport", "https://transport.test", departuresApi = DeparturesApi.TransportApi),
                        ServerEntry("Transitous", "https://motis.test", departuresApi = DeparturesApi.Motis),
                    )
                }
            val routing =
                object : TransitRouting {
                    override suspend fun plan(
                        from: GeoPoint,
                        to: GeoPoint,
                        time: TransitTimeChoice,
                        pageCursor: String?,
                    ) = TransitPlanAnswer.Unreachable

                    override suspend fun trip(
                        tripId: String,
                        preferredServer: String?,
                        bypassCache: Boolean,
                    ): TransitTripRunAnswer {
                        val leg =
                            TransitLeg(
                                mode = TransitLegMode.Tram,
                                routeShortName = "3",
                                routeLongName = null,
                                routeColorHex = null,
                                routeTextColorHex = null,
                                headsign = "Klusplatz",
                                agencyName = "VBZ",
                                from = passList.first(),
                                to = passList.last(),
                                durationSeconds = 600L,
                                distanceMeters = null,
                                points = listOf(zhPoint, GeoPoint(47.370, 8.555), GeoPoint(47.3672, 8.5671)),
                                intermediateStops = emptyList(),
                                realTime = false,
                                cancelled = false,
                                tripId = tripId,
                            )
                        return TransitTripRunAnswer.Found(
                            TransitTripRun(
                                tripId,
                                TransitItinerary(
                                    tripId,
                                    passList.first().plannedTime!!,
                                    passList.last().plannedArrivalTime!!,
                                    600L,
                                    0,
                                    listOf(leg),
                                ),
                                preferredServer ?: "https://motis.test",
                            ),
                        )
                    }
                }
            var matchResult: MotisTripMatch =
                assertIs<MotisTripMatch.NotFound>(
                    httpDepartures.findMotisTrip(zhStop, swissBoard, swissDep),
                )
            responseMode = "unique"
            val uniqueMatch =
                assertIs<MotisTripMatch.Found>(
                    httpDepartures.findMotisTrip(zhStop, swissBoard, swissDep),
                )
            assertEquals("t-unique", uniqueMatch.tripId)

            val controller =
                DeparturesController(
                    source = httpDepartures,
                    scope = backgroundScope,
                    transit = routing,
                    findMotisTrip = { _, _, _ -> matchResult },
                    offlineMode = { false },
                )

            // Ambiguous match -> refuses and opens passList stops with NO invented line.
            controller.selectDeparture(zhStop, swissBoard, swissDep)
            runCurrent()
            val fallbackRun = controller.runState.value
            assertNotNull(fallbackRun)
            assertFalse(fallbackRun.hasShape)
            assertNull(fallbackRun.tripId)
            assertEquals(0, transitLegFeatures(fallbackRun.itinerary).features.size)
            assertEquals(2, fallbackRun.leg.allStops().size)

            // Unambiguous match -> opens full MOTIS shape.
            matchResult = uniqueMatch
            controller.closeRun()
            controller.selectDeparture(zhStop, swissBoard, swissDep)
            runCurrent()
            val matchedRun = controller.runState.value
            assertNotNull(matchedRun)
            assertTrue(matchedRun.hasShape)
            assertEquals("t-unique", matchedRun.tripId)
            assertEquals(1, transitLegFeatures(matchedRun.itinerary).features.size)
        }

    @Test
    fun offlineUnreachableOrNotFoundLeavesBoardUpAndReportsRowFailure() =
        runTest {
            val dep = Departure("17", "Centraal Station", 1_798_283_460L, mode = TransitLegMode.Tram, tripId = "missing-trip")
            val board = StopBoard("Amsterdam, Dam", listOf(dep), api = DeparturesApi.Motis)
            var answer: TransitTripRunAnswer = TransitTripRunAnswer.NotFound
            var offline = true
            val controller =
                DeparturesController(
                    source = Departures { DeparturesAnswer.Found(board) },
                    scope = backgroundScope,
                    transit =
                        object : TransitRouting {
                            override suspend fun plan(
                                from: GeoPoint,
                                to: GeoPoint,
                                time: TransitTimeChoice,
                                pageCursor: String?,
                            ) = TransitPlanAnswer.Unreachable

                            override suspend fun trip(
                                tripId: String,
                                preferredServer: String?,
                                bypassCache: Boolean,
                            ) = answer
                        },
                    offlineMode = { offline },
                )
            controller.open(damStop)
            runCurrent()

            controller.selectDeparture(damStop, board, dep)
            runCurrent()
            assertNull(controller.runState.value)
            assertEquals(DepartureRunFailure.Offline, controller.rowNotice.value?.failure)
            assertEquals(board, controller.state.value?.board)

            offline = false
            answer = TransitTripRunAnswer.Unreachable
            controller.selectDeparture(damStop, board, dep)
            runCurrent()
            assertNull(controller.runState.value)
            assertEquals(DepartureRunFailure.Unreachable, controller.rowNotice.value?.failure)

            answer = TransitTripRunAnswer.NotFound
            controller.selectDeparture(damStop, board, dep)
            runCurrent()
            assertNull(controller.runState.value)
            assertEquals(DepartureRunFailure.NotFound, controller.rowNotice.value?.failure)
        }

    @Test
    fun processDeathSaversAndPopBackStackRestoreRunHostAndCamera() =
        runTest {
            val stopPoints =
                listOf(
                    TransitStopPoint("Osdorp", GeoPoint(52.356, 4.789), time = Instant.parse("2026-12-26T05:50:00Z")),
                    TransitStopPoint("Amsterdam, Dam", damPoint, time = Instant.parse("2026-12-26T06:11:00Z"), track = "A"),
                    TransitStopPoint("Centraal Station", GeoPoint(52.3791, 4.9003), arrivalTime = Instant.parse("2026-12-26T06:17:00Z")),
                )
            val dep =
                Departure(
                    "17",
                    "Centraal Station",
                    Instant.parse("2026-12-26T06:11:00Z").epochSeconds,
                    mode = TransitLegMode.Tram,
                    tripId = "nl-trip-17",
                )
            val leg =
                TransitLeg(
                    mode = TransitLegMode.Tram,
                    routeShortName = "17",
                    routeLongName = "Tram 17",
                    routeColorHex = "c62828",
                    routeTextColorHex = "ffffff",
                    headsign = "Centraal Station",
                    agencyName = "GVB",
                    from = stopPoints.first(),
                    to = stopPoints.last(),
                    durationSeconds = 1620L,
                    distanceMeters = null,
                    points = stopPoints.mapNotNull { it.point },
                    intermediateStops = listOf(stopPoints[1]),
                    realTime = true,
                    cancelled = false,
                    tripId = "nl-trip-17",
                )
            val board =
                StopBoard(
                    "Amsterdam, Dam",
                    listOf(dep),
                    timeZoneId = "Europe/Amsterdam",
                    api = DeparturesApi.Motis,
                    stopId = "dam-1",
                    stopPoint = damPoint,
                )
            val run =
                DepartureRunState(
                    hostStop = damStop,
                    hostBoard = board,
                    departure = dep,
                    key = DepartureTapKey.of(dep),
                    itinerary =
                        TransitItinerary(
                            "nl-trip-17",
                            stopPoints.first().time!!,
                            stopPoints.last().arrivalTime!!,
                            1620L,
                            0,
                            listOf(leg),
                        ),
                    leg = leg,
                    boardStopIndex = 1,
                    hasShape = true,
                    tripId = "nl-trip-17",
                    server = "https://api.transitous.org",
                    fittedRunKey = "nl-trip-17",
                )
            val saverScope = SaverScope { true }
            val restore = run.toRestore()
            val restoredRun = with(DepartureRunRestoreSaver) { restore(with(saverScope) { save(restore) }!!) }
            assertNotNull(restoredRun)
            assertEquals(run.boardStopIndex, restoredRun.boardStopIndex)
            assertEquals(run.tripId, restoredRun.tripId)
            assertEquals(run.leg.allStops().size, restoredRun.leg.allStops().size)

            val hostPlace =
                PlaceRef("https://www.openstreetmap.org/node/9140785825", "Dam", damPoint, null, PlaceSource.Map, category = "Tram stop")
            val host = DepartureActiveHost(hostPlace.uri, SheetStop.Full, 240, SavedCameraView(52.37, 4.89, 15.0, 0.0, 0.0))
            val restoredHost = with(DepartureActiveHostSaver) { restore(with(saverScope) { save(host) }!!) }
            assertEquals(host, restoredHost)

            val stopB =
                PlaceRef("geo:52.3791,4.9003", "Centraal Station", GeoPoint(52.3791, 4.9003), null, PlaceSource.Map, category = "Station")
            val entry =
                DepartureBackEntry(
                    stopPlace = stopB,
                    hostPlace = hostPlace,
                    restore = restore,
                    hostSheetStop = SheetStop.Full,
                    hostScrollOffset = 240,
                    hostCamera = host.hostCamera,
                    runCamera = SavedCameraView(52.375, 4.895, 13.5, 0.0, 0.0),
                    runSheetStop = SheetStop.Half,
                )
            val restoredStack = with(DepartureBackStackSaver) { restore(with(saverScope) { save(listOf(entry)) }!!) }
            assertEquals(1, restoredStack?.size)
            assertEquals(stopB.name, restoredStack!!.single().stopPlace.name)

            val ui =
                MapRouteUiState(
                    tappedState = mutableStateOf(null),
                    routeHostPlaceState = mutableStateOf(null),
                    choosingEndState = mutableStateOf(null),
                    pickingMapEndState = mutableStateOf(null),
                    pickingAreaState = mutableStateOf(false),
                    trackMarkState = mutableStateOf(null),
                    savedPinJobState = mutableStateOf(null),
                    onMapRoutePickState = mutableStateOf(null),
                    guidedTappedPlaceState = mutableStateOf(null),
                    mapDataShown = mutableStateOf(false),
                    uncoveredMapState = mutableStateOf<Pair<String, DpRect>?>(null),
                    sheetAtTopState = mutableStateOf(false),
                    cardCoverState = mutableStateOf<Dp?>(null),
                    trackCardPlacedForState = mutableLongStateOf(-1L),
                    sheetMovedState = mutableStateOf(false),
                )
            ui.browsingDepartureStopState.value = stopB
            ui.departureBackStackState.value = restoredStack
            ui.pendingDepartureScrollState.value = DeparturePendingScroll(hostPlace.uri, 240, 1)
            val controller =
                DeparturesController(
                    source = Departures { DeparturesAnswer.Found(board) },
                    scope = backgroundScope,
                )
            popDepartureBackStack(ui, controller)

            assertNull(ui.browsingDepartureStopState.value)
            assertTrue(ui.departureBackStackState.value.isEmpty())
            assertEquals(entry.runCamera, ui.pendingCameraRestoreState.value)
            assertEquals(entry.hostCamera, ui.activeDepartureHostState.value?.hostCamera)
            assertEquals(run.tripId, controller.runState.value?.tripId)

            // Two-hop Back stack: Stop A -> Run 1 -> Stop B -> Run 2 -> Stop C -> Back to Stop B (Run 2) -> Back to Stop A (Run 1).
            val stopC = stopB.copy(uri = "osm:node:202", name = "Centraal Station")
            val entry2 = entry.copy(stopPlace = stopC, hostPlace = stopB)
            ui.departureBackStackState.value = listOf(entry, entry2)
            ui.browsingDepartureStopState.value = stopC
            popDepartureBackStack(ui, controller)

            assertEquals(stopB, ui.browsingDepartureStopState.value)
            assertEquals("1:${stopB.uri}", ui.centeredBrowsedStopKeyState.value)
            assertEquals(1, ui.departureBackStackState.value.size)

            controller.close()
            assertNull(controller.runState.value)

            // Single-stop passList cannot form a route leg.
            val singlePass = Departure("3", "Klusplatz", 1000L, passList = listOf(stopPoints.first()))
            assertNull(passListToTransitLeg(singlePass))
        }

    @Test
    fun parseMotisTripWithoutGeometryReturnsNoPointsAndDrawsNoLine() {
        val noGeom =
            """{
              "startTime": "2026-12-26T22:50:00Z",
              "endTime": "2026-12-26T23:18:00Z",
              "duration": 1680,
              "transfers": 0,
              "legs": [{
                "mode": "TRAM",
                "routeShortName": "17",
                "headsign": "Centraal Station",
                "from": {"name": "Osdorp", "lat": 52.356, "lon": 4.789, "departure": "2026-12-26T22:50:00Z"},
                "to": {"name": "Centraal Station", "lat": 52.3791, "lon": 4.9003, "arrival": "2026-12-26T23:18:00Z"},
                "intermediateStops": [
                  {"name": "Amsterdam, Dam", "lat": 52.3731, "lon": 4.8926, "departure": "2026-12-26T23:11:00Z"}
                ],
                "duration": 1680
              }]
            }"""
        val emptyGeom =
            """{
              "startTime": "2026-12-26T22:50:00Z",
              "endTime": "2026-12-26T23:18:00Z",
              "duration": 1680,
              "transfers": 0,
              "legs": [{
                "mode": "TRAM",
                "routeShortName": "17",
                "headsign": "Centraal Station",
                "from": {"name": "Osdorp", "lat": 52.356, "lon": 4.789, "departure": "2026-12-26T22:50:00Z"},
                "to": {"name": "Centraal Station", "lat": 52.3791, "lon": 4.9003, "arrival": "2026-12-26T23:18:00Z"},
                "duration": 1680,
                "legGeometry": {"points": "", "precision": 6}
              }]
            }"""
        val parsedNoGeom = parseMotisTrip(noGeom, "trip-no-geom", "https://motis.test")
        val parsedEmptyGeom = parseMotisTrip(emptyGeom, "trip-empty-geom", "https://motis.test")
        assertNotNull(parsedNoGeom)
        assertNotNull(parsedEmptyGeom)
        val leg1 = parsedNoGeom.leg
        val leg2 = parsedEmptyGeom.leg
        assertNotNull(leg1)
        assertNotNull(leg2)
        assertTrue(leg1.points.isEmpty())
        assertTrue(leg2.points.isEmpty())
        assertEquals(0, transitLegFeatures(parsedNoGeom.itinerary).features.size)
        assertEquals(0, transitLegFeatures(parsedEmptyGeom.itinerary).features.size)
    }

    @Test
    fun openNullClosesBoardWithoutClosingActiveRun() =
        runTest {
            val dep = Departure("17", "Centraal Station", 1_798_283_460L, mode = TransitLegMode.Tram, tripId = "nl-17")
            val board = StopBoard("Amsterdam, Dam", listOf(dep), api = DeparturesApi.Motis)
            val leg =
                TransitLeg(
                    mode = TransitLegMode.Tram,
                    routeShortName = "17",
                    routeLongName = null,
                    routeColorHex = null,
                    routeTextColorHex = null,
                    headsign = "Centraal Station",
                    agencyName = "GVB",
                    from = TransitStopPoint("Osdorp", GeoPoint(52.356, 4.789), time = Instant.fromEpochSeconds(1_798_283_000L)),
                    to =
                        TransitStopPoint(
                            "Centraal Station",
                            GeoPoint(52.3791, 4.9003),
                            arrivalTime = Instant.fromEpochSeconds(1_798_284_000L),
                        ),
                    durationSeconds = 1000L,
                    distanceMeters = null,
                    points = listOf(GeoPoint(52.356, 4.789), GeoPoint(52.3791, 4.9003)),
                    intermediateStops = emptyList(),
                    realTime = false,
                    cancelled = false,
                    tripId = "nl-17",
                )
            val controller =
                DeparturesController(
                    source = Departures { DeparturesAnswer.Found(board) },
                    scope = backgroundScope,
                    transit =
                        object : TransitRouting {
                            override suspend fun plan(
                                from: GeoPoint,
                                to: GeoPoint,
                                time: TransitTimeChoice,
                                pageCursor: String?,
                            ) = TransitPlanAnswer.Unreachable

                            override suspend fun trip(
                                tripId: String,
                                preferredServer: String?,
                                bypassCache: Boolean,
                            ) = TransitTripRunAnswer.Found(
                                TransitTripRun(
                                    tripId,
                                    TransitItinerary(tripId, leg.from.time!!, leg.to.arrivalTime!!, 1000L, 0, listOf(leg)),
                                    "https://motis.test",
                                ),
                            )
                        },
                    offlineMode = { false },
                )
            controller.open(damStop)
            runCurrent()
            controller.selectDeparture(damStop, board, dep)
            runCurrent()
            assertNotNull(controller.runState.value)

            controller.open(null)
            assertNull(controller.state.value)
            assertNotNull(controller.runState.value)
        }

    @Test
    fun swissPassListRunRefreshesViaOpenBoardOncePerMinuteAndOmitsNotUpdatedAfterDeparture() =
        runTest {
            val zhPoint = GeoPoint(47.37717, 8.53951)
            val zhStop = TransitStop("Bahnhofplatz/HB", zhPoint, StopKind.Rail)
            val planned = 1_798_283_460L // minute = 29971391
            val pass1 =
                listOf(
                    TransitStopPoint("Bahnhofplatz/HB", zhPoint, time = Instant.fromEpochSeconds(planned)),
                    TransitStopPoint("Klusplatz", GeoPoint(47.3672, 8.5671), arrivalTime = Instant.fromEpochSeconds(planned + 600L)),
                )
            val pass2 =
                listOf(
                    TransitStopPoint(
                        "Bahnhofplatz/HB",
                        zhPoint,
                        time = Instant.fromEpochSeconds(planned + 120L),
                        scheduledTime = Instant.fromEpochSeconds(planned),
                        delayMinutes = 2,
                    ),
                    TransitStopPoint("Klusplatz", GeoPoint(47.3672, 8.5671), arrivalTime = Instant.fromEpochSeconds(planned + 720L)),
                )
            val dep1 = Departure("Tram 3", "Klusplatz", planned, mode = TransitLegMode.Tram, passList = pass1)
            val dep2 = Departure("Tram 3", "Klusplatz", planned, delay = 2, live = true, mode = TransitLegMode.Tram, passList = pass2)
            val laterDep = Departure("Tram 3", "Klusplatz", planned + 600L, mode = TransitLegMode.Tram, passList = pass1)
            var currentEpochSec = planned - 90L
            var asks = 0
            var boardToServe = StopBoard("Zürich, Bahnhofplatz/HB", listOf(dep1), api = DeparturesApi.TransportApi)
            val controller =
                DeparturesController(
                    source =
                        Departures {
                            asks += 1
                            DeparturesAnswer.Found(boardToServe)
                        },
                    scope = backgroundScope,
                    clock =
                        object : kotlin.time.Clock {
                            override fun now(): Instant = Instant.fromEpochSeconds(currentEpochSec)
                        },
                    findMotisTrip = { _, _, _ -> MotisTripMatch.NotFound },
                    offlineMode = { false },
                )
            val stateJob = backgroundScope.launch { controller.state.collect {} }
            val runJob = backgroundScope.launch { controller.runState.collect {} }

            controller.open(zhStop)
            runCurrent()
            assertEquals(1, asks)

            controller.selectDeparture(zhStop, boardToServe, dep1)
            runCurrent()
            assertNotNull(controller.runState.value)

            // Next 60 s refresh: board updates with live delay; source.from asked only ONCE more (2 total, not 3).
            boardToServe = StopBoard("Zürich, Bahnhofplatz/HB", listOf(dep2), api = DeparturesApi.TransportApi)
            currentEpochSec = planned - 30L
            advanceTimeBy(DeparturesController.REFRESH)
            runCurrent()
            assertEquals(2, asks)
            assertEquals(
                2,
                controller.runState.value
                    ?.departure
                    ?.delay,
            )
            assertFalse(controller.runState.value?.notUpdated ?: true)

            // Once the departure has left (expected = planned + 120s), the stationboard drops it; note must stay hidden.
            boardToServe = StopBoard("Zürich, Bahnhofplatz/HB", listOf(laterDep), api = DeparturesApi.TransportApi)
            currentEpochSec = planned + 240L
            advanceTimeBy(DeparturesController.REFRESH)
            runCurrent()
            assertEquals(3, asks)
            assertFalse(controller.runState.value?.notUpdated ?: true)

            stateJob.cancel()
            runJob.cancel()
        }

    @Test
    fun departureSaversRejectCorruptCoordinatesNegativesAndNullBackStackSlots() {
        val saverScope = SaverScope { true }
        val validPoint = GeoPoint(52.37, 4.89)
        val stopA = TransitStopPoint("A", validPoint, time = Instant.parse("2026-12-26T06:11:00Z"))
        val stopB = TransitStopPoint("B", validPoint, arrivalTime = Instant.parse("2026-12-26T06:17:00Z"))
        val leg =
            TransitLeg(
                mode = TransitLegMode.Tram,
                routeShortName = "17",
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = "B",
                agencyName = null,
                from = stopA,
                to = stopB,
                durationSeconds = 600L,
                distanceMeters = 1200.0,
                points = listOf(validPoint),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val dep = Departure("17", "B", 1_766_729_460L, mode = TransitLegMode.Tram)
        val board = StopBoard("A", listOf(dep), stopPoint = validPoint)
        val restore =
            DepartureRunState(
                hostStop = TransitStop("A", validPoint, StopKind.Bus),
                hostBoard = board,
                departure = dep,
                key = DepartureTapKey.of(dep),
                itinerary = TransitItinerary("t1", stopA.time!!, stopB.arrivalTime!!, 600L, 0, listOf(leg)),
                leg = leg,
                boardStopIndex = 0,
                hasShape = true,
                tripId = "t1",
                server = "https://api.transitous.org",
                fittedRunKey = "t1",
            ).toRestore().copy(focusedPoint = validPoint)

        val savedRun = (with(DepartureRunRestoreSaver) { saverScope.save(restore) }!! as List<*>).toMutableList()
        // Corrupt optional board/focused coordinates and negative leg duration/distance do not crash.
        val legList = (savedRun[28] as List<*>).toMutableList()
        legList[7] = -10L
        legList[8] = Double.NaN
        @Suppress("UNCHECKED_CAST")
        val stopList = (legList[13] as List<List<Any?>>).map { it.toMutableList() }
        stopList[0][1] = Double.NaN
        stopList[0][5] = Long.MAX_VALUE
        legList[13] = stopList
        legList[14] = listOf(95.0, 4.89, 52.37, 4.89)
        savedRun[28] = legList
        savedRun[11] = 91.0
        savedRun[26] = Double.POSITIVE_INFINITY
        savedRun[29] = 99
        savedRun[34] = -95.0
        val sanitizedRun = assertNotNull(DepartureRunRestoreSaver.restore(savedRun))
        assertNull(sanitizedRun.hostBoard.stopPoint)
        assertNull(sanitizedRun.departure.boardStopPoint)
        assertNull(sanitizedRun.focusedPoint)
        assertNull(sanitizedRun.leg.from.point)
        assertNull(sanitizedRun.leg.from.time)
        assertEquals(listOf(validPoint), sanitizedRun.leg.points)
        assertEquals(0L, sanitizedRun.leg.durationSeconds)
        assertNull(sanitizedRun.leg.distanceMeters)
        assertNull(sanitizedRun.boardStopIndex)

        // A leg with a dropped or malformed stop returns null instead of creating a 1-stop leg or shifting indices.
        val shortStopLeg = legList.toMutableList().also { it[13] = listOf(stopList[0], listOf("bad")) }
        assertNull(DepartureRunRestoreSaver.restore(savedRun.toMutableList().also { it[28] = shortStopLeg }))

        // Corrupt host coordinates return null instead of throwing in GeoPoint.
        val badHostRun = savedRun.toMutableList().also { it[1] = 95.0 }
        assertNull(DepartureRunRestoreSaver.restore(badHostRun))

        // Corrupt camera coordinates or non-finite zoom/bearing/pitch return null; negative scroll clamps to 0.
        val host =
            DepartureActiveHost(
                "https://www.openstreetmap.org/node/1",
                SheetStop.Full,
                10,
                SavedCameraView(52.37, 4.89, 15.0, 0.0, 0.0),
            )
        val savedHost = (with(DepartureActiveHostSaver) { saverScope.save(host) }!! as List<*>).toMutableList()
        assertEquals(0, assertNotNull(DepartureActiveHostSaver.restore(savedHost.toMutableList().also { it[2] = -5 })).hostScrollOffset)
        assertNull(DepartureActiveHostSaver.restore(savedHost.toMutableList().also { it[3] = 95.0 }))
        assertNull(DepartureActiveHostSaver.restore(savedHost.toMutableList().also { it[5] = Double.NaN }))

        // Null PlaceRef slots in DepartureBackStackSaver do not throw NPE; negative host scroll clamps to 0.
        val hostPlace = PlaceRef("https://www.openstreetmap.org/node/1", "A", validPoint, null, PlaceSource.Map)
        val entry =
            DepartureBackEntry(
                stopPlace = hostPlace,
                hostPlace = hostPlace,
                restore = restore,
                hostSheetStop = SheetStop.Full,
                hostScrollOffset = 0,
                hostCamera = host.hostCamera,
                runCamera = host.hostCamera,
                runSheetStop = SheetStop.Half,
            )
        val savedStack = with(DepartureBackStackSaver) { saverScope.save(listOf(entry)) }!! as List<*>
        val corruptRow = (savedStack.single() as List<*>).toMutableList().also { it[0] = null }
        assertEquals(emptyList<DepartureBackEntry>(), DepartureBackStackSaver.restore(listOf(corruptRow)))
        val negScrollRow = (savedStack.single() as List<*>).toMutableList().also { it[4] = -12 }
        assertEquals(0, DepartureBackStackSaver.restore(listOf(negScrollRow))!!.single().hostScrollOffset)
    }
}
