package to.pubky.maps.android

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import to.pubky.maps.account.AccountController
import to.pubky.maps.account.AccountRoute
import to.pubky.maps.account.AccountSession
import to.pubky.maps.account.AccountUi
import to.pubky.maps.account.Page
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.PubkyCore
import to.pubky.maps.account.PubkyRing
import to.pubky.maps.account.RingCallback
import to.pubky.maps.account.SavedPlace
import to.pubky.maps.account.SecretStore
import to.pubky.maps.account.SignInLink
import to.pubky.maps.account.SignInStep
import to.pubky.maps.account.Signer
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.account.passportAuthorizeUrl
import to.pubky.maps.cache.AccountCache
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The Account page's Passport button on the live controller: it starts a sign-in for Passport and
 * opens Passport's page for that sign-in's link, on the address the app's settings give, as a Custom Tab.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class PassportSignInRouteTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val core = SignInOnlyCore()

    @After
    fun stop() = scope.cancel()

    @Test
    fun theButtonStartsAPassportSignInAndOpensPassportOnTheListsFirstAddress() {
        val controller =
            AccountController(
                createCore = { core },
                secrets = MemorySecrets(),
                cache = EmptyCache,
                health = ServiceHealth(),
                scope = scope,
                io = Dispatchers.Main,
                now = { 0L },
                webPages = NoPages,
            )
        controller.start()
        compose.setContent {
            PubkyMapsTheme {
                AccountRoute(
                    account = AccountUi(controller, NoRingHere, ServiceHealth(), passportOrigin = { "https://passport.example" }),
                    onBack = {},
                    placeLabel = { it },
                )
            }
        }
        compose.onNodeWithText("Sign in with Pubky Passport").performClick()
        compose.waitForIdle()

        assertEquals(listOf(Signer.PubkyPassport), core.signers)
        val intent = checkNotNull(shadowOf(compose.activity).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(passportAuthorizeUrl("https://passport.example", SignInOnlyCore.LINK), intent.dataString)
        compose.onNodeWithText("Approve in Pubky Passport").assertExists()
    }
}

/** A core that starts sign-ins and waits for an approval that never comes. */
private class SignInOnlyCore : PubkyCore {
    val signers = mutableListOf<Signer>()

    override fun startSignIn(
        typedPosts: Boolean,
        signer: Signer,
    ): SignInLink {
        signers += signer
        return SignInLink(LINK, "nonce", "state", signer)
    }

    override fun resumeSignIn(pendingState: String): SignInLink = error("not resumed")

    override suspend fun awaitSignIn(): SignInStep = awaitCancellation()

    override fun cancelSignIn() = Unit

    override fun ringCallback(
        url: String,
        nonce: String,
    ): RingCallback? = null

    override suspend fun installedSession(): SignInStep.SignedIn? = null

    override suspend fun restoreSession(secret: String): AccountSession = error("no session")

    override suspend fun signOut(): Boolean = false

    override fun forgetSession() = Unit

    override suspend fun publicGet(uri: String): ByteArray = error("no reads")

    override suspend fun get(path: String): ByteArray = error("no reads")

    override suspend fun list(
        dir: String,
        cursor: String?,
    ): Page<String> = error("no reads")

    override suspend fun listBookmarks(cursor: String?): Page<SavedPlace> = error("no reads")

    override fun mayBeMapPlace(target: String): Boolean = false

    companion object {
        const val LINK = "pubkyauth://signin_grant?caps=/pub/social/v1/tags/:rw&relay=https://httprelay.pubky.app/inbox&secret=NOT-A-SECRET"
    }
}

private object NoRingHere : PubkyRing {
    override fun isInstalled() = false

    override fun open(link: String) = false
}

private class MemorySecrets : SecretStore {
    private val values = mutableMapOf<String, String>()

    override suspend fun read(name: String): String? = values[name]

    override suspend fun write(
        name: String,
        value: String,
    ) {
        values[name] = value
    }

    override suspend fun delete(name: String) {
        values -= name
    }
}

private object EmptyCache : AccountCache {
    override fun read(): CachedAccount? = null

    override fun begin(publicKey: String) = Unit

    override fun replace(account: CachedAccount) = Unit

    override fun clear() = Unit
}

private object NoPages : WebPagePlaces {
    override fun needsCard(target: String) = false

    override suspend fun known(uri: String): PageAnswer? = null

    override suspend fun forget() = Unit

    override suspend fun askAgain() = Unit

    override suspend fun isPlace(uri: String): Boolean? = null

    override suspend fun save() = Unit
}
