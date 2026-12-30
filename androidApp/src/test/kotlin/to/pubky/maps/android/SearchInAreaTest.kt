package to.pubky.maps.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasNoClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme

/** The results in this area come first, without a title, then "Elsewhere", a heading TalkBack can jump to; the chips pick a scope. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class SearchInAreaTest {
    @get:Rule
    val compose = createComposeRule()

    private fun cafe(
        name: String,
        id: Long,
        inView: Boolean?,
    ) = SearchResult(
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/$id",
            name = name,
            point = GeoPoint(47.3725, 8.544),
            osm = OsmId(OsmType.Node, id),
            source = PlaceSource.Photon,
            category = "Café",
        ),
        photonRank = 0,
        inView = inView,
    )

    private val picked = ArrayList<String>()
    private val scopes = ArrayList<SearchScope>()
    private var zoomIns = 0
    private var expectedHeaderColor = Color.Unspecified
    private var expectedHeaderStyle = TextStyle.Default

    private fun show(
        results: List<SearchResult>,
        scope: SearchScope = SearchScope.AreaFirst,
        viewKnown: Boolean = true,
        // Being typed, and no kind of place: "cafe" lists This area by default.
        query: String = "caf",
        elsewhereLeftOut: Boolean = false,
        mapTooFarForMarks: Boolean = false,
        mode: SearchMode = SearchMode.Editing,
        onZoomInForMarks: (() -> Unit)? = { zoomIns++ },
    ) {
        val state =
            SearchState(
                mode = mode,
                query = query,
                resultsQuery = query,
                results = results,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                scope = scope,
                resultsViewKnown = viewKnown,
                elsewhereLeftOut = elsewhereLeftOut,
                mapTooFarForMarks = mapTooFarForMarks,
            )
        compose.setContent {
            PubkyMapsTheme {
                expectedHeaderColor = MaterialTheme.colorScheme.primary
                expectedHeaderStyle = MaterialTheme.typography.titleSmall
                SearchList(
                    state,
                    recents = emptyList(),
                    userLocation = null,
                    actions =
                        SearchActions(
                            onSelect = { picked += it.place.title },
                            onScopeChange = { scopes += it },
                            onZoomInForMarks = onZoomInForMarks,
                        ),
                )
            }
        }
    }

    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    @Test
    fun theAreasResultsComeFirstWithoutATitleThenElsewhere() {
        show(listOf(cafe("Café Yucca", 1, inView = true), cafe("Cafe Neumärt", 2, inView = false)))
        // The first row is a result: no title over the places in view.
        compose.onNodeWithText("In this area").assertDoesNotExist()
        compose.onNodeWithText("Elsewhere").assert(heading)
        val tree = compose.onRoot(useUnmergedTree = true).printToString()
        val order = listOf("Café Yucca", "Elsewhere", "Cafe Neumärt").map { tree.indexOf("'[$it]'") }
        assertTrue("$order in $tree", order.all { it >= 0 } && order == order.sorted())
        compose.onNodeWithText("Cafe Neumärt").performClick()
        assertEquals(listOf("Cafe Neumärt"), picked)
    }

    @Test
    fun elsewhereUsesTheListPagesSectionHeader() {
        show(listOf(cafe("Café Yucca", 1, inView = true), cafe("Cafe Neumärt", 2, inView = false)))
        val node = compose.onNodeWithText("Elsewhere")
        node.assert(heading)
        val layouts = mutableListOf<TextLayoutResult>()
        node
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        val style = layouts.single().layoutInput.style
        assertEquals(expectedHeaderColor, style.color)
        assertEquals(expectedHeaderStyle.fontSize, style.fontSize)
        assertEquals(expectedHeaderStyle.fontWeight, style.fontWeight)
        val aboveBottom = compose.onNode(hasText("Café Yucca") and hasClickAction()).getUnclippedBoundsInRoot().bottom
        val titleBounds = node.getUnclippedBoundsInRoot()
        val belowTop = compose.onNode(hasText("Cafe Neumärt") and hasClickAction()).getUnclippedBoundsInRoot().top
        assertEquals(24.dp.value, (titleBounds.top - aboveBottom).value, 1f)
        assertEquals(8.dp.value, (belowTop - titleBounds.bottom).value, 1f)
    }

    @Test
    fun aListWhollyInViewHasNoTitles() = assertNoTitles(inView = true)

    @Test
    fun aListSearchedWithoutAViewHasNoTitles() = assertNoTitles(inView = null)

    private fun assertNoTitles(inView: Boolean?) {
        show(listOf(cafe("Café Yucca", 1, inView), cafe("Café Zähringer", 2, inView)))
        compose.onNodeWithText("Café Zähringer").assertExists()
        compose.onNodeWithText("In this area").assertDoesNotExist()
        compose.onNodeWithText("Elsewhere").assertDoesNotExist()
    }

    @Test
    fun theChipsPickAScope() {
        show(listOf(cafe("Café Yucca", 1, inView = true), cafe("Cafe Neumärt", 2, inView = false)))
        compose.onNodeWithText("This area").assertIsNotSelected().performClick()
        compose.onNodeWithText("Everywhere").assertIsNotSelected().performClick()
        assertEquals(listOf(SearchScope.ThisArea, SearchScope.Everywhere), scopes)
        // Over the list's first result.
        val tree = compose.onRoot(useUnmergedTree = true).printToString()
        assertTrue(tree, tree.indexOf("'[Everywhere]'") in 0 until tree.indexOf("'[Café Yucca]'"))
    }

    @Test
    fun thePickedChipUndoesItsPick() {
        show(listOf(cafe("Café Yucca", 1, inView = true)), scope = SearchScope.ThisArea)
        compose.onNodeWithText("This area").assertIsSelected().performClick()
        assertEquals(listOf(SearchScope.AreaFirst), scopes)
    }

    @Test
    fun everywhereIsOneListWithoutTitles() {
        show(listOf(cafe("Cafe Neumärt", 2, inView = false), cafe("Café Yucca", 1, inView = true)), scope = SearchScope.Everywhere)
        compose.onNodeWithText("Everywhere").assertIsSelected()
        compose.onNodeWithText("In this area").assertDoesNotExist()
        compose.onNodeWithText("Elsewhere").assertDoesNotExist()
    }

    @Test
    fun nothingInTheAreaSaysSoUnderTheChips() {
        show(emptyList(), scope = SearchScope.ThisArea, query = "cafe odeon")
        compose.onNodeWithText("This area").assertIsSelected()
        compose.onNodeWithText("Nothing in this area matches “cafe odeon”").assertExists()
    }

    @Test
    fun aKindOfPlaceWithNothingListedSaysTheMapMarksThem() {
        // The map marks the cafés of its tiles in view (CategoryPins): "nothing in this area" would deny them.
        show(emptyList(), scope = SearchScope.ThisArea, query = "cafe")
        compose.onNodeWithText("This area").assertIsSelected()
        compose.onNodeWithText("Nothing to list for “cafe”: the map marks any in view").assertExists()
    }

    @Test
    fun aKindOfPlaceWithNothingListedFurtherOutSaysToZoomIn() {
        // At a city's zoom the base map's tiles hold almost no cafés, so the map marks none.
        show(emptyList(), scope = SearchScope.ThisArea, query = "cafe", mapTooFarForMarks = true)
        compose.onNodeWithText("Nothing to list for “cafe”: zoom in to see any on the map").assertExists()
        compose.onNodeWithText("Nothing to list for “cafe”: the map marks any in view").assertDoesNotExist()
    }

    @Test
    fun theLineItselfIsTheZoomInButtonOnEmptyFarCategoryResults() {
        show(emptyList(), scope = SearchScope.ThisArea, query = "cafe", mapTooFarForMarks = true, mode = SearchMode.Results)
        // One row only: no second "Zoom in" row repeating the line.
        compose.onNodeWithText("Zoom in").assertDoesNotExist()
        val zoomLine = compose.onNodeWithText("Nothing to list for “cafe”: zoom in to see any on the map")
        zoomLine.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        zoomLine.assert(hasClickAction())
        zoomLine.assert(
            SemanticsMatcher("onClickLabel is Zoom in") {
                it.config[SemanticsActions.OnClick].label == "Zoom in"
            },
        )
        val bounds = zoomLine.getUnclippedBoundsInRoot()
        assertTrue("$bounds", bounds.bottom - bounds.top >= 48.dp)
        zoomLine.performClick()
        assertEquals(1, zoomIns)
    }

    @Test
    fun noZoomInOnTheSearchPage() {
        // The phone's search page covers the map: the zoom would not be seen.
        show(emptyList(), scope = SearchScope.ThisArea, query = "cafe", mapTooFarForMarks = true)
        compose.onNodeWithText("Zoom in").assertDoesNotExist()
        compose.onNodeWithText("Nothing to list for “cafe”: zoom in to see any on the map").assert(hasNoClickAction())
    }

    @Test
    fun noZoomInWhenTheMapIsCloseEnough() {
        show(emptyList(), scope = SearchScope.ThisArea, query = "cafe", mode = SearchMode.Results)
        compose.onNodeWithText("Nothing to list for “cafe”: the map marks any in view").assert(hasNoClickAction())
        compose.onNodeWithText("Zoom in").assertDoesNotExist()
    }

    @Test
    fun noZoomInButtonWhenTheMapCannotDrawMarks() {
        show(
            emptyList(),
            scope = SearchScope.ThisArea,
            query = "cafe",
            mapTooFarForMarks = true,
            mode = SearchMode.Results,
            onZoomInForMarks = null,
        )
        compose.onNodeWithText("Nothing to list for “cafe”: zoom in to see any on the map").assert(hasNoClickAction())
        compose.onNodeWithText("Zoom in").assertDoesNotExist()
    }

    @Test
    fun statusLineIsPoliteLiveRegionOnResultsAndKeepsItAfterZoomIn() {
        val initial =
            SearchState(
                mode = SearchMode.Results,
                query = "cafe",
                resultsQuery = "cafe",
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                scope = SearchScope.ThisArea,
                resultsViewKnown = true,
                mapTooFarForMarks = true,
            )
        var state by mutableStateOf(initial)
        compose.setContent {
            PubkyMapsTheme {
                SearchList(
                    state,
                    recents = emptyList(),
                    userLocation = null,
                    actions = SearchActions(onZoomInForMarks = { zoomIns++ }),
                )
            }
        }
        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        val zoomLine = compose.onNodeWithText("Nothing to list for “cafe”: zoom in to see any on the map")
        zoomLine.assert(polite)
        val zoomNodeId = zoomLine.fetchSemanticsNode().id
        zoomLine.performClick()
        assertEquals(1, zoomIns)

        state = state.copy(mapTooFarForMarks = false)
        compose.waitForIdle()
        val marksLine =
            compose
                .onNodeWithText("Nothing to list for “cafe”: the map marks any in view")
                .assert(polite)
                .assert(hasNoClickAction())
        assertEquals(zoomNodeId, marksLine.fetchSemanticsNode().id)

        state =
            state.copy(
                query = "cafe odeon",
                resultsQuery = "cafe odeon",
                photon = SourceState.Unreachable,
                pinakes = SourceState.Unreachable,
            )
        compose.waitForIdle()
        compose
            .onNodeWithText("Search is offline. Check the server lists in Settings.")
            .assert(polite)
            .assert(hasNoClickAction())
    }

    @Test
    fun statusLineIsNotALiveRegionWhileTypingOrOnRecentSearches() {
        val initial =
            SearchState(
                mode = SearchMode.Editing,
                query = "cafe",
                resultsQuery = "cafe",
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                scope = SearchScope.ThisArea,
                resultsViewKnown = true,
                mapTooFarForMarks = true,
            )
        var state by mutableStateOf(initial)
        compose.setContent {
            PubkyMapsTheme {
                SearchList(
                    state,
                    recents = listOf(RecentSearch("4711")),
                    userLocation = null,
                    actions = SearchActions(onZoomInForMarks = { zoomIns++ }),
                )
            }
        }
        val notLive = SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion)
        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.onNodeWithText("Nothing to list for “cafe”: zoom in to see any on the map").assert(notLive)

        state = state.copy(query = "cafe odeon", resultsQuery = "cafe odeon", mapTooFarForMarks = false)
        compose.waitForIdle()
        compose.onNodeWithText("Nothing in this area matches “cafe odeon”").assert(notLive)

        // Submitting on the wide panel turns the same line into a polite live region on Results.
        state = state.copy(mode = SearchMode.Results)
        compose.waitForIdle()
        compose.onNodeWithText("Nothing in this area matches “cafe odeon”").assert(polite)

        state =
            SearchState(
                mode = SearchMode.Editing,
                query = "47",
                waitsForSearch = true,
            )
        compose.waitForIdle()
        compose.onNodeWithText("4711").assertExists()
        compose.onNodeWithText("Press Search to look up “47”").assert(notLive)

        state =
            SearchState(
                mode = SearchMode.Results,
                query = "47",
                waitsForSearch = true,
            )
        compose.waitForIdle()
        compose.onNodeWithText("4711").assertExists()
        compose.onNodeWithText("Press Search to look up “47”").assert(notLive)
    }

    @Test
    fun aKindOfPlaceListsThisAreaWithItsChipPicked() {
        // "cafe" left the cafés elsewhere out: This area shows picked, and its tap lists both.
        show(listOf(cafe("Café Yucca", 1, inView = true)), query = "cafe", elsewhereLeftOut = true)
        compose.onNodeWithText("Café Yucca").assertExists()
        compose.onNodeWithText("In this area").assertDoesNotExist()
        compose.onNodeWithText("This area").assertIsSelected().performClick()
        compose.onNodeWithText("Everywhere").assertIsNotSelected()
        assertEquals(listOf(SearchScope.AreaFirst), scopes)
    }

    @Test
    fun noChipsWhenEveryResultIsInView() {
        show(listOf(cafe("Café Yucca", 1, inView = true), cafe("Café Zähringer", 2, inView = true)))
        compose.onNodeWithText("This area").assertDoesNotExist()
    }

    @Test
    fun noChipsWithoutAKnownView() {
        show(listOf(cafe("Café Yucca", 1, inView = null)), viewKnown = false)
        compose.onNodeWithText("Everywhere").assertDoesNotExist()
    }
}
