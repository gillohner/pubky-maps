package to.pubky.maps.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    private val health = ServiceHealth()
    private var core = FakePubkyCore()

    private fun TestScope.controller(secretStore: SecretStore = secrets): AccountController =
        AccountController(
            createCore = { core },
            secrets = secretStore,
            cache = cache,
            health = health,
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

    @Test
    fun offlineStartWithNothingCachedStillSignsInWhenNetworkReturns() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(AccountState.Loading, account.state.value)
            assertEquals(listOf("grant-secret"), core.restored)

            core.restore = { AccountSession(USER, "homeserver") }
            account.onNetworkAvailable()
            runCurrent()

            val signedIn = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(USER, signedIn.user.publicKey)
            assertEquals(Connection.Online, signedIn.connection)
            assertEquals(listOf("grant-secret", "grant-secret"), core.restored)
        }

    @Test
    fun unavailableStaysUnavailableAcrossForegroundAndNetworkReturn() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            var creates = 0
            val account =
                AccountController(
                    createCore = {
                        creates++
                        throw Error("libpubky_maps_core.so not found")
                    },
                    secrets = secrets,
                    cache = cache,
                    health = ServiceHealth(),
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { 1_000L },
                    webPages = FakeWebPagePlaces(),
                )
            account.start()
            runCurrent()
            assertIs<AccountState.Unavailable>(account.state.value)

            account.onForeground()
            account.onNetworkAvailable()
            account.refresh()
            account.refreshAfterChange()
            account.prepareSignIn()
            runCurrent()

            assertIs<AccountState.Unavailable>(account.state.value)
            assertNull(signIn(account))
            assertEquals(1, creates)
        }

    @Test
    fun loadingFailureToSignedOutNeverRestoresOnNetworkReturn() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(AccountState.Loading, account.state.value)
            assertEquals(1, core.restored.size)

            account.start(prepare = { throw IllegalStateException("storage error") })
            runCurrent()
            assertIs<AccountState.SignedOut>(account.state.value)

            // Even if Homeserver remained marked missing, SignedOut must not reconnect or restore.
            health.failed(ServicePart.Homeserver)
            core.restore = { AccountSession(USER, "homeserver") }
            account.onNetworkAvailable()
            runCurrent()

            assertEquals(1, core.restored.size, "signed-out state does not reconnect or restore")
            assertIs<AccountState.SignedOut>(account.state.value)
        }

    @Test
    fun restoreNeverReadsOrRestoresUnderASignedOutMark() =
        runTest {
            val reads = mutableListOf<String>()
            val trackedSecrets =
                object : SecretStore by secrets {
                    override suspend fun read(name: String): String? {
                        reads += name
                        return secrets.read(name)
                    }
                }
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            val account = controller(secretStore = trackedSecrets)
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(1, core.restored.size)
            reads.clear()

            // Mark appears on disk before a reconnect runs; SESSION is neither read nor restored.
            secrets.values[SecretStore.SIGNED_OUT] = ""
            core.restore = { AccountSession(USER, "homeserver") }
            account.onNetworkAvailable()
            runCurrent()

            assertFalse(SecretStore.SESSION in reads, "SESSION must not be read when SIGNED_OUT exists")
            assertEquals(1, core.restored.size, "restore skips reading/restoring when SIGNED_OUT mark exists")
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)
        }

    @Test
    fun anInFlightRestoreWhenASignInStartsNeverInstallsItsSession() =
        runTest {
            inFlightRestoreAcrossSignIn(nonCancellable = false)
        }

    @Test
    fun aNonCancellableInFlightRestoreWhenASignInStartsNeverInstallsItsSession() =
        runTest {
            inFlightRestoreAcrossSignIn(nonCancellable = true)
        }

    private suspend fun TestScope.inFlightRestoreAcrossSignIn(nonCancellable: Boolean) {
        secrets.values.clear()
        secrets.values[SecretStore.SESSION] = "grant-secret"
        cache.stored = null
        core = FakePubkyCore()
        val restoreStarted = CompletableDeferred<Unit>()
        val restoreGate = CompletableDeferred<Unit>()
        core.restore = { secret ->
            restoreStarted.complete(Unit)
            if (nonCancellable) {
                withContext(NonCancellable) {
                    restoreGate.await()
                    val session = AccountSession(USER, "homeserver")
                    core.installed = SignInStep.SignedIn(session, secret)
                    session
                }
            } else {
                restoreGate.await()
                val session = AccountSession(USER, "homeserver")
                core.installed = SignInStep.SignedIn(session, secret)
                session
            }
        }
        val account = controller()
        account.start()
        runCurrent()
        assertEquals(AccountState.Loading, account.state.value)
        assertTrue(restoreStarted.isCompleted)

        // Loading transitions to SignedOut while restoreJob is suspended inside core.restoreSession.
        account.start(prepare = { throw IllegalStateException("storage error") })
        val signInDeferred = async { account.signIn() }
        runCurrent()
        restoreGate.complete(Unit)
        runCurrent()

        val link = requireNotNull(signInDeferred.await())
        assertEquals(core.link(1).url, link)
        account.onForeground()
        runCurrent()

        assertNull(core.installed, "in-flight restore did not leave the old session installed")
        assertEquals(AccountState.SigningIn(link = link), account.state.value)
    }

    @Test
    fun aSignOutWithBrokenWritesAndUndeletableSessionStillLeavesTheMark() =
        runTest {
            val account = signedIn()
            secrets.writeFailure = IllegalStateException("keystore down")
            secrets.readFailure = IllegalStateException("keystore down")
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.SESSION, SecretStore.SIGNED_OUT)

            account.signOut()
            runCurrent()

            assertTrue(SecretStore.SIGNED_OUT in secrets.values, "the mark does not need SecretStore.write")
            assertTrue(notice(account).contains("tries again at the next start"), notice(account))
            assertFalse(notice(account).contains("sign out again"), notice(account))

            val again = restarted()
            assertEquals(emptyList(), core.restored, "the signed-out session is not restored")
            assertTrue(notice(again).contains("tries again at the next start"), notice(again))
        }

    @Test
    fun aSignOutWhoseMarkAndSessionDeleteBothFailWarnsTheUser() =
        runTest {
            val account = signedIn()
            secrets.markFailure = Exception("disk full")
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.SESSION, SecretStore.SIGNED_OUT)

            account.signOut()
            runCurrent()

            assertFalse(SecretStore.SIGNED_OUT in secrets.values)
            assertTrue(notice(account).contains("If the app signs you in at its next start, sign out again."), notice(account))
        }
}
