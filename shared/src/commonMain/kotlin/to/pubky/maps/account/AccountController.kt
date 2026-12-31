package to.pubky.maps.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.cache.AccountCache
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** How [AccountController.signInAgain] ended. */
sealed interface SignInAgain {
    /** Signed out and a new sign-in started: open [link] in Pubky Ring. */
    data class Started(
        val link: String,
    ) : SignInAgain {
        override fun toString(): String = "Started(<redacted>)"
    }

    /** Nothing done: writes wait on the phone (or it is not known yet whether they do). */
    data object WritesWaiting : SignInAgain

    /**
     * Signed out, but no new sign-in started: the old sign-in could not be revoked, this phone could
     * not delete all of it, or the new sign-in could not start; the Account page says which.
     */
    data object SignedOutOnly : SignInAgain

    /** Nobody was signed in. */
    data object NotSignedIn : SignInAgain
}

/** The signed-in user as the app shows them. */
data class AccountUser(
    /** z-base-32, 52 characters. */
    val publicKey: String,
    /** From their profile, null when there is none (or it was not read yet). */
    val name: String?,
    /** Resolved profile image URI (`https://...` or local file cached from homeserver), when available. */
    val avatarUrl: String? = null,
)

/** Whether the app reaches the user's homeserver right now. */
enum class Connection { Connecting, Online, Offline }

sealed interface AccountState {
    /** Reading what this phone stored, or restoring a session nothing was cached for. */
    data object Loading : AccountState

    /** Not signed in. [notice] says how the last attempt ended, when it did not sign in. */
    data class SignedOut(
        val notice: String? = null,
    ) : AccountState

    /**
     * A sign-in waits for [signer]'s approval. [link] is the `pubkyauth://` link (for Ring on this phone
     * and the QR code, inside Passport's page address); it holds a secret of the flow, so it is shown but
     * never logged. [returned] once Ring sent the user back (Passport never does). [relayChanged] when the
     * link changed because a relay failed (the signer must open the new one).
     */
    data class SigningIn(
        val link: String,
        val returned: Boolean = false,
        val relayChanged: Boolean = false,
        val signer: Signer = Signer.PubkyRing,
    ) : AccountState {
        override fun toString(): String = "SigningIn(link=<redacted>, returned=$returned, relayChanged=$relayChanged, signer=$signer)"
    }

    /** Signed in. [cached] is what this phone has of the user's data; [refreshing] while it is read again. */
    data class SignedIn(
        val user: AccountUser,
        val cached: CachedAccount,
        val connection: Connection,
        val refreshing: Boolean = false,
        val signingOut: Boolean = false,
        /**
         * Whether this sign-in lets the app write typed posts (experimental): null until the homeserver
         * was reached in this run (offline at start, the session is not restored yet).
         */
        val typedPostsGranted: Boolean? = null,
        /**
         * Whether this sign-in lets the app write private `route` posts under `/priv/maps/v1/posts/`:
         * null until the homeserver was reached in this run.
         */
        val privateRoutesGranted: Boolean? = null,
    ) : AccountState

    /** Sign-in cannot work on this phone (the Pubky library did not load). */
    data class Unavailable(
        val reason: String,
    ) : AccountState
}

private const val SESSION_ENDED = "Your sign-in has ended. Please sign in again."

/** After a sign-out that could not reach the homeserver. */
private const val NOT_REVOKED =
    "Signed out on this phone. The sign-in could not be revoked now; Pubky Ring still lists it, and you can revoke it there."

/** The wait before a stored secret is read again at start, so a Keystore busy for a moment can answer. */
internal val SECRET_READ_RETRY = 250.milliseconds

/** After a sign-in Ring approved that ended without being kept: it is dropped on the phone only. */
private const val RING_MAY_LIST = "Pubky Ring may still list this sign-in; you can revoke it there."

/** A sign-out's mark the storage keeps: no new sign-in starts under it. */
private const val STORAGE_REFUSES =
    "This phone's storage refuses to delete the last sign-in, so a new one cannot start. Restarting the app may help."

/** What a [AccountController] clean-up could not delete: [secrets] when the session or the sign-in is left. */
private class Left(
    val failure: Exception,
    val secrets: Boolean,
)

/**
 * The account: Pubky Ring sign-in, the stored session, the user's cached data and sign-out.
 *
 * Every change runs in order on one queue, so a start-up restore, Ring's return link and a tap on
 * Cancel never interleave. Network calls (waiting for Ring, restoring the session, reading the data)
 * run beside the queue and hand their results back to it; nothing here blocks the caller or the map.
 *
 * A sign-in's state is stored (encrypted) while it runs, so it continues after the process was
 * killed. Ring's approval is waited for only while the app is in the foreground ([onForeground]):
 * Android cuts a backgrounded app's network, and the core keeps an approval that arrives meanwhile.
 */
class AccountController(
    private val createCore: suspend () -> PubkyCore,
    private val secrets: SecretStore,
    private val cache: AccountCache,
    private val health: ServiceHealth,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val now: () -> Long,
    /** Which bookmarked or tagged web pages are places; the others' bookmarks and tags are left out of the cached data. */
    private val webPages: WebPagePlaces,
    /** Waits between restore attempts while the homeserver is unreachable; the last one repeats. */
    private val retryDelays: List<Duration> = listOf(15.seconds, 30.seconds, 60.seconds, 120.seconds, 300.seconds),
    /** Settings > Experimental's typed posts switch, read as a sign-in starts: on, the sign-in asks for their folder too. */
    private val typedPosts: () -> Boolean = { false },
    /** Optional disk store for the signed-in user's homeserver avatar picture. */
    private val avatars: AvatarStore = NoAvatarStore,
) {
    private val mutableState = MutableStateFlow<AccountState>(AccountState.Loading)
    val state: StateFlow<AccountState> = mutableState.asStateFlow()

    private val actions = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    private var core: PubkyCore? = null
    private var foreground = false
    private var link: SignInLink? = null
    private var waitJob: Job? = null
    private var restoreJob: Job? = null
    private var refreshJob: Job? = null

    /** Asks Pinakes about the bookmarked or tagged web pages the last refresh read (see [checkPages]). */
    private var pagesJob: Job? = null

    /** Raised by each [checkPages]: the answers of an older one are not applied. */
    private var pagesChecks = 0

    /** Raised by each [updateCached] (the user's writes). */
    private var edits = 0
    private var retryJob: Job? = null
    private var retries = 0

    /**
     * The network came back while a restore or refresh ran (so no other attempt started): if that
     * one fails, it was likely made before the network worked, and one more attempt follows at once.
     */
    private var retryAsked = false

    /**
     * [refreshAfterChange] was called while a refresh ran: one more refresh follows that one once it
     * ends with the homeserver's answer.
     */
    private var refreshAgain = false

    /**
     * Counts session changes (signed in, restored, signing out, signed out). A restore, refresh or
     * revoke result is applied only while the session it was made for is still the current one.
     */
    private var session = 0

    /** True once the core holds a session for the user (restored or signed in here). */
    private var sessionInstalled = false

    init {
        // The map's Try again: as the network coming back does.
        health.whenTriedAgain(ServicePart.Homeserver) {
            onNetworkAvailable()
            true
        }
        scope.launch {
            for (action in actions) {
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (
                    // Storage, Keystore or SQLite failures must not stop the queue or the app.
                    @Suppress("TooGenericExceptionCaught") e: Exception,
                ) {
                    failed(e)
                }
            }
        }
    }

    private fun enqueue(action: suspend () -> Unit) {
        actions.trySend(action)
    }

    /** Jobs beside the queue hand an unexpected exception to the queue instead of crashing the app. */
    private val guard =
        CoroutineExceptionHandler { _, e ->
            if (e is Exception) enqueue { failed(e) } else throw e
        }

    private suspend fun <T> io(block: () -> T): T = withContext(io) { block() }

    /** Runs a core call beside the queue; any failure becomes a [CoreFailure]. */
    private suspend fun <T> call(block: suspend () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: CoreFailure) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            throw CoreFailure.Other(e::class.simpleName ?: "unexpected error")
        }

    /** An action failed outside the core (storage on this phone): end what it was doing, keep the rest. */
    private suspend fun failed(
        e: Exception,
        approved: Boolean = false,
    ) {
        val what = e::class.simpleName ?: "error"
        when (state.value) {
            AccountState.Loading -> {
                stopSessionJobs()
                session++
                retryAsked = false
                core?.forgetSession()
                sessionInstalled = false
                health.recovered(ServicePart.Homeserver)
                mutableState.value =
                    AccountState.SignedOut(
                        notice = "The sign-in stored on this phone could not be read ($what). Restart the app to try again.",
                    )
            }

            is AccountState.SigningIn, is AccountState.SignedOut -> {
                link = null
                core?.cancelSignIn()
                waitJob?.cancelAndJoin()
                waitJob = null
                // On the phone only: nothing of this sign-in stays, so a restart finds it signed out.
                core?.forgetSession()
                markSignedOut()
                cleanUp()
                val notice = "The sign-in could not be stored on this phone ($what). Please try again."
                mutableState.value = AccountState.SignedOut(notice = if (approved) "$notice $RING_MAY_LIST" else notice)
            }

            is AccountState.SignedIn -> {
                val signedIn = state.value as AccountState.SignedIn
                mutableState.value =
                    if (signedIn.signingOut) {
                        // The session is already forgotten; what is left on the phone goes at the next
                        // start (it clears the cache when no session is stored). Nobody is signed in, so
                        // no homeserver is missing.
                        health.recovered(ServicePart.Homeserver)
                        AccountState.SignedOut(notice = "Signed out, but this phone could not delete everything yet ($what).")
                    } else {
                        // Signed in still; only the step that failed ends (a cache that could not be written).
                        // Not shown online, the step may have been the attempt that reached the homeserver but
                        // could not store what it read: the next one comes after the next wait, as after a
                        // homeserver that did not answer. A wait or an attempt still running (a write's cache
                        // change failed meanwhile) already leads to the next one.
                        if (signedIn.connection != Connection.Online && !attemptOrWaitRuns()) {
                            // The attempt that failed was made with the network as it is now.
                            retryAsked = false
                            retryLater()
                        }
                        // A refresh still reading (the write beside it failed) keeps its progress bar.
                        signedIn.copy(refreshing = refreshRuns())
                    }
            }

            else -> {}
        }
    }

    /**
     * A refresh still reads. Every refresh result that keeps the session hands its job to
     * [refreshEnded] first: a refresh's own job may still count as active while its result runs.
     */
    private fun refreshRuns(): Boolean = refreshJob?.isActive == true

    private fun attemptOrWaitRuns(): Boolean = retryJob?.isActive == true || restoreJob?.isActive == true || refreshJob?.isActive == true

    /**
     * Shown not online with no attempt or wait running, mostly left by [failed]: an attempt reached the
     * homeserver and could not store what it read (at a start Connecting, the homeserver not named
     * missing), and its wait could not start in the background or [onBackground] stopped it. Also a
     * restore that found no stored session, and the moment between an attempt's end and its result.
     */
    private fun retryOwed(): Boolean {
        val signedIn = state.value as? AccountState.SignedIn ?: return false
        return !signedIn.signingOut && signedIn.connection != Connection.Online && !attemptOrWaitRuns()
    }

    /**
     * Reads what this phone stored: restores the session or continues a running sign-in, which build
     * the core; with neither stored, the account is signed out and no core is built. [prepare] runs
     * first, on the same queue, so everything enqueued after start sees its result.
     */
    fun start(prepare: suspend () -> Unit = {}) =
        enqueue {
            prepare()
            startNow()
        }

    /** The app came to the foreground: wait for Ring again, retry an unreachable homeserver now. */
    fun onForeground() =
        enqueue {
            foreground = true
            if (link != null) waitForRing()
            retryNow()
        }

    /**
     * The phone has a connection again: retry an unreachable homeserver now, so writes waiting for
     * it go out within seconds instead of after the next wait (up to 5 minutes). In the background
     * this is one attempt; the retries on a timer run only in the foreground.
     */
    fun onNetworkAvailable() =
        enqueue {
            // An attempt still running may have been made before the network worked.
            if (restoreJob?.isActive == true || refreshJob?.isActive == true) retryAsked = true
            retryNow()
        }

    /**
     * Tries an unreachable homeserver again now, and the waits between retries start over. Also a
     * homeserver whose answer could not be stored ([retryOwed]).
     */
    private fun retryNow() {
        if (!health.missing.value.contains(ServicePart.Homeserver) && !retryOwed()) return
        retries = 0
        retryJob?.cancel()
        retryJob = null
        reconnect()
    }

    /** The app left the foreground: stop waiting for Ring and retrying (the network may be cut). */
    fun onBackground() =
        enqueue {
            foreground = false
            // Joined: a wait cancelled as the core hands an approval out installs it there first.
            waitJob?.cancelAndJoin()
            waitJob = null
            retryJob?.cancel()
            retryJob = null
        }

    /**
     * The Account page opened: while signed out, build the core now, so a tap on Sign in does not wait
     * for it (its DHT bootstrap looks up host names), and a core that cannot be built shows sign-in as
     * unavailable before the user taps.
     */
    fun prepareSignIn() =
        enqueue {
            if (state.value is AccountState.SignedOut) builtCore()
        }

    /**
     * Starts a sign-in that [signer] approves and returns its link, to open in Pubky Ring or Pubky
     * Passport; null when it cannot start now. While a sign-in for the same signer runs, its link; null while
     * another signer's runs.
     */
    suspend fun signIn(signer: Signer = Signer.PubkyRing): String? {
        val result = CompletableDeferred<String?>()
        enqueue {
            try {
                result.complete(startSignIn(signer))
            } finally {
                result.complete(null)
            }
        }
        return result.await()
    }

    /**
     * Signs out and starts a new sign-in at once, for a permission the current sign-in lacks (typed
     * posts). The account's data on the phone goes as at a sign-out, the outbox with it, so it is done
     * only when [writesWaiting] says no write waits (null: not known yet, which also refuses). When the
     * old sign-in is not revoked (the homeserver cannot be reached, or the session was never restored in
     * this run), the phone could not delete all of it, or the new sign-in could not start, it stops
     * signed out with the notice on the Account page, so the user learns what happened and signs in from
     * there.
     */
    suspend fun signInAgain(writesWaiting: () -> Boolean?): SignInAgain {
        val result = CompletableDeferred<SignInAgain>()
        enqueue {
            val signedIn = state.value as? AccountState.SignedIn
            val core = core
            when {
                signedIn == null || signedIn.signingOut || core == null -> {
                    result.complete(SignInAgain.NotSignedIn)
                    return@enqueue
                }

                writesWaiting() != false -> {
                    result.complete(SignInAgain.WritesWaiting)
                    return@enqueue
                }
            }
            // As [signOut]: nothing running for this session may land after it.
            stopSessionJobs()
            val signingOut = ++session
            mutableState.value = signedIn.copy(signingOut = true, refreshing = false)
            // Before the revoke, which can take long: an app that ends meanwhile starts signed out.
            markSignedOut()
            val installed = sessionInstalled
            scope.launch(guard) {
                val revoked =
                    try {
                        installed && call { core.signOut() }
                    } catch (_: CoreFailure) {
                        false
                    }
                enqueue {
                    var signedOutDone = false
                    try {
                        if (session == signingOut) {
                            // As [signOut]'s notice. A new sign-in would hide it, and under a session or
                            // mark left on the phone it would refuse to start.
                            val cleared = signedOut(notice = if (revoked) null else NOT_REVOKED)
                            signedOutDone = true
                            if (revoked && cleared) {
                                result.complete(startSignIn()?.let { SignInAgain.Started(it) } ?: SignInAgain.SignedOutOnly)
                            } else {
                                result.complete(SignInAgain.SignedOutOnly)
                            }
                        }
                    } finally {
                        result.complete(if (signedOutDone) SignInAgain.SignedOutOnly else SignInAgain.NotSignedIn)
                    }
                }
            }
        }
        return result.await()
    }

    /** Ring's return link (`pubkymaps://auth/…`) opened the app. */
    fun onRingCallback(url: String) = enqueue { ringCallback(url) }

    fun cancelSignIn() = enqueue { endSignIn(notice = null) }

    /** Reads the user's data from the homeserver again; a refresh running now counts as this one. */
    fun refresh() =
        enqueue {
            val signedIn = state.value as? AccountState.SignedIn ?: return@enqueue
            if (!signedIn.signingOut) reconnect()
        }

    /**
     * Reads the user's data again after a change that a refresh running now may have read before: a
     * changed Pinakes server list asks the web pages again, but the running refresh hid the ones its
     * kept answers called no place; a write the homeserver refused as signed out may come after the
     * running refresh's reads. When a refresh runs, one more follows it, once for several calls.
     * While the homeserver is shown unreachable none starts, unless it [answered] just now (it refused
     * a write as signed out): the next retry reads the data after the change anyway, and an attempt
     * now would most likely fail, put the next retry one wait further off and start that wait over.
     */
    fun refreshAfterChange(answered: Boolean = false) =
        enqueue {
            val signedIn = state.value as? AccountState.SignedIn ?: return@enqueue
            if (signedIn.signingOut) return@enqueue
            when {
                refreshJob?.isActive == true -> {
                    refreshAgain = true
                }

                signedIn.connection == Connection.Offline && !answered -> {}

                else -> {
                    reconnect()
                }
            }
        }

    /**
     * Applies [change] to the signed-in user's cached data and stores it: a write the homeserver took
     * shows at once, before the next refresh reads it back. Nothing happens while signed out.
     */
    fun updateCached(change: (CachedAccount) -> CachedAccount) =
        enqueue {
            edits++
            changeCached(change)
        }

    private suspend fun changeCached(change: (CachedAccount) -> CachedAccount) {
        val signedIn = state.value as? AccountState.SignedIn ?: return
        if (signedIn.signingOut) return
        val updated = change(signedIn.cached)
        if (updated == signedIn.cached) return
        io { cache.replace(updated) }
        mutableState.value = signedIn.copy(cached = updated)
    }

    /** Revokes the session (when the homeserver answers) and deletes the account's data from this phone. */
    fun signOut() =
        enqueue {
            val signedIn = state.value as? AccountState.SignedIn ?: return@enqueue
            if (signedIn.signingOut) return@enqueue
            val core = core ?: return@enqueue
            // Nothing that was running for this session may land after the sign-out.
            stopSessionJobs()
            val signingOut = ++session
            mutableState.value = signedIn.copy(signingOut = true, refreshing = false)
            // Before the revoke, which can take long: an app that ends meanwhile starts signed out.
            markSignedOut()
            val installed = sessionInstalled
            scope.launch(guard) {
                val revoked =
                    try {
                        installed && call { core.signOut() }
                    } catch (_: CoreFailure) {
                        false
                    }
                enqueue { if (session == signingOut) signedOut(notice = if (revoked) null else NOT_REVOKED) }
            }
        }

    private suspend fun stopSessionJobs() {
        retryJob?.cancel()
        retryJob = null
        refreshJob?.cancelAndJoin()
        refreshJob = null
        pagesJob?.cancelAndJoin()
        pagesJob = null
        // Joined, so a restore that was just finishing cannot install its session after this.
        restoreJob?.cancelAndJoin()
        restoreJob = null
    }

    /**
     * The core, built on its first use: with nothing stored, a start builds none, so a user who never
     * signs in runs no DHT node (see [prepareSignIn]). Null, with sign-in [AccountState.Unavailable],
     * when it cannot be built.
     */
    private suspend fun builtCore(): PubkyCore? {
        core?.let { return it }
        val created =
            try {
                createCore()
            } catch (e: CancellationException) {
                throw e
            } catch (
                // A missing or broken native library is an Error, not an Exception.
                @Suppress("TooGenericExceptionCaught") e: Throwable,
            ) {
                mutableState.value = AccountState.Unavailable("Sign-in is not available on this phone: ${e.message ?: e::class.simpleName}")
                return null
            }
        core = created
        return created
    }

    private suspend fun startNow() {
        if (secrets.has(SecretStore.SIGNED_OUT)) {
            // A sign-out that did not finish: finish it, and read no other secret (never restore that session).
            val left = cleanUp()
            mutableState.value =
                AccountState.SignedOut(notice = listOfNotNull(RING_MAY_LIST, left?.let { incomplete(it, marked = true) }).joinToString(" "))
            return
        }
        val secret = readSecret(SecretStore.SESSION)
        // Read only without a session: a leftover sign-in is deleted unread, so its failing read cannot hide the session.
        val pending = if (secret == null) readSecret(SecretStore.PENDING_SIGN_IN) else null
        if (secret == null && pending == null) {
            io {
                cache.clear()
                avatars.clear()
            }
            mutableState.value = AccountState.SignedOut()
            return
        }
        val created = builtCore() ?: return
        if (secret != null) {
            // A sign-in can only start while signed out; a leftover one is stale.
            attempt { secrets.delete(SecretStore.PENDING_SIGN_IN) }
            val (cached, avatar) =
                io {
                    val c = cache.read()
                    c to c?.let { avatars.uri(it.publicKey) }
                }
            mutableState.value =
                if (cached != null) {
                    AccountState.SignedIn(AccountUser(cached.publicKey, cached.name, avatar), cached, Connection.Connecting)
                } else {
                    AccountState.Loading
                }
            restore()
            return
        }
        io {
            cache.clear()
            avatars.clear()
        }
        mutableState.value = AccountState.SignedOut()
        if (pending != null) {
            try {
                showLink(created.resumeSignIn(pending))
            } catch (_: CoreFailure) {
                attempt { secrets.delete(SecretStore.PENDING_SIGN_IN) }
                mutableState.value = AccountState.SignedOut(notice = "The sign-in could not continue. Please start again.")
            }
        }
    }

    /**
     * Reads the secret [name], once more after [SECRET_READ_RETRY] when the first read throws: a Keystore
     * that does not answer once would otherwise show a signed-in user signed out until the app restarts.
     * A second failure is thrown, and [failed] keeps the secret for the next start.
     */
    private suspend fun readSecret(name: String): String? =
        try {
            secrets.read(name)
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            delay(SECRET_READ_RETRY)
            secrets.read(name)
        }

    private suspend fun startSignIn(signer: Signer = Signer.PubkyRing): String? {
        when (val state = state.value) {
            // Its own link, never one another signer could not take (Passport refuses Ring's).
            is AccountState.SigningIn -> {
                return state.link.takeIf { state.signer == signer }
            }

            !is AccountState.SignedOut -> {
                return null
            }

            else -> {}
        }
        // A sign-out's mark (or a session a failed clean-up left) never meets a new sign-in on the phone.
        if (!secretsGone()) {
            mutableState.value = AccountState.SignedOut(notice = STORAGE_REFUSES)
            return null
        }
        val core = builtCore() ?: return null
        // An in-flight restore (impossible on normal sign-out, guarded anyway) must not install its
        // session after we forget here.
        restoreJob?.cancelAndJoin()
        restoreJob = null
        // No session is valid while signed out: a late approval the core installed is not taken over.
        core.forgetSession()
        val started =
            try {
                core.startSignIn(typedPosts(), signer)
            } catch (e: CoreFailure) {
                mutableState.value = AccountState.SignedOut(notice = "The sign-in could not start: ${e.reason}")
                return null
            }
        showLink(started)
        return started.url
    }

    private suspend fun showLink(
        started: SignInLink,
        relayChanged: Boolean = false,
    ) {
        secrets.write(SecretStore.PENDING_SIGN_IN, started.pendingState)
        link = started
        mutableState.value = AccountState.SigningIn(link = started.url, relayChanged = relayChanged, signer = started.signer)
        waitForRing()
    }

    /** Waits for Ring's approval while in the foreground; one wait at a time. */
    private fun waitForRing() {
        if (!foreground || waitJob?.isActive == true) return
        val core = core ?: return
        val flow = link ?: return
        waitJob =
            scope.launch(guard) {
                val wait = coroutineContext[Job]
                // A result handed out while the last wait was being cancelled installed its session
                // without reaching us: take it from the core.
                val step =
                    try {
                        call { core.installedSession() ?: core.awaitSignIn() }
                    } catch (e: CoreFailure) {
                        enqueue { if (waitEnded(wait, flow)) signInFailed(e) }
                        return@launch
                    }
                // A result for a sign-in no longer running is dropped: its cancel joined this wait, then forgot it.
                enqueue {
                    if (waitEnded(wait, flow)) {
                        when (step) {
                            is SignInStep.SignedIn -> signedIn(step)
                            is SignInStep.RelayChanged -> relayChanged(step.link)
                        }
                    }
                }
            }
    }

    /**
     * A wait for [flow] ended. True when [flow] is still the running sign-in; then no other wait for it
     * is left running.
     */
    private fun waitEnded(
        wait: Job?,
        flow: SignInLink,
    ): Boolean {
        if (link !== flow) return false
        if (waitJob !== wait) waitJob?.cancel()
        waitJob = null
        return true
    }

    private suspend fun relayChanged(next: SignInLink) {
        showLink(next, relayChanged = true)
    }

    private suspend fun ringCallback(url: String) {
        val flow = link ?: return
        val core = core ?: return
        when (core.ringCallback(url, flow.nonce)) {
            // Ring approved: the core's wait picks the approval up from the relay.
            RingCallback.Success -> {
                (state.value as? AccountState.SigningIn)?.let { mutableState.value = it.copy(returned = true) }
            }

            RingCallback.Cancel -> {
                endSignIn(notice = "The sign-in was cancelled in Pubky Ring.")
            }

            RingCallback.Error -> {
                endSignIn(notice = "Pubky Ring could not sign you in. Please try again.")
            }

            // Not this sign-in's link (an old or a foreign one): ignored.
            null -> {}
        }
    }

    private suspend fun endSignIn(notice: String?) {
        if (link == null) return
        val returned = (state.value as? AccountState.SigningIn)?.returned == true
        core?.cancelSignIn()
        // Joined: a wait cancelled as the core hands an approval out installs it there first.
        waitJob?.cancelAndJoin()
        waitJob = null
        link = null
        val approved =
            returned ||
                try {
                    core?.installedSession() != null
                } catch (_: CoreFailure) {
                    false
                }
        // On the phone only, no network: the next sign-in must not take this one's session over.
        core?.forgetSession()
        // A sign-in that stays on the phone is not resumed at the next start.
        if (!secretsGone()) markSignedOut()
        mutableState.value =
            AccountState.SignedOut(notice = listOfNotNull(notice, RING_MAY_LIST.takeIf { approved }).joinToString(" ").ifEmpty { null })
    }

    private suspend fun signInFailed(failure: CoreFailure) {
        if (failure is CoreFailure.Cancelled) return
        val notice =
            when (failure) {
                is CoreFailure.Network -> "Can't reach the sign-in relay. Check your connection and try again."
                is CoreFailure.Auth -> "The sign-in link expired. Please start again."
                else -> "The sign-in failed: ${failure.reason}"
            }
        endSignIn(notice)
    }

    private suspend fun signedIn(step: SignInStep.SignedIn) {
        link = null
        session++
        val publicKey = step.session.publicKey
        val (cached, avatar) =
            try {
                // The account's row first: a stored session always has a cached user to show.
                io { cache.begin(publicKey) }
                secrets.write(SecretStore.SESSION, step.secret)
                secrets.delete(SecretStore.PENDING_SIGN_IN)
                io {
                    val c = cache.read() ?: CachedAccount(publicKey, null, null, emptyList(), emptyList())
                    c to avatars.uri(publicKey)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (
                @Suppress("TooGenericExceptionCaught") e: Exception,
            ) {
                // Ring approved, but this phone cannot keep the sign-in.
                failed(e, approved = true)
                return
            }
        sessionInstalled = true
        mutableState.value =
            AccountState.SignedIn(
                AccountUser(publicKey, cached.name, avatar),
                cached,
                Connection.Online,
                typedPostsGranted = step.session.typedPosts,
                privateRoutesGranted = step.session.privateRoutes,
            )
        health.recovered(ServicePart.Homeserver)
        refreshData()
    }

    private fun restore() {
        if (restoreJob?.isActive == true) return
        val core = core ?: return
        val current = session
        restoreJob =
            scope.launch(guard) {
                val ended = coroutineContext.job
                try {
                    // Nothing when a sign-out left its mark: never read or restore that session.
                    if (call { secrets.has(SecretStore.SIGNED_OUT) }) return@launch
                    // A secret store that fails now (Keystore busy, disk error) is retried like a
                    // homeserver that does not answer.
                    val secret = call { secrets.read(SecretStore.SESSION) } ?: return@launch
                    val restoredSession = call { core.restoreSession(secret) }
                    enqueue {
                        if (session == current) {
                            // As [refreshEnded]: this restore may not count as finished yet.
                            if (restoreJob === ended) restoreJob = null
                            restored(restoredSession)
                        }
                    }
                } catch (_: CoreFailure.Auth) {
                    enqueue { if (session == current) signedOut(notice = SESSION_ENDED) }
                } catch (_: CoreFailure) {
                    enqueue { if (session == current) offline() }
                }
            }
    }

    private suspend fun restored(restoredSession: AccountSession) {
        if (state.value !is AccountState.SignedIn && state.value != AccountState.Loading) return
        sessionInstalled = true
        val (cached, avatar) =
            io {
                cache.begin(restoredSession.publicKey)
                val c = cache.read() ?: CachedAccount(restoredSession.publicKey, null, null, emptyList(), emptyList())
                c to avatars.uri(restoredSession.publicKey)
            }
        // After the cache calls, as in [refreshed]: when they fail, the next retry waits one step longer.
        retries = 0
        retryAsked = false
        mutableState.value =
            AccountState.SignedIn(
                AccountUser(cached.publicKey, cached.name, avatar),
                cached,
                Connection.Online,
                typedPostsGranted = restoredSession.typedPosts,
                privateRoutesGranted = restoredSession.privateRoutes,
            )
        health.recovered(ServicePart.Homeserver)
        refreshData()
    }

    /**
     * The homeserver did not answer: show what is cached and try again later, on a timer in the
     * foreground, at once when the network came back meanwhile, and when the network comes back.
     */
    private fun offline() {
        val state = state.value
        when {
            state is AccountState.SignedIn && !state.signingOut -> {
                mutableState.value = state.copy(connection = Connection.Offline, refreshing = false)
            }

            // A stored session nothing was cached for: keep trying.
            state == AccountState.Loading -> {}

            else -> {
                return
            }
        }
        health.failed(ServicePart.Homeserver)
        if (retryAsked) {
            retryAsked = false
            retries = 0
            retryJob?.cancel()
            retryJob = null
            // The attempt that failed handed this here as its last step, and may not count as
            // finished yet; it must not hold off the next one.
            restoreJob = null
            refreshJob = null
            reconnect()
            return
        }
        retryLater()
    }

    /** Test hook: runs on [retryJob] right after its delay finishes, before [enqueue]. */
    @Volatile
    internal var onRetryWoke: () -> Unit = {}

    /** In the foreground, [reconnect]s after the next of [retryDelays]; each call waits one step longer. */
    private fun retryLater() {
        if (!foreground) return
        val wait = retryDelays[minOf(retries, retryDelays.lastIndex)]
        retries++
        retryJob?.cancel()
        val current = session
        retryJob =
            scope.launch(guard) {
                delay(wait)
                onRetryWoke()
                enqueue { if (session == current) reconnect() }
            }
    }

    /** Restores the session, or (when it is restored) reads the data again; only while loading or signed in. */
    private fun reconnect() {
        val current = state.value
        val active = current == AccountState.Loading || (current is AccountState.SignedIn && !current.signingOut)
        if (!active) return
        if (sessionInstalled) refreshData() else restore()
    }

    private fun refreshData() {
        if (refreshJob?.isActive == true) return
        val core = core ?: return
        val signedIn = state.value as? AccountState.SignedIn ?: return
        if (signedIn.signingOut) return
        mutableState.value = signedIn.copy(refreshing = true)
        // This one reads after every call that asked for another, also when the refresh that was
        // running then ended without starting one (offline, the session ended, a cache write failed).
        refreshAgain = false
        val publicKey = signedIn.user.publicKey
        val current = session
        refreshJob =
            scope.launch(guard) {
                val ended = coroutineContext.job
                try {
                    // The tag files the last refresh read are not read again.
                    val loaded = call { AccountLoader(core, avatars, io, now).loadProfiled(publicKey, known = signedIn.cached) }
                    val known = call { withKnownPlaces(loaded.account, webPages) }
                    enqueue {
                        if (session == current) {
                            refreshEnded(ended)
                            refreshed(known.account, loaded.avatarUrl)
                            checkPages(known)
                            refreshFollows()
                        }
                    }
                } catch (_: CoreFailure.Auth) {
                    enqueue { if (session == current) signedOut(notice = SESSION_ENDED) }
                } catch (_: CoreFailure.Network) {
                    enqueue {
                        if (session == current) {
                            refreshEnded(ended)
                            // A newer refresh started before this result ran: its answer tells whether
                            // the homeserver is reachable now.
                            if (!refreshRuns()) offline()
                        }
                    }
                } catch (_: CoreFailure) {
                    // The homeserver answered, with something this version cannot read: keep what is cached.
                    enqueue {
                        if (session == current) {
                            refreshEnded(ended)
                            refreshDone()
                            refreshFollows()
                        }
                    }
                }
            }
    }

    /**
     * The refresh [ended] handed its result to the queue as its last step and may not count as
     * finished yet (the queue runs on other threads): from here it holds off no other refresh, and a
     * [refreshAfterChange] after this starts one instead of waiting for it. A newer refresh started
     * meanwhile stays.
     */
    private fun refreshEnded(ended: Job) {
        if (refreshJob === ended) refreshJob = null
    }

    /**
     * Starts the refresh [refreshAgain] asked for (which clears it), as the last step of the one that
     * ended; while a newer one runs, that one's end starts it.
     */
    private fun refreshFollows() {
        if (refreshAgain) refreshData()
    }

    private suspend fun refreshed(
        loaded: CachedAccount,
        resolvedAvatar: String?,
    ) {
        val signedIn = state.value as? AccountState.SignedIn ?: return
        if (signedIn.user.publicKey != loaded.publicKey) return
        val avatar = resolvedAvatar ?: io { avatars.uri(loaded.publicKey) }
        io { cache.replace(loaded) }
        retries = 0
        retryAsked = false
        health.recovered(ServicePart.Homeserver)
        mutableState.value =
            signedIn.copy(
                user = AccountUser(loaded.publicKey, loaded.name, avatar),
                cached = loaded,
                connection = Connection.Online,
                // A newer refresh that started before this result ran still reads.
                refreshing = refreshRuns(),
            )
    }

    /**
     * Asks Pinakes about the bookmarked or tagged web pages of [known] and leaves out the bookmarks and
     * tags of the ones that are no place, as a change on the cached data then: the refresh shows the
     * homeserver's data first, so a slow Pinakes neither holds it back nor widens the time in which a
     * refresh result overwrites a bookmark or tag the user changed meanwhile. A page answered no place
     * before (kept by [webPages], also across restarts) stays left out while it is asked again, and
     * comes back when its card is a place now. A page with no answer yet shows until its answer. The
     * cached tags are the user's own tags everywhere, so a page wrongly answered no place (a later
     * server of the list that does not know it while the first is down) also hides the user's tag on
     * it from its place page until a server says otherwise, as it hides the bookmark. A new refresh
     * starts the checks over; the answers already given are kept by [webPages].
     */
    private fun checkPages(known: KnownPlaces) {
        pagesJob?.cancel()
        pagesJob = null
        val check = ++pagesChecks
        if (known.unchecked.isEmpty()) return
        val current = session
        val editsBefore = edits
        pagesJob =
            scope.launch(guard) {
                val answered = notPlaces(known.unchecked, webPages, hidden = known.askedAgain)
                if (answered != known.askedAgain) {
                    enqueue {
                        // A page that is a place now comes back from the refresh's data only while the
                        // user wrote nothing since: a bookmark removed meanwhile must not come back.
                        if (session == current && check == pagesChecks) {
                            changeCached { known.answered(it, answered, comeBack = edits == editsBefore) }
                        }
                    }
                }
            }
    }

    private fun refreshDone() {
        val signedIn = state.value as? AccountState.SignedIn ?: return
        retryAsked = false
        health.recovered(ServicePart.Homeserver)
        mutableState.value = signedIn.copy(connection = Connection.Online, refreshing = refreshRuns())
    }

    /** Signs out on this phone; when something is left, the Account page says what. False then. */
    private suspend fun signedOut(notice: String?): Boolean {
        stopSessionJobs()
        session++
        retryAsked = false
        core?.forgetSession()
        sessionInstalled = false
        // Before the steps that can fail: once signed out, no homeserver is missing.
        health.recovered(ServicePart.Homeserver)
        // The mark first, so a start finishes what an ended app or a failed step left; written or not, all steps run.
        val marked = markSignedOut()
        val left = cleanUp()
        mutableState.value =
            AccountState.SignedOut(notice = listOfNotNull(notice, left?.let { incomplete(it, marked) }).joinToString(" ").ifEmpty { null })
        return left == null
    }

    /** Writes the sign-out's mark (see [SecretStore.SIGNED_OUT]); false when the storage refused it. */
    private suspend fun markSignedOut(): Boolean = attempt { secrets.mark(SecretStore.SIGNED_OUT) } == null

    /**
     * Deletes the account from this phone, each step also after one failed: as [secretsGone], then the
     * cache, the avatar and the web pages' answers (also those of checks still running). Null when all went.
     */
    private suspend fun cleanUp(): Left? {
        val secretsLeft = deleteSecrets()
        val mark = if (secretsLeft.isEmpty()) attempt { secrets.delete(SecretStore.SIGNED_OUT) } else null
        val others = listOfNotNull(attempt { io { cache.clear() } }, attempt { io { avatars.clear() } }, attempt { webPages.forget() })
        val failure = (secretsLeft + listOfNotNull(mark) + others).firstOrNull() ?: return null
        return Left(failure, secrets = secretsLeft.isNotEmpty())
    }

    private suspend fun deleteSecrets(): List<Exception> =
        listOf(SecretStore.SESSION, SecretStore.PENDING_SIGN_IN).mapNotNull { attempt { secrets.delete(it) } }

    /** Deletes the session and a running sign-in, then the mark once both went: false when one is left. */
    private suspend fun secretsGone(): Boolean = deleteSecrets().isEmpty() && attempt { secrets.delete(SecretStore.SIGNED_OUT) } == null

    private fun incomplete(
        left: Left,
        marked: Boolean,
    ): String {
        val what = left.failure::class.simpleName ?: "error"
        return if (left.secrets && !marked) {
            "Signed out, but this phone could not delete the sign-in ($what). If the app signs you in at its next start, sign out again."
        } else {
            "Signed out, but this phone could not delete everything yet ($what); it tries again at the next start."
        }
    }

    /** Runs [block]; the storage failure it threw, or null. */
    private suspend fun attempt(block: suspend () -> Unit): Exception? =
        try {
            block()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            e
        }
}
