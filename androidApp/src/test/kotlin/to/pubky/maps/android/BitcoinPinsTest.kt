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
import to.pubky.maps.map.BITCOIN_OSM_LAYER_ID
import to.pubky.maps.map.BitcoinOsmPins
import to.pubky.maps.place.BitcoinLayer
import to.pubky.maps.place.BitcoinPlace
import java.lang.reflect.Proxy

/**
 * Checks [BitcoinOsmPins]'s MapLibre layer definition via a subcomposition backed by
 * maplibre-compose's [org.maplibre.compose.style.MapNodeApplier] under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
class BitcoinPinsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun osmBitcoinLayerHidesBelowMinimumZoom() {
        val osmPlace = BitcoinPlace(id = 0, lat = 47.37, lon = 8.54, name = "Café XBT", osm = "node:999")
        val layers = composeOsmBitcoinLayers(listOf(osmPlace))
        val osmLayer = layers[BITCOIN_OSM_LAYER_ID]
        assertNotNull("missing $BITCOIN_OSM_LAYER_ID", osmLayer)
        assertTrue("expected minzoom on $BITCOIN_OSM_LAYER_ID: $osmLayer", osmLayer!!.has("minzoom"))
        assertEquals(BitcoinLayer.MIN_OSM_ZOOM, osmLayer.getDouble("minzoom"), 0.0)
    }

    @Test
    fun emptyOsmBitcoinPlacesAddsNoLayer() {
        val layers = composeOsmBitcoinLayers(emptyList())
        assertTrue("expected no layer for empty osmPlaces, got $layers", layers.isEmpty())
    }

    private fun composeOsmBitcoinLayers(osmPlaces: List<BitcoinPlace>): Map<String, JSONObject> {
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
                id to JSONObject(value.toString())
            }
        }

        compose.setContent {
            val parentContext = rememberCompositionContext()
            val scope = rememberCoroutineScope()
            DisposableEffect(osmPlaces) {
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
                        BitcoinOsmPins(
                            osmPlaces = osmPlaces,
                            onSelect = {},
                        )
                    }
                }
                onDispose {
                    subComposition.dispose()
                    styleNodeClass.getMethod("close").invoke(node)
                    styleNode = null
                }
            }
        }
        if (osmPlaces.isNotEmpty()) {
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
