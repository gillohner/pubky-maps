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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.BITCOIN_CLUSTERS_LAYER_ID
import to.pubky.maps.map.BITCOIN_DOTS_LAYER_ID
import to.pubky.maps.map.BITCOIN_OSM_DOTS_LAYER_ID
import to.pubky.maps.map.BITCOIN_OSM_LAYER_ID
import to.pubky.maps.map.BITCOIN_PLACES_LAYER_ID
import to.pubky.maps.map.BitcoinOsmPins
import to.pubky.maps.map.BitcoinPins
import to.pubky.maps.map.ForagingFindPins
import to.pubky.maps.map.ForagingForestPins
import to.pubky.maps.map.ForagingPins
import to.pubky.maps.map.MapPlacesPins
import to.pubky.maps.map.MotorhomePins
import to.pubky.maps.map.PUBKY_BADGE_MIN_ZOOM
import to.pubky.maps.map.PUBKY_CLUSTERS_LAYER_ID
import to.pubky.maps.map.PUBKY_PLACES_BADGE_LAYER_PREFIX
import to.pubky.maps.map.PUBKY_PLACES_DOTS_LAYER_ID
import to.pubky.maps.map.PubkyPois
import to.pubky.maps.map.StreetPhotoCoverage
import to.pubky.maps.map.TrailLines
import to.pubky.maps.map.VeganPins
import to.pubky.maps.map.WheelchairPins
import to.pubky.maps.map.motorhomeBadgeLayers
import to.pubky.maps.map.veganBadgeLayers
import to.pubky.maps.map.wheelchairBadgeLayers
import to.pubky.maps.place.BitcoinLayer
import to.pubky.maps.place.BitcoinPlace
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingFindArea
import to.pubky.maps.place.ForagingFindCell
import to.pubky.maps.place.ForagingFindLayer
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForagingForestLayer
import to.pubky.maps.place.ForagingLayer
import to.pubky.maps.place.ForagingRating
import to.pubky.maps.place.ForestType
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.MotorhomeKind
import to.pubky.maps.place.MotorhomeLayer
import to.pubky.maps.place.MotorhomePlace
import to.pubky.maps.place.SacScale
import to.pubky.maps.place.StreetPhotoTiles
import to.pubky.maps.place.TrailConditionsLayer
import to.pubky.maps.place.TrailWay
import to.pubky.maps.place.Vegan
import to.pubky.maps.place.VeganLayer
import to.pubky.maps.place.VeganPlace
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.place.WheelchairLayer
import to.pubky.maps.place.WheelchairPlace
import java.lang.reflect.Proxy
import kotlin.math.nextDown

/**
 * Checks [BitcoinPins], [BitcoinOsmPins], [WheelchairPins], [VeganPins], [MotorhomePins],
 * [ForagingPins], [ForagingForestPins], [ForagingFindPins], [TrailLines], and
 * [StreetPhotoCoverage] MapLibre layer definitions via a subcomposition backed by maplibre-compose's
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
        assertLayerZoom(dotLayer.getDouble("minzoom"), BitcoinLayer.MIN_OSM_ZOOM)

        val osmLayer = layers.requireLayer(BITCOIN_OSM_LAYER_ID)
        assertEquals("symbol", osmLayer.getString("type"))
        assertTrue("expected minzoom on $BITCOIN_OSM_LAYER_ID: $osmLayer", osmLayer.has("minzoom"))
        assertLayerZoom(dotLayer, osmLayer, BitcoinLayer.BADGE_MIN_ZOOM)
    }

    @Test
    fun bitcoinPinsDrawDotsBelowSixteenAndBadgesFromSixteen() {
        val btcPlace = BitcoinPlace(id = 123, lat = 47.37, lon = 8.54, name = "Shop BTC", osm = "node:123")
        val layers = composeLayerMap(waitForNonEmpty = true) { BitcoinPins(places = listOf(btcPlace), onSelect = {}) }

        val clusterLayer = layers.requireLayer(BITCOIN_CLUSTERS_LAYER_ID)
        assertEquals("symbol", clusterLayer.getString("type"))
        val clusterLayout = clusterLayer.getJSONObject("layout")
        assertTrue(clusterLayout.getString("icon-image").contains("bitcoin-cluster@"))
        assertTrue(clusterLayout.getBoolean("icon-allow-overlap"))
        assertTrue(clusterLayout.getBoolean("icon-ignore-placement"))
        assertTrue(clusterLayout.has("symbol-sort-key"))

        val dotLayer = layers.requireLayer(BITCOIN_DOTS_LAYER_ID)
        assertEquals("circle", dotLayer.getString("type"))

        val badgeLayer = layers.requireLayer(BITCOIN_PLACES_LAYER_ID)
        assertEquals("symbol", badgeLayer.getString("type"))
        assertLayerZoom(dotLayer, badgeLayer, BitcoinLayer.BADGE_MIN_ZOOM)
    }

    @Test
    fun pubkyPlaceClustersDrawIconAndCountSymbols() {
        val places = listOf(MapPlace(uri = "https://osm.org/node/1", name = "A", lat = 47.37, lon = 8.54, type = null, category = null))
        val layers = composeLayerMap(waitForNonEmpty = true) { MapPlacesPins(pois = PubkyPois(dots = places), onSelect = {}) }

        val clusterLayer = layers.requireLayer(PUBKY_CLUSTERS_LAYER_ID)
        assertEquals("symbol", clusterLayer.getString("type"))
        val layout = clusterLayer.getJSONObject("layout")
        assertTrue(layout.getString("icon-image").contains("pubky-cluster@"))
        assertTrue(layout.getBoolean("icon-allow-overlap"))
        assertTrue(layout.getBoolean("icon-ignore-placement"))
        assertTrue(layout.has("symbol-sort-key"))
    }

    @Test
    fun pubkyPlaceSinglePinsDrawDotsBelowFifteenAndKindBadgesFromFifteen() {
        val places =
            listOf(
                MapPlace(uri = "https://osm.org/node/1", name = "Café", lat = 47.37, lon = 8.54, type = null, category = "amenity/cafe"),
                MapPlace(uri = "https://osm.org/relation/2", name = "Museum", lat = 47.371, lon = 8.541, type = "Museum", category = null),
                MapPlace(
                    uri = "https://www.wikidata.org/wiki/Q72",
                    name = "Zürich",
                    lat = 47.372,
                    lon = 8.542,
                    type = null,
                    category = null,
                ),
            )
        val layers = composeLayerMap(waitForNonEmpty = true) { MapPlacesPins(pois = PubkyPois(dots = places), onSelect = {}) }

        val dotLayer = layers.requireLayer(PUBKY_PLACES_DOTS_LAYER_ID)
        assertEquals("circle", dotLayer.getString("type"))
        assertTrue("expected maxzoom on $PUBKY_PLACES_DOTS_LAYER_ID: $dotLayer", dotLayer.has("maxzoom"))
        assertEquals(PUBKY_BADGE_MIN_ZOOM, dotLayer.getDouble("maxzoom"), 0.01)

        for (kind in listOf("cafe", "culture", "other")) {
            val badgeLayer = layers.requireLayer("$PUBKY_PLACES_BADGE_LAYER_PREFIX$kind")
            assertEquals("symbol", badgeLayer.getString("type"))
            assertLayerZoom(dotLayer, badgeLayer, PUBKY_BADGE_MIN_ZOOM)
            val layout = badgeLayer.getJSONObject("layout")
            assertTrue(layout.getBoolean("icon-allow-overlap"))
            assertTrue(layout.getBoolean("icon-ignore-placement"))
            val filter = badgeLayer.getJSONArray("filter").toString()
            assertTrue("expected point_count exclusion in $filter", filter.contains("point_count"))
            assertTrue("expected $kind match in $filter", filter.contains(kind.replaceFirstChar(Char::uppercase)))
        }

        val order = layers.keys.toList()
        val otherIdx = order.indexOf("${PUBKY_PLACES_BADGE_LAYER_PREFIX}other")
        val cafeIdx = order.indexOf("${PUBKY_PLACES_BADGE_LAYER_PREFIX}cafe")
        val cultureIdx = order.indexOf("${PUBKY_PLACES_BADGE_LAYER_PREFIX}culture")
        val clusterIdx = order.indexOf(PUBKY_CLUSTERS_LAYER_ID)
        assertTrue("expected Other badge under specific badges: $order", otherIdx in 0 until cafeIdx && otherIdx < cultureIdx)
        assertTrue("expected cluster pills above single-pin badges: $order", clusterIdx > cafeIdx && clusterIdx > cultureIdx)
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
            assertLayerZoom(dot.getDouble("minzoom"), WheelchairLayer.MIN_ZOOM)

            val badge = wheelchairLayers.requireLayer(layer.id)
            assertEquals("symbol", badge.getString("type"))
            assertLayerZoom(dot, badge, WheelchairLayer.BADGE_MIN_ZOOM)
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
            assertLayerZoom(dot.getDouble("minzoom"), VeganLayer.MIN_ZOOM)

            val badge = veganLayers.requireLayer(layer.id)
            assertEquals("symbol", badge.getString("type"))
            assertLayerZoom(dot, badge, VeganLayer.BADGE_MIN_ZOOM)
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
            assertLayerZoom(dot.getDouble("minzoom"), MotorhomeLayer.MIN_ZOOM)

            val badge = motorhomeLayers.requireLayer(layer.id)
            assertEquals("symbol", badge.getString("type"))
            assertLayerZoom(dot, badge, MotorhomeLayer.BADGE_MIN_ZOOM)
        }
    }

    @Test
    fun foragingLayersAcceptSettledReachesZooms() {
        val forests =
            listOf(ForagingForest(OsmId(OsmType.Way, 978246195), 47.349, 8.555, "Sihlwald", ForestType.Broadleaved))
        val forecasts =
            listOf(ForagingForecast(ForagingCell(473, 85), 72, ForagingRating.Good, 20.0, 8.0, 14.0, 9.0, emptyList(), 0L))
        val finds = listOf(ForagingFindArea(ForagingFindCell(4735, 855), 1))
        val layers =
            composeLayerMap(waitForNonEmpty = true) {
                ForagingForestPins(forests = forests, under = null, onSelect = {})
                ForagingPins(forecasts = forecasts, under = null, onSelect = {})
                ForagingFindPins(finds = finds, under = null, onSelect = {})
            }
        for (type in ForestType.entries) {
            val layer = layers.requireLayer("pubky-foraging-forest-${type.name.lowercase()}")
            assertEquals("symbol", layer.getString("type"))
            assertLayerZoom(layer.getDouble("minzoom"), ForagingForestLayer.MIN_ZOOM)
        }
        for (rating in ForagingRating.entries) {
            assertLayerZoom(
                layers.requireLayer("pubky-foraging-heat-${rating.name.lowercase()}").getDouble("minzoom"),
                ForagingLayer.MIN_ZOOM,
            )
            assertLayerZoom(
                layers.requireLayer("pubky-foraging-badge-${rating.name.lowercase()}").getDouble("minzoom"),
                ForagingLayer.MIN_ZOOM,
            )
        }
        assertLayerZoom(layers.requireLayer("pubky-foraging-find-cells").getDouble("minzoom"), ForagingFindLayer.MIN_ZOOM)
        assertLayerZoom(layers.requireLayer("pubky-foraging-find-badges").getDouble("minzoom"), ForagingFindLayer.MIN_ZOOM)
    }

    @Test
    fun trailAndStreetPhotoLayersAcceptSettledReachesZooms() {
        val trails =
            listOf(TrailWay(OsmId(OsmType.Way, 10), listOf(GeoPoint(47.35, 8.55), GeoPoint(47.351, 8.551)), "Trail", SacScale.Hiking))
        val layers =
            composeLayerMap(waitForNonEmpty = true) {
                TrailLines(trails = trails, under = null, onSelect = { _, _ -> })
                StreetPhotoCoverage(
                    tiles = StreetPhotoTiles("https://panoramax.example/{z}/{x}/{y}.mvt", 15, "panoramax.example"),
                    overlayAnchor = null,
                )
            }
        for (tier in listOf("easy", "mountain", "alpine")) {
            assertLayerZoom(layers.requireLayer("pubky-trail-$tier-casing").getDouble("minzoom"), TrailConditionsLayer.MIN_ZOOM)
            assertLayerZoom(layers.requireLayer("pubky-trail-$tier").getDouble("minzoom"), TrailConditionsLayer.MIN_ZOOM)
        }
        val grid = layers.requireLayer("street-photos-grid")
        assertLayerZoom(grid.getDouble("minzoom"), 3.0)
        val sequences = layers.requireLayer("street-photos-sequences")
        assertLayerZoom(grid, sequences, 7.0)
        assertLayerZoom(layers.requireLayer("street-photos-panoramas").getDouble("minzoom"), 16.0)
        assertLayerZoom(layers.requireLayer("street-photos-pictures").getDouble("minzoom"), 16.0)
    }

    private fun assertLayerZoom(
        dotLayer: JSONObject,
        badgeLayer: JSONObject,
        limit: Double,
    ) {
        val dotMax = dotLayer.getDouble("maxzoom")
        val badgeMin = badgeLayer.getDouble("minzoom")
        assertLayerZoom(dotMax, limit, "maxzoom")
        assertLayerZoom(badgeMin, limit, "minzoom")
        assertEquals("expected dot maxzoom=$dotMax to equal badge minzoom=$badgeMin", badgeMin, dotMax, 0.0)
    }

    private fun assertLayerZoom(
        actual: Double,
        limit: Double,
        name: String = "minzoom",
    ) {
        val expectedFloat = limit.toFloat().let { if (it > 0f) it.nextDown() else it }
        assertEquals("expected $name=$actual to round-trip stepped float $expectedFloat for $limit", expectedFloat, actual.toFloat(), 0f)
        val settled = limit - 5e-9
        assertTrue("expected $name=$actual < $limit", actual < limit)
        assertTrue("expected settled zoom $settled >= $name=$actual (MapLibre hides layer when minzoom=$limit)", settled >= actual)
        assertTrue("expected $name=$actual close to $limit", actual > limit - 1e-4)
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
