package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.offline.OfflineMap
import to.pubky.maps.offline.OfflineMapStatus
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.offline.RegionPageScreen
import to.pubky.maps.offline.regions.RegionActions
import to.pubky.maps.offline.regions.RegionsUi
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.update.AvailableUpdate
import to.pubky.maps.update.UpdateDialog
import to.pubky.maps.update.UpdateDialogHost

/**
 * Large-font short-landscape and narrow-screen tests for the app update dialogs ([UpdateDialogHost]),
 * offline region question dialogs (`RegionQuestionDialogs`), and custom offline-map delete dialog
 * ([OfflineMapsScreen]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class UpdateAndOfflineDialogsTest {
    @get:Rule
    val compose = createComposeRule()

    private val update = AvailableUpdate(versionCode = 1_000_012, versionName = "0.1.0-edge.12", sizeBytes = 14_236_512)

    private fun assertDialogScrollsTo(substring: String) {
        val scrollNode = compose.onNode(hasScrollAction() and hasAnyAncestor(isDialog()))
        val axis = scrollNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue(
            "Expected scrollable dialog overflow for '$substring' (axis=$axis)",
            axis != null && axis.maxValue() > 0f,
        )
        scrollNode.performScrollToNode(hasText(substring, substring = true))
        compose.onNodeWithText(substring, substring = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w280dp-h280dp-notnight-mdpi", fontScale = 2f)
    fun largeFontShortUpdateOfferDialogScrollsToActionButtons() {
        var installs = 0
        var dismissals = 0
        compose.setContent {
            PubkyMapsTheme {
                UpdateDialogHost(
                    dialog = UpdateDialog.Offer(update, installedVersionName = "0.1.0-edge.11"),
                    onInstall = { installs++ },
                    onOpenSettings = {},
                    onCancelDownload = {},
                    onDismiss = { dismissals++ },
                    onCheckForUpdates = {},
                )
            }
        }
        assertDialogScrollsTo("You have 0.1.0-edge.11.")
        compose.onNodeWithText("Later").assertIsDisplayed()
        compose.onNodeWithText("Install").assertIsDisplayed().performClick()
        assertEquals(1, installs)
        assertEquals(0, dismissals)
    }

    @Test
    @Config(qualifiers = "w280dp-h260dp-notnight-mdpi", fontScale = 2f)
    fun largeFontShortUpdateDownloadingDialogScrollsToCancel() {
        var cancelled = 0
        compose.setContent {
            PubkyMapsTheme {
                UpdateDialogHost(
                    dialog = UpdateDialog.Downloading(update, downloadedBytes = 6_100_000),
                    onInstall = {},
                    onOpenSettings = {},
                    onCancelDownload = { cancelled++ },
                    onDismiss = {},
                    onCheckForUpdates = {},
                )
            }
        }
        assertDialogScrollsTo("6.1")
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        assertEquals(1, cancelled)
    }

    @Test
    @Config(qualifiers = "w280dp-h360dp-notnight-mdpi", fontScale = 2f)
    fun largeFontShortUpdatePermissionDialogScrollsToOpenSettings() {
        var opened = 0
        compose.setContent {
            PubkyMapsTheme {
                UpdateDialogHost(
                    dialog = UpdateDialog.NeedsPermission(update),
                    onInstall = {},
                    onOpenSettings = { opened++ },
                    onCancelDownload = {},
                    onDismiss = {},
                    onCheckForUpdates = {},
                )
            }
        }
        assertDialogScrollsTo("Allow from this source")
        compose.onNodeWithText("Not now").assertIsDisplayed()
        compose.onNodeWithText("Open settings").assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    @Test
    @Config(qualifiers = "w280dp-h360dp-notnight-mdpi", fontScale = 2f)
    fun largeFontShortUpdateNotInstalledDialogsScrollToActionButtons() {
        var checks = 0
        compose.setContent {
            PubkyMapsTheme {
                UpdateDialogHost(
                    dialog =
                        UpdateDialog.NotInstalled(
                            "Pubky Maps 0.1.0-edge.12 is no longer on the update server. A newer version may have replaced it.",
                            UpdateDialog.NotInstalled.Next.CheckForUpdates,
                        ),
                    onInstall = {},
                    onOpenSettings = {},
                    onCancelDownload = {},
                    onDismiss = {},
                    onCheckForUpdates = { checks++ },
                )
            }
        }
        assertDialogScrollsTo("newer version may have replaced it")
        compose.onNodeWithText("Not now").assertIsDisplayed()
        compose.onNodeWithText("Check for updates").assertIsDisplayed().performClick()
        assertEquals(1, checks)
    }

    @Test
    @Config(qualifiers = "w280dp-h360dp-notnight-mdpi", fontScale = 2f)
    fun largeFontShortUpdateNotInstalledTryAgainCheckAgainAndCloseScrollToButtons() {
        var installs = 0
        var checks = 0
        var dismissals = 0
        var current by mutableStateOf(
            UpdateDialog.NotInstalled(
                "The downloaded file arrived damaged or changed on its way, so nothing was installed.",
                UpdateDialog.NotInstalled.Next.TryAgain,
            ),
        )
        compose.setContent {
            PubkyMapsTheme {
                UpdateDialogHost(
                    dialog = current,
                    onInstall = { installs++ },
                    onOpenSettings = {},
                    onCancelDownload = {},
                    onDismiss = { dismissals++ },
                    onCheckForUpdates = { checks++ },
                )
            }
        }
        assertDialogScrollsTo("nothing was installed.")
        compose.onNodeWithText("Not now").assertIsDisplayed()
        compose.onNodeWithText("Try again").assertIsDisplayed().performClick()
        assertEquals(1, installs)

        current =
            UpdateDialog.NotInstalled(
                "The update server could not be reached. Check your connection and try again.",
                UpdateDialog.NotInstalled.Next.CheckAgain,
            )
        assertDialogScrollsTo("Check your connection")
        compose.onNodeWithText("Try again").assertIsDisplayed().performClick()
        assertEquals(1, checks)

        current =
            UpdateDialog.NotInstalled(
                "Android has no setting to allow updates here. Install the update by hand.",
                UpdateDialog.NotInstalled.Next.Close,
            )
        assertDialogScrollsTo("Install the update by hand.")
        compose.onAllNodesWithText("Not now").assertCountEquals(0)
        compose.onNodeWithText("OK").assertIsDisplayed().performClick()
        assertEquals(1, dismissals)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-notnight-mdpi", fontScale = 2f)
    fun largeFontShortLandscapeUpdateCheckingDialogExposesScrollableBodyAndCancel() {
        var dismissed = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PubkyMapsTheme {
                UpdateDialogHost(
                    dialog = UpdateDialog.Checking,
                    onInstall = {},
                    onOpenSettings = {},
                    onCancelDownload = {},
                    onDismiss = { dismissed++ },
                    onCheckForUpdates = {},
                )
            }
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).assertExists()
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        assertEquals(1, dismissed)
    }

    @Test
    @Config(qualifiers = "w280dp-h360dp-notnight-mdpi", fontScale = 2f)
    fun largeFontShortRegionMobileDataDownloadAndDownloadAllScrollToButtons() {
        val calls = mutableListOf<String>()
        val regions = RegionsUi(RegionFixtures.catalog, RegionFixtures.some, NetworkKind.Metered, wifiOnly = true)
        compose.setContent {
            PubkyMapsTheme {
                RegionPageScreen(
                    id = "europe",
                    regions = regions,
                    actions =
                        RegionActions(
                            onDownload = { id, anyNetwork -> calls += "download $id $anyNetwork" },
                            onDownloadAll = { id, anyNetwork -> calls += "downloadAll $id $anyNetwork" },
                        ),
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Sweden"))
        compose.onNodeWithContentDescription("Download Sweden").performClick()
        assertDialogScrollsTo("download now on mobile data.")
        compose.onNodeWithText("Wait for Wi-Fi").assertIsDisplayed()
        compose.onNodeWithText("Download now").assertIsDisplayed().performClick()
        assertEquals(listOf("download sweden true"), calls)

        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Download all", substring = true).performClick()
        assertDialogScrollsTo("download now on mobile data.")
        compose.onNodeWithText("Wait for Wi-Fi").assertIsDisplayed().performClick()
        assertEquals(listOf("download sweden true", "downloadAll europe false"), calls)
    }

    @Test
    @Config(qualifiers = "w280dp-h360dp-notnight-mdpi", fontScale = 2f)
    fun largeFontShortRegionUpdateAndUpdateAllDialogsScrollToButtons() {
        val calls = mutableListOf<String>()
        val regions = RegionsUi(RegionFixtures.catalog, RegionFixtures.some, NetworkKind.Metered, wifiOnly = true)
        compose.setContent {
            PubkyMapsTheme {
                OfflineMapsScreen(
                    state = OfflineMapsState.Ready(emptyList()),
                    onDownloadArea = {},
                    onResume = {},
                    onDelete = {},
                    onBack = {},
                    regions = regions,
                    regionActions =
                        RegionActions(
                            onUpdate = { id, anyNetwork -> calls += "update $id $anyNetwork" },
                            onUpdateAll = { anyNetwork -> calls += "updateAll $anyNetwork" },
                        ),
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Switzerland"))
        compose.onNodeWithContentDescription("More for Switzerland").performClick()
        compose.onNodeWithText("Update").performClick()
        assertDialogScrollsTo("download now on mobile data.")
        compose.onNodeWithText("Download now").assertIsDisplayed().performClick()
        assertEquals(listOf("update switzerland true"), calls)

        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Update all", substring = true))
        compose.onNode(hasText("Update all", substring = true) and hasClickAction()).performClick()
        assertDialogScrollsTo("The updates are")
        assertDialogScrollsTo("download now on mobile data.")
        compose.onNodeWithText("Wait for Wi-Fi").assertIsDisplayed().performClick()
        assertEquals(listOf("update switzerland true", "updateAll false"), calls)
    }

    @Test
    @Config(qualifiers = "w280dp-h320dp-notnight-mdpi", fontScale = 2f)
    fun largeFontShortRegionDeleteDialogScrollsToButtons() {
        val calls = mutableListOf<String>()
        val regions = RegionsUi(RegionFixtures.catalog, RegionFixtures.some, NetworkKind.Metered, wifiOnly = true)
        compose.setContent {
            PubkyMapsTheme {
                RegionPageScreen(
                    id = "europe",
                    regions = regions,
                    actions = RegionActions(onDelete = { id -> calls += "delete $id" }),
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Liechtenstein"))
        compose.onNodeWithContentDescription("More for Liechtenstein").performClick()
        compose.onNodeWithText("Delete").performClick()
        assertDialogScrollsTo("no longer shows without a connection.")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose
            .onAllNodesWithText("Delete")
            .onLast()
            .assertIsDisplayed()
            .performClick()
        assertEquals(listOf("delete liechtenstein"), calls)
    }

    @Test
    @Config(qualifiers = "w280dp-h320dp-notnight-mdpi", fontScale = 2f)
    fun largeFontShortCustomMapDeleteDialogScrollsToButtons() {
        val deleted = mutableListOf<String>()
        val area = OfflineMap("c", "Zürich and Lake Zürich Area", 1, OfflineMapStatus.Ready, 18_400_000)
        compose.setContent {
            PubkyMapsTheme {
                OfflineMapsScreen(
                    state = OfflineMapsState.Ready(listOf(area)),
                    onDownloadArea = {},
                    onResume = {},
                    onDelete = { deleted += it },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithContentDescription("More for Zürich and Lake Zürich Area").performClick()
        compose.onNodeWithText("Delete").performClick()
        assertDialogScrollsTo("no longer shows without a connection.")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose
            .onAllNodesWithText("Delete")
            .onLast()
            .assertIsDisplayed()
            .performClick()
        assertEquals(listOf("c"), deleted)
    }

    @Test
    @Config(qualifiers = "w280dp-h360dp-notnight-mdpi", fontScale = 2f)
    fun narrowShortLargeFontRtlPermissionDialogActuallyScrollsToRevealTextAndButtons() {
        var opened = 0
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                PubkyMapsTheme {
                    UpdateDialogHost(
                        dialog = UpdateDialog.NeedsPermission(update),
                        onInstall = {},
                        onOpenSettings = { opened++ },
                        onCancelDownload = {},
                        onDismiss = {},
                        onCheckForUpdates = {},
                    )
                }
            }
        }
        assertDialogScrollsTo("come back.")
        compose.onNodeWithText("Not now").assertIsDisplayed()
        compose.onNodeWithText("Open settings").assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-notnight-mdpi", fontScale = 2f)
    fun updatePermissionLargeFontLandscapeLight() {
        compose.setContent {
            PubkyMapsTheme {
                UpdateDialogHost(
                    dialog = UpdateDialog.NeedsPermission(update),
                    onInstall = {},
                    onOpenSettings = {},
                    onCancelDownload = {},
                    onDismiss = {},
                    onCheckForUpdates = {},
                )
            }
        }
        compose.onNodeWithText("Allow updates").assertIsDisplayed()
        captureScreenRoboImage("screenshots/update-permission-large-font-landscape-light.png")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-notnight-mdpi", fontScale = 2f)
    fun offlineRegionsAskLargeFontLandscapeLight() {
        val regions = RegionsUi(RegionFixtures.catalog, RegionFixtures.some, NetworkKind.Metered, wifiOnly = true)
        compose.setContent {
            PubkyMapsTheme {
                RegionPageScreen(
                    id = "europe",
                    regions = regions,
                    actions = RegionActions(),
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Sweden"))
        compose.onNodeWithContentDescription("Download Sweden").performClick()
        compose.onNodeWithText("Download on mobile data?").assertExists()
        captureScreenRoboImage("screenshots/offline-regions-ask-large-font-landscape-light.png")
    }
}
