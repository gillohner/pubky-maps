package to.pubky.maps.android

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import to.pubky.maps.account.AccountScreen
import to.pubky.maps.account.AccountSettingsRow
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.Signer
import to.pubky.maps.account.passportAuthorizeUrl
import to.pubky.maps.account.rememberBrowserTabOpener
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * Sign-in with Pubky Passport: its button is there with Ring on the phone or not, its waiting page opens
 * Passport again for the running link, and Passport's page opens as a Custom Tab of the browser (its
 * storage keeps the identities), inside the app's task.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class PassportSignInTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val link = "pubkyauth://signin_grant?caps=/pub/social/v1/tags/:rw&relay=https://httprelay.pubky.app/inbox&secret=NOT-A-SECRET"

    // What the page shows; a test changes them instead of setting the content again.
    private var state by mutableStateOf<AccountState>(AccountState.SignedOut())
    private var ringOnThisPhone by mutableStateOf(true)
    private var browserMissing by mutableStateOf(false)

    private fun show(
        onSignInWithPassport: () -> Unit = {},
        onOpenPassport: (String) -> Unit = {},
    ) {
        compose.setContent {
            PubkyMapsTheme {
                AccountScreen(
                    state = state,
                    ringOnThisPhone = ringOnThisPhone,
                    onSignIn = {},
                    onOpenRing = { error("Ring cannot approve Passport's link") },
                    onCancelSignIn = {},
                    onRefresh = {},
                    onSignOut = {},
                    onBack = {},
                    onSignInWithPassport = onSignInWithPassport,
                    onOpenPassport = onOpenPassport,
                    browserMissing = browserMissing,
                )
            }
        }
    }

    @Test
    fun theSignedOutPageOffersPassportWithRingOnThePhoneOrNot() {
        var taps = 0
        show(onSignInWithPassport = { taps++ })
        for (ring in listOf(true, false)) {
            ringOnThisPhone = ring
            compose.onNodeWithText("Sign in with Pubky Ring").assertExists()
            compose.onNodeWithText("Sign in with Google, no app needed.").assertExists()
            compose.onNodeWithText("Sign in with Pubky Passport").performClick()
            assertEquals("ring on the phone: $ring", if (ring) 1 else 2, taps)
        }
    }

    @Test
    fun aPassportSignInWaitsForPassportAndOpensItAgainForItsLink() {
        val opened = mutableListOf<String>()
        state = AccountState.SigningIn(link, signer = Signer.PubkyPassport)
        show(onOpenPassport = { opened += it })

        compose.onNodeWithText("Approve in Pubky Passport").assertExists()
        compose.onNodeWithText("Approve the sign-in in Pubky Passport, then come back to Pubky Maps.").assertExists()
        // No QR code or Ring button: Ring cannot approve Passport's link (it returns nowhere).
        compose.onNodeWithText("Use Pubky Ring on another device").assertDoesNotExist()
        compose.onNodeWithText("Open Pubky Passport").performClick()
        assertEquals(listOf(link), opened)
    }

    @Test
    fun aRelayChangeOrAMissingBrowserIsSaidOnPassportsPage() {
        state = AccountState.SigningIn(link, relayChanged = true, signer = Signer.PubkyPassport)
        show()
        compose.onNodeWithText("The sign-in moved to another relay. Open Pubky Passport again to approve it.").assertExists()

        state = AccountState.SigningIn(link, signer = Signer.PubkyPassport)
        browserMissing = true
        compose.onNodeWithText("No browser on this phone opened Pubky Passport", substring = true).assertExists()
    }

    @Test
    fun theSettingsRowSaysWhatTheSignInWaitsFor() {
        compose.setContent {
            PubkyMapsTheme {
                AccountSettingsRow(
                    AccountState.SigningIn(link, signer = Signer.PubkyPassport),
                    onOpen = {},
                )
            }
        }
        compose.onNodeWithText("Waiting for Pubky Passport").assertExists()
    }

    @Test
    fun passportsPageOpensAsACustomTabInTheAppsTask() {
        val url = passportAuthorizeUrl("https://passport.pubky.app", link)
        var opened: Boolean? = null
        compose.setContent {
            val open = rememberBrowserTabOpener()
            Button(onClick = { opened = open(url) }) { Text("Open") }
        }
        compose.onNodeWithText("Open").performClick()

        assertEquals(true, opened)
        val intent = checkNotNull(shadowOf(compose.activity).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(url, intent.dataString)
        // The Custom Tabs protocol: a session extra (null without a bound service) makes it a Custom Tab.
        assertTrue(intent.hasExtra("android.support.customtabs.extra.SESSION"))
        assertNull(intent.extras!!.getBinder("android.support.customtabs.extra.SESSION"))
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals("opened from the activity, so no new task", 0, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test
    fun withoutABrowserTheOpenerSaysSo() {
        shadowOf(compose.activity.application).checkActivities(true)
        var opened: Boolean? = null
        compose.setContent {
            val open = rememberBrowserTabOpener()
            Button(onClick = { opened = open(passportAuthorizeUrl("https://passport.pubky.app", link)) }) { Text("Open") }
        }
        compose.onNodeWithText("Open").performClick()

        assertEquals(false, opened)
    }
}
