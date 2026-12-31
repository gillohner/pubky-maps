package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapChromeState
import to.pubky.maps.map.MapDataUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapSearch
import to.pubky.maps.place.CellRegionLookup
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForagingRating
import to.pubky.maps.place.ForagingRegion
import to.pubky.maps.place.ForagingSpecies
import to.pubky.maps.place.ForestType
import to.pubky.maps.place.SpeciesForecast
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.time.Instant

/**
 * Attribution rows in **Map data** and **Foraging forecast** move their trailing link icon under
 * the text when a word cannot fit beside it at 200 % font on a 280 dp split screen, keeping it
 * beside the text on a 412 dp phone and at normal font.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w280dp-h915dp-notnight-mdpi")
@OptIn(ExperimentalRoborazziApi::class)
class MapAttributionLargeFontTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun assertWordsWhole(vararg texts: String) {
        for (target in texts) {
            val node = compose.onNodeWithText(target, useUnmergedTree = true).fetchSemanticsNode()
            val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: continue
            val results = mutableListOf<TextLayoutResult>()
            action(results)
            val layout = results.firstOrNull() ?: continue
            val text = layout.layoutInput.text.text
            for (line in 0 until layout.lineCount - 1) {
                val end = layout.getLineEnd(line)
                if (end <= 0) continue
                val atBreak = text[end - 1].isWhitespace() || text[end - 1] == '-' || (end < text.length && text[end].isWhitespace())
                assertTrue("\"$text\" broke mid-word after \"${text.substring(0, end)}\"", atBreak)
            }
        }
    }

    private fun showMapData(
        fontScale: Float,
        rtl: Boolean = false,
    ) {
        val map =
            ServerDefaults.lists
                .mapStyles(darkTheme = false)
                .first()
                .attribution
        RuntimeEnvironment.setFontScale(fontScale)
        compose.setContent {
            val density = LocalDensity.current
            val direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides direction,
            ) {
                PubkyMapsTheme {
                    PlaceholderMap(
                        search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                        layers = MapLayersUi(MapLayerChoice.atStart()),
                        mapData = MapDataUi(map = map),
                        chrome = MapChromeState(),
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Map data", substring = true).performClick()
        compose.waitForIdle()
    }

    private fun showForagingWithOsmCredit(
        fontScale: Float,
        rtl: Boolean = false,
    ) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.setContent {
            val density = LocalDensity.current
            val direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides direction,
            ) {
                PubkyMapsTheme {
                    Box(Modifier.fillMaxSize()) {
                        PlaceholderMap(
                            foragingCell =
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
                                ),
                            foragingForest =
                                ForagingForest(
                                    osm = OsmId(OsmType.Relation, 77094),
                                    lat = 47.3803291,
                                    lon = 8.5841496,
                                    name = "Zürichberg",
                                    leafType = ForestType.Broadleaved,
                                ),
                            foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                            foragingNow = Instant.parse("2026-09-15T10:00:00Z"),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun mapDataLargeFontSplitPhoneKeepsAttributionWordsWholeAndStacksLinkIcon() {
        showMapData(fontScale = 2f)
        captureScreenRoboImage("screenshots/map-data-large-font-splitphone-light.png")
        assertWordsWhole("OpenFreeMap", "© OpenMapTiles", "© OpenStreetMap contributors", "Report a map error")

        val rowBounds = compose.onNodeWithText("© OpenStreetMap contributors").getUnclippedBoundsInRoot()
        val hostBounds = compose.onAllNodesWithText("www.openstreetmap.org", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        assertTrue(
            "expected trailing link icon stacked below host on 280 dp 2f: row $rowBounds, host $hostBounds",
            rowBounds.bottom - hostBounds.bottom >= 24.dp,
        )
        val semantics = compose.onNodeWithText("© OpenStreetMap contributors").fetchSemanticsNode().config
        assertEquals(Role.Button, semantics.getOrNull(SemanticsProperties.Role))
        assertEquals("Open", semantics.getOrNull(SemanticsActions.OnClick)?.label)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-night-mdpi")
    fun mapDataLargeFontSplitPhoneDark() {
        showMapData(fontScale = 2f)
        captureScreenRoboImage("screenshots/map-data-large-font-splitphone-dark.png")
        assertWordsWhole("OpenFreeMap", "© OpenMapTiles", "© OpenStreetMap contributors", "Report a map error")
    }

    @Test
    fun mapDataLargeFontSplitPhoneRtlStacksLinkIconAtStartEdge() {
        showMapData(fontScale = 2f, rtl = true)
        assertWordsWhole("OpenFreeMap", "© OpenMapTiles", "© OpenStreetMap contributors", "Report a map error")

        val rowBounds = compose.onNodeWithText("© OpenStreetMap contributors").getUnclippedBoundsInRoot()
        val hostBounds = compose.onAllNodesWithText("www.openstreetmap.org", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        assertTrue(
            "expected trailing link icon stacked below host in RTL on 280 dp 2f: row $rowBounds, host $hostBounds",
            rowBounds.bottom - hostBounds.bottom >= 24.dp,
        )
        assertTrue(
            "expected host aligned to right start edge in RTL: row $rowBounds, host $hostBounds",
            rowBounds.right - hostBounds.right <= 24.dp,
        )
    }

    @Test
    fun foragingCreditsLargeFontSplitPhoneKeepAttributionWordsWholeAndStackLinkIcon() {
        showForagingWithOsmCredit(fontScale = 2f)
        compose.onNodeWithText("© OpenStreetMap contributors").performScrollTo()
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/foraging-credits-large-font-splitphone-light.png")
        assertWordsWhole("Open-Meteo (CC BY 4.0)", "open-meteo.com", "© OpenStreetMap contributors")

        val meteoRow = compose.onNodeWithText("Open-Meteo (CC BY 4.0)").getUnclippedBoundsInRoot()
        val meteoHost = compose.onNodeWithText("open-meteo.com", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "expected Open-Meteo link icon stacked below host on 280 dp 2f: row $meteoRow, host $meteoHost",
            meteoRow.bottom - meteoHost.bottom >= 24.dp,
        )

        val rowBounds = compose.onNodeWithText("© OpenStreetMap contributors").getUnclippedBoundsInRoot()
        val hostBounds = compose.onAllNodesWithText("www.openstreetmap.org", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        assertTrue(
            "expected trailing link icon stacked below host on 280 dp 2f: row $rowBounds, host $hostBounds",
            rowBounds.bottom - hostBounds.bottom >= 24.dp,
        )
        val semantics = compose.onNodeWithText("© OpenStreetMap contributors").fetchSemanticsNode().config
        assertEquals(Role.Button, semantics.getOrNull(SemanticsProperties.Role))
        assertEquals("Open", semantics.getOrNull(SemanticsActions.OnClick)?.label)
    }

    @Test
    fun foragingCreditsLargeFontSplitPhoneRtlStacksLinkIconAndAlignsStartEdge() {
        showForagingWithOsmCredit(fontScale = 2f, rtl = true)
        compose.onNodeWithText("© OpenStreetMap contributors").performScrollTo()
        compose.waitForIdle()
        assertWordsWhole("Open-Meteo (CC BY 4.0)", "open-meteo.com", "© OpenStreetMap contributors")

        val meteoRow = compose.onNodeWithText("Open-Meteo (CC BY 4.0)").getUnclippedBoundsInRoot()
        val meteoHost = compose.onNodeWithText("open-meteo.com", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "expected Open-Meteo link icon stacked below host in RTL on 280 dp 2f: row $meteoRow, host $meteoHost",
            meteoRow.bottom - meteoHost.bottom >= 24.dp,
        )
        assertTrue(
            "expected Open-Meteo host aligned to right start edge in RTL: row $meteoRow, host $meteoHost",
            meteoRow.right - meteoHost.right <= 24.dp,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun mapDataLinkIconStaysBesideTextOnPhoneAtLargeFont() {
        showMapData(fontScale = 2f)
        val osmRow = compose.onNodeWithText("© OpenStreetMap contributors").getUnclippedBoundsInRoot()
        val osmHost = compose.onAllNodesWithText("www.openstreetmap.org", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        assertTrue(
            "expected trailing link icon beside host on 412 dp 2f: row $osmRow, host $osmHost",
            osmRow.bottom - osmHost.bottom < 16.dp,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun mapDataLinkIconStaysBesideTextOnPhoneAtNormalFont() {
        showMapData(fontScale = 1f)
        val osmRow = compose.onNodeWithText("© OpenStreetMap contributors").getUnclippedBoundsInRoot()
        val osmHost = compose.onAllNodesWithText("www.openstreetmap.org", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        assertTrue(
            "expected trailing link icon beside host on 412 dp 1f: row $osmRow, host $osmHost",
            osmRow.bottom - osmHost.bottom < 16.dp,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun foragingCreditLinkIconStaysBesideTextOnPhoneAtLargeFont() {
        showForagingWithOsmCredit(fontScale = 2f)
        compose.onAllNodesWithText("www.openstreetmap.org", useUnmergedTree = true).onFirst().performScrollTo()
        compose.waitForIdle()
        val meteoRow = compose.onNodeWithText("Open-Meteo (CC BY 4.0)").getUnclippedBoundsInRoot()
        val meteoHost = compose.onNodeWithText("open-meteo.com", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "expected Open-Meteo link icon beside host on 412 dp 2f: row $meteoRow, host $meteoHost",
            meteoRow.bottom - meteoHost.bottom < 16.dp,
        )
    }
}
