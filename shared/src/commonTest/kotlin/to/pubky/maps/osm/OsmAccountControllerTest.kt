package to.pubky.maps.osm

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.account.MemorySecretStore
import to.pubky.maps.account.SecretStore
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class OsmAccountControllerTest {
    private val devServer = ServerEntry("OSM Dev", ServerDefaults.OSM_DEV_SERVER_URL, oauthClientId = ServerDefaults.OSM_DEV_CLIENT_ID)

    private class FakeOsmAuthClient : OsmAuthClient {
        var tokenResult: OsmTokenResult = OsmTokenResult.Token("tok-dev")
        var userResult: OsmUserResult = OsmUserResult.User(OsmUser(7L, "TestMapper"))
        var revokeResult: Boolean = true
        var exchanges = 0
        var revokes = 0
        var userReads = 0

        override suspend fun exchangeCode(
            serverUrl: String,
            clientId: String,
            code: String,
            codeVerifier: String,
        ): OsmTokenResult {
            exchanges++
            return tokenResult
        }

        override suspend fun fetchUser(
            serverUrl: String,
            accessToken: String,
        ): OsmUserResult {
            userReads++
            return userResult
        }

        override suspend fun revokeToken(
            serverUrl: String,
            clientId: String,
            accessToken: String,
        ): Boolean {
            revokes++
            return revokeResult
        }
    }

    @Test
    fun fullOAuthFlowStoresSessionAndSignsOutWithRevocation() =
        runTest {
            val secrets = MemorySecretStore()
            val auth = FakeOsmAuthClient()
            val controller =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    createVerifier = { "verifier-abc" },
                    createState = { "state-abc" },
                    createSignInId = { "signin-abc" },
                )
            controller.start()
            runCurrent()
            assertEquals(OsmAccountState.SignedOut(), controller.state.value)

            val url = controller.signIn(devServer)
            assertNotNull(url)
            assertIs<OsmAccountState.SigningIn>(controller.state.value)
            assertNotNull(secrets.values[SecretStore.OSM_PENDING_SIGN_IN])

            controller.onCallback("pubkymaps://osm?code=code-123&state=state-abc")
            runCurrent()

            val signedIn = assertIs<OsmAccountState.SignedIn>(controller.state.value)
            assertEquals("TestMapper", signedIn.user.displayName)
            assertEquals(devServer.url, signedIn.serverUrl)
            assertNull(secrets.values[SecretStore.OSM_PENDING_SIGN_IN])
            assertNotNull(secrets.values[SecretStore.OSM_SESSION])
            assertEquals(OsmNoteAuth(devServer.url, "tok-dev", userId = 7L, signInId = "signin-abc"), controller.currentAuth())

            var dropped = 0
            controller.signOut { dropped++ }
            runCurrent()

            assertEquals(1, auth.revokes)
            assertEquals(1, dropped)
            assertNull(secrets.values[SecretStore.OSM_SESSION])
            assertNull(controller.currentAuth())
            assertEquals(OsmAccountState.SignedOut(), controller.state.value)
        }

    @Test
    fun cancelledAndMismatchedCallbacksDoNotExchangeCodeOrLeakPendingFlow() =
        runTest {
            val secrets = MemorySecretStore()
            val auth = FakeOsmAuthClient()
            val controller =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    createVerifier = { "v" },
                    createState = { "expected-state" },
                )
            controller.start()
            runCurrent()

            controller.signIn(devServer)
            controller.onCallback("pubkymaps://osm?error=access_denied&state=expected-state")
            runCurrent()
            assertEquals(OsmAccountState.SignedOut("Sign-in was cancelled."), controller.state.value)
            assertEquals(0, auth.exchanges)
            assertNull(secrets.values[SecretStore.OSM_PENDING_SIGN_IN])
        }

    @Test
    fun strayWrongStateAndIncompleteCallbacksLeaveRunningFlowAndDoNotOpenAccountPage() =
        runTest {
            val secrets = MemorySecretStore()
            val auth = FakeOsmAuthClient()
            val controller =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    createVerifier = { "v" },
                    createState = { "expected-state" },
                )
            val ui = OsmAccountUi(controller) { devServer }
            controller.start()
            runCurrent()

            // No sign-in running: any callback changes nothing and does not open the account page.
            ui.onCallback("pubkymaps://osm?code=stray&state=any")
            ui.onCallback("pubkymaps://osm?error=access_denied&state=any")
            ui.onCallback("pubkymaps://osm")
            runCurrent()
            assertEquals(OsmAccountState.SignedOut(), controller.state.value)
            assertFalse(ui.showAccount.value)
            assertEquals(0, auth.exchanges)

            controller.signIn(devServer)
            runCurrent()
            assertIs<OsmAccountState.SigningIn>(controller.state.value)

            // Incomplete link and wrong state leave the running flow untouched and nothing opens.
            ui.onCallback("pubkymaps://osm")
            ui.onCallback("pubkymaps://osm?code=only-code")
            ui.onCallback("pubkymaps://osm?code=evil&state=wrong-state")
            runCurrent()
            assertIs<OsmAccountState.SigningIn>(controller.state.value)
            assertFalse(ui.showAccount.value)
            assertEquals(0, auth.exchanges)
            assertNotNull(secrets.values[SecretStore.OSM_PENDING_SIGN_IN])

            // Real callback afterwards still succeeds and opens the account page.
            ui.onCallback("pubkymaps://osm?code=real-code&state=expected-state")
            runCurrent()
            assertTrue(ui.showAccount.value)
            val signedIn = assertIs<OsmAccountState.SignedIn>(controller.state.value)
            assertEquals("TestMapper", signedIn.user.displayName)
            assertEquals(1, auth.exchanges)
            assertNull(secrets.values[SecretStore.OSM_PENDING_SIGN_IN])
        }

    @Test
    fun doubleTapOnSignInReturnsRunningFlowWithoutStartingAnother() =
        runTest {
            val secrets = MemorySecretStore()
            var generated = 0
            val controller =
                OsmAccountController(
                    authClient = FakeOsmAuthClient(),
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    createVerifier = {
                        generated++
                        "verifier-$generated"
                    },
                    createState = { "state-$generated" },
                ).apply { start() }
            runCurrent()

            val firstDeferred = async { controller.signIn(devServer) }
            val secondDeferred = async { controller.signIn(devServer) }
            runCurrent()
            val firstUrl = firstDeferred.await()
            val secondUrl = secondDeferred.await()
            assertNotNull(firstUrl)
            assertEquals(firstUrl, secondUrl)
            assertEquals(1, generated)

            controller.onCallback("pubkymaps://osm?code=ok&state=state-1")
            runCurrent()
            assertIs<OsmAccountState.SignedIn>(controller.state.value)
        }

    @Test
    fun pendingSignInSurvivesProcessRestartAndWrongStateNeverLogsOutSignedInUser() =
        runTest {
            val secrets = MemorySecretStore()
            val auth = FakeOsmAuthClient()
            val first =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    createVerifier = { "v-persisted" },
                    createState = { "s-persisted" },
                )
            first.start()
            runCurrent()
            first.signIn(devServer)
            runCurrent()

            val restored =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                )
            restored.start()
            runCurrent()
            assertIs<OsmAccountState.SigningIn>(restored.state.value)

            restored.onCallback("pubkymaps://osm?code=ok&state=s-persisted")
            runCurrent()
            assertIs<OsmAccountState.SignedIn>(restored.state.value)

            // A stray callback with a mismatched state must not drop the active session.
            restored.onCallback("pubkymaps://osm?code=evil&state=other")
            runCurrent()
            assertIs<OsmAccountState.SignedIn>(restored.state.value)
        }

    @Test
    fun revokedTokenOnRefreshOrNoteRejectionClearsSession() =
        runTest {
            val secrets = MemorySecretStore()
            secrets.values[SecretStore.OSM_SESSION] =
                encodeOsmCredentials(
                    OsmCredentials(devServer.url, devServer.name, devServer.oauthClientId!!, "tok-old", OsmUser(7L, "TestMapper")),
                )
            val auth = FakeOsmAuthClient()
            val controller =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                )
            controller.start()
            runCurrent()
            assertIs<OsmAccountState.SignedIn>(controller.state.value)
            assertEquals(0, auth.userReads)

            auth.userResult = OsmUserResult.Unauthorized
            controller.refresh()
            runCurrent()
            val ended = assertIs<OsmAccountState.SignedOut>(controller.state.value)
            assertTrue("ended" in (ended.notice ?: ""))
            assertNull(secrets.values[SecretStore.OSM_SESSION])

            // Also verify onTokenRejected ignores a different token and clears a matching one.
            secrets.values[SecretStore.OSM_SESSION] =
                encodeOsmCredentials(
                    OsmCredentials(devServer.url, devServer.name, devServer.oauthClientId, "tok-new", OsmUser(7L, "TestMapper")),
                )
            val second = OsmAccountController(auth, secrets, backgroundScope, StandardTestDispatcher(testScheduler)).apply { start() }
            runCurrent()
            second.onTokenRejected("tok-stale")
            runCurrent()
            assertIs<OsmAccountState.SignedIn>(second.state.value)

            second.onTokenRejected("tok-new")
            runCurrent()
            assertIs<OsmAccountState.SignedOut>(second.state.value)
            assertNull(secrets.values[SecretStore.OSM_SESSION])
        }

    @Test
    fun offlineSignOutStillDeletesLocalSessionAndReportsNotice() =
        runTest {
            val secrets = MemorySecretStore()
            secrets.values[SecretStore.OSM_SESSION] =
                encodeOsmCredentials(
                    OsmCredentials(devServer.url, devServer.name, devServer.oauthClientId!!, "tok-1", OsmUser(7L, "TestMapper")),
                )
            val auth = FakeOsmAuthClient().apply { revokeResult = false }
            val controller = OsmAccountController(auth, secrets, backgroundScope, StandardTestDispatcher(testScheduler)).apply { start() }
            runCurrent()

            controller.signOut()
            runCurrent()

            assertNull(secrets.values[SecretStore.OSM_SESSION])
            val out = assertIs<OsmAccountState.SignedOut>(controller.state.value)
            assertTrue("could not be revoked" in (out.notice ?: ""))
        }

    @Test
    fun signInReturnsNullWithoutHangingWhenSecretStoreWriteFails() =
        runTest {
            val secrets =
                object : SecretStore {
                    override suspend fun read(name: String): String? = null

                    override suspend fun write(
                        name: String,
                        value: String,
                    ): Unit = error("keystore unavailable")

                    override suspend fun delete(name: String) {}
                }
            val controller =
                OsmAccountController(
                    authClient = FakeOsmAuthClient(),
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    createVerifier = { "v" },
                    createState = { "s" },
                ).apply { start() }
            runCurrent()

            val deferredUrl = async { controller.signIn(devServer) }
            runCurrent()
            assertNull(deferredUrl.await())
            val out = assertIs<OsmAccountState.SignedOut>(controller.state.value)
            assertTrue("could not be saved" in (out.notice ?: ""))
        }

    @Test
    fun strayErrorCallbackWithoutMatchingStateDoesNotCancelPendingSignIn() =
        runTest {
            val secrets = MemorySecretStore()
            val controller =
                OsmAccountController(
                    authClient = FakeOsmAuthClient(),
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    createVerifier = { "v" },
                    createState = { "expected-state" },
                ).apply { start() }
            runCurrent()

            controller.signIn(devServer)
            runCurrent()

            controller.onCallback("pubkymaps://osm?error=access_denied")
            runCurrent()
            assertIs<OsmAccountState.SigningIn>(controller.state.value)

            controller.onCallback("pubkymaps://osm?error=access_denied&state=wrong")
            runCurrent()
            assertIs<OsmAccountState.SigningIn>(controller.state.value)

            controller.onCallback("pubkymaps://osm?error=access_denied&state=expected-state")
            runCurrent()
            assertEquals(OsmAccountState.SignedOut("Sign-in was cancelled."), controller.state.value)
        }

    @Test
    fun startUnblocksCurrentAuthBeforeProfileRefreshCompletes() =
        runTest {
            val secrets = MemorySecretStore()
            secrets.values[SecretStore.OSM_SESSION] =
                encodeOsmCredentials(
                    OsmCredentials(devServer.url, devServer.name, devServer.oauthClientId!!, "tok-saved", user = null),
                )
            val gate = CompletableDeferred<Unit>()
            val auth =
                object : OsmAuthClient {
                    override suspend fun exchangeCode(
                        serverUrl: String,
                        clientId: String,
                        code: String,
                        codeVerifier: String,
                    ): OsmTokenResult = OsmTokenResult.Unreachable

                    override suspend fun fetchUser(
                        serverUrl: String,
                        accessToken: String,
                    ): OsmUserResult {
                        gate.await()
                        return OsmUserResult.User(OsmUser(9L, "Refreshed"))
                    }

                    override suspend fun revokeToken(
                        serverUrl: String,
                        clientId: String,
                        accessToken: String,
                    ): Boolean = true
                }
            val controller =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    createSignInId = { "signin-legacy" },
                ).apply { start() }
            runCurrent()

            val authJob = async { controller.currentAuth() }
            runCurrent()
            assertEquals(OsmNoteAuth(devServer.url, "tok-saved", signInId = "signin-legacy"), authJob.await())

            gate.complete(Unit)
            runCurrent()
            val signedIn = assertIs<OsmAccountState.SignedIn>(controller.state.value)
            assertEquals("Refreshed", signedIn.user.displayName)
            assertEquals("signin-legacy", signedIn.signInId)
            assertEquals(OsmNoteAuth(devServer.url, "tok-saved", userId = 9L, signInId = "signin-legacy"), controller.currentAuth())
        }

    @Test
    fun signOutAccountPassesSignedOutKeyAndPassesNullAfterTokenRejection() =
        runTest {
            val secrets = MemorySecretStore()
            secrets.values[SecretStore.OSM_SESSION] =
                encodeOsmCredentials(
                    OsmCredentials(
                        serverUrl = devServer.url,
                        serverName = devServer.name,
                        clientId = devServer.oauthClientId!!,
                        accessToken = "tok-b",
                        user = OsmUser(202L, "MapperB"),
                        signInId = "signin-b",
                    ),
                )
            val controller =
                OsmAccountController(
                    authClient = FakeOsmAuthClient(),
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                ).apply { start() }
            runCurrent()

            val passed = mutableListOf<OsmAccountKey?>()
            controller.signOutAccount { passed += it }
            runCurrent()
            assertEquals(listOf<OsmAccountKey?>(OsmAccountKey(devServer.url, userId = 202L, signInId = "signin-b")), passed)

            // When session was already cleared by 401 before signOutAccount runs, callback gets null.
            controller.signOutAccount { passed += it }
            runCurrent()
            assertEquals(listOf(OsmAccountKey(devServer.url, userId = 202L, signInId = "signin-b"), null), passed)
        }

    @Test
    fun aSessionThatCannotBeDeletedStillEndsTheSignOutAndSaysSo() =
        runTest {
            val secrets = MemorySecretStore()
            secrets.values[SecretStore.OSM_SESSION] = storedSession()
            val controller =
                OsmAccountController(
                    authClient = FakeOsmAuthClient(),
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                ).apply { start() }
            runCurrent()
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.OSM_SESSION)

            val passed = mutableListOf<OsmAccountKey?>()
            controller.signOutAccount { passed += it }
            runCurrent()

            assertEquals(1, passed.size, "the account's data on the phone still goes")
            val notice = assertIs<OsmAccountState.SignedOut>(controller.state.value).notice.orEmpty()
            assertTrue(notice.contains("could not delete the OpenStreetMap sign-in"), notice)
        }

    private fun storedSession(token: String = "tok-b") =
        encodeOsmCredentials(
            OsmCredentials(
                serverUrl = devServer.url,
                serverName = devServer.name,
                clientId = devServer.oauthClientId!!,
                accessToken = token,
                user = OsmUser(202L, "MapperB"),
                signInId = "signin-b",
            ),
        )

    private val expiredNotice = "This OpenStreetMap sign-in has expired. Please sign in again."

    /** A fixed "now" for tests that restore a running sign-in kept on the phone (2026-12-31 12:00 UTC). */
    private val startTime = 1_798_718_400_000L

    private fun storedPending(startedAt: Long = startTime) =
        encodePendingOsmSignIn(PendingOsmSignIn(devServer.url, devServer.name, "client", "old-state", "old-verifier", startedAt))

    @Test
    fun aStaleRunningSignInThatCannotBeDeletedNeverStopsTheRestore() =
        runTest {
            val secrets = MemorySecretStore()
            secrets.values[SecretStore.OSM_SESSION] = storedSession()
            secrets.values[SecretStore.OSM_PENDING_SIGN_IN] = storedPending()
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.OSM_PENDING_SIGN_IN)
            val controller =
                OsmAccountController(
                    authClient = FakeOsmAuthClient(),
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                ).apply { start() }
            runCurrent()

            val signedIn = assertIs<OsmAccountState.SignedIn>(controller.state.value)
            assertEquals("MapperB", signedIn.user.displayName)
            assertEquals(OsmNoteAuth(devServer.url, "tok-b", userId = 202L, signInId = "signin-b"), controller.currentAuth())
        }

    @Test
    fun aRunningSignInThatCannotBeDeletedNeverStopsTheCallbackOrACancel() =
        runTest {
            val secrets = MemorySecretStore()
            val auth = FakeOsmAuthClient()
            val controller =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    createState = { "state-abc" },
                ).apply { start() }
            runCurrent()
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.OSM_PENDING_SIGN_IN)

            controller.signIn(devServer)
            controller.onCallback("pubkymaps://osm?code=code-123&state=state-abc")
            runCurrent()
            assertEquals(1, auth.exchanges)
            assertEquals("TestMapper", assertIs<OsmAccountState.SignedIn>(controller.state.value).user.displayName)
            assertEquals("tok-dev", controller.currentAuth()?.accessToken)

            // Signed out again, a cancelled sign-in ends signed out, and a sign-out with no session still runs its clean-up.
            controller.signOut()
            runCurrent()
            controller.signIn(devServer)
            runCurrent()
            controller.cancelSignIn()
            runCurrent()
            assertEquals(OsmAccountState.SignedOut(), controller.state.value)
            controller.signIn(devServer)
            runCurrent()
            val passed = mutableListOf<OsmAccountKey?>()
            controller.signOutAccount { passed += it }
            runCurrent()
            assertEquals(listOf<OsmAccountKey?>(null), passed)
            assertEquals(OsmAccountState.SignedOut(), controller.state.value)
        }

    @Test
    fun aSignInEndedOnThisPhoneIsNotFinishedByALateCallbackWhenItCannotBeDeleted() =
        runTest {
            // Each way a running sign-in ends in this run: Cancel, a sign-out, OpenStreetMap's own "denied" link,
            // and a code link whose exchange found no server (the same link must not be exchanged again).
            val endings: List<Pair<String, (OsmAccountController, FakeOsmAuthClient) -> Unit>> =
                listOf(
                    "cancel" to { controller, _ -> controller.cancelSignIn() },
                    "sign-out" to { controller, _ -> controller.signOut() },
                    "denied" to { controller, _ ->
                        controller.onCallback("pubkymaps://osm?error=access_denied&state=state-abc")
                    },
                    "no server" to { controller, auth ->
                        auth.tokenResult = OsmTokenResult.Unreachable
                        controller.onCallback("pubkymaps://osm?code=code-123&state=state-abc")
                    },
                )
            for ((ending, end) in endings) {
                val secrets = MemorySecretStore()
                val auth = FakeOsmAuthClient()
                val controller =
                    OsmAccountController(
                        authClient = auth,
                        secrets = secrets,
                        scope = backgroundScope,
                        io = StandardTestDispatcher(testScheduler),
                        createState = { "state-abc" },
                    ).apply { start() }
                runCurrent()
                secrets.deleteFailure = Exception("storage refuses")
                secrets.failOnly = setOf(SecretStore.OSM_PENDING_SIGN_IN)

                controller.signIn(devServer)
                runCurrent()
                end(controller, auth)
                runCurrent()
                auth.tokenResult = OsmTokenResult.Token("tok-dev")
                val exchanged = auth.exchanges
                val ended = controller.state.value
                assertIs<OsmAccountState.SignedOut>(ended, ending)
                assertNotNull(secrets.values[SecretStore.OSM_PENDING_SIGN_IN], ending)

                // The browser tab was still open: its code comes back after the sign-in ended.
                var matched = false
                controller.onCallback("pubkymaps://osm?code=code-123&state=state-abc") { matched = true }
                runCurrent()

                assertEquals(exchanged, auth.exchanges, ending)
                assertFalse(matched, ending)
                assertEquals(ended, controller.state.value, ending)
                assertNull(controller.currentAuth(), ending)
                assertNull(secrets.values[SecretStore.OSM_SESSION], ending)
            }
        }

    @Test
    fun aRejectedSessionThatCannotBeDeletedSaysBoth() =
        runTest {
            for (byRefresh in listOf(true, false)) {
                val secrets = MemorySecretStore()
                secrets.values[SecretStore.OSM_SESSION] = storedSession()
                val auth = FakeOsmAuthClient()
                val controller =
                    OsmAccountController(
                        authClient = auth,
                        secrets = secrets,
                        scope = backgroundScope,
                        io = StandardTestDispatcher(testScheduler),
                    ).apply { start() }
                runCurrent()
                secrets.deleteFailure = Exception("storage refuses")
                secrets.failOnly = setOf(SecretStore.OSM_SESSION)

                if (byRefresh) {
                    auth.userResult = OsmUserResult.Unauthorized
                    controller.refresh()
                } else {
                    controller.onTokenRejected("tok-b")
                }
                runCurrent()

                val notice = assertIs<OsmAccountState.SignedOut>(controller.state.value).notice.orEmpty()
                assertTrue(notice.startsWith("Your OpenStreetMap sign-in ended."), notice)
                assertTrue(notice.contains("could not delete the OpenStreetMap sign-in"), notice)
                assertNull(controller.currentAuth())
            }
        }

    @Test
    fun aSignOutWithNothingDeletableTriesBothAndSaysBoth() =
        runTest {
            val secrets = MemorySecretStore()
            secrets.values[SecretStore.OSM_SESSION] = storedSession()
            secrets.values[SecretStore.OSM_PENDING_SIGN_IN] = storedPending()
            val auth = FakeOsmAuthClient().apply { revokeResult = false }
            val controller =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                ).apply { start() }
            runCurrent()
            val tried = mutableListOf<String>()
            secrets.beforeDelete = { tried += it }
            secrets.deleteFailure = Exception("storage refuses")

            controller.signOut()
            runCurrent()

            assertEquals(listOf(SecretStore.OSM_SESSION, SecretStore.OSM_PENDING_SIGN_IN), tried)
            val notice = assertIs<OsmAccountState.SignedOut>(controller.state.value).notice.orEmpty()
            assertTrue(notice.contains("could not delete the OpenStreetMap sign-in"), notice)
            assertTrue(notice.contains("could not be revoked on OpenStreetMap"), notice)
            assertNull(controller.currentAuth())
        }

    /** A [MemorySecretStore] whose first [failures] reads of each secret throw, as a Keystore that does not answer. */
    private class FlakyReads(
        val store: MemorySecretStore,
        private val failures: Int,
    ) : SecretStore by store {
        val reads = mutableMapOf<String, Int>()

        override suspend fun read(name: String): String? {
            val n = reads.getOrElse(name) { 0 } + 1
            reads[name] = n
            if (n <= failures) throw IllegalStateException("Keystore did not answer")
            return store.read(name)
        }
    }

    @Test
    fun aRunningSignInWhoseFirstReadsFailIsStillFinishedByItsCallback() =
        runTest {
            val store = MemorySecretStore()
            store.values[SecretStore.OSM_PENDING_SIGN_IN] = storedPending()
            val secrets = FlakyReads(store, failures = 1)
            val auth = FakeOsmAuthClient()
            val controller =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    createSignInId = { "signin-new" },
                    now = { startTime },
                ).apply { start() }
            // The session's read and the running sign-in's read each fail once and wait.
            advanceTimeBy(OSM_SECRET_READ_RETRY)
            runCurrent()
            assertEquals(1, secrets.reads[SecretStore.OSM_PENDING_SIGN_IN], "the running sign-in's read waits too")
            assertEquals(OsmAccountState.Loading, controller.state.value)
            advanceTimeBy(OSM_SECRET_READ_RETRY)
            runCurrent()
            assertIs<OsmAccountState.SigningIn>(controller.state.value)
            assertEquals(2, secrets.reads[SecretStore.OSM_PENDING_SIGN_IN])

            controller.onCallback("pubkymaps://osm?code=code-123&state=old-state")
            runCurrent()
            assertEquals(1, auth.exchanges)
            assertEquals("TestMapper", assertIs<OsmAccountState.SignedIn>(controller.state.value).user.displayName)
            assertEquals(OsmNoteAuth(devServer.url, "tok-dev", userId = 7L, signInId = "signin-new"), controller.currentAuth())
        }

    @Test
    fun aLinkThatComesWhileTheStartWaitsToReadAgainIsAnsweredAfterTheStart() =
        runTest {
            fun waiting(
                auth: FakeOsmAuthClient,
                stored: String,
                clock: Long,
            ): Pair<OsmAccountController, FlakyReads> {
                val store = MemorySecretStore()
                store.values[SecretStore.OSM_PENDING_SIGN_IN] = stored
                val secrets = FlakyReads(store, failures = 1)
                val controller =
                    OsmAccountController(
                        authClient = auth,
                        secrets = secrets,
                        scope = backgroundScope,
                        io = StandardTestDispatcher(testScheduler),
                        now = { clock },
                    ).apply { start() }
                runCurrent()
                assertEquals(1, secrets.reads[SecretStore.OSM_SESSION], "the start waits to read the session again")
                return controller to secrets
            }

            // The running sign-in is read only after both waits; its link, sent during the first, still finishes it
            // (the queue and the wait for the restore both hold it until the start is done).
            val auth = FakeOsmAuthClient()
            val (controller, secrets) = waiting(auth, storedPending(), startTime)
            var matched = 0
            controller.onCallback("pubkymaps://osm?code=code-123&state=old-state") { matched++ }
            runCurrent()
            advanceTimeBy(OSM_SECRET_READ_RETRY)
            runCurrent()
            assertEquals(1, secrets.reads[SecretStore.OSM_PENDING_SIGN_IN], "the running sign-in's read waits too")
            assertEquals(0, matched)
            assertEquals(0, auth.exchanges)
            assertEquals(OsmAccountState.Loading, controller.state.value)
            advanceTimeBy(OSM_SECRET_READ_RETRY)
            runCurrent()
            assertEquals(1, matched)
            assertEquals(1, auth.exchanges)
            assertEquals("TestMapper", assertIs<OsmAccountState.SignedIn>(controller.state.value).user.displayName)

            // The link of a running sign-in the start drops for age: says it expired, once the start dropped it.
            val lateAuth = FakeOsmAuthClient()
            val (late, _) = waiting(lateAuth, storedPending(), startTime + 2 * 60 * 60_000L)
            var lateMatched = 0
            late.onCallback("pubkymaps://osm?code=code-123&state=old-state") { lateMatched++ }
            runCurrent()
            advanceTimeBy(OSM_SECRET_READ_RETRY)
            runCurrent()
            assertEquals(0, lateMatched)
            assertEquals(OsmAccountState.Loading, late.state.value)
            advanceTimeBy(OSM_SECRET_READ_RETRY)
            runCurrent()
            assertEquals(1, lateMatched)
            assertEquals(0, lateAuth.exchanges)
            assertEquals(OsmAccountState.SignedOut(expiredNotice), late.state.value)
        }

    @Test
    fun aSessionWhoseFirstReadFailsIsStillRestored() =
        runTest {
            val store = MemorySecretStore()
            store.values[SecretStore.OSM_SESSION] = storedSession()
            val secrets = FlakyReads(store, failures = 1)
            val controller =
                OsmAccountController(
                    authClient = FakeOsmAuthClient(),
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                ).apply { start() }
            advanceTimeBy(OSM_SECRET_READ_RETRY)
            runCurrent()

            assertEquals("MapperB", assertIs<OsmAccountState.SignedIn>(controller.state.value).user.displayName)
            assertEquals("tok-b", controller.currentAuth()?.accessToken)
        }

    @Test
    fun aReadThatFailsIsTriedAgainOnlyAfterAShortWait() =
        runTest {
            val store = MemorySecretStore()
            store.values[SecretStore.OSM_SESSION] = storedSession()
            val secrets = FlakyReads(store, failures = 1)
            val controller =
                OsmAccountController(
                    authClient = FakeOsmAuthClient(),
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                ).apply { start() }
            runCurrent()
            assertEquals(1, secrets.reads[SecretStore.OSM_SESSION], "a Keystore that did not answer is not asked again at once")
            assertEquals(OsmAccountState.Loading, controller.state.value)

            advanceTimeBy(OSM_SECRET_READ_RETRY - 1.milliseconds)
            runCurrent()
            assertEquals(1, secrets.reads[SecretStore.OSM_SESSION])

            advanceTimeBy(1.milliseconds)
            runCurrent()
            assertEquals(2, secrets.reads[SecretStore.OSM_SESSION])
            assertEquals("MapperB", assertIs<OsmAccountState.SignedIn>(controller.state.value).user.displayName)
        }

    @Test
    fun aSignInThatCannotBeReadTwiceStartsSignedOutWithANotice() =
        runTest {
            val store = MemorySecretStore()
            store.values[SecretStore.OSM_SESSION] = storedSession()
            val secrets = FlakyReads(store, failures = 2)
            val controller =
                OsmAccountController(
                    authClient = FakeOsmAuthClient(),
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                ).apply { start() }
            advanceTimeBy(OSM_SECRET_READ_RETRY)
            runCurrent()

            val notice = assertIs<OsmAccountState.SignedOut>(controller.state.value).notice.orEmpty()
            assertTrue(notice.contains("could not be read") && notice.contains("Restart the app"), notice)
            assertEquals(2, secrets.reads[SecretStore.OSM_SESSION])
            assertNull(controller.currentAuth())
            assertNotNull(store.values[SecretStore.OSM_SESSION], "a sign-in that could not be read stays for the next start")
        }

    @Test
    fun aRunningSignInIsRestoredWithinAnHourOfItsStartAndDroppedAfter() =
        runTest {
            val minute = 60_000L
            // Kept on the phone (restored, callback finishes it) up to the limit, either way of the clock.
            for (offset in listOf(0L, 59 * minute, 60 * minute, -5 * minute)) {
                val secrets = MemorySecretStore()
                secrets.values[SecretStore.OSM_PENDING_SIGN_IN] = storedPending()
                val auth = FakeOsmAuthClient()
                val controller =
                    OsmAccountController(
                        authClient = auth,
                        secrets = secrets,
                        scope = backgroundScope,
                        io = StandardTestDispatcher(testScheduler),
                        now = { startTime + offset },
                    ).apply { start() }
                runCurrent()
                assertIs<OsmAccountState.SigningIn>(controller.state.value, "offset $offset")
                controller.onCallback("pubkymaps://osm?code=code-123&state=old-state")
                runCurrent()
                assertEquals(1, auth.exchanges, "offset $offset")
                assertIs<OsmAccountState.SignedIn>(controller.state.value, "offset $offset")
            }
            // Older than the hour, far ahead of the clock, or stored before the app kept its start: dropped.
            for ((name, stored, offset) in listOf(
                Triple("61 minutes", storedPending(), 61 * minute),
                Triple("a day", storedPending(), 24 * 60 * minute),
                Triple("clock 2 hours behind", storedPending(), -120 * minute),
                Triple("no start kept", storedPending(startedAt = 0L), 0L),
            )) {
                val secrets = MemorySecretStore()
                secrets.values[SecretStore.OSM_PENDING_SIGN_IN] = stored
                val auth = FakeOsmAuthClient()
                val controller =
                    OsmAccountController(
                        authClient = auth,
                        secrets = secrets,
                        scope = backgroundScope,
                        io = StandardTestDispatcher(testScheduler),
                        now = { startTime + offset },
                    ).apply { start() }
                runCurrent()
                assertEquals(OsmAccountState.SignedOut(), controller.state.value, name)
                assertNull(secrets.values[SecretStore.OSM_PENDING_SIGN_IN], name)
                // Its link comes back: never exchanged, but the page comes back once and says why.
                var matched = 0
                controller.onCallback("pubkymaps://osm?code=code-123&state=old-state") { matched++ }
                runCurrent()
                assertEquals(1, matched, name)
                assertEquals(0, auth.exchanges, name)
                assertEquals(OsmAccountState.SignedOut(expiredNotice), controller.state.value, name)
                controller.onCallback("pubkymaps://osm?code=code-123&state=old-state") { matched++ }
                runCurrent()
                assertEquals(1, matched, name)
                assertEquals(0, auth.exchanges, name)
            }
        }

    @Test
    fun onlyTheLinkOfTheDroppedSignInSaysItExpired() =
        runTest {
            fun dropped(
                auth: FakeOsmAuthClient,
                secrets: MemorySecretStore = MemorySecretStore(),
            ) = OsmAccountController(
                authClient = auth,
                secrets = secrets.apply { values[SecretStore.OSM_PENDING_SIGN_IN] = storedPending() },
                scope = backgroundScope,
                io = StandardTestDispatcher(testScheduler),
                createState = { "new-state" },
                now = { startTime + 2 * 60 * 60_000L },
            ).apply { start() }

            // A link of another sign-in, or one without its state, stays ignored.
            val auth = FakeOsmAuthClient()
            val controller = dropped(auth)
            runCurrent()
            var matched = false
            for (link in listOf(
                "pubkymaps://osm?code=code-123&state=other",
                "pubkymaps://osm?code=code-123",
                "pubkymaps://osm?error=access_denied",
            )) {
                controller.onCallback(link) { matched = true }
                runCurrent()
                assertFalse(matched, link)
                assertEquals(OsmAccountState.SignedOut(), controller.state.value, link)
            }
            controller.onCallback("pubkymaps://osm?code=code-123&state=old-state") { matched = true }
            runCurrent()
            assertTrue(matched, "the stray links left the dropped sign-in's notice")
            assertEquals(OsmAccountState.SignedOut(expiredNotice), controller.state.value)
            assertEquals(0, auth.exchanges)

            // Refused in the browser: says so, as for a running sign-in.
            val refused = dropped(FakeOsmAuthClient())
            runCurrent()
            matched = false
            refused.onCallback("pubkymaps://osm?error=access_denied&state=old-state") { matched = true }
            runCurrent()
            assertTrue(matched)
            assertEquals(OsmAccountState.SignedOut("Sign-in was cancelled."), refused.state.value)

            // Any other error from OpenStreetMap: says it did not complete, as for a running sign-in; once only.
            val failed = dropped(FakeOsmAuthClient())
            runCurrent()
            var failedMatched = 0
            val errorLink = "pubkymaps://osm?error=server_error&state=old-state"
            failed.onCallback(errorLink) { failedMatched++ }
            runCurrent()
            assertEquals(1, failedMatched)
            val didNotComplete = OsmAccountState.SignedOut("OpenStreetMap did not complete the sign-in.")
            assertEquals(didNotComplete, failed.state.value)
            failed.onCallback(errorLink) { failedMatched++ }
            runCurrent()
            assertEquals(1, failedMatched, "the same error link a second time is a stray one")
            assertEquals(didNotComplete, failed.state.value)

            // A new sign-in that could not be stored did not start: the old link still says why.
            val brokenStore = MemorySecretStore()
            val unsaved = dropped(FakeOsmAuthClient(), brokenStore)
            runCurrent()
            brokenStore.writeFailure = Exception("storage refuses")
            assertNull(unsaved.signIn(devServer))
            runCurrent()
            unsaved.onCallback("pubkymaps://osm?code=code-123&state=old-state")
            runCurrent()
            assertEquals(OsmAccountState.SignedOut(expiredNotice), unsaved.state.value)

            // A new sign-in started: the old link is a stray one and leaves it running.
            val retried = dropped(auth)
            runCurrent()
            assertNotNull(retried.signIn(devServer))
            runCurrent()
            matched = false
            retried.onCallback("pubkymaps://osm?code=code-123&state=old-state") { matched = true }
            runCurrent()
            assertFalse(matched)
            assertIs<OsmAccountState.SigningIn>(retried.state.value)
            retried.onCallback("pubkymaps://osm?code=code-456&state=new-state")
            runCurrent()
            assertEquals(1, auth.exchanges)
            assertIs<OsmAccountState.SignedIn>(retried.state.value)
        }

    @Test
    fun aCancelledSignInThePhoneCannotDeleteIsNotBackAfterAnHour() =
        runTest {
            var clock = startTime
            val secrets = MemorySecretStore()
            val auth = FakeOsmAuthClient()
            val first =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    createState = { "state-abc" },
                    now = { clock },
                ).apply { start() }
            runCurrent()
            secrets.deleteFailure = Exception("storage refuses")
            secrets.failOnly = setOf(SecretStore.OSM_PENDING_SIGN_IN)
            first.signIn(devServer)
            runCurrent()
            first.cancelSignIn()
            runCurrent()
            assertNotNull(secrets.values[SecretStore.OSM_PENDING_SIGN_IN])

            // Each later start, still unable to delete it: within the hour it shows again (as the docs say), then never.
            fun restart() =
                OsmAccountController(
                    authClient = auth,
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { clock },
                ).apply { start() }
            clock = startTime + 30 * 60_000L
            val soon = restart()
            runCurrent()
            assertIs<OsmAccountState.SigningIn>(soon.state.value)

            clock = startTime + 61 * 60_000L
            for (run in 1..2) {
                val later = restart()
                runCurrent()
                assertEquals(OsmAccountState.SignedOut(), later.state.value, "start $run")
                later.onCallback("pubkymaps://osm?code=code-123&state=state-abc")
                runCurrent()
                assertEquals(0, auth.exchanges, "start $run")
                assertEquals(OsmAccountState.SignedOut(expiredNotice), later.state.value, "start $run")
                assertNotNull(secrets.values[SecretStore.OSM_PENDING_SIGN_IN], "start $run: the phone still cannot delete it")
            }
        }

    @Test
    fun aNewSignInStoresWhenItStarted() =
        runTest {
            val secrets = MemorySecretStore()
            val controller =
                OsmAccountController(
                    authClient = FakeOsmAuthClient(),
                    secrets = secrets,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { startTime },
                ).apply { start() }
            runCurrent()
            controller.signIn(devServer)
            runCurrent()
            val stored = assertNotNull(secrets.values[SecretStore.OSM_PENDING_SIGN_IN]?.let(::decodePendingOsmSignIn))
            assertEquals(startTime, stored.startedAt)
        }
}
