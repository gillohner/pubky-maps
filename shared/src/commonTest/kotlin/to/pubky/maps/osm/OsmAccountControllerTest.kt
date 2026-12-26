package to.pubky.maps.osm

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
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
                    OsmCredentials(devServer.url, devServer.name, devServer.oauthClientId!!, "tok-new", OsmUser(7L, "TestMapper")),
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
}
