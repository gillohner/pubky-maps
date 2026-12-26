package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.NO_SHARPER_IMAGERY_TEXT
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.AreaPickerUi
import to.pubky.maps.map.ForagingGridPickerUi
import to.pubky.maps.map.MapChromeState
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapRegionsUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.SEARCH_RESULTS
import to.pubky.maps.map.StartSearch
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingFindCell
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForagingRating
import to.pubky.maps.place.ForagingSpecies
import to.pubky.maps.place.ForestType
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.SpeciesForecast
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.status.ServicePart
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SHEET_HANDLE
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.PlaceComposerDraft
import to.pubky.maps.write.PlaceComposerSheet

/**
 * Only one [androidx.compose.material3.SnackbarHost] at a time renders [MapScreen]'s snackbars,
 * and it always sits in sight and in TalkBack's reach on the active surface or topmost modal panel.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class MapSnackbarHostTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val snackbars = SnackbarHostState()
    private val snackbarText = "Couldn't share the place"
    private var connected by mutableStateOf(true)
    private var missing by mutableStateOf(emptySet<ServicePart>())
    private var searchState by mutableStateOf(SearchState())
    private var startSearch by mutableStateOf<StartSearch?>(null)
    private var placePage by mutableStateOf<PlacePageSlot?>(null)
    private var track by mutableStateOf<PlacePageSlot?>(null)
    private var guidance by mutableStateOf<GuidanceUi?>(null)
    private var foragingCell by mutableStateOf<ForagingForecast?>(null)
    private var foragingForest by mutableStateOf<ForagingForest?>(null)
    private var areaPicker by mutableStateOf<AreaPickerUi?>(null)
    private var foragingPicker by mutableStateOf<ForagingGridPickerUi?>(null)
    private var imageryNote by mutableStateOf<String?>(null)

    private fun show() {
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    missing = missing,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    snackbarHostState = snackbars,
                    search = MapSearch(searchState, recents = emptyList(), userLocation = null, actions = SearchActions()),
                    startSearch = startSearch,
                    layers = MapLayersUi(MapLayerChoice.atStart(usable = connected)),
                    regions = MapRegionsUi(offlineMode = false, notice = null),
                    controls = MapControlsUi(connected = connected),
                    chrome = MapChromeState(),
                    placePage = placePage,
                    track = track,
                    guidance = guidance,
                    foragingCell = foragingCell,
                    foragingForest = foragingForest,
                    areaPicker = areaPicker,
                    foragingPicker = foragingPicker,
                    imageryNote = imageryNote,
                    onCloseForagingCell = {
                        foragingCell = null
                        foragingForest = null
                    },
                ) { Box(Modifier.fillMaxSize().background(Color.Gray)) }
            }
        }
        compose.waitForIdle()
    }

    private fun showSnackbar(text: String = snackbarText) {
        compose.runOnIdle { CoroutineScope(Dispatchers.Main).launch { snackbars.showSnackbar(text) } }
        compose.waitForIdle()
    }

    private fun assertSnackbarCountOnce(text: String = snackbarText) {
        compose.onAllNodesWithText(text).assertCountEquals(1)
        compose
            .onAllNodes(
                SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(text))),
                useUnmergedTree = true,
            ).assertCountEquals(1)
    }

    private fun assertSnackbarOnceDisplayed(text: String = snackbarText) {
        assertSnackbarCountOnce(text)
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun assertSnackbarOnceAbovePane(paneTitle: String) {
        assertSnackbarCountOnce()
        val snackbar = compose.onNodeWithText(snackbarText).assertIsDisplayed().getUnclippedBoundsInRoot()
        val panel = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, paneTitle)).getUnclippedBoundsInRoot()
        assertTrue("snackbar $snackbar should sit above pane '$paneTitle' $panel", snackbar.bottom <= panel.top)
    }

    private fun assertSnackbarOnceInsidePane(paneTitle: String) {
        assertSnackbarCountOnce()
        val snackbar = compose.onNodeWithText(snackbarText).assertIsDisplayed().getUnclippedBoundsInRoot()
        val panel = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, paneTitle)).getUnclippedBoundsInRoot()
        assertTrue(
            "snackbar $snackbar should sit inside pane '$paneTitle' $panel",
            snackbar.top >= panel.top && snackbar.bottom <= panel.bottom,
        )
    }

    private fun samplePlaceSlot(composerOpen: Boolean = false): PlacePageSlot {
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        "https://www.openstreetmap.org/node/1",
                        "Conditorei Schober",
                        GeoPoint(47.37, 8.54),
                        null,
                        PlaceSource.Map,
                    ),
                loading = emptySet(),
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = 1_795_608_000_000,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
            )
        val actions =
            PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})
        return PlacePageSlot(
            full = false,
            sheet = { frame -> PlaceSheet(page, context, actions, SheetStop.Half, {}, frame) },
            panel = { modifier -> PlacePanel(page, context, actions, modifier) },
            composerOpen = composerOpen,
            composer = { composerSnackbars ->
                PlaceComposerSheet(
                    visible = composerOpen,
                    placeName = "Conditorei Schober",
                    draft = PlaceComposerDraft(),
                    onTextChange = {},
                    onRatingChange = {},
                    onChoosePhotos = null,
                    onTakePhoto = null,
                    onRemovePhoto = {},
                    onAltChange = { _, _ -> },
                    onPost = {},
                    onClose = {},
                    snackbars = composerSnackbars,
                )
            },
        )
    }

    private fun sampleResults(): SearchState =
        SearchState(
            mode = SearchMode.Results,
            query = "Cafe",
            resultsQuery = "Cafe",
            results =
                listOf(
                    SearchResult(
                        PlaceRef(
                            "https://www.openstreetmap.org/node/1",
                            "Conditorei Schober",
                            GeoPoint(47.37, 8.54),
                            null,
                            PlaceSource.Photon,
                        ),
                        photonRank = 0,
                    ),
                ),
        )

    private fun sampleForecast(): ForagingForecast =
        ForagingForecast(
            cell = ForagingCell(473, 85),
            score = 72,
            rating = ForagingRating.Good,
            rain14dMm = 42.0,
            rainRecent5dMm = 14.0,
            tempMean7dC = 14.0,
            tempMin7dC = 8.0,
            inSeason = listOf(SpeciesForecast(ForagingSpecies.Chanterelle, 72, ForagingRating.Good)),
            fetchedAt = 1_700_000_000_000L,
        )

    private fun sampleGuidance(): GuidanceUi {
        val hb = GeoPoint(47.3779, 8.5403)
        val kunsthaus = GeoPoint(47.3702, 8.5486)
        val route =
            Route(
                listOf(hb, kunsthaus),
                seconds = 289.0,
                meters = 1401.0,
                steps = listOf(RouteStep("Drive north.", Turn.Depart, 35.0, hb, 0), RouteStep("Arrive.", Turn.Arrive, 0.0, kunsthaus, 1)),
            )
        return GuidanceUi(
            directions =
                Directions(
                    "osm:relation/3768127",
                    kunsthaus,
                    TravelMode.Car,
                    hb,
                    RouteStatus.Found(route, "https://valhalla1.openstreetmap.de"),
                    guiding = true,
                    progress = RouteProgress(0, 100.0, 0.0, false, false, 1, 150.0, 870.0, 180.0, 180.0),
                ),
            placeName = "Kunsthaus Zürich",
            arrival = "12:03",
            following = true,
            onRecenter = {},
            onRouteAgain = {},
            onEnd = {},
        )
    }

    @Test
    fun bareMapShowsSnackbarOnce() {
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
    }

    @Test
    fun guidanceShowsSnackbarOnce() {
        guidance = sampleGuidance()
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
    }

    @Test
    fun trackSheetShowsSnackbarOnceAboveSheet() {
        track =
            trackSlot(
                OpenTrack(
                    track = Track("Uetliberg", listOf(listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3497, 8.4914)))),
                    title = "Uetliberg",
                    openedAt = 1,
                ),
            )
        show()
        showSnackbar()
        assertSnackbarOnceAbovePane("Uetliberg")
    }

    @Test
    fun resultsSheetAtFullStopShowsSnackbarOnceInsideSheet() {
        searchState = sampleResults()
        show()
        compose.onNodeWithContentDescription(SHEET_HANDLE).performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceInsidePane(SEARCH_RESULTS)
    }

    @Test
    fun searchPageOnPhoneShowsSnackbarOnceInsidePage() {
        searchState = SearchState(mode = SearchMode.Editing, query = "Ca")
        show()
        showSnackbar()
        assertSnackbarOnceInsidePane("Search")
    }

    @Test
    fun startSearchOnPhoneShowsSnackbarOnce() {
        startSearch = StartSearch(MapSearch(SearchState(mode = SearchMode.Editing), emptyList(), null, SearchActions()), "Choose start")
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun startSearchOnTabletShowsSnackbarOnce() {
        startSearch = StartSearch(MapSearch(SearchState(mode = SearchMode.Editing), emptyList(), null, SearchActions()), "Choose start")
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
    }

    @Test
    @Config(qualifiers = "w600dp-h900dp-notnight-mdpi")
    fun startSearchAt600dpWithLongMessageKeepsSnackbarAndCreditsInUncoveredMap() {
        startSearch = StartSearch(MapSearch(SearchState(mode = SearchMode.Editing), emptyList(), null, SearchActions()), "Choose start")
        val longMessage = "Couldn't reach the route server right now, please check your connection and try again."
        show()
        showSnackbar(longMessage)
        assertSnackbarOnceDisplayed(longMessage)
        val panelRight = 376.dp // MapControlMargin (16 dp) + 600 dp side panel width (360 dp)
        val uncoveredLeft = panelRight + 16.dp
        val snackbar = compose.onNodeWithText(longMessage).getUnclippedBoundsInRoot()
        assertTrue("snackbar $snackbar should start at or after uncoveredLeft $uncoveredLeft", snackbar.left >= uncoveredLeft)
        assertTrue("snackbar $snackbar should stay inside trailing margin 584.dp", snackbar.right <= 584.dp)
        val credits = compose.onNodeWithContentDescription("Map data", substring = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("credits $credits should start at or after uncoveredLeft $uncoveredLeft", credits.left >= uncoveredLeft)
    }

    @Test
    fun imageryNoteAndSnackbarDoNotOverlapOnBarePhone() {
        imageryNote = NO_SHARPER_IMAGERY_TEXT
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
        val snackbar = compose.onNodeWithText(snackbarText).getUnclippedBoundsInRoot()
        val note = compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertIsDisplayed().getUnclippedBoundsInRoot()
        val credits = compose.onNodeWithContentDescription("Map data", substring = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("snackbar $snackbar should sit above imagery note $note", snackbar.bottom <= note.top)
        assertTrue("imagery note $note should sit above credits $credits", note.bottom <= credits.top)
    }

    @Test
    fun imageryNoteAndSnackbarDoNotOverlapAbovePeekingResultsSheet() {
        imageryNote = NO_SHARPER_IMAGERY_TEXT
        searchState = sampleResults()
        show()
        showSnackbar()
        assertSnackbarOnceAbovePane(SEARCH_RESULTS)
        val snackbar = compose.onNodeWithText(snackbarText).getUnclippedBoundsInRoot()
        val note = compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertIsDisplayed().getUnclippedBoundsInRoot()
        val credits = compose.onNodeWithContentDescription("Map data", substring = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("snackbar $snackbar should sit above imagery note $note", snackbar.bottom <= note.top)
        assertTrue("imagery note $note should sit above credits $credits", note.bottom <= credits.top)
    }

    @Test
    @Config(qualifiers = "w600dp-h900dp-notnight-mdpi")
    fun imageryNoteAndSnackbarDoNotOverlapInWideWindowWithStartSearch() {
        imageryNote = NO_SHARPER_IMAGERY_TEXT
        startSearch = StartSearch(MapSearch(SearchState(mode = SearchMode.Editing), emptyList(), null, SearchActions()), "Choose start")
        val longMessage = "Couldn't reach the route server right now, please check your connection and try again."
        show()
        showSnackbar(longMessage)
        assertSnackbarOnceDisplayed(longMessage)
        val uncoveredLeft = 376.dp + 16.dp
        val snackbar = compose.onNodeWithText(longMessage).getUnclippedBoundsInRoot()
        val note = compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertIsDisplayed().getUnclippedBoundsInRoot()
        val credits = compose.onNodeWithContentDescription("Map data", substring = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("snackbar $snackbar should sit above imagery note $note", snackbar.bottom <= note.top)
        assertTrue("imagery note $note should sit above credits $credits", note.bottom <= credits.top)
        assertTrue("imagery note $note should start at or after uncoveredLeft $uncoveredLeft", note.left >= uncoveredLeft)
    }

    @Test
    fun areaPickerShowsSnackbarOnce() {
        areaPicker = AreaPickerUi(fits = true)
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
    }

    @Test
    fun areaPickerWithSearchPageOpenShowsSnackbarOnce() {
        searchState = SearchState(mode = SearchMode.Editing, query = "Ca")
        areaPicker = AreaPickerUi(fits = true)
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
    }

    @Test
    fun areaPickerWithStartSearchOpenShowsSnackbarOnce() {
        startSearch = StartSearch(MapSearch(SearchState(mode = SearchMode.Editing), emptyList(), null, SearchActions()), "Choose start")
        areaPicker = AreaPickerUi(fits = true)
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
    }

    @Test
    fun foragingPickerShowsSnackbarOnce() {
        foragingPicker =
            ForagingGridPickerUi(
                cell = ForagingFindCell(4737, 854),
                region = null,
                mushroomPickingBans = true,
                onShareHere = {},
                onCancel = {},
            )
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
    }

    @Test
    fun foragingPickerWithSearchPageOpenShowsSnackbarOnce() {
        searchState = SearchState(mode = SearchMode.Editing, query = "Ca")
        foragingPicker =
            ForagingGridPickerUi(
                cell = ForagingFindCell(4737, 854),
                region = null,
                mushroomPickingBans = true,
                onShareHere = {},
                onCancel = {},
            )
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
    }

    @Test
    fun foragingPickerWithStartSearchOpenShowsSnackbarOnce() {
        startSearch = StartSearch(MapSearch(SearchState(mode = SearchMode.Editing), emptyList(), null, SearchActions()), "Choose start")
        foragingPicker =
            ForagingGridPickerUi(
                cell = ForagingFindCell(4737, 854),
                region = null,
                mushroomPickingBans = true,
                onShareHere = {},
                onCancel = {},
            )
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
    }

    @Test
    fun layersPanelOverResultsSheetShowsSnackbarOnceAboveThePanel() {
        searchState = sampleResults()
        show()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("Map layers")
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-notnight-mdpi")
    fun tallLayersPanelInLandscapeShowsSnackbarOnce() {
        show()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceDisplayed()
    }

    @Test
    fun offlinePanelOverBareMapShowsSnackbarOnceAboveThePanel() {
        connected = false
        show()
        compose.onNodeWithContentDescription("No connection").performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("No connection: showing your regions")
    }

    @Test
    fun layersPanelOverPlaceSheetShowsSnackbarOnceAboveThePanel() {
        placePage = samplePlaceSlot()
        show()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("Map layers")
    }

    @Test
    fun offlinePanelOverPlaceSheetShowsSnackbarOnceAboveThePanel() {
        connected = false
        placePage = samplePlaceSlot()
        show()
        compose.onNodeWithContentDescription("No connection").performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("No connection: showing your regions")
    }

    @Test
    fun missingServicesPanelOverResultsSheetShowsSnackbarOnceAboveThePanel() {
        missing = setOf(ServicePart.Homeserver)
        searchState = sampleResults()
        show()
        compose.onNodeWithText("Can't reach your homeserver").performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("Some services can't be reached")
    }

    @Test
    fun mapDataPanelOverPlaceSheetShowsSnackbarOnceAboveThePanel() {
        placePage = samplePlaceSlot()
        show()
        compose.onNodeWithContentDescription("Map data", substring = true).performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("Map data")
    }

    @Test
    fun missingServicesPanelOverPlaceSheetShowsSnackbarOnceAboveThePanel() {
        missing = setOf(ServicePart.Pinakes)
        placePage = samplePlaceSlot()
        show()
        compose.onNodeWithText("Can't reach Pubky places").performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("Some services can't be reached")
    }

    @Test
    fun foragingPanelOverPlaceSheetShowsSnackbarOnceAboveThePanel() {
        placePage = samplePlaceSlot()
        foragingCell = sampleForecast()
        show()
        showSnackbar()
        assertSnackbarOnceAbovePane("Foraging forecast")
    }

    @Test
    fun foragingForestPanelOverBareMapShowsSnackbarOnceAboveThePanel() {
        foragingForest =
            ForagingForest(
                osm = OsmId(OsmType.Relation, 77094),
                lat = 47.3803291,
                lon = 8.5841496,
                name = "Zürichberg",
                leafType = ForestType.Broadleaved,
            )
        show()
        showSnackbar()
        assertSnackbarOnceAbovePane("Foraging forecast")
    }

    @Test
    fun mapDataPanelOverGuidanceShowsSnackbarOnceAboveThePanel() {
        guidance = sampleGuidance()
        show()
        compose.onNodeWithContentDescription("Map data", substring = true).performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("Map data")
    }

    @Test
    fun missingServicesPanelOverGuidanceShowsSnackbarOnceAboveThePanel() {
        missing = setOf(ServicePart.Pinakes)
        guidance = sampleGuidance()
        show()
        compose.onNodeWithText("Can't reach Pubky places").performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("Some services can't be reached")
    }

    @Test
    fun foragingPanelOverMapDataAndGuidanceShowsSnackbarOnceAboveTheForagingPanel() {
        guidance = sampleGuidance()
        show()
        compose.onNodeWithContentDescription("Map data", substring = true).performClick()
        compose.waitForIdle()
        foragingCell = sampleForecast()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("Foraging forecast")
    }

    @Test
    fun composerOverPlaceSheetShowsSnackbarOnceInsideTheComposer() {
        placePage = samplePlaceSlot(composerOpen = true)
        show()
        showSnackbar()
        assertSnackbarOnceInsidePane("Post about Conditorei Schober")
    }

    @Test
    fun composerOverLayersPanelShowsSnackbarOnceInsideTheComposer() {
        placePage = samplePlaceSlot(composerOpen = false)
        show()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        placePage = samplePlaceSlot(composerOpen = true)
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceInsidePane("Post about Conditorei Schober")
    }

    @Test
    fun offlinePanelClosingWhenResultsSheetOpensShowsSnackbarOnceAcrossAndAfterTransition() {
        connected = false
        show()
        compose.onNodeWithContentDescription("No connection").performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("No connection: showing your regions")
        compose.mainClock.autoAdvance = false
        searchState = sampleResults()
        compose.mainClock.advanceTimeBy(50)
        assertSnackbarOnceDisplayed()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertSnackbarOnceAbovePane(SEARCH_RESULTS)
    }

    @Test
    fun layersPanelClosingOverResultsSheetShowsSnackbarOnceAcrossAndAfterTransition() {
        searchState = sampleResults()
        show()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        showSnackbar()
        assertSnackbarOnceAbovePane("Map layers")
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(50)
        assertSnackbarOnceDisplayed()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertSnackbarOnceAbovePane(SEARCH_RESULTS)
    }

    @Test
    fun resultsToPlaceCrossFadeShowsSnackbarOnceAcrossAndAfterTransition() {
        searchState = sampleResults()
        show()
        showSnackbar()
        assertSnackbarOnceAbovePane(SEARCH_RESULTS)
        compose.mainClock.autoAdvance = false
        placePage = samplePlaceSlot()
        compose.mainClock.advanceTimeBy(50)
        assertSnackbarOnceDisplayed()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertSnackbarOnceAbovePane("Conditorei Schober")
    }

    @Test
    fun guidanceEnteringAndLeavingShowsSnackbarOnceAcrossTransitions() {
        show()
        showSnackbar()
        assertSnackbarOnceDisplayed()
        compose.mainClock.autoAdvance = false
        guidance = sampleGuidance()
        compose.mainClock.advanceTimeBy(50)
        assertSnackbarOnceDisplayed()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertSnackbarOnceDisplayed()
        compose.mainClock.autoAdvance = false
        guidance = null
        compose.mainClock.advanceTimeBy(50)
        assertSnackbarOnceDisplayed()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertSnackbarOnceDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun tabletPanelsAndModalsShowSnackbarOnce() {
        searchState = sampleResults()
        show()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        showSnackbar()
        // On an 800 dp tablet height the 4-row Map layers sheet reaches topSpace, so MapSheet places the snackbar inside its bottom edge.
        assertSnackbarOnceInsidePane("Map layers")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()

        placePage = samplePlaceSlot()
        compose.waitForIdle()
        assertSnackbarOnceDisplayed()

        placePage = samplePlaceSlot(composerOpen = true)
        compose.waitForIdle()
        assertSnackbarOnceInsidePane("Post about Conditorei Schober")

        placePage = samplePlaceSlot()
        guidance = sampleGuidance()
        compose.waitForIdle()
        foragingCell = sampleForecast()
        compose.waitForIdle()
        assertSnackbarOnceAbovePane("Foraging forecast")
    }
}
