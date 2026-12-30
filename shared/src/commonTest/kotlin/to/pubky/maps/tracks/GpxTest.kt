package to.pubky.maps.tracks

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.measureTime

class GpxTest {
    /** A GPX 1.1 file as Garmin Connect, Strava and OsmAnd write it. */
    private val recorded =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="Test" xmlns="http://www.topografix.com/GPX/1/1"
             xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v1">
          <metadata>
            <name>Uetliberg &amp; Felsenegg</name>
            <time>2026-11-30T09:00:00Z</time>
          </metadata>
          <wpt lat="47.3497" lon="8.4914"><name>Uto Kulm</name></wpt>
          <trk>
            <name>Morning hike</name>
            <trkseg>
              <trkpt lat="47.3500" lon="8.4900"><ele>870</ele><time>2026-11-30T09:00:00Z</time></trkpt>
              <trkpt lat="47.3510" lon="8.4910"><ele>871</ele>
                <extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>120</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions>
              </trkpt>
              <trkpt lat='47.3520' lon='8.4920'/>
            </trkseg>
          </trk>
        </gpx>
        """.trimIndent()

    @Test
    fun aRecordedTrackGivesItsPointsAndTheFilesName() {
        val track = assertNotNull(Gpx.read(recorded))
        assertEquals("Uetliberg & Felsenegg", track.name)
        assertEquals(
            listOf(listOf(GeoPoint(47.35, 8.49), GeoPoint(47.351, 8.491), GeoPoint(47.352, 8.492))),
            track.lines,
        )
        // Two steps of about 134 m each.
        assertTrue(track.length in 260.0..280.0, "length ${track.length}")
    }

    @Test
    fun withoutAFileNameTheFirstTracksNameIsTheName() {
        val gpx =
            """
            <gpx version="1.1"><trk><name> Ride </name><trkseg>
            <trkpt lat="1" lon="1"/><trkpt lat="1.001" lon="1"/></trkseg></trk>
            <trk><name>Second</name><trkseg><trkpt lat="2" lon="2"/><trkpt lat="2.001" lon="2"/></trkseg></trk></gpx>
            """.trimIndent()
        val track = assertNotNull(Gpx.read(gpx))
        assertEquals("Ride", track.name)
        assertEquals(2, track.lines.size)
    }

    @Test
    fun aGpx10FilesOwnNameIsTheName() {
        val gpx =
            """
            <gpx version="1.0"><name>Old file</name><trk><name>Track</name><trkseg>
            <trkpt lat="1" lon="1"></trkpt><trkpt lat="1.001" lon="1"></trkpt></trkseg></trk></gpx>
            """.trimIndent()
        assertEquals("Old file", Gpx.read(gpx)?.name)
    }

    @Test
    fun eachSegmentIsALineAndTheGapBetweenThemIsNoLength() {
        val gpx =
            """
            <gpx><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.001"/></trkseg>
            <trkseg><trkpt lat="10" lon="10"/><trkpt lat="10" lon="10.001"/></trkseg></trk></gpx>
            """.trimIndent()
        val track = assertNotNull(Gpx.read(gpx))
        assertEquals(2, track.lines.size)
        // Two 110 m segments, not the 1,500 km between them.
        assertTrue(track.length < 300.0, "length ${track.length}")
    }

    @Test
    fun aRoutesPointsAreALineToo() {
        val gpx =
            """
            <gpx:gpx xmlns:gpx="http://www.topografix.com/GPX/1/1"><gpx:rte><gpx:name>Planned</gpx:name>
            <gpx:rtept lat="46.1" lon="7.1"/><gpx:rtept lat="46.2" lon="7.2"/></gpx:rte></gpx:gpx>
            """.trimIndent()
        val track = assertNotNull(Gpx.read(gpx))
        assertEquals("Planned", track.name)
        assertEquals(listOf(listOf(GeoPoint(46.1, 7.1), GeoPoint(46.2, 7.2))), track.lines)
    }

    @Test
    fun aFileWithOnePointOrNothingHasNoTrack() {
        assertNull(Gpx.read("""<gpx><trk><trkseg><trkpt lat="1" lon="1"/></trkseg></trk></gpx>"""))
        assertNull(Gpx.read("""<gpx></gpx>"""))
        // A waypoint without a point is none.
        assertNull(Gpx.read("""<gpx><wpt lat="x" lon="1"><name>Nowhere</name></wpt><wpt lon="1"/></gpx>"""))
    }

    @Test
    fun aRecordedTracksWaypointsAreReadWithTheirNames() {
        val track = assertNotNull(Gpx.read(recorded))
        assertEquals(listOf(Waypoint("Uto Kulm", GeoPoint(47.3497, 8.4914))), track.waypoints)
        // The waypoint is part of what the map fits, not of the track's length.
        assertTrue(GeoPoint(47.3497, 8.4914) in track.points)
        assertTrue(track.length in 260.0..280.0, "length ${track.length}")
    }

    @Test
    fun aFileOfWaypointsOnlyIsShown() {
        val gpx =
            """
            <gpx version="1.1"><wpt lat="47.37" lon="8.54"><ele>408</ele><name> Bellevue </name><sym>Flag</sym></wpt>
            <wpt lat="47.38" lon="8.55"/><wpt lat="47.39" lon="8.56"><name>  </name></wpt></gpx>
            """.trimIndent()
        val track = assertNotNull(Gpx.read(gpx))
        assertEquals(emptyList(), track.lines)
        assertEquals(
            listOf(
                Waypoint("Bellevue", GeoPoint(47.37, 8.54)),
                Waypoint(null, GeoPoint(47.38, 8.55)),
                Waypoint(null, GeoPoint(47.39, 8.56)),
            ),
            track.waypoints,
        )
        // No waypoint names the file: they are places in it, not the file.
        assertNull(track.name)
        assertEquals(0.0, track.length)
    }

    @Test
    fun onlyTheFilesOwnWaypointsAreRead() {
        val gpx =
            """
            <gpx><wpt lat="1" lon="1"><name>Own</name><extensions><wpt lat="5" lon="5"><name>Inner</name></wpt></extensions></wpt>
            <extensions><wpt lat="6" lon="6"/></extensions></gpx>
            """.trimIndent()
        assertEquals(listOf(Waypoint("Own", GeoPoint(1.0, 1.0))), Gpx.read(gpx)?.waypoints)
    }

    @Test
    fun aFileOfManyWaypointsShowsTheFirstThousand() {
        val many = (0 until Gpx.MAX_WAYPOINTS + 5).joinToString("") { """<wpt lat="1" lon="${it / 10_000.0}"/>""" }
        val track = assertNotNull(Gpx.read("<gpx>$many</gpx>"))
        assertEquals(Gpx.MAX_WAYPOINTS, track.waypoints.size)
        assertEquals(GeoPoint(1.0, 0.0), track.waypoints.first().point)
        // The card says how many the file has: the ones past the first thousand too.
        assertEquals(Gpx.MAX_WAYPOINTS + 5, track.waypointsInFile)
    }

    @Test
    fun theWaypointsOfTheFileCountOnlyThoseWithAPoint() {
        val many = (0 until Gpx.MAX_WAYPOINTS).joinToString("") { """<wpt lat="1" lon="${it / 10_000.0}"/>""" }
        // Past the thousand: a waypoint without a point, one outside the world and one in another's
        // extensions are none.
        val none =
            """<wpt><name>No point</name></wpt><wpt lat="91" lon="1"/>""" +
                """<wpt lat="2" lon="2"><extensions><wpt lat="3" lon="3"/></extensions></wpt>"""
        val track = assertNotNull(Gpx.read("<gpx>$many$none</gpx>"))
        assertEquals(Gpx.MAX_WAYPOINTS, track.waypoints.size)
        assertEquals(Gpx.MAX_WAYPOINTS + 1, track.waypointsInFile)
        // A file of a thousand or fewer has them all.
        val few = assertNotNull(Gpx.read("""<gpx><wpt lat="1" lon="1"/><wpt/><wpt lat="2" lon="2"/></gpx>"""))
        assertEquals(2, few.waypoints.size)
        assertEquals(2, few.waypointsInFile)
    }

    @Test
    fun otherFilesAreNoGpx() {
        assertNull(Gpx.read(""))
        assertNull(Gpx.read("not xml at all"))
        assertNull(Gpx.read("""<kml><trkseg><trkpt lat="1" lon="1"/><trkpt lat="2" lon="2"/></trkseg></kml>"""))
        // A truncated download keeps what it has.
        assertEquals(
            1,
            Gpx.read("""<gpx><trk><trkseg><trkpt lat="1" lon="1"/><trkpt lat="2" lon="2"/></trkseg><trkseg><trkpt lat="3" """)?.lines?.size,
        )
    }

    @Test
    fun pointsOutsideTheWorldOrWithoutCoordinatesAreLeftOut() {
        val gpx =
            """
            <gpx><trk><trkseg><trkpt lat="1" lon="1"/><trkpt lat="91" lon="1"/><trkpt lon="1"/>
            <trkpt lat="x" lon="1"/><trkpt lat=" 1.5 " lon="1"/></trkseg></trk></gpx>
            """.trimIndent()
        assertEquals(listOf(listOf(GeoPoint(1.0, 1.0), GeoPoint(1.5, 1.0))), Gpx.read(gpx)?.lines)
    }

    @Test
    fun commentsCdataDoctypesAndCharacterReferencesAreRead() {
        val gpx =
            """
            <?xml version="1.0"?>
            <!DOCTYPE gpx [ <!ENTITY x "y"> ]>
            <!-- <trkpt lat="9" lon="9"/> -->
            <gpx><metadata><name><![CDATA[Café <Zürich>]]> &#233;&#x1F6B2;</name></metadata>
            <trk><trkseg><trkpt lat="1" lon="1"/><trkpt lat="2" lon="2"/></trkseg></trk></gpx>
            """.trimIndent()
        val track = assertNotNull(Gpx.read(gpx))
        assertEquals("Café <Zürich> é🚲", track.name)
        assertEquals(1, track.lines.size)
    }

    @Test
    fun aNameInsideAPointOrWaypointIsNotTheTracksName() {
        val gpx =
            """
            <gpx><wpt lat="1" lon="1"><name>Waypoint</name></wpt><trk><trkseg>
            <trkpt lat="1" lon="1"><name>Point</name></trkpt><trkpt lat="2" lon="2"/></trkseg></trk></gpx>
            """.trimIndent()
        assertNull(Gpx.read(gpx)?.name)
    }

    @Test
    fun whatFollowsTheRootDoesNotLoseTheTrack() {
        val gpx =
            """
            <gpx><trk><trkseg><trkpt lat="1" lon="1"/><trkpt lat="2" lon="2"/></trkseg></trk></gpx>
            <extra/></stray>
            <gpx><trk><trkseg><trkpt lat="3" lon="3"/><trkpt lat="4" lon="4"/></trkseg></trk></gpx>
            """.trimIndent()
        assertEquals(2, Gpx.read(gpx)?.lines?.size)
    }

    @Test
    fun manyAmpersandsWithoutAnEntityAreReadQuickly() {
        val name = "&".repeat(2_000_000)
        val points = """<trk><trkseg><trkpt lat="1" lon="1"/><trkpt lat="2" lon="2"/></trkseg></trk>"""
        val gpx = "<gpx><metadata><name>$name</name></metadata>$points</gpx>"
        // Quadratic, this took hours; linear, well under a second.
        assertEquals(name, Gpx.read(gpx)?.name)
    }

    /** A GPX file of one track whose segments have points at these times, a point without one where null. */
    private fun withTimes(vararg segments: List<String?>): String {
        val parts =
            segments.joinToString("") { times ->
                val points =
                    times.withIndex().joinToString("") { (i, time) ->
                        val at = time?.let { "<time>$it</time>" }.orEmpty()
                        """<trkpt lat="47.${i + 10}" lon="8.5">$at</trkpt>"""
                    }
                "<trkseg>$points</trkseg>"
            }
        return "<gpx><trk>$parts</trk></gpx>"
    }

    @Test
    fun aRecordedTracksTimesGiveHowLongItTook() {
        val track = assertNotNull(Gpx.read(withTimes(listOf("2026-11-30T09:00:00Z", "2026-11-30T10:15:00Z", "2026-11-30T12:20:30Z"))))
        assertEquals(3.hours + 20.minutes + 30.seconds, track.duration)
        // A time on the first point only (and the file's own in its metadata): none to count from.
        assertNull(assertNotNull(Gpx.read(recorded)).duration)
    }

    @Test
    fun aRecordedTrackStartedAtItsFirstPartsFirstTime() {
        val morning = listOf(null, "2026-11-30T09:00:00+01:00", "2026-11-30T10:00:00+01:00")
        val afternoon = listOf("2026-11-30T14:00:00Z", "2026-11-30T14:45:00Z")
        assertEquals(Instant.parse("2026-11-30T08:00:00Z"), Gpx.read(withTimes(morning, afternoon))?.started)
        // A first part of one point is no line: the start is the first drawn one's.
        assertEquals(Instant.parse("2026-11-30T08:00:00Z"), Gpx.read(withTimes(listOf("2026-11-30T06:00:00Z"), morning))?.started)
        // Only with how long it took: a part without times, or a receiver's wrong first date, tells no start.
        assertNull(Gpx.read(withTimes(morning, listOf(null, null)))?.started)
        assertNull(Gpx.read(withTimes(listOf("2007-04-16T09:00:00Z", "2026-11-30T10:00:00Z")))?.started)
        assertNull(assertNotNull(Gpx.read(recorded)).started)
        // The file's own time is not its start.
        val route =
            """<gpx><metadata><time>2026-11-30T06:00:00Z</time></metadata><rte>
              <rtept lat="47.1" lon="8.1"><time>2026-11-30T09:00:00Z</time></rtept>
              <rtept lat="47.2" lon="8.2"><time>2026-11-30T09:50:00Z</time></rtept>
            </rte></gpx>"""
        assertEquals(Instant.parse("2026-11-30T09:00:00Z"), Gpx.read(route)?.started)
    }

    @Test
    fun aRoutesTimesCountTooAndTheFilesOwnTimeNot() {
        val gpx =
            """
            <gpx><metadata><time>2026-11-30T06:00:00Z</time></metadata>
            <rte><name>Planned</name><time>2026-11-30T05:00:00Z</time>
              <rtept lat="47.1" lon="8.1"><time>2026-11-30T09:00:00Z</time></rtept>
              <rtept lat="47.2" lon="8.2"><time>2026-11-30T09:50:00Z</time></rtept>
            </rte></gpx>
            """.trimIndent()
        assertEquals(50.minutes, Gpx.read(gpx)?.duration)
    }

    @Test
    fun aTimeLeftOpenEndsWithItsPoint() {
        val gpx =
            """
            <gpx><trk><trkseg>
              <trkpt lat="47.1" lon="8.1"><time>2026-11-30T09:00:00Z</trkpt>
              <trkpt lat="47.2" lon="8.2"><time>2026-11-30T09:10:00Z</time></trkpt>
            </trkseg></trk></gpx>
            """.trimIndent()
        assertEquals(10.minutes, Gpx.read(gpx)?.duration)
    }

    @Test
    fun eachPartsTimeIsAddedAndTheGapBetweenThemIsNone() {
        val morning = listOf("2026-11-30T09:00:00Z", "2026-11-30T10:00:00Z")
        val afternoon = listOf("2026-11-30T14:00:00Z", "2026-11-30T14:45:00Z")
        assertEquals(1.hours + 45.minutes, Gpx.read(withTimes(morning, afternoon))?.duration)
    }

    @Test
    fun timesReadWithFractionsOffsetsOrNoZone() {
        // Fractions of a second (Strava), an offset (Komoot), no zone at all (some loggers): read as UTC.
        val fractions = withTimes(listOf("2026-11-30T09:00:00.250Z", "2026-11-30T09:30:00.750Z"))
        assertEquals(30.minutes + 500.milliseconds, Gpx.read(fractions)?.duration)
        val offsets = withTimes(listOf("2026-11-30T10:00:00+01:00", "2026-11-30T09:40:00Z"))
        assertEquals(40.minutes, Gpx.read(offsets)?.duration)
        val noZone = withTimes(listOf(" 2026-11-30T09:00:00 ", "2026-11-30t11:00:00"))
        assertEquals(2.hours, Gpx.read(noZone)?.duration)
        val behindUtc = withTimes(listOf("2026-11-30T09:00:00-05:00", "2026-11-30T15:00:00Z"))
        assertEquals(1.hours, Gpx.read(behindUtc)?.duration)
        // No time of day, or not a time at all: none.
        assertNull(Gpx.time("2026-11-30"))
        assertNull(Gpx.time("2026-11-30T25:00:00Z"))
        assertNull(Gpx.time(""))
    }

    @Test
    fun aPointWithoutATimeIsLeftOutAndTheFirstAndLastCount() {
        val track = withTimes(listOf(null, "2026-11-30T09:00:00Z", "later", null, "2026-11-30T09:20:00Z", null))
        assertEquals(20.minutes, Gpx.read(track)?.duration)
    }

    @Test
    fun withoutTimesOnEveryPartHowLongItTookIsUnknown() {
        val timed = listOf("2026-11-30T09:00:00Z", "2026-11-30T10:00:00Z")
        // A planned route has no times.
        assertNull(Gpx.read(withTimes(listOf(null, null)))?.duration)
        // One part with times does not stand for the track.
        assertNull(Gpx.read(withTimes(timed, listOf("2026-11-30T11:00:00Z", null)))?.duration)
        assertNull(Gpx.read(withTimes(timed, listOf(null, null)))?.duration)
        // A file of waypoints only took no time, whatever its waypoints' times.
        val waypoints =
            """<gpx><wpt lat="47.1" lon="8.1"><time>2026-11-30T09:00:00Z</time></wpt><wpt lat="47.2" lon="8.2"><time>2026-11-30T10:00:00Z</time></wpt></gpx>"""
        assertNull(assertNotNull(Gpx.read(waypoints)).duration)
    }

    @Test
    fun timesGoingBackOrSpanningMoreThanAWeekAreNoDuration() {
        assertNull(Gpx.read(withTimes(listOf("2026-11-30T10:00:00Z", "2026-11-30T09:00:00Z")))?.duration)
        assertNull(Gpx.read(withTimes(listOf("2026-11-30T10:00:00Z", "2026-11-30T10:00:00Z")))?.duration)
        // A receiver's first fix with a date 1024 weeks back (the GPS week rolling over).
        assertNull(Gpx.read(withTimes(listOf("2007-04-16T09:00:00Z", "2026-11-30T10:00:00Z")))?.duration)
        assertEquals(7.days, Gpx.read(withTimes(listOf("2026-11-23T09:00:00Z", "2026-11-30T09:00:00Z")))?.duration)
    }

    @Test
    fun onlyAPointsOwnFirstTimeCounts() {
        val gpx =
            """
            <gpx><trk><trkseg>
              <trkpt lat="47.1" lon="8.1"><ele>400</ele><time>2026-11-30T09:00:00Z</time><time>2026-11-30T08:00:00Z</time></trkpt>
              <trkpt lat="47.2" lon="8.2"><extensions><time>2026-11-30T23:00:00Z</time></extensions></trkpt>
              <trkpt lat="91" lon="8.4"><time>2026-11-30T22:00:00Z</time></trkpt>
              <trkpt lat="47.3" lon="8.3"><time>2026-11-30T09:30:00Z</time><ele>450</ele></trkpt>
            </trkseg></trk></gpx>
            """.trimIndent()
        val track = assertNotNull(Gpx.read(gpx))
        assertEquals(30.minutes, track.duration)
        // A point's time before or after its height leaves the height read.
        assertEquals(Climb(up = 50.0, down = 0.0), track.climb)
    }

    /** A GPX file of one track whose segments have points at these heights, a point without one where null. */
    private fun withHeights(vararg segments: List<Double?>): String {
        val parts =
            segments.joinToString("") { heights ->
                val points =
                    heights.withIndex().joinToString("") { (i, height) ->
                        val ele = height?.let { "<ele>$it</ele>" }.orEmpty()
                        """<trkpt lat="47.${i + 10}" lon="8.5">$ele</trkpt>"""
                    }
                "<trkseg>$points</trkseg>"
            }
        return "<gpx><trk>$parts</trk></gpx>"
    }

    @Test
    fun aTracksHeightsGiveHowFarItGoesUpAndDown() {
        val track = assertNotNull(Gpx.read(withHeights(listOf(400.0, 402.0, 410.0, 409.0, 450.0, 440.0, 430.0))))
        // 400 -> 410 -> 450 up, 450 -> 440 -> 430 down; 402 and 409 are within the step of the last height counted.
        assertEquals(Climb(up = 50.0, down = 20.0), track.climb)
    }

    @Test
    fun aRecordingsJitterIsNoClimb() {
        val jitter = listOf(500.0, 503.0, 499.0, 502.0, 498.0, 501.0, 500.0, 504.0, 500.0)
        assertEquals(Climb(0.0, 0.0), Gpx.read(withHeights(jitter))?.climb)
        // A slow climb, a metre a point, counts in full steps.
        val slow = (0..20).map { 600.0 + it }
        assertEquals(Climb(20.0, 0.0), Gpx.read(withHeights(slow))?.climb)
    }

    @Test
    fun eachPartsClimbIsAddedAndTheGapBetweenThemIsNone() {
        val track = assertNotNull(Gpx.read(withHeights(listOf(100.0, 200.0), listOf(300.0, 250.0))))
        assertEquals(Climb(up = 100.0, down = 50.0), track.climb)
    }

    @Test
    fun aRoutesHeightsCountToo() {
        val gpx =
            """
            <gpx><rte><rtept lat="47.1" lon="8.1"><ele>1000</ele></rtept><rtept lat="47.2" lon="8.2"><ele>1200.5</ele></rtept></rte></gpx>
            """.trimIndent()
        assertEquals(Climb(up = 200.5, down = 0.0), Gpx.read(gpx)?.climb)
    }

    @Test
    fun aPointWithoutAHeightIsLeftOutOfTheClimb() {
        assertEquals(Climb(up = 100.0, down = 0.0), Gpx.read(withHeights(listOf(100.0, null, 200.0)))?.climb)
    }

    @Test
    fun withoutHeightsOnEveryPartTheClimbIsUnknown() {
        assertNull(Gpx.read(withHeights(listOf(null, null)))?.climb)
        // One part with heights does not stand for the track.
        assertNull(Gpx.read(withHeights(listOf(100.0, 200.0), listOf(null, 300.0)))?.climb)
        assertNull(Gpx.read(withHeights(listOf(100.0, 200.0), listOf(null, null)))?.climb)
        // A file of waypoints only has no climb, whatever its waypoints' heights.
        val waypoints = """<gpx><wpt lat="47.1" lon="8.1"><ele>400</ele></wpt><wpt lat="47.2" lon="8.2"><ele>900</ele></wpt></gpx>"""
        assertNull(assertNotNull(Gpx.read(waypoints)).climb)
    }

    @Test
    fun aPartLeftOutForOnePointLeavesTheClimb() {
        val track = assertNotNull(Gpx.read(withHeights(listOf(100.0), listOf(100.0, 160.0))))
        assertEquals(1, track.lines.size)
        assertEquals(Climb(up = 60.0, down = 0.0), track.climb)
    }

    @Test
    fun aPointInsideAPointsExtensionsGivesItNoHeight() {
        val gpx =
            """
            <gpx><trk><trkseg>
              <trkpt lat="47.1" lon="8.1"><ele>400</ele></trkpt>
              <trkpt lat="47.2" lon="8.2"><extensions><trkpt lat="1" lon="1"><ele>2000</ele></trkpt></extensions><ele>450</ele></trkpt>
            </trkseg></trk></gpx>
            """.trimIndent()
        assertEquals(Climb(up = 50.0, down = 0.0), Gpx.read(gpx)?.climb)
    }

    @Test
    fun onlyAPointsOwnFirstHeightOnEarthCounts() {
        val gpx =
            """
            <gpx><trk><trkseg>
              <trkpt lat="47.1" lon="8.1"><ele> 400 </ele><ele>9000</ele></trkpt>
              <trkpt lat="47.2" lon="8.2"><extensions><ele>2000</ele></extensions><ele>450</ele></trkpt>
              <trkpt lat="47.3" lon="8.3"><ele>99999</ele></trkpt>
              <trkpt lat="47.4" lon="8.4"><ele>high</ele></trkpt>
              <trkpt lat="91" lon="8.4"><ele>3000</ele></trkpt>
              <trkpt lat="47.5" lon="8.5"><ele>420</ele></trkpt>
            </trkseg></trk>
            <wpt lat="47.1" lon="8.1"><ele>4000</ele></wpt>
            </gpx>
            """.trimIndent()
        val track = assertNotNull(Gpx.read(gpx))
        assertEquals(5, track.lines.single().size)
        assertEquals(Climb(up = 50.0, down = 30.0), track.climb)
    }

    @Test
    fun aTracksHeightsGiveItsProfileFromStartToEnd() {
        // Two equal steps along the track, 400 m to 500 m to 600 m.
        val profile = assertNotNull(Gpx.read(withHeights(listOf(400.0, 500.0, 600.0)))?.profile)
        assertEquals(Gpx.PROFILE_SAMPLES, profile.heights.size)
        assertEquals(400.0, profile.heights.first())
        assertEquals(600.0, profile.heights.last())
        // A step with no height read takes the height between the points around it: a quarter of
        // the way (sample 25 of 100, at its middle) is 51 % of the way to the middle point.
        assertEquals(451.0, profile.heights[25], 1.0)
        assertEquals(400.0, profile.lowest)
        assertEquals(600.0, profile.highest)
    }

    @Test
    fun theProfileRunsOnAcrossTheGapBetweenParts() {
        val profile = assertNotNull(Gpx.read(withHeights(listOf(100.0, 200.0), listOf(300.0, 250.0)))?.profile)
        assertEquals(100.0, profile.heights.first())
        assertEquals(250.0, profile.heights.last())
        // Three quarters along is half way along the second part, as the gap is no length:
        // 300 -> 250 at 51 % of it.
        assertEquals(274.5, profile.heights[75], 1.0)
        assertEquals(100.0, profile.lowest)
        assertEquals(300.0, profile.highest)
    }

    @Test
    fun withoutHeightsOnEveryPartThereIsNoProfile() {
        assertNull(Gpx.read(withHeights(listOf(null, null)))?.profile)
        assertNull(Gpx.read(withHeights(listOf(100.0, 200.0), listOf(null, 300.0)))?.profile)
        // A part with heights after one without them does not bring the profile back.
        assertNull(Gpx.read(withHeights(listOf(null, 300.0), listOf(100.0, 200.0)))?.profile)
        val waypoints = """<gpx><wpt lat="47.1" lon="8.1"><ele>400</ele></wpt><wpt lat="47.2" lon="8.2"><ele>900</ele></wpt></gpx>"""
        assertNull(assertNotNull(Gpx.read(waypoints)).profile)
    }

    @Test
    fun aPointWithoutAHeightKeepsItsPlaceInTheProfile() {
        // The heights are at the first and the third point: the middle point's length still counts.
        val profile = assertNotNull(Gpx.read(withHeights(listOf(100.0, null, 300.0)))?.profile)
        assertEquals(151.0, profile.heights[25], 1.0)
        assertEquals(249.0, profile.heights[74], 1.0)
    }

    @Test
    fun eachSampleIsTheMeanOfTheHeightsInItsStep() {
        // A height every metre, as high as it is far along: the first step (0 to 9.99 m) holds 0 to 9.
        val along = (0..999).map { it.toDouble() }
        val profile = assertNotNull(Gpx.profileOf(along, along, length = 999.0))
        assertEquals(4.5, profile.heights.first(), 1e-9)
        assertEquals(994.5, profile.heights.last(), 1e-9)
        assertEquals(0.0, profile.lowest)
        assertEquals(999.0, profile.highest)
        assertNull(Gpx.profileOf(listOf(0.0), listOf(400.0), length = 10.0))
        assertNull(Gpx.profileOf(listOf(0.0, 0.0), listOf(400.0, 410.0), length = 0.0))
    }

    @Test
    fun aWaypointsDescriptionIsRead() {
        val gpx =
            """
            <gpx version="1.1"><metadata><desc>A day on the Uetliberg</desc></metadata>
            <wpt lat="47.3497" lon="8.4914"><ele>869</ele><name>Uto Kulm</name><cmt>Summit</cmt>
              <desc>  Lookout tower,
                 restaurant   with a terrace  </desc><desc>Second</desc></wpt>
            <wpt lat="47.31" lon="8.5"><name>Felsenegg</name><cmt>Cable car down to Adliswil</cmt></wpt>
            <wpt lat="47.39" lon="8.52"><desc> </desc><extensions><desc>Inner</desc></extensions></wpt>
            <trk><desc>The track's</desc><trkseg><trkpt lat="47.35" lon="8.49"/><trkpt lat="47.36" lon="8.5"/></trkseg></trk></gpx>
            """.trimIndent()
        val track = assertNotNull(Gpx.read(gpx))
        assertEquals(
            listOf(
                // The first desc, its spaces as one and its lines kept; it wins over the comment.
                Waypoint("Uto Kulm", GeoPoint(47.3497, 8.4914), "Lookout tower,\nrestaurant with a terrace"),
                // Without a desc, the comment.
                Waypoint("Felsenegg", GeoPoint(47.31, 8.5), "Cable car down to Adliswil"),
                // A blank desc is none; one in the extensions is not the waypoint's.
                Waypoint(null, GeoPoint(47.39, 8.52)),
            ),
            track.waypoints,
        )
    }

    @Test
    fun theFilesOwnCollectionsReadBack() {
        val written =
            GpxWriter.waypoints(
                "Coffee in Zürich",
                listOf(
                    GpxWaypoint("Schober", GeoPoint(47.37171, 8.54513), "Café · Napfgasse 4 <since 1875> & more", "https://example.org/"),
                ),
            )
        assertEquals(
            listOf(Waypoint("Schober", GeoPoint(47.37171, 8.54513), "Café · Napfgasse 4 <since 1875> & more")),
            Gpx.read(written)?.waypoints,
        )
    }

    @Test
    fun aSharedCollectionsOpenStreetMapPlacesReadBackAsThosePlaces() {
        val written =
            GpxWriter.waypoints(
                "Coffee in Zürich",
                listOf(GpxWaypoint("Schober", GeoPoint(47.37171, 8.54513), "Café", "https://www.openstreetmap.org/node/1234")),
            )
        assertEquals(
            listOf(Waypoint("Schober", GeoPoint(47.37171, 8.54513), "Café", OsmId(OsmType.Node, 1234))),
            Gpx.read(written)?.waypoints,
        )
    }

    @Test
    fun aWaypointsLinkToAnOpenStreetMapPlaceIsRead() {
        val gpx =
            """
            <gpx version="1.1">
            <wpt lat="47.37171" lon="8.54513"><name>Schober</name>
              <link href="https://example.org/schober"><text>Website</text></link>
              <link href="https://www.openstreetmap.org/node/1234"/><link href="https://www.openstreetmap.org/way/99"/></wpt>
            <wpt lat="47.37" lon="8.54"><link href="https://openstreetmap.org/relation/7/"/></wpt>
            <wpt lat="47.36" lon="8.53"><link href="https://example.org/"/>
              <extensions><link href="https://www.openstreetmap.org/node/5"/></extensions></wpt>
            <wpt lat="47.34" lon="8.51"><desc>See <link href="https://www.openstreetmap.org/node/6"/></desc></wpt>
            </gpx>
            """.trimIndent()
        assertEquals(
            listOf(
                // The first link that names a place; another address before it is skipped.
                OsmId(OsmType.Node, 1234),
                // Any spelling of the address.
                OsmId(OsmType.Relation, 7),
                // A link in its extensions is not the waypoint's.
                null,
                // Nor is one in its description.
                null,
            ),
            assertNotNull(Gpx.read(gpx)).waypoints.map { it.osm },
        )
    }

    @Test
    fun aGpx10WaypointsUrlToAnOpenStreetMapPlaceIsRead() {
        val gpx =
            """
            <gpx version="1.0">
            <wpt lat="47.37171" lon="8.54513"><name>Schober</name><url> https://www.openstreetmap.org/way/42 </url><urlname>OSM</urlname></wpt>
            <wpt lat="47.37" lon="8.54"><url>https://example.org/</url></wpt>
            <wpt lat="47.36" lon="8.53"><url>https://www.openstreetmap.org/node/1</wpt>
            </gpx>
            """.trimIndent()
        // An address left open ends with its waypoint.
        assertEquals(
            listOf(OsmId(OsmType.Way, 42), null, OsmId(OsmType.Node, 1)),
            assertNotNull(Gpx.read(gpx)).waypoints.map { it.osm },
        )
    }

    @Test
    fun anHtmlDescriptionReadsAsText() {
        assertEquals(
            "Hut & lake\nOpen May – Oct\nTake the <b> path",
            Gpx.waypointText("<p>Hut &amp; lake</p>\n<p>Open <b>May&nbsp;–&nbsp;Oct</b><br/>Take the &lt;b&gt; path</p>"),
        )
        assertEquals("Line one\nLine two\nLine three", Gpx.waypointText("Line one<BR>\nLine two<br class=\"x\">Line three"))
        // Text in angle brackets that is no HTML tag is kept as it is.
        assertEquals("3 < 5 and 7 > 2 <since 1875> & so on", Gpx.waypointText("3 < 5 and 7 > 2 <since 1875> &amp; so on"))
        assertEquals("Map", Gpx.waypointText("""<a href="https://example.org/?a=1&b=2">Map</a><img src="x.jpg" />"""))
        assertNull(Gpx.waypointText("<p> </p><br>"))
        // A paragraph, block or list item starts a line, also when it is never ended; ended ones add no blank line.
        assertEquals("Intro\nMore", Gpx.waypointText("Intro<p>More"))
        assertEquals("One\nTwo", Gpx.waypointText("<ul><li>One<li>Two</ul>"))
        assertEquals("One\nTwo", Gpx.waypointText("<p>One</p><p>Two</p>"))
        assertEquals("Text\nOne\nTwo", Gpx.waypointText("Text<ul><li>One</li><li class=\"x\">Two</li></ul>"))
        // A tag that only starts with one of their names (`<pre>`) starts no line.
        assertEquals("Nothing here", Gpx.waypointText("Nothing <pre>here"))
    }

    @Test
    fun anHtmlDescriptionReadsItsEntities() {
        // Named entities of Latin-1 and typography, and numeric references, decimal and hex, read as their characters.
        assertEquals(
            "Café über 5 € – “Grüezi” … ÿ × ¡",
            Gpx.waypointText(
                "<b>Caf&eacute;</b> &uuml;ber 5&nbsp;&euro; &ndash; &ldquo;Gr&#252;ezi&#x201D; &hellip; &yuml; &times; &iexcl;",
            ),
        )
        // Also in a text without tags: an app that escaped its text as HTML wrote no tag.
        assertEquals("Café du Lac’s 😀", Gpx.waypointText("Caf&#233; du Lac&#146;s &#x1F600;"))
        // One pass: an escaped entity reads as the entity, written as text.
        assertEquals("&lt; and <", Gpx.waypointText("&amp;lt; and &LT;"))
        // XML's five and `&nbsp;` read in any case, a hex reference with either x, and Windows-1252's characters by name.
        assertEquals("a & b ü ü cœur ‰", Gpx.waypointText("a &AMP; b&NBSP;&#xFC; &#XFC; c&oelig;ur &permil;"))
        // An unknown name, a control character, a code point beyond Unicode, a sign or no `;` stays as written.
        assertEquals(
            "&foo; &#7; &#x110000; &eacute &AUML; &#+65; &#x+41;",
            Gpx.waypointText("&foo; &#7; &#x110000; &eacute &AUML; &#+65; &#x+41;"),
        )
    }

    @Test
    fun anHtmlDescriptionKeepsItsLinesAndCellsApart() {
        // Table cells are apart by a space, each row a line.
        assertEquals(
            "Mon–Fri 9–17\nSat closed",
            Gpx.waypointText("<table><tr><td>Mon–Fri</td><td>9–17</td></tr><tr><th>Sat<td>closed</table>"),
        )
        // Also with each row and cell on a line of its own.
        assertEquals(
            "Mon 9–17\nSat closed",
            Gpx.waypointText(
                "<table>\n  <tr>\n    <td>Mon</td>\n    <td>9–17</td>\n  </tr>\n  <tr><td>Sat</td>\n<td>closed</td></tr>\n</table>",
            ),
        )
        // Quotes, lists, sections and rules start and end lines, as paragraphs do.
        assertEquals(
            "Intro\nA quote\nAfter\nOne\nTwo\nEnd\nBelow",
            Gpx.waypointText("Intro<blockquote>A quote</blockquote>After<ol><li>One</li><li>Two</li></ol>End<hr/>Below"),
        )
        assertEquals("Head\nBody", Gpx.waypointText("<section><h2>Head</h2><article>Body</article></section>"))
        assertEquals(
            "Term\nMeaning\nCaption\nPhoto",
            Gpx.waypointText("<dl><dt>Term<dd>Meaning</dl><figure><figcaption>Caption</figcaption>Photo</figure>"),
        )
        // A word in angle brackets that HTML's text rarely uses is no tag.
        assertEquals("Meet at <main> gate", Gpx.waypointText("Meet at <main> gate<br>"))
        // An empty paragraph adds no blank line; two line breaks still do.
        assertEquals("One\nTwo", Gpx.waypointText("One<p></p>Two"))
        assertEquals("One\nTwo", Gpx.waypointText("One<p/>Two"))
        assertEquals("One\n\nTwo", Gpx.waypointText("One<br><br>Two"))
        // Other tags of HTML's text are dropped.
        assertEquals("E = mc2, H2O", Gpx.waypointText("E = mc<sup>2</sup>, H<sub>2</sub>O"))
    }

    @Test
    fun anHtmlDescriptionWithALongRunOfSpacesReadsInTime() {
        // A pattern that starts with spaces would take minutes here: each space of the run tried again.
        val spaces = " ".repeat(200_000)
        val lines = "\n".repeat(200_000)
        val took =
            measureTime {
                assertEquals("x end", Gpx.waypointText("<b>x</b>${spaces}end"))
                assertEquals("x\n\nend", Gpx.waypointText("<b>x</b>${lines}end"))
                // The spaces and line breaks before a cell still go, however many.
                assertEquals("a b", Gpx.waypointText("<td>a</td>$spaces$lines<td>b</td>"))
            }
        assertTrue(took < 5.seconds, "read in $took")
    }

    @Test
    fun aDescriptionIsReadUpToItsLimit() {
        val gpx =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>&lt;b&gt;Start&lt;/b&gt;" +
                " ".repeat(Gpx.MAX_DESCRIPTION_READ) + "Past the limit</desc></wpt></gpx>"
        val track = assertNotNull(Gpx.read(gpx))
        assertEquals("Start", track.waypoints.single().description)
    }

    @Test
    fun aDescriptionCutAtItsReadLimitKeepsTagsWhole() {
        val pairs = (Gpx.MAX_DESCRIPTION_READ - 14) / 13
        val markup = "<span></span>".repeat(pairs)
        val pad = Gpx.MAX_DESCRIPTION_READ - markup.length - "Start".length

        // An opening HTML tag that does not fit whole at the 64,000-char cap is not split into "<sp".
        val openCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                markup + "Start" + "a".repeat(pad - 2) + "<span><b>After</b></span></desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 2), assertNotNull(Gpx.read(openCut)).waypoints.single().description)

        // A closing HTML tag that does not fit whole at the cap is not split into "</s".
        val closeCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                markup + "Start" + "a".repeat(pad - 9) + "<span></span>" + "</desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 9), assertNotNull(Gpx.read(closeCut)).waypoints.single().description)

        // A skipped tag stops reading further text/CDATA after it so a `<br>` or `<span>` cannot be bypassed.
        val afterSkippedTag =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                markup + "Start" + "a".repeat(pad - 2) + "<br><![CDATA[After]]></desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 2), assertNotNull(Gpx.read(afterSkippedTag)).waypoints.single().description)

        // A non-HTML tag that is ignored by the reader does not trip the cap.
        val nonHtmlTag =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                markup + "Start" + "a".repeat(pad - 2) + "<custom>ok</custom></desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 2) + "ok", assertNotNull(Gpx.read(nonHtmlTag)).waypoints.single().description)
    }

    @Test
    fun aDescriptionCutAtItsReadLimitDropsATrailingHighSurrogate() {
        val pairs = (Gpx.MAX_DESCRIPTION_READ - 14) / 13
        val markup = "<span></span>".repeat(pairs)
        val pad = Gpx.MAX_DESCRIPTION_READ - markup.length - "Start".length
        val emoji = "\uD83D\uDE00"

        // An emoji that fits whole right up to the cap is kept.
        val exactEmoji =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                markup + "Start" + "a".repeat(pad - 2) + emoji + "After</desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 2) + emoji, assertNotNull(Gpx.read(exactEmoji)).waypoints.single().description)

        // A surrogate pair at the cap drops its high surrogate instead of leaving a lone surrogate.
        val splitInChunk =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                markup + "Start" + "a".repeat(pad - 1) + emoji + "After</desc></wpt></gpx>"
        val splitDesc = assertNotNull(assertNotNull(Gpx.read(splitInChunk)).waypoints.single().description)
        assertEquals("Start" + "a".repeat(pad - 1), splitDesc)
        assertTrue(splitDesc.none { it.isSurrogate() }, splitDesc.takeLast(4))

        // Dropping an emoji that hits the cap also stops later chunks from slipping into the remaining character.
        val splitAcrossChunks =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                markup + "Start" + "a".repeat(pad - 1) + "<![CDATA[$emoji]]><![CDATA[After]]></desc></wpt></gpx>"
        val chunkDesc = assertNotNull(assertNotNull(Gpx.read(splitAcrossChunks)).waypoints.single().description)
        assertEquals("Start" + "a".repeat(pad - 1), chunkDesc)
        assertTrue(chunkDesc.none { it.isSurrogate() }, chunkDesc.takeLast(4))
    }

    @Test
    fun aDescriptionCutAtItsReadLimitDropsIncompleteEscapedAndCdataTags() {
        val pairs = (Gpx.MAX_DESCRIPTION_READ - 30) / 13
        val escapedMarkup = "&lt;span&gt;&lt;/span&gt;".repeat(pairs)
        val rawMarkup = "<span></span>".repeat(pairs)
        val pad = Gpx.MAX_DESCRIPTION_READ - rawMarkup.length - "Start".length
        val expected = "Start" + "a".repeat(pad - 2)

        // Escaped opening tag cut inside `<span class="x">`.
        val escapedOpenCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                escapedMarkup + "Start" + "a".repeat(pad - 2) +
                "&lt;span class=\"x\"&gt;&lt;b&gt;After&lt;/b&gt;&lt;/span&gt;</desc></wpt></gpx>"
        assertEquals(expected, assertNotNull(Gpx.read(escapedOpenCut)).waypoints.single().description)

        // Escaped closing tag cut inside `</span>`.
        val escapedCloseCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                escapedMarkup + "Start" + "a".repeat(pad - 2) + "&lt;/span&gt;After</desc></wpt></gpx>"
        assertEquals(expected, assertNotNull(Gpx.read(escapedCloseCut)).waypoints.single().description)

        // Escaped `<` alone right at the cap.
        val escapedBareOpenCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                escapedMarkup + "Start" + "a".repeat(pad - 1) + "&lt;span&gt;After&lt;/span&gt;</desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 1), assertNotNull(Gpx.read(escapedBareOpenCut)).waypoints.single().description)

        // CDATA HTML cut inside `<span class="x">`.
        val cdataOpenCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc><![CDATA[" +
                rawMarkup + "Start" + "a".repeat(pad - 2) + "<span class=\"x\"><b>After</b></span>]]></desc></wpt></gpx>"
        assertEquals(expected, assertNotNull(Gpx.read(cdataOpenCut)).waypoints.single().description)

        // Attributes, closing-tag whitespace, and trailing `/` at the cap.
        val attrCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                escapedMarkup + "Start" + "a".repeat(pad - 10) +
                "&lt;span class=\"x\"&gt;After&lt;/span&gt;</desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 10), assertNotNull(Gpx.read(attrCut)).waypoints.single().description)

        val closeSpaceCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                escapedMarkup + "Start" + "a".repeat(pad - 7) +
                "&lt;/span &gt;After</desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 7), assertNotNull(Gpx.read(closeSpaceCut)).waypoints.single().description)

        val selfCloseSlashCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                escapedMarkup + "Start" + "a".repeat(pad - 4) +
                "&lt;br/&gt;After</desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 4), assertNotNull(Gpx.read(selfCloseSlashCut)).waypoints.single().description)

        // Multi-chunk `<` across XML comment and `room == 0` after raw HTML tags.
        val multiChunkCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                escapedMarkup + "Start" + "a".repeat(pad - 2) +
                "&lt;<!-- comment -->span&gt;After</desc></wpt></gpx>"
        assertEquals(expected, assertNotNull(Gpx.read(multiChunkCut)).waypoints.single().description)

        val exactFull = "<b/>".repeat(Gpx.MAX_DESCRIPTION_READ / 4)
        val roomZeroCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc>" +
                exactFull + "&lt;span&gt;After</desc></wpt></gpx>"
        assertNull(assertNotNull(Gpx.read(roomZeroCut)).waypoints.single().description)

        // A literal `<` comparison, `<s/n`, or non-HTML angle bracket at the cap stays intact.
        val comparisonAtCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc><![CDATA[" +
                rawMarkup + "Start" + "a".repeat(pad - 5) + "3 < 500]]></desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 5) + "3 < 5", assertNotNull(Gpx.read(comparisonAtCut)).waypoints.single().description)

        val slashAfterNameAtCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc><![CDATA[" +
                rawMarkup + "Start" + "a".repeat(pad - 4) + "<s/n>extra]]></desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 4) + "<s/n", assertNotNull(Gpx.read(slashAfterNameAtCut)).waypoints.single().description)

        val nonHtmlAtCut =
            "<gpx><wpt lat=\"47.1\" lon=\"8.1\"><name>Hut</name><desc><![CDATA[" +
                rawMarkup + "Start" + "a".repeat(pad - 6) + "<since 1875>]]></desc></wpt></gpx>"
        assertEquals("Start" + "a".repeat(pad - 6) + "<since", assertNotNull(Gpx.read(nonHtmlAtCut)).waypoints.single().description)
    }

    @Test
    fun anEmptyParagraphWrittenAsMarkupAddsNoBlankLine() {
        val gpx =
            """
            <gpx><wpt lat="47.1" lon="8.1"><name>Hut</name><desc>One<p/>Two<p></p>Three<sup>rd</sup></desc></wpt></gpx>
            """.trimIndent()
        assertEquals("One\nTwo\nThreerd", assertNotNull(Gpx.read(gpx)).waypoints.single().description)
    }

    @Test
    fun aDescriptionWrittenAsMarkupReadsAsItsHtml() {
        // Not valid XML: some apps write a description's HTML as it is, with tags they never close.
        val gpx =
            """
            <gpx><wpt lat="47.1" lon="8.1"><name>Hut</name><desc>Hut &amp; lake<br>Open <b>May</b><br>Bring cash</desc></wpt>
            <wpt lat="47.2" lon="8.2"><name>Lake</name><desc>Swim<br/>here</b> or<foo>there</desc></wpt>
            <wpt lat="47.3" lon="8.3"><name>Peak</name><desc><desc>Inner</desc> and outer</desc></wpt></gpx>
            """.trimIndent()
        assertEquals(
            listOf(
                // Its line breaks end lines, its other tags are dropped, and the waypoints after it are read.
                Waypoint("Hut", GeoPoint(47.1, 8.1), "Hut & lake\nOpen May\nBring cash"),
                // An end tag with nothing of its name open, and an element that is no HTML, add nothing but their text.
                Waypoint("Lake", GeoPoint(47.2, 8.2), "Swim\nhere orthere"),
                // A description inside the description does not end it.
                Waypoint("Peak", GeoPoint(47.3, 8.3), "Inner and outer"),
            ),
            Gpx.read(gpx)?.waypoints,
        )
    }

    @Test
    fun anElementLeftOpenEndsWithTheOneAroundIt() {
        val gpx =
            """
            <gpx><wpt lat="47.0" lon="8.0"><name>Start<cmt>Here</wpt>
            <trk><desc>Up<br>and back</desc><trkseg>
              <trkpt lat="47.1" lon="8.1"><ele>400</trkpt>
              <trkpt lat="47.2" lon="8.2"><ele>450</ele></time></trkpt>
            </trkseg></trk>
            <wpt lat="47.3" lon="8.3"><name>End</name></wpt></gpx>
            """.trimIndent()
        val track = assertNotNull(Gpx.read(gpx))
        // A `<br>` left open in the track's description and an `ele` with no end lose no point, and a stray
        // end tag closes nothing.
        assertEquals(Climb(up = 50.0, down = 0.0), track.climb)
        assertEquals(listOf(GeoPoint(47.1, 8.1), GeoPoint(47.2, 8.2)), track.lines.single())
        // A name left open takes the text up to its waypoint's end, and the waypoint after it is read.
        assertEquals(listOf("StartHere", "End"), track.waypoints.map { it.name })
    }

    @Test
    fun anEndTagInAnotherCaseEndsItsElement() {
        // Not valid XML: some writers close an element in another case than they opened it.
        val gpx =
            """
            <gpx><wpt lat="47.0" lon="8.0"><name>Start</NAME></WPT>
            <wpt lat="47.1" lon="8.1"><name>Hut</name><desc>Open <B>May</b><br>Cash</desc></wpt>
            <trk><trkseg>
              <trkpt lat="47.1" lon="8.1"><ele>400</ELE></TrkPt>
              <trkpt lat="47.2" lon="8.2"><ele>450</ele></trkpt>
            </TRKSEG></trk>
            <wpt lat="47.3" lon="8.3"><name>End</name></wpt></gpx>
            """.trimIndent()
        val track = assertNotNull(Gpx.read(gpx))
        // The points and waypoints after each such end tag are read where they are, not inside it.
        assertEquals(listOf(GeoPoint(47.1, 8.1), GeoPoint(47.2, 8.2)), track.lines.single())
        assertEquals(Climb(up = 50.0, down = 0.0), track.climb)
        assertEquals(listOf("Start", "Hut", "End"), track.waypoints.map { it.name })
        assertEquals("Open May\nCash", track.waypoints[1].description)
    }

    @Test
    fun anEndTagEndsTheElementOfItsExactNameFirst() {
        // `</trkpt>` ends the `trkpt` it names, with the `TRKPT` left open in it, so the next point is the line's.
        val gpx =
            """
            <gpx><trk><trkseg>
              <trkpt lat="47.1" lon="8.1"><TRKPT></trkpt>
              <trkpt lat="47.2" lon="8.2"></trkpt>
            </trkseg></trk></gpx>
            """.trimIndent()
        assertEquals(listOf(GeoPoint(47.1, 8.1), GeoPoint(47.2, 8.2)), assertNotNull(Gpx.read(gpx)).lines.single())
    }

    @Test
    fun aDescriptionKeepsOneBlankLineBetweenParagraphs() {
        assertEquals("First\n\nSecond", Gpx.waypointText("\n First \n\n\n\t\nSecond \n\n"))
    }

    @Test
    fun aLongDescriptionIsCutAtAWord() {
        val long = "word ".repeat(1_000)
        val cut = assertNotNull(Gpx.waypointText(long))
        assertTrue(cut.length <= Gpx.MAX_DESCRIPTION + 1, "length ${cut.length}")
        assertTrue(cut.endsWith("word…"), cut.takeLast(10))
        // Without a space in its second half, it is cut where it reaches the limit.
        val unbroken = assertNotNull(Gpx.waypointText("x".repeat(3_000)))
        assertEquals("x".repeat(Gpx.MAX_DESCRIPTION) + "…", unbroken)
        // A word that ends right at the limit stays.
        val atLimit = "z".repeat(Gpx.MAX_DESCRIPTION - 5) + " last more"
        assertEquals("z".repeat(Gpx.MAX_DESCRIPTION - 5) + " last…", Gpx.waypointText(atLimit))
        // A cut with no space near it does not split an emoji.
        val emoji = assertNotNull(Gpx.waypointText("a\uD83D\uDE00".repeat(1_000)))
        assertTrue(!emoji.dropLast(1).last().isHighSurrogate(), emoji.takeLast(3))
        // Nor a sequence of emoji joined into one.
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val joined = assertNotNull(Gpx.waypointText("a".repeat(Gpx.MAX_DESCRIPTION - 3) + family + "b"))
        assertEquals("a".repeat(Gpx.MAX_DESCRIPTION - 3) + "…", joined)
        // A text of the limit is kept whole.
        assertEquals("y".repeat(Gpx.MAX_DESCRIPTION), Gpx.waypointText("y".repeat(Gpx.MAX_DESCRIPTION)))
    }

    @Test
    fun readsTheFilesOwnCopyrightFromItsMetadataOnly() {
        fun gpx(metadata: String) =
            """<gpx version="1.1"><metadata>$metadata</metadata><trk><trkseg>
              <trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/>
            </trkseg></trk></gpx>"""

        // Author, year and licence as GPX 1.1 sets them; entities and spaces read as text.
        assertEquals(
            GpxCopyright(author = "Komoot & friends", license = "https://creativecommons.org/licenses/by/4.0/", year = "2026"),
            Gpx
                .read(
                    gpx(
                        """<copyright author=" Komoot &amp; friends "><year> 2026 </year>
                    <license>https://creativecommons.org/licenses/by/4.0/</license></copyright>""",
                    ),
                )?.copyright,
        )
        // Licence and year are optional; only the first copyright counts.
        assertEquals(
            GpxCopyright(author = "OpenStreetMap contributors", license = null),
            Gpx
                .read(
                    gpx("""<copyright author="OpenStreetMap contributors"/><copyright author="Other"><license>x</license></copyright>"""),
                )?.copyright,
        )
        // A part nested deeper than right in the copyright is not its own.
        assertEquals(
            GpxCopyright(author = "A", license = "odbl"),
            Gpx
                .read(
                    gpx(
                        """<copyright author="A"><extensions><license>other</license><year>1999</year></extensions><license>odbl</license></copyright>""",
                    ),
                )?.copyright,
        )
        // One without an author names nobody: the next that names one counts.
        assertEquals(
            GpxCopyright(author = "B", license = null),
            Gpx.read(gpx("""<copyright><license>x</license></copyright><copyright author="B"/>"""))?.copyright,
        )
        // No author names nobody; a copyright outside the metadata is another thing's.
        assertNull(Gpx.read(gpx("""<copyright><license>odbl</license></copyright>"""))?.copyright)
        assertNull(Gpx.read(gpx("""<extensions><copyright author="X"/></extensions>"""))?.copyright)
        assertNull(
            Gpx
                .read(
                    """<gpx version="1.1"><trk><extensions><copyright author="X"/></extensions><trkseg>
                  <trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk></gpx>""",
                )?.copyright,
        )
        assertNull(Gpx.read(recorded)?.copyright)
    }

    @Test
    fun copyrightIgnoresTextOfElementsNestedInsideYearOrLicense() {
        fun gpx(metadata: String) =
            """<gpx version="1.1"><metadata>$metadata</metadata><trk><trkseg>
              <trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/>
            </trkseg></trk></gpx>"""

        // Nested elements inside <license> or <year> must not leak text into the outer element.
        assertEquals(
            GpxCopyright(author = "A", license = "odbl", year = null),
            Gpx
                .read(
                    gpx("""<copyright author="A"><license><extensions><year>1999</year></extensions>odbl</license></copyright>"""),
                )?.copyright,
        )
        assertEquals(
            GpxCopyright(author = "A", license = "odbl", year = "2025"),
            Gpx
                .read(
                    gpx(
                        """<copyright author="A"><year><extensions><x>19</x></extensions>2025</year><license><extensions><license>other</license></extensions>odbl</license></copyright>""",
                    ),
                )?.copyright,
        )
        assertEquals(
            GpxCopyright(author = "A", license = null, year = null),
            Gpx
                .read(
                    gpx("""<copyright author="A"><license><extensions>nested-only</license></copyright>"""),
                )?.copyright,
        )
    }

    @Test
    fun copyrightValidatesAuthorYearAndLicenseOnReadAndWrite() {
        fun gpx(metadata: String) =
            """<gpx version="1.1"><metadata>$metadata</metadata><trk><trkseg>
              <trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/>
            </trkseg></trk></gpx>"""

        // Invalid GPX 1.1 year/license values and control-only authors are dropped on read.
        assertEquals(
            GpxCopyright(author = "A", license = null, year = null),
            Gpx.read(gpx("""<copyright author="A"><year>abc</year><license>not a uri</license></copyright>"""))?.copyright,
        )
        assertEquals(
            GpxCopyright(author = "A", license = null, year = null),
            Gpx.read(gpx("""<copyright author="A"><year>0000</year><license>javascript:alert(1)</license></copyright>"""))?.copyright,
        )
        assertEquals(
            GpxCopyright(author = "A", license = null, year = null),
            Gpx
                .read(
                    gpx(
                        """<copyright author="A"><year>2025-01</year>""" +
                            """<license>https://example.org/%ZZ</license></copyright>""",
                    ),
                )?.copyright,
        )
        assertEquals(
            GpxCopyright(author = "A", license = null, year = null),
            Gpx.read(gpx("""<copyright author="A"><year>-0000</year><license>https:///odbl</license></copyright>"""))?.copyright,
        )
        assertEquals(
            GpxCopyright(author = "A", license = "https://example.org/lic?a=1&b=2", year = "2025+02:00"),
            Gpx
                .read(
                    gpx(
                        """<copyright author="A"><year>2025+02:00</year>""" +
                            """<license>https://example.org/lic?a=1&amp;b=2</license></copyright>""",
                    ),
                )?.copyright,
        )
        assertEquals(
            GpxCopyright(author = "A", license = "https://[::1]/odbl", year = "-0044"),
            Gpx.read(gpx("""<copyright author="A"><year>-0044</year><license>https://[::1]/odbl</license></copyright>"""))?.copyright,
        )
        assertEquals(
            GpxCopyright(author = "B", license = null, year = "2025"),
            Gpx.read(gpx("""<copyright author="&#7;"/><copyright author="B"><year>2025</year></copyright>"""))?.copyright,
        )

        // GpxWriter and cut shares never write invalid or blank GPX 1.1 copyright fields back.
        val writtenBad =
            GpxWriter.track(
                "Hike",
                listOf(GeoPoint(47.1, 8.1), GeoPoint(47.2, 8.2)),
                copyright = GpxCopyright(author = "A", license = "not a uri", year = "abc"),
            )
        assertTrue("<copyright author=\"A\">" in writtenBad)
        assertTrue("<year>" !in writtenBad)
        assertTrue("<license>" !in writtenBad)

        val writtenBlankAuthor =
            GpxWriter.track(
                "Hike",
                listOf(GeoPoint(47.1, 8.1), GeoPoint(47.2, 8.2)),
                copyright = GpxCopyright(author = "\u0007 ", license = "odbl", year = "2025"),
            )
        assertTrue("<copyright" !in writtenBlankAuthor)

        val craftedShare =
            """
            <gpx version="1.1">
              <metadata><copyright author="A"><year>abc</year><license>all rights reserved</license></copyright></metadata>
              <trk><trkseg><trkpt lat="47.3700" lon="8.5400"/><trkpt lat="47.3745" lon="8.5400"/><trkpt lat="47.3790" lon="8.5400"/></trkseg></trk>
            </gpx>
            """.trimIndent()
        val cutCrafted = assertNotNull(trimGpxForShare(craftedShare, "Hike", trimEnds = true))
        assertTrue("<year>" !in cutCrafted)
        assertTrue("<license>" !in cutCrafted)
        assertEquals(GpxCopyright(author = "A", license = null, year = null), Gpx.read(cutCrafted)?.copyright)
    }

    @Test
    fun elementsAfterRootCloseDoNotSupplyFileMetadataOrNonGpxTracks() {
        val trailingForeign =
            """
            <gpx version="1.1"><trk><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk></gpx>
            <x><metadata><name>Evil</name><copyright author="Evil"/></metadata><trk><trkseg><trkpt lat="1" lon="1"/><trkpt lat="2" lon="2"/></trkseg></trk></x>
            """.trimIndent()
        val parsedForeign = assertNotNull(Gpx.read(trailingForeign))
        assertNull(parsedForeign.name)
        assertNull(parsedForeign.copyright)
        assertEquals(1, parsedForeign.lines.size)

        val trailingSecondGpxMeta =
            """
            <gpx version="1.1"><trk><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk></gpx>
            <gpx version="1.1"><metadata><name>Second</name><copyright author="Second"/></metadata><wpt lat="47.5" lon="8.5"><name>Late</name></wpt><trk><trkseg><trkpt lat="3" lon="3"/><trkpt lat="4" lon="4"/></trkseg></trk></gpx>
            """.trimIndent()
        val parsedSecondGpx = assertNotNull(Gpx.read(trailingSecondGpxMeta))
        assertNull(parsedSecondGpx.name)
        assertNull(parsedSecondGpx.copyright)
        assertTrue(parsedSecondGpx.waypoints.isEmpty())
        assertEquals(2, parsedSecondGpx.lines.size)
        val titledSecondGpx = assertNotNull(trimGpxForShare(trailingSecondGpxMeta, "First Root", trimEnds = false))
        assertEquals("First Root", Gpx.read(titledSecondGpx)?.name)

        // A self-closing root <gpx/> stops file metadata and waypoints immediately.
        assertNull(
            Gpx.read("""<gpx version="1.1"/><x><metadata><copyright author="Evil"/></metadata><wpt lat="47.1" lon="8.1"/></x>"""),
        )
    }

    @Test
    fun cutShareKeepsTheFilesOwnCopyrightUnlessOneIsGiven() {
        val credited =
            """
            <gpx version="1.1">
              <metadata>
                <name>Hike</name>
                <copyright author="Trail Club"><year>2025</year><license>https://creativecommons.org/licenses/by/4.0/</license></copyright>
              </metadata>
              <trk><trkseg>
                <trkpt lat="47.3700" lon="8.5400"/><trkpt lat="47.3745" lon="8.5400"/><trkpt lat="47.3790" lon="8.5400"/>
              </trkseg></trk>
            </gpx>
            """.trimIndent()
        val cut = assertNotNull(trimGpxForShare(credited, "Hike", trimEnds = true))
        assertEquals(
            GpxCopyright(author = "Trail Club", license = "https://creativecommons.org/licenses/by/4.0/", year = "2025"),
            Gpx.read(cut)?.copyright,
        )
        assertTrue(
            "<copyright author=\"Trail Club\">\n      <year>2025</year>\n" +
                "      <license>https://creativecommons.org/licenses/by/4.0/</license>\n    </copyright>" in cut,
        )
        // A credit handed in wins over the file's.
        val given = assertNotNull(trimGpxForShare(credited, "Hike", trimEnds = true, copyright = GpxWriter.OpenStreetMap))
        assertEquals(GpxWriter.OpenStreetMap, Gpx.read(given)?.copyright)
        assertEquals(1, Regex("<copyright").findAll(given).count())
    }

    @Test
    fun uncutShareWritesTitleOnlyWhenGpxHasNoNameAndPreservesEverythingElse() {
        val withMetaName =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1"><metadata><name>Original</name></metadata><trk><trkseg>
              <trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/>
            </trkseg></trk></gpx>
            """.trimIndent()
        assertEquals(withMetaName, trimGpxForShare(withMetaName, "Different Title", trimEnds = false))

        val withRteName =
            """<gpx version="1.1"><rte><name>Cycle Loop</name><rtept lat="47.1" lon="8.1"/><rtept lat="47.2" lon="8.2"/></rte></gpx>"""
        assertEquals(withRteName, trimGpxForShare(withRteName, "Different Title", trimEnds = false))

        val withGpx10Name =
            """<gpx version="1.0"><name>Legacy</name><trk><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk></gpx>"""
        assertEquals(withGpx10Name, trimGpxForShare(withGpx10Name, "Different Title", trimEnds = false))

        // Existing metadata with copyright + extensions + timestamps keeps every byte outside the inserted <name>.
        val unnamedWithMeta =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="A > B">
              <!-- <metadata> comment -->
              <metadata>
                <copyright author="OpenStreetMap contributors"><license>odbl</license></copyright>
              </metadata>
              <trk><trkseg>
                <trkpt lat="47.1" lon="8.1"><ele>410</ele><time>2026-12-27T08:00:00Z</time><extensions><hr>140</hr></extensions></trkpt>
                <trkpt lat="47.2" lon="8.2"><ele>420</ele><time>2026-12-27T08:05:00Z</time></trkpt>
              </trkseg></trk>
            </gpx>
            """.trimIndent()
        val namedMeta = assertNotNull(trimGpxForShare(unnamedWithMeta, "A & B <1> \"2\" '3'\u0007", trimEnds = false))
        assertEquals("A & B <1> \"2\" '3'", Gpx.read(namedMeta)?.name)
        assertTrue("<name>A &amp; B &lt;1&gt; &quot;2&quot; &apos;3&apos;</name>" in namedMeta)
        assertTrue("<extensions><hr>140</hr></extensions>" in namedMeta)
        assertTrue("<time>2026-12-27T08:00:00Z</time>" in namedMeta)
        assertTrue(namedMeta.indexOf("<name>") < namedMeta.indexOf("<copyright"))

        // Self-closing <metadata/> with attributes and slash inside an attribute value expands cleanly.
        val selfClosingMeta =
            """
            <gpx version="1.1">
              <metadata id="x/y"/>
              <trk><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk>
            </gpx>
            """.trimIndent()
        val expanded = assertNotNull(trimGpxForShare(selfClosingMeta, "Expanded", trimEnds = false))
        assertEquals("Expanded", Gpx.read(expanded)?.name)
        assertTrue("<metadata id=\"x/y\">" in expanded)
        assertTrue("</metadata>" in expanded)

        // Empty <metadata><name/></metadata> and <metadata><name>  </name></metadata> replace in place without duplicates.
        val emptyNameTag =
            """<gpx version="1.1"><metadata><name/><desc>Notes</desc></metadata><trk><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk></gpx>"""
        val replacedSelfClosing = assertNotNull(trimGpxForShare(emptyNameTag, "Filled", trimEnds = false))
        assertEquals("Filled", Gpx.read(replacedSelfClosing)?.name)
        assertEquals(1, Regex("<name>").findAll(replacedSelfClosing).count())
        assertTrue("<desc>Notes</desc>" in replacedSelfClosing)

        val whitespaceNameTag =
            """<gpx version="1.1"><metadata><name>   </name></metadata><trk><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk></gpx>"""
        val replacedBlank = assertNotNull(trimGpxForShare(whitespaceNameTag, "Filled", trimEnds = false))
        assertEquals("Filled", Gpx.read(replacedBlank)?.name)
        assertEquals(1, Regex("<name>").findAll(replacedBlank).count())

        // Nested <extensions><metadata> is ignored; GPX 1.1 gets <metadata><name> before <trk>.
        val nestedMeta =
            """
            <gpx version="1.1">
              <trk><extensions><metadata/></extensions><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk>
            </gpx>
            """.trimIndent()
        val withRootMeta = assertNotNull(trimGpxForShare(nestedMeta, "Root Meta", trimEnds = false))
        assertEquals("Root Meta", Gpx.read(withRootMeta)?.name)
        assertTrue(withRootMeta.indexOf("<metadata>") < withRootMeta.indexOf("<trk>"))

        // GPX 1.0 gets <name> directly under <gpx>, without <metadata>.
        val gpx10 =
            """
            <gpx version="1.0">
              <trk><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk>
            </gpx>
            """.trimIndent()
        val namedGpx10 = assertNotNull(trimGpxForShare(gpx10, "Old Format", trimEnds = false))
        assertEquals("Old Format", Gpx.read(namedGpx10)?.name)
        assertTrue("<metadata>" !in namedGpx10)

        // Namespaced GPX keeps the namespace prefix on inserted elements.
        val prefixed =
            """<gpx:gpx xmlns:gpx="http://www.topografix.com/GPX/1/1"><gpx:trk><gpx:trkseg><gpx:trkpt lat="47.1" lon="8.1"/><gpx:trkpt lat="47.2" lon="8.2"/></gpx:trkseg></gpx:trk></gpx:gpx>"""
        val namedPrefixed = assertNotNull(trimGpxForShare(prefixed, "Prefixed", trimEnds = false))
        assertEquals("Prefixed", Gpx.read(namedPrefixed)?.name)
        assertTrue("<gpx:metadata><gpx:name>Prefixed</gpx:name></gpx:metadata>" in namedPrefixed)

        // Prefixed GPX 1.0 without version="1.0" inserts <gpx:name> directly under <gpx:gpx>, never <gpx:metadata>.
        val prefixedGpx10 =
            """<gpx:gpx xmlns:gpx="http://www.topografix.com/GPX/1/0"><gpx:trk><gpx:trkseg><gpx:trkpt lat="47.1" lon="8.1"/><gpx:trkpt lat="47.2" lon="8.2"/></gpx:trkseg></gpx:trk></gpx:gpx>"""
        val namedPrefixed10 = assertNotNull(trimGpxForShare(prefixedGpx10, "Old Prefixed", trimEnds = false))
        assertEquals("Old Prefixed", Gpx.read(namedPrefixed10)?.name)
        assertTrue("<gpx:metadata>" !in namedPrefixed10)
        assertTrue("<gpx:gpx xmlns:gpx=\"http://www.topografix.com/GPX/1/0\"><gpx:name>Old Prefixed</gpx:name>" in namedPrefixed10)

        // Trailing tags or a second <gpx> after </gpx> do not stop or overwrite root title insertion.
        val withTrailingTag =
            """<gpx version="1.1"><trk><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk></gpx><extra/>"""
        val namedWithTrailing = assertNotNull(trimGpxForShare(withTrailingTag, "Trailing", trimEnds = false))
        assertEquals("Trailing", Gpx.read(namedWithTrailing)?.name)
        assertTrue(namedWithTrailing.startsWith("<gpx version=\"1.1\"><metadata><name>Trailing</name></metadata>"))

        val withSecondGpx =
            """<gpx version="1.1"><trk><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk></gpx><gpx version="1.1"><metadata/></gpx>"""
        val namedWithSecond = assertNotNull(trimGpxForShare(withSecondGpx, "First Root", trimEnds = false))
        assertEquals("First Root", Gpx.read(namedWithSecond)?.name)
        assertTrue(namedWithSecond.startsWith("<gpx version=\"1.1\"><metadata><name>First Root</name></metadata>"))

        // Case-insensitive close on blank <name> replaces in place; unclosed <name> inserts cleanly after <metadata>.
        val caseMismatchBlank =
            """<gpx version="1.1"><metadata><name>  </NAME></metadata><trk><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk></gpx>"""
        val replacedCaseMismatch = assertNotNull(trimGpxForShare(caseMismatchBlank, "Matched", trimEnds = false))
        assertEquals("Matched", Gpx.read(replacedCaseMismatch)?.name)
        assertEquals(1, Regex("<name>", RegexOption.IGNORE_CASE).findAll(replacedCaseMismatch).count())

        val unclosedBlank =
            """<gpx version="1.1"><metadata><name>  </metadata><trk><trkseg><trkpt lat="47.1" lon="8.1"/><trkpt lat="47.2" lon="8.2"/></trkseg></trk></gpx>"""
        val insertedBeforeUnclosed = assertNotNull(trimGpxForShare(unclosedBlank, "Unclosed", trimEnds = false))
        assertEquals("Unclosed", Gpx.read(insertedBeforeUnclosed)?.name)

        // Blank, control-only title, or non-GPX input returns rawGpx unchanged.
        assertEquals(unnamedWithMeta, trimGpxForShare(unnamedWithMeta, "   ", trimEnds = false))
        assertEquals(unnamedWithMeta, trimGpxForShare(unnamedWithMeta, "\u0007", trimEnds = false))
        assertEquals("not gpx", trimGpxForShare("not gpx", "Title", trimEnds = false))
    }
}
