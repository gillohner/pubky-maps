package to.pubky.maps.account

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.status.ServiceHealth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** The sign-in with Settings > Experimental's typed posts switch off and on. */
@OptIn(ExperimentalCoroutinesApi::class)
class TypedPostsSignInTest {
    private val core = FakePubkyCore()
    private val secrets = MemorySecretStore()
    private val cache = MemoryAccountCache()
    private var typedPosts = false

    private fun TestScope.controller(io: CoroutineDispatcher = StandardTestDispatcher(testScheduler)): AccountController =
        AccountController(
            createCore = { core },
            secrets = secrets,
            cache = cache,
            health = ServiceHealth(),
            scope = backgroundScope,
            io = io,
            now = { 1_000L },
            webPages = FakeWebPagePlaces(),
            typedPosts = { typedPosts },
        )

    private suspend fun TestScope.signedIn(
        account: AccountController,
        session: AccountSession,
    ) {
        account.start()
        account.onForeground()
        val link = async { account.signIn() }
        runCurrent()
        link.await()
        core.signInSteps.trySend(Result.success(SignInStep.SignedIn(session, "grant-secret")))
        runCurrent()
    }

    @Test
    fun withTheSwitchOffTheSignInAsksForWhatItAlwaysDid() =
        runTest {
            val account = controller()
            signedIn(account, AccountSession(USER, "homeserver"))

            assertEquals(listOf(false), core.signInsTypedPosts)
            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(false, state.typedPostsGranted)
        }

    @Test
    fun withTheSwitchOnTheSignInAsksForTypedPostsAndKnowsTheyAreAllowed() =
        runTest {
            typedPosts = true
            val account = controller()
            signedIn(account, AccountSession(USER, "homeserver", typedPosts = true))

            assertEquals(listOf(true), core.signInsTypedPosts)
            assertEquals(true, assertIs<AccountState.SignedIn>(account.state.value).typedPostsGranted)
        }

    @Test
    fun signingInAgainSignsOutAndStartsASignInWithTheSwitchOn() =
        runTest {
            val account = controller()
            signedIn(account, AccountSession(USER, "homeserver"))
            typedPosts = true

            val link = async { account.signInAgain() }
            runCurrent()

            assertEquals(core.link(2).url, link.await())
            assertEquals(listOf(false, true), core.signInsTypedPosts)
            assertEquals(AccountState.SigningIn(core.link(2).url), account.state.value)
            assertNull(secrets.values[SecretStore.SESSION], "the old sign-in is gone")
            assertNull(cache.stored, "as at a sign-out")

            core.signInSteps.trySend(Result.success(SignInStep.SignedIn(AccountSession(USER, "homeserver", typedPosts = true), "new")))
            runCurrent()
            assertEquals(true, assertIs<AccountState.SignedIn>(account.state.value).typedPostsGranted)
        }

    @Test
    fun signingInAgainWhileSignedOutDoesNothing() =
        runTest {
            val account = controller()
            account.start()
            runCurrent()

            val link = async { account.signInAgain() }
            runCurrent()

            assertNull(link.await())
            assertEquals(emptyList(), core.signInsTypedPosts)
        }
}
