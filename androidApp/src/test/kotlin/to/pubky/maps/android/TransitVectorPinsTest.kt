package to.pubky.maps.android

import android.graphics.Bitmap
import androidx.compose.runtime.Applier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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
import to.pubky.maps.map.TRANSIT_VECTOR_PREFIX
import to.pubky.maps.map.TRANSIT_VECTOR_REF_LABELS_ID
import to.pubky.maps.map.TRANSIT_VECTOR_SELECTED_CASING_ID
import to.pubky.maps.map.TRANSIT_VECTOR_SELECTED_LINE_ID
import to.pubky.maps.map.TRANSIT_VECTOR_SELECTED_STOPS_ID
import to.pubky.maps.map.TRANSIT_VECTOR_STOPS_1_ID
import to.pubky.maps.map.TRANSIT_VECTOR_STOPS_2_ID
import to.pubky.maps.map.TRANSIT_VECTOR_STOPS_3_ID
import to.pubky.maps.map.TRANSIT_VECTOR_STOPS_FERRY_ID
import to.pubky.maps.map.TappedTransitRoute
import to.pubky.maps.map.TransitOverpassCollections
import to.pubky.maps.map.TransitOverpassMapLayers
import to.pubky.maps.map.TransitVectorMapLayers
import to.pubky.maps.map.TransitVectorMapState
import to.pubky.maps.map.TransitVectorRouteDetails
import to.pubky.maps.map.TransitVectorStop
import to.pubky.maps.map.buildTransitOverpassCollections
import to.pubky.maps.map.rememberTransitOverpassCollections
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
import kotlin.coroutines.CoroutineContext
import kotlin.math.nextDown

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
                TRANSIT_VECTOR_STOPS_FERRY_ID,
            )
        for (id in expectedBaseIds) {
            assertTrue("missing $id when satellite=$satellite: ${layers.keys}", id in layers)
        }
        assertLayerZoom(layers.getValue(TRANSIT_VECTOR_BUS_CASING_ID).getDouble("minzoom"), 13.0)
        assertLayerZoom(layers.getValue(TRANSIT_VECTOR_BUS_ID).getDouble("minzoom"), 13.0)
        assertLayerZoom(layers.getValue(TRANSIT_VECTOR_FERRY_CASING_ID).getDouble("minzoom"), 6.0)
        assertLayerZoom(layers.getValue(TRANSIT_VECTOR_FERRY_ID).getDouble("minzoom"), 6.0)
        assertLayerZoom(layers.getValue(TRANSIT_VECTOR_CASING_ID).getDouble("minzoom"), 6.0)
        assertLayerZoom(layers.getValue(TRANSIT_VECTOR_LINES_ID).getDouble("minzoom"), 6.0)
        assertLayerZoom(layers.getValue(TRANSIT_VECTOR_REF_LABELS_ID).getDouble("minzoom"), 12.0)
        assertLayerZoom(layers.getValue(TRANSIT_VECTOR_STOPS_1_ID).getDouble("minzoom"), 10.0)
        assertLayerZoom(layers.getValue(TRANSIT_VECTOR_STOPS_2_ID).getDouble("minzoom"), 12.0)
        assertLayerZoom(layers.getValue(TRANSIT_VECTOR_STOPS_3_ID).getDouble("minzoom"), 13.0)
        assertLayerZoom(layers.getValue(TRANSIT_VECTOR_STOPS_FERRY_ID).getDouble("minzoom"), 10.0)

        val refLayer = layers.getValue(TRANSIT_VECTOR_REF_LABELS_ID)
        val refLayout = refLayer.getJSONObject("layout")
        assertEquals("viewport", refLayout.getString("text-rotation-alignment"))
        assertEquals("line", refLayout.getString("symbol-placement"))
        assertTrue(refLayer.getJSONArray("filter").toString().contains("ferry"))
        assertTrue(refLayout.getJSONArray("text-field").toString().contains("name"))
        assertTrue("ref-labels must declare symbol-sort-key", refLayout.has("symbol-sort-key"))
        val sortKeyJson = refLayout.getJSONArray("symbol-sort-key").toString()
        assertTrue(
            "symbol-sort-key must prioritize subway over bus and night bus last: $sortKeyJson",
            sortKeyJson.contains("subway") && sortKeyJson.contains("bus"),
        )

        // Ferry piers use their own ferry layer with an empty-string fallback on mode and are excluded from train/tram/bus stop layers.
        val ferryStopLayer = layers.getValue(TRANSIT_VECTOR_STOPS_FERRY_ID)
        val ferryFilterJson = ferryStopLayer.getJSONArray("filter").toString()
        assertTrue(
            "stops-ferry filter must fall back to empty string for missing mode: $ferryFilterJson",
            ferryFilterJson.contains("\"\"") && ferryFilterJson.contains("ferry"),
        )
        for (nonFerryId in listOf(TRANSIT_VECTOR_STOPS_1_ID, TRANSIT_VECTOR_STOPS_2_ID, TRANSIT_VECTOR_STOPS_3_ID)) {
            val f = layers.getValue(nonFerryId).getJSONArray("filter").toString()
            assertTrue("$nonFerryId must exclude ferry piers: $f", f.contains("ferry") && f.contains("!="))
        }

        // Stop layers carry names from base-map zooms (13 station/ferry, 14 tram, 15 bus) with textOptional=true.
        for ((id, minNameZoom) in listOf(
            TRANSIT_VECTOR_STOPS_1_ID to 13,
            TRANSIT_VECTOR_STOPS_FERRY_ID to 13,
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
            "stops-ferry",
            "stops-2",
            "stops-3",
        )) {
            val id = "$TRANSIT_OVERPASS_PREFIX$suffix"
            assertTrue("missing Overpass layer $id (dark=$dark)", id in layers)
            assertLayerZoom(layers.getValue(id).getDouble("minzoom"), 14.0)
            val layer = layers.getValue(id)
            assertTrue(
                "unexpected source-layer in $id: $layer",
                layer.isNull("source-layer") || layer.optString("source-layer").isEmpty(),
            )
        }
        val overpassFerryFilter = layers.getValue("${TRANSIT_OVERPASS_PREFIX}stops-ferry").getJSONArray("filter").toString()
        assertTrue(
            "Overpass stops-ferry filter must fall back to empty string for missing mode: $overpassFerryFilter",
            overpassFerryFilter.contains("\"\"") && overpassFerryFilter.contains("ferry"),
        )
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

    @Test
    fun transitCatalogPendingBlocksOverpassUntilCatalogHasTreeOrProblemWithoutHangingOffline() {
        val folder = tempFolder.root.toOkioPath()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val network = MutableStateFlow(NetworkKind.Unmetered)
        val catalogGate = CompletableDeferred<ByteArray>()
        val catalog =
            RegionCatalog(
                FileSystem.SYSTEM,
                { folder / "manifest.json" },
                { catalogGate.await() },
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
            )
        try {
            var catalogState by mutableStateOf(CatalogState(loaded = true, tree = null, refreshing = false, problem = null))
            var latestState: TransitVectorMapState? = null
            compose.setContent {
                val reloadState = remember { mutableIntStateOf(0) }
                latestState =
                    rememberTransitVectorMapState(
                        regions = regions,
                        phone = RegionsState(loaded = true, installed = emptyList()),
                        catalog = catalogState,
                        boundaries = null,
                        restView = GeoBox(8.30, 47.04, 8.32, 47.06),
                        startView = null,
                        servers = ServerDefaults.lists,
                        layerChoice = MapLayerChoice(MapType.Default, setOf(MapDetail.Transit), usable = true),
                        health = null,
                        transitReloadTokenState = reloadState,
                    )
            }
            compose.waitForIdle()
            // Fresh install with loaded=true, tree=null, refreshing=false, problem=null:
            // must wait for ensureCatalogForTransit rather than sending Overpass on frame 1.
            assertTrue((latestState ?: error("missing state")).catalogPending)

            // No endless wait when Regions reports no network.
            network.value = NetworkKind.None
            compose.waitForIdle()
            assertFalse(latestState!!.catalogPending)

            // Once catalog fetch records a problem, pending clears so Overpass fallback may run.
            network.value = NetworkKind.Unmetered
            catalogState = CatalogState(loaded = true, tree = null, refreshing = false, problem = "Offline")
            compose.waitForIdle()
            assertFalse(latestState!!.catalogPending)
        } finally {
            catalogGate.cancel()
            testScope.cancel()
        }
    }

    @Test
    fun overpassLineSheetStaysOpenWhileAdditionalCellsStreamInAndCompute() {
        val gate = CompletableDeferred<Unit>()
        var blockBuilds = false
        val gatingDispatcher =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    if (blockBuilds) {
                        CoroutineScope(Dispatchers.Default).launch {
                            gate.await()
                            Dispatchers.Default.dispatch(context, block)
                        }
                    } else {
                        Dispatchers.Default.dispatch(context, block)
                    }
                }
            }
        val cell1 =
            TransitOverpassCell(
                cell = GridCell(1, 1),
                routes = listOf(TransitOverpassRoute(101L, "train", ref = "JY", wayIds = listOf(501L))),
                ways = mapOf(501L to listOf(GeoPoint(35.658, 139.701), GeoPoint(35.659, 139.702))),
                stops = listOf(TransitOverpassStop(OsmId(OsmType.Node, 701L), "渋谷", GeoPoint(35.6581, 139.7015), "train", rank = 1)),
            )
        val cell2 =
            TransitOverpassCell(
                cell = GridCell(1, 2),
                routes = listOf(TransitOverpassRoute(101L, "train", ref = "JY", wayIds = listOf(502L))),
                ways = mapOf(502L to listOf(GeoPoint(35.659, 139.702), GeoPoint(35.661, 139.703))),
                stops = emptyList(),
            )
        val cell3 =
            TransitOverpassCell(
                cell = GridCell(1, 3),
                routes = listOf(TransitOverpassRoute(101L, "train", ref = "JY", wayIds = listOf(503L))),
                ways = mapOf(503L to listOf(GeoPoint(35.661, 139.703), GeoPoint(35.663, 139.704))),
                stops = emptyList(),
            )

        var rawCells by mutableStateOf<List<TransitOverpassCell>?>(listOf(cell1))
        var active by mutableStateOf(true)
        var sheetOpen by mutableStateOf(true)
        var droppedNullCount = 0
        var latestCollections: TransitOverpassCollections? = null

        compose.setContent {
            val collectionsState =
                rememberTransitOverpassCollections(
                    rawCells = rawCells,
                    active = active,
                    workerDispatcher = gatingDispatcher,
                )
            val cols = collectionsState.value?.takeUnless { it.isEmpty }
            latestCollections = cols
            val lineOn = active && cols != null
            var seenReady by remember { mutableStateOf(false) }
            if (lineOn) seenReady = true
            if (seenReady && active && rawCells != null && cols == null) droppedNullCount++
            LaunchedEffect(lineOn, seenReady) {
                if (seenReady && !lineOn) sheetOpen = false
            }
        }
        compose.waitUntil(5_000) { latestCollections != null }
        assertTrue(sheetOpen)
        assertEquals(0, droppedNullCount)

        // Hold background build for cell 2 and cell 3; collections must stay non-null and keep the sheet open.
        blockBuilds = true
        rawCells = listOf(cell1, cell2)
        compose.waitForIdle()
        assertEquals(0, droppedNullCount)
        assertTrue(sheetOpen)

        rawCells = listOf(cell1, cell2, cell3)
        compose.waitForIdle()
        assertEquals(0, droppedNullCount)
        assertTrue(sheetOpen)

        gate.complete(Unit)
        compose.waitUntil(5_000) { latestCollections?.routeCount == 3 }
        assertTrue(sheetOpen)
        assertEquals(0, droppedNullCount)

        // Clearing active immediately nulls collections and closes the line sheet.
        active = false
        compose.waitForIdle()
        assertFalse(sheetOpen)
    }

    private fun assertLayerZoom(
        actual: Double,
        limit: Double,
    ) {
        val expectedFloat = limit.toFloat().let { if (it > 0f) it.nextDown() else it }
        assertEquals("expected minzoom=$actual to round-trip stepped float $expectedFloat for $limit", expectedFloat, actual.toFloat(), 0f)
        val settled = limit - 5e-9
        assertTrue("expected minzoom=$actual < $limit", actual < limit)
        assertTrue("expected settled zoom $settled >= minzoom=$actual", settled >= actual)
        assertTrue("expected minzoom=$actual close to $limit", actual > limit - 1e-4)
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
