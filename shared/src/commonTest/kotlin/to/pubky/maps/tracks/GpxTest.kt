package to.pubky.maps.tracks

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
    fun aFileWithOnlyWaypointsOrOnePointHasNoTrack() {
        assertNull(Gpx.read("""<gpx><wpt lat="1" lon="1"/><wpt lat="2" lon="2"/></gpx>"""))
        assertNull(Gpx.read("""<gpx><trk><trkseg><trkpt lat="1" lon="1"/></trkseg></trk></gpx>"""))
        assertNull(Gpx.read("""<gpx></gpx>"""))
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
}
