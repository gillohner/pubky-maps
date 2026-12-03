package to.pubky.maps.android

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The account page lists the user's tags and bookmarks by the places' names, never by a raw link, a
 * row opens its place, every state of the page keeps the app's 16 dp page margin, and on a tablet the
 * bar and the sign-in QR code line up with the page's centred column.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class AccountPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val user = AccountUser("8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo", "Ada Lovelace")
    private val cafe = "https://www.openstreetmap.org/node/2405123"
    private val unnamed = "https://www.openstreetmap.org/relation/1682248"
    private val bench = "geo:47.37689,8.54169"

    private fun show(
        names: Map<String, String>,
        onOpenPlace: ((String) -> Unit)? = null,
        signingOut: Boolean = false,
    ) {
        val cached =
            CachedAccount(
                publicKey = user.publicKey,
                name = user.name,
                refreshedAt = 1,
                tags =
                    listOf(
                        CachedTag("/pub/social/v1/tags/1.json", cafe, "great coffee", 2),
                        CachedTag("/pub/social/v1/tags/2.json", bench, "bench with a view", 1),
                    ),
                bookmarks =
                    listOf(
                        CachedBookmark("/priv/social/v1/bookmarks/a.json", cafe),
                        CachedBookmark("/priv/social/v1/bookmarks/b.json", unnamed),
                    ),
            )
        showState(AccountState.SignedIn(user, cached, Connection.Online, signingOut = signingOut), names, onOpenPlace)
    }

    private fun showState(
        state: AccountState,
        names: Map<String, String> = emptyMap(),
        onOpenPlace: ((String) -> Unit)? = null,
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
                    onSignOut = {},
                    onBack = {},
                    placeLabel = { place -> accountPlaceLabel(place, names, normalize = { it }) },
                    onOpenPlace = onOpenPlace,
                )
            }
        }
    }

    @Test
    fun aPlaceWithAKnownNameIsListedByItsName() {
        show(mapOf(cafe to "Café Henrici"))

        // Under its tag and as a saved place.
        compose.onAllNodesWithText("Café Henrici").assertCountEquals(2)
        compose.onAllNodesWithText("OpenStreetMap node", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("openstreetmap.org", substring = true).assertCountEquals(0)
    }

    @Test
    fun aPlaceWithoutANameIsListedByItsLinkInWords() {
        show(emptyMap())

        compose.onAllNodesWithText("OpenStreetMap node 2405123").assertCountEquals(2)
        compose.onNodeWithText("OpenStreetMap relation 1682248").assertExists()
        compose.onNodeWithText("47.37689, 8.54169").assertExists()
        compose.onAllNodesWithText("openstreetmap.org", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("geo:", substring = true).assertCountEquals(0)
    }

    @Test
    fun aTagOrBookmarkRowOpensItsPlace() {
        val opened = mutableListOf<String>()
        show(mapOf(cafe to "Café Henrici"), onOpenPlace = { opened += it })

        compose.onNodeWithText("bench with a view").assertHasClickAction().performClick()
        compose.onNodeWithText("OpenStreetMap relation 1682248").assertHasClickAction().performClick()
        compose.onNodeWithText("great coffee").performClick()

        assertEquals(listOf(bench, unnamed, cafe), opened)
    }

    @Test
    fun withoutAWayToOpenPlacesTheRowsAreNotTappable() {
        show(emptyMap())

        compose.onNodeWithText("bench with a view").assertHasNoClickAction()
        compose.onNodeWithText("OpenStreetMap relation 1682248").assertHasNoClickAction()
    }

    @Test
    fun whileSigningOutTheRowsAreNotTappable() {
        show(emptyMap(), onOpenPlace = {}, signingOut = true)

        compose.onNodeWithText("bench with a view").assertHasNoClickAction()
        compose.onNodeWithText("OpenStreetMap relation 1682248").assertHasNoClickAction()
    }

    // Every state of the page starts its text and buttons at the app's 16 dp page margin, as Settings,
    // Bookmarks and the write pages do, in line with the bar's back arrow and the signed-in rows' icons.

    @Test
    fun signOutStartsInLineWithTheRows() {
        show(emptyMap())

        assertStartsAtPageMargin("Your tags (2)")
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

    // On a tablet the page is a 720 dp column centred on the screen (280 dp to 1000 dp), as Settings and
    // Bookmarks are: the bar's back arrow and Refresh line up with it, and the sign-in QR code sits in
    // its middle, the screen's.

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun onATabletTheBarLinesUpWithTheColumn() {
        show(emptyMap())

        val back = compose.onNodeWithContentDescription("Back").getUnclippedBoundsInRoot()
        val refresh = compose.onNodeWithContentDescription("Refresh").getUnclippedBoundsInRoot()
        // The 24 dp icons, centred in their 48 dp buttons, start and end at the column's page margin.
        assertEquals(296f, ((back.left + back.right) / 2 - 12.dp).value, 0.5f)
        assertEquals(984f, ((refresh.left + refresh.right) / 2 + 12.dp).value, 0.5f)
        assertEquals(296.dp, compose.onNodeWithText("Your tags (2)").getUnclippedBoundsInRoot().left)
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
