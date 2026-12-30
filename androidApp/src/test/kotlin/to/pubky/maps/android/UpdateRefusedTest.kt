package to.pubky.maps.android

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.update.UpdateDialog
import to.pubky.maps.update.UpdateDialogHost

/**
 * An update that was not installed: when another download may work, the dialog offers Try again (it
 * installs anew) and Not now; when the update is gone from the server, Check for updates and Not now;
 * when it would fail the same way, only OK. The check started there shows in a dialog until it answers;
 * when it reached no server, Try again checks again.
 */
@RunWith(RobolectricTestRunner::class)
class UpdateRefusedTest {
    @get:Rule
    val compose = createComposeRule()

    private var installs = 0
    private var dismissals = 0
    private var checks = 0

    private fun show(dialog: UpdateDialog) {
        compose.setContent {
            PubkyMapsTheme {
                UpdateDialogHost(
                    dialog = dialog,
                    onInstall = { installs++ },
                    onOpenSettings = {},
                    onCancelDownload = {},
                    onDismiss = { dismissals++ },
                    onCheckForUpdates = { checks++ },
                )
            }
        }
    }

    @Test
    fun tryAgainDownloadsTheUpdateAnew() {
        show(
            UpdateDialog.NotInstalled(
                "The download of 0.1.0-edge.12 broke off. Check your connection.",
                UpdateDialog.NotInstalled.Next.TryAgain,
            ),
        )
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, installs)
        assertEquals(0, dismissals)
        compose.onAllNodesWithText("OK").assertCountEquals(0)
    }

    @Test
    fun notNowClosesTheDialog() {
        show(
            UpdateDialog.NotInstalled(
                "The download of 0.1.0-edge.12 broke off. Check your connection.",
                UpdateDialog.NotInstalled.Next.TryAgain,
            ),
        )
        compose.onNodeWithText("Not now").performClick()
        assertEquals(1, dismissals)
        assertEquals(0, installs)
    }

    @Test
    fun aRefusalAnotherDownloadWouldNotChangeOffersOnlyOk() {
        show(UpdateDialog.NotInstalled("The downloaded file is not Pubky Maps 0.1.0-edge.12. Nothing was installed."))
        compose.onAllNodesWithText("Try again").assertCountEquals(0)
        compose.onAllNodesWithText("Not now").assertCountEquals(0)
        compose.onNodeWithText("OK").performClick()
        assertEquals(1, dismissals)
        assertEquals(0, installs)
    }

    @Test
    fun anUpdateGoneFromTheServerIsCheckedForFromTheDialog() {
        show(
            UpdateDialog.NotInstalled(
                "Pubky Maps 0.1.0-edge.12 is no longer on the update server. A newer version may have replaced it.",
                UpdateDialog.NotInstalled.Next.CheckForUpdates,
            ),
        )
        compose.onAllNodesWithText("OK").assertCountEquals(0)
        compose.onAllNodesWithText("Try again").assertCountEquals(0)
        compose.onNodeWithText("Check for updates").performClick()
        assertEquals(1, checks)
        assertEquals(0, installs)
        assertEquals(0, dismissals)
    }

    @Test
    fun notNowClosesTheGoneUpdatesDialog() {
        show(
            UpdateDialog.NotInstalled(
                "Pubky Maps 0.1.0-edge.12 is no longer on the update server. A newer version may have replaced it.",
                UpdateDialog.NotInstalled.Next.CheckForUpdates,
            ),
        )
        compose.onNodeWithText("Not now").performClick()
        assertEquals(1, dismissals)
        assertEquals(0, checks)
    }

    @Test
    fun aCheckThatReachedNoServerIsTriedAgainFromTheDialog() {
        show(
            UpdateDialog.NotInstalled(
                "The update server could not be reached. Check your connection.",
                UpdateDialog.NotInstalled.Next.CheckAgain,
            ),
        )
        compose.onAllNodesWithText("Check for updates").assertCountEquals(0)
        compose.onNodeWithText("Try again").performClick()
        // Tries the check again, not a download.
        assertEquals(1, checks)
        assertEquals(0, installs)
        assertEquals(0, dismissals)
    }

    @Test
    fun cancelClosesTheCheck() {
        show(UpdateDialog.Checking)
        compose.onNodeWithText("Checking for updates").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(1, dismissals)
    }
}
