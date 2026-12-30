package to.pubky.maps.map

import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.dp
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.regions.RegionMapFiles
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.place.BitcoinLayer
import to.pubky.maps.place.BitcoinLayerState
import to.pubky.maps.place.BitcoinPlace
import to.pubky.maps.place.BitcoinPlacesFile
import to.pubky.maps.place.BitcoinPlacesSource
import to.pubky.maps.place.BtcMapChange
import to.pubky.maps.place.CellLayerState
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingFindArea
import to.pubky.maps.place.ForagingFindCell
import to.pubky.maps.place.ForagingFindsState
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForestLayerState
import to.pubky.maps.place.ForagingLayer
import to.pubky.maps.place.ForagingLayerState
import to.pubky.maps.place.ForagingRating
import to.pubky.maps.place.ForagingWeather
import to.pubky.maps.place.ForagingWeatherSource
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.KeptVeganPlaces
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.MotorhomeKind
import to.pubky.maps.place.MotorhomeLayer
import to.pubky.maps.place.MotorhomePlace
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.ResourceView
import to.pubky.maps.place.SacScale
import to.pubky.maps.place.StreetPhotoLayerState
import to.pubky.maps.place.StreetPhotoTiles
import to.pubky.maps.place.TrailConditionsLayer
import to.pubky.maps.place.TrailWay
import to.pubky.maps.place.TransitOverpassCell
import to.pubky.maps.place.TransitOverpassLayer
import to.pubky.maps.place.TransitOverpassRoute
import to.pubky.maps.place.TransitOverpassStop
import to.pubky.maps.place.Vegan
import to.pubky.maps.place.VeganLayer
import to.pubky.maps.place.VeganPlace
import to.pubky.maps.place.VeganSource
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.place.WheelchairLayer
import to.pubky.maps.place.WheelchairPlace
import to.pubky.maps.place.gridCellOf
import to.pubky.maps.place.osmBitcoinPlace
import to.pubky.maps.routing.EmissionZone
import to.pubky.maps.routing.EmissionZoneStore
import to.pubky.maps.routing.isEmissionZoneActiveToday
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import to.pubky.maps.write.Kept
import to.pubky.maps.write.SavedEntry
import kotlin.coroutines.CoroutineContext
import kotlin.math.nextDown
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MapLayerStatusTest {
    private val lucerneView = GeoBox(west = 8.30, south = 47.04, east = 8.32, north = 47.06)
    private val tokyoView = GeoBox(west = 139.75, south = 35.67, east = 139.78, north = 35.69)
    private val nairobiView = GeoBox(west = 36.81, south = -1.30, east = 36.84, north = -1.27)

    @Test
    fun everyMapDetailHasTextOrDrawingInEveryState() {
        val allStates =
            listOf(
                MapDetailStatus.TooFarOut(16.0),
                MapDetailStatus.Loading,
                MapDetailStatus.Empty(),
                MapDetailStatus.Drawn,
                MapDetailStatus.Unreachable,
                MapDetailStatus.Offline,
                MapDetailStatus.NeedsConnection,
            )
        val cities = listOf(lucerneView, nairobiView, tokyoView)
        for (detail in MapDetail.entries) {
            assertFalse(detail.title.isBlank(), "${detail.name} title must not be blank")
            assertFalse(detail.reachName.isBlank(), "${detail.name} reachName must not be blank")
            assertTrue(detail.nearestTargetZoom(0.0) > 0.0, "${detail.name} nearestTargetZoom must be positive")
            for (status in allStates) {
                val message = layerStatusMessage(detail, status)
                if (status == MapDetailStatus.Drawn) {
                    assertNull(message, "${detail.name} Drawn should have no message")
                    assertNull(tileStatusLabel(status), "${detail.name} Drawn should have no tile label")
                } else {
                    assertFalse(message.isNullOrBlank(), "${detail.name} in $status must have a map message")
                    if (status != MapDetailStatus.Offline) {
                        assertFalse(
                            tileStatusLabel(status).isNullOrBlank(),
                            "${detail.name} in $status must have a tile label",
                        )
                    }
                }
            }
            for (cityView in cities) {
                // Verify detailStatus evaluates every detail across Offline, Loading, Empty, Drawn, Unreachable and TooFarOut.
                val offlineSignal = MapDetailStatusSignals(MapLayerChoice(MapType.Default, setOf(detail), usable = false), 15.0, cityView)
                val offlineStatus = assertNotNull(detailStatus(detail, offlineSignal), "${detail.name} offline in $cityView")
                if (detail.needsConnection) {
                    assertEquals(MapDetailStatus.Offline, offlineStatus, "${detail.name} must be Offline when !usable")
                } else {
                    assertTrue(offlineStatus != MapDetailStatus.Offline, "${detail.name} works offline")
                }

                val loadingSignals = loadingSignalsFor(detail, cityView)
                assertEquals(MapDetailStatus.Loading, detailStatus(detail, loadingSignals), "${detail.name} loading in $cityView")

                val drawnSignals = drawnSignalsFor(detail, cityView)
                assertEquals(MapDetailStatus.Drawn, detailStatus(detail, drawnSignals), "${detail.name} drawn in $cityView")

                val emptySignals = emptySignalsFor(detail, cityView)
                if (detail !in setOf(MapDetail.Cycling, MapDetail.Hiking)) {
                    assertIs<MapDetailStatus.Empty>(detailStatus(detail, emptySignals), "${detail.name} empty in $cityView")
                }

                if (detail.service != null) {
                    val unreachableSignals = unreachableSignalsFor(detail, cityView)
                    assertEquals(
                        MapDetailStatus.Unreachable,
                        detailStatus(detail, unreachableSignals),
                        "${detail.name} unreachable in $cityView",
                    )
                }

                val minZoom = minZoomOf(detail)
                if (minZoom > 0.0) {
                    val tooFarSignals =
                        MapDetailStatusSignals(
                            choice = MapLayerChoice(MapType.Default, setOf(detail), usable = true),
                            zoom = minZoom - 0.5,
                            view = cityView,
                        )
                    val status =
                        assertIs<MapDetailStatus.TooFarOut>(
                            detailStatus(detail, tooFarSignals),
                            "${detail.name} too far out in $cityView",
                        )
                    assertEquals(minZoom, status.minZoom)
                    // A flight to a layer's zoom can rest a rounding error under it; the map draws the layer there.
                    val afterFlight = detailStatus(detail, tooFarSignals.copy(zoom = minZoom - 2e-9))
                    assertFalse(afterFlight is MapDetailStatus.TooFarOut, "${detail.name} a hair under its zoom in $cityView")
                }
            }
        }
        assertEquals(14.0, WheelchairLayer.MIN_ZOOM)
        assertEquals(14.0, VeganLayer.MIN_ZOOM)
        assertEquals(11.0, MotorhomeLayer.MIN_ZOOM)
        assertEquals(14.0, MotorhomeLayer.BADGE_MIN_ZOOM)
        assertEquals(14.1, MapDetail.Wheelchair.nearestTargetZoom(12.0))
        assertEquals(14.1, MapDetail.Vegan.nearestTargetZoom(12.0))
        assertEquals(11.1, MapDetail.Motorhomes.nearestTargetZoom(8.0))
        val bitcoinOfflineNeedsList =
            MapDetailStatusSignals(
                choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Bitcoin), usable = false),
                zoom = 15.0,
                view = nairobiView,
                bitcoin = BitcoinLayerState.NeedsConnection,
            )
        assertEquals(MapDetailStatus.NeedsConnection, detailStatus(MapDetail.Bitcoin, bitcoinOfflineNeedsList))
    }

    @Test
    fun detailGridColumnsAdaptAcrossPhoneWidthsAndFontScales() {
        assertEquals(3, detailGridColumns(availableWidth = 312.dp, fontScale = 1.0f)) // 360 dp phone
        assertEquals(2, detailGridColumns(availableWidth = 312.dp, fontScale = 1.3f))
        assertEquals(2, detailGridColumns(availableWidth = 312.dp, fontScale = 2.0f))
        assertEquals(3, detailGridColumns(availableWidth = 336.dp, fontScale = 1.0f)) // 384 dp phone
        assertEquals(3, detailGridColumns(availableWidth = 336.dp, fontScale = 1.3f))
        assertEquals(2, detailGridColumns(availableWidth = 336.dp, fontScale = 1.5f))
        assertEquals(4, detailGridColumns(availableWidth = 345.dp, fontScale = 1.0f)) // 393 dp phone
        assertEquals(3, detailGridColumns(availableWidth = 345.dp, fontScale = 1.15f))
        assertEquals(4, detailGridColumns(availableWidth = 363.4.dp, fontScale = 1.0f)) // 412 dp @ 2.625x Pixel 7
        assertEquals(3, detailGridColumns(availableWidth = 364.dp, fontScale = 1.3f))
        assertEquals(2, detailGridColumns(availableWidth = 364.dp, fontScale = 2.0f))
        assertEquals(4, detailGridColumns(availableWidth = 384.dp, fontScale = 1.0f)) // tablet cap
    }

    @Test
    fun expectedWordingMatchesSpecification() {
        assertEquals(
            "Zoom in to see wheelchair access",
            layerStatusMessage(MapDetail.Wheelchair, MapDetailStatus.TooFarOut(16.0)),
        )
        assertEquals(
            "Loading vegan places",
            layerStatusMessage(MapDetail.Vegan, MapDetailStatus.Loading),
        )
        assertEquals(
            "No bitcoin places here",
            layerStatusMessage(MapDetail.Bitcoin, MapDetailStatus.Empty(GeoPoint(47.37, 8.54))),
        )
        assertEquals(
            "Can't reach the vegan layer",
            layerStatusMessage(MapDetail.Vegan, MapDetailStatus.Unreachable),
        )
        assertEquals("Zoom in", tileStatusLabel(MapDetailStatus.TooFarOut(16.0)))
        assertEquals("Loading…", tileStatusLabel(MapDetailStatus.Loading))
        assertEquals("None here", tileStatusLabel(MapDetailStatus.Empty()))
        assertEquals("Can't reach", tileStatusLabel(MapDetailStatus.Unreachable))
        assertEquals("Needs connection", tileStatusLabel(MapDetailStatus.NeedsConnection))
    }

    @Test
    fun emptyBookmarksAndOverpassReturnNearestPlaceInLoadedData() {
        val tokyoSaved =
            SavedEntry(
                place = "https://www.openstreetmap.org/node/1",
                name = "Tokyo Cafe",
                kept = Kept.Phone,
                point = GeoPoint(35.68, 139.77),
            )
        val signals =
            MapDetailStatusSignals(
                choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Bookmarks), usable = true),
                zoom = 15.0,
                view = nairobiView,
                ownLoaded = true,
                savedPins = listOf(tokyoSaved),
            )
        val status = assertIs<MapDetailStatus.Empty>(detailStatus(MapDetail.Bookmarks, signals))
        assertEquals(GeoPoint(35.68, 139.77), status.nearest)
    }

    @Test
    fun singleCellOverpassFailureReportsUnreachableInsteadOfEmpty() =
        runTest {
            val layer =
                VeganLayer(
                    source = VeganSource { _, _ -> SourceAnswer.Unreachable },
                    scope = backgroundScope,
                    health = ServiceHealth(),
                    io = StandardTestDispatcher(testScheduler),
                )
            layer.onCameraIdle(lucerneView, zoom = 16.0, servers = listOf("https://overpass.example"), online = true)
            // Before fetch runs, loading is true.
            assertTrue(layer.state.value.loading)
            runCurrent()
            val state = layer.state.value
            assertFalse(state.loading)
            // Wheelchair/Vegan use minFailuresForNotice = 2 for ServiceHealth, so 1 failure keeps unreachable false
            // while hasFailedCellInView is true so the layer does not lie "No vegan places here".
            assertFalse(state.unreachable)
            assertTrue(state.hasFailedCellInView)
            val signals =
                MapDetailStatusSignals(
                    choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Vegan), usable = true),
                    zoom = 16.0,
                    view = lucerneView,
                    vegan = state,
                )
            assertEquals(MapDetailStatus.Unreachable, detailStatus(MapDetail.Vegan, signals))
        }

    @Test
    fun overpassCellLayerLoadingClearsAfterEmptyAnswer() =
        runTest {
            val gate = CompletableDeferred<SourceAnswer<List<VeganPlace>>>()
            val layer =
                VeganLayer(
                    source = VeganSource { _, _ -> gate.await() },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                )
            layer.onCameraIdle(nairobiView, zoom = 16.0, servers = listOf("https://overpass.example"), online = true)
            assertTrue(layer.state.value.loading)
            val signalsWhileLoading =
                MapDetailStatusSignals(
                    choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Vegan), usable = true),
                    zoom = 16.0,
                    view = nairobiView,
                    vegan = layer.state.value,
                )
            assertEquals(MapDetailStatus.Loading, detailStatus(MapDetail.Vegan, signalsWhileLoading))

            gate.complete(SourceAnswer.Answered(emptyList(), "https://overpass.example"))
            runCurrent()
            assertFalse(layer.state.value.loading)
            assertFalse(layer.state.value.hasFailedCellInView)
            val signalsAfterEmpty = signalsWhileLoading.copy(vegan = layer.state.value)
            assertEquals(MapDetailStatus.Empty(), detailStatus(MapDetail.Vegan, signalsAfterEmpty))
        }

    @Test
    fun bitcoinLayerReportsEmptyWithNearestPlaceOutsideCurrentView() =
        runTest {
            val lucerneBtc = BitcoinPlace(id = 1L, lat = 47.05, lon = 8.31, name = "Lucerne BTC", osm = "node:1")
            val tokyoBtc = BitcoinPlace(id = 2L, lat = 35.68, lon = 139.77, name = "Tokyo BTC", osm = "node:2")
            val layer =
                BitcoinLayer(
                    source =
                        BitcoinPlacesSource { servers, _ ->
                            SourceAnswer.Answered(
                                listOf(
                                    BtcMapChange(1L, lucerneBtc, null),
                                    BtcMapChange(2L, tokyoBtc, null),
                                ),
                                servers.first(),
                            )
                        },
                    file =
                        object : BitcoinPlacesFile {
                            private var raw: String? = null

                            override suspend fun read(): String? = raw

                            override suspend fun write(text: String) {
                                raw = text
                            }
                        },
                    scope = backgroundScope,
                    work = StandardTestDispatcher(testScheduler),
                    io = StandardTestDispatcher(testScheduler),
                )
            layer.show(listOf("https://btcmap.example"), online = true)
            layer.onCameraIdle(nairobiView, zoom = 15.0)
            runCurrent()
            val emptyShown = assertIs<BitcoinLayerState.Shown>(layer.state.value)
            assertFalse(emptyShown.hasInView)
            // Tokyo is closer to Nairobi than Lucerne? Wait: Lucerne (47N, 8E) vs Tokyo (35N, 139E) from Nairobi (-1S, 36E) -> Lucerne is closer.
            assertEquals(GeoPoint(47.05, 8.31), emptyShown.nearestOutOfView)

            layer.onCameraIdle(tokyoView, zoom = 15.0)
            runCurrent()
            val drawnShown = assertIs<BitcoinLayerState.Shown>(layer.state.value)
            assertTrue(drawnShown.hasInView)
            assertNull(drawnShown.nearestOutOfView)
        }

    @Test
    fun detailStatusZoomThresholdMatchesLayerMinZoomExactBoundary() {
        val threshold = layerMinZoom(WheelchairLayer.MIN_ZOOM).toDouble()
        val signals =
            emptySignalsFor(MapDetail.Wheelchair).copy(
                wheelchair = null,
                zoom = threshold,
            )
        assertEquals(MapDetailStatus.Loading, detailStatus(MapDetail.Wheelchair, signals))
        assertEquals(
            MapDetailStatus.TooFarOut(WheelchairLayer.MIN_ZOOM),
            detailStatus(MapDetail.Wheelchair, signals.copy(zoom = threshold.nextDown())),
        )
    }

    @Test
    fun foragingAndMapPlacesLayersTrackLoadingState() =
        runTest {
            val foragingGate = CompletableDeferred<SourceAnswer<Map<ForagingCell, ForagingWeather>>>()
            val foragingLayer =
                ForagingLayer(
                    source = ForagingWeatherSource { _, _ -> foragingGate.await() },
                    scope = backgroundScope,
                )
            foragingLayer.onCameraIdle(lucerneView, zoom = 11.0, servers = listOf("https://open-meteo.example"), online = true)
            assertTrue(foragingLayer.state.value.loading)
            foragingGate.complete(SourceAnswer.Answered(emptyMap(), "https://open-meteo.example"))
            runCurrent()
            assertFalse(foragingLayer.state.value.loading)

            val placeGate = CompletableDeferred<SourceAnswer<MapPlacesPage>>()
            val placesLayer =
                MapPlacesLayer(
                    data =
                        object : PlaceData {
                            override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = error("not used")

                            override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = error("not used")

                            override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = error("not used")

                            override suspend fun placesIn(
                                bbox: GeoBox,
                                cursor: String?,
                            ): SourceAnswer<MapPlacesPage> = placeGate.await()

                            override suspend fun views(
                                uris: List<String>,
                                viewer: String?,
                            ): SourceAnswer<List<ResourceView>> = error("not used")

                            override suspend fun posts(
                                resourceId: String,
                                embeds: Boolean,
                                skip: Int,
                                limit: Int,
                            ): SourceAnswer<List<PlacePost>> = error("not used")

                            override suspend fun people(
                                ids: List<String>,
                                viewer: String?,
                            ): SourceAnswer<List<PlacePerson>> = error("not used")
                        },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                )
            placesLayer.onCameraIdle(lucerneView, zoom = 13.0)
            assertTrue(placesLayer.state.value.loading)
            placeGate.complete(SourceAnswer.Unreachable)
            runCurrent()
            // First failure waits for the short grace retry before flagging unreachable.
            assertTrue(placesLayer.state.value.loading)
            assertFalse(placesLayer.state.value.unreachable)
            advanceTimeBy(2_000L)
            runCurrent()
            assertFalse(placesLayer.state.value.loading)
            assertTrue(placesLayer.state.value.unreachable)
        }

    @Test
    fun layerNoticePriorityAndDrawnClearsNotice() {
        val zoomNotice = MapNotice.LayerStatus(MapDetail.Wheelchair, MapDetailStatus.TooFarOut(16.0))
        // Layer status shows ahead of background Missing and UpdateReady, and behind Region / SearchThisArea.
        assertEquals(
            zoomNotice,
            shownNotices(
                mapUnavailable = false,
                offline = false,
                connected = true,
                regions = true,
                region = null,
                searchThisArea = false,
                missing = setOf(ServicePart.Pinakes),
                dismissedParts = emptySet(),
                update = true,
                layerStatus = zoomNotice,
            ).chip,
        )
        val download = RegionNotice.Download("ch-zh", "Zürich", 1000)
        assertEquals(
            MapNotice.Region(download),
            shownNotices(
                mapUnavailable = false,
                offline = true,
                connected = false,
                regions = true,
                region = download,
                searchThisArea = false,
                missing = emptySet(),
                dismissedParts = emptySet(),
                update = false,
                layerStatus = zoomNotice,
            ).chip,
        )
        // When the active layer's outage is the only missing part, Missing handles it.
        val veganUnreachable = MapNotice.LayerStatus(MapDetail.Vegan, MapDetailStatus.Unreachable)
        assertEquals(
            MapNotice.Missing(setOf(ServicePart.Vegan)),
            shownNotices(
                mapUnavailable = false,
                offline = false,
                connected = true,
                regions = true,
                region = null,
                searchThisArea = false,
                missing = setOf(ServicePart.Vegan),
                dismissedParts = emptySet(),
                update = false,
                layerStatus = veganUnreachable,
            ).chip,
        )
        // Drawn produces no notice.
        assertNull(layerNoticeOf(MapDetail.Vegan, mapOf(MapDetail.Vegan to MapDetailStatus.Drawn)))
        assertNull(layerNoticeOf(MapDetail.Hiking, mapOf(MapDetail.Hiking to MapDetailStatus.Offline)))

        // Dismissing Missing for the active layer keeps LayerStatus(Unreachable) from popping right back up.
        assertNull(
            shownNotices(
                mapUnavailable = false,
                offline = false,
                connected = true,
                regions = true,
                region = null,
                searchThisArea = false,
                missing = setOf(ServicePart.Vegan),
                dismissedParts = setOf(ServicePart.Vegan),
                update = false,
                layerStatus = veganUnreachable,
            ).chip,
        )
    }

    @Test
    fun overpassToggleOffAndBackOnDuringFetchKeepsLoadingAndHeldOrSettlingAvoidFalseStates() =
        runTest {
            val gate = CompletableDeferred<SourceAnswer<List<VeganPlace>>>()
            val layer =
                VeganLayer(
                    source = { _, _ -> gate.await() },
                    scope = backgroundScope,
                )
            layer.onCameraIdle(lucerneView, zoom = 16.5, servers = listOf("https://ovp.example"), online = true)
            assertTrue(layer.state.value.loading)

            // Hide and re-enable before the in-flight Overpass request finishes.
            layer.hide()
            assertFalse(layer.state.value.loading)
            layer.onCameraIdle(lucerneView, zoom = 16.5, servers = listOf("https://ovp.example"), online = true)
            assertTrue(layer.state.value.loading)
            assertEquals(
                MapDetailStatus.Loading,
                detailStatus(
                    MapDetail.Vegan,
                    MapDetailStatusSignals(
                        choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Vegan), usable = true),
                        zoom = 16.5,
                        view = lucerneView,
                        vegan = layer.state.value,
                    ),
                ),
            )
            gate.complete(SourceAnswer.Answered(emptyList(), "https://ovp.example"))
            runCurrent()
            assertFalse(layer.state.value.loading)

            // Held on dropped pin avoids Loading, per-detail heldDetails keeps unasked layers quiet even when another toggles.
            assertNull(
                detailStatus(
                    MapDetail.Vegan,
                    loadingSignalsFor(MapDetail.Vegan).copy(vegan = CellLayerState(zoomedOut = true), held = true),
                ),
            )
            val perDetailSignals =
                loadingSignalsFor(MapDetail.Vegan).copy(
                    choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Vegan, MapDetail.Bookmarks), usable = true),
                    vegan = CellLayerState(zoomedOut = true),
                    ownLoaded = true,
                    heldDetails = setOf(MapDetail.Vegan),
                )
            assertNull(detailStatus(MapDetail.Vegan, perDetailSignals))
            assertEquals(MapDetailStatus.Empty(), detailStatus(MapDetail.Bookmarks, perDetailSignals))
        }

    @Test
    fun foragingAndOverpassCancelledJobsDoNotClearNewLoadingFlagAndMapPlacesKeepsLoadingAfterZoomBack() =
        runTest {
            val foragingGate1 = CompletableDeferred<SourceAnswer<Map<ForagingCell, ForagingWeather>>>()
            val foragingGate2 = CompletableDeferred<SourceAnswer<Map<ForagingCell, ForagingWeather>>>()
            var foragingCall = 0
            val foragingLayer =
                ForagingLayer(
                    source =
                        ForagingWeatherSource { _, _ ->
                            if (++foragingCall == 1) foragingGate1.await() else foragingGate2.await()
                        },
                    scope = backgroundScope,
                )
            foragingLayer.onCameraIdle(lucerneView, zoom = 11.0, servers = listOf("https://open-meteo.example"), online = true)
            assertTrue(foragingLayer.state.value.loading)
            runCurrent()
            foragingLayer.onCameraIdle(tokyoView, zoom = 11.0, servers = listOf("https://open-meteo.example"), online = true)
            runCurrent()
            assertTrue(foragingLayer.state.value.loading, "old cancelled foraging job must not clear new loading flag")
            foragingGate2.complete(SourceAnswer.Answered(emptyMap(), "https://open-meteo.example"))
            runCurrent()
            assertFalse(foragingLayer.state.value.loading)

            val queuedIo =
                object : CoroutineDispatcher() {
                    private val queue = ArrayDeque<Runnable>()

                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        queue += block
                    }

                    fun runAll() {
                        while (queue.isNotEmpty()) queue.removeFirst().run()
                    }
                }
            val veganLayer =
                VeganLayer(
                    source = VeganSource { _, _ -> SourceAnswer.Answered(emptyList(), "https://ovp.example") },
                    scope = backgroundScope,
                    offline = KeptVeganPlaces { emptyList() },
                    io = queuedIo,
                )
            veganLayer.onCameraIdle(lucerneView, zoom = 16.5, servers = listOf("https://ovp.example"), online = false)
            assertTrue(veganLayer.state.value.loading)
            // Start offlineJob1 on queuedIo, then pan to cancel offlineJob1 and start offlineJob2.
            runCurrent()
            veganLayer.onCameraIdle(tokyoView, zoom = 16.5, servers = listOf("https://ovp.example"), online = false)
            runCurrent()
            assertTrue(veganLayer.state.value.loading, "old cancelled offline job must not clear new readingOffline flag")
            queuedIo.runAll()
            runCurrent()
            assertFalse(veganLayer.state.value.loading)

            val placeGate = CompletableDeferred<SourceAnswer<MapPlacesPage>>()
            val placesLayer =
                MapPlacesLayer(
                    data =
                        object : PlaceData {
                            override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = error("not used")

                            override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = error("not used")

                            override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = error("not used")

                            override suspend fun placesIn(
                                bbox: GeoBox,
                                cursor: String?,
                            ): SourceAnswer<MapPlacesPage> = placeGate.await()

                            override suspend fun views(
                                uris: List<String>,
                                viewer: String?,
                            ): SourceAnswer<List<ResourceView>> = error("not used")

                            override suspend fun posts(
                                resourceId: String,
                                embeds: Boolean,
                                skip: Int,
                                limit: Int,
                            ): SourceAnswer<List<PlacePost>> = error("not used")

                            override suspend fun people(
                                ids: List<String>,
                                viewer: String?,
                            ): SourceAnswer<List<PlacePerson>> = error("not used")
                        },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                )
            placesLayer.onCameraIdle(lucerneView, zoom = 13.0)
            assertTrue(placesLayer.state.value.loading)
            placesLayer.onCameraIdle(lucerneView, zoom = 11.0)
            assertTrue(placesLayer.state.value.hidden)
            assertFalse(placesLayer.state.value.loading)
            placesLayer.onCameraIdle(lucerneView, zoom = 13.0)
            assertFalse(placesLayer.state.value.hidden)
            assertTrue(placesLayer.state.value.loading, "in-flight request must keep loading=true after zooming back above 12")
            assertEquals(
                MapDetailStatus.Loading,
                detailStatus(
                    MapDetail.PubkyPlaces,
                    MapDetailStatusSignals(
                        choice = MapLayerChoice(MapType.Default, setOf(MapDetail.PubkyPlaces), usable = true),
                        zoom = 13.0,
                        view = lucerneView,
                        pubkyPlaces = placesLayer.state.value,
                    ),
                ),
            )
            placeGate.complete(SourceAnswer.Answered(MapPlacesPage(emptyList(), null), "p"))
            runCurrent()
            assertFalse(placesLayer.state.value.loading)
        }

    @Test
    fun observeRenderedLayerDrawnStopsAfterDrawnOrIdleAndResolvesViaFallbackWhenIdleMissed() =
        runTest {
            val events = MutableSharedFlow<RenderedWatchEvent>(extraBufferCapacity = 16)
            val drawnState = androidx.compose.runtime.mutableStateOf<Boolean?>(null)
            var stylePresent = true
            var currentDrawn: Boolean? = false
            var queryCalls = 0
            val watchJob =
                backgroundScope.launch {
                    observeRenderedLayerDrawn(
                        events = events,
                        active = true,
                        cameraState = { RenderedWatchCamera.Rest(16.0, "box1") },
                        hasStyleLayer = { stylePresent },
                        queryDrawn = {
                            queryCalls++
                            currentDrawn
                        },
                        targetState = drawnState,
                        idleFallbackMs = 600L,
                    )
                }
            runCurrent()
            assertNull(drawnState.value)
            val initialQueries = queryCalls

            // First Frame draws features -> resolves true and stops querying on later frames.
            currentDrawn = true
            events.emit(RenderedWatchEvent.Frame)
            runCurrent()
            assertEquals(true, drawnState.value)
            val queriesAfterDrawn = queryCalls
            repeat(20) {
                events.emit(RenderedWatchEvent.Frame)
            }
            runCurrent()
            assertEquals(queriesAfterDrawn, queryCalls, "must stop querying Frame once drawn")
            watchJob.cancel()

            // Empty area: Idle resolves false and stops querying on later Frame events.
            val emptyState = androidx.compose.runtime.mutableStateOf<Boolean?>(null)
            currentDrawn = false
            queryCalls = 0
            val emptyJob =
                backgroundScope.launch {
                    observeRenderedLayerDrawn(
                        events = events,
                        active = true,
                        cameraState = { RenderedWatchCamera.Rest(16.0, "box2") },
                        hasStyleLayer = { true },
                        queryDrawn = {
                            queryCalls++
                            currentDrawn
                        },
                        targetState = emptyState,
                        idleFallbackMs = 600L,
                    )
                }
            runCurrent()
            events.emit(RenderedWatchEvent.Idle)
            runCurrent()
            assertEquals(false, emptyState.value)
            val queriesAfterIdle = queryCalls
            repeat(20) {
                events.emit(RenderedWatchEvent.Frame)
            }
            runCurrent()
            assertEquals(queriesAfterIdle, queryCalls, "must stop querying Frame after Idle")
            emptyJob.cancel()

            // Idle missed before collector started: style arrives, fallback resolves false instead of hanging on Loading.
            val missedState = androidx.compose.runtime.mutableStateOf<Boolean?>(null)
            stylePresent = false
            val missedJob =
                backgroundScope.launch {
                    observeRenderedLayerDrawn(
                        events = events,
                        active = true,
                        cameraState = { RenderedWatchCamera.Rest(16.0, "box3") },
                        hasStyleLayer = { stylePresent },
                        queryDrawn = { false },
                        targetState = missedState,
                        idleFallbackMs = 600L,
                    )
                }
            runCurrent()
            advanceTimeBy(700L)
            runCurrent()
            assertNull(missedState.value, "fallback timer must not fire before style layer exists")

            stylePresent = true
            events.emit(RenderedWatchEvent.Frame)
            runCurrent()
            assertNull(missedState.value)
            advanceTimeBy(600L)
            runCurrent()
            assertNull(missedState.value, "fallback at 600 ms must keep status on Loading, not false Empty")
            advanceTimeBy(4_400L)
            runCurrent()
            assertEquals(false, missedState.value, "longer settle must resolve empty view when Idle was missed")
            missedJob.cancel()
            assertTrue(initialQueries >= 1)
        }

    @Test
    fun observeRenderedLayerDrawnLateTilesAt2sResolveDrawnWithoutFalseEmpty() =
        runTest {
            val events = MutableSharedFlow<RenderedWatchEvent>(extraBufferCapacity = 16)
            val drawnState = androidx.compose.runtime.mutableStateOf<Boolean?>(null)
            val seenDrawnStates = mutableListOf<Boolean?>()
            var currentDrawn: Boolean? = false

            val watchJob =
                backgroundScope.launch {
                    observeRenderedLayerDrawn(
                        events = events,
                        active = true,
                        cameraState = { RenderedWatchCamera.Rest(16.0, "slow-tiles") },
                        hasStyleLayer = { true },
                        queryDrawn = { currentDrawn },
                        targetState = drawnState,
                        idleFallbackMs = 600L,
                    )
                }
            runCurrent()
            seenDrawnStates += drawnState.value
            assertNull(drawnState.value)

            // Past the 600 ms fallback, slow tiles have not arrived yet -> must stay Loading (null), never Empty (false).
            advanceTimeBy(600L)
            runCurrent()
            seenDrawnStates += drawnState.value
            assertNull(drawnState.value)

            // Simulate a pulsing location dot at 1000 ms and 1500 ms before tiles arrive at 2000 ms.
            advanceTimeBy(400L)
            events.emit(RenderedWatchEvent.Frame)
            runCurrent()
            seenDrawnStates += drawnState.value
            assertNull(drawnState.value)

            advanceTimeBy(500L)
            events.emit(RenderedWatchEvent.Frame)
            runCurrent()
            seenDrawnStates += drawnState.value
            assertNull(drawnState.value)

            // Tiles arrive and draw at 2000 ms without an Idle event -> must become Drawn (true), clearing the notice.
            advanceTimeBy(500L)
            currentDrawn = true
            events.emit(RenderedWatchEvent.Frame)
            runCurrent()
            advanceTimeBy(1_000L)
            runCurrent()
            seenDrawnStates += drawnState.value
            assertEquals(true, drawnState.value)
            assertFalse(false in seenDrawnStates, "must never emit Empty (false) while slow tiles load: $seenDrawnStates")

            val activeSignals =
                emptySignalsFor(MapDetail.StreetPhotos).copy(
                    zoom = 16.0,
                    streetPhotos =
                        StreetPhotoLayerState.Shown(
                            StreetPhotoTiles("https://p.test/{z}/{x}/{y}.mvt", 15, "https://p.test"),
                        ),
                    streetPhotosDrawn = drawnState.value,
                )
            val statuses = detailStatusesOf(activeSignals)
            assertEquals(MapDetailStatus.Drawn, statuses[MapDetail.StreetPhotos])
            assertNull(layerNoticeOf(MapDetail.StreetPhotos, statuses))
            watchJob.cancel()
        }

    @Test
    fun observeRenderedLayerDrawnCapsQueriesAcross100FramesAfterFallbackInEmptyArea() =
        runTest {
            val events = MutableSharedFlow<RenderedWatchEvent>(extraBufferCapacity = 128)
            val drawnState = androidx.compose.runtime.mutableStateOf<Boolean?>(null)
            var queryCalls = 0

            val watchJob =
                backgroundScope.launch {
                    observeRenderedLayerDrawn(
                        events = events,
                        active = true,
                        cameraState = { RenderedWatchCamera.Rest(16.0, "empty-pulsing") },
                        hasStyleLayer = { true },
                        queryDrawn = {
                            queryCalls++
                            false
                        },
                        targetState = drawnState,
                        idleFallbackMs = 600L,
                    )
                }
            runCurrent()
            advanceTimeBy(600L)
            runCurrent()
            assertNull(drawnState.value, "must stay Loading right after 600 ms fallback")
            val queriesAtFallback = queryCalls

            // Emit 100 Frame events after the fallback (like a pulsing location dot) over ~4 s before empty settle.
            repeat(100) { idx ->
                events.emit(RenderedWatchEvent.Frame)
                if (idx % 2 == 1) {
                    advanceTimeBy(80L)
                }
                runCurrent()
            }
            val queriesDuringCooldownWindow = queryCalls - queriesAtFallback
            assertTrue(
                queriesDuringCooldownWindow in 1..6,
                "100 frames over ~4 s after fallback must be throttled to ~1/s, saw $queriesDuringCooldownWindow",
            )
            assertNull(drawnState.value, "must stay Loading until Idle or longer empty settle")

            // After the longer empty settle window, it resolves to Empty and ignores later frames.
            advanceTimeBy(1_500L)
            runCurrent()
            assertEquals(false, drawnState.value)
            val queriesAtEnd = queryCalls
            repeat(20) {
                events.emit(RenderedWatchEvent.Frame)
            }
            runCurrent()
            assertEquals(queriesAtEnd, queryCalls, "must stop querying once settled Empty")
            watchJob.cancel()
        }

    @Test
    fun observeRenderedLayerDrawnResolvesEmptyWhenIdleWasMissedBeforeCollectorStarted() =
        runTest {
            val events = MutableSharedFlow<RenderedWatchEvent>(extraBufferCapacity = 16)
            val drawnState = androidx.compose.runtime.mutableStateOf<Boolean?>(null)
            var stylePresent = false

            val watchJob =
                backgroundScope.launch {
                    observeRenderedLayerDrawn(
                        events = events,
                        active = true,
                        cameraState = { RenderedWatchCamera.Rest(16.0, "idle-missed") },
                        hasStyleLayer = { stylePresent },
                        queryDrawn = { false },
                        targetState = drawnState,
                        idleFallbackMs = 600L,
                    )
                }
            runCurrent()

            // Idle fires before the style layer is ready / before eventsJob starts listening.
            events.emit(RenderedWatchEvent.Idle)
            runCurrent()
            stylePresent = true
            events.emit(RenderedWatchEvent.Frame)
            runCurrent()
            assertNull(drawnState.value)

            // Past 600 ms fallback, still Loading; after longer settle without another Idle, ends in Empty.
            advanceTimeBy(600L)
            runCurrent()
            assertNull(drawnState.value)

            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(false, drawnState.value)
            watchJob.cancel()
        }

    @Test
    fun pubkyPlacesReachNameUsesExpectedCasing() {
        assertEquals("Pubky places", MapDetail.PubkyPlaces.reachName)
    }

    @Test
    fun bitcoinLayerEmptyViewPublishesHasInViewFalseAndForagingTracksForestLoading() =
        runTest {
            val layer =
                BitcoinLayer(
                    source = { servers, _ -> SourceAnswer.Answered(emptyList(), servers.first()) },
                    file =
                        object : BitcoinPlacesFile {
                            override suspend fun read(): String? = null

                            override suspend fun write(text: String) {}
                        },
                    scope = backgroundScope,
                    work = StandardTestDispatcher(testScheduler),
                    io = StandardTestDispatcher(testScheduler),
                )
            layer.show(listOf("https://btcmap.example"), online = true)
            runCurrent()
            layer.onCameraIdle(nairobiView, zoom = 15.0)
            val emptyShown = assertIs<BitcoinLayerState.Shown>(layer.state.value)
            assertFalse(emptyShown.hasInView)
            assertNull(emptyShown.nearestOutOfView)

            val forestLoadingSignals =
                emptySignalsFor(MapDetail.Foraging).copy(
                    foragingForests = ForagingForestLayerState(zoomedOut = false, loading = true),
                )
            assertEquals(MapDetailStatus.Loading, detailStatus(MapDetail.Foraging, forestLoadingSignals))

            val forestFailedSignals =
                emptySignalsFor(MapDetail.Foraging).copy(
                    foragingForests = ForagingForestLayerState(zoomedOut = false, hasFailedCellInView = true),
                )
            assertEquals(MapDetailStatus.Unreachable, detailStatus(MapDetail.Foraging, forestFailedSignals))
        }

    @Test
    fun hikingStatusCountsBothWaymarkedTrailsAndSacScaleTrailConditions() {
        val point = GeoPoint(47.05, 8.31)
        val trail = TrailWay(OsmId(OsmType.Way, 1), listOf(point, GeoPoint(47.051, 8.311)), "T", SacScale.Hiking)
        val server = ServerDefaults.lists[Service.Hiking].first()

        // Waymarked Trails drawn at zoom 12 -> Hiking is Drawn (never TooFarOut for sac_scale z14).
        val tilesAtZ12 =
            MapDetailStatusSignals(
                choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Hiking), usable = true),
                zoom = 12.0,
                view = lucerneView,
                tileStates = mapOf(Service.Hiking to TileLayerState.Shown(server)),
            )
        assertEquals(MapDetailStatus.Drawn, detailStatus(MapDetail.Hiking, tilesAtZ12))

        // Waymarked Trails unreachable, but sac_scale trails drawn at z14+ -> Hiking is Drawn.
        val trailsOnlyAtZ15 =
            MapDetailStatusSignals(
                choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Hiking), usable = true),
                zoom = 15.0,
                view = lucerneView,
                tileStates = mapOf(Service.Hiking to TileLayerState.Unreachable),
                trailConditions = CellLayerState(places = listOf(trail), zoomedOut = false),
            )
        assertEquals(MapDetailStatus.Drawn, detailStatus(MapDetail.Hiking, trailsOnlyAtZ15))

        // Waymarked Trails unreachable and Overpass still loading at z14+ -> Loading.
        val loadingTrails =
            trailsOnlyAtZ15.copy(trailConditions = CellLayerState(places = emptyList(), zoomedOut = false, loading = true))
        assertEquals(MapDetailStatus.Loading, detailStatus(MapDetail.Hiking, loadingTrails))

        // Both unreachable / empty -> Unreachable.
        val bothDown =
            trailsOnlyAtZ15.copy(trailConditions = CellLayerState(places = emptyList(), zoomedOut = false, unreachable = true))
        assertEquals(MapDetailStatus.Unreachable, detailStatus(MapDetail.Hiking, bothDown))
    }

    @Test
    fun transitStatusUsesVectorSignalsAndFallsBackWhenInactive() {
        val base = MapLayerChoice(MapType.Default, setOf(MapDetail.Transit), usable = true)
        assertEquals(
            MapDetailStatus.TooFarOut(6.0),
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(choice = base, zoom = 5.5, view = lucerneView, transitVectorActive = true),
            ),
        )
        assertEquals(
            MapDetailStatus.Loading,
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = 10.0,
                    view = lucerneView,
                    transitVectorActive = true,
                    transitVectorDrawn = null,
                ),
            ),
        )
        assertEquals(
            MapDetailStatus.Drawn,
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = 10.0,
                    view = lucerneView,
                    transitVectorActive = true,
                    transitVectorDrawn = true,
                ),
            ),
        )
        assertEquals(
            MapDetailStatus.Empty(),
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = 10.0,
                    view = lucerneView,
                    transitVectorActive = true,
                    transitVectorDrawn = false,
                ),
            ),
        )
        assertEquals(
            MapDetailStatus.Unreachable,
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = 10.0,
                    view = lucerneView,
                    transitVectorActive = true,
                    transitVectorDrawn = false,
                    transitVectorRemoteFailed = true,
                ),
            ),
        )
        // Offline without a local or remote vector pack or cached Overpass cell -> NeedsConnection.
        val offlineStatus =
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(choice = base.copy(usable = false), zoom = 14.0, view = lucerneView, transitVectorActive = false),
            )!!
        assertEquals(MapDetailStatus.NeedsConnection, offlineStatus)
        assertEquals("Transit needs a connection", layerStatusMessage(MapDetail.Transit, offlineStatus))

        // Overpass z14+ fallback outside published packs: TooFarOut < 14, Loading, Drawn (online & offline cached), Empty, Unreachable.
        val tokyoView = GeoBox(west = 139.698, south = 35.656, east = 139.705, north = 35.661)
        val tokyoPoint = GeoPoint(35.6581, 139.7017)
        val tokyoCell =
            TransitOverpassCell(
                cell = gridCellOf(tokyoPoint.lat, tokyoPoint.lon),
                routes = listOf(TransitOverpassRoute(101L, "train", ref = "JY", wayIds = listOf(501L))),
                ways = mapOf(501L to listOf(tokyoPoint, GeoPoint(35.659, 139.702))),
                stops = listOf(TransitOverpassStop(OsmId(OsmType.Node, 701L), "渋谷", tokyoPoint, "train", rank = 1)),
            )
        val overpassTooFar =
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(choice = base, zoom = 13.5, view = tokyoView, transitVectorActive = false),
            )!!
        assertEquals(MapDetailStatus.TooFarOut(TransitOverpassLayer.MIN_ZOOM), overpassTooFar)
        assertEquals("Zoom in to see transit", layerStatusMessage(MapDetail.Transit, overpassTooFar))

        // While region packs/catalog are loading initially, show Loading rather than Overpass fallback.
        assertEquals(
            MapDetailStatus.Loading,
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = 13.5,
                    view = tokyoView,
                    transitVectorActive = false,
                    transitCatalogPending = true,
                ),
            ),
        )

        assertEquals(
            MapDetailStatus.Drawn,
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base.copy(usable = false),
                    zoom = 14.5,
                    view = tokyoView,
                    transitVectorActive = false,
                    transitOverpass = CellLayerState(places = listOf(tokyoCell), zoomedOut = false),
                ),
            ),
        )
        // Partial cells in view keep Loading until every cell in view finishes, and report Unreachable if one failed.
        assertEquals(
            MapDetailStatus.Loading,
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = 14.5,
                    view = tokyoView,
                    transitVectorActive = false,
                    transitOverpass = CellLayerState(places = listOf(tokyoCell), zoomedOut = false, loading = true),
                ),
            ),
        )
        assertEquals(
            MapDetailStatus.Unreachable,
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = 14.5,
                    view = tokyoView,
                    transitVectorActive = false,
                    transitOverpass =
                        CellLayerState(
                            places = listOf(tokyoCell),
                            zoomedOut = false,
                            loading = false,
                            unreachable = true,
                            hasFailedCellInView = true,
                        ),
                ),
            ),
        )
        assertEquals(
            MapDetailStatus.Unreachable,
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = 14.5,
                    view = tokyoView,
                    transitVectorActive = false,
                    transitOverpass = CellLayerState(places = emptyList(), zoomedOut = false, unreachable = true),
                ),
            ),
        )
        assertEquals(
            MapDetailStatus.Empty(),
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = 14.5,
                    view = tokyoView,
                    transitVectorActive = false,
                    transitOverpass = CellLayerState(places = emptyList(), zoomedOut = false),
                ),
            ),
        )

        // Custom Service.Transit raster URL keeps using Service.Transit tile states.
        val openRailwayMap = ServerDefaults.lists[Service.Transit].first()
        assertEquals(
            MapDetailStatus.Drawn,
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = 12.0,
                    view = tokyoView,
                    customTransitServer = true,
                    tileStates = mapOf(Service.Transit to TileLayerState.Shown(openRailwayMap)),
                ),
            ),
        )

        // Stale remote failure flag never reports Unreachable offline over a local/empty pack.
        assertEquals(
            MapDetailStatus.Empty(),
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base.copy(usable = false),
                    zoom = 10.0,
                    view = lucerneView,
                    transitVectorActive = true,
                    transitVectorDrawn = false,
                    transitVectorRemoteFailed = true,
                ),
            ),
        )
    }

    @Test
    fun transitVectorJustUnderWholeZoomSixReportsTooFarOutInsteadOfEmpty() {
        val base = MapLayerChoice(MapType.Default, setOf(MapDetail.Transit), usable = true)
        val minZoom = RegionMapFiles.TRANSIT_MIN_ZOOM.toDouble()
        for (justUnder in listOf(layerMinZoom(minZoom).toDouble(), minZoom - 5e-9, minZoom.nextDown())) {
            val status =
                detailStatus(
                    MapDetail.Transit,
                    MapDetailStatusSignals(
                        choice = base,
                        zoom = justUnder,
                        view = lucerneView,
                        transitVectorActive = true,
                        transitVectorDrawn = false,
                    ),
                )
            assertEquals(
                MapDetailStatus.TooFarOut(minZoom),
                status,
                "zoom=$justUnder is below tile source minZoom=$minZoom so must report TooFarOut",
            )
            assertEquals("Zoom in", tileStatusLabel(status!!))
            assertEquals("Zoom in to see transit", layerStatusMessage(MapDetail.Transit, status))
        }
        assertEquals(
            MapDetailStatus.Empty(),
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = minZoom,
                    view = lucerneView,
                    transitVectorActive = true,
                    transitVectorDrawn = false,
                ),
            ),
        )
        assertEquals(
            MapDetailStatus.Drawn,
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = minZoom,
                    view = lucerneView,
                    transitVectorActive = true,
                    transitVectorDrawn = true,
                ),
            ),
        )
        assertEquals(
            MapDetailStatus.TooFarOut(minZoom),
            detailStatus(
                MapDetail.Transit,
                MapDetailStatusSignals(
                    choice = base,
                    zoom = Double.NaN,
                    view = lucerneView,
                    transitVectorActive = true,
                    transitVectorDrawn = false,
                ),
            ),
        )
    }

    @Test
    fun renderedWatchCameraRespectsWholeMinZoomForVectorSource() =
        runTest {
            val minZoom = RegionMapFiles.TRANSIT_MIN_ZOOM.toDouble()
            for (justUnder in listOf(layerMinZoom(minZoom).toDouble(), minZoom - 5e-9, minZoom.nextDown())) {
                assertEquals(
                    RenderedWatchCamera.TooFarOut,
                    renderedWatchCamera(justUnder, isCameraMoving = false, boundsKey = null, minZoom = minZoom, wholeMinZoom = true),
                    "wholeMinZoom=true must treat $justUnder as TooFarOut",
                )
            }
            assertEquals(
                RenderedWatchCamera.TooFarOut,
                renderedWatchCamera(Double.NaN, isCameraMoving = false, boundsKey = null, minZoom = minZoom, wholeMinZoom = true),
            )
            assertIs<RenderedWatchCamera.Rest>(
                renderedWatchCamera(minZoom - 5e-9, isCameraMoving = false, boundsKey = null, minZoom = minZoom, wholeMinZoom = false),
            )
            assertIs<RenderedWatchCamera.Rest>(
                renderedWatchCamera(minZoom, isCameraMoving = false, boundsKey = null, minZoom = minZoom, wholeMinZoom = true),
            )

            // End-to-end observer stays null (never resolves Empty) until zoom reaches whole 6.0.
            val zoomState = mutableDoubleStateOf(minZoom - 5e-9)
            val events = MutableSharedFlow<RenderedWatchEvent>(extraBufferCapacity = 16)
            val drawnState = mutableStateOf<Boolean?>(null)
            var queryCalls = 0
            val watchJob =
                backgroundScope.launch {
                    observeRenderedLayerDrawn(
                        events = events,
                        active = true,
                        cameraState = {
                            renderedWatchCamera(
                                zoomState.doubleValue,
                                isCameraMoving = false,
                                boundsKey = null,
                                minZoom = minZoom,
                                wholeMinZoom = true,
                            )
                        },
                        hasStyleLayer = { true },
                        queryDrawn = {
                            queryCalls++
                            false
                        },
                        targetState = drawnState,
                    )
                }
            runCurrent()
            events.emit(RenderedWatchEvent.Idle)
            runCurrent()
            assertNull(drawnState.value)
            assertEquals(0, queryCalls)

            zoomState.doubleValue = minZoom
            Snapshot.sendApplyNotifications()
            runCurrent()
            events.emit(RenderedWatchEvent.Idle)
            runCurrent()
            assertEquals(false, drawnState.value)
            assertTrue(queryCalls >= 1)
            watchJob.cancel()
        }

    @Test
    fun emissionZonesStatusExcludesFutureAndExpiredPhases() {
        val futureAndExpired =
            EmissionZoneStore.parse(
                "Z\tfuture:1\tNL\tFuture 2099 Zone\tlez\t\t6\t\t\t\t\t\t24/7\t2099-01-01\t\tNDW\t2026-12-30\t\t\t\n" +
                    "P\t8.30,47.04,8.32,47.06\t8.30,47.04;8.32,47.04;8.32,47.06;8.30,47.06;8.30,47.04\n" +
                    "Z\texpired:1\tDE\tExpired 2020 Zone\tlez\t\t4\t\t\t\t\t\t24/7\t\t2020-01-01\tUBA\t2026-12-30\t\t\t\n" +
                    "P\t9.0,48.0,9.1,48.1\t9.0,48.0;9.1,48.0;9.1,48.1;9.0,48.1;9.0,48.0\n",
            )
        val status =
            detailStatus(
                MapDetail.EmissionZones,
                emptySignalsFor(MapDetail.EmissionZones, lucerneView).copy(emissionZones = futureAndExpired),
            )
        assertEquals(MapDetailStatus.Empty(null), status)
    }

    @Test
    fun emissionZonesStatusSkipsTimezoneLookupWhenDatesAreEmptyAndUsesViewMemo() {
        val zoneWithoutDates = syntheticZonesAt(lucerneView.center).single()
        var clockLookups = 0
        assertTrue(
            isEmissionZoneActiveToday(zoneWithoutDates) {
                clockLookups++
                error("must not call nowAtPoint when validFrom and validTo are empty")
            },
        )
        assertEquals(0, clockLookups)

        val memo = EmissionZonesViewMemo()
        val activeZones = listOf(zoneWithoutDates)
        val first = memo.get(activeZones, lucerneView)
        val second = memo.get(activeZones, lucerneView)
        assertTrue(first === second)
        assertTrue(first.ready)
        assertTrue(first.drawsInView)

        val farView = GeoBox(west = -1.0, south = -1.0, east = 1.0, north = 1.0)
        val outside = memo.get(listOf(zoneWithoutDates), farView)
        assertTrue(outside.ready)
        assertEquals(false, outside.drawsInView)
        assertEquals(zoneWithoutDates.center, outside.nearestOutside)

        assertEquals(
            MapDetailStatus.Loading,
            detailStatus(
                MapDetail.EmissionZones,
                emptySignalsFor(MapDetail.EmissionZones, lucerneView).copy(
                    emissionZonesViewCheck = EmissionZonesViewCheck(ready = false, drawsInView = false),
                ),
            ),
        )
        assertEquals(
            MapDetailStatus.Drawn,
            detailStatus(
                MapDetail.EmissionZones,
                emptySignalsFor(MapDetail.EmissionZones, lucerneView).copy(
                    emissionZonesViewCheck = first,
                ),
            ),
        )
        assertEquals(
            MapDetailStatus.Empty(outside.nearestOutside),
            detailStatus(
                MapDetail.EmissionZones,
                emptySignalsFor(MapDetail.EmissionZones, farView).copy(
                    emissionZonesViewCheck = outside,
                ),
            ),
        )
    }

    private fun minZoomOf(detail: MapDetail): Double =
        when (detail) {
            MapDetail.PubkyPlaces -> MapPlacesLayer.MIN_ZOOM
            MapDetail.StreetPhotos -> STREET_PHOTO_GRID_ZOOM.toDouble()
            MapDetail.Outdoor -> OUTDOOR_MIN_ZOOM
            MapDetail.Wheelchair -> WheelchairLayer.MIN_ZOOM
            MapDetail.Vegan -> VeganLayer.MIN_ZOOM
            MapDetail.Motorhomes -> MotorhomeLayer.MIN_ZOOM
            MapDetail.EmissionZones -> EMISSION_ZONE_MIN_ZOOM
            MapDetail.Foraging -> ForagingLayer.MIN_ZOOM
            MapDetail.Transit -> TransitOverpassLayer.MIN_ZOOM
            MapDetail.Bookmarks, MapDetail.Cycling, MapDetail.Hiking, MapDetail.Bitcoin -> 0.0
        }

    private fun loadingSignalsFor(
        detail: MapDetail,
        view: GeoBox = lucerneView,
    ): MapDetailStatusSignals {
        val choice = MapLayerChoice(MapType.Default, setOf(detail), usable = true)
        return MapDetailStatusSignals(
            choice = choice,
            zoom = 17.0,
            view = view,
            tileStates = detail.service?.let { mapOf(it to TileLayerState.Finding) }.orEmpty(),
            pubkyPlaces = MapPlacesState(hidden = false, loading = true),
            ownLoaded = false,
            streetPhotos = StreetPhotoLayerState.Finding,
            bitcoin = BitcoinLayerState.Loading,
            poiBaseReady = false,
            wheelchair = CellLayerState(zoomedOut = false, loading = true),
            vegan = CellLayerState(zoomedOut = false, loading = true),
            motorhomes = CellLayerState(zoomedOut = false, loading = true),
            trailConditions = CellLayerState(zoomedOut = false, loading = true),
            emissionZonesLoaded = false,
            foraging = ForagingLayerState(zoomedOut = false, loading = true),
        )
    }

    private fun drawnSignalsFor(
        detail: MapDetail,
        view: GeoBox = lucerneView,
    ): MapDetailStatusSignals {
        val choice = MapLayerChoice(MapType.Default, setOf(detail), usable = true)
        val server = detail.service?.let { ServerDefaults.lists[it].firstOrNull() }
        val point = view.center
        return MapDetailStatusSignals(
            choice = choice,
            zoom = 17.0,
            view = view,
            tileStates =
                if (detail.service != null &&
                    server != null
                ) {
                    mapOf(detail.service!! to TileLayerState.Shown(server))
                } else {
                    emptyMap()
                },
            pubkyPlaces =
                MapPlacesState(
                    places =
                        listOf(
                            MapPlace("https://osm.org/node/1", "A", point.lat, point.lon, type = "Cafe", category = "amenity/cafe"),
                        ),
                    area = view,
                    hidden = false,
                ),
            ownLoaded = true,
            savedPins = listOf(SavedEntry("https://osm.org/node/1", Kept.Phone, "Saved", point = point)),
            streetPhotos = StreetPhotoLayerState.Shown(StreetPhotoTiles("https://p.test/{z}/{x}/{y}.mvt", 15, "https://p.test")),
            streetPhotosDrawn = true,
            bitcoin =
                BitcoinLayerState.Shown(
                    listOf(osmBitcoinPlace(OsmId(OsmType.Node, 1), point.lat, point.lon, "Btc")),
                    hasInView = true,
                ),
            poiBaseReady = true,
            outdoorDrawn = true,
            wheelchair =
                CellLayerState(
                    places = listOf(WheelchairPlace(OsmId(OsmType.Node, 1), point.lat, point.lon, "W", Wheelchair.Yes)),
                    zoomedOut = false,
                ),
            vegan =
                CellLayerState(
                    places = listOf(VeganPlace(OsmId(OsmType.Node, 1), point.lat, point.lon, "V", Vegan.Yes)),
                    zoomedOut = false,
                ),
            motorhomes =
                CellLayerState(
                    places = listOf(MotorhomePlace(OsmId(OsmType.Node, 1), point.lat, point.lon, "M", MotorhomeKind.CaravanSite)),
                    zoomedOut = false,
                ),
            emissionZonesLoaded = true,
            emissionZones = syntheticZonesAt(point),
            trailConditions =
                CellLayerState(
                    places =
                        listOf(
                            TrailWay(
                                OsmId(OsmType.Way, 1),
                                listOf(point, GeoPoint(point.lat + 0.001, point.lon + 0.001)),
                                "T",
                                SacScale.Hiking,
                            ),
                        ),
                    zoomedOut = false,
                ),
            transitOverpass =
                CellLayerState(
                    places =
                        listOf(
                            TransitOverpassCell(
                                cell = gridCellOf(point.lat, point.lon),
                                routes = listOf(TransitOverpassRoute(1L, "train", ref = "S1", wayIds = listOf(10L))),
                                ways = mapOf(10L to listOf(point, GeoPoint(point.lat + 0.001, point.lon + 0.001))),
                                stops = listOf(TransitOverpassStop(OsmId(OsmType.Node, 2L), "Station", point, "train", rank = 1)),
                            ),
                        ),
                    zoomedOut = false,
                ),
            foraging =
                ForagingLayerState(
                    cells =
                        listOf(
                            ForagingForecast(
                                ForagingCell((point.lat * 10.0).roundToInt(), (point.lon * 10.0).roundToInt()),
                                50,
                                ForagingRating.Fair,
                                10.0,
                                5.0,
                                12.0,
                                6.0,
                                emptyList(),
                                0L,
                            ),
                        ),
                    zoomedOut = false,
                ),
            foragingFinds =
                ForagingFindsState(
                    cells =
                        listOf(
                            ForagingFindArea(
                                ForagingFindCell((point.lat * 100.0).roundToInt(), (point.lon * 100.0).roundToInt()),
                                1,
                            ),
                        ),
                    zoomedOut = false,
                ),
        )
    }

    private fun emptySignalsFor(
        detail: MapDetail,
        view: GeoBox = lucerneView,
    ): MapDetailStatusSignals {
        val choice = MapLayerChoice(MapType.Default, setOf(detail), usable = true)
        return MapDetailStatusSignals(
            choice = choice,
            zoom = 17.0,
            view = view,
            pubkyPlaces = MapPlacesState(places = emptyList(), area = view, hidden = false),
            ownLoaded = true,
            savedPins = emptyList(),
            streetPhotos = StreetPhotoLayerState.Shown(StreetPhotoTiles("https://p.test/{z}/{x}/{y}.mvt", 15, "https://p.test")),
            streetPhotosDrawn = false,
            bitcoin = BitcoinLayerState.Shown(emptyList(), hasInView = false, nearestOutOfView = GeoPoint(47.37, 8.54)),
            poiBaseReady = true,
            outdoorDrawn = false,
            wheelchair = CellLayerState(places = emptyList(), zoomedOut = false),
            vegan = CellLayerState(places = emptyList(), zoomedOut = false),
            motorhomes = CellLayerState(places = emptyList(), zoomedOut = false),
            trailConditions = CellLayerState(places = emptyList(), zoomedOut = false),
            transitOverpass = CellLayerState(places = emptyList(), zoomedOut = false),
            emissionZonesLoaded = true,
            emissionZones = emptyList(),
            foraging = ForagingLayerState(cells = emptyList(), zoomedOut = false),
        )
    }

    private fun syntheticZonesAt(point: GeoPoint): List<EmissionZone> {
        val w = point.lon - 0.005
        val s = point.lat - 0.005
        val e = point.lon + 0.005
        val n = point.lat + 0.005
        return EmissionZoneStore.parse(
            "Z\ttest:1\tCH\tTest Zone\tlez\t\t5\t\t\t\t\t\t24/7\t\t\tOpenStreetMap\t2026-12-30\t\t\t\n" +
                "P\t$w,$s,$e,$n\t$w,$s;$e,$s;$e,$n;$w,$n;$w,$s\n",
        )
    }

    private fun unreachableSignalsFor(
        detail: MapDetail,
        view: GeoBox = lucerneView,
    ): MapDetailStatusSignals {
        val choice = MapLayerChoice(MapType.Default, setOf(detail), usable = true)
        return MapDetailStatusSignals(
            choice = choice,
            zoom = 17.0,
            view = view,
            tileStates = detail.service?.let { mapOf(it to TileLayerState.Unreachable) }.orEmpty(),
            pubkyPlaces = MapPlacesState(places = emptyList(), area = view, hidden = false, unreachable = true),
            streetPhotos = StreetPhotoLayerState.Unreachable,
            bitcoin = BitcoinLayerState.Unreachable,
            wheelchair = CellLayerState(places = emptyList(), zoomedOut = false, unreachable = true),
            vegan = CellLayerState(places = emptyList(), zoomedOut = false, unreachable = true),
            motorhomes = CellLayerState(places = emptyList(), zoomedOut = false, unreachable = true),
            trailConditions = CellLayerState(places = emptyList(), zoomedOut = false, unreachable = true),
            transitOverpass = CellLayerState(places = emptyList(), zoomedOut = false, unreachable = true),
            foraging = ForagingLayerState(cells = emptyList(), zoomedOut = false, unreachable = true),
            foragingUnreachable = true,
        )
    }
}
