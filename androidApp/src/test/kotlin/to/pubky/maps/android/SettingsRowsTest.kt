package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.AppInfo
import to.pubky.maps.account.AccountState
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DistanceChoice
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.osm.OsmAccountState
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.update.UpdateChannel
import to.pubky.maps.update.UpdateStatus
import to.pubky.maps.update.UpdatesUiState

/**
 * Settings' rows: six group titles, each row's end says what its tap does (a page, a link, a
 * switch, a dialog, or nothing for a row that only informs) and TalkBack hears the row as one
 * control with that action; Map data opens the map's own Map data sheet over Settings.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h2000dp-notnight-mdpi")
class SettingsRowsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var themeDialogs = 0
    private val opened = mutableListOf<String>()

    @Composable
    private fun Settings(
        recentSearches: Int = 12,
        osmAccount: OsmAccountState? = null,
    ) {
        PubkyMapsTheme {
            SettingsScreen(
                appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                settings = AppSettings(),
                onOpenServers = { opened += "servers" },
                onOpenStoredOnline = { opened += "stored online" },
                onOpenOpenIn = { opened += "open in" },
                onThemeChange = {},
                onOpenLicences = { opened += "licences" },
                onBack = {},
                onOpenMyVehicle = { opened += "my vehicle" },
                onOpenMushroomPickingBans = { opened += "mushroom picking bans" },
                onOpenCameraRules = { opened += "camera rules" },
                updates =
                    UpdatesUiState(
                        UpdateChannel.Edge,
                        autoCheck = true,
                        status = UpdateStatus.UpToDate("0.1.0-edge.11"),
                        dialog = null,
                    ),
                account = AccountState.SignedOut(),
                osmAccount = osmAccount,
                onOpenOsmAccount = { opened += "osm account" },
                recentSearchCount = recentSearches,
                offlineMaps = "2 areas on this phone",
                onOpenOfflineMaps = { opened += "offline maps" },
            )
        }
    }

    private fun clickLabel(row: String) =
        compose
            .onNodeWithText(row)
            .fetchSemanticsNode()
            .config[SemanticsActions.OnClick]
            .label

    @Test
    fun sixGroups() {
        compose.setContent { Settings() }
        val titles = compose.onAllNodes(isHeading()).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].joinToString() }
        assertEquals(listOf("Account", "Map", "Privacy", "Local rules", "Servers", "About"), titles)
    }

    @Test
    fun accountsGroupIncludesOpenStreetMapWhenProvided() {
        compose.setContent {
            Settings(osmAccount = OsmAccountState.SignedIn(OsmUser(1L, "AdaMapper"), "OpenStreetMap", "https://api.openstreetmap.org"))
        }
        val titles = compose.onAllNodes(isHeading()).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].joinToString() }
        assertEquals(listOf("Accounts", "Map", "Privacy", "Local rules", "Servers", "About"), titles)
        compose.onNodeWithText("AdaMapper").performClick()
        assertEquals(listOf("osm account"), opened)
    }

    @Test
    fun aPageRowOpensItsPage() {
        compose.setContent { Settings() }
        assertEquals("Open", clickLabel("Offline maps"))
        assertEquals("Open", clickLabel("My vehicle"))
        assertEquals("Open", clickLabel("Mushroom picking bans"))
        assertEquals("Open", clickLabel("Camera rules by country"))
        compose.onNodeWithText("Offline maps").performClick()
        compose.onNodeWithText("My vehicle").performClick()
        compose.onNodeWithText("Mushroom picking bans").performClick()
        compose.onNodeWithText("Camera rules by country").performClick()
        compose.onNodeWithText("Server lists").performClick()
        assertEquals(listOf("offline maps", "my vehicle", "mushroom picking bans", "camera rules", "servers"), opened)
    }

    @Test
    fun aLinkRowSaysItOpensTheBrowser() {
        compose.setContent { Settings() }
        compose.onNodeWithText("Source code").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals("Open in the browser", clickLabel("Source code"))
    }

    @Test
    fun aSwitchRowIsOneSwitchWithItsState() {
        compose.setContent { Settings() }
        compose
            .onNodeWithText("Zoom buttons")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        compose
            .onNodeWithText("Camera warnings")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        compose
            .onNodeWithText("Show guidance on the lock screen")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test
    fun mushroomPickingBansSummaryReflectsState() {
        compose.setContent {
            PubkyMapsTheme {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = AppSettings(mushroomPickingBans = false),
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = {},
                    onOpenLicences = {},
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Off: only show the rule.").assertExists()
    }

    @Test
    fun cameraRulesSummaryReflectsState() {
        compose.setContent {
            PubkyMapsTheme {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = AppSettings(cameraRulesByCountry = false),
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = {},
                    onOpenLicences = {},
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Off: show all cameras and warnings").assertExists()
    }

    @Test
    fun myVehicleSummaryUsesResolvedDistanceSetting() {
        compose.setContent {
            PubkyMapsTheme {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = AppSettings(distance = DistanceChoice.Miles, vehicle = VehicleProfile(heightMeters = 3.2)),
                    phoneDistanceUnit = DistanceUnit.Kilometres,
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = {},
                    onOpenLicences = {},
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Car\u00A0· 10.5 ft high").assertExists()
    }

    @Test
    fun aRowThatOnlyInformsTakesNoTap() {
        compose.setContent { Settings(recentSearches = 0) }
        compose.onNodeWithText("Pubky Maps").assertHasNoClickAction()
        compose.onNodeWithText("No recent searches", substring = true).assertHasNoClickAction()
    }

    @Test
    fun clearSearchHistoryAsksFirst() {
        compose.setContent { Settings() }
        compose.onNodeWithText("Clear search history").assertHasClickAction()
        assertEquals("Clear", clickLabel("Clear search history"))
        compose.onNodeWithText("Clear search history").performClick()
        compose.onNodeWithText("Clear search history?").assertExists()
    }

    @Test
    fun backClosesMapDataBeforeItLeavesSettingsAndTalkBackReachesOnlyTheSheet() {
        var backs = 0
        compose.setContent {
            PubkyMapsTheme {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = AppSettings(),
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = {},
                    onOpenLicences = {},
                    onBack = { backs++ },
                )
            }
        }
        compose.onNodeWithText("Map data").performClick()
        compose.waitForIdle()
        // Under the sheet, the page's rows are out of TalkBack's tree.
        compose.onNodeWithText("Theme").assertDoesNotExist()
        compose.onNodeWithText("Report a map error", substring = true).assertExists()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(0, backs)
        compose.onNodeWithText("Report a map error", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Theme").assertExists()
        // With the sheet closed, Back is the app's again (its NavHost leaves Settings).
        assertEquals(false, compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())
    }

    @Test
    fun mapDataOpensTheMapsSheetWithEveryCredit() {
        compose.setContent { Settings() }
        assertEquals("Show", clickLabel("Map data"))
        compose.onNodeWithText("Map data").performClick()
        compose.waitForIdle()
        // The sheet's title; the row is under the sheet, out of TalkBack's reach.
        assertEquals(1, compose.onAllNodesWithText("Map data").fetchSemanticsNodes().size)
        compose.onNodeWithText("Report a map error", substring = true).assertExists()
    }

    @Test
    fun speedCamerasAndPoliceHaveSeparateSwitchesUnderLocalRulesOnlyWhenExperimentalIsOn() {
        compose.setContent { Settings() }
        compose.onAllNodesWithText("Speed camera hazards").assertCountEquals(0)
        compose.onAllNodesWithText("Police hazards").assertCountEquals(0)
    }

    @Test
    fun speedCamerasAndPoliceSwitchesToggleIndependentlyWhenExperimentalIsOn() {
        var speedCameras = false
        var police = false
        compose.setContent {
            PubkyMapsTheme {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = AppSettings(typedPosts = true, hazardSpeedCameras = true, hazardPolice = false),
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = {},
                    onOpenLicences = {},
                    onBack = {},
                    onHazardSpeedCamerasChange = { speedCameras = it },
                    onHazardPoliceChange = { police = it },
                )
            }
        }
        compose
            .onNodeWithText("Speed camera hazards")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        compose
            .onNodeWithText("Police hazards")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))

        compose.onNodeWithText("Police hazards").performClick()
        assertEquals(true, police)
        assertEquals(false, speedCameras)
    }
}

/** Settings → Map data: the map's sheet over Settings, phone and tablet, light and dark. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsMapDataScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(file: String) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = file.endsWith("dark")) {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = AppSettings(),
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = {},
                    onOpenLicences = {},
                    onBack = {},
                    account = AccountState.SignedOut(),
                    offlineMaps = "2 areas on this phone",
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Map data"))
        compose.onNodeWithText("Map data").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/$file.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun phoneLight() = capture("settings-map-data-phone-light")

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun phoneDark() = capture("settings-map-data-phone-dark")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun tabletLight() = capture("settings-map-data-tablet-light")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun tabletDark() = capture("settings-map-data-tablet-dark")
}
