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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.MapChromeState
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapRegionsUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * Offline mode and the regions in the map's chrome: the offline icon in the search bar opens the
 * offline sheet, and the download chip and "No map of this area on this phone" stay visible with
 * the map's buttons when the map is tapped or panned.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class MapRegionsChromeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val chrome = MapChromeState()
    private var offlineTaps = 0

    /** Offline mode as the settings hold it: the switches in the sheet and in Layers change it. */
    private var mode by mutableStateOf(false)

    private val download = RegionNotice.Download("zurich", "Zürich", 180_000_000)
    private val chip = "Download Zürich\u00A0· 180\u00A0MB"

    private fun show(
        notice: RegionNotice?,
        offlineMode: Boolean = false,
        connected: Boolean = false,
    ) {
        mode = offlineMode
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution = ServerDefaults.regionsAttribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                    layers = MapLayersUi(MapLayerChoice.atStart(usable = connected && !mode)),
                    snackbarHostState = SnackbarHostState(),
                    controls = MapControlsUi(connected = connected, onOfflineIcon = { offlineTaps++ }),
                    chrome = chrome,
                    regions = MapRegionsUi(offlineMode = mode, notice = notice, onOfflineModeChange = { mode = it }),
                ) { Box(Modifier.fillMaxSize().background(Color.Gray)) }
            }
        }
        compose.waitForIdle()
    }

    /** What TalkBack and a finger can reach: enabled nodes that take a click, in the merged tree. */
    private fun tapTargets(): List<String> =
        compose
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and isEnabled())
            .fetchSemanticsNodes()
            .map { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                    ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                    ?: "?"
            }

    @Test
    fun withoutAConnectionTheOfflineIconOpensTheOfflineSheet() {
        show(download)
        compose.onNodeWithText("Search offline").assertIsDisplayed()
        compose.onNodeWithContentDescription("No connection").performClick()
        compose.onNodeWithText("No connection: showing your regions").assertIsDisplayed()
        assertEquals("the sheet, not the snackbar of a map without regions", 0, offlineTaps)
    }

    @Test
    fun theOfflineIconTappedAboveTheUnshadedLayersPanelClosesItSoOneSheetIsOpen() {
        show(download)
        val icon = compose.onNodeWithContentDescription("No connection").getUnclippedBoundsInRoot()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Map type").assertIsDisplayed()
        // Out of TalkBack's reach while Layers is open, but a finger still reaches the icon: no shade covers it.
        val density = compose.density.density
        compose.onRoot().performTouchInput {
            click(Offset((icon.left.value + icon.right.value) / 2 * density, (icon.top.value + icon.bottom.value) / 2 * density))
        }
        compose.waitForIdle()
        compose.onNodeWithText("No connection: showing your regions").assertIsDisplayed()
        compose.onNodeWithText("Map type").assertDoesNotExist()
    }

    @Test
    fun inOfflineModeWithAConnectionTheBarShowsTheOfflineIconToo() {
        show(download, offlineMode = true, connected = true)
        compose.onNodeWithText("Search offline").assertIsDisplayed()
        compose.onNodeWithContentDescription("Offline mode is on").performClick()
        compose.onNodeWithText("Offline mode is on").assertIsDisplayed()
    }

    @Test
    fun turningOfflineModeOffWhileOnlineClosesTheSheetAndNeverSaysNoConnection() {
        show(download, offlineMode = true, connected = true)
        compose.onNodeWithContentDescription("Offline mode is on").performClick()
        compose.onNodeWithText("Offline mode is on").assertIsDisplayed()
        compose.onNodeWithText("Offline mode").performClick()
        compose.waitForIdle()
        assertEquals(false, mode)
        val texts =
            compose
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }
        val panes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)).fetchSemanticsNodes()
        assertTrue("the sheet went with the icon: $texts", texts.none { "No connection" in it || it == "Offline mode is on" })
        assertTrue("no pane is left: ${panes.map { it.config[SemanticsProperties.PaneTitle] }}", panes.isEmpty())
        compose.onNodeWithText("Search").assertIsDisplayed()
    }

    @Test
    fun onlineWithOfflineModeOffTheBarHasNoOfflineIcon() {
        show(null, connected = true)
        compose.onNodeWithText("Search").assertIsDisplayed()
        val targets = tapTargets()
        assertTrue("no offline icon: $targets", "No connection" !in targets && "Offline mode is on" !in targets)
    }

    @Test
    fun theDownloadChipStaysVisibleAcrossAnEmptyMapTapAndAPan() {
        show(download)
        assertTrue("the chip: ${tapTargets()}", chip in tapTargets())
        compose.onRoot().performTouchInput { click(center) }
        compose.waitForIdle()
        assertTrue("the chip stays on empty tap: ${tapTargets()}", chip in tapTargets() && "Show my location" in tapTargets())
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertTrue("the chip and buttons stay after pan: ${tapTargets()}", chip in tapTargets() && "Map layers" in tapTargets())
    }

    @Test
    fun noMapOfThisAreaStaysWithTheButtons() {
        show(RegionNotice.NoMap)
        compose.onRoot().performTouchInput { click(center) }
        compose.waitForIdle()
        assertTrue("Show my location" in tapTargets() && "Map layers" in tapTargets())
        compose.onNodeWithText("No map of this area on this phone").assertIsDisplayed()
    }
}
