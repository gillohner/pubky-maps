package to.pubky.maps.routing

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.transitCredits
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
