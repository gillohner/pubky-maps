package to.pubky.maps.android

import android.graphics.Bitmap
import androidx.compose.runtime.Applier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MAP_FUEL_LAYER_PREFIX
import to.pubky.maps.map.MAP_FUEL_MIN_ZOOM
import to.pubky.maps.map.MapFuelOverlayState
import to.pubky.maps.map.MapFuelPin
import to.pubky.maps.map.MapFuelPins
import to.pubky.maps.map.MapPinAndRouteOverlays
import to.pubky.maps.map.SAVED_PLACES_LAYER_ID
import to.pubky.maps.map.SEARCH_RESULTS_LAYER_PREFIX
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchResult
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.SavedEntry
import java.lang.reflect.Proxy
import kotlin.math.nextDown

@RunWith(RobolectricTestRunner::class)
class MapFuelPinsComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val meta =
        FuelCountryMeta(
            country = "it",
            sourceName = "MIMIT",
            sourceUrl = "https://www.mimit.gov.it/",
            rhythmHours = 60,
            priceRhythmHours = 168,
            fetchedAt = 1_800_000_000L,
            file = "it-12345678.json.gz",
        )

    private fun pin(
        id: String,
        price: Double,
        isCheapest: Boolean,
    ) = MapFuelPin(
        station =
            FuelStation(
                id = id,
                country = "it",
                lat = 45.4642,
                lon = 9.1900,
                brand = "Eni",
                name = "Station $id",
                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, price)),
            ),
        meta = meta,
        entry = FuelPriceEntry(FuelGrade.Diesel, price),
        label = "€$price",
        isCheapest = isCheapest,
    )

    @Test
    fun mapFuelPinsComposeDescendingSoCheapestWinsWithNonOverlapAndMinZoomFifteen() {
        val expensive = pin("exp", 1.799, isCheapest = false)
        val cheap = pin("cheap", 1.599, isCheapest = true)
        val overlayState = mutableStateOf(MapFuelOverlayState(pins = listOf(cheap, expensive)))
        val layers =
            composeOrderedLayers {
                PubkyMapsTheme(darkTheme = false) {
                    MapFuelPins(
                        overlayState = overlayState,
                        dark = false,
                        satellite = false,
                        onSelect = {},
                    )
                }
            }

        val fuelLayers = layers.filter { it.first.startsWith(MAP_FUEL_LAYER_PREFIX) }
        assertEquals(
            listOf("${MAP_FUEL_LAYER_PREFIX}pill-fuel:it:exp", "${MAP_FUEL_LAYER_PREFIX}pill-fuel:it:cheap"),
            fuelLayers.map { it.first },
        )
        val expectedMinZoom = MAP_FUEL_MIN_ZOOM.toFloat().nextDown().toDouble()
        for ((_, layer) in fuelLayers) {
            assertEquals(expectedMinZoom, layer.getDouble("minzoom"), 1e-6)
            val layout = layer.getJSONObject("layout")
            assertFalse(layout.optBoolean("icon-allow-overlap", true))
            assertFalse(layout.optBoolean("icon-ignore-placement", true))
        }
    }

    @Test
    fun mapFuelPinsSitBelowSavedAndSearchPinsInOverlayOrder() {
        val cheap = pin("cheap", 1.599, isCheapest = true)
        val stop = GeoPoint(45.4642, 9.1900)
        val place =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/100",
                name = "Eni",
                point = stop,
                osm = null,
                source = PlaceSource.Map,
            )
        val overlayState = mutableStateOf(MapFuelOverlayState(pins = listOf(cheap)))
        val layers =
            composeOrderedLayers {
                PubkyMapsTheme(darkTheme = false) {
                    MapPinAndRouteOverlays(
                        routePoints = null,
                        routeKey = null,
                        routeDrawn = true,
                        onRouteDrawn = {},
                        routeStart = null,
                        visibleStops = emptyList<RouteStop>() to 0,
                        onSelectStop = null,
                        markedStep = null,
                        savedPins = listOf(SavedEntry(place.uri, Kept.Phone, place.name, point = stop)),
                        onSelectSavedPin = {},
                        pinnedPoint = null,
                        grownPin = null,
                        onGrownPinChange = {},
                        searchResults = listOf(SearchResult(place = place, photonRank = 0, kind = PlaceKind.Fuel)),
                        selectedSearchResult = null,
                        pinsUnderPage = false,
                        onSelectSearchResult = {},
                        poiAndDetailLayers = {
                            MapFuelPins(
                                overlayState = overlayState,
                                dark = false,
                                satellite = false,
                                onSelect = {},
                            )
                        },
                    )
                }
            }

        val order = layers.map { it.first }
        val fuelIdx = order.indexOf("${MAP_FUEL_LAYER_PREFIX}pill-fuel:it:cheap")
        val savedIdx = order.indexOf(SAVED_PLACES_LAYER_ID)
        val searchIdx = order.indexOfFirst { it.startsWith(SEARCH_RESULTS_LAYER_PREFIX) }
        assertTrue("expected fuel layer before saved and search pins in $order", fuelIdx >= 0)
        assertTrue("expected fuelIdx ($fuelIdx) < savedIdx ($savedIdx) in $order", fuelIdx < savedIdx)
        assertTrue("expected savedIdx ($savedIdx) < searchIdx ($searchIdx) in $order", savedIdx < searchIdx)
    }

    private fun composeOrderedLayers(content: @Composable () -> Unit): List<Pair<String, JSONObject>> {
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

        fun currentLayers(): List<Pair<String, JSONObject>> {
            val node = styleNode ?: return emptyList()
            val children = getChildren.invoke(node) as List<*>
            return children.filter { layerNodeClass.isInstance(it) }.map { layerNode ->
                val def = getDefinition.invoke(layerNode)!!
                val id = def.javaClass.getMethod("getId").invoke(def) as String
                val value = def.javaClass.getMethod("getValue").invoke(def)!!
                id to JSONObject(value.toString())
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
        compose.waitUntil(5_000) { currentLayers().any { (id, _) -> id.startsWith(MAP_FUEL_LAYER_PREFIX) } }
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
