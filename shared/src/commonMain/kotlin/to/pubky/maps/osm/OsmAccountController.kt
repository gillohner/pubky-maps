package to.pubky.maps.osm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.account.SecretStore
import to.pubky.maps.config.ServerEntry
import kotlin.concurrent.Volatile
import kotlin.math.absoluteValue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

/** What the UI shows for the user's OpenStreetMap account. Never holds the OAuth access token. */
sealed interface OsmAccountState {
    /** Reading any saved OpenStreetMap sign-in from the phone. */
    data object Loading : OsmAccountState

    /** Not signed in. [notice] says why the last sign-in or sign-out needs attention. */
    data class SignedOut(
        val notice: String? = null,
    ) : OsmAccountState

    /** Waiting for the user to approve OAuth 2 in the browser tab. */
    data class SigningIn(
        val authorizeUrl: String,
        val serverName: String,
        val serverUrl: String,
    ) : OsmAccountState {
        override fun toString(): String = "SigningIn(authorizeUrl=<redacted>, serverName=$serverName, serverUrl=$serverUrl)"
    }

    /** Signed in on [serverUrl] as [user]. */
    data class SignedIn(
        val user: OsmUser,
        val serverName: String,
        val serverUrl: String,
        val refreshing: Boolean = false,
        val signingOut: Boolean = false,
        val signInId: String? = null,
    ) : OsmAccountState {
        /** Non-secret account identity for matching waiting notes and edits belonging to this session. */
        fun accountKey(): OsmAccountKey = OsmAccountKey(serverUrl = serverUrl, userId = user.id, signInId = signInId)
    }
}

/** Non-secret identity of an OpenStreetMap sign-in account/session (never carries an access token). */
data class OsmAccountKey(
    val serverUrl: String,
    val userId: Long? = null,
    val signInId: String? = null,
)

/** Bearer credentials used by [HttpOsmNotes] and [HttpOsmEdits] for a matching [serverUrl]; [toString] is redacted. */
data class OsmNoteAuth(
    val serverUrl: String,
    val accessToken: String,
    val userId: Long? = null,
    val signInId: String? = null,
) {
    /** Non-secret account identity for scoping outbox operations without passing tokens. */
    fun accountKey(): OsmAccountKey = OsmAccountKey(serverUrl = serverUrl, userId = userId, signInId = signInId)

    override fun toString(): String = "OsmNoteAuth(serverUrl=$serverUrl, userId=$userId, accessToken=<redacted>)"
}

private const val OSM_SESSION_ENDED = "Your OpenStreetMap sign-in ended. Please sign in again."
private const val OSM_NOT_REVOKED_ON_SERVER =
    "The sign-in could not be revoked on OpenStreetMap; you can revoke it in your OpenStreetMap account settings."
private const val OSM_NOT_REVOKED = "Signed out on this phone. $OSM_NOT_REVOKED_ON_SERVER"
private const val OSM_NOT_DELETED = "Signed out, but this phone could not delete the OpenStreetMap sign-in"
private const val OSM_FALLBACK_NAME = "OpenStreetMap user"
private const val OSM_SIGN_IN_EXPIRED = "This OpenStreetMap sign-in has expired. Please sign in again."

/**
 * How long after its start a running sign-in kept on the phone is restored at the next app start.
 * An older one is dropped (signed out): it is one the phone could not delete when it ended, or a
 * browser tab long left alone, whose OpenStreetMap code has expired (codes last minutes). The hour
 * leaves room to create an OpenStreetMap account and confirm its email in the same tab.
 */
private val OSM_PENDING_SIGN_IN_MAX_AGE: Duration = 1.hours

/**
 * The wait before a stored secret whose read threw is read again at start, so a Keystore busy for a
 * moment can answer; short, because the queue holds the user's taps on the page until the start is done.
 */
internal val OSM_SECRET_READ_RETRY: Duration = 250.milliseconds

/**
 * Manages the optional OpenStreetMap OAuth 2 sign-in: PKCE S256 in a browser tab, token exchange,
 * encrypted storage in [SecretStore], user profile details, and revocation on sign-out.
 *
 * State changes run in order on a single queue so callbacks, sign-out and 401 token rejections never
 * interleave. Access tokens stay inside the controller and [SecretStore]; [state] never exposes them.
 */
class OsmAccountController(
    private val authClient: OsmAuthClient,
    private val secrets: SecretStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val createVerifier: () -> String = ::generatePkceVerifier,
    private val createState: () -> String = ::generateOAuthState,
    private val createSignInId: () -> String = ::generateOAuthState,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val mutableState = MutableStateFlow<OsmAccountState>(OsmAccountState.Loading)
    val state: StateFlow<OsmAccountState> = mutableState.asStateFlow()

    private val actions = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val restored = CompletableDeferred<Unit>()

    @Volatile
    private var credentials: OsmCredentials? = null
    private var pending: PendingOsmSignIn? = null

    /** The `state` of a running sign-in [start] dropped for age, so its link can say why it does nothing. */
    private var expiredState: String? = null

    init {
        scope.launch {
            for (action in actions) {
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (
                    @Suppress("TooGenericExceptionCaught") e: Exception,
                ) {
                    handleFailure(e)
                }
            }
        }
    }

    /** Restores any saved OpenStreetMap session or pending OAuth flow from [SecretStore]. */
    fun start() {
        enqueue {
            try {
                val savedSession = readSecret(SecretStore.OSM_SESSION)?.let(::decodeOsmCredentials)
                if (savedSession != null) {
                    val session =
                        if (savedSession.signInId != null) {
                            savedSession
                        } else {
                            savedSession.copy(signInId = createSignInId()).also { upgraded ->
                                try {
                                    io { secrets.write(SecretStore.OSM_SESSION, encodeOsmCredentials(upgraded)) }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    // Best-effort upgrade of legacy stored sessions without a sign-in id.
                                }
                            }
                        }
                    credentials = session
                    pending = null
                    deleteSecret(SecretStore.OSM_PENDING_SIGN_IN)
                    mutableState.value = session.toSignedInState()
                    restored.complete(Unit)
                    if (session.user == null) {
                        refreshStoredUser(session)
                    }
                    return@enqueue
                }
                val savedPending = readSecret(SecretStore.OSM_PENDING_SIGN_IN)?.let(::decodePendingOsmSignIn)
                if (savedPending != null && !savedPending.isRecent()) {
                    // Too old to finish (its code has expired, or it ended in a run whose delete failed),
                    // or stored before startedAt was kept.
                    deleteSecret(SecretStore.OSM_PENDING_SIGN_IN)
                    expiredState = savedPending.state
                    mutableState.value = OsmAccountState.SignedOut()
                } else if (savedPending != null) {
                    pending = savedPending
                    val url = authorizeUrl(savedPending)
                    mutableState.value = OsmAccountState.SigningIn(url, savedPending.serverName, savedPending.serverUrl)
                } else {
                    mutableState.value = OsmAccountState.SignedOut()
                }
            } finally {
                if (!restored.isCompleted) restored.complete(Unit)
            }
        }
    }

    /** Starts an OAuth 2 PKCE flow for [server] and returns the authorize URL, or null when unconfigured. */
    suspend fun signIn(server: ServerEntry): String? {
        val clientId = server.oauthClientId?.trim()?.ifEmpty { null } ?: return null
        val result = CompletableDeferred<String?>()
        enqueue {
            try {
                restored.await()
                if (credentials != null) return@enqueue
                val running = pending
                if (running != null) {
                    val url = authorizeUrl(running)
                    mutableState.value = OsmAccountState.SigningIn(url, running.serverName, running.serverUrl)
                    result.complete(url)
                    return@enqueue
                }
                val verifier = createVerifier()
                val stateNonce = createState()
                val flow = PendingOsmSignIn(server.url, server.name, clientId, stateNonce, verifier, startedAt = now())
                io { secrets.write(SecretStore.OSM_PENDING_SIGN_IN, encodePendingOsmSignIn(flow)) }
                pending = flow
                expiredState = null
                val url = authorizeUrl(flow)
                mutableState.value = OsmAccountState.SigningIn(url, server.name, server.url)
                result.complete(url)
            } finally {
                if (!result.isCompleted) result.complete(null)
            }
        }
        return result.await()
    }

    /** Cancels a running sign-in flow and clears its saved PKCE verifier. */
    fun cancelSignIn() {
        enqueue {
            pending = null
            deleteSecret(SecretStore.OSM_PENDING_SIGN_IN)
            if (credentials == null) mutableState.value = OsmAccountState.SignedOut()
        }
    }

    /**
     * Completes or rejects the `pubkymaps://osm?...` OAuth 2 callback. Calls [onMatched] only when
     * the link carries the `state` of the running sign-in flow, or of the one [start] dropped for age
     * while none runs (never exchanged; the page says it expired); stray, incomplete, or mismatched
     * callbacks leave any running flow untouched.
     */
    fun onCallback(
        url: String,
        onMatched: () -> Unit = {},
    ) {
        enqueue {
            restored.await()
            val currentCredentials = credentials
            // Only the running sign-in in memory: [start] restored the stored one already, and a sign-in
            // ended in this run (cancel, sign-out, a matched callback) may still lie on the phone when
            // its delete failed; reading it back would let a late link finish a cancelled sign-in.
            val flow = pending
            if (currentCredentials != null) return@enqueue
            if (flow == null) {
                answerExpiredSignIn(parseOsmCallback(url), onMatched)
                return@enqueue
            }
            when (val parsed = parseOsmCallback(url)) {
                is OsmCallback.Error -> {
                    if (parsed.state != flow.state) return@enqueue
                    onMatched()
                    pending = null
                    deleteSecret(SecretStore.OSM_PENDING_SIGN_IN)
                    mutableState.value = OsmAccountState.SignedOut(errorMessage(parsed))
                }

                OsmCallback.Invalid -> {}

                is OsmCallback.Code -> {
                    if (parsed.state != flow.state) return@enqueue
                    onMatched()
                    pending = null
                    deleteSecret(SecretStore.OSM_PENDING_SIGN_IN)
                    val tokenResult =
                        withContext(io) {
                            authClient.exchangeCode(flow.serverUrl, flow.clientId, parsed.code, flow.codeVerifier)
                        }
                    when (tokenResult) {
                        is OsmTokenResult.Token -> {
                            val userResult =
                                withContext(io) { authClient.fetchUser(flow.serverUrl, tokenResult.accessToken) }
                            if (userResult == OsmUserResult.Unauthorized) {
                                mutableState.value = OsmAccountState.SignedOut(OSM_SESSION_ENDED)
                                return@enqueue
                            }
                            val user = (userResult as? OsmUserResult.User)?.user
                            val stored =
                                OsmCredentials(
                                    serverUrl = flow.serverUrl,
                                    serverName = flow.serverName,
                                    clientId = flow.clientId,
                                    accessToken = tokenResult.accessToken,
                                    user = user,
                                    signInId = createSignInId(),
                                )
                            io { secrets.write(SecretStore.OSM_SESSION, encodeOsmCredentials(stored)) }
                            credentials = stored
                            mutableState.value = stored.toSignedInState()
                        }

                        is OsmTokenResult.Refused -> {
                            mutableState.value =
                                OsmAccountState.SignedOut("OpenStreetMap could not complete the sign-in: ${tokenResult.reason}.")
                        }

                        OsmTokenResult.Unreachable -> {
                            mutableState.value =
                                OsmAccountState.SignedOut(
                                    "Could not reach OpenStreetMap to finish signing in. Check your connection and try again.",
                                )
                        }
                    }
                }
            }
        }
    }

    /** Refreshes the signed-in user's OpenStreetMap profile name and detects revoked tokens. */
    fun refresh() {
        enqueue {
            val current = credentials ?: return@enqueue
            val shown = mutableState.value as? OsmAccountState.SignedIn ?: return@enqueue
            if (shown.signingOut || shown.refreshing) return@enqueue
            mutableState.value = shown.copy(refreshing = true)
            refreshStoredUser(current)
        }
    }

    /** Revokes the OAuth 2 token (best effort), clears [SecretStore], and runs [afterSignedOut] before reporting signed out. */
    fun signOut(afterSignedOut: suspend () -> Unit = {}) = signOutAccount { _ -> afterSignedOut() }

    /**
     * Revokes the OAuth 2 token (best effort), clears [SecretStore], and passes the non-secret
     * [OsmAccountKey] of the signed-out session (or null if no session was active) to [afterSignedOut]
     * before reporting signed out.
     */
    fun signOutAccount(afterSignedOut: suspend (OsmAccountKey?) -> Unit) {
        enqueue {
            val current = credentials
            if (current == null) {
                pending = null
                deleteSecret(SecretStore.OSM_PENDING_SIGN_IN)
                afterSignedOut(null)
                mutableState.value = OsmAccountState.SignedOut()
                return@enqueue
            }
            val signedOutAccount = OsmAccountKey(current.serverUrl, current.user?.id, current.signInId)
            mutableState.value = current.toSignedInState(signingOut = true)
            val revoked =
                withContext(io) {
                    authClient.revokeToken(current.serverUrl, current.clientId, current.accessToken)
                }
            credentials = null
            pending = null
            // The rest of the sign-out runs when a file stays, and the page says so; a running sign-in that stays is ignored.
            val left = deleteSecret(SecretStore.OSM_SESSION)
            deleteSecret(SecretStore.OSM_PENDING_SIGN_IN)
            afterSignedOut(signedOutAccount)
            mutableState.value =
                OsmAccountState.SignedOut(
                    notice =
                        when {
                            left != null && !revoked -> "${notDeleted(left)} $OSM_NOT_REVOKED_ON_SERVER"
                            left != null -> notDeleted(left)
                            revoked -> null
                            else -> OSM_NOT_REVOKED
                        },
                )
        }
    }

    /** Returns the current bearer credentials once startup restore has finished, or null when signed out. */
    suspend fun currentAuth(): OsmNoteAuth? {
        restored.await()
        val active = credentials ?: return null
        val shown = mutableState.value as? OsmAccountState.SignedIn
        if (shown?.signingOut == true) return null
        return OsmNoteAuth(active.serverUrl, active.accessToken, active.user?.id, active.signInId)
    }

    /** Clears the stored session if [rejectedToken] matches the active session (e.g. HTTP 401 from OSM). */
    fun onTokenRejected(rejectedToken: String) {
        enqueue {
            val current = credentials ?: return@enqueue
            if (current.accessToken != rejectedToken) return@enqueue
            credentials = null
            mutableState.value = sessionEnded(deleteSecret(SecretStore.OSM_SESSION))
        }
    }

    private suspend fun refreshStoredUser(current: OsmCredentials) {
        val result = withContext(io) { authClient.fetchUser(current.serverUrl, current.accessToken) }
        if (credentials?.accessToken != current.accessToken) return
        when (result) {
            is OsmUserResult.User -> {
                val updated = current.copy(user = result.user)
                io { secrets.write(SecretStore.OSM_SESSION, encodeOsmCredentials(updated)) }
                credentials = updated
                mutableState.value = updated.toSignedInState()
            }

            OsmUserResult.Unauthorized -> {
                credentials = null
                mutableState.value = sessionEnded(deleteSecret(SecretStore.OSM_SESSION))
            }

            OsmUserResult.Failed, OsmUserResult.Unreachable -> {
                mutableState.value = current.toSignedInState()
            }
        }
    }

    /**
     * Reads the secret [name], once more after [OSM_SECRET_READ_RETRY] when the first read throws: a Keystore
     * that does not answer once would otherwise sign the user out until a restart, and lose a running sign-in
     * for good, because [onCallback] only finishes the sign-in that [start] restored. Read again at once, a
     * Keystore still busy would fail the same way. A second failure is thrown.
     */
    private suspend fun readSecret(name: String): String? =
        try {
            io { secrets.read(name) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            delay(OSM_SECRET_READ_RETRY)
            io { secrets.read(name) }
        }

    /**
     * A link of the running sign-in [start] dropped for age: its code is never exchanged, but the page comes
     * back and says why, instead of the link doing nothing. Once; any other link stays ignored.
     */
    private fun answerExpiredSignIn(
        parsed: OsmCallback,
        onMatched: () -> Unit,
    ) {
        val linkState =
            when (parsed) {
                is OsmCallback.Code -> parsed.state
                is OsmCallback.Error -> parsed.state
                OsmCallback.Invalid -> return
            }
        if (expiredState == null || linkState != expiredState) return
        expiredState = null
        onMatched()
        mutableState.value =
            OsmAccountState.SignedOut(if (parsed is OsmCallback.Error) errorMessage(parsed) else OSM_SIGN_IN_EXPIRED)
    }

    private fun errorMessage(error: OsmCallback.Error): String =
        if (error.error == "access_denied") "Sign-in was cancelled." else "OpenStreetMap did not complete the sign-in."

    /** False for one stored before the app kept its start (0), older than the limit, or far ahead of the clock. */
    private fun PendingOsmSignIn.isRecent(): Boolean =
        startedAt > 0L && (now() - startedAt).absoluteValue <= OSM_PENDING_SIGN_IN_MAX_AGE.inWholeMilliseconds

    /**
     * Deletes the secret [name] and returns the failure (a delete throws when its file stays), or null.
     * So a secret left on the phone never stops a restore, a callback, a cancel or a sign-out; only a
     * session that stays is worth a notice.
     */
    private suspend fun deleteSecret(name: String): Exception? =
        try {
            io { secrets.delete(name) }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            e
        }

    private fun notDeleted(e: Exception): String =
        "$OSM_NOT_DELETED (${e::class.simpleName}). If it is back after a restart, sign out again."

    private fun sessionEnded(left: Exception?): OsmAccountState.SignedOut =
        OsmAccountState.SignedOut(if (left == null) OSM_SESSION_ENDED else "$OSM_SESSION_ENDED ${notDeleted(left)}")

    private fun handleFailure(e: Exception) {
        val what = e::class.simpleName ?: "error"
        when (state.value) {
            OsmAccountState.Loading -> {
                restored.complete(Unit)
                mutableState.value =
                    OsmAccountState.SignedOut("Saved OpenStreetMap sign-in could not be read ($what). Restart the app to try again.")
            }

            is OsmAccountState.SigningIn, is OsmAccountState.SignedOut -> {
                pending = null
                mutableState.value = OsmAccountState.SignedOut("OpenStreetMap sign-in could not be saved ($what).")
            }

            is OsmAccountState.SignedIn -> {
                val current = credentials
                if (current == null) {
                    mutableState.value = OsmAccountState.SignedOut()
                } else {
                    mutableState.value = current.toSignedInState()
                }
            }
        }
    }

    private fun OsmCredentials.toSignedInState(signingOut: Boolean = false): OsmAccountState.SignedIn =
        OsmAccountState.SignedIn(
            user = user ?: OsmUser(displayName = OSM_FALLBACK_NAME),
            serverName = serverName,
            serverUrl = serverUrl,
            signingOut = signingOut,
            signInId = signInId,
        )

    private fun authorizeUrl(flow: PendingOsmSignIn): String =
        osmAuthorizeUrl(
            serverUrl = flow.serverUrl,
            clientId = flow.clientId,
            state = flow.state,
            codeChallenge = pkceS256Challenge(flow.codeVerifier),
        )

    private fun enqueue(action: suspend () -> Unit) {
        actions.trySend(action)
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(io) { block() }
}

/** UI holder for OpenStreetMap sign-in, including bringing the OSM account page back on callback. */
class OsmAccountUi(
    val controller: OsmAccountController,
    val activeServer: () -> ServerEntry,
) {
    private val show = MutableStateFlow(false)

    /** True after `pubkymaps://osm` returns to the app if the screen was left behind. */
    val showAccount: StateFlow<Boolean> = show.asStateFlow()

    fun onCallback(url: String) {
        controller.onCallback(url) { show.value = true }
    }

    fun accountShown() {
        show.value = false
    }
}
