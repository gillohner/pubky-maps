package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkFormat
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.MapLinks
import to.pubky.maps.links.OpenedLink
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.links.TravelMode
import to.pubky.maps.map.BookmarksMapRequest
import to.pubky.maps.map.BookmarksPanel
import to.pubky.maps.map.BookmarksSheet
import to.pubky.maps.map.CollectionMapConfig
import to.pubky.maps.map.CollectionMapPlace
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.NO_COLLECTION_LOCATION_TEXT
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.ShownBookmarks
import to.pubky.maps.map.rememberBookmarksMapSlot
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.ResourceView
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.write.AccountTake
import to.pubky.maps.write.BookmarkSort
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.SavedEntry
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class BookmarksMapUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val schober = "https://www.openstreetmap.org/node/270803095"
    private val lindenhof = "https://www.openstreetmap.org/way/4"
    private val coop = "https://www.openstreetmap.org/node/1"

    private val shown =
        ShownBookmarks(
            request = BookmarksMapRequest(sort = BookmarkSort.Nearest, kindFilter = "Café"),
            places =
                listOf(
                    CollectionMapPlace(schober, "Conditorei Schober", "120 m · Café · Napfgasse 4", GeoPoint(47.3722, 8.5446), null, false),
                    CollectionMapPlace(lindenhof, "Lindenhof Café", NO_COLLECTION_LOCATION_TEXT, null, null, false),
                ),
            placedCount = 1,
        )

    private val placeContext =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-12-26"), LocalTime(12, 0)),
            nowMillis = 1_798_286_400_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    @Test
    fun showOnMapHiddenWhenNoBookmarkHasLocationOrCallbackMissing() {
        val noPointPlaces = listOf(SavedRow(schober, "Conditorei Schober", Kept.Private))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = SavedScreenState(places = noPointPlaces, lists = emptyList(), signedIn = true),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onShowBookmarksOnMap = {},
                    initialBookmarks = true,
                )
            }
        }
        compose.onAllNodesWithText("Show on map").assertCountEquals(0)
    }

    @Test
    fun showOnMapHiddenWhenCallbackNullEvenWithPoints() {
        val placed = listOf(SavedRow(schober, "Conditorei Schober", Kept.Private, point = GeoPoint(47.3722, 8.5446)))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = SavedScreenState(places = placed, lists = emptyList(), signedIn = true),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onShowBookmarksOnMap = null,
                    initialBookmarks = true,
                )
            }
        }
        compose.onAllNodesWithText("Show on map").assertCountEquals(0)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun showOnMapCarriesActiveFiltersAndSortAndHidesDuringSelection() {
        var emitted: BookmarksMapRequest? = null
        val refPoint = GeoPoint(47.3728, 8.5410)
        val places =
            listOf(
                SavedRow(
                    schober,
                    "Conditorei Schober",
                    Kept.Private,
                    point = GeoPoint(47.3722, 8.5446),
                    summary = "Café · Napfgasse 4",
                ),
                SavedRow(
                    coop,
                    "Coop",
                    Kept.Private,
                    point = GeoPoint(47.37586, 8.54253),
                    summary = "Supermarket · Bahnhofbrücke 1",
                ),
                SavedRow(
                    lindenhof,
                    "Hidden Café",
                    Kept.Private,
                    summary = "Café · Altstadt",
                ),
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = SavedScreenState(places = places, lists = emptyList(), signedIn = true, referencePoint = refPoint),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onRemoveMany = { _, onDone -> onDone(true) },
                    onShowBookmarksOnMap = { emitted = it },
                    initialBookmarks = true,
                )
            }
        }
        compose.onNodeWithText("Show on map").assertIsDisplayed()

        // Filter to Café + query + Nearest sort.
        compose.onNodeWithText("Café").performClick()
        compose.onNodeWithText("Sort: Newest").performClick()
        compose.onNodeWithText("Nearest").performClick()
        compose.onNodeWithText("Filter bookmarks").performTextInput("Schober")
        compose.onNodeWithText("Show on map").assertIsDisplayed().performClick()
        assertEquals(
            BookmarksMapRequest(
                sort = BookmarkSort.Nearest,
                kindFilter = "Café",
                query = "Schober",
                referencePoint = refPoint,
            ),
            emitted,
        )

        // Filter matching no placed bookmark hides Show on map.
        compose.onNodeWithContentDescription("Clear filter").performClick()
        compose.onNodeWithText("Filter bookmarks").performTextInput("Hidden")
        compose.onAllNodesWithText("Show on map").assertCountEquals(0)
        compose.onNodeWithContentDescription("Clear filter").performClick()

        // Entering multi-select hides Show on map; Back brings it back.
        compose.onNodeWithText("Conditorei Schober").performTouchInput { longClick() }
        compose.onAllNodesWithText("Show on map").assertCountEquals(0)
        pressBack()
        compose.onNodeWithText("Show on map").assertIsDisplayed()
    }

    @Test
    fun bookmarksPhoneSheetHasNoCloseAndTabletPanelHasClose() {
        var phoneCloses = 0
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                BookmarksSheet(
                    shown = shown,
                    stop = SheetStop.Half,
                    onStopChange = {},
                    onClosed = { phoneCloses++ },
                    onSelectPlace = {},
                    frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp),
                )
            }
        }
        compose.onNodeWithText("Bookmarked places").assertIsDisplayed()
        compose.onNodeWithText("1\u00A0of\u00A02 places on map\u00A0· Café\u00A0· Nearest").assertIsDisplayed()
        compose.onNodeWithText("Conditorei Schober").assertIsDisplayed()
        compose.onAllNodesWithText("Close bookmarked places").assertCountEquals(0)
        assertEquals(0, phoneCloses)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun bookmarksTabletPanelShowsCloseAndSelectsPlace() {
        var closed = 0
        var picked: CollectionMapPlace? = null
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                BookmarksPanel(
                    shown = shown,
                    onClose = { closed++ },
                    onSelectPlace = { picked = it },
                )
            }
        }
        compose.onNodeWithText("Bookmarked places").assertIsDisplayed()
        compose.onNodeWithText("Conditorei Schober").performClick()
        assertEquals(schober, picked?.place)
        compose.onNodeWithContentDescription("Close bookmarked places").assertIsDisplayed().performClick()
        assertEquals(1, closed)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun bookmarksTabletPanelVirtualizes500Bookmarks() {
        val many =
            ShownBookmarks(
                request = BookmarksMapRequest(),
                places =
                    (1..500).map { idx ->
                        CollectionMapPlace(
                            place = "https://www.openstreetmap.org/node/$idx",
                            name = "Place $idx",
                            line = "Café · Street $idx",
                            point = GeoPoint(47.0 + idx * 0.0001, 8.5),
                            number = null,
                            pointPage = false,
                        )
                    },
                placedCount = 500,
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                BookmarksPanel(
                    shown = many,
                    onClose = {},
                    onSelectPlace = {},
                )
            }
        }
        compose.onNodeWithText("500 places").assertIsDisplayed()
        compose.onNodeWithText("Place 1").assertIsDisplayed()
        compose.onAllNodesWithText("Place 500").assertCountEquals(0)
    }

    @Test
    fun openingPlacedItemShowsPlaceAndBackReturnsToBookmarksMap() {
        var fits = 0
        var closes = 0
        var tappedUri by mutableStateOf<String?>(null)
        var bookmarksShown by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                var shownPage by remember { mutableStateOf<PlaceRef?>(null) }
                val slot =
                    rememberBookmarksMapSlot(
                        config =
                            CollectionMapConfig(
                                bookmarks = if (bookmarksShown) shown.request else null,
                                requestId = 1L,
                                onClose = {
                                    closes++
                                    bookmarksShown = false
                                },
                            ),
                        own =
                            OwnData(
                                saved =
                                    listOf(
                                        SavedEntry(schober, Kept.Private, "Conditorei Schober", point = GeoPoint(47.3722, 8.5446)),
                                    ),
                                take = AccountTake(1L, 1),
                            ),
                        shown = if (bookmarksShown) shown else null,
                        findOverturePlace = null,
                        searchOpen = false,
                        linkedPlaceOpening = false,
                        linkedPlaceGeneration = 0,
                        latestLinkedPlaceGeneration = { 0 },
                        trackOpenedAt = null,
                        mapTaken = false,
                        hasPlacePage = shownPage != null,
                        onPrepareFit = {},
                        openTapped = { ref ->
                            tappedUri = ref.uri
                            shownPage = ref
                        },
                        openLinkedPlace = null,
                        onPinSelect = {},
                        awaitViewportSize = { DpSize(412.dp, 915.dp) },
                        fitBookmarks = { _, _ -> fits++ },
                    )
                val placeSlot =
                    shownPage?.let { ref ->
                        var placeStop by remember(ref.uri) { mutableStateOf(SheetStop.Half) }
                        SystemBack { placeStop = SheetStop.Hidden }
                        PlacePageSlot(
                            full = false,
                            sheet = { frame ->
                                PlaceSheet(
                                    page = PlacePageState(ref),
                                    context = placeContext,
                                    actions =
                                        PlacePageActions(
                                            onClose = { shownPage = null },
                                            onShare = null,
                                            openIn = emptyList(),
                                            onOpenIn = {},
                                            onOpenLink = {},
                                            onLoadMorePosts = {},
                                        ),
                                    stop = placeStop,
                                    onStopChange = { placeStop = it },
                                    frame = frame,
                                    onClosed = { shownPage = null },
                                )
                            },
                            panel = {},
                        )
                    }
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    layers = MapLayersUi(MapLayerChoice.atStart()),
                    collection = slot,
                    placePage = placeSlot,
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.waitUntil(3_000) { fits == 1 }
        compose.onNodeWithText("Conditorei Schober").performClick()
        compose.waitForIdle()
        assertEquals(schober, tappedUri)
        assertEquals(0, closes)

        // One Back closes the opened place and restores Bookmarks on the map.
        pressBack()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Bookmarked places").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, closes)

        // One Back closes Bookmarks on the map.
        pressBack()
        compose.waitUntil(3_000) { closes == 1 }
    }

    @Test
    fun bookmarksMapClosesWhenAllMatchingBookmarksRemoved() {
        var closes = 0
        var active by mutableStateOf(true)
        var present by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val slot =
                    rememberBookmarksMapSlot(
                        config =
                            CollectionMapConfig(
                                bookmarks = if (active) BookmarksMapRequest() else null,
                                requestId = 1L,
                                onClose = {
                                    closes++
                                    active = false
                                },
                            ),
                        own = OwnData(take = AccountTake(1L, 1)),
                        shown = if (active && present) shown else null,
                        findOverturePlace = null,
                        searchOpen = false,
                        linkedPlaceOpening = false,
                        linkedPlaceGeneration = 0,
                        latestLinkedPlaceGeneration = { 0 },
                        trackOpenedAt = null,
                        mapTaken = false,
                        hasPlacePage = false,
                        onPrepareFit = {},
                        openTapped = {},
                        openLinkedPlace = null,
                        onPinSelect = {},
                        awaitViewportSize = { DpSize(412.dp, 915.dp) },
                        fitBookmarks = { _, _ -> },
                    )
                if (present) assertNotNull(slot)
            }
        }
        compose.waitForIdle()
        assertEquals(0, closes)
        present = false
        compose.waitForIdle()
        compose.waitUntil(3_000) { closes == 1 }
    }

    @Test
    fun bookmarksMapRequestSaverRestoresState() {
        val restoration = StateRestorationTester(compose)
        val original =
            BookmarksMapRequest(
                sort = BookmarkSort.Nearest,
                kindFilter = "Café",
                query = "Schober",
                referencePoint = GeoPoint(47.3722, 8.5446),
            )
        var restored: BookmarksMapRequest? = null
        restoration.setContent {
            val saved by rememberSaveable(stateSaver = BookmarksMapRequest.Saver) {
                mutableStateOf(original)
            }
            restored = saved
        }
        compose.waitForIdle()
        assertEquals(original, restored)
        restored = null
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(original, restored)
    }

    @Test
    fun openingUnplacedBookmarkViaLinkedPlaceKeepsBookmarksMapOpen() {
        val linksApi =
            object : MapLinks {
                override fun read(text: String): OpenedLink? =
                    OpenedLink(text, LinkProvider.OpenStreetMap, null, null, false, OsmId(OsmType.Way, 4), null, null, false)

                override suspend fun open(
                    text: String,
                    pinakesServers: List<String>,
                ): OpenedLink? = OpenedLink(text, LinkProvider.OpenStreetMap, null, null, false, OsmId(OsmType.Way, 4), null, null, false)

                override fun placeLink(
                    format: LinkFormat,
                    place: LinkTarget,
                ): String? = null

                override fun directionsLink(
                    format: LinkFormat,
                    place: LinkTarget,
                    mode: TravelMode,
                ): String? = null
            }
        val emptyPlaceData =
            object : PlaceData {
                override suspend fun card(uris: List<String>) = SourceAnswer.Unreachable

                override suspend fun cards(uris: List<String>) = SourceAnswer.Unreachable

                override suspend fun resolve(uri: String) = SourceAnswer.Unreachable

                override suspend fun placesIn(
                    bbox: GeoBox,
                    cursor: String?,
                ): SourceAnswer<MapPlacesPage> = SourceAnswer.Unreachable

                override suspend fun views(
                    uris: List<String>,
                    viewer: String?,
                ): SourceAnswer<List<ResourceView>> = SourceAnswer.Unreachable

                override suspend fun posts(
                    resourceId: String,
                    embeds: Boolean,
                    skip: Int,
                    limit: Int,
                ): SourceAnswer<List<PlacePost>> = SourceAnswer.Unreachable

                override suspend fun people(
                    ids: List<String>,
                    viewer: String?,
                ): SourceAnswer<List<PlacePerson>> = SourceAnswer.Unreachable
            }
        var closes = 0
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val scope = rememberCoroutineScope()
                val links = remember(scope) { LinkedPlaces(linksApi, scope) }
                val pages = remember(scope) { PlacePageController(emptyPlaceData, cache = null, scope = scope) }
                val linkedState by links.state.collectAsState()
                val pageState by pages.state.collectAsState()
                val shownPlace = linkedState.place
                LaunchedEffect(shownPlace) {
                    if (shownPlace != null) pages.open(shownPlace) else pages.close()
                }
                val slot =
                    rememberBookmarksMapSlot(
                        config = CollectionMapConfig(bookmarks = shown.request, requestId = 1L, onClose = { closes++ }),
                        own = OwnData(take = AccountTake(1L, 1)),
                        shown = shown,
                        findOverturePlace = null,
                        searchOpen = false,
                        linkedPlaceOpening = linkedState.opening || shownPlace != null,
                        linkedPlaceGeneration = linkedState.generation,
                        latestLinkedPlaceGeneration = { links.state.value.generation },
                        trackOpenedAt = null,
                        mapTaken = false,
                        hasPlacePage = shownPlace != null || linkedState.opening,
                        onPrepareFit = {},
                        openTapped = {},
                        openLinkedPlace = { uri -> links.open(uri, listOf("https://pinakes.example")) },
                        onPinSelect = {},
                        awaitViewportSize = { DpSize(412.dp, 915.dp) },
                        fitBookmarks = { _, _ -> },
                    )
                val placeSlot =
                    shownPlace?.let { ref ->
                        var placeStop by remember(ref.uri) { mutableStateOf(SheetStop.Half) }
                        SystemBack { placeStop = SheetStop.Hidden }
                        val currentPage = pageState?.takeIf { it.place.uri == ref.uri } ?: PlacePageState(ref)
                        PlacePageSlot(
                            full = false,
                            sheet = { frame ->
                                PlaceSheet(
                                    page = currentPage,
                                    context = placeContext,
                                    actions =
                                        PlacePageActions(
                                            onClose = { links.close() },
                                            onShare = null,
                                            openIn = emptyList(),
                                            onOpenIn = {},
                                            onOpenLink = {},
                                            onLoadMorePosts = {},
                                        ),
                                    stop = placeStop,
                                    onStopChange = { placeStop = it },
                                    frame = frame,
                                    onClosed = { links.close() },
                                )
                            },
                            panel = {},
                        )
                    }
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    layers = MapLayersUi(MapLayerChoice.atStart()),
                    collection = slot,
                    placePage = placeSlot,
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.onNodeWithText("Lindenhof Café").performClick()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Offline: Pubky details could not load.").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, closes)
        pressBack()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Bookmarked places").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, closes)
    }

    private fun pressBack() {
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }
}
