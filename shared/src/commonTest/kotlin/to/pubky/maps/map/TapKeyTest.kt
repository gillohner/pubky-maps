package to.pubky.maps.map

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.spatialk.geojson.FeatureCollection
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.PlaceKind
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

    private fun highlight(
        place: MapPlace,
        kind: PlaceKind,
    ) = PoiHighlight(place, tileIdsOf(listOf(place)), kind)

    @Test
    fun aDotTappedAsItsPlaceBecameAHighlightOpensThatPlace() {
        // Drawn while the Schober was a dot; then the base map's tiles had it, so it is a highlight.
        val drawn = properties(placeDotFeatures(listOf(schober, acrossTown)))
        val pois = PubkyPois(highlights = listOf(highlight(schober, PlaceKind.Cafe)), dots = listOf(acrossTown))

        // Its old dot opens the Schober wherever on the dot the tap landed (the highlights by their point
        // count only within 12 dp), not the place across town.
        assertEquals(schober, placeOfDot(listOf(drawn[0]), pois))
        assertEquals(acrossTown, placeOfDot(listOf(drawn[1]), pois))
    }

    @Test
    fun aDotTappedAsItsWayOrRelationBecameAHighlightOpensItToo() {
        // The highlights by their point leave a way or a relation out: Pinakes' point can be far from its icon.
        val drawn = properties(placeDotFeatures(listOf(kunsthaus)))

        assertEquals(kunsthaus, placeOfDot(drawn, PubkyPois(highlights = listOf(highlight(kunsthaus, PlaceKind.Culture)))))
    }

    @Test
    fun aCurrentDotWinsOverAnOldOneOfAPlaceThatBecameAHighlight() {
        // The map lists the Schober's old dot first; the Kunsthaus' dot, still a dot, was hit too.
        val drawn = properties(placeDotFeatures(listOf(schober, kunsthaus)))
        val pois = PubkyPois(highlights = listOf(highlight(schober, PlaceKind.Cafe)), dots = listOf(kunsthaus))

        assertEquals(kunsthaus, placeOfDot(drawn, pois))
    }

    @Test
    fun aDotTappedAfterTheAreaWasReadAgainOpensItsOwnPlace() {
        val drawn = properties(placeDotFeatures(listOf(schober, kunsthaus, acrossTown)))
        val readAgain = listOf(acrossTown, kunsthaus, schober)

        assertEquals(listOf(schober, kunsthaus, acrossTown), drawn.map { placeOfDot(listOf(it), PubkyPois(dots = readAgain)) })
        // A place the area no longer holds, as a dot or a highlight, opens nothing: the tap goes on.
        val gone = PubkyPois(highlights = listOf(highlight(kunsthaus, PlaceKind.Culture)), dots = listOf(schober))
        assertNull(placeOfDot(listOf(drawn[2]), gone))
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
    fun overtureSearchPinsAreMarkedApartFromOsmPinsAndSelectOnTap() {
        val osmResult =
            SearchResult(
                PlaceRef("https://www.openstreetmap.org/node/1", "Café", GeoPoint(47.37, 8.54), OsmId(OsmType.Node, 1), PlaceSource.Map),
            )
        val overtureResult =
            SearchResult(
                PlaceRef(
                    "https://example.ch",
                    "Bäckerei",
                    GeoPoint(47.371, 8.541),
                    osm = null,
                    source = PlaceSource.Overture,
                    overtureId = "ov-1",
                ),
            )
        val drawn = properties(searchPinFeatures(listOf(osmResult, overtureResult), selected = overtureResult))
        assertEquals(2, drawn.size)
        assertEquals(JsonPrimitive(false), drawn[0]?.get("o"))
        assertEquals(JsonPrimitive(true), drawn[1]?.get("o"))
        assertEquals(JsonPrimitive(true), drawn[1]?.get("s"))
        assertEquals(overtureResult, resultOfPin(listOf(drawn[1]), listOf(osmResult, overtureResult)))
    }

    @Test
    fun aStaleDotHitFirstDoesNotHideACurrentOneBesideIt() {
        val drawn = properties(placeDotFeatures(listOf(schober, kunsthaus)))

        assertEquals(kunsthaus, placeOfDot(drawn, PubkyPois(dots = listOf(kunsthaus))))
        assertNull(placeOfDot(drawn, PubkyPois()))
    }

    @Test
    fun aFeatureWithNoKeyIsNoItem() {
        val places = PubkyPois(dots = listOf(schober))

        assertNull(placeOfDot(listOf(null), places))
        assertNull(placeOfDot(listOf(JsonObject(emptyMap())), places))
        assertNull(placeOfDot(listOf(JsonObject(mapOf("i" to JsonPrimitive(0)))), places))
        assertEquals(schober, placeOfDot(listOf(JsonObject(mapOf(tapKeyProperty(SCHOBER_URI)))), places))
    }
}
