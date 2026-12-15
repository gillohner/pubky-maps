package to.pubky.maps.search

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Search with the map's view known: the places on screen first, then those elsewhere. */
class SearchInViewTest {
    private val oldTownPhoton = mergePhotonAnswers(Fixtures.photon("cafe-oldtown-view"), Fixtures.photon("cafe-oldtown"))

    @Test
    fun thePlacesInsideTheViewComeFirst() {
        val rows = SearchRanking.rank("cafe", Fixtures.oldTownArea, oldTownPhoton, emptyList())
        val inside = rows.takeWhile { it.inView == true }
        assertEquals(
            setOf("Café & Conditorei 1842", "Café Zähringer", "Café Wühre", "Café Yucca"),
            inside.map { it.place.title }.toSet(),
        )
        val outside = rows.drop(inside.size)
        assertTrue(outside.isNotEmpty())
        assertTrue(outside.all { it.inView == false }, "elsewhere after the view: ${rows.map { it.place.title to it.inView }}")
        assertTrue(outside.none { r -> r.place.point?.let(Fixtures.oldTown::contains) == true })
        // Without the split, nearer-first ranking mixes places just outside the view into the first rows.
        val mixed = SearchRanking.rank("cafe", Fixtures.oldTownArea.copy(view = null), oldTownPhoton, emptyList())
        assertTrue(mixed.take(4).any { it.place.point?.let(Fixtures.oldTown::contains) == false }, mixed.map { it.place.title }.toString())
    }

    @Test
    fun withoutAViewTheResultsAreOneList() {
        val rows = SearchRanking.rank("kunsthaus", Fixtures.zurich, Fixtures.photon("kunsthaus"), Fixtures.pinakes("kunsthaus"))
        assertTrue(rows.isNotEmpty())
        assertTrue(rows.all { it.inView == null })
        assertEquals(listOf(ResultGroup(null, rows)), resultGroups(rows))
    }

    @Test
    fun placesElsewhereKeepAtLeastFiveRows() {
        // 20 matches on screen, 8 further away.
        val inside = (0 until 20).map { cafe(it, GeoPoint(47.3725, 8.5420 + it * 0.0001)) }
        val outside = (20 until 28).map { cafe(it, GeoPoint(47.40, 8.50 + it * 0.001)) }
        val rows = SearchRanking.rank("cafe", Fixtures.oldTownArea, inside + outside, emptyList())
        assertEquals(SearchRanking.MAX_RESULTS, rows.size)
        assertEquals(SearchRanking.MAX_RESULTS - SearchRanking.MIN_ELSEWHERE, rows.count { it.inView == true })
        assertEquals(SearchRanking.MIN_ELSEWHERE, rows.count { it.inView == false })
        // Fewer elsewhere: the view's places fill the rest.
        val two = SearchRanking.rank("cafe", Fixtures.oldTownArea, inside + outside.take(2), emptyList())
        assertEquals(listOf(13, 2), listOf(two.count { it.inView == true }, two.count { it.inView == false }))
        // None on screen: elsewhere fills the list.
        assertEquals(8, SearchRanking.rank("cafe", Fixtures.oldTownArea, outside, emptyList()).count { it.inView == false })
    }

    @Test
    fun thisAreaListsOnlyThePlacesInViewAsManyAsFit() {
        val inside = (0 until 20).map { cafe(it, GeoPoint(47.3725, 8.5420 + it * 0.0001)) }
        val outside = (20 until 28).map { cafe(it, GeoPoint(47.40, 8.50 + it * 0.001)) }
        val rows = SearchRanking.rank("cafe", Fixtures.oldTownArea, inside + outside, emptyList(), scope = SearchScope.ThisArea)
        assertEquals(SearchRanking.MAX_RESULTS, rows.size)
        assertTrue(rows.all { it.inView == true })
        // In the order the default list has them.
        val areaFirst = SearchRanking.rank("cafe", Fixtures.oldTownArea, inside + outside, emptyList())
        assertEquals(areaFirst.filter { it.inView == true }.map { it.place.title }, rows.take(10).map { it.place.title })
        // None in view: nothing to list.
        assertEquals(emptyList(), SearchRanking.rank("cafe", Fixtures.oldTownArea, outside, emptyList(), scope = SearchScope.ThisArea))
    }

    @Test
    fun everywhereListsTheBestMatchesInScoreOrderAsOneList() {
        val rows = SearchRanking.rank("cafe", Fixtures.oldTownArea, oldTownPhoton, emptyList(), scope = SearchScope.Everywhere)
        val unsplit = SearchRanking.rank("cafe", Fixtures.oldTownArea.copy(view = null), oldTownPhoton, emptyList())
        assertEquals(unsplit.map { it.place.uri }, rows.map { it.place.uri })
        // Score order puts places just outside the view among the first rows; each row still knows.
        assertTrue(rows.take(4).any { it.inView == false }, rows.map { it.place.title to it.inView }.toString())
        assertTrue(rows.all { r -> r.inView == r.place.point?.let(Fixtures.oldTown::contains) })
        assertEquals(listOf(ResultGroup(null, rows)), resultGroups(rows, SearchScope.Everywhere))
        // Without a view every scope is the one list.
        val noView = Fixtures.oldTownArea.copy(view = null)
        for (scope in SearchScope.entries) {
            assertEquals(unsplit, SearchRanking.rank("cafe", noView, oldTownPhoton, emptyList(), scope = scope))
        }
    }

    @Test
    fun theListTitlesItsPartsOnceSomeAreElsewhere() {
        val rows = SearchRanking.rank("cafe", Fixtures.oldTownArea, oldTownPhoton, emptyList())
        val groups = resultGroups(rows)
        assertEquals(listOf(null, ELSEWHERE), groups.map { it.title })
        assertEquals(rows, groups.flatMap { it.results })
        // All on screen: no titles.
        val inside = rows.filter { it.inView == true }
        assertEquals(listOf<String?>(null), resultGroups(inside).map { it.title })
        // None on screen: one list without a title, so its first row is a result (the map goes to them).
        val outside = rows.filter { it.inView == false }
        assertEquals(listOf<String?>(null), resultGroups(outside).map { it.title })
    }

    @Test
    fun theMapFramesTheResultsInTheView() {
        val rows = SearchRanking.rank("cafe", Fixtures.oldTownArea, oldTownPhoton, emptyList())
        val framed = pointsToFit(rows, Fixtures.oldTownArea)
        assertEquals(rows.filter { it.inView == true }.map { it.place.point }, framed)
        assertTrue(framed.all(Fixtures.oldTown::contains))
    }

    @Test
    fun withNoneInTheViewTheMapFramesThoseNearItThenThoseNearTheBest() {
        val near = result(GeoPoint(47.40, 8.50), inView = false)
        val far = result(GeoPoint(46.00, 8.95), inView = false)
        assertEquals(listOf(near.place.point), pointsToFit(listOf(far, near), Fixtures.oldTownArea))
        val farther = result(GeoPoint(46.01, 8.96), inView = false)
        assertEquals(listOf(far.place.point, farther.place.point), pointsToFit(listOf(far, farther), Fixtures.oldTownArea))
        assertEquals(emptyList(), pointsToFit(emptyList(), Fixtures.oldTownArea))
        // Results searched without a view frame as before.
        assertEquals(listOf(near.place.point), pointsToFit(listOf(near.copy(inView = null)), Fixtures.oldTownArea))
    }

    private fun cafe(
        i: Int,
        point: GeoPoint,
    ) = PhotonPlace(
        osm = OsmId(OsmType.Node, 1_000L + i),
        name = "Cafe $i",
        point = point,
        osmKey = "amenity",
        osmValue = "cafe",
        type = "house",
        street = null,
        houseNumber = null,
        postcode = null,
        city = "Zürich",
        state = null,
        country = null,
        rank = i % 10,
    )

    private fun result(
        point: GeoPoint,
        inView: Boolean?,
    ) = SearchResult(
        place = PlaceRef(uri = "geo:${point.lat},${point.lon}", name = null, point = point, osm = null, source = PlaceSource.Photon),
        inView = inView,
    )
}
