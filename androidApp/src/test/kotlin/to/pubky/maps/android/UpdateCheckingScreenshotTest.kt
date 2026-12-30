package to.pubky.maps.android

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.update.UpdateDialog
import to.pubky.maps.update.UpdateDialogHost

private const val PHONE_LIGHT = "w412dp-h915dp-notnight-mdpi"
private const val PHONE_DARK = "w412dp-h915dp-night-mdpi"
private const val TABLET_LIGHT = "w1280dp-h800dp-notnight-mdpi"
private const val TABLET_DARK = "w1280dp-h800dp-night-mdpi"

/**
 * "Checking for updates" over the map, the check started from "Update not installed". Its bar runs
 * forever, so these are taken with the Compose clock stopped, as SignInScreenshotTest does; the whole
 * screen is captured, as the dialog is a window of its own.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class UpdateCheckingScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(file: String) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PubkyMapsTheme {
                PlaceholderMap(
                    search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                    layers = MapLayersUi(MapLayerChoice.atStart()),
                )
                UpdateDialogHost(
                    dialog = UpdateDialog.Checking,
                    onInstall = {},
                    onOpenSettings = {},
                    onCancelDownload = {},
                    onDismiss = {},
                    onCheckForUpdates = {},
                )
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        captureScreenRoboImage("screenshots/$file.png")
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun phoneLight() = capture("update-checking-phone-light")

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun phoneDark() = capture("update-checking-phone-dark")

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun tabletLight() = capture("update-checking-tablet-light")

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun tabletDark() = capture("update-checking-tablet-dark")
}
