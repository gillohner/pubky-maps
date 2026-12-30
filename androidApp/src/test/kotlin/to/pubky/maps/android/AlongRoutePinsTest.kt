package to.pubky.maps.android

import android.graphics.Bitmap
import androidx.compose.runtime.Applier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.ALONG_ROUTE_PIN_PREFIX
import to.pubky.maps.map.ALONG_ROUTE_SELECTED_LAYER_ID
import to.pubky.maps.map.ALONG_ROUTE_SELECTED_RING_LAYER_ID
import to.pubky.maps.map.AlongRoutePins
import to.pubky.maps.map.AlongRoutePinsState
import to.pubky.maps.map.MapPinAndRouteOverlays
import to.pubky.maps.map.MapRouteUiState
import to.pubky.maps.map.SEARCH_RESULTS_LAYER_PREFIX
import to.pubky.maps.map.publishAlongRouteState
import to.pubky.maps.map.rememberAlongRouteSearchUi
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.VoiceQueryInput
import to.pubky.maps.search.AlongRouteController
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteSearch
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.ui.PubkyMapsTheme
import java.lang.reflect.Proxy
import kotlin.time.Instant

/**
 * Checks [AlongRoutePins] MapLibre layer definitions via subcomposition backed by
 * maplibre-compose's `MapNodeApplier` under Robolectric (including ensuring no `const(true)` filter).
 */
@RunWith(RobolectricTestRunner::class)
class AlongRoutePinsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun sampleFuelPrices(
        id: String,
        lat: Double,
        lon: Double,
        diesel: Double,
    ): FuelStationPrices =
        FuelStationPrices(
            station =
                FuelStation(
                    id = id,
                    country = "it",
                    lat = lat,
                    lon = lon,
                    brand = "Eni",
                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, diesel, selfServe = true)),
                ),
            meta =
                FuelCountryMeta(
                    country = "it",
                    sourceName = "MIMIT",
                    sourceUrl = "https://carburanti.mise.gov.it/",
                    rhythmHours = 36,
                    priceRhythmHours = 168,
                    fetchedAt = 1_796_996_400L,
                    file = "it.json.gz",
                ),
        )

    private fun sampleResults(): List<AlongRoutePlace> =
        (1..8).map { i ->
            val lat = 45.46 + i * 0.004
            val lon = 9.19 + i * 0.004
            val prices = sampleFuelPrices("s$i", lat, lon, 1.659 + i * 0.01)
            AlongRoutePlace(
                result =
                    SearchResult(
                        place =
                            PlaceRef(
                                uri = "osm:node/$i",
                                name = "Station $i",
                                point = GeoPoint(lat, lon),
                                osm = OsmId(OsmType.Node, i.toLong()),
                                source = PlaceSource.Map,
                            ),
                        kind = PlaceKind.Fuel,
                        fuelPrices = prices,
                    ),
                detourMeters = i * 40.0,
                alongMeters = i * 400.0,
                detourSeconds = i * 60.0,
                fuelPrices = prices,
            )
        }

    private fun pinsState(state: AlongRouteState): AlongRoutePinsState =
        AlongRoutePinsState(
            state = state,
            onSelectPlace = {},
        )

    @Test
    fun tilesPageWithoutResultsAddsNoLayers() {
        val layers =
            composeLayerMap(waitForNonEmpty = false) {
                AlongRoutePins(
                    pinsState = rememberUpdatedState(pinsState(AlongRouteState(open = true))),
                    dark = false,
                    satellite = false,
                )
            }
        assertTrue("expected no pin layers on tiles view, got $layers", layers.isEmpty())
    }

    @Test
    fun eightResultsAddOneLayerPerPinFilteredByTapKey() {
        val results = sampleResults()
        val unpickedLayers =
            composeLayerMap(waitForNonEmpty = true) {
                PubkyMapsTheme(darkTheme = false) {
                    AlongRoutePins(
                        pinsState =
                            rememberUpdatedState(
                                pinsState(
                                    AlongRouteState(
                                        open = true,
                                        query = "Fuel",
                                        activeTile = AlongRouteTile.Fuel,
                                        activeFuelGrade = FuelGrade.Diesel,
                                        results = results,
                                    ),
                                ),
                            ),
                        dark = false,
                        satellite = false,
                        nowEpochSec = 1_797_000_000L,
                    )
                }
            }
        for (i in 1..8) {
            val uri = "osm:node/$i"
            val layer = unpickedLayers["$ALONG_ROUTE_PIN_PREFIX$uri"]
            assertNotNull("missing layer for pin $uri in ${unpickedLayers.keys}", layer)
            assertEquals("symbol", layer!!.getString("type"))
            val filterJson = layer.getJSONArray("filter").toString().replace("\\/", "/")
            assertTrue("expected tap-key filter for $uri, got $filterJson", filterJson.contains(uri))
            val layout = layer.getJSONObject("layout")
            assertEquals("expected non-overlapping placement for pill $uri", false, layout.getBoolean("icon-allow-overlap"))
            assertEquals("expected placement participation for pill $uri", false, layout.getBoolean("icon-ignore-placement"))
        }
        val layerIds = unpickedLayers.keys.toList()
        val dearestIdx = layerIds.indexOf("${ALONG_ROUTE_PIN_PREFIX}osm:node/8")
        val cheapestIdx = layerIds.indexOf("${ALONG_ROUTE_PIN_PREFIX}osm:node/1")
        assertTrue(
            "expected descending price order so cheapest is composed last ($layerIds)",
            dearestIdx in 0 until cheapestIdx,
        )
        assertTrue(!unpickedLayers.containsKey(ALONG_ROUTE_SELECTED_LAYER_ID))
    }

    @Test
    fun selectingPinAddsRingAndSelectedLayerOnDarkSatellite() {
        val results = sampleResults()
        val pickedLayers =
            composeLayerMap(waitForNonEmpty = true) {
                PubkyMapsTheme(darkTheme = true) {
                    AlongRoutePins(
                        pinsState =
                            rememberUpdatedState(
                                pinsState(
                                    AlongRouteState(
                                        open = true,
                                        query = "Fuel",
                                        activeTile = AlongRouteTile.Fuel,
                                        activeFuelGrade = FuelGrade.Diesel,
                                        results = results,
                                        selectedUri = "osm:node/3",
                                    ),
                                ),
                            ),
                        dark = true,
                        satellite = true,
                        nowEpochSec = 1_797_000_000L,
                    )
                }
            }
        val ring = pickedLayers[ALONG_ROUTE_SELECTED_RING_LAYER_ID]
        val picked = pickedLayers[ALONG_ROUTE_SELECTED_LAYER_ID]
        assertNotNull("missing selected ring layer", ring)
        assertNotNull("missing selected symbol layer", picked)
        assertEquals("circle", ring!!.getString("type"))
        assertEquals("symbol", picked!!.getString("type"))
    }

    @Test
    fun unpricedStopsComposeBestRankLastSoOnRouteWinsPlacement() {
        val stops =
            listOf(
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place =
                                PlaceRef(
                                    "osm:node/1",
                                    "On-Route Café",
                                    GeoPoint(45.465, 9.195),
                                    OsmId(OsmType.Node, 1),
                                    PlaceSource.Map,
                                ),
                            kind = PlaceKind.Cafe,
                        ),
                    detourMeters = 10.0,
                    alongMeters = 300.0,
                    detourSeconds = 10.0,
                ),
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place = PlaceRef("osm:node/2", "Slower Café", GeoPoint(45.465, 9.195), OsmId(OsmType.Node, 2), PlaceSource.Map),
                            kind = PlaceKind.Cafe,
                        ),
                    detourMeters = 200.0,
                    alongMeters = 900.0,
                    detourSeconds = 240.0,
                ),
            )
        val layers =
            composeLayerMap(waitForNonEmpty = true) {
                PubkyMapsTheme(darkTheme = false) {
                    AlongRoutePins(
                        pinsState =
                            rememberUpdatedState(
                                pinsState(
                                    AlongRouteState(
                                        open = true,
                                        query = "Coffee",
                                        activeTile = AlongRouteTile.Coffee,
                                        results = stops,
                                    ),
                                ),
                            ),
                        dark = false,
                        satellite = false,
                        nowEpochSec = 1_797_000_000L,
                    )
                }
            }
        val layerIds = layers.keys.toList()
        val worseIdx = layerIds.indexOf("${ALONG_ROUTE_PIN_PREFIX}osm:node/2")
        val bestIdx = layerIds.indexOf("${ALONG_ROUTE_PIN_PREFIX}osm:node/1")
        assertTrue(
            "expected worse unpriced stop before better On-route stop so better stop wins placement ($layerIds)",
            worseIdx in 0 until bestIdx,
        )
        assertEquals(false, layers["${ALONG_ROUTE_PIN_PREFIX}osm:node/1"]!!.getJSONObject("layout").getBoolean("icon-allow-overlap"))
        assertEquals(false, layers["${ALONG_ROUTE_PIN_PREFIX}osm:node/2"]!!.getJSONObject("layout").getBoolean("icon-allow-overlap"))
    }

    @Test
    fun nonFuelStopsWithoutDetourTimeUseIconPinsSafely() {
        val stops =
            listOf(
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place =
                                PlaceRef(
                                    "osm:node/42",
                                    "Corner Café",
                                    GeoPoint(45.465, 9.195),
                                    OsmId(OsmType.Node, 42),
                                    PlaceSource.Map,
                                ),
                            kind = PlaceKind.Cafe,
                        ),
                    detourMeters = 120.0,
                    alongMeters = 500.0,
                    detourSeconds = null,
                ),
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place =
                                PlaceRef(
                                    "osm:node/43",
                                    "Side Bakery",
                                    GeoPoint(45.466, 9.196),
                                    OsmId(OsmType.Node, 43),
                                    PlaceSource.Map,
                                ),
                            kind = PlaceKind.Bakery,
                        ),
                    detourMeters = 140.0,
                    alongMeters = 700.0,
                    detourSeconds = null,
                ),
            )
        val layers =
            composeLayerMap(waitForNonEmpty = true) {
                PubkyMapsTheme(darkTheme = false) {
                    AlongRoutePins(
                        pinsState =
                            rememberUpdatedState(
                                pinsState(
                                    AlongRouteState(
                                        open = true,
                                        query = "Coffee",
                                        activeTile = AlongRouteTile.Coffee,
                                        results = stops,
                                        selectedUri = "osm:node/42",
                                    ),
                                ),
                            ),
                        dark = false,
                        satellite = false,
                        nowEpochSec = 1_797_000_000L,
                    )
                }
            }
        assertNull("picked stop must have only its picked layer", layers["${ALONG_ROUTE_PIN_PREFIX}osm:node/42"])
        assertNotNull("expected unpicked fallback layer", layers["${ALONG_ROUTE_PIN_PREFIX}osm:node/43"])
        assertNotNull("expected picked fallback ring layer", layers[ALONG_ROUTE_SELECTED_RING_LAYER_ID])
        assertNotNull("expected picked fallback icon layer", layers[ALONG_ROUTE_SELECTED_LAYER_ID])
    }

    @Test
    fun rerankingKeepsEachLayerBoundToItsStationTapKey() {
        val first = sampleResults().take(2)
        val stateHolder =
            mutableStateOf(
                AlongRouteState(
                    open = true,
                    query = "Fuel",
                    activeTile = AlongRouteTile.Fuel,
                    activeFuelGrade = FuelGrade.Diesel,
                    results = first,
                ),
            )
        lateinit var readLayers: () -> Map<String, JSONObject>
        val layersBefore =
            composeLayerMap(waitForNonEmpty = true, onController = { readLayers = it }) {
                PubkyMapsTheme(darkTheme = false) {
                    AlongRoutePins(
                        pinsState = rememberUpdatedState(pinsState(stateHolder.value)),
                        dark = false,
                        satellite = false,
                        nowEpochSec = 1_797_000_000L,
                    )
                }
            }
        assertTrue(
            layersBefore["${ALONG_ROUTE_PIN_PREFIX}osm:node/1"]!!
                .getJSONArray(
                    "filter",
                ).toString()
                .replace("\\/", "/")
                .contains("osm:node/1"),
        )
        assertTrue(
            layersBefore["${ALONG_ROUTE_PIN_PREFIX}osm:node/2"]!!
                .getJSONArray(
                    "filter",
                ).toString()
                .replace("\\/", "/")
                .contains("osm:node/2"),
        )

        compose.runOnIdle {
            stateHolder.value = stateHolder.value.copy(results = first.reversed())
        }
        compose.waitForIdle()
        val layersAfter = readLayers()
        assertTrue(
            layersAfter["${ALONG_ROUTE_PIN_PREFIX}osm:node/1"]!!
                .getJSONArray(
                    "filter",
                ).toString()
                .replace("\\/", "/")
                .contains("osm:node/1"),
        )
        assertTrue(
            layersAfter["${ALONG_ROUTE_PIN_PREFIX}osm:node/2"]!!
                .getJSONArray(
                    "filter",
                ).toString()
                .replace("\\/", "/")
                .contains("osm:node/2"),
        )
    }

    @Test
    fun staleOrMissingGradePricesFallBackAndOrderCheapestLastWithPlacementPriority() {
        val freshTime = 1_797_000_000L
        val staleTime = 1_797_000_000L + 40L * 3600L
        val meta =
            FuelCountryMeta(
                country = "dk",
                sourceName = "OK, Shell & Q8/F24",
                sourceUrl = "https://mobility-prices.ok.dk/",
                rhythmHours = 24,
                priceRhythmHours = 168,
                fetchedAt = 1_796_996_400L,
                file = "dk.json.gz",
            )
        val cheapPetrol =
            FuelStationPrices(
                FuelStation(
                    "dk1",
                    "dk",
                    55.68,
                    12.57,
                    brand = "OK",
                    prices = listOf(FuelPriceEntry(FuelGrade.Petrol95, 13.49, currency = "DKK")),
                ),
                meta,
            )
        val priceyPetrol =
            FuelStationPrices(
                FuelStation(
                    "dk2",
                    "dk",
                    55.69,
                    12.58,
                    brand = "Shell",
                    prices = listOf(FuelPriceEntry(FuelGrade.Petrol95, 14.19, currency = "DKK")),
                ),
                meta,
            )
        val dieselOnly =
            FuelStationPrices(
                FuelStation(
                    "dk3",
                    "dk",
                    55.70,
                    12.59,
                    brand = "Q8",
                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 12.99, currency = "DKK")),
                ),
                meta,
            )
        val items =
            listOf(
                AlongRoutePlace(
                    SearchResult(
                        place = PlaceRef("osm:node/101", "OK", GeoPoint(55.68, 12.57), OsmId(OsmType.Node, 101), PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                        fuelPrices = cheapPetrol,
                    ),
                    detourMeters = 40.0,
                    alongMeters = 500.0,
                    detourSeconds = null,
                    fuelPrices = cheapPetrol,
                ),
                AlongRoutePlace(
                    SearchResult(
                        place = PlaceRef("osm:node/102", "Shell", GeoPoint(55.69, 12.58), OsmId(OsmType.Node, 102), PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                        fuelPrices = priceyPetrol,
                    ),
                    detourMeters = 60.0,
                    alongMeters = 900.0,
                    detourSeconds = null,
                    fuelPrices = priceyPetrol,
                ),
                AlongRoutePlace(
                    SearchResult(
                        place = PlaceRef("osm:node/103", "Q8", GeoPoint(55.70, 12.59), OsmId(OsmType.Node, 103), PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                        fuelPrices = dieselOnly,
                    ),
                    detourMeters = 80.0,
                    alongMeters = 1_200.0,
                    detourSeconds = 120.0,
                    fuelPrices = dieselOnly,
                ),
            )
        val nowState = mutableLongStateOf(freshTime)
        val selectedState = mutableStateOf<String?>(null)
        lateinit var readLayers: () -> Map<String, JSONObject>
        val freshLayers =
            composeLayerMap(waitForNonEmpty = true, onController = { readLayers = it }) {
                CompositionLocalProvider(
                    LocalDensity provides Density(2f, fontScale = 2.0f),
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                ) {
                    PubkyMapsTheme(darkTheme = false) {
                        AlongRoutePins(
                            pinsState =
                                rememberUpdatedState(
                                    pinsState(
                                        AlongRouteState(
                                            open = true,
                                            query = "Fuel",
                                            activeTile = AlongRouteTile.Fuel,
                                            activeFuelGrade = FuelGrade.Petrol95,
                                            results = items,
                                            selectedUri = selectedState.value,
                                        ),
                                    ),
                                ),
                            dark = false,
                            satellite = false,
                            nowEpochSec = nowState.longValue,
                        )
                    }
                }
            }

        // Fresh: Diesel-only station (103) lacks active grade so it renders "+2 min" detour pill yielding to price pills;
        // cheapest Petrol95 pill (101) composes last.
        val freshIds = freshLayers.keys.toList()
        val unpricedIdx = freshIds.indexOf("${ALONG_ROUTE_PIN_PREFIX}osm:node/103")
        val priceyIdx = freshIds.indexOf("${ALONG_ROUTE_PIN_PREFIX}osm:node/102")
        val cheapestIdx = freshIds.indexOf("${ALONG_ROUTE_PIN_PREFIX}osm:node/101")
        assertTrue(
            "Expected unpriced -> pricey -> cheapest layer order, got $freshIds",
            unpricedIdx in 0 until priceyIdx && priceyIdx < cheapestIdx,
        )
        assertEquals(false, freshLayers["${ALONG_ROUTE_PIN_PREFIX}osm:node/103"]!!.getJSONObject("layout").getBoolean("icon-allow-overlap"))
        assertEquals(false, freshLayers["${ALONG_ROUTE_PIN_PREFIX}osm:node/101"]!!.getJSONObject("layout").getBoolean("icon-allow-overlap"))

        // Selecting pricey station keeps picked pin overlapping with placement participation.
        compose.runOnIdle { selectedState.value = "osm:node/102" }
        compose.waitForIdle()
        val pickedLayers = readLayers()
        val selectedLayout = pickedLayers[ALONG_ROUTE_SELECTED_LAYER_ID]!!.getJSONObject("layout")
        assertEquals(true, selectedLayout.getBoolean("icon-allow-overlap"))
        assertEquals(false, selectedLayout.getBoolean("icon-ignore-placement"))

        // Past source rhythm: priced stations drop to plain icons (no detours -> overlap allowed) while 103 keeps its "+2 min" pill.
        compose.runOnIdle {
            selectedState.value = null
            nowState.longValue = staleTime
        }
        compose.waitForIdle()
        val staleLayers = readLayers()
        assertEquals(true, staleLayers["${ALONG_ROUTE_PIN_PREFIX}osm:node/101"]!!.getJSONObject("layout").getBoolean("icon-allow-overlap"))
        assertEquals(false, staleLayers["${ALONG_ROUTE_PIN_PREFIX}osm:node/103"]!!.getJSONObject("layout").getBoolean("icon-allow-overlap"))
    }

    @Test
    fun overlayHostHidesSearchPinsWhileAlongResultsShowAndSkipsGpsFixRecompositions() {
        val ui =
            MapRouteUiState(
                tappedState = mutableStateOf(null),
                routeHostPlaceState = mutableStateOf(null),
                choosingEndState = mutableStateOf(null),
                pickingMapEndState = mutableStateOf(null),
                pickingAreaState = mutableStateOf(false),
                trackMarkState = mutableStateOf(null),
                savedPinJobState = mutableStateOf(null),
                onMapRoutePickState = mutableStateOf(null),
                guidedTappedPlaceState = mutableStateOf(null),
                mapDataShown = mutableStateOf(false),
                uncoveredMapState = mutableStateOf<Pair<String, DpRect>?>(null),
                sheetAtTopState = mutableStateOf(false),
                cardCoverState = mutableStateOf<Dp?>(null),
                trackCardPlacedForState = mutableLongStateOf(-1L),
                sheetMovedState = mutableStateOf(false),
            )
        val priorSearchResult =
            SearchResult(
                place = PlaceRef("osm:node/901", "Prior Cafe", GeoPoint(45.46, 9.19), OsmId(OsmType.Node, 901), PlaceSource.Map),
                kind = PlaceKind.Cafe,
            )
        val emptySearch =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.test")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "https://pinakes.test")
            }
        val gpsTick = mutableIntStateOf(0)
        val alongStateHolder = mutableStateOf(AlongRouteState(open = false))
        var overlayHostCompositions = 0
        lateinit var readLayers: () -> Map<String, JSONObject>

        val styleBindingClass = Class.forName("org.maplibre.compose.style.StyleBinding")
        val styleNodeClass = Class.forName("org.maplibre.compose.style.StyleNode")
        val applierClass = Class.forName("org.maplibre.compose.style.MapNodeApplier")
        val layerNodeClass = Class.forName("org.maplibre.compose.style.LayerNode")

        @Suppress("UNCHECKED_CAST")
        val localStyleNode =
            Class
                .forName("org.maplibre.compose.style.RememberStyleCompositionKt")
                .getMethod("getLocalStyleNode")
                .invoke(null) as ProvidableCompositionLocal<Any>
        val styleBinding = stubStyleBinding(styleBindingClass)
        val resolvedImageClass = Class.forName("org.maplibre.compose.map.ResolvedStyleImage")
        val resolvedImageCompanion = resolvedImageClass.getField("Companion").get(null)
        val imageStretchClass = Class.forName("org.maplibre.compose.util.ImageStretch")
        val fromBitmapDefault =
            resolvedImageCompanion.javaClass.getMethod(
                "fromBitmap\$default",
                resolvedImageCompanion.javaClass,
                ImageBitmap::class.java,
                Boolean::class.javaPrimitiveType,
                imageStretchClass,
                Int::class.javaPrimitiveType,
                Any::class.java,
            )
        val dummyBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        val dummyImage = fromBitmapDefault.invoke(null, resolvedImageCompanion, dummyBitmap, false, null, 6, null)!!
        val prepareImage: suspend (Any?) -> Any? = { dummyImage }
        val publish: (Any?) -> Unit = {}
        val getChildren = styleNodeClass.getMethod("getChildren")
        val getDefinition = layerNodeClass.getMethod("getDefinition")
        var styleNode: Any? = null

        readLayers = {
            val node = styleNode
            if (node == null) {
                emptyMap()
            } else {
                val children = getChildren.invoke(node) as List<*>
                children.filter { layerNodeClass.isInstance(it) }.associate { layerNode ->
                    val def = getDefinition.invoke(layerNode)!!
                    val id = def.javaClass.getMethod("getId").invoke(def) as String
                    val value = def.javaClass.getMethod("getValue").invoke(def)!!
                    id to JSONObject(value.toString())
                }
            }
        }

        compose.setContent {
            val scope = rememberCoroutineScope()
            val directions = remember { DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, scope) }
            val alongController =
                remember {
                    AlongRouteController(
                        AlongRouteSearch(emptySearch, io = Dispatchers.Unconfined),
                        { emptyList() },
                        scope,
                    )
                }
            val tick = gpsTick.intValue
            val voice = VoiceQueryInput { _ -> }
            val searchUi =
                rememberAlongRouteSearchUi(
                    alongController = alongController,
                    alongState = alongStateHolder.value,
                    directions = directions,
                    voiceInput = voice,
                    now = Instant.fromEpochSeconds(1_797_000_000L + tick),
                )
            SideEffect {
                publishAlongRouteState(ui, searchUi)
            }
            val parentContext = rememberCompositionContext()
            DisposableEffect(Unit) {
                val node =
                    styleNodeClass
                        .getConstructor(
                            styleBindingClass,
                            CoroutineScope::class.java,
                            Set::class.java,
                            Set::class.java,
                            Function2::class.java,
                            Function1::class.java,
                        ).newInstance(styleBinding, scope, emptySet<String>(), emptySet<String>(), prepareImage, publish)
                styleNode = node
                @Suppress("UNCHECKED_CAST")
                val applier = applierClass.getConstructor(styleNodeClass).newInstance(node) as Applier<Any?>
                val subComposition = Composition(applier, parentContext)
                subComposition.setContent {
                    CompositionLocalProvider(localStyleNode provides node) {
                        PubkyMapsTheme(darkTheme = false) {
                            overlayHostCompositions += 1
                            MapPinAndRouteOverlays(
                                routePoints = listOf(GeoPoint(45.45, 9.18), GeoPoint(45.48, 9.21)),
                                routeKey = "1/test",
                                routeDrawn = true,
                                onRouteDrawn = {},
                                routeStart = GeoPoint(45.45, 9.18),
                                visibleStops = emptyList<RouteStop>() to 1,
                                onSelectStop = null,
                                markedStep = null,
                                savedPins = emptyList(),
                                onSelectSavedPin = {},
                                pinnedPoint = null,
                                grownPin = null,
                                onGrownPinChange = {},
                                searchResults = listOf(priorSearchResult),
                                selectedSearchResult = null,
                                pinsUnderPage = false,
                                onSelectSearchResult = {},
                                alongRoutePins = ui.alongRoutePinsState,
                            )
                            AlongRoutePins(
                                pinsState = ui.alongRoutePinsState,
                                dark = false,
                                satellite = false,
                                nowEpochSec = 1_797_000_000L,
                            )
                        }
                    }
                }
                onDispose {
                    subComposition.dispose()
                    styleNodeClass.getMethod("close").invoke(node)
                    styleNode = null
                }
            }
        }
        compose.waitUntil(5_000) { readLayers().containsKey("${SEARCH_RESULTS_LAYER_PREFIX}cafe") }
        assertEquals(1, overlayHostCompositions)

        // 10 GPS fixes while along-route search is closed must never recompose the map layer host.
        for (i in 1..10) {
            compose.runOnIdle { gpsTick.intValue = i }
            compose.waitForIdle()
        }
        assertEquals(1, overlayHostCompositions)

        // Showing along-route results hides prior search pins and draws along-route pins without recomposing the host.
        val alongResults = sampleResults().take(2)
        compose.runOnIdle {
            alongStateHolder.value =
                AlongRouteState(
                    open = true,
                    query = "Fuel",
                    activeTile = AlongRouteTile.Fuel,
                    activeFuelGrade = FuelGrade.Diesel,
                    results = alongResults,
                )
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            val layers = readLayers()
            layers.containsKey("${ALONG_ROUTE_PIN_PREFIX}osm:node/1") &&
                !layers.containsKey("${SEARCH_RESULTS_LAYER_PREFIX}cafe")
        }
        assertEquals(1, overlayHostCompositions)

        // 10 GPS fixes while along-route results show must also never recompose the map layer host.
        for (i in 11..20) {
            compose.runOnIdle { gpsTick.intValue = i }
            compose.waitForIdle()
        }
        assertEquals(1, overlayHostCompositions)

        // Closing along-route search restores prior search pins.
        compose.runOnIdle {
            alongStateHolder.value = AlongRouteState(open = false)
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { readLayers().containsKey("${SEARCH_RESULTS_LAYER_PREFIX}cafe") }
    }

    private fun composeLayerMap(
        waitForNonEmpty: Boolean,
        onController: ((() -> Map<String, JSONObject>) -> Unit)? = null,
        content: @Composable () -> Unit,
    ): Map<String, JSONObject> {
        val styleBindingClass = Class.forName("org.maplibre.compose.style.StyleBinding")
        val styleNodeClass = Class.forName("org.maplibre.compose.style.StyleNode")
        val applierClass = Class.forName("org.maplibre.compose.style.MapNodeApplier")
        val layerNodeClass = Class.forName("org.maplibre.compose.style.LayerNode")

        @Suppress("UNCHECKED_CAST")
        val localStyleNode =
            Class
                .forName("org.maplibre.compose.style.RememberStyleCompositionKt")
                .getMethod("getLocalStyleNode")
                .invoke(null) as ProvidableCompositionLocal<Any>
        val styleBinding = stubStyleBinding(styleBindingClass)
        val resolvedImageClass = Class.forName("org.maplibre.compose.map.ResolvedStyleImage")
        val resolvedImageCompanion = resolvedImageClass.getField("Companion").get(null)
        val imageStretchClass = Class.forName("org.maplibre.compose.util.ImageStretch")
        val fromBitmapDefault =
            resolvedImageCompanion.javaClass.getMethod(
                "fromBitmap\$default",
                resolvedImageCompanion.javaClass,
                ImageBitmap::class.java,
                Boolean::class.javaPrimitiveType,
                imageStretchClass,
                Int::class.javaPrimitiveType,
                Any::class.java,
            )
        val dummyBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        val dummyImage = fromBitmapDefault.invoke(null, resolvedImageCompanion, dummyBitmap, false, null, 6, null)!!
        val prepareImage: suspend (Any?) -> Any? = { dummyImage }
        val publish: (Any?) -> Unit = {}
        val getChildren = styleNodeClass.getMethod("getChildren")
        val getDefinition = layerNodeClass.getMethod("getDefinition")
        var styleNode: Any? = null

        fun currentLayers(): Map<String, JSONObject> {
            val node = styleNode ?: return emptyMap()
            val children = getChildren.invoke(node) as List<*>
            return children.filter { layerNodeClass.isInstance(it) }.associate { layerNode ->
                val def = getDefinition.invoke(layerNode)!!
                val id = def.javaClass.getMethod("getId").invoke(def) as String
                val value = def.javaClass.getMethod("getValue").invoke(def)!!
                val layer = JSONObject(value.toString())
                assertTrue(
                    "filter of $id must be left out or an array: $layer",
                    !layer.has("filter") || layer.optJSONArray("filter") != null,
                )
                id to layer
            }
        }

        compose.setContent {
            val parentContext = rememberCompositionContext()
            val scope = rememberCoroutineScope()
            DisposableEffect(Unit) {
                val node =
                    styleNodeClass
                        .getConstructor(
                            styleBindingClass,
                            CoroutineScope::class.java,
                            Set::class.java,
                            Set::class.java,
                            Function2::class.java,
                            Function1::class.java,
                        ).newInstance(styleBinding, scope, emptySet<String>(), emptySet<String>(), prepareImage, publish)
                styleNode = node
                @Suppress("UNCHECKED_CAST")
                val applier = applierClass.getConstructor(styleNodeClass).newInstance(node) as Applier<Any?>
                val subComposition = Composition(applier, parentContext)
                subComposition.setContent {
                    CompositionLocalProvider(localStyleNode provides node) {
                        content()
                    }
                }
                onDispose {
                    subComposition.dispose()
                    styleNodeClass.getMethod("close").invoke(node)
                    styleNode = null
                }
            }
        }
        if (waitForNonEmpty) {
            compose.waitUntil(5_000) { currentLayers().isNotEmpty() }
        } else {
            compose.waitForIdle()
        }
        onController?.invoke(::currentLayers)
        return currentLayers()
    }

    private fun stubStyleBinding(styleBindingClass: Class<*>): Any =
        Proxy.newProxyInstance(
            styleBindingClass.classLoader,
            arrayOf(styleBindingClass),
        ) { _, method, _ ->
            when (method.name) {
                "getBaseLayers" -> emptyList<Any>()

                "getBaseSources" -> emptyMap<String, Any>()

                "sourceIds", "layerIds" -> emptyList<String>()

                "isLoaded", "addLayer", "addSource", "addGeoJsonSource" -> true

                "layerExists", "sourceExists", "imageExists", "removeImage" -> false

                "getSupportsPlacementTransitions",
                "getSupportsSky",
                "getSupportsProjection",
                "getSupportsCustomDemEncoding",
                "getSupportsRasterDemScheme",
                -> false

                "getAnimatorDurationScale" -> 1f

                else -> null
            }
        }
}
