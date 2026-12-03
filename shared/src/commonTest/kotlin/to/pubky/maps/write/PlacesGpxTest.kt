package to.pubky.maps.write

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.tracks.Gpx
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlacesGpxTest {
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

    private val coffee =
        OwnList(
            "pubky://me/pub/social/v1/posts/L1",
            Kept.Public,
            "Coffee in Zürich",
            listOf(schober, "https://www.openstreetmap.org/node/2", "geo:47.36667,8.55", "https://maps.app.goo.gl/x1", schober),
            description = "Where to sit with a book",
        )

    @Test
    fun aCollectionIsAWaypointPerPlaceWithAPointNamedAndDescribedAsItsRows() {
        val state =
            SavedScreenState(
                places = listOf(SavedRow("https://www.openstreetmap.org/node/2", "Lindenhof", Kept.Phone, point = GeoPoint(47.373, 8.541))),
                lists = listOf(coffee),
                // As the page names the rows: the bookmark's row name is not the collection's.
                names =
                    mapOf(
                        schober to "Conditorei Schober",
                        "https://www.openstreetmap.org/node/2" to "Lindenhof",
                        "https://maps.app.goo.gl/x1" to "Kunsthaus",
                    ),
                summaries = mapOf(schober to "Café · Napfgasse 4"),
                points = mapOf(schober to GeoPoint(47.37171, 8.54513)),
            )
        val gpx = assertNotNull(collectionGpx(coffee, state))
        assertEquals("Coffee in Zürich.gpx", gpx.file.name)
        assertEquals("application/gpx+xml", gpx.file.mimeType)
        val read = assertNotNull(Gpx.read(gpx.file.text))
        assertEquals("Coffee in Zürich", read.name)
        // The account's point, a bookmark's, a geo: link's; Schober held twice is one waypoint.
        assertEquals(listOf("Conditorei Schober", "Lindenhof", "47.36667, 8.55"), read.waypoints.map { it.name })
        assertEquals(GeoPoint(47.373, 8.541), read.waypoints[1].point)
        assertTrue("<desc>Where to sit with a book</desc>" in gpx.file.text)
        assertTrue("<desc>Café · Napfgasse 4</desc>" in gpx.file.text)
        // The Kunsthaus: no point known on this phone.
        assertEquals(1, gpx.leftOut)
    }

    @Test
    fun aPhoneCollectionsOwnPointComesFirst() {
        val picnic =
            OwnList(
                "phone:1",
                Kept.Phone,
                "Picnic",
                listOf(schober),
                names = mapOf(schober to "Schober"),
                points = mapOf(schober to GeoPoint(47.0, 8.0)),
            )
        val state = SavedScreenState(places = emptyList(), lists = listOf(picnic), points = mapOf(schober to GeoPoint(46.0, 7.0)))
        assertEquals(GeoPoint(47.0, 8.0), collectionPoint(schober, picnic, state))
        val read = assertNotNull(Gpx.read(assertNotNull(collectionGpx(picnic, state)).file.text))
        assertEquals(listOf("Schober" to GeoPoint(47.0, 8.0)), read.waypoints.map { it.name to it.point })
        assertTrue(
            "<metadata>\n    <name>Picnic</name>\n    <copyright" in assertNotNull(collectionGpx(picnic, state)).file.text,
            "no description",
        )
    }

    @Test
    fun aCollectionWhoseNameLeavesNothingForAFileNameIsCollectionGpx() {
        val dots = coffee.copy(name = "...")
        val gpx = assertNotNull(collectionGpx(dots, SavedScreenState(places = emptyList(), lists = listOf(dots))))
        assertEquals("Collection.gpx", gpx.file.name)
    }

    @Test
    fun noFileForACollectionWithoutAPoint() {
        val state = SavedScreenState(places = emptyList(), lists = listOf(coffee))
        assertNull(collectionGpx(coffee.copy(items = listOf("https://maps.app.goo.gl/x1")), state))
        assertNull(collectionGpx(coffee.copy(items = emptyList()), state))
    }

    @Test
    fun theCollectionsLeftOutLineCountsThePlaces() {
        assertNull(collectionLeftOutText(0))
        assertEquals("1 place in this collection is not in the file: this phone does not know where it is.", collectionLeftOutText(1))
        assertEquals(
            "2 places in this collection are not in the file: this phone does not know where they are.",
            collectionLeftOutText(2),
        )
    }
}
