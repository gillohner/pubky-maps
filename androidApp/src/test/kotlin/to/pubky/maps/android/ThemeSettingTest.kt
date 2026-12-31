package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.AppInfo
import to.pubky.maps.AppTheme
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.config.ThemeChoice
import to.pubky.maps.map.mapStylesShown
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.ui.isAppDark

private const val PHONE = "w412dp-h915dp"
private const val TABLET = "w1280dp-h800dp"

/**
 * Settings > Display > Theme: the user keeps the app and its map light or dark, or as the phone is,
 * as Google Maps, CoMaps and OsmAnd allow. The phone's own dark theme is the qualifier's night/notnight.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class ThemeSettingTest {
    @get:Rule
    val compose = createComposeRule()

    private var settings by mutableStateOf(AppSettings())
    private val reported = mutableListOf<Boolean>()
    private var openedBans = 0

    /** The Settings page in the theme [settings] picks, as the app shows it. */
    private fun showSettings() {
        compose.setContent {
            AppTheme(settings, onDarkChange = { reported += it }) {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = settings,
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = { choice -> settings = settings.copy(theme = choice) },
                    onOpenMushroomPickingBans = { openedBans++ },
                    onOpenLicences = {},
                    onBack = {},
                )
            }
        }
    }

    private fun openThemeDialog() {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Theme"))
        compose.onNodeWithText("Theme").performClick()
        compose.onNode(hasText("Same as the phone") and isSelectable()).assertExists()
    }

    private fun themeDialogShot(name: String) {
        showSettings()
        openThemeDialog()
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun themeDialogPhoneLight() = themeDialogShot("settings-theme-phone-light")

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun themeDialogPhoneDark() = themeDialogShot("settings-theme-phone-dark")

    @Test
    @Config(qualifiers = "$TABLET-notnight-mdpi")
    fun themeDialogTabletLight() = themeDialogShot("settings-theme-tablet-light")

    @Test
    @Config(qualifiers = "$TABLET-night-mdpi")
    fun themeDialogTabletDark() = themeDialogShot("settings-theme-tablet-dark")

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun settingsShowMushroomPickingBansUnderLocalRulesWhileKeepingThemeFirst() {
        showSettings()

        // Theme stays on the phone's first screen; Mushroom picking bans lives under Local rules.
        compose.onNodeWithText("Theme").assertIsDisplayed()
        val list = compose.onNode(hasScrollAction())
        list.performScrollToNode(hasText("Mushroom picking bans"))
        compose.onNodeWithText("Mushroom picking bans").performClick()
        assertEquals(1, openedBans)
    }

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun lightPickedOnADarkPhoneDrawsTheAppLight() {
        showSettings()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Theme"))
        compose.onNodeWithText("Same as the phone").assertExists()
        openThemeDialog()
        compose.onNode(hasText("Light") and isSelectable()).performClick()

        assertEquals(ThemeChoice.Light, settings.theme)
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onNodeWithText("Light").assertExists()
        compose.waitForIdle()
        // First the phone's dark, then light once picked: Android turns the system bars' icons dark.
        assertEquals(listOf(true, false), reported)
        captureScreenRoboImage("screenshots/settings-theme-light-on-dark-phone.png")
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun darkPickedOnALightPhoneDrawsTheAppAndItsMapDark() {
        var appDark: Boolean? = null
        var background = 1f
        var styles: List<ServerEntry> = emptyList()
        settings = AppSettings(theme = ThemeChoice.Dark)
        compose.setContent {
            AppTheme(settings, onDarkChange = { reported += it }) {
                appDark = isAppDark
                background = MaterialTheme.colorScheme.background.luminance()
                // The list MapRoute draws the map from.
                styles = mapStylesShown(settings.servers)
            }
        }
        compose.waitForIdle()

        assertEquals(true, appDark)
        assertTrue("background luminance $background", background < 0.1f)
        assertEquals(settings.servers[Service.MapStyleDark], styles)
        assertEquals(listOf(true), reported)
    }

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun lightPickedOnADarkPhoneHidesTheDarkWindowUnderEveryScreen() {
        compose.setContent {
            // The app's window on a dark phone (values-night window_background); the test's own
            // window is not the app's.
            Box(Modifier.fillMaxSize().background(Color(0xFF1C1C1E))) {
                // A screen that draws nothing of its own, as one fading in over the map.
                AppTheme(AppSettings(theme = ThemeChoice.Light), onDarkChange = {}) { Spacer(Modifier.fillMaxSize()) }
            }
        }
        val pixels = compose.onRoot().captureToImage().toPixelMap()

        val middle = pixels[pixels.width / 2, pixels.height / 2]
        assertTrue("the window shows through: $middle", middle.luminance() > 0.9f)
    }

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun untilTheSettingsAreReadAndByDefaultTheAppIsAsThePhone() {
        var appDark: Boolean? = null
        var loaded by mutableStateOf<AppSettings?>(null)
        compose.setContent {
            AppTheme(loaded, onDarkChange = { reported += it }) { appDark = isAppDark }
        }
        compose.waitForIdle()
        assertEquals(true, appDark)

        loaded = AppSettings()
        compose.waitForIdle()
        assertEquals(true, appDark)
        assertEquals(listOf(true), reported)

        loaded = AppSettings(theme = ThemeChoice.Light)
        compose.waitForIdle()
        assertFalse(appDark!!)
        assertEquals(listOf(true, false), reported)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-notnight-mdpi")
    fun themeDialogScrollsOnShortLandscapePhoneAtLargeFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                AppTheme(settings, onDarkChange = { reported += it }) {
                    SettingsScreen(
                        appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                        settings = settings,
                        onOpenServers = {},
                        onOpenStoredOnline = {},
                        onOpenOpenIn = {},
                        onThemeChange = { choice -> settings = settings.copy(theme = choice) },
                        onOpenMushroomPickingBans = { openedBans++ },
                        onOpenLicences = {},
                        onBack = {},
                    )
                }
            }
        }
        openThemeDialog()
        compose.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).assertExists()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNode(hasText("Dark") and isSelectable()).performScrollTo().performClick()
        assertEquals(ThemeChoice.Dark, settings.theme)
    }
}
