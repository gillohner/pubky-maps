package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class TransitGuidanceTest {
    private val origin = GeoPoint(35.6812, 139.7671) // Tokyo Station
    private val stopBoard = GeoPoint(35.6825, 139.7671) // ~145 m north
    private val stopMid = GeoPoint(35.6900, 139.7671) // ~830 m north
    private val stopAlight = GeoPoint(35.6980, 139.7671) // ~1.72 km north
    private val stopTransfer = GeoPoint(35.6982, 139.7671) // ~22 m away
    private val stopFinal = GeoPoint(35.7100, 139.7671)
    private val destination = GeoPoint(35.7101, 139.7671)

    private fun sampleItinerary(
        withMidStop: Boolean = true,
        withSecondLeg: Boolean = true,
    ): TransitItinerary {
        val walk =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Start", origin, timeZoneId = "Asia/Tokyo"),
                to = TransitStopPoint("Tokyo Station", stopBoard, timeZoneId = "Asia/Tokyo"),
                durationSeconds = 180,
                distanceMeters = 145.0,
                points = listOf(origin, stopBoard),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val midStop =
            TransitStopPoint(
                "Kanda",
                stopMid,
                time = Instant.parse("2026-12-25T10:08:00Z"),
                scheduledTime = Instant.parse("2026-12-25T10:08:00Z"),
                arrivalTime = Instant.parse("2026-12-25T10:07:30Z"),
                scheduledArrivalTime = Instant.parse("2026-12-25T10:07:30Z"),
                timeZoneId = "Asia/Tokyo",
            )
        val leg1 =
            TransitLeg(
                mode = TransitLegMode.Rail,
                routeShortName = "JY",
                routeLongName = "Yamanote Line",
                routeColorHex = "80c241",
                routeTextColorHex = "ffffff",
                headsign = "Ueno",
                agencyName = "JR East",
                from =
                    TransitStopPoint(
                        "Tokyo Station",
                        stopBoard,
                        track = "5",
                        time = Instant.parse("2026-12-25T10:05:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T10:05:00Z"),
                        timeZoneId = "Asia/Tokyo",
                    ),
                to =
                    TransitStopPoint(
                        "Akihabara",
                        stopAlight,
                        track = "3",
                        time = Instant.parse("2026-12-25T10:12:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T10:12:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T10:12:00Z"),
                        scheduledArrivalTime = Instant.parse("2026-12-25T10:12:00Z"),
                        timeZoneId = "Asia/Tokyo",
                    ),
                durationSeconds = 420,
                distanceMeters = 1580.0,
                points = if (withMidStop) listOf(stopBoard, stopMid, stopAlight) else listOf(stopBoard, stopAlight),
                intermediateStops = if (withMidStop) listOf(midStop) else emptyList(),
                realTime = true,
                cancelled = false,
                tripId = "jy-101",
            )
        val leg2 =
            TransitLeg(
                mode = TransitLegMode.Subway,
                routeShortName = "G",
                routeLongName = "Ginza Line",
                routeColorHex = "ff9500",
                routeTextColorHex = "ffffff",
                headsign = "Asakusa",
                agencyName = "Tokyo Metro",
                from =
                    TransitStopPoint(
                        "Suehirocho",
                        stopTransfer,
                        time = Instant.parse("2026-12-25T10:16:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T10:16:00Z"),
                        timeZoneId = "Asia/Tokyo",
                    ),
                to =
                    TransitStopPoint(
                        "Ueno",
                        stopFinal,
                        time = Instant.parse("2026-12-25T10:22:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T10:22:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T10:22:00Z"),
                        scheduledArrivalTime = Instant.parse("2026-12-25T10:22:00Z"),
                        timeZoneId = "Asia/Tokyo",
                    ),
                durationSeconds = 360,
                distanceMeters = 1300.0,
                points = listOf(stopTransfer, stopFinal),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
                tripId = "g-202",
            )
        val legs = if (withSecondLeg) listOf(walk, leg1, leg2) else listOf(walk, leg1)
        return TransitItinerary(
            id = "tokyo-trip",
            startTime = Instant.parse("2026-12-25T10:02:00Z"),
            endTime = if (withSecondLeg) Instant.parse("2026-12-25T10:22:00Z") else Instant.parse("2026-12-25T10:12:00Z"),
            durationSeconds = if (withSecondLeg) 1200 else 600,
            transfers = if (withSecondLeg) 1 else 0,
            legs = legs,
        )
    }

    @Test
    fun gpsProgressAdvancesFromWalkToBoardRideGetOffNextStopTransferAndArrived() {
        val trip = sampleItinerary(withMidStop = true, withSecondLeg = true)

        // 1. Walking toward Tokyo Station
        val pWalk =
            computeTransitProgress(
                trip,
                destination,
                origin,
                Instant.parse("2026-12-25T10:02:30Z"),
            )
        assertEquals(TransitStepKind.Walk, pWalk.kind)
        assertEquals("JY", pWalk.nextTransitLeg?.badgeLabel)
        assertTrue((pWalk.metersToTarget ?: 0.0) > 100.0)

        // 2. Arrived at boarding stop before departure -> Board
        val pBoard =
            computeTransitProgress(
                trip,
                destination,
                stopBoard,
                Instant.parse("2026-12-25T10:04:00Z"),
                previousLegIndex = pWalk.legIndex,
            )
        assertEquals(TransitStepKind.Board, pBoard.kind)
        assertEquals(1, pBoard.legIndex)

        // 3. Riding before intermediate stop Kanda -> Ride ("Next stop: Kanda")
        val halfwayToKanda = GeoPoint(35.6855, 139.7671)
        val pRide =
            computeTransitProgress(
                trip,
                destination,
                halfwayToKanda,
                Instant.parse("2026-12-25T10:06:30Z"),
                previousLegIndex = pBoard.legIndex,
            )
        assertEquals(TransitStepKind.Ride, pRide.kind)
        assertEquals("Kanda", pRide.nextStop?.name)
        assertEquals(2, pRide.stopsRemaining)

        // 4. Past Kanda -> GetOffNextStop ("Get off at the next stop", target = Akihabara)
        val pastKanda = GeoPoint(35.6915, 139.7671)
        val pGetOffNext =
            computeTransitProgress(
                trip,
                destination,
                pastKanda,
                Instant.parse("2026-12-25T10:09:30Z"),
                previousLegIndex = pRide.legIndex,
            )
        assertEquals(TransitStepKind.GetOffNextStop, pGetOffNext.kind)
        assertEquals("Akihabara", pGetOffNext.nextStop?.name)
        assertEquals(1, pGetOffNext.stopsRemaining)

        // 5. At Akihabara -> GetOffNow
        val pGetOffNow =
            computeTransitProgress(
                trip,
                destination,
                stopAlight,
                Instant.parse("2026-12-25T10:12:00Z"),
                previousLegIndex = pGetOffNext.legIndex,
            )
        assertEquals(TransitStepKind.GetOffNow, pGetOffNow.kind)
        assertEquals("G", pGetOffNow.nextTransitLeg?.badgeLabel)

        // 6. At transfer stop waiting for Ginza Line -> Transfer
        val pTransfer =
            computeTransitProgress(
                trip,
                destination,
                stopTransfer,
                Instant.parse("2026-12-25T10:15:30Z"),
                previousLegIndex = pGetOffNow.legIndex,
            )
        assertEquals(TransitStepKind.Transfer, pTransfer.kind)
        assertEquals(2, pTransfer.legIndex)

        // 7. At final destination -> Arrived
        val pArrived =
            computeTransitProgress(
                trip,
                destination,
                destination,
                Instant.parse("2026-12-25T10:22:00Z"),
                previousLegIndex = pTransfer.legIndex,
            )
        assertEquals(TransitStepKind.Arrived, pArrived.kind)
        assertEquals(0.0, pArrived.secondsLeft)
    }

    @Test
    fun nonStopLegAlertsGetOffNextStopOnlyNearDestination() {
        val trip = sampleItinerary(withMidStop = false, withSecondLeg = false)
        // Early in non-stop ride -> Ride (not prematurely GetOffNextStop)
        val early = GeoPoint(35.6850, 139.7671)
        val pEarly =
            computeTransitProgress(
                trip,
                stopAlight,
                early,
                Instant.parse("2026-12-25T10:06:30Z"),
                previousLegIndex = 1,
            )
        assertEquals(TransitStepKind.Ride, pEarly.kind)

        // Past halfway and within 1 km / 3 min of Akihabara -> GetOffNextStop
        val approaching = GeoPoint(35.6930, 139.7671)
        val pSoon =
            computeTransitProgress(
                trip,
                stopAlight,
                approaching,
                Instant.parse("2026-12-25T10:10:00Z"),
                previousLegIndex = 1,
            )
        assertEquals(TransitStepKind.GetOffNextStop, pSoon.kind)
    }

    @Test
    fun clockFallbackTracksTripWithoutGpsAndDetectsMissedDeparture() {
        val trip = sampleItinerary(withMidStop = true, withSecondLeg = true)

        // Underground / no GPS: 10:09 -> past Kanda (10:08), next stop Akihabara -> GetOffNextStop
        val pSubway =
            computeTransitProgress(
                trip,
                destination,
                position = null,
                now = Instant.parse("2026-12-25T10:09:00Z"),
            )
        assertEquals(TransitStepKind.GetOffNextStop, pSubway.kind)
        assertEquals("Akihabara", pSubway.nextStop?.name)

        // With GPS still stuck at origin well past 10:05 (+60 s grace) -> Disrupted (Missed JY)
        val pMissedDep =
            computeTransitProgress(
                trip,
                destination,
                position = origin,
                now = Instant.parse("2026-12-25T10:06:30Z"),
            )
        assertEquals(TransitStepKind.Disrupted, pMissedDep.kind)
        assertTrue(pMissedDep.missedOrCancelled)
        assertTrue(pMissedDep.disruptionReason?.contains("JY") == true)
    }

    @Test
    fun mergesLiveTripRunUpdatesPreservingMetadataAndSurfacingDelays() {
        val trip = sampleItinerary(withMidStop = true, withSecondLeg = true)
        val jyLeg = trip.legs[1]
        val delayedRun =
            TransitTripRun(
                tripId = "jy-101",
                server = "https://api.transitous.org",
                itinerary =
                    trip.copy(
                        legs =
                            listOf(
                                jyLeg.copy(
                                    to =
                                        jyLeg.to.copy(
                                            time = Instant.parse("2026-12-25T10:18:00Z"),
                                            arrivalTime = Instant.parse("2026-12-25T10:18:00Z"),
                                            track = "4",
                                            scheduledTrack = "3",
                                        ),
                                ),
                            ),
                    ),
            )
        val merged = mergeLiveTripRunIntoItinerary(trip, mapOf("jy-101" to delayedRun))
        val updatedJy = merged.legs[1]
        assertEquals(6, updatedJy.to.computedDelayMinutes)
        assertEquals("4", updatedJy.to.shownTrack)
        assertTrue(updatedJy.to.platformChanged)
        assertEquals("JR East", updatedJy.agencyName)
        // 10:18 arrival misses 10:16 Ginza Line departure!
        assertTrue(merged.hasMissedConnection)

        val pMissed =
            computeTransitProgress(
                merged,
                destination,
                stopMid,
                Instant.parse("2026-12-25T10:08:00Z"),
                previousLegIndex = 1,
            )
        assertEquals(TransitStepKind.Disrupted, pMissed.kind)
        assertTrue(pMissed.missedOrCancelled)
        assertNotNull(pMissed.disruptionReason)
    }

    @Test
    fun voicePromptsSpeaksEachTransitMilestoneOnce() {
        val trip = sampleItinerary(withMidStop = true, withSecondLeg = true)
        val prompts = VoicePrompts()
        val found = RouteStatus.TransitFound(TransitPlan(listOf(trip), server = "https://api.transitous.org"), tripPageOpen = true)
        val base = Directions("osm:node/1", destination, TravelMode.Transit, origin, found, guiding = true)

        fun at(
            pos: GeoPoint?,
            iso: String,
            prevLeg: Int = 0,
        ): Directions {
            val prog = computeTransitProgress(trip, destination, pos, Instant.parse(iso), prevLeg)
            return base.copy(position = pos, transitProgress = prog)
        }

        val board = at(stopBoard, "2026-12-25T10:04:00Z")
        assertEquals("Board JY at Tokyo Station.", prompts.next(board))
        assertNull(prompts.next(board))

        val getOffNext = at(GeoPoint(35.6915, 139.7671), "2026-12-25T10:09:30Z", prevLeg = 1)
        assertEquals("Get off at the next stop, Akihabara.", prompts.next(getOffNext))
        assertNull(prompts.next(getOffNext))

        val getOffNow = at(stopAlight, "2026-12-25T10:12:00Z", prevLeg = 1)
        assertEquals("Get off at Akihabara.", prompts.next(getOffNow))

        val transfer = at(stopTransfer, "2026-12-25T10:15:30Z", prevLeg = 1)
        assertEquals("Change to G at Suehirocho.", prompts.next(transfer))

        val arrived = at(destination, "2026-12-25T10:22:00Z", prevLeg = 2)
        assertEquals("You have arrived.", prompts.next(arrived))
        assertNull(prompts.next(arrived))
    }

    @Test
    fun guidanceVibratesOnceAsTheRiderShouldGetOffAndOnceOnArrival() {
        val trip = sampleItinerary(withMidStop = true, withSecondLeg = true)
        val cues = GuidanceCues()
        val found = RouteStatus.TransitFound(TransitPlan(listOf(trip), server = "https://api.transitous.org"), tripPageOpen = true)
        val base = Directions("osm:node/1", destination, TravelMode.Transit, origin, found, guiding = true)

        fun at(
            pos: GeoPoint?,
            iso: String,
            prevLeg: Int = 0,
        ): Directions {
            val prog = computeTransitProgress(trip, destination, pos, Instant.parse(iso), prevLeg)
            return base.copy(position = pos, transitProgress = prog)
        }

        assertNull(cues.next(at(stopBoard, "2026-12-25T10:04:00Z")))
        assertNull(cues.next(at(GeoPoint(35.6915, 139.7671), "2026-12-25T10:09:30Z", prevLeg = 1)))
        val getOffNow = at(stopAlight, "2026-12-25T10:12:00Z", prevLeg = 1)
        assertEquals(GuidanceCue.Turn, cues.next(getOffNow))
        assertNull(cues.next(getOffNow))
        assertNull(cues.next(at(stopTransfer, "2026-12-25T10:15:30Z", prevLeg = 1)))
        val arrived = at(destination, "2026-12-25T10:22:00Z", prevLeg = 2)
        assertEquals(GuidanceCue.Arrival, cues.next(arrived))
        assertNull(cues.next(arrived))
    }

    @Test
    fun approachesPreviousStopDoesNotTriggerGetOffNextAndTrailingWalkPropagatesDelay() {
        val trip = sampleItinerary(withMidStop = true, withSecondLeg = false)
        // 30 m BEFORE intermediate stop Kanda -> still Ride ("Next stop: Kanda"), NOT GetOffNextStop
        val justBeforeKanda = GeoPoint(35.68975, 139.7671)
        val pBefore =
            computeTransitProgress(
                trip,
                stopAlight,
                justBeforeKanda,
                Instant.parse("2026-12-25T10:07:30Z"),
                previousLegIndex = 1,
            )
        assertEquals(TransitStepKind.Ride, pBefore.kind)
        assertEquals("Kanda", pBefore.nextStop?.name)

        // Trailing walk leg: delay on last transit leg propagates to expectedArrival, secondsLeft & expectedDelayMinutes
        val trailingWalk =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Akihabara", stopAlight, timeZoneId = "Asia/Tokyo"),
                to = TransitStopPoint("End", destination, timeZoneId = "Asia/Tokyo"),
                durationSeconds = 120,
                distanceMeters = 120.0,
                points = listOf(stopAlight, destination),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val withWalk = trip.copy(legs = trip.legs + trailingWalk, endTime = Instant.parse("2026-12-25T10:14:00Z"))
        val jyLeg = withWalk.legs[1]
        val delayedRun =
            TransitTripRun(
                tripId = "jy-101",
                server = "https://api.transitous.org",
                itinerary =
                    withWalk.copy(
                        legs =
                            listOf(
                                jyLeg.copy(
                                    to =
                                        jyLeg.to.copy(
                                            time = Instant.parse("2026-12-25T10:17:00Z"),
                                            arrivalTime = Instant.parse("2026-12-25T10:17:00Z"),
                                        ),
                                ),
                            ),
                    ),
            )
        val merged = mergeLiveTripRunIntoItinerary(withWalk, mapOf("jy-101" to delayedRun))
        assertEquals(Instant.parse("2026-12-25T10:19:00Z"), merged.endTime)
        val pDelayed =
            computeTransitProgress(
                merged,
                destination,
                stopMid,
                Instant.parse("2026-12-25T10:08:00Z"),
                previousLegIndex = 1,
            )
        assertEquals(Instant.parse("2026-12-25T10:19:00Z"), pDelayed.expectedArrival)
        assertEquals(5, pDelayed.expectedDelayMinutes)
        assertEquals(660.0, pDelayed.secondsLeft)
    }

    @Test
    fun delayedLegWithoutRealtimeIsNotSkippedWhileRiderIsStillOnLine() {
        val trip = sampleItinerary(withMidStop = true, withSecondLeg = true)
        // Scheduled arrival at Akihabara is 10:12, now is 10:14 (+2 min late without RT), rider still at/past Kanda on leg 1
        val atMid =
            computeTransitProgress(
                trip,
                destination,
                stopMid,
                Instant.parse("2026-12-25T10:14:00Z"),
                previousLegIndex = 1,
            )
        assertEquals(1, atMid.legIndex)
        assertEquals(TransitStepKind.Ride, atMid.kind)

        val pastMid =
            computeTransitProgress(
                trip,
                destination,
                GeoPoint(35.6915, 139.7671),
                Instant.parse("2026-12-25T10:14:30Z"),
                previousLegIndex = 1,
            )
        assertEquals(1, pastMid.legIndex)
        assertEquals(TransitStepKind.GetOffNextStop, pastMid.kind)
    }
}
