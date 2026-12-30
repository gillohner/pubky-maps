package to.pubky.maps.android

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.account.AccountScreen
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The account page shows profile, connection status and sign out without duplicating the You page's
 * lists; every state keeps the app's 16 dp page margin, and on a tablet the bar and QR code line
 * up with the page's centred column.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class AccountPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val user = AccountUser("8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo", "Ada Lovelace")

    private fun show(
        connection: Connection = Connection.Online,
        signingOut: Boolean = false,
        onSignOut: () -> Unit = {},
    ) {
        val cached =
            CachedAccount(
                publicKey = user.publicKey,
                name = user.name,
                refreshedAt = 1,
                tags = emptyList(),
                bookmarks = emptyList(),
            )
        showState(AccountState.SignedIn(user, cached, connection, signingOut = signingOut), onSignOut)
    }

    private fun showState(
        state: AccountState,
        onSignOut: () -> Unit = {},
    ) {
        compose.setContent {
            PubkyMapsTheme {
                AccountScreen(
                    state = state,
                    ringOnThisPhone = false,
                    onSignIn = {},
                    onOpenRing = {},
                    onCancelSignIn = {},
                    onRefresh = {},
                    onSignOut = onSignOut,
                    onBack = {},
                )
            }
        }
    }

    @Test
    fun signedInShowsProfileConnectionAndSignOutOnly() {
        var signedOut = 0
        show(onSignOut = { signedOut++ })

        compose.onNodeWithText("Ada Lovelace").assertExists()
        compose.onNodeWithText("Up to date with your homeserver").assertExists()
        compose.onNodeWithText("Your tags", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Your bookmarks", substring = true).assertDoesNotExist()

        compose.onNodeWithText("Sign out").performClick()
        compose.onNodeWithText("Sign out?").assertExists()
        compose
            .onAllNodes(
                androidx.compose.ui.test
                    .hasText("Sign out"),
            )[1]
            .performClick()
        assertEquals(1, signedOut)
    }

    @Test
    fun signOutStartsInLineWithTheRows() {
        show()

        assertStartsAtPageMargin("Up to date with your homeserver")
        assertStartsAtPageMargin("Sign out")
    }

    @Test
    fun theSignInTextAndButtonStartAtThePageMargin() {
        showState(AccountState.SignedOut())

        assertStartsAtPageMargin("Sign in with Pubky")
        assertStartsAtPageMargin("Sign in with Pubky Ring")
        assertStartsAtPageMargin("No Pubky identity yet? Pubky Ring creates one.")
    }

    @Test
    fun aRunningSignInStartsAtThePageMargin() {
        showState(AccountState.SigningIn("pubkyauth://signin_grant?relay=https://relay.example/inbox&secret=NOT-A-SECRET"))

        assertStartsAtPageMargin("Approve in Pubky Ring")
        assertStartsAtPageMargin("Cancel")
    }

    @Test
    fun theLoadingSpinnerStartsAtThePageMargin() {
        showState(AccountState.Loading)

        val spinner = compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).getUnclippedBoundsInRoot()
        assertEquals(16.dp, spinner.left)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun onATabletTheBarLinesUpWithTheColumn() {
        show()

        val back = compose.onNodeWithContentDescription("Back").getUnclippedBoundsInRoot()
        val refresh = compose.onNodeWithContentDescription("Refresh").getUnclippedBoundsInRoot()
        // The 24 dp icons, centred in their 48 dp buttons, start and end at the column's page margin.
        assertEquals(296f, ((back.left + back.right) / 2 - 12.dp).value, 0.5f)
        assertEquals(984f, ((refresh.left + refresh.right) / 2 + 12.dp).value, 0.5f)
        assertEquals(296.dp, compose.onNodeWithText("Up to date with your homeserver").getUnclippedBoundsInRoot().left)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun onATabletTheSignInQrCodeIsCentred() {
        showState(AccountState.SigningIn("pubkyauth://signin_grant?relay=https://relay.example/inbox&secret=NOT-A-SECRET"))

        val qr = compose.onNodeWithContentDescription("QR code of the sign-in link").getUnclippedBoundsInRoot()
        assertEquals(640f, ((qr.left + qr.right) / 2).value, 0.5f)
        assertStartsAt(296.dp, "Approve in Pubky Ring")
    }

    private fun assertStartsAtPageMargin(text: String) = assertStartsAt(16.dp, text)

    private fun assertStartsAt(
        start: Dp,
        text: String,
    ) {
        assertEquals(text, start, compose.onNodeWithText(text).getUnclippedBoundsInRoot().left)
    }
}
