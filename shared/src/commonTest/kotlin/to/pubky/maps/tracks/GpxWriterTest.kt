package to.pubky.maps.tracks

import to.pubky.maps.links.GeoPoint
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GpxWriterTest {
    private val line =
        listOf(
            GeoPoint(47.376887, 8.541694),
            GeoPoint(47.3702, 8.5486),
            GeoPoint(-33.8688197, 151.2092955),
            GeoPoint(0.0, -0.0000004),
        )

    @Test
    fun aWrittenTrackReadsBackWithItsNameAndPointsInOrder() {
        val text = GpxWriter.track("To Kunsthaus by car", line, GpxWriter.OpenStreetMap)
        val track = assertNotNull(Gpx.read(text))
        assertEquals("To Kunsthaus by car", track.name)
        assertEquals(1, track.lines.size)
        val read = track.lines.single()
        assertEquals(line.size, read.size)
        line.zip(read).forEach { (written, back) ->
            assertTrue(abs(written.lat - back.lat) <= 5e-7 && abs(written.lon - back.lon) <= 5e-7, "$written read as $back")
        }
    }

    @Test
    fun theFileIsGpx11WithOpenStreetMapsCreditAndOneTrack() {
        val text = GpxWriter.track("To Kunsthaus by car", line, GpxWriter.OpenStreetMap)
        assertTrue(text.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"Pubky Maps\""))
        assertTrue("xmlns=\"http://www.topografix.com/GPX/1/1\"" in text)
        val copyright = "<copyright author=\"OpenStreetMap contributors\">\n      <license>https://opendatacommons.org/licenses/odbl/"
        assertTrue(copyright in text)
        // GPX 1.1 puts metadata before the tracks, and the name first in each.
        assertTrue(text.indexOf("<metadata>") < text.indexOf("<trk>"))
        assertEquals(1, Regex("<trk>").findAll(text).count())
        assertEquals(0, Regex("<rte>|<wpt").findAll(text).count())
        assertTrue("<trkpt lat=\"47.376887\" lon=\"8.541694\"/>" in text)
        assertTrue(text.trimEnd().endsWith("</gpx>"))
    }

    @Test
    fun aNameIsEscapedAndLosesTheCharactersXmlHasNoPlaceFor() {
        val text = GpxWriter.track("To Café <Bar> & \"Grill\" 'n' more\u0007", line)
        assertTrue("<name>To Café &lt;Bar&gt; &amp; &quot;Grill&quot; &apos;n&apos; more</name>" in text)
        assertEquals("To Café <Bar> & \"Grill\" 'n' more", Gpx.read(text)?.name)
    }

    @Test
    fun coordinatesHaveSixDecimalsAtMostAndNoExponent() {
        assertEquals("47.376887", GpxWriter.degrees(47.3768871234))
        assertEquals("8.5", GpxWriter.degrees(8.5))
        assertEquals("8", GpxWriter.degrees(8.0))
        assertEquals("-0.5", GpxWriter.degrees(-0.5))
        assertEquals("-33.86882", GpxWriter.degrees(-33.8688197))
        assertEquals("0.0001", GpxWriter.degrees(0.0001))
        assertEquals("-0.000001", GpxWriter.degrees(-0.000001))
        // Below half a millionth it is 0, not "-0".
        assertEquals("0", GpxWriter.degrees(-0.0000004))
        assertEquals("-180", GpxWriter.degrees(-180.0))
    }

    @Test
    fun aFileNameKeepsTheNameWithoutWhatFileSystemsRefuse() {
        assertEquals("To Kunsthaus by car.gpx", gpxFileName("To Kunsthaus by car"))
        assertEquals("To Zürich HB-Gleis 7- by bike.gpx", gpxFileName("To Zürich HB/Gleis 7? by bike"))
        assertEquals("A-B-C-D-E-F-G-H-I.gpx", gpxFileName("A\\B:C*D\"E<F>G|H\nI"))
        assertEquals("Route.gpx", gpxFileName(" ... "))
        assertEquals("Route.gpx", gpxFileName(""))
        val long = gpxFileName("To " + "a".repeat(200))
        assertEquals(80 + ".gpx".length, long.length)
        // An emoji cut in two at the end is left out whole.
        val emoji = gpxFileName("a".repeat(79) + "😊b")
        assertEquals("a".repeat(79) + ".gpx", emoji)
        // So is a flag whose second letter is past the cut.
        val flag = gpxFileName("a".repeat(77) + "\uD83C\uDDE8\uD83C\uDDED")
        assertEquals("a".repeat(77) + ".gpx", flag)
    }

    @Test
    fun writtenWaypointsReadBackWithTheirNamesAndPointsInOrder() {
        val waypoints =
            listOf(
                GpxWaypoint(
                    "Conditorei Schober",
                    GeoPoint(47.37171, 8.54513),
                    "Café · Napfgasse 4",
                    "https://www.openstreetmap.org/node/270803095",
                ),
                GpxWaypoint("Hut <A&B>", GeoPoint(-33.8688197, 151.2092955)),
            )
        val text = GpxWriter.waypoints("Bookmarked places", waypoints, GpxWriter.OpenStreetMap)
        val file = assertNotNull(Gpx.read(text))
        assertEquals("Bookmarked places", file.name)
        assertTrue(file.lines.isEmpty())
        assertEquals(listOf("Conditorei Schober", "Hut <A&B>"), file.waypoints.map { it.name })
        waypoints.zip(file.waypoints).forEach { (written, back) ->
            assertTrue(abs(written.point.lat - back.point.lat) <= 5e-7 && abs(written.point.lon - back.point.lon) <= 5e-7)
        }
    }

    @Test
    fun aWaypointHasItsNameDescriptionAndLinkInGpx11sOrder() {
        val text =
            GpxWriter.waypoints(
                "Bookmarked places",
                listOf(GpxWaypoint("Schober", GeoPoint(47.37171, 8.54513), "Café · Napfgasse 4", "https://example.org/?a=1&b=2")),
            )
        val wpt = text.substringAfter("<wpt ").substringBefore("</wpt>")
        assertEquals(
            "lat=\"47.37171\" lon=\"8.54513\">\n    <name>Schober</name>\n    <desc>Café · Napfgasse 4</desc>\n" +
                "    <link href=\"https://example.org/?a=1&amp;b=2\"/>\n  ",
            wpt,
        )
        assertTrue(text.indexOf("</metadata>") < text.indexOf("<wpt "))
        assertTrue(text.endsWith("  </wpt>\n</gpx>\n"))
        assertTrue("<copyright" !in text)
    }

    @Test
    fun aFilesDescriptionIsInItsMetadataAfterItsName() {
        val text =
            GpxWriter.waypoints(
                "Coffee in Zürich",
                listOf(GpxWaypoint("Pin", GeoPoint(1.0, 2.0))),
                GpxWriter.OpenStreetMap,
                description = "Where to sit with a <book>",
            )
        assertTrue(
            "<metadata>\n    <name>Coffee in Zürich</name>\n    <desc>Where to sit with a &lt;book&gt;</desc>\n    <copyright " in text,
        )
        assertTrue("<desc>" !in GpxWriter.waypoints("Places", listOf(GpxWaypoint("Pin", GeoPoint(1.0, 2.0))), description = " "))
    }

    @Test
    fun aWaypointWithoutDescriptionOrLinkHasOnlyItsName() {
        val text = GpxWriter.waypoints("Places", listOf(GpxWaypoint("Pin", GeoPoint(1.0, 2.0))))
        assertTrue("  </metadata>\n  <wpt lat=\"1\" lon=\"2\">\n    <name>Pin</name>\n  </wpt>\n</gpx>\n" in text)
    }
}
