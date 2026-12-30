package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.AppInfo
import to.pubky.maps.AppTheme
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.config.Service
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.config.ThemeChoice
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.settings.resetToDefaults
import to.pubky.maps.update.UpdateChannel
import to.pubky.maps.update.UpdateStatus
import to.pubky.maps.update.UpdatesUiState

private const val PHONE = "w412dp-h915dp"
private const val TABLET = "w1280dp-h800dp"

/**
 * Settings > About > Reset settings: asks first, naming what goes back to its default and what stays,
 * puts every setting back, and offers Undo for 10 s.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class SettingsResetTest {
    @get:Rule
    val compose = createComposeRule()

    /** A user's settings: dark, zoom buttons, Waze off, Bookmarks on the phone, an own Photon server. */
    private val edited =
        (
            AppSettings().withServerAdded(Service.Photon, "https://photon.example.org", "Mine") as
                AppSettings.AddServerResult.Added
        ).settings
            .withOpenIn(OpenInApp.Waze, false)
            .withStorage(DataKind.SavedPlaces, StorageChoice.PhoneOnly)
            .copy(theme = ThemeChoice.Dark, zoomButtons = true)

    private var settings by mutableStateOf(edited)
    private var autoCheck by mutableStateOf(false)
    private var settingsStored by mutableStateOf(true)
    private var writeSucceeds = true
    private var callTransformOnFailure = true
    private var searchesCleared = false

    private fun showSettings() {
        compose.setContent {
            AppTheme(settings, onDarkChange = {}) {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = settings,
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = {},
                    onOpenLicences = {},
                    onBack = {},
                    updates =
                        UpdatesUiState(
                            channel = UpdateChannel.Edge,
                            autoCheck = autoCheck,
                            status = UpdateStatus.UpToDate("0.1.0-edge.11"),
                            dialog = null,
                        ),
                    onAutoCheckUpdatesChange = { autoCheck = it },
                    recentSearchCount = 3,
                    onClearRecentSearches = { searchesCleared = true },
                    onUpdateSettings = { transform, afterStored ->
                        if (!writeSucceeds && !callTransformOnFailure) {
                            false
                        } else {
                            val next = transform(settings)
                            if (writeSucceeds) {
                                settings = next
                                afterStored()
                                true
                            } else {
                                false
                            }
                        }
                    },
                    settingsStored = settingsStored,
                )
            }
        }
    }

    private fun scrollToReset() {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Reset settings"))
    }

    private fun openResetDialog() {
        scrollToReset()
        compose.onNodeWithText("Reset settings").performClick()
        compose.onNodeWithText("Reset settings?").assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun theDialogNamesWhatGoesBackAndWhatStays() {
        showSettings()
        scrollToReset()
        compose.onNodeWithText("6 settings changed").assertExists()
        openResetDialog()

        for (line in listOf(
            "Theme",
            "Zoom buttons",
            "Open in other apps",
            "What is stored online: Bookmarks to Homeserver, private",
            "1 server list",
            "Check for updates automatically",
        )) {
            compose.onNode(hasText(line) and hasAnyAncestor(isDialog())).assertExists()
        }
        compose.onNodeWithText("Not changed: your sign-in, Bookmarks", substring = true).assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun cancelChangesNothing() {
        showSettings()
        openResetDialog()
        compose.onNodeWithText("Cancel").performClick()

        compose.onNodeWithText("Reset settings?").assertDoesNotExist()
        assertEquals(edited, settings)
        assertEquals(false, autoCheck)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun resetPutsEverySettingBackAndUndoTakesItBack() {
        showSettings()
        openResetDialog()
        compose.onNode(hasText("Reset") and hasClickAction()).performClick()

        assertEquals(edited.resetToDefaults(), settings)
        assertEquals(true, autoCheck)
        // Recent searches are not a setting.
        assertEquals(false, searchesCleared)
        compose.onNodeWithText("Settings reset").assertExists()
        scrollToReset()
        compose.onNodeWithText("Every setting is at its default").assertExists()
        compose.onNodeWithText("Reset settings").assertHasNoClickAction()

        compose.onNodeWithText("Undo").performClick()

        assertEquals(edited, settings)
        assertEquals(false, autoCheck)
        compose.onNodeWithText("Settings reset").assertDoesNotExist()
        compose.onNodeWithText("6 settings changed").assertExists()
        compose.onNodeWithText("Reset settings").assertHasClickAction()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aChangeAfterTheResetEndsTheUndo() {
        showSettings()
        openResetDialog()
        compose.onNode(hasText("Reset") and hasClickAction()).performClick()
        compose.onNodeWithText("Undo").assertExists()

        settings = settings.copy(theme = ThemeChoice.Light)
        compose.waitForIdle()

        // Undo would take the new theme back too.
        compose.onNodeWithText("Undo").assertDoesNotExist()
        assertEquals(ThemeChoice.Light, settings.theme)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun theUndoGoesAfterTenSeconds() {
        showSettings()
        openResetDialog()
        compose.onNode(hasText("Reset") and hasClickAction()).performClick()
        compose.onNodeWithText("Undo").assertExists()

        compose.mainClock.advanceTimeBy(9_000)
        compose.onNodeWithText("Undo").assertExists()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.onNodeWithText("Undo").assertDoesNotExist()
        assertEquals(edited.resetToDefaults(), settings)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun atTheDefaultsTheRowOnlySaysSo() {
        settings = AppSettings()
        autoCheck = true
        showSettings()
        scrollToReset()

        compose.onNodeWithText("Every setting is at its default").assertExists()
        compose.onNodeWithText("Reset settings").assertHasNoClickAction()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun whileTheSettingsFileCouldNotBeReadResetSaysSoAndTakesNoTap() {
        settings = AppSettings.afterLostFile()
        autoCheck = true
        settingsStored = false
        showSettings()
        scrollToReset()

        compose.onNodeWithText("The settings file could not be read").assertExists()
        compose.onNodeWithText("1 setting changed").assertDoesNotExist()
        compose.onNodeWithText("Reset settings").assertHasNoClickAction()

        // Once the file opens, the row counts the stored changes and takes a tap again.
        settingsStored = true
        compose.waitForIdle()
        compose.onNodeWithText("1 setting changed").assertExists()
        compose.onNodeWithText("Reset settings").assertHasClickAction()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aFailedWriteDoesNotTurnAutoCheckOnOrOfferUndo() {
        writeSucceeds = false
        showSettings()
        openResetDialog()
        compose.onNode(hasText("Reset") and hasClickAction()).performClick()
        compose.waitForIdle()

        assertEquals(edited, settings)
        assertEquals(false, autoCheck)
        compose.onNodeWithText("Settings reset").assertDoesNotExist()
        compose.onNodeWithText("Undo").assertDoesNotExist()
        compose.onNodeWithText("Could not reset settings").assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aFailedWriteBeforeTransformDoesNotTurnAutoCheckOnOrOfferUndo() {
        writeSucceeds = false
        callTransformOnFailure = false
        showSettings()
        openResetDialog()
        compose.onNode(hasText("Reset") and hasClickAction()).performClick()
        compose.waitForIdle()

        assertEquals(edited, settings)
        assertEquals(false, autoCheck)
        compose.onNodeWithText("Settings reset").assertDoesNotExist()
        compose.onNodeWithText("Undo").assertDoesNotExist()
        compose.onNodeWithText("Could not reset settings").assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aFailedUndoKeepsAutoCheckOnAndSaysSo() {
        showSettings()
        openResetDialog()
        compose.onNode(hasText("Reset") and hasClickAction()).performClick()
        compose.onNodeWithText("Undo").assertExists()

        writeSucceeds = false
        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()

        assertEquals(edited.resetToDefaults(), settings)
        assertEquals(true, autoCheck)
        compose.onNodeWithText("Could not restore settings").assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun changingAutoCheckAfterTheResetEndsTheUndo() {
        showSettings()
        openResetDialog()
        compose.onNode(hasText("Reset") and hasClickAction()).performClick()
        compose.onNodeWithText("Undo").assertExists()

        autoCheck = false
        compose.waitForIdle()

        compose.onNodeWithText("Undo").assertDoesNotExist()
        assertEquals(false, autoCheck)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun anAsyncAutoCheckUpdateAfterResetKeepsUndoUntilAutoCheckChangesAgain() {
        val updatesFlow =
            MutableStateFlow(
                UpdatesUiState(
                    channel = UpdateChannel.Edge,
                    autoCheck = false,
                    status = UpdateStatus.UpToDate("0.1.0-edge.11"),
                    dialog = null,
                ),
            )
        var deliverAutoCheck by mutableStateOf(false)
        compose.setContent {
            val updatesState by updatesFlow.collectAsStateWithLifecycle()
            AppTheme(settings, onDarkChange = {}) {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = settings,
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = {},
                    onOpenLicences = {},
                    onBack = {},
                    updates = updatesState,
                    onAutoCheckUpdatesChange = { on -> if (deliverAutoCheck) updatesFlow.value = updatesFlow.value.copy(autoCheck = on) },
                    onUpdateSettings = { transform, afterStored ->
                        settings = transform(settings)
                        afterStored()
                        true
                    },
                )
            }
        }

        openResetDialog()
        compose.onNode(hasText("Reset") and hasClickAction()).performClick()
        compose.waitForIdle()
        // Before collectAsStateWithLifecycle commits autoCheck = true, Undo stays open.
        compose.onNodeWithText("Undo").assertExists()

        deliverAutoCheck = true
        updatesFlow.value = updatesFlow.value.copy(autoCheck = true)
        compose.waitForIdle()
        compose.onNodeWithText("Undo").assertExists()

        updatesFlow.value = updatesFlow.value.copy(autoCheck = false)
        compose.waitForIdle()
        compose.onNodeWithText("Undo").assertDoesNotExist()
    }

    private fun dialogShot(name: String) {
        showSettings()
        openResetDialog()
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun dialogPhoneLight() {
        settings = edited.copy(theme = ThemeChoice.Light)
        dialogShot("settings-reset-phone-light")
    }

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun dialogPhoneDark() = dialogShot("settings-reset-phone-dark")

    @Test
    @Config(qualifiers = "$TABLET-notnight-mdpi")
    fun dialogTabletLight() {
        settings = edited.copy(theme = ThemeChoice.Light)
        dialogShot("settings-reset-tablet-light")
    }

    @Test
    @Config(qualifiers = "$TABLET-night-mdpi")
    fun dialogTabletDark() = dialogShot("settings-reset-tablet-dark")

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi", fontScale = 2f)
    fun dialogLargeFontPhoneLight() {
        settings = edited.copy(theme = ThemeChoice.Light)
        dialogShot("settings-reset-large-font-phone-light")
    }

    /** The snackbar with Undo after a reset, over the end of Settings. */
    private fun doneShot(name: String) {
        showSettings()
        openResetDialog()
        compose.onNode(hasText("Reset") and hasClickAction()).performClick()
        scrollToReset()
        compose.onNodeWithText("Undo").assertExists()
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun donePhoneLight() = doneShot("settings-reset-done-phone-light")

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun donePhoneDark() = doneShot("settings-reset-done-phone-dark")

    @Test
    @Config(qualifiers = "$TABLET-notnight-mdpi")
    fun doneTabletLight() = doneShot("settings-reset-done-tablet-light")

    @Test
    @Config(qualifiers = "$TABLET-night-mdpi")
    fun doneTabletDark() = doneShot("settings-reset-done-tablet-dark")
}
