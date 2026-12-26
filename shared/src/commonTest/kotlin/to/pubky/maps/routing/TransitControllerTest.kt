package to.pubky.maps.routing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.pollLiveTransit
import to.pubky.maps.map.pollTransitTicks
import to.pubky.maps.map.transitCredits
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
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
            val carRouting = Routing { _, _ -> RouteAnswer.Found(Route(listOf(luzern, zurich), 300.0, 4000.0), "https://valhalla.test") }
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
            val carRouting = Routing { _, _ -> RouteAnswer.Found(Route(listOf(luzern, zurich), 300.0, 4000.0), "https://valhalla.test") }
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
            val carRouting = Routing { _, _ -> RouteAnswer.Found(Route(listOf(luzern, zurich), 300.0, 4000.0), "https://valhalla.test") }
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

            // Closing a failed run, switching trips, or closing the trip page clears the Routing outage
            gate = null
            nextAnswer = TransitTripRunAnswer.Unreachable
            controller.openTransitLegRun(legWithId)
            runCurrent()
            assertTrue(ServicePart.Routing in health.missing.value)
            controller.closeTransitRun()
            assertFalse(ServicePart.Routing in health.missing.value)

            controller.openTransitLegRun(legWithId)
            runCurrent()
            assertTrue(ServicePart.Routing in health.missing.value)
            controller.selectTransitTrip(0)
            assertFalse(ServicePart.Routing in health.missing.value)

            controller.openTransitLegRun(legWithId)
            runCurrent()
            assertTrue(ServicePart.Routing in health.missing.value)
            controller.closeTransitTrip()
            assertFalse(ServicePart.Routing in health.missing.value)

            // ServiceHealth.tryAgain() retries a failed leg run and clears Routing once answered
            controller.openTransitLegRun(legWithId)
            runCurrent()
            assertTrue(ServicePart.Routing in health.missing.value)
            nextAnswer =
                TransitTripRunAnswer.Found(
                    TransitTripRun("trip-ir70-full", trip("run", 1798228000, 1798232400, "IR70"), "https://api.transitous.org"),
                )
            health.tryAgain()
            runCurrent()
            assertFalse(ServicePart.Routing in health.missing.value)
            assertIs<TransitRunState.Found>(assertIs<RouteStatus.TransitFound>(controller.directions.value?.status).tripRun)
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

    @Test
    fun followTransitTripTracksProgressRefreshesLiveDelaysAndReplansOnMissedChange() =
        runTest {
            var now = Instant.parse("2026-12-25T20:00:00Z")
            val testClock =
                object : kotlin.time.Clock {
                    override fun now(): Instant = now
                }
            val zug = GeoPoint(47.1744, 8.5155)
            val tramStop = GeoPoint(47.3772, 8.5420)
            val kunsthaus = GeoPoint(47.3702, 8.5486)

            val leg1Dep = Instant.parse("2026-12-25T20:05:00Z")
            val leg1Arr = Instant.parse("2026-12-25T20:45:00Z")
            val leg2Dep = Instant.parse("2026-12-25T20:50:00Z")
            val leg2Arr = Instant.parse("2026-12-25T20:58:00Z")

            val ir70 =
                TransitLeg(
                    mode = TransitLegMode.RegionalRail,
                    routeShortName = "IR70",
                    routeLongName = null,
                    routeColorHex = "1f6fb2",
                    routeTextColorHex = "ffffff",
                    headsign = "Zürich HB",
                    agencyName = "SBB",
                    from = TransitStopPoint("Luzern", luzern, track = "3", time = leg1Dep, scheduledTime = leg1Dep),
                    to =
                        TransitStopPoint(
                            "Zürich HB",
                            zurich,
                            track = "4",
                            time = leg1Arr,
                            scheduledTime = leg1Arr,
                            arrivalTime = leg1Arr,
                            scheduledArrivalTime = leg1Arr,
                        ),
                    durationSeconds = 2400,
                    distanceMeters = null,
                    points = listOf(luzern, zug, zurich),
                    intermediateStops =
                        listOf(
                            TransitStopPoint(
                                "Zug",
                                zug,
                                time = Instant.parse("2026-12-25T20:25:00Z"),
                                scheduledTime = Instant.parse("2026-12-25T20:25:00Z"),
                            ),
                        ),
                    realTime = true,
                    cancelled = false,
                    tripId = "trip-ir70",
                )
            val tram4 =
                TransitLeg(
                    mode = TransitLegMode.Tram,
                    routeShortName = "4",
                    routeLongName = null,
                    routeColorHex = "c62828",
                    routeTextColorHex = "ffffff",
                    headsign = "Tiefenbrunnen",
                    agencyName = "VBZ",
                    from = TransitStopPoint("Bahnhofquai", tramStop, time = leg2Dep, scheduledTime = leg2Dep),
                    to =
                        TransitStopPoint(
                            "Kunsthaus",
                            kunsthaus,
                            time = leg2Arr,
                            scheduledTime = leg2Arr,
                            arrivalTime = leg2Arr,
                            scheduledArrivalTime = leg2Arr,
                        ),
                    durationSeconds = 480,
                    distanceMeters = null,
                    points = listOf(tramStop, kunsthaus),
                    intermediateStops = emptyList(),
                    realTime = true,
                    cancelled = false,
                    tripId = "trip-tram4",
                )
            val initialTrip =
                TransitItinerary(
                    id = "initial",
                    startTime = leg1Dep,
                    endTime = leg2Arr,
                    durationSeconds = 3180,
                    transfers = 1,
                    legs = listOf(ir70, tram4),
                )
            val replannedTrip =
                trip("replanned", 1798232100, 1798232700, "Tram 6")
                    .let { base ->
                        val l =
                            base.legs.first().copy(
                                from =
                                    base.legs
                                        .first()
                                        .from
                                        .copy(point = zug),
                                to =
                                    base.legs
                                        .first()
                                        .to
                                        .copy(point = kunsthaus),
                            )
                        base.copy(
                            legs = listOf(l),
                            startTime = Instant.parse("2026-12-25T20:55:00Z"),
                            endTime = Instant.parse("2026-12-25T21:05:00Z"),
                        )
                    }

            var delayIr70 = false
            var planCalls = 0
            var replanShouldFail = false
            val transit =
                object : TransitRouting {
                    override suspend fun plan(
                        from: GeoPoint,
                        to: GeoPoint,
                        time: TransitTimeChoice,
                        pageCursor: String?,
                    ): TransitPlanAnswer {
                        planCalls++
                        return when {
                            planCalls == 1 -> {
                                TransitPlanAnswer.Found(
                                    TransitPlan(listOf(initialTrip), server = "https://api.transitous.org"),
                                )
                            }

                            replanShouldFail -> {
                                TransitPlanAnswer.Unreachable
                            }

                            else -> {
                                TransitPlanAnswer.Found(TransitPlan(listOf(replannedTrip), server = "https://api.transitous.org"))
                            }
                        }
                    }

                    override suspend fun trip(
                        tripId: String,
                        preferredServer: String?,
                    ): TransitTripRunAnswer =
                        when (tripId) {
                            "trip-ir70" -> {
                                val delayedArr = if (delayIr70) Instant.parse("2026-12-25T20:53:00Z") else leg1Arr
                                val updatedLeg = ir70.copy(to = ir70.to.copy(time = delayedArr, arrivalTime = delayedArr))
                                TransitTripRunAnswer.Found(
                                    TransitTripRun(
                                        tripId,
                                        initialTrip.copy(id = "run-ir70", legs = listOf(updatedLeg)),
                                        "https://api.transitous.org",
                                    ),
                                )
                            }

                            else -> {
                                TransitTripRunAnswer.NotFound
                            }
                        }
                }
            val carRouting =
                Routing { _, _ ->
                    RouteAnswer.Found(Route(listOf(luzern, kunsthaus), 300.0, 4000.0), "https://valhalla.test")
                }
            val controller = DirectionsController(carRouting, backgroundScope, clock = testClock, transit = transit)

            controller.start("osm:node/1", kunsthaus, luzern)
            controller.selectMode(TravelMode.Transit)
            runCurrent()

            assertTrue(controller.directions.value?.canFollowTransit == true)
            controller.openTransitTrip(0)
            controller.startGuidance(luzern)
            var d = controller.directions.value!!
            assertTrue(d.guiding)
            assertEquals(TransitStepKind.Board, d.transitProgress?.kind)
            assertEquals(luzern, d.focusedTransitStop)

            // Move halfway past Zug -> Get off at the next stop (Zürich HB)
            now = Instant.parse("2026-12-25T20:35:00Z")
            val pastZug = GeoPoint(47.2700, 8.5280)
            controller.guide(pastZug)
            d = controller.directions.value!!
            assertEquals(TransitStepKind.GetOffNextStop, d.transitProgress?.kind)
            assertEquals(zurich, d.focusedTransitStop)

            // Live delay pushes IR70 arrival to 20:53 (misses 20:50 Tram 4) -> auto-replan fails first -> shows No new trip + Re-plan
            delayIr70 = true
            replanShouldFail = true
            controller.refreshTransitLive()
            runCurrent()
            d = controller.directions.value!!
            assertTrue(d.guiding)
            assertEquals(RouteStatus.Unreachable, d.noNewRoute)
            assertEquals(
                8,
                (d.status as RouteStatus.TransitFound)
                    .selectedTrip
                    ?.firstTransitLeg
                    ?.to
                    ?.computedDelayMinutes,
            )

            // User taps Re-plan -> switches seamlessly to viable replanned trip
            replanShouldFail = false
            controller.replanTransit()
            runCurrent()
            d = controller.directions.value!!
            assertNull(d.noNewRoute)
            assertFalse(d.rerouting)
            assertEquals("replanned", (d.status as RouteStatus.TransitFound).selectedTrip?.id)

            // End guidance returns to trip page cleanly without clearing TransitFound
            controller.endGuidance()
            d = controller.directions.value!!
            assertFalse(d.guiding)
            assertNull(d.transitProgress)
            assertTrue((d.status as RouteStatus.TransitFound).tripPageOpen)
        }

    @Test
    fun staleGpsInTunnelFallsBackToScheduleAndReversedTripReplansForward() =
        runTest {
            var now = Instant.parse("2026-12-25T20:00:00Z")
            val testClock =
                object : kotlin.time.Clock {
                    override fun now(): Instant = now
                }
            val zug = GeoPoint(47.1744, 8.5155)
            val kunsthaus = GeoPoint(47.3702, 8.5486)
            val dep = Instant.parse("2026-12-25T20:02:00Z")
            val midTime = Instant.parse("2026-12-25T20:04:00Z")
            val arr = Instant.parse("2026-12-25T20:08:00Z")
            val leg =
                TransitLeg(
                    mode = TransitLegMode.Subway,
                    routeShortName = "U2",
                    routeLongName = null,
                    routeColorHex = null,
                    routeTextColorHex = null,
                    headsign = "Luzern",
                    agencyName = "MVG",
                    from = TransitStopPoint("Kunsthaus", kunsthaus, time = dep, scheduledTime = dep),
                    to = TransitStopPoint("Luzern", luzern, time = arr, scheduledTime = arr, arrivalTime = arr, scheduledArrivalTime = arr),
                    durationSeconds = 360,
                    distanceMeters = null,
                    points = listOf(kunsthaus, zug, luzern),
                    intermediateStops = listOf(TransitStopPoint("Zug", zug, time = midTime, scheduledTime = midTime)),
                    realTime = false,
                    cancelled = false,
                )
            val reversedTrip =
                TransitItinerary(
                    id = "rev-trip",
                    startTime = dep,
                    endTime = arr,
                    durationSeconds = 360,
                    transfers = 0,
                    legs = listOf(leg),
                )
            val askedPlanEnds = mutableListOf<Pair<GeoPoint, GeoPoint>>()
            val transit =
                TransitRouting { from, to, _, _ ->
                    askedPlanEnds += from to to
                    TransitPlanAnswer.Found(TransitPlan(listOf(reversedTrip), server = "https://api.transitous.org"))
                }
            val carRouting =
                Routing { _, _ ->
                    RouteAnswer.Found(Route(listOf(luzern, kunsthaus), 300.0, 4000.0), "https://valhalla.test")
                }
            val controller = DirectionsController(carRouting, backgroundScope, clock = testClock, transit = transit)

            // Reversed route: from kunsthaus -> luzern (user starts at kunsthaus / swaps from luzern)
            controller.start("osm:node/1", kunsthaus, luzern, reversed = true)
            controller.selectMode(TravelMode.Transit)
            runCurrent()
            controller.openTransitTrip(0)
            controller.startGuidance(kunsthaus, measuredAt = now)

            // Advance 5 minutes with NO new GPS fixes (underground subway tunnel):
            // stale fix > 45 s must fall back to clock, NOT report Missed departure at kunsthaus!
            now = Instant.parse("2026-12-25T20:05:00Z")
            controller.tickTransit(now)
            val d = controller.directions.value!!
            assertEquals(TransitStepKind.GetOffNextStop, d.transitProgress?.kind)
            assertFalse(d.transitProgress?.missedOrCancelled == true)
            assertEquals(luzern, d.transitDestination)

            // Manual replan from current mid-trip position zug must route forward (zug -> luzern), NOT kunsthaus -> zug
            controller.guide(zug, measuredAt = now)
            controller.replanTransit()
            runCurrent()
            assertEquals(zug to luzern, askedPlanEnds.last())
        }

    @Test
    fun cancellingEarlierWithLaterClearsLoadingEarlierAndBothButtonsRecover() =
        runTest {
            val t0 = trip("t0", 1798229000, 1798231400, "IR70")
            val tEarlier = trip("tEarly", 1798227000, 1798229400, "IR70")
            val tLater = trip("tLate", 1798233000, 1798235400, "IR75")
            val earlierGate = CompletableDeferred<TransitPlanAnswer>()
            val laterGate = CompletableDeferred<TransitPlanAnswer>()
            val transit =
                TransitRouting { _, _, _, cursor ->
                    when (cursor) {
                        "PREV" -> {
                            earlierGate.await()
                        }

                        "NEXT" -> {
                            laterGate.await()
                        }

                        else -> {
                            TransitPlanAnswer.Found(
                                TransitPlan(
                                    itineraries = listOf(t0),
                                    previousCursor = "PREV",
                                    nextCursor = "NEXT",
                                    server = "https://api.transitous.org",
                                ),
                            )
                        }
                    }
                }
            val carRouting = Routing { _, _ -> RouteAnswer.Unreachable }
            val controller = DirectionsController(carRouting, backgroundScope, transit = transit)

            controller.start("osm:node/1", zurich, luzern)
            controller.selectMode(TravelMode.Transit)
            runCurrent()

            // Start Earlier, then tap Later before Earlier answers
            controller.loadEarlierTransit()
            runCurrent()
            var found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertTrue(found.loadingEarlier)
            assertFalse(found.loadingLater)

            controller.loadLaterTransit()
            runCurrent()
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertFalse(found.loadingEarlier)
            assertTrue(found.loadingLater)

            laterGate.complete(
                TransitPlanAnswer.Found(
                    TransitPlan(listOf(tLater), previousCursor = "PREV", nextCursor = "NEXT2", server = "https://api.transitous.org"),
                ),
            )
            runCurrent()
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertFalse(found.loadingEarlier)
            assertFalse(found.loadingLater)
            assertEquals(listOf("t0", "tLate"), found.plan.itineraries.map { it.id })

            // Earlier button still works afterwards
            controller.loadEarlierTransit()
            runCurrent()
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertTrue(found.loadingEarlier)
            earlierGate.complete(
                TransitPlanAnswer.Found(
                    TransitPlan(listOf(tEarlier), previousCursor = "PREV2", nextCursor = "NEXT", server = "https://api.transitous.org"),
                ),
            )
            runCurrent()
            found = assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
            assertFalse(found.loadingEarlier)
            assertFalse(found.loadingLater)
            assertEquals(listOf("tEarly", "t0", "tLate"), found.plan.itineraries.map { it.id })
        }

    @Test
    fun setTransitTimeReasksFromNoTripsAndWhenRetryingSameChoiceAfterFailure() =
        runTest {
            val t0 = trip("t0", 1798229000, 1798231400, "IR70")
            val night = Instant.parse("2026-12-26T02:00:00Z")
            var asked = 0
            var returnTrips = false
            val transit =
                TransitRouting { _, _, time, _ ->
                    asked++
                    if (time.at == night || !returnTrips) {
                        TransitPlanAnswer.NoTrips
                    } else {
                        TransitPlanAnswer.Found(TransitPlan(listOf(t0), server = "https://api.transitous.org"))
                    }
                }
            val controller = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, backgroundScope, transit = transit)

            controller.start("osm:node/1", zurich, luzern)
            controller.selectMode(TravelMode.Transit)
            runCurrent()
            assertEquals(RouteStatus.NoRoute(NoRouteReason.NoTransitTrips), controller.directions.value?.status)
            assertEquals(1, asked)

            // Same "Depart now" choice re-asks while not TransitFound
            returnTrips = true
            controller.setTransitTime(TransitTimeChoice(TransitTimeMode.DepartAt, null))
            runCurrent()
            assertEquals(2, asked)
            assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)

            // Switch to 03:00 -> NoTransitTrips, then back to Now -> Found
            controller.setTransitTime(TransitTimeChoice(TransitTimeMode.DepartAt, night))
            runCurrent()
            assertEquals(3, asked)
            assertEquals(RouteStatus.NoRoute(NoRouteReason.NoTransitTrips), controller.directions.value?.status)

            controller.setTransitTime(TransitTimeChoice(TransitTimeMode.DepartAt, null))
            runCurrent()
            assertEquals(4, asked)
            assertIs<RouteStatus.TransitFound>(controller.directions.value?.status)
        }

    @Test
    fun replanTransitOnReversedTripWithoutPositionRoutesFromPlaceToOrigin() =
        runTest {
            val kunsthaus = GeoPoint(47.3702, 8.5486)
            val revTrip = trip("rev", 1798229000, 1798231400, "S2")
            val askedPlanEnds = mutableListOf<Pair<GeoPoint, GeoPoint>>()
            val transit =
                TransitRouting { from, to, _, _ ->
                    askedPlanEnds += from to to
                    TransitPlanAnswer.Found(TransitPlan(listOf(revTrip), server = "https://api.transitous.org"))
                }
            val controller =
                DirectionsController(
                    Routing { _, _ -> RouteAnswer.Unreachable },
                    backgroundScope,
                    transit = transit,
                )

            controller.chooseStart(RouteStart("osm:node/2", luzern, "Luzern"))
            controller.start("osm:node/1", kunsthaus, position = null, reversed = true)
            runCurrent()
            controller.selectMode(TravelMode.Transit)
            runCurrent()
            controller.openTransitTrip(0)
            controller.startGuidance(position = null)

            assertNull(controller.directions.value?.position)
            assertEquals(luzern, controller.directions.value?.transitDestination)

            controller.replanTransit()
            runCurrent()
            assertEquals(kunsthaus to luzern, askedPlanEnds.last())
        }

    @Test
    fun failedTransitReplanRecoversOnTryAgainAndEndGuidance() =
        runTest {
            val health = ServiceHealth()
            val t0 = trip("t0", 1798229000, 1798231400, "S2")
            var failPlan = false
            val transit =
                TransitRouting { _, _, _, _ ->
                    if (failPlan) {
                        TransitPlanAnswer.Unreachable
                    } else {
                        TransitPlanAnswer.Found(TransitPlan(listOf(t0), server = "https://api.transitous.org"))
                    }
                }
            val controller =
                DirectionsController(
                    Routing { _, _ -> RouteAnswer.Unreachable },
                    backgroundScope,
                    health = health,
                    clock =
                        object : Clock {
                            override fun now(): Instant = Instant.fromEpochSeconds(1798228000)
                        },
                    transit = transit,
                )
            controller.start("osm:node/1", zurich, luzern)
            controller.selectMode(TravelMode.Transit)
            runCurrent()
            controller.openTransitTrip(0)
            controller.startGuidance(luzern)

            failPlan = true
            controller.replanTransit()
            runCurrent()
            assertEquals(RouteStatus.Unreachable, controller.directions.value?.noNewRoute)
            assertTrue(ServicePart.Routing in health.missing.value)

            failPlan = false
            health.tryAgain()
            runCurrent()
            assertNull(controller.directions.value?.noNewRoute)
            assertFalse(ServicePart.Routing in health.missing.value)

            failPlan = true
            controller.replanTransit()
            runCurrent()
            assertTrue(ServicePart.Routing in health.missing.value)
            controller.endGuidance()
            assertFalse(ServicePart.Routing in health.missing.value)
        }

    @Test
    fun refreshTransitLiveSkipsWalkOnlyTripAndStartsFromCurrentLegIndexWhileGuiding() =
        runTest {
            val walkOnly =
                TransitItinerary(
                    id = "walk-only",
                    startTime = Instant.parse("2026-12-25T20:00:00Z"),
                    endTime = Instant.parse("2026-12-25T20:10:00Z"),
                    durationSeconds = 600,
                    transfers = 0,
                    legs =
                        listOf(
                            TransitLeg(
                                mode = TransitLegMode.Walk,
                                routeShortName = null,
                                routeLongName = null,
                                routeColorHex = null,
                                routeTextColorHex = null,
                                headsign = null,
                                agencyName = null,
                                from = TransitStopPoint("Luzern", luzern),
                                to = TransitStopPoint("Zürich", zurich),
                                durationSeconds = 600,
                                distanceMeters = 800.0,
                                points = listOf(luzern, zurich),
                                intermediateStops = emptyList(),
                                realTime = false,
                                cancelled = false,
                            ),
                        ),
                )
            var planCalls = 0
            val askedTripIds = mutableListOf<String>()
            val fiveLegTrip =
                TransitItinerary(
                    id = "five-legs",
                    startTime = Instant.parse("2026-12-25T20:00:00Z"),
                    endTime = Instant.parse("2026-12-25T21:30:00Z"),
                    durationSeconds = 5400,
                    transfers = 4,
                    legs =
                        listOf(
                            walkOnly.legs.first().copy(durationSeconds = 120),
                            TransitLeg(
                                mode = TransitLegMode.Bus,
                                routeShortName = "1",
                                routeLongName = null,
                                routeColorHex = null,
                                routeTextColorHex = null,
                                headsign = null,
                                agencyName = null,
                                from = TransitStopPoint("S1", luzern, time = Instant.parse("2026-12-25T20:02:00Z")),
                                to = TransitStopPoint("S2", luzern, time = Instant.parse("2026-12-25T20:12:00Z")),
                                durationSeconds = 600,
                                distanceMeters = null,
                                points = listOf(luzern, luzern),
                                intermediateStops = emptyList(),
                                realTime = true,
                                cancelled = false,
                                tripId = "leg-1",
                            ),
                            TransitLeg(
                                mode = TransitLegMode.Bus,
                                routeShortName = "2",
                                routeLongName = null,
                                routeColorHex = null,
                                routeTextColorHex = null,
                                headsign = null,
                                agencyName = null,
                                from = TransitStopPoint("S2", luzern, time = Instant.parse("2026-12-25T20:15:00Z")),
                                to = TransitStopPoint("S3", luzern, time = Instant.parse("2026-12-25T20:30:00Z")),
                                durationSeconds = 900,
                                distanceMeters = null,
                                points = listOf(luzern, luzern),
                                intermediateStops = emptyList(),
                                realTime = true,
                                cancelled = false,
                                tripId = "leg-2",
                            ),
                            TransitLeg(
                                mode = TransitLegMode.Tram,
                                routeShortName = "3",
                                routeLongName = null,
                                routeColorHex = null,
                                routeTextColorHex = null,
                                headsign = null,
                                agencyName = null,
                                from = TransitStopPoint("S3", luzern, time = Instant.parse("2026-12-25T20:35:00Z")),
                                to = TransitStopPoint("S4", zurich, time = Instant.parse("2026-12-25T20:50:00Z")),
                                durationSeconds = 900,
                                distanceMeters = null,
                                points = listOf(luzern, zurich),
                                intermediateStops = emptyList(),
                                realTime = true,
                                cancelled = false,
                                tripId = "leg-3",
                            ),
                            TransitLeg(
                                mode = TransitLegMode.RegionalRail,
                                routeShortName = "4",
                                routeLongName = null,
                                routeColorHex = null,
                                routeTextColorHex = null,
                                headsign = null,
                                agencyName = null,
                                from = TransitStopPoint("S4", zurich, time = Instant.parse("2026-12-25T20:55:00Z")),
                                to = TransitStopPoint("S5", zurich, time = Instant.parse("2026-12-25T21:10:00Z")),
                                durationSeconds = 900,
                                distanceMeters = null,
                                points = listOf(zurich, zurich),
                                intermediateStops = emptyList(),
                                realTime = true,
                                cancelled = false,
                                tripId = "leg-4",
                            ),
                            TransitLeg(
                                mode = TransitLegMode.Subway,
                                routeShortName = "5",
                                routeLongName = null,
                                routeColorHex = null,
                                routeTextColorHex = null,
                                headsign = null,
                                agencyName = null,
                                from = TransitStopPoint("S5", zurich, time = Instant.parse("2026-12-25T21:15:00Z")),
                                to = TransitStopPoint("S6", zurich, time = Instant.parse("2026-12-25T21:30:00Z")),
                                durationSeconds = 900,
                                distanceMeters = null,
                                points = listOf(zurich, zurich),
                                intermediateStops = emptyList(),
                                realTime = true,
                                cancelled = false,
                                tripId = "leg-5",
                            ),
                        ),
                )
            var useFiveLeg = false
            val transit =
                object : TransitRouting {
                    override suspend fun plan(
                        from: GeoPoint,
                        to: GeoPoint,
                        time: TransitTimeChoice,
                        pageCursor: String?,
                    ): TransitPlanAnswer {
                        planCalls++
                        val item = if (useFiveLeg) fiveLegTrip else walkOnly
                        return TransitPlanAnswer.Found(TransitPlan(listOf(item), server = "https://api.transitous.org"))
                    }

                    override suspend fun trip(
                        tripId: String,
                        preferredServer: String?,
                    ): TransitTripRunAnswer {
                        askedTripIds += tripId
                        return TransitTripRunAnswer.NotFound
                    }
                }
            var now = Instant.parse("2026-12-25T20:00:00Z")
            val controller =
                DirectionsController(
                    Routing { _, _ -> RouteAnswer.Unreachable },
                    backgroundScope,
                    clock =
                        object : kotlin.time.Clock {
                            override fun now(): Instant = now
                        },
                    transit = transit,
                )

            controller.start("osm:node/1", zurich, luzern)
            controller.selectMode(TravelMode.Transit)
            runCurrent()
            assertEquals(1, planCalls)

            // Walk-only trip open: refreshTransitLive must not call /plan or /trip
            controller.openTransitTrip(0)
            controller.refreshTransitLive()
            runCurrent()
            assertEquals(1, planCalls)
            assertEquals(emptyList(), askedTripIds)

            // Five-leg trip while guiding on legIndex = 2 (leg-2) skips finished leg-1 and reaches leg-5
            useFiveLeg = true
            controller.start("osm:node/1", zurich, luzern)
            controller.selectMode(TravelMode.Transit)
            runCurrent()
            controller.openTransitTrip(0)
            controller.startGuidance(luzern)
            now = Instant.parse("2026-12-25T20:16:00Z")
            controller.tickTransit(now)
            assertEquals(
                2,
                controller.directions.value
                    ?.transitProgress
                    ?.legIndex,
            )

            controller.refreshTransitLive()
            runCurrent()
            assertEquals(listOf("leg-2", "leg-3", "leg-4", "leg-5"), askedTripIds)

            // Ending guidance back to the open trip page preserves the last answer age; closing clears it.
            assertTrue(controller.transitAnswerAgeMs() != null)
            controller.endGuidance()
            assertTrue(controller.transitAnswerAgeMs() != null)
            controller.close()
            assertNull(controller.transitAnswerAgeMs())
        }

    @Test
    fun pollLiveTransitAndPollTransitTicksStopWhenOffScreenAndResumeOnReturn() =
        runTest {
            val active = MutableStateFlow(true)
            val started = MutableStateFlow(true)
            var lastAnswerAt = 0L
            var refreshes = 0
            val ticks = mutableListOf<Long>()

            backgroundScope.launch {
                pollLiveTransit(
                    active = active,
                    started = started,
                    intervalMs = 60_000L,
                    lastAnswerAgeMs = { currentTime - lastAnswerAt },
                    refresh = {
                        refreshes++
                        lastAnswerAt = currentTime
                    },
                )
            }
            backgroundScope.launch {
                pollTransitTicks(
                    started = started,
                    intervalMs = 15_000L,
                    now = { Instant.fromEpochMilliseconds(currentTime) },
                    onTick = { ticks += currentTime },
                )
            }
            runCurrent()

            // Stop at t = 10 s for 20 s: no ticks or refreshes while stopped
            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals(0, refreshes)
            assertEquals(emptyList(), ticks)

            started.value = false
            runCurrent()
            advanceTimeBy(20_000L) // t = 30 s while stopped -> still 0
            runCurrent()
            assertEquals(0, refreshes)
            assertEquals(emptyList(), ticks)

            // Return at t = 30 s (< 60 s since last answer): ticks at once, refresh waits remaining 30 s
            started.value = true
            runCurrent()
            assertEquals(listOf(30_000L), ticks)
            assertEquals(0, refreshes)

            advanceTimeBy(30_000L) // t = 60 s -> first refresh fires
            runCurrent()
            assertEquals(1, refreshes)
            assertEquals(listOf(30_000L, 45_000L, 60_000L), ticks)

            // Stop at t = 65 s for 90 s (total age > 60 s): zero calls while stopped, BOTH tick and refresh at once on return
            advanceTimeBy(5_000L)
            runCurrent()
            started.value = false
            runCurrent()
            advanceTimeBy(90_000L) // t = 155 s
            runCurrent()
            assertEquals(1, refreshes)
            assertEquals(listOf(30_000L, 45_000L, 60_000L), ticks)

            started.value = true
            runCurrent()
            assertEquals(2, refreshes)
            assertEquals(listOf(30_000L, 45_000L, 60_000L, 155_000L), ticks)
        }

    @Test
    fun refreshTransitLiveWithoutTripIdsQueriesFromActiveLegBoardingStop() =
        runTest {
            val leg1Dep = Instant.parse("2026-12-25T20:00:00Z")
            val leg1Arr = Instant.parse("2026-12-25T20:20:00Z")
            val leg2Dep = Instant.parse("2026-12-25T20:30:00Z")
            val leg2Arr = Instant.parse("2026-12-25T20:45:00Z")
            val leg2DelayedDep = Instant.parse("2026-12-25T20:34:00Z")
            val leg2DelayedArr = Instant.parse("2026-12-25T20:49:00Z")
            val stop2 = GeoPoint(47.1720, 8.5160)
            val leg1 =
                TransitLeg(
                    mode = TransitLegMode.RegionalRail,
                    routeShortName = "IR70",
                    routeLongName = null,
                    routeColorHex = null,
                    routeTextColorHex = null,
                    headsign = "Zürich",
                    agencyName = "SBB",
                    from = TransitStopPoint("Luzern", luzern, time = leg1Dep, scheduledTime = leg1Dep),
                    to =
                        TransitStopPoint(
                            "Zug",
                            stop2,
                            time = leg1Arr,
                            scheduledTime = leg1Arr,
                            arrivalTime = leg1Arr,
                            scheduledArrivalTime = leg1Arr,
                        ),
                    durationSeconds = 1200,
                    distanceMeters = null,
                    points = listOf(luzern, stop2),
                    intermediateStops = emptyList(),
                    realTime = false,
                    cancelled = false,
                    tripId = null,
                )
            val leg2 =
                TransitLeg(
                    mode = TransitLegMode.Bus,
                    routeShortName = "6",
                    routeLongName = null,
                    routeColorHex = null,
                    routeTextColorHex = null,
                    headsign = "Kunsthaus",
                    agencyName = "ZVB",
                    from = TransitStopPoint("Zug", stop2, time = leg2Dep, scheduledTime = leg2Dep),
                    to =
                        TransitStopPoint(
                            "Zürich HB",
                            zurich,
                            time = leg2Arr,
                            scheduledTime = leg2Arr,
                            arrivalTime = leg2Arr,
                            scheduledArrivalTime = leg2Arr,
                        ),
                    durationSeconds = 900,
                    distanceMeters = null,
                    points = listOf(stop2, zurich),
                    intermediateStops = emptyList(),
                    realTime = false,
                    cancelled = false,
                    tripId = null,
                )
            val fullTrip =
                TransitItinerary(
                    id = "no-ids-trip",
                    startTime = leg1Dep,
                    endTime = leg2Arr,
                    durationSeconds = 2700,
                    transfers = 1,
                    legs = listOf(leg1, leg2),
                )
            val liveRequests = mutableListOf<Triple<GeoPoint, GeoPoint, TransitTimeChoice>>()
            var planCount = 0
            val transit =
                object : TransitRouting {
                    override suspend fun plan(
                        from: GeoPoint,
                        to: GeoPoint,
                        time: TransitTimeChoice,
                        pageCursor: String?,
                    ): TransitPlanAnswer {
                        planCount++
                        return if (planCount == 1) {
                            TransitPlanAnswer.Found(TransitPlan(listOf(fullTrip), server = "https://api.transitous.org"))
                        } else {
                            liveRequests += Triple(from, to, time)
                            val updatedLeg2 =
                                leg2.copy(
                                    from = leg2.from.copy(time = leg2DelayedDep),
                                    to = leg2.to.copy(time = leg2DelayedArr, arrivalTime = leg2DelayedArr),
                                    realTime = true,
                                )
                            TransitPlanAnswer.Found(
                                TransitPlan(
                                    listOf(
                                        TransitItinerary(
                                            id = "leg2-only",
                                            startTime = leg2DelayedDep,
                                            endTime = leg2DelayedArr,
                                            durationSeconds = 900,
                                            transfers = 0,
                                            legs = listOf(updatedLeg2),
                                        ),
                                    ),
                                    server = "https://api.transitous.org",
                                ),
                            )
                        }
                    }
                }
            var now = Instant.parse("2026-12-25T20:00:00Z")
            val controller =
                DirectionsController(
                    Routing { _, _ -> RouteAnswer.Unreachable },
                    backgroundScope,
                    clock =
                        object : kotlin.time.Clock {
                            override fun now(): Instant = now
                        },
                    transit = transit,
                )

            controller.start("osm:node/1", zurich, luzern)
            controller.selectMode(TravelMode.Transit)
            runCurrent()
            controller.openTransitTrip(0)
            controller.startGuidance(luzern)

            // Advance into leg 2 (index 1); leg 1 is finished.
            now = Instant.parse("2026-12-25T20:25:00Z")
            controller.tickTransit(now)
            assertEquals(
                1,
                controller.directions.value
                    ?.transitProgress
                    ?.legIndex,
            )

            controller.refreshTransitLive()
            runCurrent()

            assertEquals(1, liveRequests.size)
            assertEquals(stop2, liveRequests.single().first)
            assertEquals(zurich, liveRequests.single().second)
            assertEquals(leg2Dep, liveRequests.single().third.at)

            val refreshed = (controller.directions.value?.status as RouteStatus.TransitFound).selectedTrip!!
            assertEquals(2, refreshed.legs.size)
            assertEquals(leg1, refreshed.legs[0])
            assertEquals(leg2DelayedArr, refreshed.legs[1].to.expectedArrivalTime)
            assertEquals(4, refreshed.legs[1].to.computedDelayMinutes)
        }

    @Test
    fun transitGuidanceHidesPlannedRoadStopsAndIgnoresStopEdits() =
        runTest {
            val stop1 = RouteStop("osm:node/10", GeoPoint(47.2, 8.4), "Road Stop")
            val stop2 = RouteStop("osm:node/11", GeoPoint(47.25, 8.45), "Extra Stop")
            val t0 = trip("t0", 1798229000, 1798231400, "IR70")
            var roadRoutes = 0
            val routing =
                Routing { _, _ ->
                    roadRoutes++
                    RouteAnswer.Unreachable
                }
            val transit =
                object : TransitRouting {
                    override suspend fun plan(
                        from: GeoPoint,
                        to: GeoPoint,
                        timeChoice: TransitTimeChoice,
                        pageCursor: String?,
                    ) = TransitPlanAnswer.Found(TransitPlan(listOf(t0), server = "https://api.transitous.org"))
                }
            val controller =
                DirectionsController(
                    routing,
                    backgroundScope,
                    clock =
                        object : kotlin.time.Clock {
                            override fun now(): Instant = Instant.fromEpochSeconds(1798229100)
                        },
                    transit = transit,
                )

            controller.start("osm:node/1", zurich, luzern, stops = listOf(stop1))
            runCurrent()
            assertEquals(1, roadRoutes)
            controller.selectMode(TravelMode.Transit)
            runCurrent()
            controller.openTransitTrip(0)
            controller.startGuidance(luzern)

            val guided = controller.directions.value!!
            assertTrue(guided.guiding)
            assertFalse(guided.canAddGuidedStop)
            assertTrue(guided.stopsAhead.isEmpty())

            controller.addNextStop(stop2)
            controller.skipNextStop()
            controller.removeGuidedStop(0)
            runCurrent()

            assertEquals(1, roadRoutes)
            assertEquals(listOf(stop1), controller.directions.value?.stops)
            assertTrue(
                controller.directions.value
                    ?.stopsAhead
                    .orEmpty()
                    .isEmpty(),
            )
        }
}
