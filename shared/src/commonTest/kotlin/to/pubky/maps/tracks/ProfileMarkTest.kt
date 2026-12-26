package to.pubky.maps.tracks

import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.TrackMarkAt
import to.pubky.maps.map.keptTrackMark
import to.pubky.maps.map.trackMarkPoint
import to.pubky.maps.search.distanceMeters
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A touch on a track's elevation profile marks the point that far along its lines, and its height. */
class ProfileMarkTest {
    /** Two parts of 1 km each (along a meridian), a gap of 1 km between them that is no length. */
    private val first = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0 + KM_LAT, 8.0))
    private val second = listOf(GeoPoint(47.0 + 2 * KM_LAT, 8.0), GeoPoint(47.0 + 3 * KM_LAT, 8.0))

    /** From 400 m at the start straight up to 499 m at the end, one metre a step. */
    private val profile = ElevationProfile(List(100) { 400.0 + it }, lowest = 400.0, highest = 499.0)

    private val track = Track("Hike", listOf(first, second), profile = profile)

    private fun assertNear(
        expected: GeoPoint,
        actual: GeoPoint?,
    ) {
        assertTrue(actual != null && distanceMeters(expected, actual) < 1.0, "expected $expected, was $actual")
    }

    @Test
    fun theEndsAreTheTracksFirstAndLastPoint() {
        assertEquals(first.first(), profileMarkPoint(track, 0.0))
        assertNear(second.last(), profileMarkPoint(track, 1.0))
        assertEquals(400.0, heightAt(profile.heights, 0.0))
        assertEquals(499.0, heightAt(profile.heights, 1.0))
    }

    @Test
    fun theGapBetweenPartsIsNoLength() {
        // A quarter of 2 km is half of the first part; three quarters is half of the second.
        assertNear(GeoPoint(47.0 + KM_LAT / 2, 8.0), profileMarkPoint(track, 0.25))
        assertNear(GeoPoint(47.0 + 2.5 * KM_LAT, 8.0), profileMarkPoint(track, 0.75))
        // Halfway is where the first part ends and the second begins: the gap is no length.
        assertTrue(profileMarkPoint(track, 0.5) in setOf(first.last(), second.first()))
    }

    @Test
    fun theHeightIsTheChartsLineBetweenItsSteps() {
        // Half of the width is between the 50th (449 m) and 51st (450 m) heights of 100.
        assertEquals(449.5, heightAt(profile.heights, 0.5), 1e-9)
    }

    @Test
    fun eachStepIsAtTheMiddleOfItsPartOfTheTrack() {
        // Step 25 is the mean of 25 % to 26 % of the track, so it is the height at 25.5 %, and a
        // quarter of the way is halfway between steps 24 (424 m) and 25 (425 m).
        assertEquals(424.5, heightAt(profile.heights, 0.25), 1e-9)
        assertEquals(425.0, heightAt(profile.heights, 0.255), 1e-9)
        assertEquals(474.5, heightAt(profile.heights, 0.75), 1e-9)
        // The chart draws them there: the first and last at half a step from its edges.
        assertEquals(0.005, profileStepAt(0, 100), 1e-12)
        assertEquals(0.255, profileStepAt(25, 100), 1e-12)
        assertEquals(0.995, profileStepAt(99, 100), 1e-12)
        // Before the first step's middle and after the last one's, the line is level at their heights.
        assertEquals(400.0, heightAt(profile.heights, 0.004), 1e-9)
        assertEquals(499.0, heightAt(profile.heights, 0.996), 1e-9)
    }

    @Test
    fun theMarkReadsTheHeightOfAnEvenClimbWhereItIs() {
        // 1 km climbing evenly from 400 m to 500 m, a height every metre: at each point marked the
        // chart's height is the track's own there, within the means' few centimetres.
        val at = List(1001) { it.toDouble() }
        val heights = at.map { 400.0 + it / 10 }
        val even = assertNotNull(Gpx.profileOf(at, heights, length = 1_000.0))
        for (percent in 1..99) {
            val fraction = percent / 100.0
            assertEquals(400.0 + 100 * fraction, heightAt(even.heights, fraction), 0.06, "at $percent %")
        }
    }

    @Test
    fun aTouchPastAnEdgeMarksThatEnd() {
        assertEquals(first.first(), profileMarkPoint(track, -0.2))
        assertNear(second.last(), profileMarkPoint(track, 1.3))
    }

    @Test
    fun aTrackWithoutProfileHasNoMark() {
        assertNull(profileMarkPoint(track.copy(profile = null), 0.5))
    }

    @Test
    fun theChartNamesHowFarAndHowHigh() {
        assertEquals("1.5\u00A0km · 612\u00A0m", markLabel(1_500.0, 611.6))
        assertEquals("80\u00A0m · 408\u00A0m", markLabel(78.0, 408.0))
        assertEquals("At 1.5 km, 612 m", markSpoken(1_500.0, 611.6))
        assertEquals("0.9\u00A0mi · 2007\u00A0ft", markLabel(1_500.0, 611.6, DistanceUnit.MilesFeet))
        assertEquals("At 0.9 mi, 2007 ft", markSpoken(1_500.0, 611.6, DistanceUnit.MilesFeet))
    }

    @Test
    fun theMapMarksOnlyAMarkOfThisOpening() {
        val open = OpenTrack(track, title = "Hike", openedAt = 3)
        assertNear(GeoPoint(47.0 + KM_LAT / 2, 8.0), trackMarkPoint(open, TrackMarkAt(openedAt = 3, fraction = 0.25)))
        assertNull(trackMarkPoint(open, TrackMarkAt(openedAt = 2, fraction = 0.25)))
        assertNull(trackMarkPoint(open, null))
        assertNull(trackMarkPoint(null, TrackMarkAt(openedAt = 3, fraction = 0.25)))
    }

    @Test
    fun aLongRecordingIsSearchedToTheRightStep() {
        // 1,000 steps of 1 m north, with a point repeated (no length) at the middle.
        val line = List(1_001) { GeoPoint(47.0 + it * KM_LAT / 1_000, 8.0) }.let { it.take(500) + it[499] + it.drop(500) }
        val long = Track("Ride", listOf(line), profile = profile)
        assertNear(GeoPoint(47.0 + 0.2505 * KM_LAT, 8.0), profileMarkPoint(long, 0.2505))
        assertNear(GeoPoint(47.0 + 0.4995 * KM_LAT, 8.0), profileMarkPoint(long, 0.4995))
        assertNear(GeoPoint(47.0 + 0.999 * KM_LAT, 8.0), profileMarkPoint(long, 0.999))
    }

    @Test
    fun theMarkGoesWithTheCard() {
        val mark = TrackMarkAt(openedAt = 3, fraction = 0.25)
        assertEquals(mark, keptTrackMark(mark, cardShown = true))
        assertNull(keptTrackMark(mark, cardShown = false))
    }

    private companion object {
        /** About 1 km of latitude, in degrees (as distanceMeters measures it). */
        val KM_LAT = 1_000.0 / distanceMeters(GeoPoint(0.0, 0.0), GeoPoint(1.0, 0.0))
    }
}
