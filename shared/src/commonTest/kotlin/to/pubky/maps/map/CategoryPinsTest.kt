package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.searchCategoryOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CategoryPinsTest {
    private val cafes = assertNotNull(searchCategoryOf("cafe"))
    private val bars = assertNotNull(searchCategoryOf("bars"))

    @Test
    fun openMapTilesPointsGoByTheirSubclass() {
        assertEquals(
            """["all",["has","name"],["match",["get","subclass"],["cafe"],true,false]]""",
            categoryFilterOf(cafes, "poi", without = emptyList()).toString(),
        )
        assertEquals(
            """["all",["has","name"],["match",["get","subclass"],["bar","pub"],true,false]]""",
            categoryFilterOf(bars, "poi", without = emptyList()).toString(),
        )
    }

    @Test
    fun shortbreadPointsGoByTheirKey() {
        assertEquals(
            """["all",["has","name"],["any",["==",["get","amenity"],"bar"],["==",["get","amenity"],"pub"]]]""",
            categoryFilterOf(bars, "pois", without = emptyList()).toString(),
        )
        val chemists = assertNotNull(searchCategoryOf("chemist"))
        assertEquals(
            """["all",["has","name"],["any",["==",["get","amenity"],"pharmacy"],["==",["get","shop"],"chemist"]]]""",
            categoryFilterOf(chemists, "pois", without = emptyList()).toString(),
        )
    }

    @Test
    fun thePlacesSearchPinsAlreadyGetNoMark() {
        assertEquals(
            """["all",["has","name"],["match",["get","subclass"],["cafe"],true,false],["!",["match",["id"],[8932932431,8932932430],true,false]]]""",
            categoryFilterOf(cafes, "poi", without = listOf(8932932431, 8932932430, 8932932431)).toString(),
        )
    }

    @Test
    fun transitStopsAreOfNoCategory() {
        assertNull(categoryFilterOf(cafes, "public_transport", without = emptyList()))
    }

    @Test
    fun theTileIdsOfThePinnedPlaces() {
        fun result(osm: OsmId?) =
            SearchResult(
                PlaceRef(uri = osm?.url ?: "geo:1,2", name = "x", point = GeoPoint(1.0, 2.0), osm = osm, source = PlaceSource.Photon),
            )
        val node = result(OsmId(OsmType.Node, 893293243))
        val way = result(OsmId(OsmType.Way, 36916418))
        assertEquals(listOf(8932932431, 8932932430, 369164182), pinnedTileIds(listOf(node, result(null)), selected = way))
        assertEquals(listOf(8932932431, 8932932430), pinnedTileIds(listOf(node), selected = node))
        assertEquals(emptyList(), pinnedTileIds(emptyList(), selected = null))
    }

    @Test
    fun aMarkPicksItsPointOfInterestAsAResult() {
        val result =
            assertNotNull(
                categoryPinResult(
                    id = 8932932431,
                    properties = mapOf("name" to "Cafe Neumärt", "class" to "cafe", "subclass" to "cafe"),
                    lat = 47.372784,
                    lon = 8.546731,
                ),
            )
        assertEquals("Cafe Neumärt", result.place.name)
        assertEquals(OsmId(OsmType.Node, 893293243), result.place.osm)
        assertEquals("Café", result.place.category)
        assertEquals(GeoPoint(47.372784, 8.546731), result.place.point)
        assertEquals(PlaceSource.Map, result.place.source)
        assertEquals(PlaceKind.Food, result.kind)
        assertEquals(true, result.inView)
        // Shortbread's point names its kind by its key.
        val shop = assertNotNull(categoryPinResult(369164182, mapOf("name" to "Orell Füssli", "shop" to "books"), 47.37, 8.54))
        assertEquals("Bookshop", shop.place.category)
        assertEquals(PlaceKind.Shop, shop.kind)
        // No name or no OSM element: no place page to open.
        assertNull(categoryPinResult(8932932431, mapOf("subclass" to "cafe"), 47.37, 8.54))
        assertNull(categoryPinResult(null, mapOf("name" to "Cafe", "subclass" to "cafe"), 47.37, 8.54))
        assertEquals(listOf(OsmTag("amenity", "cafe")), cafes.tags)
    }
}
