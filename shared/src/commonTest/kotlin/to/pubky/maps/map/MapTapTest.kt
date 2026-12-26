package to.pubky.maps.map

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.PlaceKind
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
        hit: Boolean = false,
    ) = TapCandidate(DpOffset(x.dp, y.dp), place, hit)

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
    fun aTapOnANameOpensItsPlaceNotTheNeighbourWhoseIconTouchesTheBox() {
        // The tap is on the hat shop's name, 17 dp under its icon; the shoe shop's icon, beside the
        // name, only touches the tap's box, its point 11 dp away.
        assertEquals(hats, tapTarget(tap, slop, emptyList(), listOf(at(214.0, 450.0, shoes), at(205.0, 440.0, hats, hit = true))))
        // Of several drawn at the tap, the nearest.
        assertEquals(
            shoes,
            tapTarget(tap, slop, emptyList(), listOf(at(205.0, 440.0, hats, hit = true), at(205.0, 445.0, shoes, hit = true))),
        )
        // One drawn at the tap whose point is unknown wins over one that only touches the box.
        assertEquals(hats, tapTarget(tap, slop, emptyList(), listOf(at(205.0, 458.0, shoes), TapCandidate(null, hats, hit = true))))
    }

    @Test
    fun aHighlightAtTheTapWinsOverANeighbourDrawnAtTheTap() {
        // The café's ring not laid out yet and its own icon hidden: the shoe shop's name covers the tap.
        assertEquals(
            schober,
            tapTarget(tap, slop, listOf(at(205.0, 457.5, schober)), listOf(at(205.0, 448.0, shoes, hit = true))),
        )
        // A highlight farther from the tap than the point of interest drawn there does not.
        assertEquals(
            shoes,
            tapTarget(tap, slop, listOf(at(214.0, 466.0, schober)), listOf(at(205.0, 448.0, shoes, hit = true))),
        )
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

    private fun highlight(
        uri: String,
        name: String,
        lon: Double = 16.3687,
        sources: Set<String> = setOf("openmaptiles"),
    ): PoiHighlight {
        val place = MapPlace(uri = uri, name = name, lat = 48.2085, lon = lon, type = null, category = "amenity/cafe")
        return PoiHighlight(place, tileIdsOf(listOf(place)), PlaceKind.Food, sources)
    }

    private val cafeNode = highlight("https://www.openstreetmap.org/node/1520893645", "Conditorei Schober", lon = 16.3690)
    private val cafeWay = highlight("https://www.openstreetmap.org/way/26737013", "Café Museum")
    private val webPage = highlight("https://example.org/cafe", "A web page")

    @Test
    fun onlyAHighlightedNodeCountsByItsPointWhereTheMapProjectsIt() {
        // A way's Pinakes point can be far from where the map draws the building.
        val asked = mutableListOf<Pair<Double, Double>>()
        val candidates =
            highlightsByPoint(listOf(cafeWay, cafeNode, webPage)) { lat, lon ->
                asked += lat to lon
                DpOffset(100.dp, 200.dp)
            }
        assertEquals(listOf(TapCandidate(DpOffset(100.dp, 200.dp), cafeNode.place.toPlaceRef())), candidates)
        assertEquals(listOf(48.2085 to 16.3690), asked)
        assertEquals(OsmId(OsmType.Node, 1520893645), candidates.single().place.osm)
    }

    @Test
    fun aHighlightedNodeTheMapCannotPlaceIsLeftOut() {
        assertEquals(emptyList(), highlightsByPoint(listOf(cafeNode)) { _, _ -> null })
    }

    @Test
    fun aFoundFeatureThatIsAHighlightOpensItsPubkyPlace() {
        val highlighted = listOf(cafeNode, cafeWay)
        assertEquals(cafeNode.place.toPlaceRef(), highlightOf(15208936451, highlighted))
        // An aggregated transit stop's id (node id × 10) is the node too.
        assertEquals(cafeNode.place.toPlaceRef(), highlightOf(15208936450, highlighted))
        // A way's feature, found where the map draws it, opens it although its point does not count.
        assertEquals(cafeWay.place.toPlaceRef(), highlightOf(267370132, highlighted))
        assertNull(highlightOf(267370131, highlighted))
        assertNull(highlightOf(null, highlighted))
        assertNull(highlightOf(15208936451, emptyList()))
    }

    @Test
    fun anUndrawnHighlightDoesNotCountByItsPointOnAnUnhandledTap() {
        val highlighted = listOf(cafeNode)
        val project: (Double, Double) -> DpOffset = { _, _ -> DpOffset(205.0.dp, 457.5.dp) }
        val neighbour = listOf(at(205.0, 448.0, shoes))
        // Drawn on openmaptiles: the highlight wins at its point.
        assertEquals(
            cafeNode.place.toPlaceRef(),
            tapTarget(tap, slop, highlightsByPoint(drawnHighlights(highlighted, setOf("openmaptiles")), project), neighbour),
        )
        // Missing base source (e.g. getBaseSource returned null mid style switch): falls back to the neighbour or null.
        val undrawn = highlightsByPoint(drawnHighlights(highlighted, emptySet()), project)
        assertEquals(shoes, tapTarget(tap, slop, undrawn, neighbour))
        assertNull(tapTarget(tap, slop, undrawn, emptyList()))
    }
}
