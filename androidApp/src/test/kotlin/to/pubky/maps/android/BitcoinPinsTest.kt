package to.pubky.maps.android

import android.graphics.Bitmap
import androidx.compose.runtime.Applier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.BITCOIN_CLUSTERS_LAYER_ID
import to.pubky.maps.map.BITCOIN_DOTS_LAYER_ID
import to.pubky.maps.map.BITCOIN_OSM_DOTS_LAYER_ID
import to.pubky.maps.map.BITCOIN_OSM_LAYER_ID
import to.pubky.maps.map.BITCOIN_PLACES_LAYER_ID
import to.pubky.maps.map.BitcoinOsmPins
import to.pubky.maps.map.BitcoinPins
import to.pubky.maps.map.MotorhomePins
import to.pubky.maps.map.VeganPins
import to.pubky.maps.map.WheelchairPins
import to.pubky.maps.map.motorhomeBadgeLayers
import to.pubky.maps.map.veganBadgeLayers
import to.pubky.maps.map.wheelchairBadgeLayers
import to.pubky.maps.place.BitcoinLayer
import to.pubky.maps.place.BitcoinPlace
import to.pubky.maps.place.MotorhomeKind
import to.pubky.maps.place.MotorhomeLayer
import to.pubky.maps.place.MotorhomePlace
import to.pubky.maps.place.Vegan
import to.pubky.maps.place.VeganLayer
import to.pubky.maps.place.VeganPlace
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.place.WheelchairLayer
import to.pubky.maps.place.WheelchairPlace
import java.lang.reflect.Proxy

/**
 * Checks [BitcoinPins], [BitcoinOsmPins], [WheelchairPins], and [VeganPins] MapLibre layer
 * definitions via a subcomposition backed by maplibre-compose's
 * [org.maplibre.compose.style.MapNodeApplier] under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
class BitcoinPinsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun Map<String, JSONObject>.requireLayer(id: String): JSONObject {
        val layer = get(id)
        assertNotNull("missing $id in $keys", layer)
        return layer!!
    }

    @Test
    fun osmBitcoinLayerDrawsDotsFromFourteenAndBadgesFromSixteen() {
        val osmPlace = BitcoinPlace(id = 0, lat = 47.37, lon = 8.54, name = "Café XBT", osm = "node:999")
        val layers = composeLayerMap(waitForNonEmpty = true) { BitcoinOsmPins(osmPlaces = listOf(osmPlace), onSelect = {}) }

        val dotLayer = layers.requireLayer(BITCOIN_OSM_DOTS_LAYER_ID)
        assertEquals("circle", dotLayer.getString("type"))
        assertEquals(BitcoinLayer.MIN_OSM_ZOOM, dotLayer.getDouble("minzoom"), 0.0)
        assertEquals(BitcoinLayer.BADGE_MIN_ZOOM, dotLayer.getDouble("maxzoom"), 0.0)

        val osmLayer = layers.requireLayer(BITCOIN_OSM_LAYER_ID)
        assertEquals("symbol", osmLayer.getString("type"))
        assertTrue("expected minzoom on $BITCOIN_OSM_LAYER_ID: $osmLayer", osmLayer.has("minzoom"))
        assertEquals(BitcoinLayer.BADGE_MIN_ZOOM, osmLayer.getDouble("minzoom"), 0.0)
    }

    @Test
    fun bitcoinPinsDrawDotsBelowSixteenAndBadgesFromSixteen() {
        val btcPlace = BitcoinPlace(id = 123, lat = 47.37, lon = 8.54, name = "Shop BTC", osm = "node:123")
        val layers = composeLayerMap(waitForNonEmpty = true) { BitcoinPins(places = listOf(btcPlace), onSelect = {}) }

        assertEquals("circle", layers.requireLayer(BITCOIN_CLUSTERS_LAYER_ID).getString("type"))
        val dotLayer = layers.requireLayer(BITCOIN_DOTS_LAYER_ID)
        assertEquals("circle", dotLayer.getString("type"))
        assertEquals(BitcoinLayer.BADGE_MIN_ZOOM, dotLayer.getDouble("maxzoom"), 0.0)

        val badgeLayer = layers.requireLayer(BITCOIN_PLACES_LAYER_ID)
        assertEquals("symbol", badgeLayer.getString("type"))
        assertEquals(BitcoinLayer.BADGE_MIN_ZOOM, badgeLayer.getDouble("minzoom"), 0.0)
    }

    @Test
    fun wheelchairPinsDrawDotsFromFourteenAndBadgesFromSixteen() {
        val wheelchairPlaces =
            listOf(WheelchairPlace(OsmId(OsmType.Node, 1), 47.05, 8.31, "Lucerne Café", Wheelchair.Yes))
        val wheelchairLayers =
            composeLayerMap(waitForNonEmpty = true) {
                WheelchairPins(places = wheelchairPlaces, under = null, onSelect = {})
            }
        for (layer in wheelchairBadgeLayers) {
            val dot = wheelchairLayers.requireLayer(layer.dotId)
            assertEquals("circle", dot.getString("type"))
            assertEquals(WheelchairLayer.MIN_ZOOM, dot.getDouble("minzoom"), 0.0)
            assertEquals(WheelchairLayer.BADGE_MIN_ZOOM, dot.getDouble("maxzoom"), 0.0)

            val badge = wheelchairLayers.requireLayer(layer.id)
            assertEquals("symbol", badge.getString("type"))
            assertEquals(WheelchairLayer.BADGE_MIN_ZOOM, badge.getDouble("minzoom"), 0.0)
        }
    }

    @Test
    fun veganPinsDrawDotsFromFourteenAndBadgesFromSixteen() {
        val veganPlaces = listOf(VeganPlace(OsmId(OsmType.Node, 2), 35.68, 139.76, "Tokyo Vegan", Vegan.Only))
        val veganLayers =
            composeLayerMap(waitForNonEmpty = true) {
                VeganPins(places = veganPlaces, under = null, onSelect = {})
            }
        for (layer in veganBadgeLayers) {
            val dot = veganLayers.requireLayer(layer.dotId)
            assertEquals("circle", dot.getString("type"))
            assertEquals(VeganLayer.MIN_ZOOM, dot.getDouble("minzoom"), 0.0)
            assertEquals(VeganLayer.BADGE_MIN_ZOOM, dot.getDouble("maxzoom"), 0.0)

            val badge = veganLayers.requireLayer(layer.id)
            assertEquals("symbol", badge.getString("type"))
            assertEquals(VeganLayer.BADGE_MIN_ZOOM, badge.getDouble("minzoom"), 0.0)
        }
    }

    @Test
    fun motorhomePinsDrawDotsFromElevenAndBadgesFromFourteen() {
        val motorhomePlaces =
            listOf(MotorhomePlace(OsmId(OsmType.Node, 3), 48.40, 9.98, "Stellplatz", MotorhomeKind.CaravanSite))
        val motorhomeLayers =
            composeLayerMap(waitForNonEmpty = true) {
                MotorhomePins(places = motorhomePlaces, under = null, onSelect = {})
            }
        for (layer in motorhomeBadgeLayers) {
            val dot = motorhomeLayers.requireLayer(layer.dotId)
            assertEquals("circle", dot.getString("type"))
            assertEquals(MotorhomeLayer.MIN_ZOOM, dot.getDouble("minzoom"), 0.0)
            assertEquals(MotorhomeLayer.BADGE_MIN_ZOOM, dot.getDouble("maxzoom"), 0.0)

            val badge = motorhomeLayers.requireLayer(layer.id)
            assertEquals("symbol", badge.getString("type"))
            assertEquals(MotorhomeLayer.BADGE_MIN_ZOOM, badge.getDouble("minzoom"), 0.0)
        }
    }

    @Test
    fun emptyOsmBitcoinPlacesAddsNoLayer() {
        val layers = composeLayerMap(waitForNonEmpty = false) { BitcoinOsmPins(osmPlaces = emptyList(), onSelect = {}) }
        assertTrue("expected no layer for empty osmPlaces, got $layers", layers.isEmpty())
    }

    private fun composeLayerMap(
        waitForNonEmpty: Boolean,
        content: @androidx.compose.runtime.Composable () -> Unit,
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
                // MapLibre refuses a layer whose filter is a plain value such as `true`, and the whole
                // style goes with it: the map turns blank.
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
