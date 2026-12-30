package to.pubky.maps.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.status.ServiceHealth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Who signed out stays signed out, also when the phone's storage refuses a step or the app ends in
 * the middle, and a new sign-in is never touched by an old one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SignOutStorageTest {
    private val secrets = MemorySecretStore()
    private val cache = MemoryAccountCache()
    private var core = FakePubkyCore()

    private fun TestScope.controller(): AccountController =
        AccountController(
            createCore = { core },
            secrets = secrets,
            cache = cache,
            health = ServiceHealth(),
            scope = backgroundScope,
            io = StandardTestDispatcher(testScheduler),
            now = { 1_000L },
            webPages = FakeWebPagePlaces(),
        )

    /** A new process: a new core, the same storage. */
    private fun TestScope.restarted(): AccountController {
        core = FakePubkyCore()
        return controller().also {
            it.start()
            runCurrent()
        }
    }

    private fun TestScope.signedIn(): AccountController {
        secrets.values[SecretStore.SESSION] = "grant-secret"
        cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
        core.restore = { AccountSession(USER, "homeserver") }
        return controller().also {
            it.start()
            runCurrent()
            assertIs<AccountState.SignedIn>(it.state.value)
        }
    }

    private suspend fun TestScope.signIn(account: AccountController): String? {
        val link = async { account.signIn() }
        runCurrent()
        return link.await()
    }

    private fun approve(secret: String = "new-secret") {
        core.signInSteps.trySend(Result.success(SignInStep.SignedIn(AccountSession(OTHER_USER, "homeserver"), secret)))
    }

    private fun notice(account: AccountController): String = assertIs<AccountState.SignedOut>(account.state.value).notice.orEmpty()

    @Test
    fun aSessionThatCannotBeDeletedIsNeverRestoredAfterARestart() =
        runTest {
            val account = signedIn()
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.SESSION)

            account.signOut()
            runCurrent()
            assertTrue(notice(account).contains("could not delete everything yet"), notice(account))
            assertNull(cache.stored, "the other steps still ran")
            assertEquals("grant-secret", secrets.values[SecretStore.SESSION])

            val again = restarted()
            assertTrue(notice(again).contains("tries again at the next start"), notice(again))
            assertEquals(emptyList(), core.restored, "the session is not even read")

            secrets.deleteFailure = null
            val third = restarted()
            assertTrue(notice(third).contains("Pubky Ring may still list"), notice(third))
            assertEquals(emptyMap(), secrets.values.toMap())
            assertEquals(core.link(1).url, signIn(third), "a sign-in can start again")
            assertIs<AccountState.SigningIn>(third.state.value)
        }

    @Test
    fun theAppEndingAfterAnyStepOfTheSignOutStaysSignedOut() =
        runTest {
            val account = signedIn()
            secrets.values[SecretStore.PENDING_SIGN_IN] = "state9"
            // What the storage holds during the revoke and as each delete starts: the app may end right there.
            val moments = mutableListOf<Map<String, String>>()
            core.signOutResult = {
                moments += secrets.values.toMap()
                true
            }
            secrets.beforeDelete = { moments += secrets.values.toMap() }

            account.signOut()
            runCurrent()
            assertEquals(AccountState.SignedOut(), account.state.value)
            assertTrue(moments.size >= 4, "$moments")
            assertTrue(moments.all { SecretStore.SIGNED_OUT in it }, "the mark comes before the revoke and every delete")

            secrets.beforeDelete = {}
            for (moment in moments) {
                secrets.values.clear()
                secrets.values.putAll(moment)
                cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())

                val again = restarted()

                assertTrue(notice(again).contains("Pubky Ring may still list"), "$moment: ${notice(again)}")
                assertEquals(emptyList(), core.restored)
                assertNull(core.current, "the sign-in is not resumed")
                assertEquals(emptyMap(), secrets.values.toMap())
                assertNull(cache.stored)
            }
        }

    @Test
    fun underAMarkTheStorageKeepsNoSignInStarts() =
        runTest {
            secrets.values[SecretStore.SIGNED_OUT] = ""
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.SIGNED_OUT)
            val account = restarted()
            assertTrue(notice(account).contains("could not delete everything yet"), notice(account))

            assertNull(signIn(account))

            assertTrue(notice(account).contains("cannot start"), notice(account))
            assertNull(core.current, "no sign-in started")
            assertNull(secrets.values[SecretStore.PENDING_SIGN_IN])
        }

    @Test
    fun aMarkTheStorageNowDeletesLetsASignInStartThatSurvivesARestart() =
        runTest {
            secrets.values[SecretStore.SIGNED_OUT] = ""
            secrets.deleteFailure = Exception("storage refuses")
            val account = restarted()
            secrets.deleteFailure = null
            account.onForeground()

            assertEquals(core.link(1).url, signIn(account))
            approve()
            runCurrent()
            assertIs<AccountState.SignedIn>(account.state.value)
            assertNull(secrets.values[SecretStore.SIGNED_OUT])

            val again = restarted()
            assertEquals(listOf("new-secret"), core.restored)
            assertIs<AccountState.SignedIn>(again.state.value)
        }

    @Test
    fun aSignInCancelledAsRingApprovesItIsNotTakenOverByTheNextOne() =
        runTest {
            val account = controller()
            account.start()
            account.onForeground()
            signIn(account)
            val handOut = CompletableDeferred<Unit>()
            core.handOut = handOut
            approve(secret = "old-secret")
            runCurrent()

            account.cancelSignIn()
            runCurrent()
            // The core installs the approval as the cancelled wait ends.
            handOut.complete(Unit)
            runCurrent()
            assertTrue(notice(account).contains("Pubky Ring may still list"), notice(account))
            assertNull(core.installed, "forgotten on the phone")

            core.handOut = null
            signIn(account)
            runCurrent()

            assertIs<AccountState.SigningIn>(account.state.value)
            assertNull(secrets.values[SecretStore.SESSION])
        }

    @Test
    fun anApprovalThatCannotBeStoredSaysSoAndIsSignedOutAfterARestart() =
        runTest {
            val account = controller()
            account.start()
            account.onForeground()
            signIn(account)
            secrets.writeFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.SESSION)
            val forgotten = core.forgotten

            approve()
            runCurrent()

            val notice = notice(account)
            assertTrue(notice.contains("could not be stored") && notice.contains("Pubky Ring may still list"), notice)
            assertNull(secrets.values[SecretStore.PENDING_SIGN_IN])
            assertEquals(forgotten + 1, core.forgotten, "forgotten on the phone")

            val again = restarted()
            assertEquals(AccountState.SignedOut(), again.state.value)
            assertNull(core.current, "the sign-in is not resumed")
        }

    @Test
    fun anApprovalStoredButNotFinishedIsSignedOutAfterARestart() =
        runTest {
            val account = controller()
            account.start()
            account.onForeground()
            signIn(account)
            // The session is written, then the running sign-in cannot be deleted (nor later).
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.PENDING_SIGN_IN)

            approve()
            runCurrent()
            assertTrue(notice(account).contains("could not be stored"), notice(account))

            val again = restarted()
            assertIs<AccountState.SignedOut>(again.state.value)
            assertEquals(emptyList(), core.restored, "the session that was written is not restored")
            assertNull(secrets.values[SecretStore.SESSION])
        }

    @Test
    fun aStaleSignInThatCannotBeDeletedDoesNotStopTheRestore() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            secrets.values[SecretStore.PENDING_SIGN_IN] = "state9"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            secrets.deleteFailure = Exception("storage refuses")
            val account = controller()

            account.start()
            runCurrent()

            assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(listOf("grant-secret"), core.restored)
        }

    @Test
    fun aRelayChangeThatCannotBeStoredDoesNotResumeTheOldSignInAfterARestart() =
        runTest {
            val account = controller()
            account.start()
            account.onForeground()
            signIn(account)
            secrets.writeFailure = Exception("storage refuses")

            core.signInSteps.trySend(Result.success(SignInStep.RelayChanged(core.link(2))))
            runCurrent()
            assertTrue(notice(account).contains("could not be stored"), notice(account))

            secrets.writeFailure = null
            val again = restarted()
            assertEquals(AccountState.SignedOut(), again.state.value)
            assertNull(core.current)
        }

    @Test
    fun signingInAgainStopsAtAnIncompleteSignOut() =
        runTest {
            val account = signedIn()
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.SESSION)

            val result = async { account.signInAgain { false } }
            runCurrent()

            assertEquals(SignInAgain.SignedOutOnly, result.await())
            assertTrue(notice(account).contains("could not delete everything yet"), notice(account))
            assertNull(core.current, "no new sign-in under what is left")
        }

    @Test
    fun signingInAgainWithASessionNeverRestoredSaysRingStillListsIt() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            val account = controller()
            account.start()
            runCurrent()

            val result = async { account.signInAgain { false } }
            runCurrent()

            assertEquals(SignInAgain.SignedOutOnly, result.await())
            assertTrue(notice(account).contains("could not be revoked"), notice(account))
        }

    @Test
    fun noRestoreStartsWhileSigningOut() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(1, core.restored.size)
            core.restore = { AccountSession(USER, "homeserver") }

            // The network comes back as the sign-out starts.
            account.signOut()
            account.onNetworkAvailable()
            runCurrent()

            assertEquals(1, core.restored.size, "the session being signed out is not restored")
            assertIs<AccountState.SignedOut>(account.state.value)
            assertNull(secrets.values[SecretStore.SESSION])
        }
}
