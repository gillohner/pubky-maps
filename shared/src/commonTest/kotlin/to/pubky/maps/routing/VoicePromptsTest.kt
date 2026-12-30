package to.pubky.maps.routing

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VoicePromptsTest {
    // FOSSGIS' route by car from Zürich HB to the Kunsthaus, with Valhalla's verbal instructions.
    private val route = parseValhallaRoute(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"))
    private val kunsthaus = route.points.last()

    private fun guiding(
        next: Int?,
        toNext: Double,
        mode: TravelMode = TravelMode.Car,
        on: Route = route,
        offRoute: Boolean = false,
        arrived: Boolean = false,
        offBy: Double = if (offRoute) 80.0 else 3.0,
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
                offBy = offBy,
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
    fun aDriveSaysEachTurnOnceWarnedAheadAndAgainJustBefore() {
        val prompts = VoicePrompts()
        val said =
            listOf(
                // The first turn is 35 m away: it is said instead of "Drive north.".
                guiding(1, 35.0),
                guiding(1, 20.0),
                guiding(2, 25.0),
                guiding(3, 10.0),
                // 400 m of Bahnhofquai to the bridge: warned at once, said again 110 m before.
                guiding(4, 400.0),
                guiding(4, 300.0),
                guiding(4, 110.0),
                guiding(4, 40.0),
                guiding(5, 320.0),
                guiding(5, 100.0),
                guiding(8, 100.0),
                guiding(8, 20.0, arrived = true),
            ).map(prompts::next)
        assertEquals(
            listOf(
                "Turn right onto Museumstrasse. Then Bear right onto Bahnhofquai.",
                null,
                "Bear right onto Bahnhofquai. Then Keep left to stay on Bahnhofquai.",
                "Keep left to stay on Bahnhofquai.",
                "In 400 meters, turn left onto Rudolf-Brun-Brücke.",
                null,
                "Turn left onto Rudolf-Brun-Brücke.",
                null,
                "In 300 meters, turn right onto Seilergraben.",
                "Turn right onto Seilergraben.",
                "Your destination is on the right.",
                // Already said on the way in.
                null,
            ),
            said,
        )
    }

    @Test
    fun aFirstTurnFarAheadComesAfterTheWayToStart() {
        val prompts = VoicePrompts()
        assertEquals("Drive north. Then, in 40 meters, Turn right onto Museumstrasse.", prompts.next(guiding(1, 300.0)))
        assertEquals("In 300 meters, turn right onto Museumstrasse.", prompts.next(guiding(1, 290.0)))
    }

    @Test
    fun aLongStretchAfterATurnIsSaidAndItsWarningComesLater() {
        val prompts = VoicePrompts()
        // On foot the warning for Seilergraben comes 140 m before it (30 s at the stretch's pace).
        prompts.next(guiding(4, 20.0, TravelMode.Walk))
        assertEquals("Continue for 300 meters.", prompts.next(guiding(5, 320.0, TravelMode.Walk)))
        assertNull(prompts.next(guiding(5, 200.0, TravelMode.Walk)))
        assertEquals("In 150 meters, turn right onto Seilergraben.", prompts.next(guiding(5, 130.0, TravelMode.Walk)))
        assertEquals("Turn right onto Seilergraben.", prompts.next(guiding(5, 30.0, TravelMode.Walk)))
    }

    @Test
    fun noWarningJustBeforeATurnsOwnSentence() {
        val prompts = VoicePrompts()
        prompts.next(guiding(3, 5.0))
        // 150 m to the bridge: inside the warning distance but too close to its own sentence at 120 m.
        assertNull(prompts.next(guiding(4, 150.0)))
        assertEquals("Turn left onto Rudolf-Brun-Brücke.", prompts.next(guiding(4, 115.0)))
    }

    @Test
    fun offTheRouteIsSaidOnceEachTimeTheUserLeavesIt() {
        val prompts = VoicePrompts()
        prompts.next(guiding(4, 400.0))
        assertEquals("You're off the route.", prompts.next(guiding(4, 400.0, offRoute = true)))
        assertNull(prompts.next(guiding(4, 400.0, offRoute = true)))
        // Back on it: the bridge's warning was said, nothing again.
        assertNull(prompts.next(guiding(4, 380.0)))
        assertEquals("You're off the route.", prompts.next(guiding(4, 380.0, offRoute = true)))
        // Wobbling just inside the line's limit is not back on it.
        assertNull(prompts.next(guiding(4, 370.0, offBy = 45.0)))
        assertNull(prompts.next(guiding(4, 370.0, offRoute = true)))
    }

    @Test
    fun arrivingSaysTheDestinationOnceWhenItWasNotSaidBefore() {
        val prompts = VoicePrompts()
        assertEquals("Your destination is on the right.", prompts.next(guiding(8, 20.0, TravelMode.Walk, arrived = true)))
        assertNull(prompts.next(guiding(8, 10.0, TravelMode.Walk, arrived = true)))
    }

    @Test
    fun aNewRouteStartsOverAndEndingForgetsTheRoute() {
        val prompts = VoicePrompts()
        val first = "Turn right onto Museumstrasse. Then Bear right onto Bahnhofquai."
        assertEquals(first, prompts.next(guiding(1, 35.0)))
        // Found again from where the user is: another route, even with the same steps.
        assertEquals(first, prompts.next(guiding(1, 35.0, on = route.copy())))
        assertNull(prompts.next(guiding(1, 35.0, on = route.copy()).copy(guiding = false)))
    }

    @Test
    fun nothingIsSaidWithoutAFoundRouteOrAPlaceOnIt() {
        val prompts = VoicePrompts()
        assertNull(prompts.next(guiding(1, 35.0).copy(status = RouteStatus.Finding)))
        assertNull(prompts.next(guiding(1, 35.0).copy(progress = null)))
        // Not used up by those.
        assertEquals("Turn right onto Museumstrasse. Then Bear right onto Bahnhofquai.", prompts.next(guiding(1, 35.0)))
    }

    @Test
    fun aStepWithoutSpokenSentencesIsSaidWithItsWrittenOne() {
        val a = GeoPoint(47.0, 8.0)
        val plain =
            Route(
                listOf(a, GeoPoint(47.01, 8.0)),
                seconds = 600.0,
                meters = 1100.0,
                steps =
                    listOf(
                        RouteStep("Walk north.", Turn.Depart, 800.0, a, 0, seconds = 600.0),
                        RouteStep("Turn left.", Turn.Left, 300.0, a, 1),
                        RouteStep("Your destination is on the left.", Turn.Arrive, 0.0, a, 1),
                    ),
            )
        val prompts = VoicePrompts()
        assertEquals("Walk north.", prompts.next(guiding(1, 800.0, TravelMode.Walk, on = plain)))
        assertEquals("In 100 meters, turn left.", prompts.next(guiding(1, 90.0, TravelMode.Walk, on = plain)))
        assertEquals("Turn left.", prompts.next(guiding(1, 20.0, TravelMode.Walk, on = plain)))
        assertEquals("Your destination is on the left.", prompts.next(guiding(2, 10.0, TravelMode.Walk, on = plain, arrived = true)))
    }

    @Test
    fun fastRoadsAreWarnedEarlier() {
        val a = GeoPoint(47.0, 8.0)
        // A motorway at 120 km/h: 30 s and 7 s ahead.
        val motorway = RouteStep("Continue on A1.", Turn.Straight, 10_000.0, a, seconds = 300.0)
        val (warn, say) = promptDistances(TravelMode.Car, motorway)
        assertEquals(1_000.0, warn, 0.5)
        assertEquals(233.3, say, 0.5)
        assertEquals(2_000.0, promptDistances(TravelMode.Car, motorway.copy(seconds = 100.0)).first)
        assertEquals(500.0 to 120.0, promptDistances(TravelMode.Car, null))
        assertEquals(250.0 to 50.0, promptDistances(TravelMode.Bike, null))
        assertEquals(100.0 to 25.0, promptDistances(TravelMode.Walk, motorway.copy(seconds = 0.0)))
    }

    @Test
    fun distancesAreSaidInWords() {
        assertEquals("50 meters", spokenDistance(20.0))
        assertEquals("450 meters", spokenDistance(430.0))
        assertEquals("1 kilometer", spokenDistance(980.0))
        assertEquals("1.2 kilometers", spokenDistance(1_240.0))
        assertEquals("2 kilometers", spokenDistance(2_010.0))
        assertEquals("12 kilometers", spokenDistance(12_400.0))
        assertEquals("450 feet", spokenDistance(137.0, DistanceUnit.MilesFeet))
        assertEquals("0.3 miles", spokenDistance(480.0, DistanceUnit.MilesFeet))
        assertEquals("150 yards", spokenDistance(140.0, DistanceUnit.MilesYards))
    }

    @Test
    fun voicePromptsSpeakWarningsInActiveDistanceUnit() {
        val prompts = VoicePrompts()
        assertEquals(
            "Drive north. Then, in 40 meters, Turn right onto Museumstrasse.",
            prompts.next(guiding(1, 300.0), DistanceUnit.MilesFeet),
        )
        assertEquals("In 0.2 miles, turn right onto Museumstrasse.", prompts.next(guiding(1, 290.0), DistanceUnit.MilesFeet))
        val yardPrompts = VoicePrompts()
        yardPrompts.next(guiding(1, 200.0).copy(mode = TravelMode.Bike), DistanceUnit.MilesYards)
        assertEquals(
            "In 150 yards, turn right onto Museumstrasse.",
            yardPrompts.next(guiding(1, 140.0).copy(mode = TravelMode.Bike), DistanceUnit.MilesYards),
        )
    }

    private class FakeSpeaker : Speaker {
        val said = mutableListOf<String>()

        override fun say(text: String) {
            said += text
        }

        override fun stop() = Unit
    }

    @Test
    fun theStartWaitsForTheSpeechEngine() =
        runTest {
            val speaker = FakeSpeaker()
            var ready: Speaker? = null
            val states =
                flowOf(guiding(1, 300.0), guiding(1, 298.0), guiding(1, 296.0)).onEach {
                    if (it.progress!!.toNextStep <
                        299
                    ) {
                        ready = speaker
                    }
                }
            speakGuidance(states, VoicePrompts(), { ready }, { true })
            assertEquals(
                listOf("Drive north. Then, in 40 meters, Turn right onto Museumstrasse.", "In 300 meters, turn right onto Museumstrasse."),
                speaker.said,
            )
        }

    @Test
    fun switchedOffNothingIsSaidAndOnAgainItGoesOnFromWhereTheUserIs() =
        runTest {
            val speaker = FakeSpeaker()
            var voice = false
            val states =
                flowOf(guiding(1, 600.0), guiding(1, 450.0), guiding(1, 440.0), guiding(1, 110.0))
                    .onEach { if (it.progress!!.toNextStep < 445) voice = true }
            speakGuidance(states, VoicePrompts(), { speaker }, { voice })
            // The start and the warning went by while it was off.
            assertEquals(listOf("Turn right onto Museumstrasse. Then Bear right onto Bahnhofquai."), speaker.said)
        }

    @Test
    fun endingForgetsWhatWasSaidAndARecreatedScreenDoesNotSayItAgain() =
        runTest {
            val speaker = FakeSpeaker()
            val prompts = VoicePrompts()
            val start = "Drive north. Then, in 40 meters, Turn right onto Museumstrasse."
            speakGuidance(flowOf(guiding(1, 600.0)), prompts, { speaker }, { true })
            // The screen recreated: the same prompts carry on.
            speakGuidance(flowOf(guiding(1, 590.0)), prompts, { speaker }, { true })
            assertEquals(listOf(start), speaker.said)
            // Ended and started again on the same route: from its start.
            speakGuidance(flowOf(guiding(1, 590.0).copy(guiding = false), guiding(1, 590.0)), prompts, { speaker }, { true })
            speakGuidance(flowOf(null, guiding(1, 590.0)), prompts, { speaker }, { true })
            assertEquals(listOf(start, start, start), speaker.said)
        }

    @Test
    fun aTwoLegRouteNamesTheIntermediateStopAndKeepsDestinationForTheLastLeg() {
        val start = GeoPoint(47.3779, 8.5403)
        val stop = GeoPoint(47.3748, 8.5435)
        val midLeg1 = GeoPoint(47.3725, 8.5460)
        val twoLegRoute =
            Route(
                points = listOf(start, stop, midLeg1, kunsthaus),
                seconds = 500.0,
                meters = 2_200.0,
                steps =
                    listOf(
                        RouteStep("Drive south.", Turn.Depart, 800.0, start, 0, seconds = 180.0),
                        RouteStep(
                            "Your destination is on the left.",
                            Turn.Arrive,
                            0.0,
                            stop,
                            1,
                            spoken =
                                SpokenStep(
                                    alert = "Your destination will be on the left.",
                                    before = "Your destination is on the left.",
                                    after = null,
                                ),
                        ),
                        RouteStep(
                            "Head east onto Münstergasse.",
                            Turn.Depart,
                            600.0,
                            stop,
                            1,
                            seconds = 180.0,
                            spoken = SpokenStep(null, "Head east onto Münstergasse.", "Continue for 600 meters."),
                        ),
                        RouteStep(
                            "Turn right onto Seilergraben.",
                            Turn.Right,
                            400.0,
                            midLeg1,
                            2,
                            seconds = 140.0,
                            spoken = SpokenStep("Turn right onto Seilergraben.", "Turn right onto Seilergraben.", null),
                        ),
                        RouteStep(
                            "Your destination is on the right.",
                            Turn.Arrive,
                            0.0,
                            kunsthaus,
                            3,
                            spoken =
                                SpokenStep(
                                    alert = "Your destination will be on the right.",
                                    before = "Your destination is on the right.",
                                    after = null,
                                ),
                        ),
                    ),
                legs =
                    listOf(
                        RouteLeg(seconds = 180.0, meters = 800.0, stepRange = 0 until 2, endPointIndex = 1),
                        RouteLeg(seconds = 320.0, meters = 1_400.0, stepRange = 2 until 5, endPointIndex = 3),
                    ),
            )
        val central = RouteStop("osm:node/21", stop, "Central")

        fun legGuiding(
            next: Int?,
            toNext: Double,
            arrived: Boolean = false,
        ) = guiding(next, toNext, on = twoLegRoute, arrived = arrived).copy(stops = listOf(central))

        val prompts = VoicePrompts()
        assertEquals("Drive south.", prompts.next(legGuiding(1, 700.0)))
        assertEquals("In 400 meters, arrive at Central.", prompts.next(legGuiding(1, 400.0)))
        assertEquals("You have arrived at Central.", prompts.next(legGuiding(1, 20.0)))
        assertEquals("Continue for 600 meters.", prompts.next(legGuiding(3, 600.0)))
        assertEquals("In 400 meters, turn right onto Seilergraben.", prompts.next(legGuiding(3, 400.0)))
        assertEquals("Turn right onto Seilergraben.", prompts.next(legGuiding(3, 80.0)))
        assertEquals("Your destination is on the right.", prompts.next(legGuiding(4, 20.0, arrived = true)))
    }

    @Test
    fun anIntermediateStopSaysArriveBeforeArrivedMetersAndYouHaveArrivedOnlyWithinThemOncePerStop() {
        val start = GeoPoint(47.3779, 8.5403)
        val stop = GeoPoint(47.3748, 8.5435)
        val twoLegRoute =
            Route(
                points = listOf(start, stop, kunsthaus),
                seconds = 500.0,
                meters = 2_200.0,
                steps =
                    listOf(
                        RouteStep("Drive south.", Turn.Depart, 800.0, start, 0, seconds = 180.0),
                        RouteStep("Your destination is on the left.", Turn.Arrive, 0.0, stop, 1),
                        RouteStep("Head east.", Turn.Depart, 1_400.0, stop, 1, seconds = 320.0),
                        RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, kunsthaus, 2),
                    ),
                legs =
                    listOf(
                        RouteLeg(seconds = 180.0, meters = 800.0, stepRange = 0 until 2, endPointIndex = 1),
                        RouteLeg(seconds = 320.0, meters = 1_400.0, stepRange = 2 until 4, endPointIndex = 2),
                    ),
            )
        val central = RouteStop("osm:node/21", stop, "Central")

        fun legGuiding(
            toNext: Double,
            mode: TravelMode,
        ) = guiding(1, toNext, mode = mode, on = twoLegRoute).copy(stops = listOf(central))

        val carPrompts = VoicePrompts()
        assertEquals("Drive south.", carPrompts.next(legGuiding(700.0, TravelMode.Car)))
        assertEquals("In 400 meters, arrive at Central.", carPrompts.next(legGuiding(400.0, TravelMode.Car)))
        assertEquals("Arrive at Central.", carPrompts.next(legGuiding(100.0, TravelMode.Car)))
        assertNull(carPrompts.next(legGuiding(20.0, TravelMode.Car)))

        val walkPrompts = VoicePrompts()
        assertEquals("You have arrived at Central.", walkPrompts.next(legGuiding(20.0, TravelMode.Walk)))
        assertNull(walkPrompts.next(legGuiding(10.0, TravelMode.Walk)))
    }

    @Test
    fun guidedStopAnnouncementIsSpokenOnceAcrossLaterFixes() {
        val prompts = VoicePrompts()
        val withNotice = guiding(1, 600.0).copy(announcement = GuidanceAnnouncement(1, "Added Café Schober as your next stop."))
        assertEquals("Added Café Schober as your next stop.", prompts.next(withNotice))
        assertEquals("Drive north. Then, in 40 meters, Turn right onto Museumstrasse.", prompts.next(withNotice))
        assertNull(prompts.next(withNotice.copy(progress = withNotice.progress?.copy(toNextStep = 590.0))))
    }

    @Test
    fun estimatedTurnSpokenEarlyRepeatsOnceAtRealPositionAndArrivalDoesNotSpeakUntilRealFix() {
        val prompts = VoicePrompts()
        // Real fix starts the route before step 4 (at 700 m -> not yet within warnAt 500 m).
        assertEquals("Turn right onto Museumstrasse. Then Bear right onto Bahnhofquai.", prompts.next(guiding(1, 35.0)))

        // Estimate advances through step 4 (warning + before), then a real fix arrives back at 700 m before step 4.
        assertEquals(
            "In 400 meters, turn left onto Rudolf-Brun-Brücke.",
            prompts.next(guiding(4, 400.0).copy(positionEstimated = true)),
        )
        assertEquals(
            "Turn left onto Rudolf-Brun-Brücke.",
            prompts.next(guiding(4, 100.0).copy(positionEstimated = true)),
        )

        // Real fix is behind the estimate at 700 m: nothing yet, then warning + before each repeat once.
        assertNull(prompts.next(guiding(4, 700.0).copy(positionEstimated = false)))
        assertEquals(
            "In 400 meters, turn left onto Rudolf-Brun-Brücke.",
            prompts.next(guiding(4, 400.0).copy(positionEstimated = false)),
        )
        assertNull(prompts.next(guiding(4, 300.0).copy(positionEstimated = false)))
        assertEquals(
            "Turn left onto Rudolf-Brun-Brücke.",
            prompts.next(guiding(4, 100.0).copy(positionEstimated = false)),
        )
        assertNull(prompts.next(guiding(4, 90.0).copy(positionEstimated = false)))

        // Estimate reaches 100 m before destination (Turn.Arrive): must NOT speak while estimated, speaks once on real fix.
        assertNull(prompts.next(guiding(8, 100.0).copy(positionEstimated = true)))
        assertNull(prompts.next(guiding(8, 20.0, arrived = true).copy(positionEstimated = true)))
        assertEquals(
            "Your destination is on the right.",
            prompts.next(guiding(8, 100.0).copy(positionEstimated = false)),
        )
        assertNull(prompts.next(guiding(8, 20.0, arrived = true).copy(positionEstimated = false)))
    }
}
