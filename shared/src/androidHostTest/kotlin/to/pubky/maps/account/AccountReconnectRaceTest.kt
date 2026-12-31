package to.pubky.maps.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.status.ServiceHealth
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Multi-threaded [AccountController.retryLater] race checks against `signOut` on real threads.
 */
class AccountReconnectRaceTest {
    private fun runAfterSignedOutWithWokenRetry(
        block: suspend (
            account: AccountController,
            secrets: MemorySecretStore,
            core: FakePubkyCore,
            joinRetry: suspend () -> Unit,
            releaseRetry: () -> Unit,
        ) -> Unit,
    ) = runBlocking {
        val executor = Executors.newFixedThreadPool(2)
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val secrets = MemorySecretStore()
            secrets.values[SecretStore.SESSION] = "grant-secret"
            val cache = MemoryAccountCache()
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            val core = FakePubkyCore()
            val account =
                AccountController(
                    createCore = { core },
                    secrets = secrets,
                    cache = cache,
                    health = ServiceHealth(),
                    scope = scope,
                    io = dispatcher,
                    now = { 1_000L },
                    webPages = FakeWebPagePlaces(),
                    retryDelays = listOf(10.milliseconds),
                )
            val actionsJob =
                scope.coroutineContext.job.children
                    .single()
            val woke = CountDownLatch(1)
            val release = CountDownLatch(1)
            account.onRetryWoke = {
                woke.countDown()
                check(release.await(10, TimeUnit.SECONDS)) { "release latch timed out" }
            }
            try {
                // Foreground first: called after start, its immediate retry can run after the first restore
                // failed but before that failure is handled, and restore a second time.
                account.onForeground()
                account.start()
                assertTrue(woke.await(10, TimeUnit.SECONDS), "retry never woke")
                val pendingJobs =
                    scope.coroutineContext.job.children
                        .filter { it !== actionsJob }
                        .toList()
                assertTrue(pendingJobs.isNotEmpty(), "retry job missing")
                assertEquals(listOf("grant-secret"), core.restored)
                assertIs<AccountState.SignedIn>(account.state.value)
                block(
                    account,
                    secrets,
                    core,
                    { pendingJobs.forEach { it.join() } },
                    { release.countDown() },
                )
            } finally {
                release.countDown()
            }
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun aRetryWakingAfterSignedOutWithAnUndeletableSessionNeverRestoresIt() =
        runAfterSignedOutWithWokenRetry { account, secrets, core, joinRetry, releaseRetry ->
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.SESSION)
            core.restore = { secret ->
                val restored = AccountSession(USER, "homeserver")
                core.installed = SignInStep.SignedIn(restored, secret)
                restored
            }

            account.signOut()
            withTimeout(10.seconds) { account.state.first { it is AccountState.SignedOut } }
            assertEquals("grant-secret", secrets.values[SecretStore.SESSION])
            assertTrue(SecretStore.SIGNED_OUT in secrets.values)

            releaseRetry()
            withTimeout(10.seconds) { joinRetry() }
            assertEquals(SignInAgain.NotSignedIn, withTimeout(10.seconds) { account.signInAgain { false } })

            assertEquals(listOf("grant-secret"), core.restored, "no restore runs after sign-out")
            assertNull(core.installed, "old session is not installed in the core")
            val signedOut = assertIs<AccountState.SignedOut>(account.state.value)
            assertTrue(signedOut.notice.orEmpty().contains("could not delete everything yet"), signedOut.notice)
        }

    @Test
    fun aRetryWakingAfterSignedOutThenANewSignInNeverSignsIntoTheOldSession() =
        runAfterSignedOutWithWokenRetry { account, secrets, core, joinRetry, releaseRetry ->
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.SESSION)
            val restoreGate = CompletableDeferred<Unit>()
            core.restore = { secret ->
                withTimeoutOrNull(5.seconds) { restoreGate.await() }
                val restored = AccountSession(USER, "homeserver")
                core.installed = SignInStep.SignedIn(restored, secret)
                restored
            }

            account.signOut()
            withTimeout(10.seconds) { account.state.first { it is AccountState.SignedOut } }

            releaseRetry()
            withTimeout(10.seconds) { joinRetry() }
            assertEquals(SignInAgain.NotSignedIn, withTimeout(10.seconds) { account.signInAgain { false } })

            secrets.deleteFailure = null
            val link = requireNotNull(withTimeout(10.seconds) { account.signIn() })
            assertEquals(core.link(1).url, link)
            assertIs<AccountState.SigningIn>(account.state.value)

            // If a restore started while signed out, it would install the old session right here.
            restoreGate.complete(Unit)
            account.onForeground()
            assertEquals(link, withTimeout(10.seconds) { account.signIn() })

            assertEquals(listOf("grant-secret"), core.restored)
            assertNull(core.installed)
            assertEquals(AccountState.SigningIn(link = link), account.state.value)
            assertNull(secrets.values[SecretStore.SESSION])

            core.signInSteps.trySend(
                Result.success(SignInStep.SignedIn(AccountSession(OTHER_USER, "homeserver"), "new-secret")),
            )
            val signedIn =
                withTimeout(10.seconds) {
                    account.state.first { it is AccountState.SignedIn }
                } as AccountState.SignedIn
            assertEquals(OTHER_USER, signedIn.user.publicKey)
        }
}
