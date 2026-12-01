package to.pubky.maps.android

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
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
 * installs anew) and Not now; when it would fail the same way, only OK.
 */
@RunWith(RobolectricTestRunner::class)
class UpdateRefusedTest {
    @get:Rule
    val compose = createComposeRule()

    private var installs = 0
    private var dismissals = 0

    private fun show(dialog: UpdateDialog.NotInstalled) {
        compose.setContent {
            PubkyMapsTheme {
                UpdateDialogHost(
                    dialog = dialog,
                    onInstall = { installs++ },
                    onOpenSettings = {},
                    onCancelDownload = {},
                    onDismiss = { dismissals++ },
                )
            }
        }
    }

    @Test
    fun tryAgainDownloadsTheUpdateAnew() {
        show(UpdateDialog.NotInstalled("The download of 0.1.0-edge.12 broke off. Check your connection.", canRetry = true))
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, installs)
        assertEquals(0, dismissals)
        compose.onAllNodesWithText("OK").assertCountEquals(0)
    }

    @Test
    fun notNowClosesTheDialog() {
        show(UpdateDialog.NotInstalled("The download of 0.1.0-edge.12 broke off. Check your connection.", canRetry = true))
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
}
