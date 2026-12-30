package to.pubky.maps.routing

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GuidanceCuesTest {
    // FOSSGIS' route by car from Zürich HB to the Kunsthaus: Depart, Right, SlightRight, KeepLeft, Left,
    // Right, SlightRight, SlightRight, Arrive.
    private val route = parseValhallaRoute(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"))
    private val kunsthaus = route.points.last()

    private fun guiding(
        next: Int?,
        toNext: Double,
        mode: TravelMode = TravelMode.Car,
        on: Route = route,
        offRoute: Boolean = false,
        arrived: Boolean = false,
    ) = Directions(
        placeUri = "osm:relation/3768127",
        place = kunsthaus,
        mode = mode,
        position = route.points.first(),
        status = RouteStatus.Found(on, "https://valhalla1.openstreetmap.de"),
        guiding = true,
        progress =
            RouteProgress(
                segment = 0,
                along = 0.0,
                offBy = if (offRoute) 80.0 else 3.0,
                offRoute = offRoute,
                arrived = arrived,
                nextStep = next,
                toNextStep = toNext,
                metersLeft = toNext,
                secondsLeft = 60.0,
                ahead = 0.0,
            ),
    )

    @Test
    fun aDriveVibratesOnceAtEachTurnItselfAndOnceOnArrival() {
        val cues = GuidanceCues()
        val felt =
            listOf(
                // 35 m to the first turn: past the voice's distance, not yet the turn's own 30 m.
                guiding(1, 35.0),
                guiding(1, 20.0),
                guiding(1, 10.0),
                guiding(2, 25.0),
                guiding(3, 10.0),
                // The bridge: nothing while the voice warns at 400 m and says it at 110 m.
                guiding(4, 400.0),
                guiding(4, 110.0),
                guiding(4, 25.0),
                guiding(5, 100.0),
                guiding(5, 28.0),
                // The end: its step is no turn; arriving is felt once.
                guiding(8, 20.0),
                guiding(8, 10.0, arrived = true),
                guiding(8, 5.0, arrived = true),
            ).map(cues::next)
        val turn = GuidanceCue.Turn
        assertEquals(
            listOf(null, turn, null, turn, turn, null, null, turn, null, turn, null, GuidanceCue.Arrival, null),
            felt,
        )
    }

    @Test
    fun theTurnsDistanceIsAboutTwoSecondsAtThePaceOfTheStretchAndAFewMetresAtLeast() {
        val motorway = RouteStep("Continue.", Turn.Straight, 3_300.0, kunsthaus, seconds = 100.0)
        assertEquals(66.0, turnCueDistance(TravelMode.Car, motorway), 0.001)
        assertEquals(30.0, turnCueDistance(TravelMode.Car, null))
        assertEquals(15.0, turnCueDistance(TravelMode.Bike, null))
        assertEquals(10.0, turnCueDistance(TravelMode.Walk, null))
        // On a motorway an exit 60 m ahead is felt, which 30 m in town would miss between two fixes.
        val fast =
            Route(
                points = listOf(route.points.first(), kunsthaus),
                seconds = 200.0,
                meters = 3_400.0,
                steps =
                    listOf(
                        RouteStep("Drive north.", Turn.Depart, 3_300.0, route.points.first(), seconds = 100.0),
                        RouteStep("Take the exit.", Turn.KeepRight, 100.0, kunsthaus, 1, seconds = 10.0),
                        RouteStep("Arrive.", Turn.Arrive, 0.0, kunsthaus, 1),
                    ),
            )
        assertEquals(GuidanceCue.Turn, GuidanceCues().next(guiding(1, 60.0, on = fast)))
    }

    @Test
    fun offTheRouteAndAPassedTurnAreNotFelt() {
        val cues = GuidanceCues()
        assertNull(cues.next(guiding(4, 20.0, offRoute = true)))
        // The bridge passed off the route: Seilergraben comes next, the bridge is not felt late.
        assertNull(cues.next(guiding(5, 150.0)))
        assertEquals(GuidanceCue.Turn, cues.next(guiding(5, 20.0)))
    }

    @Test
    fun aNewRouteStartsOverAndEndingGuidanceForgets() {
        val cues = GuidanceCues()
        assertEquals(GuidanceCue.Turn, cues.next(guiding(4, 20.0)))
        val again = route.copy(meters = route.meters + 1)
        assertEquals(GuidanceCue.Turn, cues.next(guiding(4, 20.0, on = again)))
        assertNull(cues.next(guiding(4, 15.0, on = again)))
        assertNull(cues.next(guiding(4, 15.0, on = again).copy(guiding = false)))
        assertEquals(GuidanceCue.Turn, cues.next(guiding(4, 15.0, on = again)))
    }

    @Test
    fun aStopOfTheRouteIsFeltAsAnArrivalAndAStraightStepIsNoTurn() {
        val start = GeoPoint(47.3779, 8.5403)
        val stop = GeoPoint(47.3748, 8.5435)
        val twoLegs =
            Route(
                points = listOf(start, stop, kunsthaus),
                seconds = 500.0,
                meters = 2_200.0,
                steps =
                    listOf(
                        RouteStep("Drive south.", Turn.Depart, 400.0, start, 0, seconds = 90.0),
                        RouteStep("Continue on Bahnhofstrasse.", Turn.Straight, 400.0, start, 0, seconds = 90.0),
                        RouteStep("Your destination is on the left.", Turn.Arrive, 0.0, stop, 1),
                        RouteStep("Head east.", Turn.Depart, 1_400.0, stop, 1, seconds = 320.0),
                        RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, kunsthaus, 2),
                    ),
                legs =
                    listOf(
                        RouteLeg(seconds = 180.0, meters = 800.0, stepRange = 0 until 3, endPointIndex = 1),
                        RouteLeg(seconds = 320.0, meters = 1_400.0, stepRange = 3 until 5, endPointIndex = 2),
                    ),
            )
        val central = RouteStop("osm:node/21", stop, "Central")

        fun legGuiding(
            next: Int,
            toNext: Double,
            arrived: Boolean = false,
        ) = guiding(next, toNext, on = twoLegs, arrived = arrived).copy(stops = listOf(central))

        val cues = GuidanceCues()
        assertNull(cues.next(legGuiding(1, 10.0)))
        assertEquals(GuidanceCue.Arrival, cues.next(legGuiding(2, 20.0)))
        assertNull(cues.next(legGuiding(2, 5.0)))
        assertNull(cues.next(legGuiding(4, 20.0)))
        assertEquals(GuidanceCue.Arrival, cues.next(legGuiding(4, 5.0, arrived = true)))
    }

    @Test
    fun theCuesAreGivenToTheVibratorWithoutAVoiceAndWorkedOutWithoutAVibrator() =
        runTest {
            val felt = mutableListOf<GuidanceCue>()
            val vibrator =
                object : GuidanceVibrator {
                    override fun vibrate(cue: GuidanceCue) {
                        felt += cue
                    }
                }
            val cues = GuidanceCues()
            vibrateGuidance(flowOf(guiding(1, 20.0), guiding(2, 20.0), null), cues) { vibrator }
            assertEquals(listOf(GuidanceCue.Turn, GuidanceCue.Turn), felt)
            // No vibrator: the turn is still counted, so it is not felt late when one comes.
            vibrateGuidance(flowOf(guiding(4, 20.0)), cues) { null }
            vibrateGuidance(flowOf(guiding(4, 15.0), guiding(5, 20.0)), cues) { vibrator }
            assertEquals(listOf(GuidanceCue.Turn, GuidanceCue.Turn, GuidanceCue.Turn), felt)
        }

    @Test
    fun estimatedTurnAndStopArrivalRepeatOnceWhenRealPositionIsBehindOrArrives() {
        val start = GeoPoint(47.3779, 8.5403)
        val stop = GeoPoint(47.3748, 8.5435)
        val twoLegs =
            Route(
                points = listOf(start, stop, kunsthaus),
                seconds = 500.0,
                meters = 2_200.0,
                steps =
                    listOf(
                        RouteStep("Drive south.", Turn.Depart, 400.0, start, 0, seconds = 90.0),
                        RouteStep("Turn right.", Turn.Right, 400.0, start, 0, seconds = 90.0),
                        RouteStep("Your destination is on the left.", Turn.Arrive, 0.0, stop, 1),
                        RouteStep("Head east.", Turn.Depart, 1_400.0, stop, 1, seconds = 320.0),
                        RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, kunsthaus, 2),
                    ),
                legs =
                    listOf(
                        RouteLeg(seconds = 180.0, meters = 800.0, stepRange = 0 until 3, endPointIndex = 1),
                        RouteLeg(seconds = 320.0, meters = 1_400.0, stepRange = 3 until 5, endPointIndex = 2),
                    ),
            )
        val central = RouteStop("osm:node/21", stop, "Central")
        val cues = GuidanceCues()

        // Estimated position triggers Turn 1 early, then real fix arrives behind it (100 m away).
        assertEquals(GuidanceCue.Turn, cues.next(guiding(1, 20.0, on = twoLegs).copy(positionEstimated = true)))
        assertNull(cues.next(guiding(1, 100.0, on = twoLegs).copy(positionEstimated = false)))
        assertEquals(GuidanceCue.Turn, cues.next(guiding(1, 20.0, on = twoLegs).copy(positionEstimated = false)))
        assertNull(cues.next(guiding(1, 10.0, on = twoLegs).copy(positionEstimated = false)))

        // Estimated position reaches intermediate stop 2: no Arrival cue while estimated; vibrates once on real fix.
        assertNull(cues.next(guiding(2, 20.0, on = twoLegs).copy(stops = listOf(central), positionEstimated = true)))
        assertEquals(
            GuidanceCue.Arrival,
            cues.next(guiding(2, 20.0, on = twoLegs).copy(stops = listOf(central), positionEstimated = false)),
        )
        assertNull(cues.next(guiding(2, 10.0, on = twoLegs).copy(stops = listOf(central), positionEstimated = false)))
    }
}
