package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapRegionsUi
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.SEARCH_RESULTS
import to.pubky.maps.map.StartSearch
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchBar
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * At Android's largest font size (200 %) on narrow and split-screen phones, [SearchBar] hints such
 * as `"Choose destination"` and `"Search offline"` wrap cleanly instead of clipping mid-character,
 * and `MapScreen` measures the grown bar so notices and the results sheet stay below it.
 * Native graphics, so text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class SearchBarLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun assertHintShownWhole(hint: String) {
        val nodes = compose.onAllNodesWithText(hint, useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("'$hint' is not displayed", nodes.isNotEmpty())
        nodes.forEach { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            assertFalse(
                "'$hint' is cut off (didOverflowHeight=${layout.didOverflowHeight}, lines=${layout.lineCount})",
                layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized),
            )
            for (line in 0 until layout.lineCount) {
                assertTrue(
                    "'$hint' line $line (${layout.getLineRight(line)}) exceeds box width (${layout.size.width})",
                    layout.getLineRight(line) <= layout.size.width + 1f,
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp")
    fun chooseDestinationHintWrapsWithoutClippingAtLargeFontOnNarrowPhone() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    PlaceholderMap(
                        startSearch =
                            StartSearch(
                                search =
                                    MapSearch(
                                        state = SearchState(mode = SearchMode.Editing),
                                        recents = emptyList(),
                                        userLocation = null,
                                        actions = SearchActions(),
                                    ),
                                hint = "Choose destination",
                            ),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertHintShownWhole("Choose destination")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun searchOfflineHintWrapsAndStaysAboveMapNoticeAtLargeFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    PlaceholderMap(
                        controls = MapControlsUi(connected = false),
                        regions =
                            MapRegionsUi(
                                offlineMode = true,
                                notice = RegionNotice.Download("zurich", "Zürich", 180_000_000),
                            ),
                        search =
                            MapSearch(
                                state = SearchState(mode = SearchMode.Idle),
                                recents = emptyList(),
                                userLocation = null,
                                actions = SearchActions(),
                            ),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertHintShownWhole("Search offline")
        val hintBounds = compose.onNodeWithText("Search offline").getUnclippedBoundsInRoot()
        assertTrue("Expected wrapped hint taller than 56 dp, got $hintBounds", (hintBounds.bottom - hintBounds.top) > 56.dp)
        val noticeBounds = compose.onNodeWithText("Download Zürich", substring = true).getUnclippedBoundsInRoot()
        assertTrue(
            "Region notice ($noticeBounds) must stay below SearchBar ($hintBounds)",
            noticeBounds.top >= hintBounds.bottom + 4.dp,
        )
    }

    @Test
    @Config(qualifiers = "w260dp-h640dp")
    fun fullResultsSheetClearsGrownSearchBarAtLargeFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    PlaceholderMap(
                        controls = MapControlsUi(connected = false),
                        regions = MapRegionsUi(offlineMode = true),
                        search =
                            MapSearch(
                                state =
                                    SearchState(
                                        mode = SearchMode.Results,
                                        query = "",
                                        resultsQuery = "cafe",
                                        results =
                                            (1..10).map { n ->
                                                SearchResult(
                                                    PlaceRef(
                                                        uri = "https://www.openstreetmap.org/node/$n",
                                                        name = "Café $n",
                                                        point = GeoPoint(47.37 + n * 0.001, 8.54),
                                                        osm = null,
                                                        source = PlaceSource.Photon,
                                                        category = "Café",
                                                    ),
                                                    kind = PlaceKind.Cafe,
                                                )
                                            },
                                    ),
                                recents = emptyList(),
                                userLocation = null,
                                actions = SearchActions(),
                            ),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertHintShownWhole("Search offline")
        val hintBounds = compose.onNodeWithText("Search offline").getUnclippedBoundsInRoot()
        assertTrue("Expected wrapped hint taller than 56 dp, got $hintBounds", (hintBounds.bottom - hintBounds.top) > 56.dp)
        compose.sheetHandle(HALF_OPEN).performClick()
        compose.waitForIdle()
        val sheetBounds =
            compose
                .onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, SEARCH_RESULTS))
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Full results sheet ($sheetBounds) must stay below grown SearchBar ($hintBounds)",
            sheetBounds.top >= hintBounds.bottom + 4.dp,
        )
    }

    @Test
    fun searchBarKeepsStandardHeightAtNormalFont() {
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.width(412.dp)) {
                    SearchBar(
                        state = SearchState(mode = SearchMode.Idle),
                        actions = SearchActions(),
                        modifier = Modifier.testTag("bar"),
                        hint = "Search offline",
                    )
                }
            }
        }
        compose.waitForIdle()
        val bar = compose.onNodeWithTag("bar").getUnclippedBoundsInRoot()
        assertEquals(56f, (bar.bottom - bar.top).value, 0.5f)
    }

    @Test
    fun typingReplacesWrappedHintAndClearingRestoresIt() {
        var state by mutableStateOf(SearchState(mode = SearchMode.Editing))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.width(280.dp)) {
                        SearchBar(
                            state = state,
                            actions =
                                SearchActions(
                                    onQueryChange = { q -> state = state.copy(query = q) },
                                    onClearQuery = { state = state.copy(query = "", textSetBySearch = state.textSetBySearch + 1) },
                                ),
                            hint = "Choose destination",
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        assertHintShownWhole("Choose destination")
        compose.onNodeWithContentDescription("Choose destination").performTextInput("Kunsthaus")
        compose.waitForIdle()
        assertEquals("Kunsthaus", state.query)
        compose.onNodeWithText("Choose destination").assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.waitForIdle()
        assertHintShownWhole("Choose destination")
    }
}
