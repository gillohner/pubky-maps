package to.pubky.maps.write

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.tracks.Gpx
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BookmarksGpxTest {
    private val schober = "https://www.openstreetmap.org/node/270803095"

    @Test
    fun eachBookmarkWithAPointIsAWaypointInThePagesOrder() {
        val gpx =
            assertNotNull(
                bookmarksGpx(
                    listOf(
                        SavedRow(
                            schober,
                            "Conditorei Schober",
                            Kept.Private,
                            point = GeoPoint(47.37171, 8.54513),
                            summary = "Café · Napfgasse 4",
                        ),
                        SavedRow("geo:47.36667,8.55", null, Kept.Phone, point = GeoPoint(47.36667, 8.55)),
                    ),
                ),
            )
        assertEquals("Bookmarked places.gpx", gpx.file.name)
        assertEquals("application/gpx+xml", gpx.file.mimeType)
        assertEquals(0, gpx.leftOut)
        val read = assertNotNull(Gpx.read(gpx.file.text))
        assertEquals("Bookmarked places", read.name)
        // A place without a name is named as its row is: its link in words.
        assertEquals(listOf("Conditorei Schober", "47.36667, 8.55"), read.waypoints.map { it.name })
        assertTrue("<desc>Café · Napfgasse 4</desc>" in gpx.file.text)
        assertTrue("<link href=\"$schober\"/>" in gpx.file.text)
        // A geo: link is no web page: the waypoint's point says it all.
        assertEquals(1, Regex("<link ").findAll(gpx.file.text).count())
        assertTrue("OpenStreetMap contributors" in gpx.file.text)
    }

    @Test
    fun aPlaceWithoutAKnownPointIsLeftOutAndCounted() {
        val gpx =
            assertNotNull(
                bookmarksGpx(
                    listOf(
                        SavedRow(schober, "Conditorei Schober", Kept.Private, point = GeoPoint(47.37171, 8.54513)),
                        SavedRow("https://maps.app.goo.gl/x1", "Lindenhof", Kept.Private),
                        SavedRow("https://www.openstreetmap.org/node/1", "Coop", Kept.Phone),
                    ),
                ),
            )
        assertEquals(2, gpx.leftOut)
        assertEquals(listOf("Conditorei Schober"), Gpx.read(gpx.file.text)?.waypoints?.map { it.name })
    }

    @Test
    fun aPlaceKeptOnThePhoneAndOnTheHomeserverIsOneWaypointWithWhatEitherRowKnows() {
        val gpx =
            assertNotNull(
                bookmarksGpx(
                    listOf(
                        SavedRow(schober, null, Kept.Private),
                        SavedRow(schober, "Conditorei Schober", Kept.Phone, point = GeoPoint(47.37171, 8.54513), summary = "Café"),
                    ),
                ),
            )
        assertEquals(0, gpx.leftOut)
        assertEquals(listOf("Conditorei Schober"), Gpx.read(gpx.file.text)?.waypoints?.map { it.name })
        assertTrue("<desc>Café</desc>" in gpx.file.text)
    }

    @Test
    fun aBlankNameIsTheLinkInWordsAndAnHttpLinkIsKept() {
        val gpx = assertNotNull(bookmarksGpx(listOf(SavedRow("http://example.org/hut", " ", Kept.Phone, point = GeoPoint(46.5, 7.9)))))
        assertEquals(listOf("example.org/hut"), Gpx.read(gpx.file.text)?.waypoints?.map { it.name })
        assertTrue("<link href=\"http://example.org/hut\"/>" in gpx.file.text)
    }

    @Test
    fun noFileWhenNoPlaceHasAPoint() {
        assertNull(bookmarksGpx(emptyList()))
        assertNull(bookmarksGpx(listOf(SavedRow("https://maps.app.goo.gl/x1", "Lindenhof", Kept.Private))))
    }

    @Test
    fun theLeftOutLineCountsThePlaces() {
        assertNull(bookmarksLeftOutText(0))
        assertEquals("1 Bookmarked place is not in the file: this phone does not know where it is.", bookmarksLeftOutText(1))
        assertEquals("3 Bookmarked places are not in the file: this phone does not know where they are.", bookmarksLeftOutText(3))
    }
}
