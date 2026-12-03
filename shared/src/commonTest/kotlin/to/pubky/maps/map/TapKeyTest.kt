package to.pubky.maps.map

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.spatialk.geojson.FeatureCollection
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.SearchResult
import to.pubky.maps.write.Kept
import to.pubky.maps.write.SavedEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val SCHOBER_URI = "https://www.openstreetmap.org/node/270803095"
private val schober = MapPlace(SCHOBER_URI, "Conditorei schober", 47.3708689, 8.5418241, type = "CafeOrCoffeeShop", category = null)
private val kunsthaus =
    MapPlace("https://www.openstreetmap.org/relation/3768127", "Kunsthaus", 47.37029, 8.54800, type = "Museum", category = null)

/** A Pubky place 670 m north of the Schober, out of view at zoom 16 there (the fixtures' `geo:` place). */
private val acrossTown = MapPlace("geo:47.3769,8.5417", "47.3769, 8.5417", 47.3769, 8.5417, type = "Place", category = null)

/**
 * The app's own tappable layers find the item of a tapped feature by its key, not by its position:
 * the map draws a new list a moment after it changed, so a tap in between hits a feature of the old list.
 */
class TapKeyTest {
    private fun properties(features: FeatureCollection<*, JsonObject>) = features.features.map { it.properties }

    @Test
    fun aDotTappedAsItsPlaceBecameAHighlightOpensNoOtherPlace() {
        // Drawn while the Schober was a dot; then the base map's tiles had it, so it is a highlight.
        val drawn = properties(placeDotFeatures(listOf(schober, acrossTown)))
        val dots = listOf(acrossTown)

        // Its old dot passes the tap on (the highlights by their point open it), not the place across town.
        assertNull(placeOfDot(listOf(drawn[0]), dots))
        assertEquals(acrossTown, placeOfDot(listOf(drawn[1]), dots))
    }

    @Test
    fun aDotTappedAfterTheAreaWasReadAgainOpensItsOwnPlace() {
        val drawn = properties(placeDotFeatures(listOf(schober, kunsthaus, acrossTown)))
        val readAgain = listOf(acrossTown, kunsthaus, schober)

        assertEquals(listOf(schober, kunsthaus, acrossTown), drawn.map { placeOfDot(listOf(it), readAgain) })
        assertNull(placeOfDot(listOf(drawn[2]), listOf(schober, kunsthaus)))
    }

    @Test
    fun aBookmarkBadgeTappedAfterAnotherWasRemovedOpensItsOwnPlace() {
        val bench = SavedEntry("https://www.openstreetmap.org/node/1", Kept.Private, "Bench", point = GeoPoint(47.37, 8.54))
        val noPoint = SavedEntry("https://www.openstreetmap.org/way/7", Kept.Private, "Lindenhof")
        val home = SavedEntry("geo:47.35,8.55", Kept.Phone, null, point = GeoPoint(47.35, 8.55), pointPage = true)
        val drawn = properties(savedPinFeatures(listOf(bench, noPoint, home)))

        // Only those with a point get a badge.
        assertEquals(2, drawn.size)
        // The bench's bookmark is removed: its badge, still drawn, opens nothing; home's opens home.
        assertNull(savedEntryOfPin(listOf(drawn[0]), listOf(noPoint, home)))
        assertEquals(home, savedEntryOfPin(listOf(drawn[1]), listOf(noPoint, home)))
    }

    @Test
    fun aResultPinTappedAfterTheResultsWereReadAgainPicksItsOwnResult() {
        fun result(place: MapPlace) =
            SearchResult(PlaceRef(place.uri, place.name, GeoPoint(place.lat, place.lon), osm = null, source = PlaceSource.Pinakes))
        val noPoint = SearchResult(PlaceRef("https://www.wikidata.org/wiki/Q72", "Zurich", null, osm = null, source = PlaceSource.Pinakes))
        val drawn = properties(searchPinFeatures(listOf(result(schober), noPoint, result(kunsthaus)), selected = null))
        val readAgain = listOf(result(kunsthaus), result(schober))

        assertEquals(2, drawn.size)
        assertEquals(listOf(result(schober), result(kunsthaus)), drawn.map { resultOfPin(listOf(it), readAgain) })
        assertNull(resultOfPin(listOf(drawn[1]), listOf(result(schober))))
    }

    @Test
    fun aStaleDotHitFirstDoesNotHideACurrentOneBesideIt() {
        val drawn = properties(placeDotFeatures(listOf(schober, kunsthaus)))

        assertEquals(kunsthaus, placeOfDot(drawn, listOf(kunsthaus)))
        assertNull(placeOfDot(drawn, emptyList()))
    }

    @Test
    fun aFeatureWithNoKeyIsNoItem() {
        val places = listOf(schober)

        assertNull(placeOfDot(listOf(null), places))
        assertNull(placeOfDot(listOf(JsonObject(emptyMap())), places))
        assertNull(placeOfDot(listOf(JsonObject(mapOf("i" to JsonPrimitive(0)))), places))
        assertEquals(schober, placeOfDot(listOf(JsonObject(mapOf(tapKeyProperty(SCHOBER_URI)))), places))
    }
}
