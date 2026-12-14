package to.pubky.maps.android

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.account.AccountController
import to.pubky.maps.account.AccountRoute
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUi
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.PubkyRing
import to.pubky.maps.account.SecretStore
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.cache.AccountCache
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * A start with no stored sign-in builds no Rust core (no DHT node for a user who never signs in);
 * opening the Account page builds it, so a core that cannot be built says sign-in is not available
 * before the user taps Sign in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class AccountRouteCoreTest {
    @get:Rule
    val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var built = 0

    @After
    fun stop() = scope.cancel()

    private fun controller(): AccountController =
        AccountController(
            createCore = {
                built++
                throw UnsatisfiedLinkError("libpubky_maps_core.so not found")
            },
            secrets = NoSecrets,
            cache = NoCache,
            health = ServiceHealth(),
            scope = scope,
            io = Dispatchers.Main,
            now = { 0L },
            webPages = NoWebPages,
        )

    @Test
    fun openingTheAccountPageBuildsTheCoreAStartDidNot() {
        val account = controller()
        account.start()
        compose.waitForIdle()
        assertEquals(AccountState.SignedOut(), account.state.value)
        assertEquals(0, built)

        compose.setContent {
            PubkyMapsTheme {
                AccountRoute(
                    account = AccountUi(account, NoRing, ServiceHealth()),
                    onBack = {},
                    placeLabel = { it },
                )
            }
        }
        compose.waitForIdle()

        assertEquals(1, built)
        compose.onNodeWithText("Sign-in is not available on this phone", substring = true).assertExists()
        compose.onAllNodesWithText("Sign in with Pubky Ring").assertCountEquals(0)
    }
}

private object NoSecrets : SecretStore {
    override suspend fun read(name: String): String? = null

    override suspend fun write(
        name: String,
        value: String,
    ) = Unit

    override suspend fun delete(name: String) = Unit
}

private object NoCache : AccountCache {
    override fun read(): CachedAccount? = null

    override fun begin(publicKey: String) = Unit

    override fun replace(account: CachedAccount) = Unit

    override fun clear() = Unit
}

private object NoWebPages : WebPagePlaces {
    override fun needsCard(target: String) = false

    override suspend fun known(uri: String): PageAnswer? = null

    override suspend fun forget() = Unit

    override suspend fun askAgain() = Unit

    override suspend fun isPlace(uri: String): Boolean? = null

    override suspend fun save() = Unit
}

private object NoRing : PubkyRing {
    override fun isInstalled() = true

    override fun open(link: String) = true
}
