package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapDetailStatus
import to.pubky.maps.map.MapDetailStatusSignals
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapNotice
import to.pubky.maps.map.MapPlacesLayer
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.TransitOverpassViewMemo
import to.pubky.maps.map.collectRestingViews
import to.pubky.maps.map.rememberLayerStatusPresentation
import to.pubky.maps.map.rememberSavedPins
import to.pubky.maps.place.CellLayerState
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingFindLayer
import to.pubky.maps.place.ForagingFindSource
import to.pubky.maps.place.ForagingLayer
import to.pubky.maps.place.ForagingWeather
import to.pubky.maps.place.ForagingWeatherSource
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.GridCell
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.ResourceView
import to.pubky.maps.place.TransitOverpassCell
import to.pubky.maps.place.TransitOverpassRoute
import to.pubky.maps.place.TransitOverpassStop
import to.pubky.maps.place.Vegan
import to.pubky.maps.place.VeganLayer
import to.pubky.maps.place.VeganPlace
import to.pubky.maps.place.VeganSource
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.SavedEntry

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class MapLayerStatusPresentationTest {
    @get:Rule
    val compose = createComposeRule()

    private val lucerneView = GeoBox(west = 8.30, south = 47.04, east = 8.32, north = 47.06)

    @Test
    fun movingCamera50FramesInsideOneStateDoesNotRecomposeScreenAndCrossingLimitRecomposesOnce() {
        var zoom by mutableDoubleStateOf(14.2)
        var moving by mutableStateOf(false)
        var liveView by mutableStateOf(lucerneView)
        var restingView by mutableStateOf(lucerneView)
        val activeDetail = mutableStateOf<MapDetail?>(null)
        val veganInLucerne = VeganPlace(OsmId(OsmType.Node, 1), 47.05, 8.31, "Vegan Place", Vegan.Yes)
        var veganState by mutableStateOf<CellLayerState<VeganPlace>>(CellLayerState(places = listOf(veganInLucerne), zoomedOut = false))

        var screenRecompositions = 0
        var latestLayers: MapLayersUi? = null
        var latestNotice: MapNotice.LayerStatus? = null
        var latestTap: ((MapNotice.LayerStatus) -> Unit)? = null
        var latestDismiss: ((MapNotice.LayerStatus) -> Unit)? = null
        var initialTap: ((MapNotice.LayerStatus) -> Unit)? = null
        var initialDismiss: ((MapNotice.LayerStatus) -> Unit)? = null
        var initialDetailChange: ((MapDetail, Boolean) -> Unit)? = null

        @Composable
        fun TestScreen() {
            SideEffect { screenRecompositions++ }
            val baseLayers = MapLayersUi(choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Vegan), usable = true))
            val presentation =
                rememberLayerStatusPresentation(
                    activeDetailState = activeDetail,
                    baseLayersUi = baseLayers,
                    cameraZoom = { zoom },
                    restingView = {
                        // Reading moving/liveView only if someone broke the contract would also be caught here.
                        restingView
                    },
                    signalsOf = { z, view ->
                        MapDetailStatusSignals(
                            choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Vegan), usable = true),
                            zoom = z,
                            view = view,
                            vegan = veganState,
                        )
                    },
                    onZoomTo = {},
                    onPanToNearest = { _, _ -> },
                    onRetryDetail = {},
                )
            latestLayers = presentation.layersUi
            latestNotice = presentation.notice
            latestTap = presentation.onTapNotice
            latestDismiss = presentation.onDismissNotice
            if (initialTap == null) {
                initialTap = presentation.onTapNotice
                initialDismiss = presentation.onDismissNotice
                initialDetailChange = presentation.layersUi?.onDetailChange
            }
            PlaceholderMap(
                search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                layers = presentation.layersUi,
                layerNotice = presentation.notice,
                onTapLayerNotice = presentation.onTapNotice,
                onDismissLayerNotice = presentation.onDismissNotice,
            )
        }

        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                TestScreen()
            }
        }
        compose.waitForIdle()
        assertEquals(1, screenRecompositions)

        // Move camera across 50 frames while staying above minZoom (14.0): 0 extra recompositions.
        moving = true
        for (frame in 1..50) {
            zoom = 14.2 + frame * 0.015
            liveView =
                GeoBox(
                    west = lucerneView.west + frame * 0.0001,
                    south = lucerneView.south + frame * 0.0001,
                    east = lucerneView.east + frame * 0.0001,
                    north = lucerneView.north + frame * 0.0001,
                )
            compose.waitForIdle()
        }
        moving = false
        restingView = lucerneView
        compose.waitForIdle()

        assertEquals(1, screenRecompositions)
        assertSame(initialTap, latestTap)
        assertSame(initialDismiss, latestDismiss)
        assertSame(initialDetailChange, latestLayers?.onDetailChange)
        assertNull(latestNotice)

        // Crossing minZoom (14.0) during a zoom recomposes once; further frames below 14.0 do not recompose.
        zoom = 13.8
        compose.waitForIdle()
        assertEquals(2, screenRecompositions)
        assertEquals(MapDetailStatus.TooFarOut(14.0), latestLayers?.statuses?.get(MapDetail.Vegan))
        for (frame in 1..10) {
            zoom = 13.8 - frame * 0.05
            compose.waitForIdle()
        }
        assertEquals(2, screenRecompositions)
    }

    @Test
    fun closingCoordinatesPinDoesNotAskIdleEffectsUntilMapMovesOrLayerToggles() {
        val singleCellLucerne = GeoBox(west = 8.301, south = 47.048, east = 8.305, north = 47.052)
        var moving by mutableStateOf(false)
        var currentView by mutableStateOf(singleCellLucerne)
        val layerHeld = mutableStateOf(false)
        var pubkyOn by mutableStateOf(true)
        var veganOn by mutableStateOf(true)
        var foragingOn by mutableStateOf(true)
        var findsOn by mutableStateOf(true)

        var pubkyAsks = 0
        var veganAsks = 0
        var foragingAsks = 0
        var findsAsks = 0
        lateinit var appScope: CoroutineScope

        compose.setContent {
            appScope = rememberCoroutineScope()
            val placesLayer =
                androidx.compose.runtime.remember {
                    MapPlacesLayer(
                        data =
                            object : PlaceData {
                                override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = error("not used")

                                override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = error("not used")

                                override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = error("not used")

                                override suspend fun placesIn(
                                    bbox: GeoBox,
                                    cursor: String?,
                                ): SourceAnswer<MapPlacesPage> {
                                    pubkyAsks++
                                    return SourceAnswer.Answered(MapPlacesPage(emptyList(), null), "p")
                                }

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
                        scope = appScope,
                    )
                }
            val veganLayer =
                androidx.compose.runtime.remember {
                    VeganLayer(
                        source =
                            VeganSource { _, _ ->
                                veganAsks++
                                SourceAnswer.Answered(emptyList(), "https://ovp.example")
                            },
                        scope = appScope,
                    )
                }
            val foragingLayer =
                androidx.compose.runtime.remember {
                    ForagingLayer(
                        source =
                            ForagingWeatherSource { _, _ ->
                                foragingAsks++
                                SourceAnswer.Answered(emptyMap<ForagingCell, ForagingWeather>(), "https://om.example")
                            },
                        scope = appScope,
                    )
                }
            val findsLayer =
                androidx.compose.runtime.remember {
                    ForagingFindLayer(
                        source =
                            ForagingFindSource { _, _ ->
                                findsAsks++
                                SourceAnswer.Answered(MapPlacesPage(emptyList(), null), "p")
                            },
                        scope = appScope,
                    )
                }

            if (pubkyOn) {
                LaunchedEffect(placesLayer) {
                    collectRestingViews(
                        isCameraMoving = { moving },
                        currentView = { currentView },
                        layerHeld = { layerHeld.value },
                    ) { view ->
                        placesLayer.onCameraIdle(view, zoom = 16.5)
                    }
                }
            }
            if (veganOn) {
                LaunchedEffect(veganLayer) {
                    collectRestingViews(
                        isCameraMoving = { moving },
                        currentView = { currentView },
                        layerHeld = { layerHeld.value },
                    ) { view ->
                        veganLayer.onCameraIdle(view, zoom = 16.5, servers = listOf("https://ovp.example"), online = true)
                    }
                }
            }
            if (foragingOn) {
                LaunchedEffect(foragingLayer) {
                    collectRestingViews(
                        isCameraMoving = { moving },
                        currentView = { currentView },
                        layerHeld = { layerHeld.value },
                    ) { view ->
                        foragingLayer.onCameraIdle(view, zoom = 16.5, servers = listOf("https://om.example"), online = true)
                    }
                }
            }
            if (findsOn) {
                LaunchedEffect(findsLayer) {
                    collectRestingViews(
                        isCameraMoving = { moving },
                        currentView = { currentView },
                        layerHeld = { layerHeld.value },
                    ) { view ->
                        findsLayer.onCameraIdle(view, zoom = 16.5, online = true, servers = listOf("https://p.example"))
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(1, pubkyAsks)
        assertEquals(1, veganAsks)
        assertEquals(1, foragingAsks)
        assertEquals(1, findsAsks)

        // Open a dropped-pin / coordinates page, pan to the pin, wait past CAMERA_REST_MS -> held, nothing asked.
        val pinView = GeoBox(west = 10.001, south = 48.001, east = 10.005, north = 48.005)
        layerHeld.value = true
        moving = true
        currentView = pinView
        compose.waitForIdle()
        moving = false
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        assertEquals(1, pubkyAsks)
        assertEquals(1, veganAsks)
        assertEquals(1, foragingAsks)
        assertEquals(1, findsAsks)

        // Close the pin page without moving the map -> must still ask nothing.
        layerHeld.value = false
        compose.mainClock.advanceTimeBy(1000L)
        compose.waitForIdle()
        assertEquals(1, pubkyAsks)
        assertEquals(1, veganAsks)
        assertEquals(1, foragingAsks)
        assertEquals(1, findsAsks)

        // Moving the map after closing the pin asks all four.
        val movedView = GeoBox(west = 11.001, south = 49.001, east = 11.005, north = 49.005)
        moving = true
        currentView = movedView
        compose.waitForIdle()
        moving = false
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500L)
        compose.waitForIdle()
        assertEquals(2, pubkyAsks)
        assertEquals(2, veganAsks)
        assertEquals(2, foragingAsks)
        assertEquals(2, findsAsks)

        // Hold & close at a new pin, then toggle Vegan off & on -> only Vegan asks.
        val pinView2 = GeoBox(west = 12.001, south = 50.001, east = 12.005, north = 50.005)
        layerHeld.value = true
        moving = true
        currentView = pinView2
        compose.waitForIdle()
        moving = false
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500L)
        compose.waitForIdle()
        layerHeld.value = false
        compose.mainClock.advanceTimeBy(500L)
        compose.waitForIdle()
        assertEquals(2, pubkyAsks)
        assertEquals(2, veganAsks)
        assertEquals(2, foragingAsks)
        assertEquals(2, findsAsks)

        veganOn = false
        compose.waitForIdle()
        veganOn = true
        compose.waitForIdle()
        assertEquals(2, pubkyAsks)
        assertEquals(3, veganAsks)
        assertEquals(2, foragingAsks)
        assertEquals(2, findsAsks)
    }

    @Test
    fun noticeClearsOnceLayerDrawsOrIsDismissedAndLoadingWaitsHalfSecond() {
        var zoom by mutableDoubleStateOf(13.5)
        var details by mutableStateOf(setOf(MapDetail.Vegan))
        val activeDetail = mutableStateOf<MapDetail?>(null)
        var veganState by mutableStateOf<CellLayerState<VeganPlace>>(CellLayerState(zoomedOut = true))
        var wheelchairState by mutableStateOf<CellLayerState<to.pubky.maps.place.WheelchairPlace>>(CellLayerState(zoomedOut = false))

        var latestLayers: MapLayersUi? = null
        var latestNotice: MapNotice.LayerStatus? = null
        var dismissNotice: ((MapNotice.LayerStatus) -> Unit)? = null

        compose.setContent {
            val baseLayers = MapLayersUi(choice = MapLayerChoice(MapType.Default, details, usable = true))
            val presentation =
                rememberLayerStatusPresentation(
                    activeDetailState = activeDetail,
                    baseLayersUi = baseLayers,
                    cameraZoom = { zoom },
                    restingView = { lucerneView },
                    signalsOf = { z, view ->
                        MapDetailStatusSignals(
                            choice = MapLayerChoice(MapType.Default, details, usable = true),
                            zoom = z,
                            view = view,
                            vegan = veganState,
                            wheelchair = wheelchairState,
                        )
                    },
                    onZoomTo = {},
                    onPanToNearest = { _, _ -> },
                    onRetryDetail = {},
                )
            latestLayers = presentation.layersUi
            latestNotice = presentation.notice
            dismissNotice = presentation.onDismissNotice
        }
        compose.waitForIdle()

        // Toggle Vegan on before async settings write completes: notice must survive until settings emit and draw.
        details = emptySet()
        compose.waitForIdle()
        latestLayers!!.onDetailChange(MapDetail.Vegan, true)
        compose.waitForIdle()
        assertEquals(MapDetail.Vegan, activeDetail.value)
        details = setOf(MapDetail.Vegan)
        compose.waitForIdle()
        assertEquals(MapNotice.LayerStatus(MapDetail.Vegan, MapDetailStatus.TooFarOut(14.0)), latestNotice)

        // Zoom past 14.0 while loading: Loading must stay hidden for < 500 ms and appear after 500 ms.
        zoom = 14.5
        veganState = CellLayerState(zoomedOut = false, loading = true)
        compose.waitForIdle()
        assertNull(latestLayers!!.statuses[MapDetail.Vegan])
        assertNull(latestNotice)

        compose.mainClock.advanceTimeBy(400L)
        compose.waitForIdle()
        assertNull(latestLayers!!.statuses[MapDetail.Vegan])
        assertNull(latestNotice)

        compose.mainClock.advanceTimeBy(150L)
        compose.waitForIdle()
        assertEquals(MapDetailStatus.Loading, latestLayers!!.statuses[MapDetail.Vegan])
        assertEquals(MapNotice.LayerStatus(MapDetail.Vegan, MapDetailStatus.Loading), latestNotice)

        // Once Vegan draws, activeDetail clears -> zooming back out shows tile label only, no nagging notice.
        veganState =
            CellLayerState(
                places = listOf(VeganPlace(OsmId(OsmType.Node, 1), 47.05, 8.31, "Pura", Vegan.Yes)),
                zoomedOut = false,
                loading = false,
            )
        compose.waitForIdle()
        assertEquals(MapDetailStatus.Drawn, latestLayers!!.statuses[MapDetail.Vegan])
        assertNull(latestNotice)
        assertNull(activeDetail.value)

        zoom = 13.5
        compose.waitForIdle()
        assertEquals(MapDetailStatus.TooFarOut(14.0), latestLayers!!.statuses[MapDetail.Vegan])
        assertNull(latestNotice)

        // Dismissing an Empty notice clears it permanently for that toggle even across pans/zooms.
        details = setOf(MapDetail.Vegan, MapDetail.Wheelchair)
        zoom = 14.5
        latestLayers!!.onDetailChange(MapDetail.Wheelchair, true)
        compose.waitForIdle()
        val emptyNotice = MapNotice.LayerStatus(MapDetail.Wheelchair, MapDetailStatus.Empty())
        assertEquals(emptyNotice, latestNotice)
        dismissNotice!!(emptyNotice)
        compose.waitForIdle()
        assertNull(latestNotice)
        zoom = 13.5
        compose.waitForIdle()
        assertNull(latestNotice)
    }

    @Test
    fun savedPinsAreMappedOnlyWhenSavedListChangesAcrossCameraFrames() {
        var zoom by mutableDoubleStateOf(14.0)
        var own by mutableStateOf(
            OwnData(
                known = true,
                saved =
                    listOf(
                        SavedEntry(
                            place = "https://osm.org/node/1",
                            kept = Kept.Phone,
                            name = "Café",
                            point = GeoPoint(47.05, 8.31),
                        ),
                    ),
            ),
        )
        var mapCalls = 0
        val activeDetail = mutableStateOf<MapDetail?>(null)

        compose.setContent {
            val pins by androidx.compose.runtime.rememberUpdatedState(
                rememberSavedPins(own) { entries ->
                    mapCalls++
                    entries.filter { it.point != null }
                },
            )
            val presentation =
                rememberLayerStatusPresentation(
                    activeDetailState = activeDetail,
                    baseLayersUi = MapLayersUi(choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Bookmarks), usable = true)),
                    cameraZoom = { zoom },
                    restingView = { lucerneView },
                    signalsOf = { z, view ->
                        MapDetailStatusSignals(
                            choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Bookmarks), usable = true),
                            zoom = z,
                            view = view,
                            ownLoaded = true,
                            savedPins = pins,
                        )
                    },
                    onZoomTo = {},
                    onPanToNearest = { _, _ -> },
                    onRetryDetail = {},
                )
            PlaceholderMap(
                search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                layers = presentation.layersUi,
                layerNotice = presentation.notice,
                onTapLayerNotice = presentation.onTapNotice,
                onDismissLayerNotice = presentation.onDismissNotice,
            )
        }
        compose.waitForIdle()
        assertEquals(1, mapCalls)

        // Changing camera zoom across 30 frames re-evaluates detailStatusesOf without remapping savedPins.
        repeat(30) { frame ->
            zoom = 14.0 + frame * 0.1
            compose.waitForIdle()
        }
        assertEquals(1, mapCalls)

        // Changing the saved list maps once more.
        own =
            own.copy(
                saved =
                    own.saved +
                        SavedEntry(
                            place = "https://osm.org/node/2",
                            kept = Kept.Phone,
                            name = "Bakery",
                            point = GeoPoint(47.051, 8.311),
                        ),
            )
        compose.waitForIdle()
        assertEquals(2, mapCalls)
    }

    @Test
    fun transitOverpassEmptyViewMemoDoesNotRescanCellsAcrossZoomFrames() {
        var zoom by mutableDoubleStateOf(14.0)
        val outsideCell =
            TransitOverpassCell(
                cell = GridCell(100, 100),
                routes = listOf(TransitOverpassRoute(1L, "bus", ref = "1", wayIds = listOf(10L))),
                ways = mapOf(10L to listOf(GeoPoint(47.20, 8.60), GeoPoint(47.21, 8.61))),
                stops = listOf(TransitOverpassStop(OsmId(OsmType.Node, 2L), "Far Stop", GeoPoint(47.20, 8.60), "bus", rank = 3)),
            )
        val activeDetail = mutableStateOf<MapDetail?>(null)
        val cellsState = CellLayerState(places = listOf(outsideCell), zoomedOut = false)
        val memo = TransitOverpassViewMemo()
        var latestNotice: MapNotice.LayerStatus? = null

        compose.setContent {
            val presentation =
                rememberLayerStatusPresentation(
                    activeDetailState = activeDetail,
                    baseLayersUi = MapLayersUi(choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Transit), usable = true)),
                    cameraZoom = { zoom },
                    restingView = { lucerneView },
                    signalsOf = { z, view ->
                        val check = memo.get(cellsState.places, view)
                        MapDetailStatusSignals(
                            choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Transit), usable = true),
                            zoom = z,
                            view = view,
                            transitOverpass = cellsState,
                            transitOverpassViewCheck = check,
                        )
                    },
                    onZoomTo = {},
                    onPanToNearest = { _, _ -> },
                    onRetryDetail = {},
                )
            latestNotice = presentation.notice
        }
        compose.waitForIdle()
        val first = memo.get(cellsState.places, lucerneView)
        repeat(50) { frame ->
            zoom = 14.0 + frame * 0.05
            compose.waitForIdle()
        }
        val after = memo.get(cellsState.places, lucerneView)
        org.junit.Assert.assertFalse(after.drawsInView)
        org.junit.Assert.assertNotNull(after.nearestOutside)
        assertSame(first, after)
        assertNull(latestNotice)
    }
}
