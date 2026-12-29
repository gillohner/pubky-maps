package to.pubky.maps.map

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.MapPlace
import to.pubky.maps.search.PlaceKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PubkyPoisTest {
    private fun place(
        uri: String,
        category: String? = null,
        type: String? = null,
        typePath: List<String> = emptyList(),
    ) = MapPlace(
        uri = uri,
        name = uri.substringAfterLast('/'),
        lat = 47.37,
        lon = 8.54,
        type = type,
        category = category,
        typePath = typePath,
    )

    private val schober = place("https://www.openstreetmap.org/node/270803095", category = "amenity/cafe")
    private val kunsthaus = place("https://www.openstreetmap.org/relation/3768127", type = "Museum")
    private val grossmuenster = place("https://www.openstreetmap.org/way/36916418")
    private val wikidata = place("https://www.wikidata.org/wiki/Q72")

    @Test
    fun aPlaceHasTheTileIdsOfItsElement() {
        assertEquals(listOf(2708030951, 2708030950), tileIdsOf(OsmId(OsmType.Node, 270803095)))
        assertEquals(listOf(369164182L), tileIdsOf(OsmId(OsmType.Way, 36916418)))
        assertEquals(listOf(37681273L), tileIdsOf(OsmId(OsmType.Relation, 3768127)))
        // Each id is read back as its element.
        for (id in tileIdsOf(OsmId(OsmType.Node, 270803095))) assertEquals(OsmId(OsmType.Node, 270803095), osmIdOfTileFeature(id))
    }

    @Test
    fun onlyPlacesThatAreOsmElementsAreAskedOfTheTiles() {
        assertEquals(
            listOf(2708030951, 2708030950, 37681273, 369164182),
            tileIdsOf(listOf(schober, kunsthaus, grossmuenster, wikidata, schober)),
        )
    }

    @Test
    fun placesTheTilesHoldAreHighlightedAndTheOthersStayDots() {
        val found = mapOf(2708030951 to mapOf("class" to "cafe", "subclass" to "cafe"), 37681273L to mapOf("subclass" to "museum"))
        val pois = pubkyPois(listOf(schober, kunsthaus, grossmuenster, wikidata), found)
        assertEquals(
            listOf(PoiHighlight(schober, listOf(2708030951), PlaceKind.Cafe), PoiHighlight(kunsthaus, listOf(37681273), PlaceKind.Culture)),
            pois.highlights,
        )
        assertEquals(listOf(grossmuenster, wikidata), pois.dots)
        assertEquals(schober, pois.placeOf(2708030951))
        assertNull(pois.placeOf(369164182))
    }

    @Test
    fun withNothingFoundEveryPlaceIsADot() {
        val places = listOf(schober, kunsthaus, wikidata)
        assertEquals(PubkyPois(dots = places), pubkyPois(places, emptyMap()))
    }

    @Test
    fun aPlaceListedTwiceIsHighlightedOnce() {
        // Pinakes can hold the same element under two cards (http and https links).
        val again = schober.copy(uri = "http://www.openstreetmap.org/node/270803095")
        val pois = pubkyPois(listOf(schober, again), mapOf(2708030951 to emptyMap()))
        assertEquals(listOf(schober), pois.highlights.map { it.place })
        assertEquals(emptyList(), pois.dots)
    }

    @Test
    fun anAggregatedTransitStopIsFoundByItsOtherId() {
        val hb = place("https://www.openstreetmap.org/node/1236383343")
        val pois = pubkyPois(listOf(hb), mapOf(12363833430 to mapOf("kind" to "station", "name" to "Zürich HB")))
        assertEquals(listOf(PoiHighlight(hb, listOf(12363833430), PlaceKind.Transit)), pois.highlights)
    }

    @Test
    fun theKindIsPinakesCategoryThenItsSchemaTypeThenTheTiles() {
        val found = mapOf(2708030951 to mapOf("amenity" to "theatre"), 37681273L to mapOf("class" to "shop", "subclass" to "books"))
        // Pinakes' category wins over the tile's.
        assertEquals(PlaceKind.Cafe, pubkyPois(listOf(schober), found).highlights.single().kind)
        // Without a category, the schema type wins over the tile's kind.
        assertEquals(PlaceKind.Culture, pubkyPois(listOf(kunsthaus), found).highlights.single().kind)
        // A type is known by its ancestors, as Pinakes sends them: a winery is a FoodEstablishment, a café has its own.
        val food = listOf("Thing", "Organization", "Place", "LocalBusiness", "FoodEstablishment")
        assertEquals(
            PlaceKind.Food,
            pubkyPois(listOf(kunsthaus.copy(type = "Winery", typePath = food + "Winery")), found).highlights.single().kind,
        )
        assertEquals(
            PlaceKind.Cafe,
            pubkyPois(
                listOf(kunsthaus.copy(type = "CafeOrCoffeeShop", typePath = food + "CafeOrCoffeeShop")),
                found,
            ).highlights.single().kind,
        )
        // A type without its ancestors (a place kept offline) gives its kind when the app names that type itself.
        assertEquals(PlaceKind.Cafe, pubkyPois(listOf(kunsthaus.copy(type = "CafeOrCoffeeShop")), found).highlights.single().kind)
        // One of no kind the app knows leaves it to the tile.
        val salon = kunsthaus.copy(type = "HairSalon")
        assertEquals(PlaceKind.Shop, pubkyPois(listOf(salon), found).highlights.single().kind)
        // A category that says no kind leaves it to the tile.
        val office = schober.copy(category = "office/company")
        assertEquals(PlaceKind.Culture, pubkyPois(listOf(office), found).highlights.single().kind)
        // Nothing says a kind.
        assertEquals(PlaceKind.Other, pubkyPois(listOf(salon), mapOf(37681273L to emptyMap())).highlights.single().kind)
    }

    @Test
    fun theKindOfATileFeatureIsReadInBothSchemas() {
        // Shortbread names the OSM key.
        assertEquals(PlaceKind.Food, kindOfTileFeature(mapOf("amenity" to "restaurant")))
        assertEquals(PlaceKind.Cafe, kindOfTileFeature(mapOf("amenity" to "cafe")))
        assertEquals(PlaceKind.Bar, kindOfTileFeature(mapOf("amenity" to "bar")))
        assertEquals(PlaceKind.Bakery, kindOfTileFeature(mapOf("shop" to "bakery")))
        assertEquals(PlaceKind.Shop, kindOfTileFeature(mapOf("shop" to "books")))
        assertEquals(PlaceKind.Culture, kindOfTileFeature(mapOf("tourism" to "museum")))
        // Its stops carry only their kind.
        assertEquals(PlaceKind.Transit, kindOfTileFeature(mapOf("kind" to "bus_stop", "name" to "Central")))
        // OpenMapTiles: the subclass is the OSM value; a shop value goes as a shop.
        assertEquals(PlaceKind.Cafe, kindOfTileFeature(mapOf("class" to "cafe", "subclass" to "cafe")))
        assertEquals(PlaceKind.Bar, kindOfTileFeature(mapOf("class" to "beer", "subclass" to "pub")))
        assertEquals(PlaceKind.Bakery, kindOfTileFeature(mapOf("class" to "bakery", "subclass" to "bakery")))
        assertEquals(PlaceKind.Food, kindOfTileFeature(mapOf("class" to "fast_food", "subclass" to "fast_food")))
        assertEquals(PlaceKind.Culture, kindOfTileFeature(mapOf("class" to "museum", "subclass" to "museum")))
        assertEquals(PlaceKind.Shop, kindOfTileFeature(mapOf("class" to "clothing_store", "subclass" to "clothes")))
        assertEquals(PlaceKind.Nature, kindOfTileFeature(mapOf("class" to "park", "subclass" to "park")))
        assertEquals(PlaceKind.Other, kindOfTileFeature(mapOf("class" to "office", "subclass" to "company")))
        assertEquals(PlaceKind.Other, kindOfTileFeature(emptyMap()))
    }

    @Test
    fun poiSourcesAreTheLayersTheStyleDrawsElseTheSchemas() {
        // OpenFreeMap Liberty draws `poi`; VersaTiles Colorful `pois` and `public_transport`.
        assertEquals(
            listOf(PoiSource("openmaptiles", "poi")),
            poiSourcesOf(
                listOf(
                    StyleLayerRef(null, null),
                    StyleLayerRef("openmaptiles", "transportation"),
                    StyleLayerRef("openmaptiles", "poi"),
                    StyleLayerRef("openmaptiles", "poi"),
                    StyleLayerRef("ne2_shaded", null),
                ),
            ),
        )
        assertEquals(
            listOf(PoiSource("versatiles-shortbread", "pois"), PoiSource("versatiles-shortbread", "public_transport")),
            poiSourcesOf(
                listOf(
                    StyleLayerRef("versatiles-shortbread", "streets"),
                    StyleLayerRef("versatiles-shortbread", "pois"),
                    StyleLayerRef("versatiles-shortbread", "public_transport"),
                    StyleLayerRef("versatiles-landcover", "landcover"),
                ),
            ),
        )
        // OpenFreeMap Dark draws no points of interest: its schema's layer is used.
        assertEquals(
            listOf(PoiSource("openmaptiles", "poi")),
            poiSourcesOf(listOf(StyleLayerRef("openmaptiles", "transportation"), StyleLayerRef("openmaptiles", "water"))),
        )
        assertEquals(listOf(PoiSource("s", "pois")), poiSourcesOf(listOf(StyleLayerRef("s", "streets"))))
        // A source of an unknown schema has none.
        assertEquals(emptyList(), poiSourcesOf(listOf(StyleLayerRef("raster", null), StyleLayerRef("other", "roads"))))
    }

    @Test
    fun theFontIsABoldOneOfTheStyles() {
        val fonts = listOf("""["Noto Sans Italic"]""", """["Noto Sans Regular"]""", """["literal",["Noto Sans Bold"]]""", "null")
        assertEquals(listOf("Noto Sans Bold"), highlightFont(fonts.map { Json.parseToJsonElement(it) } + null))
        assertEquals(listOf("noto_sans_regular"), highlightFont(listOf(Json.parseToJsonElement("""["noto_sans_regular"]"""))))
        assertEquals(listOf("Open Sans Italic"), highlightFont(listOf(Json.parseToJsonElement("""["Open Sans Italic"]"""))))
        // An expression with more than names is no list of fonts.
        assertNull(highlightFont(listOf(Json.parseToJsonElement("""["coalesce",["get","font"],"x"]"""), null)))
        assertNull(highlightFont(emptyList()))
    }

    @Test
    fun aTileIdIsReadAsWrittenOrAsADecimal() {
        assertEquals(2708030951, tileIdOf(JsonPrimitive(2708030951)))
        assertEquals(2708030951, tileIdOf(JsonPrimitive(2708030951.0)))
        assertEquals(2708030951, tileIdOf(JsonPrimitive("2708030951")))
        assertNull(tileIdOf(JsonPrimitive(1.5)))
        assertNull(tileIdOf(JsonPrimitive("x")))
        assertNull(tileIdOf(null))
    }

    @Test
    fun zoomedOutTheHighlightsGoUnderTheLowestLayerOfPlaceNames() {
        // The place names are the top layers of each default style, over its points of interest and
        // road names: OpenFreeMap's (OpenMapTiles' `place`) and VersaTiles' (Shortbread's `place_labels`).
        assertEquals("label_other", placeNamesLayerOf(recordedStyleLayers("liberty")))
        assertEquals("place_other", placeNamesLayerOf(recordedStyleLayers("dark")))
        assertEquals("label-place-neighbourhood", placeNamesLayerOf(recordedStyleLayers("colorful")))
        assertEquals("label-place-neighbourhood", placeNamesLayerOf(recordedStyleLayers("colorful-dark")))
        // Offline region styles put low-zoom world-places (source "world") below roads and buildings;
        // highlights anchor under the regional place names instead.
        assertEquals("label_other", placeNamesLayerOf(regionStyleLayers("liberty")))
        assertEquals("place_other", placeNamesLayerOf(regionStyleLayers("dark")))
        // Only a symbol layer of names of places counts, the lowest of them.
        assertEquals(
            "place_other",
            placeNamesLayerOf(
                listOf(
                    StyleLayerRef("openmaptiles", "place", "place-dots", "circle"),
                    StyleLayerRef("openmaptiles", "poi", "poi", "symbol"),
                    StyleLayerRef("openmaptiles", "place", "place_other", "symbol"),
                    StyleLayerRef("openmaptiles", "place", "place_city", "symbol"),
                ),
            ),
        )
        // A style without place names: the highlights stay on top at every zoom.
        assertNull(
            placeNamesLayerOf(listOf(StyleLayerRef("openmaptiles", "poi", "poi", "symbol"), StyleLayerRef(null, null, "bg", "background"))),
        )
    }

    @Test
    fun overlaysGoAboveAllBaseGeometryAndUnderLabelsInEveryShippedStyle() {
        val expected =
            mapOf(
                "liberty" to "waterway_line_label",
                "dark" to "highway_name_other",
                "colorful" to "label-address-housenumber",
                "colorful-dark" to "label-address-housenumber",
            )
        val regionExpected =
            listOf(
                "liberty" to "waterway_line_label",
                "dark" to "highway_name_other",
            )
        val allStyles =
            expected.map { (name, anchor) -> name to (anchor to recordedStyleLayers(name)) } +
                regionExpected.map { (name, anchor) -> "regions/$name" to (anchor to regionStyleLayers(name)) }
        for ((style, pair) in allStyles) {
            val (expectedAnchor, layers) = pair
            val anchor = overlayAnchorOf(layers)
            assertEquals(expectedAnchor, anchor, style)
            val anchorIndex = layers.indexOfFirst { it.id == anchor }
            assertTrue(anchorIndex >= 0, style)
            // The anchor must not sit above street names or place names.
            streetNamesLayerOf(layers)?.let { streetNames ->
                val streetIndex = layers.indexOfFirst { it.id == streetNames }
                assertTrue(
                    anchorIndex <= streetIndex,
                    "$style anchor $anchor ($anchorIndex) is above street names $streetNames ($streetIndex)",
                )
            }
            placeNamesLayerOf(layers)?.let { placeNames ->
                val placeIndex = layers.indexOfFirst { it.id == placeNames }
                assertTrue(anchorIndex <= placeIndex, "$style anchor $anchor ($anchorIndex) is above place names $placeNames ($placeIndex)")
            }
            // Only border lines (which follow street names in OpenFreeMap Dark) may sit above the anchor.
            val nonSymbolNonBorderAbove =
                layers.drop(anchorIndex).filter { ref ->
                    !isAppMapLayer(ref.id) && ref.type != "symbol" && ref.sourceLayer !in BOUNDARY_SOURCE_LAYERS
                }
            assertEquals(emptyList(), nonSymbolNonBorderAbove, "$style has non-border, non-symbol base layers above $anchor")
            // Every non-border geometry layer sits strictly below the overlay anchor.
            val geometryAtOrAbove =
                layers.drop(anchorIndex).filter { it.type in OverlayGeometryTypes && it.sourceLayer !in BOUNDARY_SOURCE_LAYERS }
            assertEquals(emptyList(), geometryAtOrAbove, "$style has non-border geometry layers at/above $anchor")
        }
        // Border lines after street names do not push the anchor past those street names.
        assertEquals(
            "road-name",
            overlayAnchorOf(
                listOf(
                    StyleLayerRef("openmaptiles", "transportation", "road", "line"),
                    StyleLayerRef("openmaptiles", "transportation_name", "road-name", "symbol"),
                    StyleLayerRef("openmaptiles", "boundary", "boundary-state", "line"),
                    StyleLayerRef("openmaptiles", "place", "place-city", "symbol"),
                ),
            ),
        )
        assertEquals(
            "street-name",
            overlayAnchorOf(
                listOf(
                    StyleLayerRef("versatiles-shortbread", "streets", "road", "line"),
                    StyleLayerRef("versatiles-shortbread", "street_labels", "street-name", "symbol"),
                    StyleLayerRef("versatiles-shortbread", "boundaries", "boundary-country", "line"),
                    StyleLayerRef("versatiles-shortbread", "place_labels", "place-city", "symbol"),
                ),
            ),
        )
        // App-composed overlay/pin layers in the live style never shift the anchor.
        val libertyWithAppLayers =
            recordedStyleLayers("liberty") +
                listOf(
                    StyleLayerRef("transit", null, "${TILE_LAYER_PREFIX}transit", "raster"),
                    StyleLayerRef("panoramax", "sequences", "${STREET_PHOTOS_LAYER_PREFIX}sequences", "line"),
                    StyleLayerRef("pubky", null, "${APP_LAYER_PREFIX}places", "circle"),
                )
        assertEquals("waterway_line_label", overlayAnchorOf(libertyWithAppLayers))
        // User-added style with no symbols after its geometry: null (drawn at the top).
        assertNull(
            overlayAnchorOf(
                listOf(
                    StyleLayerRef(null, null, "bg", "background"),
                    StyleLayerRef("custom", null, "labels-under", "symbol"),
                    StyleLayerRef("custom", null, "tiles", "raster"),
                ),
            ),
        )
        assertNull(overlayAnchorOf(listOf(StyleLayerRef(null, null, "bg", "background"))))
        assertEquals(
            "top-label",
            overlayAnchorOf(
                listOf(
                    StyleLayerRef("custom", null, "early-label", "symbol"),
                    StyleLayerRef("custom", null, "dots", "circle"),
                    StyleLayerRef("custom", null, "top-label", "symbol"),
                ),
            ),
        )
    }

    @Test
    fun outdoorBadgesGoUnderStreetNamesAndOverThePointsOfInterestButStopsInEachDefaultStyle() {
        val expected =
            mapOf(
                "liberty" to "highway-name-path",
                "dark" to "highway_name_other",
                "colorful" to "label-motorway-shield",
                "colorful-dark" to "label-motorway-shield",
            )
        for ((style, names) in expected) {
            val layers = recordedStyleLayers(style)
            assertEquals(names, streetNamesLayerOf(layers), style)
            val ids = layers.map { it.id }
            // Every street name is placed before the badges, every point of interest after them.
            val streetNames = layers.filter { it.type == "symbol" && it.sourceLayer in setOf("transportation_name", "street_labels") }
            assertEquals(streetNames.minOf { ids.indexOf(it.id) }, ids.indexOf(names), style)
            val pois = layers.filter { it.sourceLayer in setOf("poi", "pois") }
            assertTrue(
                pois.all { ids.indexOf(it.id) < ids.indexOf(names) },
                "$style has a layer of points of interest over its street names",
            )
            // VersaTiles' stop icons stay over the badges: a stop is placed first.
            val stops = layers.filter { it.sourceLayer == "public_transport" }
            assertTrue(stops.all { ids.indexOf(it.id) > ids.indexOf(names) }, "$style has stop icons under its street names")
        }
        assertNull(streetNamesLayerOf(listOf(StyleLayerRef("openmaptiles", "place", "place_city", "symbol"))))
        // A line of the roads is no layer of names.
        assertNull(streetNamesLayerOf(listOf(StyleLayerRef("openmaptiles", "transportation_name", "road-name-casing", "line"))))
        // The app's own layers are not the style's.
        assertEquals(
            "road-name",
            streetNamesLayerOf(
                listOf(
                    StyleLayerRef("openmaptiles", "transportation_name", "${APP_LAYER_PREFIX}names", "symbol"),
                    StyleLayerRef("openmaptiles", "transportation_name", "road-name", "symbol"),
                ),
            ),
        )
    }

    @Test
    fun theHighlightsStartAtTheZoomOfThePubkyPlacesAndGoOverPlaceNamesFrom14() {
        // OpenMapTiles' tiles hold railway stations, halts and ferry terminals from zoom 12, the
        // zoom the Pubky places layer starts at.
        assertEquals(PoiZoom.None, poiZoomOf(11.99))
        assertEquals(PoiZoom.UnderPlaceNames, poiZoomOf(MapPlacesLayer.MIN_ZOOM))
        assertEquals(PoiZoom.UnderPlaceNames, poiZoomOf(13.99))
        assertEquals(PoiZoom.OverPlaceNames, poiZoomOf(14.0))
    }

    private val station = mapOf(12363833431 to mapOf("class" to "railway", "subclass" to "station"))
    private val cafe = mapOf(2708030951 to mapOf("class" to "cafe", "subclass" to "cafe"))

    /**
     * [poisFoundOf] on a map at [zoom] that reads [tiles] each time it is asked; its answers and asks.
     * A read made while [held] is set takes the tiles of its start and waits for [held] (once).
     */
    private class FoundPois(
        scope: TestScope,
        zoom: PoiZoom,
        var tiles: Map<Long, Map<String, String>>,
        var held: CompletableDeferred<Unit>? = null,
    ) {
        val zooms = MutableStateFlow(zoom)
        val places = MutableStateFlow(listOf<MapPlace>())
        val idle = MutableSharedFlow<Unit>()
        val answers = mutableListOf<Map<Long, Map<String, String>>>()
        var asks = 0

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                poisFoundOf(zooms, places, idle, empty = emptyMap()) {
                    asks++
                    val read = tiles
                    held?.also { held = null }?.await()
                    read
                }.collect { answers += it }
            }
        }
    }

    @Test
    fun zoomedOutUnder14ThePlacesAreDotsUntilTheMapRestsThenItsStationsAreHighlighted() =
        runTest {
            val map = FoundPois(this, PoiZoom.OverPlaceNames, tiles = station + cafe)
            // Asked at once, then each time the map is idle.
            assertEquals(listOf(station + cafe), map.answers)
            map.idle.emit(Unit)
            assertEquals(2, map.asks)
            // Zoomed out under 14 mid-gesture: the tiles of 14 still loaded hold the café, which the
            // highlights under 14 cannot draw; every place is a dot until the map rests.
            map.zooms.value = PoiZoom.UnderPlaceNames
            assertEquals(emptyMap(), map.answers.last())
            assertEquals(2, map.asks)
            // New places meanwhile are not asked of those tiles either.
            map.places.value = listOf(schober)
            assertEquals(emptyMap(), map.answers.last())
            assertEquals(2, map.asks)
            // Rested on the tiles of 13: only the station.
            map.tiles = station
            map.idle.emit(Unit)
            assertEquals(station, map.answers.last())
            // From then on new places are asked at once.
            map.places.value = listOf(schober, kunsthaus)
            assertEquals(4, map.asks)
        }

    @Test
    fun theMapComingToRestWhileTheFirstReadRunsAsksTheTilesOnceMoreWhenItEnds() =
        runTest {
            val held = CompletableDeferred<Unit>()
            val map = FoundPois(this, PoiZoom.OverPlaceNames, tiles = station, held = held)
            assertEquals(1, map.asks)
            // The read waits on the map; meanwhile the café's tile comes in and the map rests, twice.
            map.tiles = station + cafe
            map.idle.emit(Unit)
            map.idle.emit(Unit)
            held.complete(Unit)
            // Asked once more as soon as that read ends, not only after the user next moves the map.
            assertEquals(listOf(station, station + cafe), map.answers)
            assertEquals(2, map.asks)
        }

    @Test
    fun underTheZoomOfThePubkyPlacesNoneIsAskedAndZoomingInAsksAtOnce() =
        runTest {
            val map = FoundPois(this, PoiZoom.None, tiles = station)
            map.idle.emit(Unit)
            assertEquals(listOf(emptyMap<Long, Map<String, String>>()), map.answers)
            assertEquals(0, map.asks)
            // Zoomed in to 12: the stations are asked at once (a start at zoom 13 too).
            map.zooms.value = PoiZoom.UnderPlaceNames
            assertEquals(station, map.answers.last())
            // Zoomed in over 14, asked at once; zoomed out under 12, none.
            map.tiles = station + cafe
            map.zooms.value = PoiZoom.OverPlaceNames
            assertEquals(station + cafe, map.answers.last())
            map.zooms.value = PoiZoom.None
            assertEquals(emptyMap(), map.answers.last())
            assertEquals(2, map.asks)
        }

    /**
     * [eachStyleRead] of [PoiBase]s on a map whose style reads fail while [failing] is true; its answers and reads by
     * style URL. A read made while [held] is set waits for [held] and fails (once).
     */
    private class StyleBases(
        scope: TestScope,
        var failing: Boolean,
    ) {
        var held: CompletableDeferred<Unit>? = null
        val styles = MutableStateFlow<String?>(null)
        val idle = MutableSharedFlow<Unit>()
        val answers = mutableListOf<PoiBase?>()
        val reads = mutableListOf<String>()

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                eachStyleRead(styles, idle) { url ->
                    reads += url
                    val wait = held?.also { held = null }
                    if (wait != null) {
                        wait.await()
                        null
                    } else if (failing) {
                        null
                    } else {
                        baseOf(url)
                    }
                }.collect { answers += it }
            }
        }

        fun baseOf(url: String) = PoiBase(listOf(PoiSource("openmaptiles", "poi")), font = null, styleUrl = url, placeNames = null)
    }

    @Test
    fun aStyleWhoseReadFailedIsReadAgainOnceTheMapIsIdleUntilAReadSucceeds() =
        runTest {
            val map = StyleBases(this, failing = true)
            map.styles.value = LIBERTY
            assertEquals(listOf<PoiBase?>(null, null), map.answers)
            // Still failing on the next rest: read again, still none.
            map.idle.emit(Unit)
            assertEquals(listOf(LIBERTY, LIBERTY), map.reads)
            assertNull(map.answers.last())
            // The map can list the style's layers now: its sources are there on the next rest.
            map.failing = false
            map.idle.emit(Unit)
            assertEquals(map.baseOf(LIBERTY), map.answers.last())
            // Read, the style is not read again each time the map rests.
            map.idle.emit(Unit)
            map.idle.emit(Unit)
            assertEquals(3, map.reads.size)
        }

    @Test
    fun aStyleReadThatFailedWhileTheMapCameToRestIsReadAgainAtOnce() =
        runTest {
            val map = StyleBases(this, failing = false)
            val held = CompletableDeferred<Unit>()
            map.held = held
            map.styles.value = LIBERTY
            assertEquals(listOf(LIBERTY), map.reads)
            // The read waits on the map, which comes to rest meanwhile; then the read fails.
            map.idle.emit(Unit)
            held.complete(Unit)
            // Read again at once: the style's sources are there without the user moving the map.
            assertEquals(listOf(LIBERTY, LIBERTY), map.reads)
            assertEquals(listOf(null, null, map.baseOf(LIBERTY)), map.answers)
        }

    @Test
    fun aRestThatComesBeforeTheFirstUnitIsHandledIsNotLost() =
        runTest {
            // The helper on its own: a rest that comes while the collector still handles the first
            // Unit, before it ever suspends, is kept.
            val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
            var units = 0
            backgroundScope.launch {
                idle.nowAndOnEach().collect {
                    units++
                    if (units == 1) idle.tryEmit(Unit)
                }
            }
            runCurrent()
            assertEquals(2, units)
        }

    @Test
    fun aStyleReadOnceIsNotReadAgainAndAnotherStyleIsReadAtOnce() =
        runTest {
            val map = StyleBases(this, failing = false)
            // No style in place: none, nothing read.
            map.idle.emit(Unit)
            assertEquals(listOf<PoiBase?>(null), map.answers)
            assertEquals(emptyList<String>(), map.reads)
            map.styles.value = LIBERTY
            assertEquals(map.baseOf(LIBERTY), map.answers.last())
            map.idle.emit(Unit)
            assertEquals(listOf(LIBERTY), map.reads)
            // The dark style loading: none until it is ready, then read at once.
            map.styles.value = null
            assertNull(map.answers.last())
            map.styles.value = DARK
            assertEquals(map.baseOf(DARK), map.answers.last())
            assertEquals(listOf(LIBERTY, DARK), map.reads)
        }

    @Test
    fun aFailedReadIsNotRetriedForAStyleNoLongerInPlace() =
        runTest {
            val map = StyleBases(this, failing = true)
            map.styles.value = LIBERTY
            // The style went away before the map rested (another one loading): its retry is dropped.
            map.styles.value = null
            map.failing = false
            map.idle.emit(Unit)
            assertEquals(listOf(LIBERTY), map.reads)
            assertNull(map.answers.last())
            map.styles.value = DARK
            assertEquals(map.baseOf(DARK), map.answers.last())
            assertEquals(listOf(LIBERTY, DARK), map.reads)
        }

    @Test
    fun onlyHighlightsWhoseBaseSourceIsDrawnAreReturnedForTaps() {
        val hb = place("https://www.openstreetmap.org/node/1236383343")
        val found =
            mapOf(
                2708030951 to mapOf("class" to "cafe", "subclass" to "cafe"),
                37681273L to mapOf("subclass" to "museum"),
                12363833430 to mapOf("kind" to "station", "name" to "Zürich HB"),
            )
        val foundSources =
            mapOf(
                2708030951 to setOf("openmaptiles"),
                37681273L to setOf("other"),
                12363833430 to setOf("openmaptiles", "other"),
            )
        val places = listOf(schober, kunsthaus, hb, grossmuenster)
        val pois = pubkyPois(places, found, foundSources)
        assertEquals(
            listOf(setOf("openmaptiles"), setOf("other"), setOf("openmaptiles", "other")),
            pois.highlights.map { it.sources },
        )
        assertEquals(listOf(schober, hb), drawnHighlights(pois.highlights, setOf("openmaptiles")).map { it.place })
        assertEquals(listOf(kunsthaus, hb), drawnHighlights(pois.highlights, setOf("other")).map { it.place })
        assertEquals(emptyList(), drawnHighlights(pois.highlights, emptySet()))
        // A highlight with no recorded source is never treated as drawn.
        assertEquals(emptyList(), drawnHighlights(pubkyPois(places, found).highlights, setOf("openmaptiles")))

        val tiles = PoiTiles()
        tiles.base =
            PoiBase(
                listOf(PoiSource("openmaptiles", "poi"), PoiSource("other", "pois")),
                font = null,
                styleUrl = LIBERTY,
                placeNames = null,
            )
        tiles.found = FoundTiles(found, foundSources)
        tiles.drawnSources = setOf("openmaptiles")
        assertEquals(listOf(schober, hb), tiles.drawnHighlights(places).map { it.place })
        // Mid style switch: getBaseSource returned null, so drawnSources is empty while found still holds highlights.
        tiles.drawnSources = emptySet()
        assertEquals(listOf(schober, kunsthaus, hb), tiles.split(places).highlights.map { it.place })
        assertEquals(emptyList(), tiles.drawnHighlights(places))
        tiles.drawnSources = setOf("openmaptiles")
        tiles.base = null
        assertEquals(emptyList(), tiles.drawnHighlights(places))
    }

    @Test
    fun resolveVectorSourcesDeduplicatesAndSkipsMissingSources() {
        val lookups = mutableListOf<String>()
        val resolved =
            resolveVectorSources(
                listOf(
                    PoiSource("openmaptiles", "poi"),
                    PoiSource("openmaptiles", "poi_detail"),
                    PoiSource("missing", "pois"),
                ),
            ) { id ->
                lookups += id
                if (id == "openmaptiles") "vector:$id" else null
            }
        assertEquals(listOf("openmaptiles", "missing"), lookups)
        assertEquals(mapOf("openmaptiles" to "vector:openmaptiles"), resolved)
    }

    @Test
    fun placeDotFeaturesStampResolvedPlaceKindAndResolveTap() {
        val food = listOf("Thing", "Organization", "Place", "LocalBusiness", "FoodEstablishment")
        val restaurant =
            place(
                "https://www.openstreetmap.org/way/138960271",
                type = "Restaurant",
                typePath = food + "Restaurant",
            )
        val berlin = place("https://www.openstreetmap.org/node/240109189", type = "City")
        val places = listOf(schober, kunsthaus, restaurant, berlin, wikidata)

        val collection = placeDotFeatures(places)
        assertEquals(
            listOf("Cafe", "Culture", "Food", "Area", "Other"),
            collection.features.map { it.properties[PUBKY_PLACE_KIND_PROPERTY]?.jsonPrimitive?.contentOrNull },
        )
        assertEquals(
            restaurant,
            placeOfDot(listOf(collection.features[2].properties), PubkyPois(dots = places)),
        )
    }

    private companion object {
        const val LIBERTY = "https://tiles.openfreemap.org/styles/liberty"
        const val DARK = "https://tiles.openfreemap.org/styles/dark"
    }
}

/**
 * The layers of the default style [name], bottom up, as its server lists them (id, type, source,
 * source layer; recorded 2026-11-28 in src/commonTest/fixtures/style/layers.json).
 */
internal fun recordedStyleLayers(name: String): List<StyleLayerRef> =
    Json
        .parseToJsonElement(FileSystem.SYSTEM.read("src/commonTest/fixtures/style/layers.json".toPath()) { readUtf8() })
        .jsonObject
        .getValue(name)
        .jsonObject
        .getValue("layers")
        .jsonArray
        .map { layer ->
            val (id, type, source, sourceLayer) = layer.jsonArray.map { it.jsonPrimitive.contentOrNull }
            StyleLayerRef(source, sourceLayer, id.orEmpty(), type.orEmpty())
        }

internal fun regionStyleLayers(name: String): List<StyleLayerRef> =
    Json
        .parseToJsonElement(
            FileSystem.SYSTEM.read("../androidApp/src/main/assets/regions/style/$name.json".toPath()) { readUtf8() },
        ).jsonObject
        .getValue("layers")
        .jsonArray
        .map { elem ->
            val obj = elem.jsonObject
            StyleLayerRef(
                source = obj["source"]?.jsonPrimitive?.contentOrNull,
                sourceLayer = obj["source-layer"]?.jsonPrimitive?.contentOrNull,
                id = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }
