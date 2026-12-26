package to.pubky.maps.write

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BookmarksModelTest {
    private val schober =
        SavedRow(
            place = "https://www.openstreetmap.org/node/270803095",
            name = "Conditorei Schober",
            kept = Kept.Private,
            point = GeoPoint(47.37159, 8.54531),
            summary = "Café · Napfgasse 4, 8001 Zürich",
            savedAt = 100L,
        )
    private val lindenhof =
        SavedRow(
            place = "https://maps.app.goo.gl/x1",
            name = "Lindenhof",
            kept = Kept.Private,
            pending = true,
            point = GeoPoint(47.3729, 8.5408),
            summary = "Park · Altstadt, Zürich",
            savedAt = 50L,
        )
    private val tokyoStation =
        SavedRow(
            place = "https://www.openstreetmap.org/node/100",
            name = "Tokyo Station",
            kept = Kept.Phone,
            point = GeoPoint(35.6812, 139.7671),
            summary = "Train station · Marunouchi, Tokyo",
            savedAt = 300L,
        )
    private val nairobiPark =
        SavedRow(
            place = "https://www.openstreetmap.org/node/200",
            name = "Uhuru Park",
            kept = Kept.Phone,
            point = GeoPoint(-1.2896, 36.8169),
            summary = "Park",
            savedAt = 200L,
        )
    private val unknownPlace =
        SavedRow(
            place = "https://example.org/place",
            name = "A place far away",
            kept = Kept.Private,
            point = null,
            summary = "Bahnhofstrasse 1, 8001 Zürich",
            savedAt = 0L,
        )

    @Test
    fun bookmarkKindExtractsCategoryAndIgnoresAddresses() {
        assertEquals("Café", bookmarkKind("Café · Napfgasse 4, 8001 Zürich"))
        assertEquals("Park", bookmarkKind("Park"))
        assertEquals("Train station", bookmarkKind("Train station · Marunouchi, Tokyo"))
        assertNull(bookmarkKind("Bahnhofstrasse 1, 8001 Zürich"))
        assertNull(bookmarkKind("Altstadt, Zürich"))
        assertNull(bookmarkKind("Napfgasse 4"))
        assertNull(bookmarkKind("   "))
        assertNull(bookmarkKind(null))
    }

    @Test
    fun bookmarkKindsOrdersMostFrequentFirst() {
        val kinds = bookmarkKinds(listOf(schober, lindenhof, tokyoStation, nairobiPark, unknownPlace))
        assertEquals(listOf("Park", "Café", "Train station"), kinds)
    }

    @Test
    fun sortNewestPlacesPendingAndNewestTimestampsFirst() {
        val ordered =
            filterAndSortBookmarks(
                places = listOf(schober, lindenhof, tokyoStation, nairobiPark),
                sort = BookmarkSort.Newest,
                kindFilter = null,
                query = "",
                referencePoint = null,
            )
        // Pending comes first, then descending savedAt: 300 (Tokyo), 200 (Nairobi), 100 (Schober).
        assertEquals(
            listOf("Lindenhof", "Tokyo Station", "Uhuru Park", "Conditorei Schober"),
            ordered.map { it.row.name },
        )
    }

    @Test
    fun sortNearestOrdersByDistanceAndPutsUnknownLast() {
        val zurichCenter = GeoPoint(47.3720, 8.5423)
        val ordered =
            filterAndSortBookmarks(
                places = listOf(tokyoStation, unknownPlace, nairobiPark, schober, lindenhof),
                sort = BookmarkSort.Nearest,
                kindFilter = null,
                query = "",
                referencePoint = zurichCenter,
            )
        assertEquals(
            listOf("Lindenhof", "Conditorei Schober", "Uhuru Park", "Tokyo Station", "A place far away"),
            ordered.map { it.row.name },
        )
        assertNull(ordered.last().distanceMeters)
    }

    @Test
    fun sortNameOrdersAlphabeticallyCaseInsensitive() {
        val ordered =
            filterAndSortBookmarks(
                places = listOf(tokyoStation, schober, nairobiPark, lindenhof),
                sort = BookmarkSort.Name,
                kindFilter = null,
                query = "",
                referencePoint = null,
            )
        assertEquals(
            listOf("Conditorei Schober", "Lindenhof", "Tokyo Station", "Uhuru Park"),
            ordered.map { it.row.name },
        )
    }

    @Test
    fun queryAndKindFiltersMatchAccentsTokensAndCoordinates() {
        val byAccent =
            filterAndSortBookmarks(
                places = listOf(schober, lindenhof, tokyoStation),
                sort = BookmarkSort.Name,
                kindFilter = null,
                query = "cafe zurich",
                referencePoint = null,
            )
        assertEquals(listOf("Conditorei Schober"), byAccent.map { it.row.name })

        val byKind =
            filterAndSortBookmarks(
                places = listOf(schober, lindenhof, nairobiPark, tokyoStation),
                sort = BookmarkSort.Name,
                kindFilter = "Park",
                query = "",
                referencePoint = null,
            )
        assertEquals(listOf("Lindenhof", "Uhuru Park"), byKind.map { it.row.name })
    }
}
