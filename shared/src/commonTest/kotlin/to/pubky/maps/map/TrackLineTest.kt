package to.pubky.maps.map

import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceRefSaver
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.tracks.Climb
import to.pubky.maps.tracks.Gpx
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.Waypoint
import to.pubky.maps.tracks.closeLabel
import to.pubky.maps.tracks.trackFacts
import to.pubky.maps.tracks.trackSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class TrackLineTest {
    @Test
    fun theBoundsHoldEveryLine() {
        val track =
            Track(
                name = null,
                lines =
                    listOf(
                        listOf(GeoPoint(47.0, 8.0), GeoPoint(47.1, 8.2)),
                        listOf(GeoPoint(46.9, 8.5), GeoPoint(47.2, 8.4)),
                    ),
            )
        val box = trackBounds(track)
        assertEquals(8.0, box.west)
        assertEquals(46.9, box.south)
        assertEquals(8.5, box.east)
        assertEquals(47.2, box.north)
    }

    @Test
    fun aTinyTrackGetsAStreetAroundIt() {
        val box = trackBounds(Track(null, listOf(listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.0)))))
        assertEquals(0.002, box.east - box.west, 1e-9)
        assertEquals(0.002, box.north - box.south, 1e-9)
        assertEquals(8.0, (box.east + box.west) / 2, 1e-9)
    }

    @Test
    fun aTrackAcrossTheAntimeridianTakesTheShorterArc() {
        val track =
            Track(
                name = null,
                lines =
                    listOf(
                        listOf(
                            GeoPoint(-16.80, 179.95),
                            GeoPoint(-16.78, 179.99),
                            GeoPoint(-16.75, -179.95),
                        ),
                    ),
            )
        val box = trackBounds(track)
        assertEquals(179.95, box.west, 1e-6)
        assertEquals(180.05, box.east, 1e-6)
        assertEquals(-16.80, box.south, 1e-6)
        assertEquals(-16.75, box.north, 1e-6)
        assertTrue(box.east - box.west < 1.0, "span=${box.east - box.west}")
    }

    @Test
    fun theFitLeavesTheBarAndTheCardOut() {
        val phone = trackFitPadding(DpSize(412.dp, 915.dp))
        assertEquals(112.dp, phone.top)
        assertEquals(304.dp, phone.bottom)
        assertEquals(32.dp, phone.left)
        // A wide screen (a phone on its side, a tablet) has the track's panel at the start: the fit
        // leaves its side (16 + 400 + 32) and the line of the credits and my location (16 + 48 + 24).
        val side = trackFitPadding(DpSize(915.dp, 412.dp))
        assertEquals(448.dp, side.left)
        assertEquals(88.dp, side.bottom)
        val tablet = trackFitPadding(DpSize(1280.dp, 800.dp))
        assertEquals(448.dp, tablet.left)
        assertEquals(88.dp, tablet.bottom)
        // A narrower wide screen has the 360 dp panel.
        assertEquals(408.dp, trackFitPadding(DpSize(700.dp, 400.dp)).left)
    }

    @Test
    fun theFitLeavesTheCardOutAsItWasLaidOut() {
        // A card at a large font with my location and the credits over it: 412 dp from the bottom.
        val phone = trackFitPadding(DpSize(412.dp, 915.dp), cardCover = 412.dp)
        assertEquals(112.dp, phone.top)
        assertEquals(436.dp, phone.bottom)
        // A small phone at a large font keeps 240 dp for the track.
        val small = trackFitPadding(DpSize(360.dp, 640.dp), cardCover = 412.dp)
        assertEquals(400f, (small.top + small.bottom).value, 0.5f)
        assertTrue(small.bottom > small.top)
        // On a phone on its side the panel is beside the map: no sheet covers it from the bottom.
        assertEquals(88.dp, trackFitPadding(DpSize(915.dp, 412.dp), cardCover = 412.dp).bottom)
        // Before the map knows its size.
        assertEquals(436.dp, trackFitPadding(null, cardCover = 412.dp).bottom)
    }

    @Test
    fun theFitWaitsForThisOpeningsCard() =
        runTest {
            // The card of the track opened before is laid out, measured 300 dp.
            val laidOut = MutableStateFlow(CardLaidOut(placedFor = 1, cover = 300.dp))
            val cover = async { trackCardCover(openedAt = 2, laidOut = laidOut) }
            runCurrent()
            assertFalse(cover.isCompleted, "a cover measured with the card before is not this one's")
            laidOut.value = CardLaidOut(placedFor = 2, cover = 412.dp)
            assertEquals(412.dp, cover.await())
        }

    @Test
    fun aCardThatDoesNotShowGetsTheUsualFit() =
        runTest {
            val laidOut = MutableStateFlow(CardLaidOut(placedFor = 1, cover = 300.dp))
            val cover = async { trackCardCover(openedAt = 2, laidOut = laidOut) }
            advanceTimeBy(TRACK_CARD_WAIT_MILLIS - 1)
            assertFalse(cover.isCompleted)
            advanceTimeBy(2)
            assertNull(cover.await())
            assertEquals(304.dp, trackFitPadding(DpSize(412.dp, 915.dp), cover.await()).bottom)
        }

    @Test
    fun aCardPlacedBeforeItsCoverIsMeasuredIsWaitedFor() =
        runTest {
            val laidOut = MutableStateFlow(CardLaidOut(placedFor = 2, cover = null))
            val cover = async { trackCardCover(openedAt = 2, laidOut = laidOut) }
            runCurrent()
            assertFalse(cover.isCompleted)
            laidOut.value = CardLaidOut(placedFor = 2, cover = 280.dp)
            assertEquals(280.dp, cover.await())
        }

    @Test
    fun theCardSaysHowLongAndInHowManyParts() {
        val one = Track(null, listOf(listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.1))))
        assertEquals("Track\u00A0· 11\u00A0km", trackFacts(one))
        val two = Track(null, listOf(listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.01)), listOf(GeoPoint(1.0, 0.0), GeoPoint(1.0, 0.01))))
        assertEquals("Track\u00A0· 2.2\u00A0km in 2\u00A0parts", trackFacts(two))
    }

    @Test
    fun theCardCountsTheWaypoints() {
        val line = listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.1))
        val point = Waypoint(null, GeoPoint(0.0, 0.05))
        assertEquals("Track\u00A0· 11\u00A0km\u00A0· 1\u00A0waypoint", trackFacts(Track(null, listOf(line), listOf(point))))
        assertEquals(
            "Track\u00A0· 22\u00A0km in 2\u00A0parts\u00A0· 2\u00A0waypoints",
            trackFacts(Track(null, listOf(line, line), listOf(point, point))),
        )
        assertEquals("3\u00A0waypoints", trackFacts(Track(null, emptyList(), listOf(point, point, point))))
        assertEquals("1\u00A0waypoint", trackFacts(Track(null, emptyList(), listOf(point))))
    }

    @Test
    fun theCardSaysWhenTheFileHasMoreWaypointsThanShown() {
        val line = listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.1))
        val shown = List(Gpx.MAX_WAYPOINTS) { Waypoint(null, GeoPoint(0.0, 0.05)) }
        val large = Track(null, listOf(line), shown, waypointsInFile = 1234)
        assertEquals("Track\u00A0· 11\u00A0km\u00A0· 1000\u00A0of\u00A01234\u00A0waypoints shown", trackFacts(large))
        assertEquals("Track, 11 km, 1000 of 1234 waypoints shown", trackFacts(large, spoken = true))
        assertEquals("1000\u00A0of\u00A01001\u00A0waypoints shown", trackFacts(Track(null, emptyList(), shown, waypointsInFile = 1001)))
        // All of them shown: just how many.
        assertEquals("1000\u00A0waypoints", trackFacts(Track(null, emptyList(), shown)))
    }

    @Test
    fun theCardSaysHowLongARecordedTrackTook() {
        val line = listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.1))
        val point = Waypoint(null, GeoPoint(0.0, 0.05))
        val hike = Track(null, listOf(line), listOf(point), Climb(up = 452.0, down = 452.0), duration = 3.hours + 20.minutes + 20.seconds)
        assertEquals(
            "Track\u00A0· 11\u00A0km\u00A0· 3\u00A0h\u00A020\u00A0min\u00A0· ↑\u00A0452\u00A0m ↓\u00A0452\u00A0m\u00A0· 1\u00A0waypoint",
            trackFacts(hike),
        )
        assertEquals("Track, 11 km, 3 hours 20 minutes, 452 m up, 452 m down, 1 waypoint", trackFacts(hike, spoken = true))
        val parts = Track(null, listOf(line, line), duration = 1.hours + 29.seconds)
        assertEquals("Track\u00A0· 22\u00A0km in 2\u00A0parts\u00A0· 1\u00A0h", trackFacts(parts))
        assertEquals("Track, 22 km in 2 parts, 1 hour", trackFacts(parts, spoken = true))
        // Under a minute says a minute, as a route's time.
        assertEquals("Track\u00A0· 11\u00A0km\u00A0· 1\u00A0min", trackFacts(Track(null, listOf(line), duration = 20.seconds)))
        assertEquals("Track, 11 km, 1 minute", trackFacts(Track(null, listOf(line), duration = 20.seconds), spoken = true))
        assertEquals("Track, 11 km, 2 hours 1 minute", trackFacts(Track(null, listOf(line), duration = 121.minutes), spoken = true))
        assertEquals("Track, 11 km, 45 minutes", trackFacts(Track(null, listOf(line), duration = 45.minutes), spoken = true))
    }

    @Test
    fun theCardSaysWhenARecordedTrackStartedInThePhonesZone() {
        val line = listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.1))
        val hike = Track(null, listOf(line), duration = 1.hours, started = Instant.parse("2026-11-30T08:05:00Z"))
        assertEquals(
            "30\u00A0Nov\u00A02026,\u00A009:05\u00A0· From\u00A0a\u00A0GPX\u00A0file",
            trackSource(hike, TimeZone.of("Europe/Zurich")),
        )
        // The phone's zone, not the file's: late in New York is the next morning in Zürich.
        val late = hike.copy(started = Instant.parse("2026-11-30T23:40:00-05:00"))
        assertEquals(
            "1\u00A0Dec\u00A02026,\u00A005:40\u00A0· From\u00A0a\u00A0GPX\u00A0file",
            trackSource(late, TimeZone.of("Europe/Zurich")),
        )
        assertEquals(
            "30\u00A0Nov\u00A02026,\u00A023:40\u00A0· From\u00A0a\u00A0GPX\u00A0file",
            trackSource(late, TimeZone.of("America/New_York")),
        )
        // A file without times (a planned route): where it came from only.
        assertEquals("From a GPX file", trackSource(Track(null, listOf(line)), TimeZone.UTC))
    }

    @Test
    fun theCardSaysHowFarTheTrackGoesUpAndDown() {
        val line = listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.1))
        val point = Waypoint(null, GeoPoint(0.0, 0.05))
        val hike = Track(null, listOf(line), listOf(point), Climb(up = 452.4, down = 1229.6))
        assertEquals("Track\u00A0· 11\u00A0km\u00A0· ↑\u00A0452\u00A0m ↓\u00A01230\u00A0m\u00A0· 1\u00A0waypoint", trackFacts(hike))
        assertEquals("Track, 11 km, 452 m up, 1230 m down, 1 waypoint", trackFacts(hike, spoken = true))
        val parts = Track(null, listOf(line, line), climb = Climb(up = 0.0, down = 7.0))
        assertEquals("Track\u00A0· 22\u00A0km in 2\u00A0parts\u00A0· ↑\u00A00\u00A0m ↓\u00A07\u00A0m", trackFacts(parts))
        // Flat, or no heights in the file: nothing said of the climb.
        assertEquals("Track\u00A0· 11\u00A0km", trackFacts(Track(null, listOf(line), climb = Climb(up = 0.4, down = 0.2))))
        assertEquals("Track, 11 km", trackFacts(Track(null, listOf(line)), spoken = true))
    }

    @Test
    fun theBoundsHoldTheWaypointsToo() {
        val track =
            Track(
                name = null,
                lines = listOf(listOf(GeoPoint(47.0, 8.0), GeoPoint(47.1, 8.2))),
                waypoints = listOf(Waypoint("Far", GeoPoint(47.5, 7.5))),
            )
        val box = trackBounds(track)
        assertEquals(7.5, box.west)
        assertEquals(47.5, box.north)
        // A single waypoint shows in its street.
        val one = trackBounds(Track(null, emptyList(), listOf(Waypoint(null, GeoPoint(47.0, 8.0)))))
        assertEquals(0.002, one.east - one.west, 1e-9)
    }

    @Test
    fun aWaypointOpensAsAPointOfItsOwn() {
        val place = waypointPlace(Waypoint("Uto Kulm", GeoPoint(47.349712345, 8.4914)))
        assertEquals("geo:47.34971,8.4914", place.uri)
        assertEquals("Uto Kulm", place.name)
        assertEquals(GeoPoint(47.349712345, 8.4914), place.point)
        // Asked of no server, as a dropped pin.
        assertEquals(PlaceSource.Coordinates, place.source)
        assertEquals(WAYPOINT, place.category)
        assertNull(waypointPlace(Waypoint(null, GeoPoint(1.0, 2.0))).name)
        assertNull(place.description)
    }

    @Test
    fun aWaypointLinkedToAnOpenStreetMapPlaceOpensAsThatPlace() {
        val osm = OsmId(OsmType.Node, 1234)
        val place = waypointPlace(Waypoint("Schober", GeoPoint(47.37171, 8.54513), "Café", osm))
        // The place as a tap on the map opens it: asked for its card, Tags and Posts, bookmarked as the place.
        assertEquals("https://www.openstreetmap.org/node/1234", place.uri)
        assertEquals(osm, place.osm)
        assertEquals(PlaceSource.Map, place.source)
        // The file's name, point and description until the card answers; its kind is the card's, not "Waypoint".
        assertEquals("Schober", place.name)
        assertEquals(GeoPoint(47.37171, 8.54513), place.point)
        assertEquals("Café", place.description)
        assertNull(place.category)
    }

    @Test
    fun aWaypointsPageHasItsDescription() {
        val place = waypointPlace(Waypoint("Uto Kulm", GeoPoint(47.3497, 8.4914), "Lookout tower"))
        assertEquals("Lookout tower", place.description)
        // Kept when the page is saved (rotation, the app in the background) and restored.
        val saved = with(PlaceRefSaver) { SaverScope { true }.save(place) }
        assertEquals(place, PlaceRefSaver.restore(assertNotNull(saved)))

        val readOnlyOverture =
            PlaceRef(
                uri = "overture:ov-coloc-1",
                name = "Institute A",
                point = GeoPoint(47.39675, 8.5487),
                osm = null,
                source = PlaceSource.Overture,
                overtureId = "ov-coloc-1",
                hasPubkyUri = false,
            )
        val savedOverture = with(PlaceRefSaver) { SaverScope { true }.save(readOnlyOverture) }
        assertEquals(readOnlyOverture, PlaceRefSaver.restore(assertNotNull(savedOverture)))
    }

    @Test
    fun aTappedBadgeIsItsWaypoint() {
        val waypoints = listOf(Waypoint("Uto Kulm", GeoPoint(47.35, 8.49)), Waypoint(null, GeoPoint(47.31, 8.5)))
        val features = waypointFeatures(waypoints).features
        assertEquals(listOf(8.49, 47.35), features[0].geometry.coordinates.let { listOf(it.longitude, it.latitude) })
        // The name drawn under the badge; none for a waypoint without one.
        assertEquals(
            "Uto Kulm",
            features[0]
                .properties["name"]
                ?.jsonPrimitive
                ?.content,
        )
        assertEquals(
            "",
            features[1]
                .properties["name"]
                ?.jsonPrimitive
                ?.content,
        )
        assertEquals(waypoints[1], waypointOf(features[1].properties, waypoints))
        // A badge of a file closed meanwhile, or a feature of another layer, opens nothing.
        assertNull(waypointOf(features[1].properties, waypoints.take(1)))
        assertNull(waypointOf(null, waypoints))
    }

    @Test
    fun closeSaysWhatItCloses() {
        assertEquals("Close track", closeLabel(Track(null, listOf(listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.1))))))
        assertEquals("Close waypoints", closeLabel(Track(null, emptyList(), listOf(Waypoint(null, GeoPoint(0.0, 0.0))))))
    }

    @Test
    fun aTrackAtThePoleStaysInTheWorld() {
        val box = trackBounds(Track(null, listOf(listOf(GeoPoint(90.0, 180.0), GeoPoint(90.0, 180.0)))))
        assertEquals(90.0, box.north)
        assertEquals(89.999, box.south, 1e-6)
        assertEquals(179.999, box.west, 1e-6)
        assertEquals(180.001, box.east, 1e-6)
    }

    @Test
    fun mapPinTapsAreBlockedWhileGuidingOrPickingAnArea() {
        assertFalse(mapTapBlocked(guiding = false, pickingArea = false))
        assertTrue(mapTapBlocked(guiding = true, pickingArea = false))
        assertTrue(mapTapBlocked(guiding = false, pickingArea = true))
        assertTrue(mapTapBlocked(guiding = true, pickingArea = true))
    }

    @Test
    fun eachOpeningIsFittedOnce() {
        assertEquals(TrackFit(now = true, fittedAt = 1), trackFit(openedAt = 1, fittedAt = 0))
        // Back from Settings, or the activity recreated: the same opening.
        assertEquals(TrackFit(now = false, fittedAt = 1), trackFit(openedAt = 1, fittedAt = 1))
        assertEquals(TrackFit(now = true, fittedAt = 2), trackFit(openedAt = 2, fittedAt = 1))
    }

    @Test
    fun aTrackKeptFromAnEarlierRunIsNotFitted() {
        // The activity kept "3 fitted" over the process being stopped; the new run shows the kept track.
        val kept = trackFit(openedAt = OpenTrack.KEPT, fittedAt = 3)
        assertEquals(TrackFit(now = false, fittedAt = 0), kept)
        assertEquals(TrackFit(now = false, fittedAt = 0), trackFit(openedAt = OpenTrack.KEPT, fittedAt = 0))
        // A file opened after it is fitted.
        assertEquals(TrackFit(now = true, fittedAt = 1), trackFit(openedAt = 1, fittedAt = kept.fittedAt))
    }

    @Test
    fun aTrackOpenedAfterTheProcessWasStoppedIsFitted() {
        // The activity kept "1 fitted"; the new process has no track yet, then opens one (its openings
        // never repeat the last run's: TrackFilesTest).
        val none = trackFit(openedAt = null, fittedAt = 1)
        assertEquals(TrackFit(now = false, fittedAt = 0), none)
        assertEquals(TrackFit(now = true, fittedAt = 2), trackFit(openedAt = 2, fittedAt = none.fittedAt))
    }

    @Test
    fun aTrackOpenedWhileTheMapIsTakenIsFittedOnceItIsFree() {
        // A file opened during guidance or with the area picker open: not fitted yet, not counted as fitted.
        val taken = trackFit(openedAt = 2, fittedAt = 1, mapTaken = true)
        assertEquals(TrackFit(now = false, fittedAt = 1), taken)
        // Back from Settings while guidance still runs: it still waits.
        assertEquals(taken, trackFit(openedAt = 2, fittedAt = taken.fittedAt, mapTaken = true))
        // Guidance ended or the picker closed: fitted now, once.
        val free = trackFit(openedAt = 2, fittedAt = taken.fittedAt, mapTaken = false)
        assertEquals(TrackFit(now = true, fittedAt = 2), free)
        assertEquals(TrackFit(now = false, fittedAt = 2), trackFit(openedAt = 2, fittedAt = free.fittedAt, mapTaken = false))
        // Guidance started again over the fitted track: nothing moves.
        assertEquals(TrackFit(now = false, fittedAt = 2), trackFit(openedAt = 2, fittedAt = free.fittedAt, mapTaken = true))
    }

    @Test
    fun aPlaceOpenedWhileTheFitWaitsTakesTheMap() {
        // A link opened during guidance: the waiting fit is dropped, so ending guidance does not close it.
        val dropped = fittedAtAfterOpening(openedAt = 2, fittedAt = 1, mapTaken = true)
        assertEquals(2L, dropped)
        assertEquals(TrackFit(now = false, fittedAt = 2), trackFit(openedAt = 2, fittedAt = dropped, mapTaken = false))
        // On a free map nothing waits: the fit's own closing, or a place opened after the fit, changes nothing.
        assertEquals(1L, fittedAtAfterOpening(openedAt = 2, fittedAt = 1, mapTaken = false))
        // No track, or the kept one of an earlier run (never fitted): nothing to drop.
        assertEquals(1L, fittedAtAfterOpening(openedAt = null, fittedAt = 1, mapTaken = true))
        assertEquals(0L, fittedAtAfterOpening(openedAt = OpenTrack.KEPT, fittedAt = 0, mapTaken = true))
    }

    @Test
    fun theCardShowsOnlyOnAFreeMap() {
        assertTrue(showsTrackCard(placeOpen = false, searchOpen = false, mapTaken = false))
        assertFalse(showsTrackCard(placeOpen = true, searchOpen = false, mapTaken = false))
        assertFalse(showsTrackCard(placeOpen = false, searchOpen = true, mapTaken = false))
        assertFalse(showsTrackCard(placeOpen = false, searchOpen = false, mapTaken = true))
    }

    @Test
    fun trackMarkAtSaverAndWaypointOfRejectCorruptValues() {
        val valid = TrackMarkAt(openedAt = 42L, fraction = 0.5)
        val saved = with(TrackMarkAtSaver) { SaverScope { true }.save(valid) }!!
        assertEquals(valid, TrackMarkAtSaver.restore(saved))

        assertNull(TrackMarkAtSaver.restore(doubleArrayOf(42.0)))
        assertNull(TrackMarkAtSaver.restore(doubleArrayOf(Double.NaN, 0.5)))
        assertNull(TrackMarkAtSaver.restore(doubleArrayOf(42.0, Double.NaN)))
        assertNull(TrackMarkAtSaver.restore(doubleArrayOf(42.0, -0.1)))
        assertNull(TrackMarkAtSaver.restore(doubleArrayOf(42.0, 1.1)))

        val waypoints = listOf(Waypoint("Uto Kulm", GeoPoint(47.35, 8.49)))
        assertNull(waypointOf(JsonObject(mapOf("i" to JsonObject(emptyMap()))), waypoints))
        assertNull(waypointOf(JsonObject(mapOf("i" to JsonNull)), waypoints))
        assertNull(waypointOf(JsonObject(mapOf("i" to JsonPrimitive("0"))), waypoints))
    }
}
