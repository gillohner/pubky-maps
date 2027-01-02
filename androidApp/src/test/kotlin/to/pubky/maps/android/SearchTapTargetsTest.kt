package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import org.junit.Assert.assertEquals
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
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SEARCH_GRID
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SHEET_HANDLE

/**
 * How many things take a tap on the search screens of a phone, counted as [MapChromeTest] counts the
 * idle map: enabled nodes with a click action in the merged tree (what a finger and TalkBack reach),
 * each named by its first text. The fixture is the screenshots': five recent searches, five results
 * for "kunsthaus".
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class SearchTapTargetsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun place(
        name: String,
        id: Long,
        category: String,
        lat: Double = 47.3702,
    ) = PlaceRef(
        uri = OsmId(OsmType.Node, id).url,
        name = name,
        point = GeoPoint(lat, 8.5479),
        osm = OsmId(OsmType.Node, id),
        source = PlaceSource.Photon,
        zoom = 17.0,
        address = "Heimplatz 1, 8001 Zürich",
        category = category,
    )

    private val results =
        listOf(
            SearchResult(place("Kunsthaus", 1, "Museum"), photonRank = 0, pinakesRank = 0, kind = PlaceKind.Culture),
            SearchResult(place("Kunsthaus", 2, "Tram stop"), photonRank = 1, kind = PlaceKind.Transit),
            SearchResult(place("Kunsthaus", 3, "Bus stop"), photonRank = 2, kind = PlaceKind.Transit),
            SearchResult(place("Kunsthaus Zürich Shop", 4, "Bookshop"), photonRank = 3, kind = PlaceKind.Shop),
            SearchResult(place("Kunsthaus Aarau", 5, "Museum"), photonRank = 4, kind = PlaceKind.Culture),
        )

    private val recents =
        listOf(
            RecentSearch("conditorei schober", place("Conditorei Schober", 6, "Café")),
            RecentSearch("zoo"),
            RecentSearch("uetliberg", place("Uetliberg", 7, "Peak")),
            RecentSearch("47.37, 8.54"),
            RecentSearch("bahnhofstrasse 1"),
        )

    private var state by mutableStateOf(SearchState())

    private fun show(shown: SearchState) {
        state = shown
        compose.setContent {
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
                    search =
                        MapSearch(
                            state,
                            recents,
                            userLocation = GeoPoint(47.3779, 8.5403),
                            actions = SearchActions(onOpenSaved = {}, onRemoveRecent = {}),
                        ),
                ) { Box(Modifier.fillMaxSize().background(Color.Gray)) }
            }
        }
        compose.waitForIdle()
    }

    private fun tapTargets(): List<String> =
        compose
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and isEnabled())
            .fetchSemanticsNodes()
            .map { node ->
                val config = node.config
                config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
                    ?: config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
                    ?: "?"
            }

    private val typed =
        SearchState(
            mode = SearchMode.Results,
            query = "kunsthaus",
            resultsQuery = "kunsthaus",
            results = results,
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
        )

    private val results5 = listOf("Kunsthaus", "Kunsthaus", "Kunsthaus", "Kunsthaus Zürich Shop", "Kunsthaus Aarau")

    /**
     * The search page: Back, the field, the grid's 8 kinds plus Overnight, Events and Bookmarks,
     * and the 5 recent searches. Before the redesign 10: without the grid, and with the map's
     * credits chip and My location still in reach under the page, which covers them.
     */
    @Test
    fun theSearchPageHasSeventeenTapTargetsAndNoneOfTheMapUnderIt() {
        show(SearchState(mode = SearchMode.Editing))
        assertEquals(
            listOf("Back", "Search") + SEARCH_GRID.map { it.label } +
                listOf(
                    "Overnight",
                    "Events",
                    "Bookmarks",
                    "Nature",
                    "Conditorei Schober",
                    "zoo",
                    "Uetliberg",
                    "47.37, 8.54",
                    "bahnhofstrasse 1",
                ),
            tapTargets(),
        )
    }

    /** Without [SearchActions.onOpenSaved], the Bookmarks tile is omitted while Overnight and Events keep their targets. */
    @Test
    fun theSearchPageWithoutSavedOmitsBookmarksTile() {
        state = SearchState(mode = SearchMode.Editing)
        compose.setContent {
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
                    search =
                        MapSearch(
                            state,
                            recents,
                            userLocation = GeoPoint(47.3779, 8.5403),
                            actions = SearchActions(onOpenSaved = null, onRemoveRecent = {}),
                        ),
                ) { Box(Modifier.fillMaxSize().background(Color.Gray)) }
            }
        }
        compose.waitForIdle()
        assertEquals(
            listOf("Back", "Search") + SEARCH_GRID.map { it.label } +
                listOf("Overnight", "Events", "Nature", "Conditorei Schober", "zoo", "Uetliberg", "47.37, 8.54", "bahnhofstrasse 1"),
            tapTargets(),
        )
    }

    /** The results over the map, their sheet at half: 11, as before the redesign (the sheet's handle, 5 rows, 5 controls). */
    @Test
    fun theResultsOverTheMapHaveElevenTapTargets() {
        show(typed)
        assertEquals(
            (
                listOf("Back", "Search", "Clear search", SHEET_HANDLE) + results5 +
                    listOf("©\u00A0OpenMapTiles ©\u00A0OpenStreetMap", "Show my location")
            ).sorted(),
            tapTargets().sorted(),
        )
    }

    /** The results sheet at its lowest stop shows one result: its handle and that row are all a finger reaches in it. */
    @Test
    fun theResultsSheetAtItsLowestStopHasTwoTapTargets() {
        show(typed)
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE).fetchSemanticsNode()
        val collapse = handle.config[SemanticsActions.CustomActions].single { it.label == "Collapse" }
        compose.runOnUiThread { collapse.action() }
        compose.waitForIdle()
        val inSheet =
            compose
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and isEnabled() and
                        hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Search results")),
                ).fetchSemanticsNodes()
                .filter { it.boundsInRoot.height > 1f }
        assertEquals(2, inSheet.size)
    }
}
