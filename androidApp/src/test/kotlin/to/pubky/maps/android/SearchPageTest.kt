package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.StartSearch
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SEARCH_GRID
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchGridKind
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SHEET_HANDLE

private fun searchPlace(
    name: String,
    id: Long,
    category: String = "Museum",
) = PlaceRef(
    uri = OsmId(OsmType.Node, id).url,
    name = name,
    point = GeoPoint(47.3702, 8.5479),
    osm = OsmId(OsmType.Node, id),
    source = PlaceSource.Photon,
    zoom = 17.0,
    address = "Heimplatz $id, 8001 Zürich",
    category = category,
)

private val kunsthaus = SearchResult(searchPlace("Kunsthaus", 1), photonRank = 0, pinakesRank = 0, kind = PlaceKind.Culture)
private val shop = SearchResult(searchPlace("Kunsthaus Shop", 2, "Bookshop"), photonRank = 1, kind = PlaceKind.Shop)

private val listed =
    SearchState(
        mode = SearchMode.Results,
        query = "kunsthaus",
        resultsQuery = "kunsthaus",
        results = listOf(kunsthaus, shop),
        photon = SourceState.Answered,
        pinakes = SourceState.Answered,
    )

private val searchRecents = listOf(RecentSearch("zoo"), RecentSearch("uetliberg", searchPlace("Uetliberg", 7, "Peak")))

/** What the tests change of the map screen: the search's state and the place page open on it. */
private class Shown {
    var search by mutableStateOf(SearchState())
    var place by mutableStateOf<PlacePageSlot?>(null)
    var start by mutableStateOf<SearchState?>(null)
    val kinds = mutableListOf<SearchGridKind>()
    val typed = mutableListOf<String>()
    var saved = 0
    var overnight = 0
    var events = 0
    var nature = 0
}

@Composable
private fun SearchScreen(shown: Shown) {
    PubkyMapsTheme {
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
            placePage = shown.place,
            startSearch =
                shown.start?.let {
                    StartSearch(MapSearch(it, searchRecents, userLocation = null, actions = SearchActions()), hint = "Choose start")
                },
            search =
                MapSearch(
                    shown.search,
                    searchRecents,
                    userLocation = null,
                    actions =
                        SearchActions(
                            // As the controller does: a tap on the bar starts typing, and typed text is kept.
                            onStartEditing = { shown.search = shown.search.copy(mode = SearchMode.Editing) },
                            onQueryChange = {
                                shown.typed += it
                                shown.search = shown.search.copy(query = it)
                            },
                            onOpenSaved = { shown.saved++ },
                            onKind = { shown.kinds += it },
                            onOvernight = { shown.overnight++ },
                            onEvents = { shown.events++ },
                            onNature = { shown.nature++ },
                        ),
                ),
        ) { Box(Modifier.fillMaxSize().background(Color.Gray)) }
    }
}

/**
 * The search page of a phone: it opens on the grid of 8 kinds of place plus Overnight, Events, and
 * Bookmarks, then the recent searches; the bar grows into it and the results' sheet and a picked
 * result follow with their own motion; TalkBack hears each as a pane.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class SearchPageTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val shown = Shown()

    private fun show(search: SearchState) {
        shown.search = search
        compose.setContent { SearchScreen(shown) }
        compose.waitForIdle()
    }

    private fun change(block: Shown.() -> Unit) =
        compose.runOnUiThread {
            shown.block()
            Snapshot.sendApplyNotifications()
        }

    private fun pane(title: String) = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)

    private val editing = SearchState(mode = SearchMode.Editing)

    @Test
    fun thePageOpensOnTheGridThenEventsThenBookmarksThenTheRecentSearches() {
        show(editing)
        compose.onNode(pane("Search")).assertExists()
        val tree = compose.onRoot(useUnmergedTree = true).printToString()
        val order =
            (
                SEARCH_GRID.map { it.label } +
                    listOf(
                        "Overnight",
                        "Events",
                        "Bookmarks",
                        "Nature",
                        "Recent searches",
                        "zoo",
                        "Uetliberg",
                    )
            ).map { tree.indexOf("'[$it]'") }
        assertTrue("$order in $tree", order.all { it >= 0 } && order == order.sorted())
        compose.onNode(hasText("Overnight") and hasClickAction()).performClick()
        assertEquals(1, shown.overnight)
        compose.onNode(hasText("Events") and hasClickAction()).performClick()
        assertEquals(1, shown.events)
        compose.onNode(hasText("Bookmarks") and hasClickAction()).performClick()
        assertEquals(1, shown.saved)
    }

    @Test
    fun recentSearchesUsesTheListPagesSectionHeader() {
        var expectedColor = Color.Unspecified
        var expectedStyle = TextStyle.Default
        shown.search = editing
        compose.setContent {
            PubkyMapsTheme {
                expectedColor = MaterialTheme.colorScheme.primary
                expectedStyle = MaterialTheme.typography.titleSmall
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
                    search = MapSearch(shown.search, searchRecents, userLocation = null, actions = SearchActions(onOpenSaved = {})),
                ) { Box(Modifier.fillMaxSize().background(Color.Gray)) }
            }
        }
        compose.waitForIdle()
        val node = compose.onNodeWithText("Recent searches")
        node.assert(isHeading())
        val layouts = mutableListOf<TextLayoutResult>()
        node
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        val style = layouts.single().layoutInput.style
        assertEquals(expectedColor, style.color)
        assertEquals(expectedStyle.fontSize, style.fontSize)
        assertEquals(expectedStyle.fontWeight, style.fontWeight)
        val bookmarksBottom = compose.onNode(hasText("Bookmarks") and hasClickAction()).getUnclippedBoundsInRoot().bottom
        val titleBounds = node.getUnclippedBoundsInRoot()
        val firstRecentTop = compose.onNode(hasText("zoo") and hasClickAction()).getUnclippedBoundsInRoot().top
        assertEquals(24.dp.value, (titleBounds.top - bookmarksBottom).value, 1f)
        assertEquals(8.dp.value, (firstRecentTop - titleBounds.bottom).value, 1f)
    }

    @Test
    fun theGridIsFourTilesInARowAndATileSearchesItsKind() {
        show(editing)
        val kindTiles = SEARCH_GRID.map { compose.onNode(hasText(it.label) and hasClickAction()).getUnclippedBoundsInRoot() }
        val thirdRowTiles =
            listOf("Overnight", "Events", "Bookmarks", "Nature").map {
                compose.onNode(hasText(it) and hasClickAction()).getUnclippedBoundsInRoot()
            }
        // Three rows of four, each tile at least a touch target.
        assertEquals(
            1,
            kindTiles
                .take(4)
                .map { it.top }
                .distinct()
                .size,
        )
        assertEquals(
            1,
            kindTiles
                .drop(4)
                .map { it.top }
                .distinct()
                .size,
        )
        assertEquals(1, thirdRowTiles.map { it.top }.distinct().size)
        assertTrue(kindTiles[4].top > kindTiles[0].top)
        assertTrue(thirdRowTiles[0].top > kindTiles[4].top)
        assertEquals(kindTiles.take(4).map { it.left }, kindTiles.drop(4).map { it.left })
        assertEquals(kindTiles.take(4).map { it.left }, thirdRowTiles.map { it.left })
        for (tile in kindTiles + thirdRowTiles) {
            assertTrue("$tile", tile.bottom - tile.top >= 48.dp && tile.right - tile.left >= 48.dp)
        }
        compose.onNode(hasText("Bakeries") and hasClickAction()).performClick()
        assertEquals(listOf("Bakeries"), shown.kinds.map { it.label })
        compose.onNode(hasText("Nature") and hasClickAction()).performClick()
        assertEquals(1, shown.nature)
    }

    @Test
    fun typedTextTakesTheGridAndBookmarksAway() {
        show(editing.copy(query = "ue"))
        compose.onNodeWithText("Restaurants").assertDoesNotExist()
        compose.onNodeWithText("Overnight").assertDoesNotExist()
        compose.onNodeWithText("Events").assertDoesNotExist()
        compose.onNodeWithText("Bookmarks").assertDoesNotExist()
        compose.onNodeWithText("Nature").assertDoesNotExist()
        // The recent search that starts with the text stays.
        compose.onNodeWithText("Uetliberg").assertExists()
        compose.onNodeWithText("zoo").assertDoesNotExist()
    }

    /** The start of a route is a place, not a kind of place or an event: its search page has no grid or Events, while Bookmarks stays a row. */
    @Test
    fun theSearchForARoutesStartHasNoGrid() {
        shown.start = editing
        show(SearchState())
        compose.onNodeWithText("zoo").assertExists()
        compose.onNodeWithText("Restaurants").assertDoesNotExist()
        compose.onNodeWithText("Overnight").assertDoesNotExist()
        compose.onNodeWithText("Events").assertDoesNotExist()
    }

    @Test
    fun routeSearchWithoutGridKeepsBookmarksRowWithSubtitle() {
        compose.setContent {
            PubkyMapsTheme {
                SearchList(
                    editing,
                    recents = searchRecents,
                    userLocation = null,
                    actions = SearchActions(onOpenSaved = { shown.saved++ }),
                    grid = false,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Overnight").assertDoesNotExist()
        compose.onNodeWithText("Events").assertDoesNotExist()
        compose.onNodeWithText("Your bookmarks and collections").assertIsDisplayed()
        compose.onNode(hasText("Bookmarks") and hasClickAction()).performClick()
        assertEquals(1, shown.saved)
    }

    private fun pageHeight() =
        compose
            .onNode(pane("Search"))
            .fetchSemanticsNode()
            .boundsInRoot.height

    /** The page grows out of the bar: a few frames in it is there but not yet the whole screen; then it is, and Back shrinks it away. */
    @Test
    fun theBarGrowsIntoThePageAndBackOutOfIt() {
        show(SearchState())
        compose.onNodeWithContentDescription("You").assertExists()
        compose.mainClock.autoAdvance = false
        change { search = editing }
        repeat(4) { compose.mainClock.advanceTimeByFrame() }
        val growing = pageHeight()
        assertTrue("the page is $growing px high a few frames in", growing > 56f && growing < 900f)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(915f, pageHeight(), 1f)
        // The bar it grew out of is gone, with You.
        compose.onNodeWithContentDescription("You", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Restaurants").assertIsDisplayed()
        // And back: Back leaves search, the page shrinks into the bar.
        change { search = SearchState() }
        compose.waitForIdle()
        compose.onNode(pane("Search")).assertDoesNotExist()
        compose.onNodeWithContentDescription("You").assertIsDisplayed()
    }

    /**
     * The bar and the page each have a field while one grows into the other: the page's takes the
     * focus and keeps it when the bar has gone, so the keyboard stays and typing goes on.
     */
    @Test
    fun aTapOnTheBarLeavesThePagesFieldFocusedAndTypingGoesOn() {
        show(SearchState())
        compose.onNode(hasSetTextAction()).performClick()
        compose.waitForIdle()
        val field = compose.onNode(hasSetTextAction() and hasAnyAncestor(pane("Search")))
        field.assertIsFocused()
        field.performTextInput("ku")
        compose.waitForIdle()
        assertEquals(listOf("ku"), shown.typed)
        field.assertIsFocused()
    }

    /** A sheet that leaves fades out with what it showed: Back from the results does not flash the page's grid in it. */
    @Test
    fun theResultsSheetLeavesWithItsRowsNotWithAnEmptySearch() {
        show(listed)
        compose.mainClock.autoAdvance = false
        // Back: search closes, its state is an empty one (the controller counts that it set the bar's text).
        change { search = SearchState(textSetBySearch = 1) }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        compose.onNode(pane("Search results")).assertExists()
        compose.onNodeWithText("Kunsthaus Shop").assertExists()
        compose.onNodeWithText("Restaurants").assertDoesNotExist()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNode(pane("Search results")).assertDoesNotExist()
        compose.onNodeWithContentDescription("You").assertIsDisplayed()
    }

    @Test
    fun theResultsSheetIsAPaneWithExpandAndCollapseAndNoClose() {
        show(listed)
        compose.onNode(pane("Search results")).assertExists()
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE).fetchSemanticsNode()
        assertEquals("Half open", handle.config.getOrNull(SemanticsProperties.StateDescription))
        // No Close: the search bar's Back closes search.
        assertEquals(listOf("Expand", "Collapse"), handle.config[SemanticsActions.CustomActions].map { it.label })
    }

    private fun handleTop() = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot().top

    /**
     * A picked result: the place's sheet takes the results' place at once, at the stop it rests at (it
     * does not rise from the bottom edge again), the results fade out under it, and then only the
     * place is there.
     */
    @Test
    fun aPickedResultsPlaceTakesTheResultsPlaceWithoutRisingAgain() {
        show(listed)
        val half = handleTop()
        compose.mainClock.autoAdvance = false
        change {
            search = listed.copy(mode = SearchMode.Selected, selected = kunsthaus)
            place = placeSlot(PlacePageState(kunsthaus.place, loading = emptySet()))
        }
        repeat(4) { compose.mainClock.advanceTimeByFrame() }
        // Both sheets for the length of the cross-fade: the results' still at half, the place's at its stop.
        val early = compose.onAllNodes(hasContentDescription(SHEET_HANDLE)).fetchSemanticsNodes().map { it.boundsInRoot.top }
        assertEquals(2, early.size)
        assertTrue("the results' sheet is at $early, half at $half", early.any { kotlin.math.abs(it - half.value) < 2f })
        compose.onNode(pane("Kunsthaus")).assertExists()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNode(pane("Search results")).assertDoesNotExist()
        compose.onNode(pane("Kunsthaus")).assertExists()
        compose.onNodeWithText("Kunsthaus Shop").assertDoesNotExist()
        // Where it rests is where it was four frames in: a short page's half is under the screen's.
        val rest = handleTop().value
        assertTrue("the place's sheet was at $early, rests at $rest", early.any { kotlin.math.abs(it - rest) < 2f })
        assertTrue("the place's sheet rests at $rest", rest < 700f)
    }
}

/**
 * With Android's "Remove animations" (duration scale 0) search shows each end state as soon as the
 * change is composed: the page, the results' sheet, and a picked result's place.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class SearchWithoutAnimationsTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val compose = createComposeRule(effectContext = Scale(0f))

    private val shown = Shown()

    private fun change(block: Shown.() -> Unit) =
        compose.runOnUiThread {
            shown.block()
            Snapshot.sendApplyNotifications()
        }

    /** One frame to compose the change, one for the move (which ends on its first frame), one to lay out where it ended. */
    private fun threeFrames() = repeat(3) { compose.mainClock.advanceTimeByFrame() }

    private fun pane(title: String) = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)

    @Test
    fun eachStateOfSearchShowsAtOnce() {
        compose.mainClock.autoAdvance = false
        compose.setContent { SearchScreen(shown) }
        threeFrames()
        compose.onNodeWithContentDescription("You").assertExists()

        // The page: whole, with its last tile, and the bar it grew out of gone.
        change { search = SearchState(mode = SearchMode.Editing) }
        threeFrames()
        val page = compose.onNode(pane("Search")).getUnclippedBoundsInRoot()
        assertEquals(915f, (page.bottom - page.top).value, 1f)
        compose.onNodeWithText("Petrol stations").assertIsDisplayed()
        compose.onNodeWithContentDescription("You", useUnmergedTree = true).assertDoesNotExist()

        // The results: the page gone, their sheet at half.
        change { search = listed }
        threeFrames()
        compose.onNode(pane("Search")).assertDoesNotExist()
        val half = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot().top
        assertTrue("the results' sheet starts at $half", half > 400.dp && half < 560.dp)
        compose.onNodeWithText("Kunsthaus Shop").assertIsDisplayed()

        // A picked result: its place in the results' place, the results gone.
        change {
            search = listed.copy(mode = SearchMode.Selected, selected = kunsthaus)
            place = placeSlot(PlacePageState(kunsthaus.place, loading = emptySet()))
        }
        threeFrames()
        compose.onNode(pane("Search results")).assertDoesNotExist()
        compose.onNode(pane("Kunsthaus")).assertExists()
        assertEquals(1, compose.onAllNodes(hasContentDescription(SHEET_HANDLE)).fetchSemanticsNodes().size)
        // At its stop already (a short page's half is under the screen's): later frames move nothing.
        val place = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot().top
        assertTrue("the place's sheet starts at $place", place > 400.dp && place < 700.dp)
        repeat(10) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(
            place.value,
            compose
                .onNodeWithContentDescription(SHEET_HANDLE)
                .getUnclippedBoundsInRoot()
                .top.value,
            1f,
        )
    }
}

/** The rows of the results: grey rows while a search runs, the Pubky mark, and what is missing said after the rows. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class SearchRowsTest {
    @get:Rule
    val compose = createComposeRule()

    private var state by mutableStateOf(SearchState())
    private var fontScale by mutableStateOf(1f)
    private var layoutDirection by mutableStateOf(LayoutDirection.Ltr)

    private fun show(
        shown: SearchState,
        scale: Float = 1f,
        direction: LayoutDirection = LayoutDirection.Ltr,
        actions: SearchActions = SearchActions(onOpenSaved = {}),
    ) {
        state = shown
        fontScale = scale
        layoutDirection = direction
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalLayoutDirection provides layoutDirection,
            ) {
                PubkyMapsTheme {
                    SearchList(
                        state,
                        recents = emptyList(),
                        userLocation = null,
                        actions = actions,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private val running = listed.copy(results = emptyList(), resultsQuery = "", photon = SourceState.Loading, pinakes = SourceState.Loading)

    @Test
    fun aRunningSearchShowsGreyRowsThatSayLoadingOnceAndGiveWayToTheResults() {
        show(running)
        assertEquals(1, compose.onAllNodes(hasContentDescription(LOADING)).fetchSemanticsNodes().size)
        state = listed
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(hasContentDescription(LOADING)).fetchSemanticsNodes().size)
        compose.onNodeWithText("Kunsthaus").assertIsDisplayed()
    }

    /** Results already listed stay while the next text is asked: no grey rows over them. */
    @Test
    fun resultsStayWhileTheNextSearchRuns() {
        show(listed.copy(query = "kunsthaus z", photon = SourceState.Loading))
        compose.onNodeWithText("Kunsthaus").assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasContentDescription(LOADING)).fetchSemanticsNodes().size)
    }

    @Test
    fun aPlaceOnPubkyHasItsMarkWhichTalkBackReadsWithTheRow() {
        show(listed)
        val row = compose.onNode(hasText("Kunsthaus") and hasClickAction()).fetchSemanticsNode()
        assertEquals(listOf("On Pubky"), row.config.getOrNull(SemanticsProperties.ContentDescription))
        val other = compose.onNode(hasText("Kunsthaus Shop") and hasClickAction()).fetchSemanticsNode()
        assertFalse(SemanticsProperties.ContentDescription in other.config)
    }

    /** The lines each tile's word takes: at most one for each of its words, so none is broken in two. */
    private fun assertNoWordIsBroken(at: String) {
        val labels = SEARCH_GRID.map { it.label } + listOf("Overnight", "Events", "Bookmarks", "Nature")
        for (label in labels) {
            val layouts = mutableListOf<TextLayoutResult>()
            val text = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            text.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            assertTrue("$label at $at", layouts.single().lineCount <= label.split(" ").size)
        }
    }

    /** Android's font sizes, from the normal one to the largest. */
    private val fontSteps = listOf(1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)

    private fun columns(): Int {
        val tops = SEARCH_GRID.map { compose.onNode(hasText(it.label) and hasClickAction()).getUnclippedBoundsInRoot().top }
        return tops.count { it == tops.first() }
    }

    /** A phone 412 dp wide: four tiles in a row while "Supermarkets" fits a quarter of the width, then two; no word broken at any font size. */
    @Test
    fun atEveryFontSizeNoWordOfTheGridIsBroken() {
        show(SearchState(mode = SearchMode.Editing))
        val columnsAt =
            fontSteps.associateWith { step ->
                fontScale = step
                compose.waitForIdle()
                assertNoWordIsBroken(at = "$step on 412 dp")
                columns()
            }
        assertEquals(4, columnsAt.getValue(1f))
        assertEquals(2, columnsAt.getValue(2f))
        // Fewer as the font grows, never more.
        assertEquals(columnsAt.values.toList(), columnsAt.values.sortedDescending())
    }

    /** A small phone, 360 dp wide: still four tiles in a row at the normal font, and no word broken at any size. */
    @Test
    @Config(sdk = [36], qualifiers = "w360dp-h640dp-notnight-mdpi")
    fun onASmallPhoneTheGridHasFourTilesInARowAndNoWordIsBrokenAtAnyFontSize() {
        show(SearchState(mode = SearchMode.Editing))
        assertEquals(4, columns())
        for (step in fontSteps) {
            fontScale = step
            compose.waitForIdle()
            assertNoWordIsBroken(at = "$step on 360 dp")
        }
    }

    /** A 280 dp split-screen phone: no word of the grid (including Overnight, Events, Bookmarks) is broken at 1x or 200 % font. */
    @Test
    @Config(sdk = [36], qualifiers = "w280dp-h640dp-notnight-mdpi")
    fun onASplitPhoneNoWordOfTheGridIsBrokenAtNormalOrLargeFont() {
        show(SearchState(mode = SearchMode.Editing))
        assertNoWordIsBroken(at = "1x on 280 dp")
        fontScale = 2f
        compose.waitForIdle()
        assertNoWordIsBroken(at = "2x on 280 dp")
    }

    /** In right-to-left layouts the third row places Overnight on the right, then Events, then Bookmarks leftward. */
    @Test
    fun inRightToLeftLayoutsTheGridOrdersThirdRowTilesFromRightToLeft() {
        show(SearchState(mode = SearchMode.Editing), direction = LayoutDirection.Rtl)
        val overnight = compose.onNode(hasText("Overnight") and hasClickAction()).getUnclippedBoundsInRoot()
        val events = compose.onNode(hasText("Events") and hasClickAction()).getUnclippedBoundsInRoot()
        val bookmarks = compose.onNode(hasText("Bookmarks") and hasClickAction()).getUnclippedBoundsInRoot()
        assertEquals(overnight.top, events.top)
        assertEquals(overnight.top, bookmarks.top)
        assertTrue("Overnight $overnight should sit right of Events $events", overnight.left > events.right)
        assertTrue("Events $events should sit right of Bookmarks $bookmarks", events.left > bookmarks.right)
    }

    @Test
    fun whatIsMissingIsSaidOnceAfterTheResults() {
        show(listed.copy(pinakes = SourceState.Unreachable))
        val tree = compose.onRoot(useUnmergedTree = true).printToString()
        val order = listOf("Kunsthaus", "Kunsthaus Shop", "Pubky places are not answering").map { tree.indexOf("'[$it]'") }
        assertTrue("$order in $tree", order.all { it >= 0 } && order == order.sorted())
    }

    /** Where the longest word does not fit a quarter of the width the grid is two tiles wide: at the largest font no word is broken in two. */
    @Test
    fun atALargeFontTheGridIsTwoTilesWideAndNoWordIsBroken() {
        show(SearchState(mode = SearchMode.Editing), scale = 2f)
        val tiles = SEARCH_GRID.take(4).map { compose.onNode(hasText(it.label) and hasClickAction()).getUnclippedBoundsInRoot() }
        assertEquals(tiles[0].top, tiles[1].top)
        assertTrue(tiles[2].top > tiles[0].top)
        assertEquals(tiles[0].left, tiles[2].left)
        for (kind in SEARCH_GRID) {
            val layouts = mutableListOf<TextLayoutResult>()
            val text = compose.onNodeWithText(kind.label, useUnmergedTree = true).fetchSemanticsNode()
            text.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            // At most a line for each word: "Petrol stations" may take two, "Supermarkets" one.
            assertTrue(kind.label, layouts.single().lineCount <= kind.label.split(" ").size)
        }
    }

    /**
     * With the keyboard open on a 1080x2400 420 dpi phone (the list spans y = 294..1517 px = 1223 px),
     * both recent searches (text and place) are shown whole without scrolling.
     */
    @Test
    @Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-420dpi")
    fun withKeyboardOpenAt420DpiBothRecentSearchesAreShownWhole() {
        val recentText = RecentSearch("47.37,8.54")
        val recentPlace = RecentSearch("kunsthaus", searchPlace("Kunsthaus", 1, "Museum"))
        var listBottomPx = 0f
        compose.setContent {
            val density = LocalDensity.current
            val widthDp = with(density) { 1080.toDp() }
            val heightDp = with(density) { (1517 - 294).toDp() }
            listBottomPx = with(density) { heightDp.toPx() }
            PubkyMapsTheme {
                SearchList(
                    SearchState(mode = SearchMode.Editing),
                    recents = listOf(recentText, recentPlace),
                    userLocation = GeoPoint(47.3779, 8.5403),
                    actions = SearchActions(onOpenSaved = {}),
                    modifier = Modifier.width(widthDp).height(heightDp),
                )
            }
        }
        compose.waitForIdle()
        val textNode = compose.onNode(hasText("47.37,8.54") and hasClickAction())
        val placeNode = compose.onNode(hasText("Kunsthaus") and hasClickAction())
        textNode.assertIsDisplayed()
        placeNode.assertIsDisplayed()
        val textBounds = textNode.fetchSemanticsNode().boundsInRoot
        val placeBounds = placeNode.fetchSemanticsNode().boundsInRoot
        assertTrue("text recent clipped ($textBounds vs bottom=$listBottomPx)", textBounds.bottom <= listBottomPx + 0.5f)
        assertTrue("place recent clipped ($placeBounds vs bottom=$listBottomPx)", placeBounds.bottom <= listBottomPx + 0.5f)
        // Verify unclipped layout bounds too so partial visibility doesn't pass.
        val unclippedPlace = placeNode.getUnclippedBoundsInRoot()
        val maxBottomDp = with(compose.density) { listBottomPx.toDp() }
        assertTrue("place recent unclipped bottom ${unclippedPlace.bottom} > $maxBottomDp", unclippedPlace.bottom <= maxBottomDp)
    }
}
