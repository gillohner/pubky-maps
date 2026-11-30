package to.pubky.maps.map

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MapTapTest {
    private val tap = DpOffset(205.dp, 457.dp)
    private val slop = 12.dp

    private fun place(name: String) =
        PlaceRef(uri = "https://example.org/$name", name = name, point = GeoPoint(47.37, 8.54), osm = null, source = PlaceSource.Map)

    private val schober = place("Conditorei schober")
    private val shoes = place("Ludwig Reiter")
    private val hats = place("Hat shop")

    private fun at(
        x: Double,
        y: Double,
        place: PlaceRef,
    ) = TapCandidate(DpOffset(x.dp, y.dp), place)

    @Test
    fun aHighlightAtTheTapWinsOverANeighbourTheMapFound() {
        // CI run 46432078666: the café's ring not laid out yet, the shoe shop's icon 9 dp above the tap.
        assertEquals(schober, tapTarget(tap, slop, highlights = listOf(at(205.0, 457.5, schober)), found = listOf(at(205.0, 448.0, shoes))))
    }

    @Test
    fun theNearestFoundPointOfInterestWinsWhicheverTheMapListsFirst() {
        assertEquals(shoes, tapTarget(tap, slop, emptyList(), listOf(at(214.0, 457.0, hats), at(201.0, 459.0, shoes))))
    }

    @Test
    fun aFoundPointOfInterestCountsWhereverItsPointIs() {
        // Its name, under its icon, touched the tap's box: the icon is 20 dp above the tap.
        assertEquals(shoes, tapTarget(tap, slop, emptyList(), listOf(at(205.0, 437.0, shoes))))
        // A highlight that far is not tapped, and a nearer found one wins over it.
        assertEquals(shoes, tapTarget(tap, slop, listOf(at(205.0, 437.0, schober)), listOf(at(205.0, 432.0, shoes))))
    }

    @Test
    fun aHighlightCountsOnlyWithinTheTapsBox() {
        assertNull(tapTarget(tap, slop, listOf(at(217.5, 457.0, schober)), emptyList()))
        assertNull(tapTarget(tap, slop, listOf(at(205.0, 444.0, schober)), emptyList()))
        // The box's corner, 15.6 dp away, is in it.
        assertEquals(schober, tapTarget(tap, slop, listOf(at(216.0, 446.0, schober)), emptyList()))
        assertEquals(schober, tapTarget(tap, slop, listOf(at(194.0, 468.0, schober)), emptyList()))
    }

    @Test
    fun aTieGoesToTheHighlightThenToTheEarlierOne() {
        assertEquals(schober, tapTarget(tap, slop, listOf(at(208.0, 457.0, schober)), listOf(at(202.0, 457.0, shoes))))
        assertEquals(hats, tapTarget(tap, slop, emptyList(), listOf(at(208.0, 457.0, hats), at(202.0, 457.0, shoes))))
    }

    @Test
    fun aFoundFeatureWithoutAPointCountsAfterEveryOtherOne() {
        val noPoint = TapCandidate(null, hats)
        assertEquals(shoes, tapTarget(tap, slop, emptyList(), listOf(noPoint, at(216.0, 457.0, shoes))))
        assertEquals(schober, tapTarget(tap, slop, listOf(at(216.0, 457.0, schober)), listOf(noPoint)))
        assertEquals(hats, tapTarget(tap, slop, emptyList(), listOf(noPoint, TapCandidate(null, shoes))))
        // Alone, it is what the tap hit.
        assertEquals(hats, tapTarget(tap, slop, listOf(at(230.0, 457.0, schober)), listOf(noPoint)))
        // A highlight without a point is not tapped.
        assertNull(tapTarget(tap, slop, listOf(TapCandidate(null, schober)), emptyList()))
    }

    @Test
    fun nothingNearOpensNothing() {
        assertNull(tapTarget(tap, slop, emptyList(), emptyList()))
    }
}
