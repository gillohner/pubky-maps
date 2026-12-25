package to.pubky.maps.routing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.transitCredits
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class TransitControllerTest {
    private val luzern = GeoPoint(47.0502, 8.3093)
    private val zurich = GeoPoint(47.3769, 8.5417)

    private fun trip(
        id: String,
        startEpoch: Long,
        endEpoch: Long,
        line: String,
    ): TransitItinerary {
        val dep = TransitStopPoint("Luzern", luzern, track = "3", time = Instant.fromEpochSeconds(startEpoch))
        val arr = TransitStopPoint("Zürich HB", zurich, track = "4", time = Instant.fromEpochSeconds(endEpoch))
        return TransitItinerary(
            id = id,
            startTime = Instant.fromEpochSeconds(startEpoch),
            endTime = Instant.fromEpochSeconds(endEpoch),
            durationSeconds = endEpoch - startEpoch,
            transfers = 0,
            legs =
                listOf(
                    TransitLeg(
                        mode = TransitLegMode.RegionalRail,
                        routeShortName = line,
                        routeLongName = null,
                        routeColorHex = null,
                        routeTextColorHex = null,
                        headsign = "Zürich HB",
                        agencyName = "SBB",
                        from = dep,
                        to = arr,
                        durationSeconds = endEpoch - startEpoch,
                        distanceMeters = null,
                        points = listOf(luzern, zurich),
                        intermediateStops = emptyList(),
                        realTime = true,
                        cancelled = false,
                    ),
                ),
        )
    }

    @Test
    fun transitModePlansSelectsTripsPagesEarlierLaterAndUpdatesFit() =
        runTest {
            val t0 = trip("t0", 1798229000, 1798231400, "IR70")
            val t1 = trip("t1", 1798230000, 1798232800, "IR75")
            val tEarlier = trip("tEarly", 1798227000, 1798229400, "IR70")
            val tLater = trip("tLate", 1798233000, 1798235400, "IR75")

            val askedCursors = mutableListOf<String?>()
            val askedTimes = mutableListOf<TransitTimeChoice>()
            var pagingShouldFail = false
            val transit =
                TransitRouting { _, _, time, cursor ->
                    askedTimes += time
                    askedCursors += cursor
                    when (cursor) {
                        "PREV", "PREV2" -> {
                            if (pagingShouldFail) {
                                TransitPlanAnswer.Unreachable
                            } else {
                                TransitPlanAnswer.Found(
                                    TransitPlan(
                                        listOf(tEarlier),
                                        previousCursor = "PREV2",
                                        nextCursor = "NEXT",
                                        server = "https://api.transitous.org",
                                    ),
                                )
                            }
                        }

                        "NEXT" -> {
                            TransitPlanAnswer.Found(
                                TransitPlan(
                                    listOf(tLater),
                                    previousCursor = "PREV",
                                    nextCursor = null,
                                    server = "https://api.transitous.org",
                                ),
                            )
                        }

                        else -> {
                            TransitPlanAnswer.Found(
                                TransitPlan(
                                    itineraries = listOf(t0, t1),
                                    previousCursor = "PREV",
                                    nextCursor = "NEXT",
                                    server = "https://api.transitous.org",
                                    enrichedBySwiss = true,
                                ),
                            )
                        }
                    }
                }
            val carRouting = Routing { _, _, _ -> RouteAnswer.Found(Route(listOf(luzern, zurich), 300.0, 4000.0), "https://valhalla.test") }
            val controller = DirectionsController(carRouting, backgroundScope, transit = transit)

            controller.start("osm:node/1", zurich, luzern)
            runCurrent()
            assertIs<RouteStatus.Found>(controller.directions.value?.status)

            controller.selectMode(TravelMode.Transit)
            runCurrent()
            val found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertEquals(0, found.selectedIndex)
            assertEquals(t0, controller.directions.value?.transitTripToFit)
            assertFalse(controller.directions.value?.canGuide ?: true)
            assertFalse(controller.directions.value?.hasGpxLine ?: true)

            controller.transitTripFitted(t0)
            assertNull(controller.directions.value?.transitTripToFit)

            // Selecting trip 1 resets transitTripToFit to t1
            controller.selectTransitTrip(1)
            assertEquals(1, (controller.directions.value?.status as RouteStatus.TransitFound).selectedIndex)
            assertEquals(t1, controller.directions.value?.transitTripToFit)
            controller.transitTripFitted(t1)

            // Loading earlier keeps t1 selected by id (now index 2)
            controller.loadEarlierTransit()
            runCurrent()
            val afterEarlier = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertEquals(listOf("tEarly", "t0", "t1"), afterEarlier.plan.itineraries.map { it.id })
            assertEquals(2, afterEarlier.selectedIndex)
            assertEquals(t1, afterEarlier.selectedTrip)

            // Loading later appends tLater and keeps t1 selected
            controller.loadLaterTransit()
            runCurrent()
            val afterLater = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertEquals(listOf("tEarly", "t0", "t1", "tLate"), afterLater.plan.itineraries.map { it.id })
            assertEquals(2, afterLater.selectedIndex)
            assertNull(afterLater.plan.nextCursor)

            // Failing earlier sets pagingError while preserving loaded trips
            pagingShouldFail = true
            controller.loadEarlierTransit()
            runCurrent()
            val afterFail = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertTrue(afterFail.pagingError)
            assertEquals(4, afterFail.plan.itineraries.size)

            // Changing time re-plans with ArriveBy
            val targetTime = Instant.parse("2026-12-26T09:00:00Z")
            controller.setTransitTime(TransitTimeChoice(TransitTimeMode.ArriveBy, targetTime))
            runCurrent()
            assertEquals(TransitTimeChoice(TransitTimeMode.ArriveBy, targetTime), askedTimes.last())
            assertNull(askedCursors.last())
        }

    @Test
    fun openTripCloseTripLegRunAndMapFocus() =
        runTest {
            val baseTrip = trip("t0", 1798229000, 1798231400, "IR70")
            val legWithId = baseTrip.legs.first().copy(tripId = "trip-ir70-full")
            val t0 = baseTrip.copy(legs = listOf(legWithId))
            val t1 = trip("t1", 1798230000, 1798232800, "IR75")
            val fullRunTrip = trip("run-ir70", 1798228000, 1798232400, "IR70")
            val fullRun = TransitTripRun("trip-ir70-full", fullRunTrip, "https://api.transitous.org")

            var runRequests = 0
            val transit =
                object : TransitRouting {
                    override suspend fun plan(
                        from: GeoPoint,
                        to: GeoPoint,
                        time: TransitTimeChoice,
                        pageCursor: String?,
                    ): TransitPlanAnswer =
                        TransitPlanAnswer.Found(
                            TransitPlan(
                                itineraries = listOf(t0, t1),
                                server = "https://api.transitous.org",
                            ),
                        )

                    override suspend fun trip(
                        tripId: String,
                        preferredServer: String?,
                    ): TransitTripRunAnswer {
                        runRequests++
                        return if (tripId == "trip-ir70-full") TransitTripRunAnswer.Found(fullRun) else TransitTripRunAnswer.NotFound
                    }
                }
            val carRouting = Routing { _, _, _ -> RouteAnswer.Found(Route(listOf(luzern, zurich), 300.0, 4000.0), "https://valhalla.test") }
            val controller = DirectionsController(carRouting, backgroundScope, transit = transit)

            controller.start("osm:node/1", zurich, luzern)
            controller.selectMode(TravelMode.Transit)
            runCurrent()
            controller.transitTripFitted(t0)

            // Open trip page
            controller.openTransitTrip(0)
            var found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertTrue(found.tripPageOpen)
            assertNull(found.tripRun)

            // Focus a stop and leg on the map
            val zug = TransitStopPoint("Zug", GeoPoint(47.1744, 8.5155))
            controller.focusTransitStop(zug)
            val stopFocus = assertIs<TransitMapFocus.Stop>(controller.directions.value?.transitFocusToMoveTo)
            assertEquals("Zug", stopFocus.name)
            controller.mapMovedToTransitFocus(stopFocus.tapCount)
            assertNull(controller.directions.value?.transitFocusToMoveTo)

            controller.focusTransitLeg(legWithId)
            val legFocus = assertIs<TransitMapFocus.Leg>(controller.directions.value?.transitFocusToMoveTo)
            controller.mapMovedToTransitFocus(legFocus.tapCount)

            // Open full run of the train -> map switches line and marks to fit full run
            controller.openTransitLegRun(legWithId)
            runCurrent()
            assertEquals(1, runRequests)
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertIs<TransitRunState.Found>(found.tripRun)
            assertEquals(fullRunTrip, controller.directions.value?.shownTransitLine)
            assertEquals(fullRunTrip, controller.directions.value?.transitTripToFit)

            // Close full run -> returns to trip page and planned trip
            controller.closeTransitRun()
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertNull(found.tripRun)
            assertTrue(found.tripPageOpen)
            assertEquals(t0, controller.directions.value?.shownTransitLine)

            // Selecting "Next option" while on trip page keeps tripPageOpen true
            controller.selectTransitTrip(1)
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertTrue(found.tripPageOpen)
            assertEquals(1, found.selectedIndex)

            // Close trip page -> returns to trip list
            controller.closeTransitTrip()
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertFalse(found.tripPageOpen)
        }

    @Test
    fun legRunNotFoundUnreachableAndCancellationRacesUpdateHealthAndStateCleanly() =
        runTest {
            val baseTrip = trip("t0", 1798229000, 1798231400, "IR70")
            val legWithId = baseTrip.legs.first().copy(tripId = "trip-ir70-full")
            val t0 = baseTrip.copy(legs = listOf(legWithId))
            val t1 = trip("t1", 1798230000, 1798232800, "IR75")
            var gate: CompletableDeferred<TransitTripRunAnswer>? = null
            var nextAnswer: TransitTripRunAnswer = TransitTripRunAnswer.Unreachable

            val health = ServiceHealth()
            val transit =
                object : TransitRouting {
                    override suspend fun plan(
                        from: GeoPoint,
                        to: GeoPoint,
                        time: TransitTimeChoice,
                        pageCursor: String?,
                    ): TransitPlanAnswer = TransitPlanAnswer.Found(TransitPlan(listOf(t0, t1), server = "https://api.transitous.org"))

                    override suspend fun trip(
                        tripId: String,
                        preferredServer: String?,
                    ): TransitTripRunAnswer = gate?.await() ?: nextAnswer
                }
            val carRouting = Routing { _, _, _ -> RouteAnswer.Found(Route(listOf(luzern, zurich), 300.0, 4000.0), "https://valhalla.test") }
            val controller = DirectionsController(carRouting, backgroundScope, health = health, transit = transit)

            controller.start("osm:node/1", zurich, luzern)
            controller.selectMode(TravelMode.Transit)
            runCurrent()

            // Unreachable sets Failed(notFound = false) and marks Routing unhealthy
            controller.openTransitLegRun(legWithId)
            runCurrent()
            var found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            val failedUnreachable = assertIs<TransitRunState.Failed>(found.tripRun)
            assertFalse(failedUnreachable.notFound)
            assertTrue(ServicePart.Routing in health.missing.value)

            // NotFound sets Failed(notFound = true) and recovers Routing
            nextAnswer = TransitTripRunAnswer.NotFound
            controller.openTransitLegRun(legWithId)
            runCurrent()
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            val failedNotFound = assertIs<TransitRunState.Failed>(found.tripRun)
            assertTrue(failedNotFound.notFound)
            assertFalse(ServicePart.Routing in health.missing.value)

            // Closing run while trip() is in flight ignores the late result
            val deferred = CompletableDeferred<TransitTripRunAnswer>()
            gate = deferred
            controller.openTransitLegRun(legWithId)
            runCurrent()
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertIs<TransitRunState.Loading>(found.tripRun)
            controller.closeTransitRun()
            deferred.complete(
                TransitTripRunAnswer.Found(
                    TransitTripRun("trip-ir70-full", trip("run", 1798228000, 1798232400, "IR70"), "https://api.transitous.org"),
                ),
            )
            runCurrent()
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertNull(found.tripRun)

            // Switching to another trip while in flight also ignores the stale run
            val deferred2 = CompletableDeferred<TransitTripRunAnswer>()
            gate = deferred2
            controller.openTransitLegRun(legWithId)
            runCurrent()
            controller.selectTransitTrip(1)
            deferred2.complete(
                TransitTripRunAnswer.Found(
                    TransitTripRun("trip-ir70-full", trip("run", 1798228000, 1798232400, "IR70"), "https://api.transitous.org"),
                ),
            )
            runCurrent()
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertNull(found.tripRun)
            assertEquals(1, found.selectedIndex)
        }

    @Test
    fun transitCreditsIncludeTransitousOptionalSwissAndFixTheMap() {
        val defaults = AppSettings().servers
        val plain = transitCredits(defaults, defaults[Service.PublicTransport].first().url, enrichedBySwiss = false)
        assertTrue(plain.contains(ServerDefaults.transitous))
        assertFalse(plain.contains(ServerDefaults.opendataChTimetable))
        assertEquals(ServerDefaults.fixTheMap, plain.last())

        val swiss = transitCredits(defaults, defaults[Service.PublicTransport].first().url, enrichedBySwiss = true)
        assertTrue(swiss.contains(ServerDefaults.transitous))
        assertTrue(swiss.contains(ServerDefaults.opendataChTimetable))
        assertEquals(ServerDefaults.fixTheMap, swiss.last())
    }
}
