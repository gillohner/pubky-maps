package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapRegionsUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.RegionMessages
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme

private const val PHONE_LIGHT = "w412dp-h915dp-notnight-mdpi"
private const val PHONE_DARK = "w412dp-h915dp-night-mdpi"
private const val TABLET_LIGHT = "w1280dp-h800dp-notnight-mdpi"
private const val TABLET_DARK = "w1280dp-h800dp-night-mdpi"

/**
 * The map in Offline mode or without a connection (phone and tablet, light and dark): the offline
 * icon and "Search offline" in the search bar, each notice of the region in view, the offline
 * icon's sheet and the Layers sheet's Offline mode row. The map is a flat placeholder.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapOfflineScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    @Composable
    private fun Placeholder() {
        val dark = isSystemInDarkTheme()
        Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)), contentAlignment = Alignment.Center) {
            Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
        }
    }

    @Composable
    private fun Map(
        notice: RegionNotice?,
        offlineMode: Boolean = true,
    ) = MapScreen(
        attribution = ServerDefaults.regionsAttribution,
        mapUnavailable = false,
        onRetryMap = {},
        onMyLocation = {},
        onOpenSettings = {},
        search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
        layers =
            MapLayersUi(MapLayerChoice.atStart(usable = false), offlineMode = offlineMode, onOfflineModeChange = {
                calls +=
                    "mode $it"
            }),
        // Out of Offline mode, the phone has no connection: the map looks the same.
        controls = MapControlsUi(connected = offlineMode),
        regions =
            MapRegionsUi(
                offlineMode = offlineMode,
                notice = notice,
                onNoticeTap = { calls += "tap" },
                onOfflineModeChange = { calls += "mode $it" },
                onOpenOfflineMaps = { calls += "offline maps" },
            ),
    ) { Placeholder() }

    private fun capture(
        name: String,
        fontScale: Float = 1f,
        content: @Composable () -> Unit,
    ) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PubkyMapsTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) { content() }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onRoot().captureRoboImage("screenshots/$name.png")
    }

    private val download = RegionNotice.Download("zurich", "Zürich", 180_000_000)

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun downloadChipPhoneLight() = capture("map-offline-download-phone-light") { Map(download) }

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun downloadChipPhoneDark() = capture("map-offline-download-phone-dark") { Map(download) }

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun downloadChipTabletLight() = capture("map-offline-download-tablet-light") { Map(download) }

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun downloadChipTabletDark() = capture("map-offline-download-tablet-dark") { Map(download) }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun downloadingPhoneLight() = capture("map-offline-downloading-phone-light") { Map(RegionNotice.Downloading("zurich", "Zürich", 42)) }

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun downloadingPhoneDark() = capture("map-offline-downloading-phone-dark") { Map(RegionNotice.Downloading("zurich", "Zürich", 42)) }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun waitingWithoutAConnectionPhoneLight() =
        capture("map-offline-no-connection-phone-light") {
            Map(RegionNotice.Waiting("zurich", "Zürich", to.pubky.maps.offline.regions.WaitReason.Connection), offlineMode = false)
        }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun noMapPhoneLight() = capture("map-offline-no-map-phone-light") { Map(RegionNotice.NoMap) }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun downloadChipLargeFontPhoneLight() = capture("map-offline-download-large-font-phone-light", fontScale = 2f) { Map(download) }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun readyPhoneLight() = capture("map-offline-ready-phone-light") { Map(RegionNotice.Ready("Zürich")) }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun failedPhoneLight() = capture("map-offline-failed-phone-light") { Map(RegionNotice.Failed("zurich", "Zürich")) }

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun noMapPhoneDark() = capture("map-offline-no-map-phone-dark") { Map(RegionNotice.NoMap) }

    /** The offline icon's sheet, open. */
    private fun sheet(
        name: String,
        fontScale: Float = 1f,
    ) {
        compose.setContent {
            PubkyMapsTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) { Map(download) }
            }
        }
        compose.onNodeWithContentDescription("Offline mode is on").performClick()
        compose.onNodeWithText("Offline mode is on").assertExists()
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun sheetPhoneDark() = sheet("map-offline-sheet-phone-dark")

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun sheetTabletLight() = sheet("map-offline-sheet-tablet-light")

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun sheetTabletDark() = sheet("map-offline-sheet-tablet-dark")

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun sheetLargeFontPhoneLight() = sheet("map-offline-sheet-large-font-phone-light", fontScale = 2f)

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun aDownloadThatDoesNotFitSaysSoOnTheMap() {
        val messages = MutableSharedFlow<String>(extraBufferCapacity = 1)
        compose.setContent {
            PubkyMapsTheme {
                val host = remember { SnackbarHostState() }
                RegionMessages(messages, host)
                SnackbarHost(host)
            }
        }
        compose.waitForIdle()
        messages.tryEmit("Switzerland needs 349\u00A0MB, and this phone has 120\u00A0MB free.")
        compose.onNodeWithText("Switzerland needs 349\u00A0MB, and this phone has 120\u00A0MB free.").assertExists()
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun theOfflineIconOpensItsSheet() {
        compose.setContent { PubkyMapsTheme { Map(download) } }
        compose.onNodeWithText("Search offline").assertExists()
        compose.onNodeWithContentDescription("Offline mode is on").performClick()
        compose.onNodeWithText("Offline mode is on").assertExists()
        captureScreenRoboImage("screenshots/map-offline-sheet-phone-light.png")
        compose.onNodeWithText("Offline mode").performClick()
        compose.onNodeWithText("Offline maps").performClick()
        compose.onNodeWithText("Download Zürich · 180 MB").performClick()
        assertEquals(listOf("mode false", "offline maps", "tap"), calls)
    }

    /** The Layers panel, open, with the Offline mode row first (where the regions are). */
    private fun layersPanel(name: String) {
        compose.setContent { PubkyMapsTheme { Map(null, offlineMode = false) } }
        compose.onNodeWithContentDescription("Map layers", substring = true).performClick()
        compose.onNodeWithText("Offline mode").assertExists()
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun layersPanelPhoneDark() = layersPanel("map-layers-offline-mode-phone-dark")

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun layersPanelTabletLight() = layersPanel("map-layers-offline-mode-tablet-light")

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun layersPanelTabletDark() = layersPanel("map-layers-offline-mode-tablet-dark")

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun theLayersSheetHasTheSwitch() {
        compose.setContent { PubkyMapsTheme { Map(null, offlineMode = false) } }
        compose.onNodeWithContentDescription("Map layers", substring = true).performClick()
        compose.onNodeWithText("Offline mode").performClick()
        captureScreenRoboImage("screenshots/map-layers-offline-mode-phone-light.png")
        assertEquals(listOf("mode true"), calls)
    }
}
