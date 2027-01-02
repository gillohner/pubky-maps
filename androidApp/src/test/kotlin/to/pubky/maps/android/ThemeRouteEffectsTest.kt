package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.config.MapTheme
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.CloseThemeWhenMapTaken
import to.pubky.maps.map.NATURE_FIRST_ANSWER_MS
import to.pubky.maps.map.NatureThemeRegionLookupEffect
import to.pubky.maps.map.NatureThemeUiState
import to.pubky.maps.map.ThemeBack
import to.pubky.maps.map.layerMayAsk
import to.pubky.maps.map.natureForecastLoading
import to.pubky.maps.map.natureRegionCell
import to.pubky.maps.map.natureThemeSlot
import to.pubky.maps.map.openMapTheme
import to.pubky.maps.map.rememberMapRouteUiState
import to.pubky.maps.map.rememberNatureForecastWaited
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingLayer
import to.pubky.maps.place.ForagingLayerState
import to.pubky.maps.place.ForagingRegion
import to.pubky.maps.place.ForagingRegionSource
import to.pubky.maps.place.ForagingWeatherSource
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.Routing
import to.pubky.maps.search.InMemoryRecentSearchStore
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop

/**
 * The open theme's effects on the live map ([CloseThemeWhenMapTaken], [ThemeBack],
 * [rememberNatureForecastWaited], [NatureThemeRegionLookupEffect], [openMapTheme]): what closes it,
 * that opening it from Search or Layers closes directions/tracks/collections without closing the
 * theme, held points ask nothing on first composition, and Back one step at a time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeRouteEffectsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var themeOpen by mutableStateOf(false)
    private var track by mutableStateOf(false)
    private var collection by mutableStateOf(false)
    private var directions by mutableStateOf(false)
    private var guiding by mutableStateOf(false)
    private var areaPicker by mutableStateOf(false)
    private var search by mutableStateOf(false)
    private var closes = 0

    private fun show() {
        compose.setContent {
            CloseThemeWhenMapTaken(
                themeOpen = { themeOpen },
                trackOpen = track,
                collectionOpen = collection,
                directionsOpen = directions,
                guiding = guiding,
                areaPickerOpen = areaPicker,
                searchOpen = search,
                onClose = {
                    closes++
                    themeOpen = false
                },
            )
        }
        compose.waitForIdle()
    }

    @Test
    fun directionsGuidanceAreaPickerSearchTrackAndCollectionCloseTheOpenTheme() {
        show()
        val takers =
            listOf<(Boolean) -> Unit>(
                { directions = it },
                { guiding = it },
                { areaPicker = it },
                { search = it },
                { track = it },
                { collection = it },
            )
        for (take in takers) {
            themeOpen = true
            compose.waitForIdle()
            take(true)
            compose.waitForIdle()
            assertFalse(themeOpen)
            take(false)
            compose.waitForIdle()
        }
        assertEquals(takers.size, closes)
    }

    @Test
    fun openingTheThemeFromSearchKeepsItOpenWhileSearchCloses() {
        search = true
        show()
        // Search's Nature tile opens the theme; the search state reads closed a frame later.
        themeOpen = true
        compose.waitForIdle()
        search = false
        compose.waitForIdle()
        assertTrue(themeOpen)
        assertEquals(0, closes)
    }

    @Test
    fun backFromATappedItemReturnsToTheAreaForecastThenClosesTheTheme() {
        var tapped by mutableStateOf(true)
        var cleared = 0
        var closed = 0
        compose.setContent {
            ThemeBack(enabled = true, tapped = tapped, onClearTapped = {
                cleared++
                tapped = false
            }, onClose = { closed++ })
        }
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, cleared)
        assertEquals(0, closed)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, cleared)
        assertEquals(1, closed)
    }

    @Test
    fun zoomedOutLongerThanWaitThenZoomingInShowsLoadingNeverNoForecastHere() {
        var zoomedOut by mutableStateOf(true)
        var usable by mutableStateOf(true)
        var held by mutableStateOf(false)
        val centerCell = ForagingCell(473, 85)
        val layerState = ForagingLayerState(zoomedOut = true, loading = false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PubkyMapsTheme {
                val forecastVisible = usable && !zoomedOut
                val waited = rememberNatureForecastWaited(centerCell, forecastVisible, held, layerLooking = false)
                val loading = natureForecastLoading(forecastVisible, held, layerState, waited)
                natureThemeSlot(
                    state =
                        NatureThemeUiState(
                            usable = usable,
                            offlineMode = !usable,
                            zoomedOut = zoomedOut,
                            unreachable = false,
                            loading = loading,
                            centerLat = 47.35,
                            forecast = null,
                            onZoomIn = {},
                            onRetry = {},
                            onShareFind = {},
                            onOpenForestPlace = {},
                        ),
                    stop = SheetStop.Half,
                    onStopChange = {},
                ).panel(Modifier)
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        // Stay zoomed out on the same cell longer than the 5 s first-answer wait.
        compose.mainClock.advanceTimeBy(NATURE_FIRST_ANSWER_MS + 1_000L)
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Zoom in to see the weather forecast on the map.").assertIsDisplayed()

        // Zooming in starts the wait fresh while the layer has not answered yet: never "No forecast here".
        zoomedOut = false
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Checking weather forecast…").assertIsDisplayed()
        compose.onNodeWithText("No forecast here").assertDoesNotExist()

        // Same when offline longer than the wait, then going online.
        usable = false
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.mainClock.advanceTimeBy(NATURE_FIRST_ANSWER_MS + 1_000L)
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        usable = true
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Checking weather forecast…").assertIsDisplayed()
        compose.onNodeWithText("No forecast here").assertDoesNotExist()

        // Same when held longer than the wait, then released on the same cell.
        held = true
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.mainClock.advanceTimeBy(NATURE_FIRST_ANSWER_MS + 1_000L)
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        held = false
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Checking weather forecast…").assertIsDisplayed()
        compose.onNodeWithText("No forecast here").assertDoesNotExist()

        // Once the wait finishes online and not held with no forecast, "No forecast here" shows.
        compose.mainClock.advanceTimeBy(NATURE_FIRST_ANSWER_MS + 100L)
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.onNodeWithText("No forecast here").assertIsDisplayed()
    }

    @Test
    fun firstCompositionWithHeldPointAsksPhotonNothing() {
        var regionAsks = 0
        val center = ForagingCell(473, 85)
        var movedSinceShown by mutableStateOf(false)
        var lateCell by mutableStateOf<ForagingCell?>(null)
        lateinit var layer: ForagingLayer
        compose.setContent {
            val scope = rememberCoroutineScope()
            layer =
                remember {
                    ForagingLayer(
                        source = ForagingWeatherSource { _, _ -> SourceAnswer.Answered(emptyMap(), "https://om.example") },
                        scope = scope,
                        regionSource =
                            ForagingRegionSource { _, _ ->
                                regionAsks++
                                SourceAnswer.Answered(ForagingRegion("CH", "Switzerland", "Zürich"), "https://photon.example")
                            },
                    )
                }
            val layerHeld = remember { mutableStateOf(false) }
            // Mirrors MapRouteSessionAndOverlays: synchronous held computed before SideEffect updates layerHeld.
            val held = !layerMayAsk(PlaceSource.Coordinates, movedSinceShown)
            SideEffect { layerHeld.value = held }
            val regionCell =
                lateCell
                    ?: natureRegionCell(
                        open = true,
                        usable = true,
                        zoomedOut = false,
                        held = held,
                        centerCell = center,
                    )
            NatureThemeRegionLookupEffect(
                foragingLayer = layer,
                activeRegionCell = regionCell,
                photonServers = listOf("https://photon.example"),
                online = true,
                layerHeld = layerHeld,
            )
        }
        compose.waitForIdle()
        assertEquals(0, regionAsks)

        // Even if activeCell were non-null while layerHeld is true, the effect still asks nothing.
        lateCell = center
        compose.waitForIdle()
        assertEquals(0, regionAsks)

        // Moving the map releases the held point and asks Photon once.
        lateCell = null
        movedSinceShown = true
        compose.waitForIdle()
        assertEquals(1, regionAsks)
    }

    @Test
    fun openingThemeWithSearchAndAnotherTakerDoesNotCloseOnSearchClose() {
        search = true
        directions = true
        show()
        // Opening Nature from Layers while Search + Directions are open flips search -> false for a frame.
        themeOpen = true
        search = false
        compose.waitForIdle()
        directions = false
        compose.waitForIdle()
        assertTrue(themeOpen)
        assertEquals(0, closes)
    }

    @Test
    fun alreadyTakenMapOnFirstCompositionClosesTheme() {
        themeOpen = true
        track = true
        show()
        assertFalse(themeOpen)
        assertEquals(1, closes)
    }

    @Test
    fun openMapThemeClosesDirectionsTrackAndCollectionFromLayersAndSearchAndStaysOpen() {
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
        var trackOpen by mutableStateOf(false)
        var collectionOpen by mutableStateOf(false)
        lateinit var ui: to.pubky.maps.map.MapRouteUiState
        lateinit var searchController: SearchController
        lateinit var directionsController: DirectionsController
        compose.setContent {
            val scope = rememberCoroutineScope()
            ui = rememberMapRouteUiState()
            searchController = remember { SearchController(emptySearch, InMemoryRecentSearchStore(), scope) }
            directionsController =
                remember {
                    DirectionsController(
                        Routing {
                            _,
                            _,
                            ->
                            RouteAnswer.Found(Route(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.55)), 120.0, 800.0), "v")
                        },
                        scope,
                    )
                }
            val searchState = searchController.state.collectAsStateWithLifecycle().value
            val directionsState = directionsController.directions.collectAsStateWithLifecycle().value
            CloseThemeWhenMapTaken(
                themeOpen = { ui.activeThemeState.value != null },
                trackOpen = trackOpen,
                collectionOpen = collectionOpen,
                directionsOpen = directionsState != null,
                guiding = directionsState?.guiding == true,
                areaPickerOpen = false,
                searchOpen = searchState.mode != SearchMode.Idle,
                onClose = { ui.activeThemeState.value = null },
            )
        }
        compose.waitForIdle()

        val triggerOpen = {
            openMapTheme(
                theme = MapTheme.Nature,
                ui = ui,
                departures = null,
                search = searchController,
                directions = directionsController,
                onCloseTrack = { trackOpen = false },
                onCloseCollection = { collectionOpen = false },
                onClosePlaceLink = {},
                clearForagingSelection = {},
            )
        }

        for (fromSearch in listOf(false, true)) {
            // 1. Directions open
            ui.activeThemeState.value = null
            if (fromSearch) searchController.startEditing() else searchController.close()
            directionsController.start("geo:47.38,8.55", GeoPoint(47.38, 8.55), GeoPoint(47.37, 8.54))
            compose.waitForIdle()
            triggerOpen()
            compose.waitForIdle()
            assertEquals("directions (fromSearch=$fromSearch)", MapTheme.Nature, ui.activeThemeState.value)
            assertNull(directionsController.directions.value)
            assertEquals(SearchMode.Idle, searchController.state.value.mode)

            // 2. Track open
            ui.activeThemeState.value = null
            if (fromSearch) searchController.startEditing() else searchController.close()
            trackOpen = true
            compose.waitForIdle()
            triggerOpen()
            compose.waitForIdle()
            assertEquals("track (fromSearch=$fromSearch)", MapTheme.Nature, ui.activeThemeState.value)
            assertFalse(trackOpen)
            assertEquals(SearchMode.Idle, searchController.state.value.mode)

            // 3. Collection open
            ui.activeThemeState.value = null
            if (fromSearch) searchController.startEditing() else searchController.close()
            collectionOpen = true
            compose.waitForIdle()
            triggerOpen()
            compose.waitForIdle()
            assertEquals("collection (fromSearch=$fromSearch)", MapTheme.Nature, ui.activeThemeState.value)
            assertFalse(collectionOpen)
            assertEquals(SearchMode.Idle, searchController.state.value.mode)
        }
    }
}
