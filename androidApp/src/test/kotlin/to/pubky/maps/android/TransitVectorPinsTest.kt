package to.pubky.maps.android

import android.graphics.Bitmap
import androidx.compose.runtime.Applier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.CorridorTransitRoute
import to.pubky.maps.map.TRANSIT_OVERPASS_PREFIX
import to.pubky.maps.map.TRANSIT_VECTOR_BUS_CASING_ID
import to.pubky.maps.map.TRANSIT_VECTOR_BUS_ID
import to.pubky.maps.map.TRANSIT_VECTOR_CASING_ID
import to.pubky.maps.map.TRANSIT_VECTOR_FERRY_CASING_ID
import to.pubky.maps.map.TRANSIT_VECTOR_FERRY_ID
import to.pubky.maps.map.TRANSIT_VECTOR_FOCUSED_STOP_ID
import to.pubky.maps.map.TRANSIT_VECTOR_LINES_ID
import to.pubky.maps.map.TRANSIT_VECTOR_REF_LABELS_ID
import to.pubky.maps.map.TRANSIT_VECTOR_SELECTED_CASING_ID
import to.pubky.maps.map.TRANSIT_VECTOR_SELECTED_LINE_ID
import to.pubky.maps.map.TRANSIT_VECTOR_SELECTED_STOPS_ID
import to.pubky.maps.map.TRANSIT_VECTOR_STOPS_1_ID
import to.pubky.maps.map.TRANSIT_VECTOR_STOPS_2_ID
import to.pubky.maps.map.TRANSIT_VECTOR_STOPS_3_ID
import to.pubky.maps.map.TappedTransitRoute
import to.pubky.maps.map.TransitOverpassMapLayers
import to.pubky.maps.map.TransitVectorMapLayers
import to.pubky.maps.map.TransitVectorMapState
import to.pubky.maps.map.TransitVectorRouteDetails
import to.pubky.maps.map.TransitVectorStop
import to.pubky.maps.map.buildTransitOverpassCollections
import to.pubky.maps.map.rememberTransitVectorMapState
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.regions.CatalogState
import to.pubky.maps.offline.regions.FetchResult
import to.pubky.maps.offline.regions.ManifestRegion
import to.pubky.maps.offline.regions.RegionCatalog
import to.pubky.maps.offline.regions.RegionDownloads
import to.pubky.maps.offline.regions.RegionFetch
import to.pubky.maps.offline.regions.RegionFile
import to.pubky.maps.offline.regions.RegionFileKind
import to.pubky.maps.offline.regions.RegionManifest
import to.pubky.maps.offline.regions.RegionMapFiles
import to.pubky.maps.offline.regions.RegionTree
import to.pubky.maps.offline.regions.Regions
import to.pubky.maps.offline.regions.RegionsState
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.GridCell
import to.pubky.maps.place.TransitOverpassCell
import to.pubky.maps.place.TransitOverpassRoute
import to.pubky.maps.place.TransitOverpassStop
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.update.SignatureVerifier
import java.lang.reflect.Proxy

/** Verifies [TransitVectorMapLayers] produces valid MapLibre JSON across Light, Dark, Satellite, and route highlights. */
@RunWith(RobolectricTestRunner::class)
class TransitVectorPinsTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun emitsAllRouteAndStopLayersInLightStyleWithoutInvalidFilters() = assertBaseLayers(dark = false, satellite = false)

    @Test
    fun emitsAllRouteAndStopLayersInDarkStyleWithoutInvalidFilters() = assertBaseLayers(dark = true, satellite = false)

    @Test
    fun emitsAllRouteAndStopLayersInSatelliteStyleWithoutInvalidFilters() = assertBaseLayers(dark = false, satellite = true)

    private fun assertBaseLayers(
        dark: Boolean,
        satellite: Boolean,
    ) {
        val layers =
            composeLayerMap {
                TransitVectorMapLayers(
                    transitReloadToken = 0,
                    overlayAnchor = null,
                    stopsAnchor = null,
                    font = listOf("Noto Sans Regular"),
                    dark = dark,
                    satellite = satellite,
                )
            }
        val expectedBaseIds =
            listOf(
                TRANSIT_VECTOR_BUS_CASING_ID,
                TRANSIT_VECTOR_BUS_ID,
                TRANSIT_VECTOR_FERRY_CASING_ID,
                TRANSIT_VECTOR_FERRY_ID,
                TRANSIT_VECTOR_CASING_ID,
                TRANSIT_VECTOR_LINES_ID,
                TRANSIT_VECTOR_REF_LABELS_ID,
                TRANSIT_VECTOR_STOPS_3_ID,
                TRANSIT_VECTOR_STOPS_2_ID,
                TRANSIT_VECTOR_STOPS_1_ID,
            )
        for (id in expectedBaseIds) {
            assertTrue("missing $id when satellite=$satellite: ${layers.keys}", id in layers)
        }
        assertEquals(13, layers.getValue(TRANSIT_VECTOR_BUS_ID).optInt("minzoom"))
        assertEquals(6, layers.getValue(TRANSIT_VECTOR_FERRY_ID).optInt("minzoom"))
        assertEquals(6, layers.getValue(TRANSIT_VECTOR_LINES_ID).optInt("minzoom"))
        assertEquals(12, layers.getValue(TRANSIT_VECTOR_REF_LABELS_ID).optInt("minzoom"))
        assertEquals(10, layers.getValue(TRANSIT_VECTOR_STOPS_1_ID).optInt("minzoom"))
        assertEquals(12, layers.getValue(TRANSIT_VECTOR_STOPS_2_ID).optInt("minzoom"))
        assertEquals(13, layers.getValue(TRANSIT_VECTOR_STOPS_3_ID).optInt("minzoom"))

        val refLayer = layers.getValue(TRANSIT_VECTOR_REF_LABELS_ID)
        val refLayout = refLayer.getJSONObject("layout")
        assertEquals("viewport", refLayout.getString("text-rotation-alignment"))
        assertEquals("line", refLayout.getString("symbol-placement"))
        assertTrue(refLayer.getJSONArray("filter").toString().contains("ferry"))
        assertTrue(refLayout.getJSONArray("text-field").toString().contains("name"))

        // Stop layers carry names from base-map zooms (13 station, 14 tram, 15 bus) with textOptional=true.
        for ((id, minNameZoom) in listOf(
            TRANSIT_VECTOR_STOPS_1_ID to 13,
            TRANSIT_VECTOR_STOPS_2_ID to 14,
            TRANSIT_VECTOR_STOPS_3_ID to 15,
        )) {
            val stopLayer = layers.getValue(id)
            assertEquals("symbol", stopLayer.getString("type"))
            val layout = stopLayer.getJSONObject("layout")
            assertTrue(layout.getBoolean("text-optional"))
            val tf = layout.getJSONArray("text-field").toString()
            assertTrue("$id missing step zoom $minNameZoom: $tf", tf.contains("step") && tf.contains(",$minNameZoom,"))
        }

        val ferryPaint = layers.getValue(TRANSIT_VECTOR_FERRY_ID).getJSONObject("paint")
        assertTrue(ferryPaint.has("line-dasharray"))
        if (!dark && !satellite) {
            val lightExpr = layers.getValue(TRANSIT_VECTOR_LINES_ID).getJSONObject("paint").getJSONArray("line-color")
            assertEquals("to-color", lightExpr.getString(0))
            assertFalse(lightExpr.toString().contains("to-rgba"))
        } else {
            val liftedExpr = layers.getValue(TRANSIT_VECTOR_LINES_ID).getJSONObject("paint").getJSONArray("line-color")
            assertEquals("let", liftedExpr.getString(0))
            assertTrue(liftedExpr.toString().contains("to-rgba"))
            assertTrue(liftedExpr.toString().contains("rgb"))
        }
    }

    @Test
    fun emitsSelectedRouteSegmentsAndFocusedStopWhenInspectingLine() {
        val route =
            TappedTransitRoute(
                relId = 101L,
                modeRaw = "train",
                mode = TransitLegMode.Rail,
                ref = "S2",
                refs = listOf("S2"),
                colourHex = "#0066CC",
                name = null,
                from = "Zürich HB",
                to = "Ziegelbrücke",
                operatorName = "SBB",
                corridorRoutes = listOf(CorridorTransitRoute(101L, "S2", "Zürich HB", "Ziegelbrücke", "#0066CC")),
            )
        val stopPoint = GeoPoint(47.37818, 8.54021)
        val details =
            TransitVectorRouteDetails(
                segments = listOf(listOf(stopPoint, GeoPoint(47.291, 8.565))),
                stops =
                    listOf(
                        TransitVectorStop(
                            OsmId(OsmType.Node, 1),
                            "Zürich HB",
                            "train",
                            TransitLegMode.Rail,
                            stopPoint,
                            1,
                            null,
                            setOf(101L),
                        ),
                    ),
            )
        val layers =
            composeLayerMap {
                TransitVectorMapLayers(
                    transitReloadToken = 0,
                    overlayAnchor = null,
                    stopsAnchor = null,
                    font = null,
                    dark = true,
                    satellite = false,
                    selectedRoute = route,
                    routeDetails = details,
                    focusedStop = stopPoint,
                )
            }
        assertTrue(TRANSIT_VECTOR_SELECTED_CASING_ID in layers)
        assertTrue(TRANSIT_VECTOR_SELECTED_LINE_ID in layers)
        assertTrue(TRANSIT_VECTOR_SELECTED_STOPS_ID in layers)
        assertTrue(TRANSIT_VECTOR_FOCUSED_STOP_ID in layers)
    }

    @Test
    fun darkLineExpressionLightensDarkOsmColours() {
        val layers =
            composeLayerMap {
                TransitVectorMapLayers(
                    transitReloadToken = 0,
                    overlayAnchor = null,
                    stopsAnchor = null,
                    font = listOf("Noto Sans Regular"),
                    dark = true,
                    satellite = false,
                )
            }
        val lifted = layers.getValue(TRANSIT_VECTOR_LINES_ID).getJSONObject("paint").getJSONArray("line-color")
        assertEquals("let", lifted.getString(0))
        assertTrue(lifted.toString().contains("to-rgba"))
        assertTrue(lifted.toString().contains("rgb"))
    }

    @Test
    fun emitsOverpassTransitLayersInLightStyle() = assertOverpassTransitLayers(dark = false)

    @Test
    fun emitsOverpassTransitLayersInDarkStyle() = assertOverpassTransitLayers(dark = true)

    private fun assertOverpassTransitLayers(dark: Boolean) {
        val shibuya = GeoPoint(35.6581, 139.7017)
        val cell =
            TransitOverpassCell(
                cell = GridCell((shibuya.lon * 64).toInt(), (shibuya.lat * 64).toInt()),
                routes = listOf(TransitOverpassRoute(101L, "train", ref = "JY", colourHex = "#ff0000", wayIds = listOf(501L))),
                ways = mapOf(501L to listOf(shibuya, GeoPoint(35.659, 139.702))),
                stops = listOf(TransitOverpassStop(OsmId(OsmType.Node, 701L), "渋谷", shibuya, "train", rank = 1)),
            )
        val collections = buildTransitOverpassCollections(listOf(cell))
        val layers =
            composeLayerMap {
                TransitOverpassMapLayers(
                    collections = collections,
                    overlayAnchor = null,
                    stopsAnchor = null,
                    font = listOf("Noto Sans Regular"),
                    dark = dark,
                    satellite = false,
                )
            }
        for (suffix in listOf(
            "bus-casing",
            "bus",
            "ferry-casing",
            "ferry",
            "casing",
            "lines",
            "ref-labels",
            "stops-1",
            "stops-2",
            "stops-3",
        )) {
            val id = "$TRANSIT_OVERPASS_PREFIX$suffix"
            assertTrue("missing Overpass layer $id (dark=$dark)", id in layers)
            assertEquals(14, layers.getValue(id).optInt("minzoom"))
            val layer = layers.getValue(id)
            assertTrue(
                "unexpected source-layer in $id: $layer",
                layer.isNull("source-layer") || layer.optString("source-layer").isEmpty(),
            )
        }
        val lineColor =
            layers
                .getValue("${TRANSIT_OVERPASS_PREFIX}lines")
                .getJSONObject("paint")
                .getJSONArray("line-color")
                .toString()
        if (dark) assertTrue(lineColor.contains("to-rgba")) else assertFalse(lineColor.contains("to-rgba"))
    }

    @Test
    fun retryAwaitsClearingTransitFailuresBeforeAdvancingReloadToken() {
        val clearGate = CompletableDeferred<Unit>()
        var cleared = false
        val mapFiles =
            RegionMapFiles(
                phone = MutableStateFlow(RegionsState(loaded = true, installed = emptyList())),
                pathOf = { _, _ -> null },
                asset = { null },
                open = { error("unused") },
                onClearTransitFailures = {
                    clearGate.await()
                    cleared = true
                },
            )
        val phone = RegionsState(loaded = true, installed = emptyList())
        val tree =
            RegionTree(
                RegionManifest(
                    built = kotlin.time.Instant.parse("2026-12-26T00:00:00Z"),
                    schema = "openmaptiles@3.16.0",
                    mapData = null,
                    world = null,
                    boundaries = null,
                    regions =
                        listOf(
                            ManifestRegion(
                                id = "ch",
                                name = "Switzerland",
                                parent = null,
                                bounds = AreaBounds(5.95, 45.81, 10.49, 47.81),
                                files = mapOf(RegionFileKind.Transit to RegionFile("https://x/ch.transit.pmtiles", 10L, "0".repeat(64))),
                            ),
                        ),
                ),
            )
        val folder = tempFolder.root.toOkioPath()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val network = MutableStateFlow(NetworkKind.Unmetered)
        val catalog =
            RegionCatalog(
                FileSystem.SYSTEM,
                { folder / "manifest.json" },
                { ByteArray(0) },
                { emptyList() },
                SignatureVerifier { _, _, _ -> false },
            )
        val downloads =
            RegionDownloads(
                FileSystem.SYSTEM,
                { folder },
                { null },
                testScope,
                RegionFetch { _, _, _, _ -> FetchResult.Unavailable("unused", gone = true) },
                network,
                MutableStateFlow(true),
                { 1L shl 30 },
            )
        val regions =
            Regions(
                catalog = catalog,
                downloads = downloads,
                scope = testScope,
                settings = MutableStateFlow(AppSettings()),
                network = network,
                removable = { null },
                freeSpace = { 1L shl 30 },
                internal = { folder },
                mapFiles = mapFiles,
            )
        try {
            var latestState: TransitVectorMapState? = null
            compose.setContent {
                val reloadState = remember { mutableIntStateOf(0) }
                latestState =
                    rememberTransitVectorMapState(
                        regions = regions,
                        phone = phone,
                        catalog = CatalogState(loaded = true, tree = tree),
                        boundaries = null,
                        restView = GeoBox(8.45, 47.30, 8.65, 47.45),
                        startView = null,
                        servers = ServerDefaults.lists,
                        layerChoice = MapLayerChoice(MapType.Default, setOf(MapDetail.Transit), usable = true),
                        health = null,
                        transitReloadTokenState = reloadState,
                    )
            }
            compose.waitForIdle()
            val initial = (latestState ?: error("missing state")).reloadToken
            mapFiles.requestTransitRetry()
            compose.waitForIdle()
            // While clearTransitFailures is still suspended, reloadToken must stay at initial.
            assertFalse(cleared)
            assertEquals(initial, latestState.reloadToken)

            clearGate.complete(Unit)
            compose.waitUntil(5_000) { latestState.reloadToken != initial }
            assertTrue(cleared)
        } finally {
            testScope.cancel()
        }
    }

    private fun composeLayerMap(content: @androidx.compose.runtime.Composable () -> Unit): Map<String, JSONObject> {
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
        compose.waitUntil(5_000) { currentLayers().isNotEmpty() }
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
