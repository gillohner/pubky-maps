package to.pubky.maps.write

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.Connection
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.account.isSupportedImageBytes
import to.pubky.maps.account.notPlaces
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.config.serverUrls
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routes.MAX_SAVED_ROUTES
import to.pubky.maps.routes.OwnPrivateRoute
import to.pubky.maps.routes.PrivateRouteCache
import to.pubky.maps.routes.PrivateRouteDraft
import to.pubky.maps.routes.PrivateRouteRecord
import to.pubky.maps.routes.SavedRoute
import to.pubky.maps.routes.clipRouteName
import to.pubky.maps.routes.privateRouteOwner
import to.pubky.maps.routes.privateRouteQueuedSummary
import to.pubky.maps.typed.GONE_TAG
import to.pubky.maps.typed.STILL_THERE_TAG
import to.pubky.maps.typed.canonicalConfirmPostUri
import to.pubky.maps.typed.isConfirmTagLabel
import to.pubky.maps.typed.isMapsTypedPostUri
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The user's Pinakes lists for [WriteController]'s `pinakesServers`: as read from the phone, then each
 * one stored ([SettingsRepository.stored]). The built-in list used while the settings file cannot be
 * opened is no change of the user's, so the user's own list read after it asks nothing again.
 */
fun SettingsRepository.pinakesServers(): Flow<List<String>> = stored.serverUrls(Service.Pinakes)

/** Photos waiting in the outbox, as files on this phone (in the no-backup folder on Android). */
interface OutboxFiles {
    /** Stores [bytes]; returns the file's path. */
    fun write(bytes: ByteArray): String

    /** The bytes at [path], null when the file is gone. */
    fun read(path: String): ByteArray?

    fun delete(path: String)

    /** Deletes every file not in [keep]. */
    fun deleteAllBut(keep: Set<String>)
}

/**
 * A read at once this soon after a failed one is skipped: long enough for the homeserver's answer that turns
 * the account Online after the phone came online, short against the first retry's 15 s.
 */
private const val ACCOUNT_RETRY_GAP_MS = 5_000L

/**
 * How long a scan that listed every private route still answers whether deleting the last cached one
 * leaves none on the homeserver; after that, a route saved from another phone meanwhile could be
 * missed, so the delete scans again.
 */
private const val PRIVATE_ROUTES_WHOLE_SCAN_TRUSTED_MS = 5 * 60_000L

internal const val OFFLINE_MESSAGE = "You're offline. Your changes will be sent when you're back online."
internal const val BUSY_MESSAGE = "Your homeserver is busy. Your changes will be sent a little later."

/** A line for the user, with one action ("Undo", "Try now") when there is one. */
class WriteMessage(
    val text: String,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
) {
    override fun toString(): String = text
}

/** [PhoneStore] flag: the user saw the one-time explanation that tags and posts are public. */
internal const val PUBLIC_WRITES_EXPLAINED = "public_writes_explained"

/**
 * How long the Pinakes server list stays the same after an edit before its earlier answers are asked
 * again ([WriteController]): each edit of the list in Settings is saved at once.
 */
internal val PINAKES_SETTLES = 2.seconds

internal const val EXPIRED_HAZARD_MESSAGE = "Your hazard report expired before it could be sent, so it was not posted."

/** Lifecycle of an in-drive hazard report submitted through [WriteController.submitHazardReport]. */
enum class HazardReportPhase {
    Sending,
    Sent,
    Failed,
}

/** Tracked state of an in-drive hazard report across activity recreations. */
data class HazardReportState(
    val id: Long,
    val phase: HazardReportPhase,
)

/** A hazard report still waiting when its lifetime has passed ([HazardKind.defaultLifetimeMillis] after it was written). */
internal fun WriteOp.isExpiredHazard(now: Long): Boolean {
    val hazard = (this as? WriteOp.TypedPost)?.draft as? TypedDraft.Hazard ?: return false
    return now >= at + hazard.type.defaultLifetimeMillis
}

internal const val SESSION_ENDED_MESSAGE = "Your sign-in has ended, so the change was not sent. Please sign in again."

/**
 * The user's writes about places: tags, posts, photos, lists and saved places.
 *
 * Every write shows at once ([own]) and goes into an outbox on this phone, which is sent in order
 * while the user is signed in and their homeserver answers. A write that fails for lack of a
 * connection stays and is retried ([flush], and on a timer); one the homeserver refuses is dropped,
 * which takes it off the screen again, with a [messages] line saying so. Where the user keeps a kind
 * of data on this phone only ("What is stored online"), it never goes to the outbox.
 *
 * All changes run in order on one queue; network calls run beside it, one write at a time.
 */
class WriteController(
    private val writes: suspend () -> PubkyWrites,
    private val store: WriteStore,
    private val phone: PhoneStore,
    private val files: OutboxFiles,
    private val account: StateFlow<AccountState>,
    /** Applies a change to the account's cached data (tags, saved places) once the homeserver took it. */
    private val updateAccount: ((CachedAccount) -> CachedAccount) -> Unit,
    /**
     * Reads the account again after a change, also when a refresh runs: a write found the session
     * ended (`true`: the homeserver answered), or the Pinakes server list changed (`false`: while the
     * homeserver is unreachable, its next retry reads it).
     */
    private val refreshAccount: (homeserverAnswered: Boolean) -> Unit,
    private val settings: () -> AppSettings,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val now: () -> Long,
    /**
     * Which web pages in the user's collections are places; the others count as other links, as
     * another app's posts in a collection do (the collections folder is shared with pubky.app).
     */
    private val webPages: WebPagePlaces,
    /**
     * Names and places the places of the user's homeserver data this phone knows no name or point for
     * ([placesToRead]); without it they are named by their link until their page is opened.
     */
    private val cards: PlaceCards? = null,
    /**
     * The addresses of the user's Pinakes servers, in order, as read from the phone and then stored
     * (never the built-in list used while the settings file cannot be opened): when they change, the
     * answers the earlier list gave are asked again ([pinakesChanged]).
     */
    private val pinakesServers: Flow<List<String>> = emptyFlow(),
    /** Waits between attempts while offline, and between reads of an account's data the disk failed; the last one repeats. */
    private val retryDelays: List<Duration> = listOf(15.seconds, 30.seconds, 60.seconds, 120.seconds, 300.seconds),
    /** Keeps phone-only collection covers and cached homeserver collection covers on this phone. */
    private val covers: CollectionCoverStore = NoCollectionCoverStore,
    /** Caches the signed-in user's private `route` posts (`/priv/maps/v1/posts/`) on this phone. */
    private val privateRouteCache: PrivateRouteCache? = null,
    /** Whether private `route` posts under Settings → Experimental are switched on. */
    private val privateRoutesEnabled: () -> Boolean = { settings().typedPosts },
) {
    private val mutableOwn = MutableStateFlow(OwnData())

    /** The user's own data with every write made on this phone. */
    val own: StateFlow<OwnData> = mutableOwn.asStateFlow()

    private val mutablePrivateRoutes = MutableStateFlow<List<OwnPrivateRoute>>(emptyList())

    /** The signed-in user's private `route` posts (`/priv/maps/v1/posts/`) with outbox changes applied. */
    val privateRoutes: StateFlow<List<OwnPrivateRoute>> = mutablePrivateRoutes.asStateFlow()

    private val mutablePrivateRoutesHidden = MutableStateFlow(false)

    /** True when the user is signed in, Experimental is off, and this account has private routes on its homeserver. */
    val privateRoutesHidden: StateFlow<Boolean> = mutablePrivateRoutesHidden.asStateFlow()

    private val mutablePrivateRoutesAccount = MutableStateFlow<String?>(null)

    /** The pubky whose private `route` posts [privateRoutes] holds: the signed-in user, null when nobody is. */
    val privateRoutesAccount: StateFlow<String?> = mutablePrivateRoutesAccount.asStateFlow()

    private val mutableAccountSignedOut = MutableStateFlow(false)

    /** True only when the controller sees [AccountState.SignedOut] (stays false while loading). */
    val accountSignedOut: StateFlow<Boolean> = mutableAccountSignedOut.asStateFlow()

    private val mutableMessages = MutableSharedFlow<WriteMessage>(extraBufferCapacity = 8)

    /**
     * One line for the user per write that could not be made, when writes wait for the homeserver,
     * and after a tag or list change (with Undo).
     */
    val messages: SharedFlow<WriteMessage> = mutableMessages.asSharedFlow()

    // Not known until the phone store is read: showing the one-time note until then is the safe side.
    private val mutablePublicWritesExplained = MutableStateFlow(false)

    /** Whether the user has already seen the one-time explanation that tags and posts are public. */
    val publicWritesExplained: StateFlow<Boolean> = mutablePublicWritesExplained.asStateFlow()

    private val mutableHiddenOverture = MutableStateFlow<Set<String>>(emptySet())

    /** Overture Maps places marked "Not here?" on this phone, kept across sign-outs. */
    val hiddenOverture: StateFlow<Set<String>> = mutableHiddenOverture.asStateFlow()

    private val mutableSignInFirst = MutableStateFlow<SignInFirst?>(null)

    /** A write that waits for the user to sign in; the app shows the sign-in while it is set. */
    val signInFirst: StateFlow<SignInFirst?> = mutableSignInFirst.asStateFlow()

    private val mutableInlineTagRequested = MutableStateFlow<String?>(null)

    /** Place URI whose inline tag field should open once its place page is back in view (after sign-in). */
    val inlineTagRequested: StateFlow<String?> = mutableInlineTagRequested.asStateFlow()

    private val mutableComposerRequested = MutableStateFlow<String?>(null)

    /** Place URI whose composer sheet should open once its place page is back in view (after sign-in). */
    val composerRequested: StateFlow<String?> = mutableComposerRequested.asStateFlow()

    private val mutableComposerSleptHere = MutableStateFlow(false)

    /** True when the pending [composerRequested] flow should open in stay ("Slept here") mode. */
    val composerSleptHere: StateFlow<Boolean> = mutableComposerSleptHere.asStateFlow()

    private val mutableWaiting = MutableStateFlow<Boolean?>(null)

    /**
     * Whether the outbox holds writes still to send (for the signed-in user); null until the
     * controller read the account it starts with and its outbox, so a start never reads as "nothing
     * waits" before the outbox was read. Android sends what waits with the app closed while it is true.
     */
    val waiting: StateFlow<Boolean?> = mutableWaiting.asStateFlow()

    private val nextHazardReportId = MutableStateFlow(0L)
    private val mutableHazardReport = MutableStateFlow<HazardReportState?>(null)

    /**
     * Latest in-drive hazard report started through [submitHazardReport], kept across activity
     * recreations until the UI clears it via [clearHazardReport].
     */
    val hazardReport: StateFlow<HazardReportState?> = mutableHazardReport.asStateFlow()

    /** The account the controller acts on is known (not [AccountState.Loading]). */
    private var accountKnown = false

    /** Whether the signed-in [viewer]'s outbox was read from [store] without error. */
    private var outboxRead = false

    /**
     * Whether all of the signed-in [viewer]'s data on the phone (outbox, lists, posts, names) was read:
     * until then nothing is sent, so a write made meanwhile never goes out before older ones still on disk.
     */
    private var accountRead = false

    /** Reads the account's data again after the disk failed ([readAccount]); [accountReadRetries] spaces the attempts. */
    private var accountReadJob: Job? = null
    private var accountReadRetries = 0

    /** Counts scheduled reads: only the latest one runs, so a read that was due as [flush] read at once is dropped. */
    private var accountReadAttempt = 0

    /** Whether the last account state seen said the homeserver is reached: coming back reads unread data at once. */
    private var accountOnline = false

    /**
     * When the last read of the account's data failed ([readAccount]). Triggers come in pairs (the account
     * state at start and the app coming to the front; [flush] as the phone comes online and the account
     * turning Online after the homeserver answered): the second does not read the failing disk again, which
     * would only push the next retry a step further away ([readAccountLater]).
     */
    private var accountReadFailedAt: Long? = null

    private val actions = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    @Volatile
    private var core: PubkyWrites? = null
    private var queue: List<QueuedOp> = emptyList()
    private var confirmed: List<Confirmed> = emptyList()
    private var lists: List<OwnList> = emptyList()
    private var cachedPosts: List<CachedOwnPost> = emptyList()
    private var ratings: List<OwnTypedPost> = emptyList()
    private var cachedPrivateRoutes: List<PrivateRouteRecord> = emptyList()
    private var hasStoredPrivateRoutes = false
    private var privateRoutesJob: Job? = null
    private var privateRoutesScanGen = 0L
    private var privateRoutesTried = false
    private var privateRoutesRetryOnOnline = false
    private var privateRoutesLoading = false

    /**
     * True while [cachedPrivateRoutes] holds every private route on the homeserver: the last scan
     * succeeded, read each route and stayed under its limit. Only then, and only within
     * [PRIVATE_ROUTES_WHOLE_SCAN_TRUSTED_MS] of [privateRoutesWholeScanAt], may deleting the last cached
     * route clear [hasStoredPrivateRoutes].
     */
    private var privateRoutesScanWhole = false

    /** When ([now]) the scan that set [privateRoutesScanWhole] ended. */
    private var privateRoutesWholeScanAt = 0L
    private var privateRoutesSinceScan: Map<String, PrivateRouteRecord> = emptyMap()
    private var privateRouteDeletesSinceScan: Set<String> = emptySet()
    private var privateRoutesReconcileJob: Job? = null
    private var privateRoutesReconcileGen = 0L
    private var privateRoutesFlagNeedsReconcile = false
    private var privateRoutesReconcileTried = false

    /**
     * The last 1-item check got a refusal, not a network error: it stays due (on disk too, so the next
     * start asks once more and the hidden-routes note can still go), but returning to the app, coming
     * back online and account updates do not ask again; opening Routes or You online does. A
     * check's own answer sets or clears it; making the check due, cancelling it or reading the account
     * clears it; opening Routes or You when no check can go out keeps it.
     */
    private var privateRoutesReconcileRefused = false
    private var phoneData = PhoneData()
    private var labels: Map<String, String> = emptyMap()
    private var points: Map<String, GeoPoint> = emptyMap()
    private var summaries: Map<String, KeptSummary> = emptyMap()
    private var viewer: String? = null
    private var listsLoaded = false
    private var postsLoaded = false
    private var postsTried = false
    private var postsScannedAt = 0L

    /** The lists were read once since the account came online (a failed read is retried only when asked). */
    private var listsTried = false

    /** Lists written while a scan runs, kept over its result. */
    private var listsSinceScan: Map<String, OwnList> = emptyMap()

    /** Place posts written while a scan runs, kept over its result. */
    private var postsSinceScan: Map<String, CachedOwnPost> = emptyMap()

    /** Ratings written while a scan runs, kept over its result. */
    private var ratingsSinceScan: Map<String, OwnTypedPost> = emptyMap()

    /** Place links of the user's own typed posts supplied from `TypedPostIndex`. */
    private var extraTypedPlaces: List<String> = emptyList()

    /** The outbox entry being sent, until its result is applied. */
    private var inFlight: Long? = null

    private class UnsaveBatch(
        val removed: MutableList<BookmarkActionTarget>,
        val pendingBySeq: MutableMap<Long, BookmarkActionTarget>,
        var undone: Boolean = false,
    )

    /** Phone and already-confirmed removals of an [unsaveMany] batch, until its queued unsaves finish. */
    private val unsaveBatches = HashMap<Long, UnsaveBatch>()
    private var listsLoading = false
    private var offline = false

    /** The last failure was the homeserver throttling or failing (429, 5xx), not the connection. */
    private var busy = false
    private var toldOffline = false
    private var retries = 0
    private var sendJob: Job? = null
    private var retryJob: Job? = null
    private var listsJob: Job? = null
    private var coverFetchJob: Job? = null
    private var coverFiles: Map<String, String> = emptyMap()
    private var coversFailed: Set<String> = emptySet()
    private var coverDeleteInFlight: String? = null
    private var coverDeletesTriedThisPass: Set<String> = emptySet()
    private var pendingCoverDeletes: Set<String> = emptySet()

    /**
     * The web pages in the homeserver lists that Pinakes knows as no place ([checkListPages]); [own]
     * shows their items as other links.
     */
    private var notPlacePages: Set<String> = emptySet()

    /**
     * Lists the user edited since the last scan of their root (in this process): shown even when only
     * other links are left in them, as are lists with an edit waiting in the outbox.
     */
    private var editedLists: Set<String> = emptySet()

    /** Asks Pinakes about the web pages the last list scan read. */
    private var pagesJob: Job? = null

    /** Counts the page checks: only the answers of the latest one are applied. */
    private var pagesChecks = 0

    /**
     * The places of this account a server answered a card read for ([nameMissing]): in this process, and
     * those it answered with no name, or no point where one was missing, within [NAMELESS_KEPT_FOR], kept
     * on the phone. Not asked again (a place named and placed is not asked anyway).
     */
    private var cardsAsked: Set<String> = emptySet()

    /**
     * The places whose card read no server answered for ([NameReads.failed]), the one that failed
     * longest ago first: asked again after the places not asked yet, in this order, so links a server
     * refuses do not hold the others back, also not a place whose read failed once behind three such
     * links (in page order they would stop every round before it).
     */
    private var cardsFailed: Set<String> = emptySet()

    /** Reads the cards of nameless or unplaced places ([nameMissing]). */
    private var namesJob: Job? = null

    /**
     * Counts the rounds of [nameMissing]; [namesReading] holds the one running until its answers are
     * applied on the queue (not only while its job runs), so a round starts only after the last one's.
     */
    private var namesRound = 0
    private var namesReading = false

    /** Counts sign-ins and sign-outs: a result is applied only for the account it was made for. */
    private var generation = 0

    /** Tells this run of the app from an earlier one in [OwnData.take]. */
    private val run = Random.nextLong()

    init {
        scope.launch {
            for (action in actions) {
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (
                    // A disk failure must not stop the queue or the app.
                    @Suppress("TooGenericExceptionCaught") e: Exception,
                ) {
                    tell("Pubky Maps could not store your change on this phone (${e::class.simpleName}).")
                    publish()
                }
            }
        }
        enqueue {
            phoneData = io { phone.read() }
            mutableHiddenOverture.value = phoneData.hiddenOverture
            mutablePublicWritesExplained.value = io { phone.flag(PUBLIC_WRITES_EXPLAINED) }
            ioOrNull { covers.prunePhoneCovers(phoneData.lists.mapNotNull { it.coverImage }.toSet()) }
            publish()
        }
        // The core's library spells places for comparing them; the writes are built once, beside the
        // queue (on Android without building the core, which waits for the first call to the homeserver).
        scope.launch {
            // A native library that does not load is an Error; the app goes on without writes.
            val built = attempt { coreWrites() }.getOrNull()
            enqueue {
                if (core == null) core = built
                publish()
                // The places are compared as the core spells them: the names wait for it.
                nameMissing()
                syncAccountCovers(prune = false)
            }
        }
        scope.launch { account.collect { state -> enqueue { accountChanged(state) } } }
        scope.launch {
            // The list as first read from the phone is the one the kept answers came from (or the
            // last one of an earlier run: one changed since a run ended is not told apart; nor are
            // answers of the built-in list, used before the file is read or while it cannot be opened).
            pinakesServers.distinctUntilChanged().drop(1).collectLatest {
                // Adding a server and moving it up, or a few edits in a row, ask again once.
                delay(PINAKES_SETTLES)
                enqueue { pinakesChanged() }
            }
        }
    }

    private fun enqueue(action: suspend () -> Unit) {
        actions.trySend(action)
    }

    private suspend fun <T> io(block: () -> T): T = withContext(io) { block() }

    /**
     * [block] on disk, or null when the disk fails: for what only saves requests, so a failing disk
     * neither stops the action it is part of nor tells the user a change of theirs was not stored.
     */
    private suspend fun <T> ioOrNull(block: () -> T): T? =
        try {
            io(block)
        } catch (e: CancellationException) {
            throw e
        } catch (
            // Any disk failure (SQLiteException, IOException...): what it would have saved is asked again.
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            null
        }

    private fun tell(message: String) {
        mutableMessages.tryEmit(WriteMessage(message))
    }

    private fun tell(message: WriteMessage) {
        mutableMessages.tryEmit(message)
    }

    /**
     * Marks that the user has made a public write on this phone, returning true if this was the
     * first one (so the UI can show the one-time explanation).
     */
    private suspend fun markPublicWritesExplainedNow(): Boolean {
        if (mutablePublicWritesExplained.value) return false
        mutablePublicWritesExplained.value = true
        io { phone.setFlag(PUBLIC_WRITES_EXPLAINED) }
        return true
    }

    private val signedIn: AccountState.SignedIn?
        get() = (account.value as? AccountState.SignedIn)?.takeUnless { it.signingOut }

    // --- What the user can do ---------------------------------------------------------------

    /** True when [intent] needs the user to sign in first (the data goes to their homeserver). */
    fun needsSignIn(intent: WriteIntent): Boolean {
        if (signedIn != null) return false
        return when (intent) {
            WriteIntent.Save -> settings().storage(DataKind.SavedPlaces) != StorageChoice.PhoneOnly

            WriteIntent.AddToList -> settings().storage(DataKind.Lists) != StorageChoice.PhoneOnly

            WriteIntent.Tag,
            WriteIntent.ConfirmCondition,
            WriteIntent.Post,
            WriteIntent.Photo,
            WriteIntent.SleptHere,
            WriteIntent.TypedPost,
            WriteIntent.AddLink,
            -> true
        }
    }

    /** Asks the user to sign in, then to continue with [intent] on [target]. */
    fun signInFirst(
        target: WriteTarget,
        intent: WriteIntent,
        tagLabel: String? = null,
        confirmPostUri: String? = null,
        confirmLabel: String? = null,
    ) {
        mutableSignInFirst.value = SignInFirst(target, intent, tagLabel, confirmPostUri, confirmLabel)
    }

    /** Marks [placeUri] to open its inline tag field when the place page is shown after sign-in. */
    fun requestInlineTag(placeUri: String) {
        mutableInlineTagRequested.value = placeUri
    }

    /** Clears the pending inline tag request once the place page has opened the field. */
    fun clearInlineTagRequest(placeUri: String) {
        if (mutableInlineTagRequested.value == placeUri) mutableInlineTagRequested.value = null
    }

    /** Marks [placeUri] to open its composer sheet when the place page is shown after sign-in. */
    fun requestComposer(
        placeUri: String,
        sleptHere: Boolean = false,
    ) {
        mutableComposerSleptHere.value = sleptHere
        mutableComposerRequested.value = placeUri
    }

    /** Clears the pending composer request once the place page has opened the sheet. */
    fun clearComposerRequest(placeUri: String) {
        if (mutableComposerRequested.value == placeUri) {
            mutableComposerRequested.value = null
            mutableComposerSleptHere.value = false
        }
    }

    /** The waiting write, once: the app continues with it after the sign-in. */
    fun takeSignInFirst(): SignInFirst? = mutableSignInFirst.value.also { mutableSignInFirst.value = null }

    /**
     * The user left the sign-in themselves (Back or the bar's arrow) without signing in: the write that
     * waited for it is dropped. The page merely leaving the screen (the activity recreated while the
     * user approves in Pubky Ring) keeps it.
     */
    fun leftSignIn() {
        if (signedIn == null) mutableSignInFirst.value = null
    }

    /** Tags the place with [label] (a valid label, see [tagLabel]); says so with Undo. */
    fun tag(
        target: WriteTarget,
        label: String,
    ): Unit =
        enqueue {
            if (!add(target, WriteOp.Tag(target.uri, label))) return@enqueue
            val firstPublic = markPublicWritesExplainedNow()
            send()
            val text =
                if (firstPublic) {
                    "Tagged “$label”. Public: anyone can read it and see that it is yours."
                } else {
                    "Tagged “$label”."
                }
            tell(
                WriteMessage(text, "Undo") {
                    enqueue {
                        if (add(target, WriteOp.Untag(target.uri, label))) send()
                    }
                },
            )
        }

    /**
     * Removes the user's tag [label] from the place whose links are [links]: from every link they
     * tagged it on (the tag lives on the link the user had then), else from [target]'s.
     */
    fun untag(
        target: WriteTarget,
        links: Set<String>,
        label: String,
    ): Unit =
        enqueue {
            val tagged =
                own.value.tags
                    .filter { it.label == label && it.place in links }
                    .map { it.place }
            val places = tagged.ifEmpty { listOf(target.uri) }.distinct()
            val added = places.map { place -> add(target, WriteOp.Untag(place, label)) }
            if (added.none { it }) return@enqueue
            send()
            tell(
                WriteMessage("Removed your tag “$label”.", "Undo") {
                    enqueue {
                        places.forEach { place -> add(target, WriteOp.Tag(place, label)) }
                        send()
                    }
                },
            )
        }

    /** Posts [text] about the place (a review). */
    fun post(
        target: WriteTarget,
        text: String,
    ) = enqueue {
        val trimmed = frozenTrim(text)
        val built = build { core, author -> core.buildPost(author, target.uri, trimmed) } ?: return@enqueue
        if (add(target, WriteOp.Post(target.uri, trimmed, now(), built.path, built.uri, built.json))) {
            markPublicWritesExplainedNow()
        }
        send()
    }

    /**
     * Posts a typed post (experimental) about the place: built now by the core, queued and sent like a
     * post. A `found` post's spot is in [draft] ([FoundWhere]). Calls [onBuilt] on completion with
     * whether the post was built and queued (`false` when the core refused it or nobody is signed in).
     */
    fun typedPost(
        target: WriteTarget,
        draft: TypedDraft,
        onBuilt: (Boolean) -> Unit = {},
    ) = enqueue {
        var builtOk = false
        try {
            queueTypedPost(target, draft) { builtOk = true }
        } finally {
            onBuilt(builtOk)
        }
    }

    /**
     * Submits an in-drive hazard report ([target], [draft]) and publishes its build/queue status on
     * [hazardReport] under the returned submission ID so an activity recreated mid-send keeps the
     * card busy and observes completion or failure.
     */
    fun submitHazardReport(
        target: WriteTarget,
        draft: TypedDraft.Hazard,
    ): Long {
        val id = nextHazardReportId.updateAndGet { it + 1L }
        mutableHazardReport.update { current ->
            if (current == null || current.id < id) HazardReportState(id = id, phase = HazardReportPhase.Sending) else current
        }
        enqueue {
            var builtOk = false
            try {
                queueTypedPost(target, draft) { builtOk = true }
            } finally {
                val phase = if (builtOk) HazardReportPhase.Sent else HazardReportPhase.Failed
                mutableHazardReport.update { current ->
                    if (current?.id == id) current.copy(phase = phase) else current
                }
            }
        }
        return id
    }

    /**
     * Clears [hazardReport] when its tracked submission matches [id] (or any submission when [id]
     * is null).
     */
    fun clearHazardReport(id: Long? = null) {
        mutableHazardReport.update { current ->
            if (current != null && (id == null || current.id == id)) null else current
        }
    }

    private suspend fun queueTypedPost(
        target: WriteTarget,
        draft: TypedDraft,
        onQueued: () -> Unit,
    ) {
        val trimmed = draft.trimmed()
        val built = build { core, author -> core.buildTypedPost(author, target.uri, trimmed) } ?: return
        if (!add(target, WriteOp.TypedPost(target.uri, trimmed, now(), built.path, built.uri, built.json))) {
            return
        }
        onQueued()
        markPublicWritesExplainedNow()
        send()
    }

    /** Deletes the user's typed post [uri] about the place, through the outbox like the other writes. */
    fun deleteTypedPost(
        target: WriteTarget,
        uri: String,
    ) = enqueue {
        if (add(target, WriteOp.DeleteTypedPost(target.uri, uri))) send()
    }

    /**
     * Toggles the signed-in user's `still-there` or `gone` social tag on condition post [postUri],
     * clearing the opposite confirmation first when switching sides.
     */
    fun toggleConditionConfirmation(
        target: WriteTarget,
        postUri: String,
        label: String,
        fallbackMine: Set<String> = emptySet(),
        toggle: Boolean = true,
    ): Unit =
        enqueue {
            val canonical = canonicalConfirmPostUri(postUri)
            if (!isMapsTypedPostUri(canonical) || !isConfirmTagLabel(label)) return@enqueue
            val currentOwn = own.value
            val current =
                if (currentOwn.known) {
                    currentOwn.postTags
                        .filter { canonicalConfirmPostUri(it.postUri) == canonical }
                        .map { it.label }
                        .toSet()
                } else {
                    fallbackMine
                }
            if (toggle && label in current) {
                if (!add(target, WriteOp.PostTag(target.uri, canonical, label, remove = true))) return@enqueue
                send()
                tell(
                    WriteMessage("Removed your confirmation.", "Undo") {
                        enqueue {
                            if (add(target, WriteOp.PostTag(target.uri, canonical, label, remove = false))) send()
                        }
                    },
                )
            } else {
                val other = if (label == STILL_THERE_TAG) GONE_TAG else STILL_THERE_TAG
                val hadOther = other in current
                if (hadOther && !add(target, WriteOp.PostTag(target.uri, canonical, other, remove = true))) return@enqueue
                if (!add(target, WriteOp.PostTag(target.uri, canonical, label, remove = false))) return@enqueue
                val firstPublic = markPublicWritesExplainedNow()
                send()
                val baseText = if (label == STILL_THERE_TAG) "Confirmed “Still there”." else "Reported “Gone”."
                val text =
                    if (firstPublic) {
                        "$baseText Public: anyone can read it and see that it is yours."
                    } else {
                        baseText
                    }
                tell(
                    WriteMessage(text, "Undo") {
                        enqueue {
                            add(target, WriteOp.PostTag(target.uri, canonical, label, remove = true))
                            if (hadOther) add(target, WriteOp.PostTag(target.uri, canonical, other, remove = false))
                            send()
                        }
                    },
                )
            }
        }

    /**
     * Queues a private `route` post under `/priv/maps/v1/posts/` built from [draft] only when the
     * signed-in account still matches [expectedAccount], notifying [onQueued] with the optimistic
     * [SavedRoute] (or null when refused, signed out, invalid, or not queued). [undoDelete] puts back
     * a route the user just deleted, also with Experimental off: the switch only decides where new
     * routes go.
     */
    fun savePrivateRoute(
        draft: PrivateRouteDraft,
        expectedAccount: String,
        routeSignature: String? = null,
        gpxHash: String? = null,
        undoDelete: Boolean = false,
        onQueued: (SavedRoute?) -> Unit = {},
    ) = enqueue {
        var saved: SavedRoute? = null
        try {
            if (viewer != expectedAccount || currentSignedInKey() != expectedAccount) return@enqueue
            if (!undoDelete && !privateRoutesEnabled()) {
                tell("Typed posts are switched off.")
                return@enqueue
            }
            val built =
                build { core, author -> if (author == expectedAccount) core.buildPrivateRoute(author, draft) else null }
                    ?: return@enqueue
            if (viewer != expectedAccount || currentSignedInKey() != expectedAccount) return@enqueue
            if (!undoDelete && !privateRoutesEnabled()) return@enqueue
            val timestamp = now()
            val op = WriteOp.SavePrivateRoute("", draft, timestamp, built.path, built.uri, built.json, routeSignature, gpxHash)
            if (add(WriteTarget("", null), op)) {
                val id = privateRouteIdFromPath(built.path)
                val editId = privateRouteEditIdFromPath(built.path)
                val record = PrivateRouteRecord(built.uri, built.path, id, editId, timestamp, draft, routeSignature, gpxHash)
                cancelPrivateRoutesReconcile(clearPending = true)
                if (!hasStoredPrivateRoutes) {
                    hasStoredPrivateRoutes = true
                    ioOrNull { store.setHasPrivateRoutes(true) }
                }
                saved = privateRouteQueuedSummary(record)
            }
            send()
        } finally {
            onQueued(saved)
        }
    }

    /** Queues renaming an existing private `route` post [uri] to [name]. */
    fun renamePrivateRoute(
        uri: String,
        name: String,
    ) = enqueue {
        if (!activePrivateOwner(privateRouteOwner(uri))) return@enqueue
        val clean = clipRouteName(name)
        if (clean.isEmpty()) return@enqueue
        if (add(WriteTarget("", null), WriteOp.RenamePrivateRoute(uri = uri, name = clean))) send()
    }

    /** Queues deleting an existing private `route` post [uri] (all versions). */
    fun deletePrivateRoute(
        uri: String,
        name: String,
    ) = enqueue {
        if (!activePrivateOwner(privateRouteOwner(uri))) return@enqueue
        if (add(WriteTarget("", null), WriteOp.DeletePrivateRoute(uri = uri, name = name))) {
            cancelPrivateRoutesReconcile()
            send()
        }
    }

    /**
     * Reads the user's private `route` posts from `/priv/maps/v1/posts/` when Experimental is on; when
     * it is off, runs a 1-item check still due after a delete, also one the homeserver refused before.
     */
    fun refreshPrivateRoutes() =
        enqueue {
            if (privateRoutesEnabled()) {
                loadPrivateRoutes()
            } else if (privateRoutesFlagNeedsReconcile) {
                reconcilePrivateRoutesFlag()
            }
        }

    /** Updates private-route cache visibility when Settings → Experimental changes. */
    fun setTypedPostsEnabled(enabled: Boolean) =
        enqueue {
            if (!enabled) {
                // A 1-item check runs only while Experimental is off, so one already running stays: a switch is
                // reported twice (the Experimental screen, then the Application's settings watcher), and the
                // second "off" must not cancel the check the first one started and ask again.
                clearPrivateRoutesState(keepRunningReconcile = true)
                ioOrNull { privateRouteCache?.clear() }
                publish()
                // A delete left the flag for a scan that failed or was just cancelled: the 1-item check decides.
                if (privateRoutesFlagNeedsReconcile && !privateRoutesReconcileRefused) reconcilePrivateRoutesFlag()
            } else if (viewer != null) {
                cancelPrivateRoutesReconcile(clearPending = false)
                // Already on (App and the Application both report it at start): the cache and the last
                // scan stand; reading the cache again would forget that the scan was whole.
                if (!privateRoutesTried && !privateRoutesLoading) loadCachedPrivateRoutes(viewer!!)
                publish()
                if (canSend() && !privateRoutesTried) loadPrivateRoutes()
            }
        }

    /**
     * Edits the user's public `note` or `image` [post] about the place (writing a new post version on
     * the homeserver via the outbox), keeping [keptAttachments] and uploading any [addedPhotos] first.
     */
    fun editPost(
        target: WriteTarget,
        post: OwnPost,
        newText: String,
        keptAttachments: List<EditPostAttachment>? = null,
        addedPhotos: List<ComposerPhoto> = emptyList(),
        baseAttachments: List<String>? = if (post.isPhoto && keptAttachments != null) post.attachments else null,
        onQueued: (Boolean) -> Unit = {},
    ) = enqueue {
        var queued = false
        try {
            val postUri = post.uri
            if (postUri == null) {
                tell("This post can't be edited yet.")
                return@enqueue
            }
            val trimmed = frozenTrim(newText)
            if (codePointCount(trimmed) > POST_MAX) {
                tell("Your post can have at most $POST_MAX characters.")
                return@enqueue
            }
            if (!post.isPhoto) {
                if (trimmed.isEmpty()) {
                    tell("Write something before saving.")
                    return@enqueue
                }
                if (keptAttachments != null || addedPhotos.isNotEmpty()) {
                    tell("Only photo posts can have photos.")
                    return@enqueue
                }
                if (trimmed == frozenTrim(post.text)) {
                    queued = true
                    return@enqueue
                }
                if (!add(target, WriteOp.EditPost(place = target.uri, postUri = postUri, text = trimmed, at = post.at))) {
                    return@enqueue
                }
                queued = true
                tell("Saved changes to post.")
                send()
                return@enqueue
            }
            val kept =
                keptAttachments
                    ?: post.attachments.mapIndexed { index, uri ->
                        EditPostAttachment(uri, post.attachmentAlts.getOrNull(index))
                    }
            if (kept.isEmpty() && addedPhotos.isEmpty()) {
                tell("A photo post needs at least one photo.")
                return@enqueue
            }
            if (kept.any { altLength(it.alt.orEmpty()) > ALT_MAX } || addedPhotos.any { altLength(it.alt) > ALT_MAX }) {
                tell("Each photo description can have at most $ALT_MAX characters.")
                return@enqueue
            }
            val normalizedKeptAlts = kept.map { photoAlt(it.alt) }
            val originalAlts = post.attachments.indices.map { index -> photoAlt(post.attachmentAlts.getOrNull(index)) }
            if (
                addedPhotos.isEmpty() &&
                trimmed == frozenTrim(post.text) &&
                kept.map { it.fileUri } == post.attachments &&
                normalizedKeptAlts == originalAlts
            ) {
                queued = true
                return@enqueue
            }
            val builtSet =
                if (addedPhotos.isEmpty()) {
                    null
                } else {
                    build { core, author ->
                        if (kept.size + addedPhotos.size > core.maxPhotoAttachments) {
                            throw CoreFailure.Other("attachments: at most ${core.maxPhotoAttachments}")
                        }
                        core.buildPhotos(
                            author,
                            target.uri,
                            addedPhotos.map { PhotoAttachmentInput(it.photo.bytes, it.photo.mimeType, photoAlt(it.alt)) },
                            null,
                        )
                    } ?: return@enqueue
                }
            val writtenFiles =
                if (builtSet == null) {
                    emptyList()
                } else {
                    val fileResult =
                        attempt {
                            io {
                                val written = ArrayList<String>(addedPhotos.size)
                                try {
                                    for (item in addedPhotos) {
                                        written += files.write(item.photo.bytes)
                                    }
                                    written
                                } catch (e: Throwable) {
                                    written.forEach { path -> runCatching { files.delete(path) } }
                                    throw e
                                }
                            }
                        }
                    val err = fileResult.exceptionOrNull()
                    if (err != null) {
                        tell("Couldn't keep the photos on this phone: ${(err as? CoreFailure)?.reason ?: err.message}")
                        return@enqueue
                    }
                    fileResult.getOrNull() ?: return@enqueue
                }
            val uploads =
                builtSet
                    ?.filePaths
                    ?.mapIndexed { index, remotePath ->
                        WriteOp.PhotoUpload(file = writtenFiles[index], filePath = remotePath)
                    }.orEmpty()
            val addedAlts = addedPhotos.map { photoAlt(it.alt) }
            val effectiveBase = baseAttachments ?: post.attachments
            val op =
                WriteOp.EditPost(
                    place = target.uri,
                    postUri = postUri,
                    text = trimmed,
                    at = post.at,
                    keepAttachments = kept.map { it.fileUri },
                    keepAttachmentAlts = normalizedKeptAlts,
                    addUploads = uploads,
                    addAttachmentAlts = addedAlts,
                    baseAttachments = effectiveBase,
                )
            var enqueued = false
            try {
                enqueued = add(target, op)
            } finally {
                if (!enqueued && writtenFiles.isNotEmpty()) {
                    withContext(NonCancellable + io) {
                        writtenFiles.forEach { path -> runCatching { files.delete(path) } }
                    }
                }
            }
            if (!enqueued) return@enqueue
            queued = true
            tell("Saved changes to post.")
            send()
        } finally {
            onQueued(queued)
        }
    }

    /** Deletes the user's public `note` or `image` post [uri] (every version on the homeserver). */
    fun deletePost(
        target: WriteTarget,
        uri: String,
    ) = enqueue {
        if (add(target, WriteOp.DeletePost(target.uri, uri))) {
            tell("Deleted post.")
            send()
        }
    }

    /** Posts [photo] of the place with its [alt] text and [caption]. */
    fun photo(
        target: WriteTarget,
        photo: PreparedPhoto,
        alt: String?,
        caption: String?,
    ) = enqueue {
        val shownCaption = caption?.let(::frozenTrim)?.ifEmpty { null }
        val built =
            build { core, author ->
                core.buildPhoto(author, target.uri, photo.bytes, photo.mimeType, photoAlt(alt), shownCaption)
            } ?: return@enqueue
        val file = io { files.write(photo.bytes) }
        val added =
            add(
                target,
                WriteOp.Photo(
                    place = target.uri,
                    file = file,
                    caption = shownCaption,
                    at = now(),
                    filePath = built.filePath,
                    path = built.post.path,
                    uri = built.post.uri,
                    json = built.post.json,
                    attachmentAlts = listOf(photoAlt(alt)),
                ),
            )
        if (added) {
            clearPendingCoverDeletesForPaths(listOf(built.filePath))
            markPublicWritesExplainedNow()
        }
        send()
    }

    /**
     * Posts from the unified composer: optional half-star [rating] (when experimental typed posts are on),
     * optional [text], and zero or more [photos] (each with optional alt text). Sends ONE `image` post
     * attaching every photo (plus a separate `Rating` / `note` post as needed). Builds every object
     * and stores all photo bytes on this phone before enqueueing anything, and notifies [onQueued] once
     * everything is queued (`true`) or refused/failed (`false`) so the UI never discards an unsent draft.
     */
    fun compose(
        target: WriteTarget,
        text: String,
        photos: List<ComposerPhoto>,
        rating: Int = 0,
        onQueued: (Boolean) -> Unit = {},
    ) = enqueue {
        var queued = false
        try {
            val trimmed = frozenTrim(text)
            val hasText = trimmed.isNotEmpty()
            val hasRating = rating in TypedLimits.RATING_MIN_HALF_STARS..TypedLimits.RATING_MAX_HALF_STARS
            val reviewText = if (hasRating && hasText && codePointCount(trimmed) <= TypedLimits.RATING_TEXT) trimmed else null
            val postText = if (hasText && reviewText == null) trimmed else null
            val at = now()
            val prepared =
                build { core, author ->
                    val review =
                        if (hasRating) {
                            val draft = TypedDraft.Rating(rating, reviewText)
                            draft to core.buildTypedPost(author, target.uri, draft)
                        } else {
                            null
                        }
                    val builtPhotos =
                        if (photos.isEmpty()) {
                            null
                        } else {
                            core.buildPhotos(
                                author,
                                target.uri,
                                photos.map { PhotoAttachmentInput(it.photo.bytes, it.photo.mimeType, photoAlt(it.alt)) },
                                postText,
                            )
                        }
                    val builtPost = if (photos.isEmpty() && postText != null) core.buildPost(author, target.uri, postText) else null
                    Triple(review, builtPhotos, builtPost)
                } ?: return@enqueue
            val (review, builtPhotos, builtPost) = prepared
            if (review == null && builtPhotos == null && builtPost == null) return@enqueue
            val writtenFiles =
                if (builtPhotos == null) {
                    emptyList()
                } else {
                    val fileResult =
                        attempt {
                            io {
                                val written = ArrayList<String>(photos.size)
                                try {
                                    for (item in photos) {
                                        written += files.write(item.photo.bytes)
                                    }
                                    written
                                } catch (e: Throwable) {
                                    written.forEach { path -> runCatching { files.delete(path) } }
                                    throw e
                                }
                            }
                        }
                    val err = fileResult.exceptionOrNull()
                    if (err != null) {
                        tell("Couldn't keep the photos on this phone: ${(err as? CoreFailure)?.reason ?: err.message}")
                        return@enqueue
                    }
                    fileResult.getOrNull() ?: return@enqueue
                }
            val uploads =
                builtPhotos
                    ?.filePaths
                    ?.mapIndexed { index, remotePath ->
                        WriteOp.PhotoUpload(file = writtenFiles[index], filePath = remotePath)
                    }.orEmpty()
            val ops =
                buildList {
                    review?.let { (draft, built) ->
                        add(WriteOp.TypedPost(target.uri, draft, at, built.path, built.uri, built.json))
                    }
                    builtPhotos?.let {
                        add(
                            WriteOp.Photo(
                                place = target.uri,
                                caption = postText,
                                at = at,
                                path = it.post.path,
                                uri = it.post.uri,
                                json = it.post.json,
                                files = uploads,
                                attachmentAlts = photos.map { item -> photoAlt(item.alt) },
                            ),
                        )
                    }
                    builtPost?.let {
                        add(WriteOp.Post(target.uri, postText!!, at, it.path, it.uri, it.json))
                    }
                }
            var enqueued = false
            try {
                enqueued = addAll(target, ops)
            } finally {
                if (!enqueued && writtenFiles.isNotEmpty()) {
                    withContext(NonCancellable + io) {
                        writtenFiles.forEach { path -> runCatching { files.delete(path) } }
                    }
                }
            }
            if (!enqueued) return@enqueue
            clearPendingCoverDeletesForPaths(uploads.map { it.filePath })
            markPublicWritesExplainedNow()
            queued = true
            send()
        } finally {
            onQueued(queued)
        }
    }

    /** The Rust core's attachment limit per post, read off the main thread once the core loads. */
    suspend fun photoLimit(): Int = coreWrites().maxPhotoAttachments

    /** Saves the place where the user keeps saved places: on this phone, or privately on the homeserver. */
    fun save(target: WriteTarget) =
        enqueue {
            keepPointPage(target)
            if (settings().storage(DataKind.SavedPlaces) == StorageChoice.PhoneOnly) {
                val partial = target.summary != null && target.summaryPartial
                val saved = PhoneSaved(normalize(target.uri), target.name, now(), target.point, target.summary, partial)
                io { phone.save(saved) }
                phoneData = phoneData.copy(saved = listOf(saved) + phoneData.saved.filterNot { it.place == saved.place })
                publish()
            } else {
                add(target, WriteOp.Save(target.uri, savedAt = now()))
                send()
            }
        }

    /**
     * The page of the place whose links are [links] shows it as [target]: a place the user saved or
     * tagged that has no name, point or summary on this phone (saved on another device, before the last
     * sign-out, or before its card loaded) keeps [target]'s, so the Saved and Account pages name it, the
     * Saved page says what and where it is and the map shows its badge. Points are kept for saved
     * places and places in the user's lists (a collection's GPX file needs them), summaries for saved
     * places and (signed in) places in the user's lists; a name, point or summary already kept stays, except a summary taken without Pinakes, which a full one
     * replaces ([KeptSummary.partial]); other places keep nothing.
     */
    fun remember(
        target: WriteTarget,
        links: Set<String>,
    ) = enqueue {
        val own = mutableOwn.value
        val mine = own.forPlace(links)
        val name = target.name
        val point = target.point
        val summary = target.summary
        val partial = target.summaryPartial
        var changed = false
        mine.saved.filter { it.kept == Kept.Phone }.forEach { entry ->
            val kept = phoneData.saved.firstOrNull { normalize(it.place) == entry.place } ?: return@forEach
            val keptSummary = kept.summary?.let { KeptSummary(it, kept.summaryPartial) }
            val filled =
                kept.copy(name = kept.name ?: name, point = kept.point ?: entry.point ?: point).let {
                    if (keptSummary.replacedBy(summary, partial)) it.copy(summary = summary, summaryPartial = partial) else it
                }
            if (filled != kept) {
                io { phone.save(filled) }
                phoneData = phoneData.copy(saved = phoneData.saved.map { if (it == kept) filled else it })
                changed = true
            }
        }
        // A collection on this phone keeps where its places are, for its GPX file: one added before it
        // kept points, or from a page that did not know its point yet, gets it when its page opens.
        if (point != null) {
            mine.lists.filter { it.kept == Kept.Phone }.forEach { list ->
                val kept = phoneData.lists.firstOrNull { it.uri == list.uri } ?: return@forEach
                val unplaced = kept.items.map(::normalize).filter { it in links && it !in kept.points }
                if (unplaced.isEmpty()) return@forEach
                val filled = kept.copy(points = kept.points + unplaced.associateWith { point })
                io { phone.putList(filled) }
                phoneData = phoneData.copy(lists = phoneData.lists.map { if (it.uri == kept.uri) filled else it })
                changed = true
            }
        }
        // Not while signing out: the account's store is about to be cleared.
        if (viewer != null && signedIn?.user?.publicKey == viewer) {
            val homeSaved = mine.saved.filter { it.kept != Kept.Phone }
            val unnamed =
                homeSaved.filter { it.name == null }.map { it.place } +
                    mine.tags
                        .orEmpty()
                        .map { it.place }
                        .filter { it !in own.names } +
                    (mine.posts + mine.photos)
                        .map { it.place }
                        .filter { it !in own.names } +
                    mine.typedPosts
                        .map { it.place }
                        .filter { it !in own.names } +
                    extraTypedPlaces
                        .filter { it in links && it !in own.names }
            if (name != null) {
                unnamed.distinct().forEach { place ->
                    io { store.putLabel(place, name) }
                    labels = labels + (place to name)
                    changed = true
                }
            }
            val listed = mine.lists.flatMap { list -> list.items.filter { it in links } }
            if (point != null) {
                // The places in the account's collections too, for a collection's GPX file (one on
                // this phone keeps its own, above).
                val homeListed = mine.lists.filter { it.kept != Kept.Phone }.flatMap { list -> list.items.filter { it in links } }
                (homeSaved.filter { it.point == null }.map { it.place } + homeListed.filter { it !in points })
                    .distinct()
                    .forEach { place ->
                        io { store.putPoint(place, point) }
                        points = points + (place to point)
                        changed = true
                    }
            }
            if (summary != null) {
                (homeSaved.map { it.place } + listed).distinct().filter { summaries[it].replacedBy(summary, partial) }.forEach { place ->
                    val kept = KeptSummary(summary, partial)
                    io { store.putSummary(place, kept) }
                    summaries = summaries + (place to kept)
                    changed = true
                }
            }
        }
        if (changed) publish()
    }

    /** Removes every saved copy of the place whose links are [links] (on this phone and on the homeserver). */
    fun unsave(
        target: WriteTarget,
        links: Set<String>,
    ) = enqueue {
        val entries = own.value.saved.filter { it.place in links }
        entries.filter { it.kept == Kept.Phone }.forEach { entry ->
            io { phone.unsave(entry.place) }
            phoneData = phoneData.copy(saved = phoneData.saved.filterNot { it.place == entry.place })
        }
        val homeserver = entries.filter { it.kept != Kept.Phone }.map { it.place }
        homeserver.distinct().forEach { add(target, WriteOp.Unsave(it)) }
        publish()
        send()
    }

    /**
     * Removes the selected [items] from the user's bookmarks (on this phone and on the homeserver),
     * offering **Undo** to restore them with their saved names, points, summaries and timestamps.
     */
    fun unsaveMany(
        items: List<BookmarkActionTarget>,
        onDone: (Boolean) -> Unit = {},
    ) = enqueue {
        var done = false
        try {
            val current = own.value.saved.associateBy { normalize(it.place) to it.kept }
            val distinct =
                items
                    .distinctBy { normalize(it.target.uri) to it.kept }
                    .mapNotNull { item ->
                        val key = normalize(item.target.uri) to item.kept
                        val entry = current[key] ?: return@mapNotNull null
                        val partial =
                            if (item.target.summary != null) {
                                item.target.summaryPartial
                            } else if (entry.kept == Kept.Phone) {
                                phoneData.saved.firstOrNull { normalize(it.place) == key.first }?.summaryPartial == true
                            } else {
                                summaries[key.first]?.partial == true
                            }
                        item.copy(
                            target =
                                item.target.copy(
                                    name = item.target.name ?: entry.name,
                                    point = item.target.point ?: entry.point,
                                    pointPage = item.target.pointPage || entry.pointPage,
                                    summary = item.target.summary ?: entry.summary,
                                    summaryPartial = partial,
                                ),
                            savedAt = item.savedAt.takeIf { it > 0L } ?: entry.savedAt,
                        )
                    }
            if (distinct.isEmpty()) return@enqueue
            val hasHomeserver = distinct.any { it.kept != Kept.Phone }
            if (hasHomeserver && signedIn == null) {
                tell("Sign in to change this.")
                return@enqueue
            }
            val homeTargets = distinct.filter { it.kept != Kept.Phone }.distinctBy { normalize(it.target.uri) }
            val homeOps = homeTargets.map { it.target to WriteOp.Unsave(it.target.uri) }
            val phoneItems = distinct.filter { it.kept == Kept.Phone }
            val queuedHomeOps =
                if (homeOps.isEmpty()) {
                    emptyList()
                } else {
                    // Queue the homeserver unsaves before deleting phone bookmarks so a failure leaves phone data intact.
                    addTargetsWithQueued(homeOps, publish = phoneItems.isEmpty()) ?: return@enqueue
                }
            val batch =
                if (queuedHomeOps.isEmpty()) {
                    null
                } else {
                    val pendingBySeq = queuedHomeOps.zip(homeTargets).associate { (op, item) -> op.seq to item }.toMutableMap()
                    UnsaveBatch(removed = mutableListOf(), pendingBySeq = pendingBySeq).also { created ->
                        queuedHomeOps.forEach { op -> unsaveBatches[op.seq] = created }
                    }
                }
            if (homeOps.isNotEmpty()) send()
            if (phoneItems.isNotEmpty()) {
                phoneItems.forEach { item ->
                    val place = normalize(item.target.uri)
                    io { phone.unsave(place) }
                    phoneData = phoneData.copy(saved = phoneData.saved.filterNot { normalize(it.place) == place })
                    batch?.removed?.add(item)
                }
                publish()
            }
            done = true
            onDone(true)
            val count = distinct.size
            val text = if (count == 1) "Removed 1 bookmark." else "Removed $count bookmarks."
            tell(
                WriteMessage(text, "Undo") {
                    enqueue {
                        batch?.undone = true
                        restoreBookmarksNow(distinct)
                    }
                },
            )
        } finally {
            if (!done) onDone(false)
        }
    }

    /** Restores bookmarks removed by [unsaveMany]. */
    fun restoreBookmarks(items: List<BookmarkActionTarget>) = enqueue { restoreBookmarksNow(items) }

    private fun restoreUnsaveBatch(
        batch: UnsaveBatch,
        phoneOnly: Boolean = false,
    ) = enqueue {
        if (batch.undone) return@enqueue
        batch.undone = true
        val items =
            if (phoneOnly) {
                batch.removed.filter { it.kept == Kept.Phone }
            } else {
                batch.removed.toList() + batch.pendingBySeq.values
            }
        restoreBookmarksNow(items)
    }

    private suspend fun restoreBookmarksNow(items: List<BookmarkActionTarget>) {
        if (items.isEmpty()) return
        val hasHomeserver = items.any { it.kept != Kept.Phone }
        if (hasHomeserver && signedIn == null) {
            tell("Sign in to change this.")
            return
        }
        val phoneItems = items.filter { it.kept == Kept.Phone }
        val homeTargets = items.filter { it.kept != Kept.Phone }.distinctBy { normalize(it.target.uri) }
        val homeOps = homeTargets.map { it.target to WriteOp.Save(it.target.uri, savedAt = it.savedAt) }
        if (homeOps.isNotEmpty() && !addTargets(homeOps, publish = phoneItems.isEmpty())) return
        if (homeOps.isNotEmpty()) send()
        homeTargets.forEach { keepPointPage(it.target) }
        if (phoneItems.isNotEmpty()) {
            val restored =
                phoneItems.map { item ->
                    keepPointPage(item.target)
                    val place = normalize(item.target.uri)
                    val partial = item.target.summary != null && item.target.summaryPartial
                    PhoneSaved(
                        place = place,
                        name = item.target.name,
                        savedAt = item.savedAt,
                        point = item.target.point,
                        summary = item.target.summary,
                        summaryPartial = partial,
                    )
                }
            val replaced = restored.map { it.place }.toSet()
            restored.forEach { saved -> io { phone.save(saved) } }
            phoneData = phoneData.copy(saved = restored + phoneData.saved.filterNot { normalize(it.place) in replaced })
            publish()
        }
    }

    /** Adds all [targets] not already in [list], respecting the collection capacity limit, with Undo. */
    fun addManyToList(
        targets: List<WriteTarget>,
        list: OwnList,
        onDone: (Boolean) -> Unit = {},
    ): Unit =
        enqueue {
            if (targets.isEmpty()) {
                onDone(false)
                return@enqueue
            }
            val current = own.value.lists.firstOrNull { it.uri == list.uri } ?: list
            val existing = current.items.map(::normalize).toSet()
            val toAdd = targets.distinctBy { normalize(it.uri) }.filter { normalize(it.uri) !in existing }
            if (toAdd.isEmpty()) {
                tell(if (targets.size <= 1) "Already in “${current.name}”." else "All selected places are already in “${current.name}”.")
                onDone(false)
                return@enqueue
            }
            val room = (OwnList.MAX_LIST_ITEMS - current.items.size - current.otherItems).coerceAtLeast(0)
            if (room == 0) {
                tell(fullListMessage(current))
                onDone(false)
                return@enqueue
            }
            if (toAdd.size > room) {
                tell("“${current.name}” can only fit $room more ${if (room == 1) "place" else "places"}.")
                onDone(false)
                return@enqueue
            }
            if (current.kept != Kept.Phone && signedIn == null) {
                tell("Sign in to change this.")
                onDone(false)
                return@enqueue
            }
            if (current.kept == Kept.Phone) {
                toAdd.forEach { keepPointPage(it) }
                val latest = phoneData.lists.firstOrNull { it.uri == current.uri } ?: current
                val addPlaces = toAdd.map { normalize(it.uri) }
                val items = (latest.items + addPlaces).distinct()
                val names = latest.names + toAdd.mapNotNull { t -> t.name?.let { normalize(t.uri) to it } }
                val points = latest.points + toAdd.mapNotNull { t -> t.point?.let { normalize(t.uri) to it } }
                val updated = latest.copy(items = items, names = names, points = points)
                io { phone.putList(updated) }
                phoneData = phoneData.copy(lists = phoneData.lists.filterNot { it.uri == current.uri } + updated)
                publish()
            } else {
                val op =
                    WriteOp.EditListMany(
                        place = toAdd.first().uri,
                        places = toAdd.map { it.uri },
                        list = current.uri,
                        remove = false,
                    )
                if (!addTargets(listOf(toAdd.first() to op))) {
                    onDone(false)
                    return@enqueue
                }
                toAdd.forEach { keepPointPage(it) }
                toAdd.drop(1).forEach { keepTargetMetadata(it) }
                send()
            }
            onDone(true)
            val firstPublic = current.kept == Kept.Public && markPublicWritesExplainedNow()
            val addedText =
                if (toAdd.size == 1) "Added to “${current.name}”." else "Added ${toAdd.size} places to “${current.name}”."
            val text =
                if (firstPublic) {
                    "$addedText Public: anyone can read it and see that it is yours."
                } else {
                    addedText
                }
            tell(WriteMessage(text, "Undo") { removeManyFromList(toAdd, current) })
        }

    /** Removes [targets] from [list] (used as Undo for [addManyToList]). */
    fun removeManyFromList(
        targets: List<WriteTarget>,
        list: OwnList,
    ): Unit =
        enqueue {
            val current = own.value.lists.firstOrNull { it.uri == list.uri } ?: list
            val links = targets.map { normalize(it.uri) }.toSet()
            val stored = current.items.filter { normalize(it) in links }
            if (stored.isEmpty()) return@enqueue
            if (current.kept == Kept.Phone) {
                val latest = phoneData.lists.firstOrNull { it.uri == current.uri } ?: current
                val updated =
                    latest.copy(
                        items = latest.items.filterNot { normalize(it) in links },
                        names = latest.names.filterKeys { normalize(it) !in links },
                        points = latest.points.filterKeys { normalize(it) !in links },
                    )
                io { phone.putList(updated) }
                phoneData = phoneData.copy(lists = phoneData.lists.filterNot { it.uri == current.uri } + updated)
                publish()
            } else {
                val op =
                    WriteOp.EditListMany(
                        place = stored.first(),
                        places = stored,
                        list = current.uri,
                        remove = true,
                    )
                if (!addTargets(listOf(WriteTarget(stored.first(), null) to op))) return@enqueue
                send()
            }
            val removedText =
                if (stored.size == 1) "Removed from “${current.name}”." else "Removed ${stored.size} places from “${current.name}”."
            tell(WriteMessage(removedText, "Undo") { addManyToList(targets, current) })
        }

    /** Creates a collection named [name] holding all [targets] (up to [OwnList.MAX_LIST_ITEMS]). */
    fun createListWithPlaces(
        targets: List<WriteTarget>,
        name: String,
        kept: Kept,
        description: String = "",
        onDone: (Boolean) -> Unit = {},
    ) = enqueue {
        val title = listName(name)
        if (title == null) {
            onDone(false)
            return@enqueue
        }
        val distinct = targets.distinctBy { normalize(it.uri) }
        if (distinct.size > OwnList.MAX_LIST_ITEMS) {
            tell("A collection can hold at most ${OwnList.MAX_LIST_ITEMS} places.")
            onDone(false)
            return@enqueue
        }
        val about = listDescription(description)
        if (kept == Kept.Phone) {
            distinct.forEach { keepPointPage(it) }
            val list =
                OwnList(
                    uri = nextPhoneListUri(),
                    kept = Kept.Phone,
                    name = title,
                    items = distinct.map { normalize(it.uri) },
                    names = distinct.mapNotNull { t -> t.name?.let { normalize(t.uri) to it } }.toMap(),
                    points = distinct.mapNotNull { t -> t.point?.let { normalize(t.uri) to it } }.toMap(),
                    description = about,
                )
            io { phone.putList(list) }
            phoneData = phoneData.copy(lists = phoneData.lists + list)
            publish()
            onDone(true)
            tell("Created “$title”.")
        } else {
            val private = kept == Kept.Private
            val places = distinct.map { it.uri }
            val built = build { core, author -> core.buildList(author, title, about, places, private) }
            if (built == null) {
                onDone(false)
                return@enqueue
            }
            val op =
                WriteOp.CreateList(
                    place = places.firstOrNull().orEmpty(),
                    name = title,
                    private = private,
                    path = built.path,
                    uri = built.uri,
                    json = built.json,
                    description = about,
                    places = places,
                )
            val opsWithTargets =
                if (distinct.isEmpty()) {
                    listOf(WriteTarget("", null) to op)
                } else {
                    listOf(distinct.first() to op)
                }
            if (!addTargets(opsWithTargets)) {
                onDone(false)
                return@enqueue
            }
            distinct.forEach { keepPointPage(it) }
            distinct.drop(1).forEach { keepTargetMetadata(it) }
            if (kept == Kept.Public) markPublicWritesExplainedNow()
            onDone(true)
            send()
            tell("Created “$title”.")
        }
    }

    /** Adds the place to [list]; a full list (100 items, places or another app's links) refuses it. */
    fun addToList(
        target: WriteTarget,
        list: OwnList,
    ): Unit =
        enqueue {
            // The list as it is now: after "Removed from" a full list has room again for its Undo.
            val current = own.value.lists.firstOrNull { it.uri == list.uri } ?: list
            if (current.full) {
                tell(fullListMessage(current))
                return@enqueue
            }
            if (!editList(target, list, remove = false)) return@enqueue
            val firstPublic = list.kept == Kept.Public && markPublicWritesExplainedNow()
            val text =
                if (firstPublic) {
                    "Added to “${list.name}”. Public: anyone can read it and see that it is yours."
                } else {
                    "Added to “${list.name}”."
                }
            tell(WriteMessage(text, "Undo") { removeFromList(target, setOf(normalize(target.uri)), list) })
        }

    /** Removes the place whose links are [links] from [list]. */
    fun removeFromList(
        target: WriteTarget,
        links: Set<String>,
        list: OwnList,
    ): Unit =
        enqueue {
            val stored = list.items.filter { normalize(it) in links }.ifEmpty { listOf(target.uri) }
            val changed = stored.map { editList(target.copy(uri = it), list, remove = true) }
            if (changed.none { it }) return@enqueue
            tell(WriteMessage("Removed from “${list.name}”.", "Undo") { addToList(target, list) })
        }

    /** False when the change could not be made (signed out, for a homeserver list). */
    private suspend fun editList(
        target: WriteTarget,
        list: OwnList,
        remove: Boolean,
    ): Boolean {
        if (!remove) keepPointPage(target)
        if (list.kept == Kept.Phone) {
            val place = normalize(target.uri)
            val current = phoneData.lists.firstOrNull { it.uri == list.uri } ?: list
            val items = if (remove) current.items.filterNot { normalize(it) == place } else (current.items + place).distinct()
            val names = if (remove) current.names - place else current.names + listOfNotNull(target.name?.let { place to it })
            val points = if (remove) current.points - place else current.points + listOfNotNull(target.point?.let { place to it })
            val notes = if (remove) current.notes - place else current.notes
            val updated = current.copy(items = items, names = names, points = points, notes = notes)
            io { phone.putList(updated) }
            phoneData = phoneData.copy(lists = phoneData.lists.replaceOrAppend(list.uri, updated))
            publish()
            return true
        }
        if (!add(target, WriteOp.EditList(target.uri, list.uri, remove))) return false
        send()
        return true
    }

    /**
     * Updates [list]'s title, description, cover photo, item order and/or per-place notes
     * ([revision], plus an optional newly picked [newCover] photo) on this phone or queued for
     * the homeserver.
     */
    fun updateList(
        list: OwnList,
        revision: CollectionRevision,
        newCover: PreparedPhoto? = null,
    ) = enqueue {
        val cleanName =
            if (revision.name != null) {
                listName(revision.name) ?: return@enqueue
            } else {
                null
            }
        val cleanDescription = if (revision.setDescription) listDescription(revision.description) else null
        val cleanOrder = revision.order?.map(::normalize)
        val cleanNotes =
            revision.notes.entries.associate { (place, note) ->
                normalize(place) to listItemNote(note)
            }
        var clean =
            CollectionRevision(
                name = cleanName,
                setDescription = revision.setDescription,
                description = cleanDescription,
                setCoverImage = revision.setCoverImage,
                coverImage = if (revision.setCoverImage) revision.coverImage?.trim()?.ifEmpty { null } else null,
                order = cleanOrder,
                notes = cleanNotes,
            )
        if (newCover == null && !clean.hasChanges) return@enqueue
        if (list.kept == Kept.Phone) {
            val current = phoneData.lists.firstOrNull { it.uri == list.uri } ?: list
            if (newCover != null) {
                val localUri = ioOrNull { covers.writePhoneCover(newCover.bytes) }
                if (localUri == null) {
                    tell("Couldn't keep the cover photo on this phone.")
                    return@enqueue
                }
                clean = clean.copy(setCoverImage = true, coverImage = localUri)
            }
            val updated = current.withRevision(clean, ::normalize)
            if (updated == current) return@enqueue
            io { phone.putList(updated) }
            phoneData = phoneData.copy(lists = phoneData.lists.replaceOrAppend(list.uri, updated))
            ioOrNull { covers.prunePhoneCovers(phoneData.lists.mapNotNull { it.coverImage }.toSet()) }
            publish()
            tell("Saved changes to “${updated.name}”.")
        } else {
            var upload: WriteOp.PhotoUpload? = null
            if (newCover != null) {
                val built =
                    build { core, author ->
                        core.buildCoverFile(author, newCover.bytes, newCover.mimeType, private = list.kept == Kept.Private)
                    } ?: return@enqueue
                val outboxPath = ioOrNull { files.write(newCover.bytes) }
                if (outboxPath == null) {
                    tell("Couldn't keep the cover photo on this phone.")
                    return@enqueue
                }
                clean = clean.copy(setCoverImage = true, coverImage = built.uri)
                upload = WriteOp.PhotoUpload(outboxPath, built.path)
            }
            val added =
                add(
                    WriteTarget("", null),
                    WriteOp.ReviseList(list = list.uri, revision = clean, coverUpload = upload),
                )
            if (!added) {
                if (upload != null) {
                    withContext(NonCancellable + io) { runCatching { files.delete(upload.file) } }
                }
                return@enqueue
            }
            if (newCover != null && clean.coverImage != null) {
                clearPendingCoverDeletesForUris(listOf(clean.coverImage))
                ioOrNull { covers.writeAccountCover(clean.coverImage, newCover.bytes) }?.let { localUri ->
                    coverFiles = coverFiles + (clean.coverImage to localUri)
                    publish()
                }
            }
            tell("Saved changes to “${clean.name ?: list.name}”.")
            send()
        }
    }

    /**
     * Creates a list named [name] holding [target] when given (or empty when [target] is null), kept
     * where [kept] says (the user's Lists choice unless they picked another for this list), with
     * [description] unless it is blank. Both are trimmed with the spec's whitespace; a blank name,
     * which the form does not let through, creates nothing.
     */
    fun createList(
        target: WriteTarget?,
        name: String,
        kept: Kept,
        description: String = "",
    ) = enqueue {
        val title = listName(name) ?: return@enqueue
        if (target != null) keepPointPage(target)
        val about = listDescription(description)
        if (kept == Kept.Phone) {
            val place = target?.let { normalize(it.uri) }
            val list =
                OwnList(
                    uri = nextPhoneListUri(),
                    kept = Kept.Phone,
                    name = title,
                    items = listOfNotNull(place),
                    names = if (place != null && target.name != null) mapOf(place to target.name) else emptyMap(),
                    points = if (place != null && target.point != null) mapOf(place to target.point) else emptyMap(),
                    description = about,
                )
            io { phone.putList(list) }
            phoneData = phoneData.copy(lists = phoneData.lists + list)
            publish()
        } else {
            val private = kept == Kept.Private
            val places = if (target != null) listOf(target.uri) else emptyList()
            val built = build { core, author -> core.buildList(author, title, about, places, private) } ?: return@enqueue
            val writeTarget = target ?: WriteTarget("", null)
            val added =
                add(writeTarget, WriteOp.CreateList(target?.uri.orEmpty(), title, private, built.path, built.uri, built.json, about))
            if (added && kept == Kept.Public) markPublicWritesExplainedNow()
            send()
        }
    }

    /** Deletes [list] from this phone or queues deleting it from the user's homeserver. */
    fun deleteList(list: OwnList) =
        enqueue {
            if (list.kept == Kept.Phone) {
                io { phone.deleteList(list.uri) }
                phoneData = phoneData.copy(lists = phoneData.lists.filterNot { it.uri == list.uri })
                ioOrNull { covers.prunePhoneCovers(phoneData.lists.mapNotNull { it.coverImage }.toSet()) }
                publish()
                tell("Deleted “${list.name}”.")
            } else {
                if (!add(WriteTarget("", null), WriteOp.DeleteList(list = list.uri, name = list.name))) return@enqueue
                tell("Deleted “${list.name}”.")
                send()
            }
        }

    /**
     * Keeps on the phone whether the place [target] is saved or listed from is a point of its own
     * ([OwnData.pointPlaces]): the page it is saved from says what it is when reopened, so a `geo:`
     * place saved from its Pinakes page later reads as its link again. Kept before the write, so the
     * write publishes it; a homeserver write refused for want of a sign-in leaves the mark, which only
     * keeps a point the user had as its own page from servers.
     */
    private fun nextPhoneListUri(): String {
        val at = now()
        // A deleted collection frees its number, so the count alone could name one that is still there.
        val id =
            generateSequence(phoneData.lists.size) { it + 1 }
                .map { "$at-$it" }
                .first { candidate -> phoneData.lists.none { it.uri == OwnList.PHONE_PREFIX + candidate } }
        return OwnList.PHONE_PREFIX + id
    }

    private fun fullListMessage(list: OwnList): String {
        val holds =
            if (list.otherItems == 0) {
                "${OwnList.MAX_LIST_ITEMS} places"
            } else {
                "${list.placesText} and ${list.otherItemsText}"
            }
        return "“${list.name}” already holds $holds, the most a collection can hold."
    }

    private suspend fun keepPointPage(target: WriteTarget) {
        val place = normalize(target.uri)
        val kept = place in phoneData.pointPlaces
        if (target.pointPage == kept || !place.startsWith("geo:", ignoreCase = true)) return
        if (target.pointPage) {
            io { phone.putPointPlace(place) }
            phoneData = phoneData.copy(pointPlaces = phoneData.pointPlaces + place)
        } else {
            io { phone.deletePointPlace(place) }
            phoneData = phoneData.copy(pointPlaces = phoneData.pointPlaces - place)
        }
    }

    /** Marks an Overture place ([ovId]) as "Not here?" on this phone so offline search hides it. */
    fun hideOverture(ovId: String) =
        enqueue {
            if (ovId in phoneData.hiddenOverture) return@enqueue
            io { phone.putHiddenOverture(ovId) }
            phoneData = phoneData.copy(hiddenOverture = phoneData.hiddenOverture + ovId)
            mutableHiddenOverture.value = phoneData.hiddenOverture
        }

    /** Restores an Overture place ([ovId]) hidden by [hideOverture]. */
    fun unhideOverture(ovId: String) =
        enqueue {
            if (ovId !in phoneData.hiddenOverture) return@enqueue
            io { phone.deleteHiddenOverture(ovId) }
            phoneData = phoneData.copy(hiddenOverture = phoneData.hiddenOverture - ovId)
            mutableHiddenOverture.value = phoneData.hiddenOverture
        }

    /** Reads the user's lists from the homeserver again (the "Add to collection" page asks when it opens). */
    fun refreshLists() = enqueue { loadLists() }

    /** Tries to send what waits now (the phone came online, the app came to the front). */
    fun flush() =
        enqueue {
            retries = 0
            retryJob?.cancel()
            retryJob = null
            coverDeletesTriedThisPass = emptySet()
            // The app came to the front: an account whose data could not be read is read again now.
            val user = unreadAccountToRead()
            if (user != null) {
                retryAccountReadNow(user)?.let { finishAccountRead(it) }
                return@enqueue
            }
            send()
            if (privateRoutesEnabled() && privateRoutesRetryOnOnline && canSend()) loadPrivateRoutes()
            if (!privateRoutesEnabled() && privateRoutesFlagNeedsReconcile && !privateRoutesReconcileRefused && canSend()) {
                reconcilePrivateRoutesFlag()
            }
        }

    /**
     * The core's writes, built on first use on [io]: loading the native library must never run on the
     * main thread (the controller's scope is the main thread on Android). On Android they build the
     * core at their first call to the homeserver, off the main thread too (`PubkyMapsCore.create`
     * builds it on the core's own threads).
     */
    private suspend fun coreWrites(): PubkyWrites = core ?: withContext(io) { writes() }.also { core = it }

    /**
     * Builds an object with the core's spec builders for the signed-in user, or says why it cannot be
     * (signed out, or the builder refused it: too long, not a place) and returns null.
     */
    private suspend fun <T> build(block: (PubkyWrites, String) -> T): T? {
        val author = signedIn?.user?.publicKey
        if (author == null) {
            tell("Sign in to change this.")
            return null
        }
        val result =
            attempt {
                val core = coreWrites()
                block(core, author)
            }
        result.exceptionOrNull()?.let { failure ->
            tell("Couldn't make that: ${(failure as? CoreFailure)?.reason ?: failure.message}")
        }
        return result.getOrNull()
    }

    /** Puts [op] in the outbox (and on screen); false (with a line saying so) when nobody is signed in. */
    private suspend fun add(
        target: WriteTarget,
        op: WriteOp,
    ): Boolean = addAll(target, listOf(op))

    /**
     * Puts every op in [ops] into the outbox together (and on screen); false (with a line saying so)
     * when nobody is signed in.
     */
    private suspend fun addAll(
        target: WriteTarget,
        ops: List<WriteOp>,
    ): Boolean = addTargets(ops.map { target to it })

    /**
     * Enqueues all [opsWithTargets] in one outbox batch and keeps metadata for each non-empty target.
     */
    private suspend fun addTargets(
        opsWithTargets: List<Pair<WriteTarget, WriteOp>>,
        publish: Boolean = true,
    ): Boolean = addTargetsWithQueued(opsWithTargets, publish) != null

    /**
     * Enqueues all [opsWithTargets] in one outbox batch and keeps metadata for each non-empty target,
     * returning the queued operations or null when nobody is signed in.
     */
    private suspend fun addTargetsWithQueued(
        opsWithTargets: List<Pair<WriteTarget, WriteOp>>,
        publish: Boolean = true,
    ): List<QueuedOp>? {
        if (opsWithTargets.isEmpty()) return emptyList()
        if (signedIn == null) {
            tell("Sign in to change this.")
            return null
        }
        val ops = opsWithTargets.map { it.second }
        val queuedOps =
            io {
                if (ops.size == 1) listOf(store.enqueue(ops.single())) else store.enqueueAll(ops)
            }
        queue = queue + queuedOps
        opsWithTargets.map { it.first }.distinctBy { it.uri }.forEach { keepTargetMetadata(it) }
        if (publish) publish()
        return queuedOps
    }

    private suspend fun keepTargetMetadata(target: WriteTarget) {
        if (target.uri.isEmpty()) return
        // By the core's spelling: the homeserver's copy comes back spelled so, not as the link was opened.
        val place = normalize(target.uri)
        val name = target.name
        if (name != null && labels[place] != name) {
            io { store.putLabel(place, name) }
            labels = labels + (place to name)
        }
        val point = target.point
        if (point != null && points[place] != point) {
            io { store.putPoint(place, point) }
            points = points + (place to point)
        }
        // As in [remember]: a full summary kept stays, so a page with less to say (offline, no card) does not
        // replace it; a partial one is replaced by a full one.
        val summary = target.summary
        if (summary != null && summaries[place].replacedBy(summary, target.summaryPartial)) {
            val kept = KeptSummary(summary, target.summaryPartial)
            io { store.putSummary(place, kept) }
            summaries = summaries + (place to kept)
        }
    }

    // --- The account ------------------------------------------------------------------------

    private suspend fun accountChanged(state: AccountState) {
        val live = (state as? AccountState.SignedIn)?.takeUnless { it.signingOut }
        val user = live?.user?.publicKey
        val noAccount =
            state is AccountState.SignedOut ||
                state is AccountState.SigningIn ||
                state is AccountState.Unavailable
        val online = live?.connection == Connection.Online
        val cameOnline = online && !accountOnline
        accountOnline = online
        var cancelled = false
        try {
            loadAccount(user, noAccount, cameOnline)
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            if (!cancelled) {
                // Published even when the disk failed above: the routes and Keep taps follow the account
                // the writes now go to, never the one before it (nor wait for one that never comes).
                mutablePrivateRoutesAccount.value = viewer
                mutableAccountSignedOut.value = noAccount
                accountKnown = state != AccountState.Loading
            }
        }
        accountLoaded(cameOnline)
    }

    /** Once the account's data is read and it is online: what waits goes out and its data is fetched. */
    private suspend fun accountLoaded(cameOnline: Boolean = false) {
        publish()
        if (canSend()) {
            send()
            if (!listsTried) loadLists()
            if (privateRoutesEnabled() && (!privateRoutesTried || (cameOnline && privateRoutesRetryOnOnline))) {
                loadPrivateRoutes()
            }
            if (
                !privateRoutesEnabled() &&
                privateRoutesFlagNeedsReconcile &&
                (!privateRoutesReconcileTried || (cameOnline && !privateRoutesReconcileRefused))
            ) {
                reconcilePrivateRoutesFlag()
            }
            nameMissing()
            syncAccountCovers(prune = false)
        } else {
            coverDeletesTriedThisPass = emptySet()
        }
    }

    /** Switches the controller to [user]'s data on the phone; a disk failure leaves none of the earlier account's. */
    private suspend fun loadAccount(
        user: String?,
        noAccount: Boolean,
        cameOnline: Boolean,
    ) {
        val previousViewer = viewer
        if (user != null && user == previousViewer && cameOnline && unreadAccountToRead() == user) {
            // The homeserver is reached again while the account's data on the phone is still unread
            // (the disk failed): read it now, as the app coming to the front does, not at the next retry.
            retryAccountReadNow(user)
        }
        if (user != previousViewer) {
            generation++
            sendJob?.cancel()
            sendJob = null
            retryJob?.cancel()
            retryJob = null
            listsJob?.cancel()
            listsJob = null
            clearPrivateRoutesState(clearReconcilePending = true)
            hasStoredPrivateRoutes = false
            coverFetchJob?.cancel()
            coverFetchJob = null
            coverFiles = emptyMap()
            coversFailed = emptySet()
            coverDeleteInFlight = null
            coverDeletesTriedThisPass = emptySet()
            pendingCoverDeletes = emptySet()
            pagesJob?.cancel()
            pagesJob = null
            pagesChecks++
            namesJob?.cancel()
            namesJob = null
            namesRound++
            namesReading = false
            cardsAsked = emptySet()
            cardsFailed = emptySet()
            notPlacePages = emptySet()
            editedLists = emptySet()
            confirmed = emptyList()
            inFlight = null
            unsaveBatches.clear()
            listsLoaded = false
            listsTried = false
            listsSinceScan = emptyMap()
            postsLoaded = false
            postsTried = false
            postsScannedAt = 0L
            postsSinceScan = emptyMap()
            ratingsSinceScan = emptyMap()
            listsLoading = false
            offline = false
            toldOffline = false
            viewer = user
            outboxRead = false
            accountRead = false
            accountReadJob?.cancel()
            accountReadJob = null
            accountReadRetries = 0
            accountReadAttempt++
            accountReadFailedAt = null
            // The earlier account's data goes before the disk is read, so a read that fails sends,
            // shows and edits nothing of it under the new account.
            queue = emptyList()
            lists = emptyList()
            cachedPosts = emptyList()
            ratings = emptyList()
            labels = emptyMap()
            points = emptyMap()
            summaries = emptyMap()
            if (user != null) {
                if (previousViewer != null) {
                    ioOrNull { privateRouteCache?.clear() }
                    ioOrNull { store.setHasPrivateRoutes(false) }
                    ioOrNull { store.setPrivateRoutesCheckDue(false) }
                }
                readAccount(user)
            } else {
                extraTypedPlaces = emptyList()
            }
        }
        // Signed out (even if conflated straight into SigningIn or Unavailable), the account's cache
        // and the outbox in it are gone; the outbox's photos, covers and cached private routes go too.
        // Each step on its own: one that fails leaves the others done, and is tried again at the next start.
        if (noAccount) {
            ioOrNull { files.deleteAllBut(emptySet()) }
            ioOrNull { covers.clearAccountCovers() }
            ioOrNull { privateRouteCache?.clear() }
            cachedPrivateRoutes = emptyList()
            hasStoredPrivateRoutes = false
            setPrivateRoutesCheckDue(false)
        }
    }

    /**
     * Reads [user]'s data on the phone: their outbox, lists, posts and names. True when all of it was read;
     * when the disk fails, false, told once, and read again later ([readAccountLater]), the writes waiting
     * on disk until then.
     */
    private suspend fun readAccount(user: String): Boolean {
        try {
            val loaded = io { store.queue() }
            val retired = loaded.filter { it.op is WriteOp.RetiredTypedPost }
            // Each told as it leaves the outbox, so a read that fails halfway and is tried again tells each once.
            retired.forEach { item ->
                io { store.remove(item.seq) }
                tell((item.op as WriteOp.RetiredTypedPost).reason)
            }
            queue = loaded.filterNot { it.op is WriteOp.RetiredTypedPost }
            outboxRead = true
            lists = io { store.lists() }
            cachedPosts = io { store.posts() }
            ratings = io { store.ratings() }
            hasStoredPrivateRoutes = ioOrNull { store.hasPrivateRoutes() } == true
            // A check a delete left due before the app stopped still runs (accountLoaded), so its note can go.
            val checkDue = ioOrNull { store.privateRoutesCheckDue() } == true
            privateRoutesFlagNeedsReconcile = hasStoredPrivateRoutes && checkDue
            privateRoutesReconcileTried = false
            privateRoutesReconcileRefused = false
            // Due with no routes stored (a write between the two flags failed): nothing to check, and a
            // route saved later must not find it still due.
            if (checkDue && !hasStoredPrivateRoutes) ioOrNull { store.setPrivateRoutesCheckDue(false) }
            if (privateRoutesEnabled()) loadCachedPrivateRoutes(user) else cachedPrivateRoutes = emptyList()
            labels = io { store.labels() }
            points = io { store.points() }
            summaries = io { store.summaries() }
            val time = now()
            cardsAsked =
                ioOrNull { store.namelessPlaces(since = time - NAMELESS_KEPT_FOR.inWholeMilliseconds, until = time) }.orEmpty()
            // The answers Pinakes gave in this process apply at once; the next scan asks about the rest.
            checkListPages(ask = false)
            // Photos of writes that are no longer queued (sent, or dropped by a sign-out) are not needed.
            // A cleanup that fails loses no change and is tried again at the next sign-in or start.
            val keepFiles = queuedPhotoFiles(queue)
            ioOrNull { files.deleteAllBut(keepFiles) }
            val persistedDeletes = ioOrNull { store.pendingCoverDeletes() }.orEmpty()
            val validDeletes = persistedDeletes.filter { isOwnCoverFileUri(it, user) }.toSet()
            (persistedDeletes - validDeletes).forEach { uri -> ioOrNull { store.deletePendingCoverDelete(uri) } }
            pendingCoverDeletes = validDeletes
            syncAccountCovers(prune = false)
            accountRead = true
            accountReadRetries = 0
            accountReadFailedAt = null
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (
            // Any disk failure (SQLiteException, IOException...): nothing of the account was lost, only not read yet.
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            if (accountReadRetries == 0) {
                tell(
                    "Pubky Maps could not read your changes on this phone (${e::class.simpleName}). " +
                        "It tries again soon; until then nothing is sent.",
                )
            }
            accountReadFailedAt = now()
            readAccountLater(user)
            return false
        }
    }

    /**
     * Returns the current [viewer] when its phone data is still unread and the live account still
     * matches it (not signing out or already switching away); null otherwise.
     */
    private fun unreadAccountToRead(): String? {
        val user = viewer ?: return null
        if (accountRead || signedIn?.user?.publicKey != user) return null
        return user
    }

    /**
     * Reads [user]'s data at once, in place of the retry that is due; null, reading nothing, when a read
     * failed less than [ACCOUNT_RETRY_GAP_MS] ago and its retry is still due (it then stays as it is).
     */
    private suspend fun retryAccountReadNow(user: String): Boolean? {
        val failedAt = accountReadFailedAt
        // A clock set back counts as a new moment, so a skipped read never waits for the clock to catch up.
        if (failedAt != null && now() - failedAt in 0 until ACCOUNT_RETRY_GAP_MS && accountReadJob?.isActive == true) {
            return null
        }
        accountReadJob?.cancel()
        accountReadJob = null
        accountReadAttempt++
        return readAccount(user)
    }

    private suspend fun finishAccountRead(read: Boolean) {
        if (read) accountLoaded() else publish()
    }

    /** Reads [user]'s data again after a wait that grows with each failure, while they stay the account. */
    private fun readAccountLater(user: String) {
        val wait = retryDelays[minOf(accountReadRetries, retryDelays.lastIndex)]
        accountReadRetries++
        val made = generation
        val attempt = ++accountReadAttempt
        accountReadJob =
            scope.launch {
                delay(wait)
                enqueue {
                    if (made != generation || attempt != accountReadAttempt) return@enqueue
                    accountReadJob = null
                    if (unreadAccountToRead() != user) return@enqueue
                    finishAccountRead(readAccount(user))
                }
            }
    }

    private fun canSend(): Boolean {
        val live = signedIn ?: return false
        return live.connection == Connection.Online && viewer != null && accountRead && live.user.publicKey == viewer
    }

    // --- Sending ----------------------------------------------------------------------------

    /** Sends the first write of the outbox (or one unused cover delete when idle), one at a time. */
    private suspend fun send() {
        // A finished send hands its result to the queue, which may run other actions first: until
        // that result is applied the write is still in flight and must not be sent again.
        if (inFlight != null || coverDeleteInFlight != null || !canSend()) return
        val head = queue.firstOrNull()
        if (head != null && head.op.isExpiredHazard(now())) {
            // Sent now, it would publish where the driver was, and nobody would see it as a hazard.
            drop(head)
            tell(EXPIRED_HAZARD_MESSAGE)
            send()
            return
        }
        if (head != null) {
            val made = generation
            inFlight = head.seq
            sendJob =
                scope.launch {
                    val result = attempt { execute(head.op) }
                    enqueue { sent(head, result, made) }
                }
            return
        }
        pruneUnusedRemoteCoverStep()
    }

    private suspend fun execute(op: WriteOp): Any? {
        val core = coreWrites()
        return when (op) {
            is WriteOp.Tag -> {
                core.tag(op.place, op.label)
            }

            is WriteOp.Untag -> {
                core.untag(op.place, op.label)
            }

            is WriteOp.PostTag -> {
                if (op.remove) core.untag(op.postUri, op.label) else core.tag(op.postUri, op.label)
            }

            is WriteOp.Post -> {
                core.put(op.path, op.json)
                op.uri
            }

            is WriteOp.TypedPost -> {
                core.putTypedPost(op.path, op.json)
                op.uri
            }

            is WriteOp.RetiredTypedPost -> {
                throw CoreFailure.Other(op.reason)
            }

            is WriteOp.DeleteTypedPost -> {
                core.deleteTypedPost(op.uri)
            }

            is WriteOp.SavePrivateRoute -> {
                core.putPrivateRoute(op.path, op.json)
                PrivateRouteRecord(
                    uri = op.uri,
                    path = op.path,
                    id = privateRouteIdFromPath(op.path),
                    editId = privateRouteEditIdFromPath(op.path),
                    createdAtMs = op.at,
                    draft = op.draft,
                    routeSignature = op.routeSignature,
                    gpxHash = op.gpxHash,
                )
            }

            is WriteOp.RenamePrivateRoute -> {
                val existing = cachedPrivateRoutes.firstOrNull { it.uri == op.uri }
                core.renamePrivateRoute(op.uri, op.name).copy(
                    routeSignature = existing?.routeSignature,
                    gpxHash = existing?.gpxHash,
                )
            }

            is WriteOp.DeletePrivateRoute -> {
                try {
                    core.deletePrivateRoute(op.uri)
                } catch (_: CoreFailure.NotFound) {
                    // Already gone on the homeserver counts as confirmed.
                }
            }

            is WriteOp.EditPost -> {
                val addPhotos =
                    op.addUploads.mapIndexed { index, upload ->
                        val bytes = io { files.read(upload.file) } ?: throw CoreFailure.Other("the photo is no longer on this phone")
                        PhotoAttachmentInput(
                            image = bytes,
                            mimeType = photoMimeTypeOf(upload.filePath),
                            alt = op.addAttachmentAlts.getOrNull(index),
                        )
                    }
                val keep =
                    op.keepAttachments?.mapIndexed { index, uri ->
                        EditPostAttachment(fileUri = uri, alt = op.keepAttachmentAlts.getOrNull(index))
                    }
                core.editPost(op.postUri, op.text, keep, addPhotos, op.baseAttachments)
            }

            is WriteOp.DeletePost -> {
                core.deletePost(op.uri)
            }

            // Every file first, then the single post that attaches them.
            is WriteOp.Photo -> {
                val uploads = op.uploads
                if (uploads.isEmpty()) throw CoreFailure.Other("the photo post has no photo")
                val bytesList =
                    uploads.map { upload ->
                        val bytes = io { files.read(upload.file) } ?: throw CoreFailure.Other("the photo is no longer on this phone")
                        upload.filePath to bytes
                    }
                bytesList.forEach { (remotePath, bytes) -> core.putFile(remotePath, bytes) }
                core.put(op.path, op.json)
                op.uri
            }

            is WriteOp.Save -> {
                core.save(op.place)
            }

            is WriteOp.Unsave -> {
                core.unsave(op.place)
            }

            is WriteOp.CreateList -> {
                core.put(op.path, op.json)
                OwnList(
                    op.uri,
                    if (op.private) Kept.Private else Kept.Public,
                    op.name,
                    op.items.map(::normalize),
                    description = op.description,
                )
            }

            is WriteOp.EditList -> {
                core.editList(op.list, op.place, op.remove)
            }

            is WriteOp.EditListMany -> {
                core.editListMany(op.list, op.places, op.remove)
            }

            is WriteOp.ReviseList -> {
                op.coverUpload?.let { upload ->
                    val bytes = io { files.read(upload.file) } ?: throw CoreFailure.Other("the cover photo is no longer on this phone")
                    core.putFile(upload.filePath, bytes)
                }
                core.reviseList(op.list, op.revision)
            }

            is WriteOp.DeleteList -> {
                core.deleteList(op.list)
            }
        }
    }

    private suspend fun sent(
        head: QueuedOp,
        result: Result<Any?>,
        made: Int,
    ) {
        // Signed out or another account since: the outbox it belonged to is gone (and a new send of
        // that account may be in flight).
        if (made != generation) return
        sendJob = null
        inFlight = null
        if (queue.firstOrNull()?.seq != head.seq) return
        val failure = result.exceptionOrNull()
        when {
            failure == null -> {
                io { store.remove(head.seq) }
                queue = queue.drop(1)
                unsaveBatches.remove(head.seq)?.let { batch ->
                    batch.pendingBySeq.remove(head.seq)?.let { item ->
                        if (!batch.undone) batch.removed.add(item)
                    }
                }
                confirm(head.op, result.getOrNull())
                offline = false
                toldOffline = false
                retries = 0
                publish()
                send()
            }

            failure is CoreFailure.Network -> {
                offline = true
                busy = failure.busy
                // Said once per wait, with a way to try again now; a busy homeserver is not "offline".
                if (!toldOffline) tell(WriteMessage(if (failure.busy) BUSY_MESSAGE else OFFLINE_MESSAGE, "Try now") { flush() })
                toldOffline = true
                publish()
                retryLater()
            }

            failure is CoreFailure.Auth -> {
                val batch = unsaveBatches.remove(head.seq)
                batch?.pendingBySeq?.remove(head.seq)
                drop(head)
                if (batch != null && !batch.undone && batch.removed.any { it.kept == Kept.Phone }) {
                    tell(WriteMessage(SESSION_ENDED_MESSAGE, "Undo") { restoreUnsaveBatch(batch, phoneOnly = true) })
                } else {
                    tell(SESSION_ENDED_MESSAGE)
                }
                refreshAccount(true)
            }

            else -> {
                val batch = unsaveBatches.remove(head.seq)
                batch?.pendingBySeq?.remove(head.seq)
                drop(head)
                val message = failedText(head.op, (failure as? CoreFailure)?.reason ?: failure.message)
                if (batch != null && !batch.undone && (batch.removed.isNotEmpty() || batch.pendingBySeq.isNotEmpty())) {
                    tell(WriteMessage(message, "Undo") { restoreUnsaveBatch(batch) })
                } else {
                    tell(message)
                }
                send()
            }
        }
    }

    /** Takes a write the homeserver refused out of the outbox, and so off the screen. */
    private suspend fun drop(head: QueuedOp) {
        io { store.remove(head.seq) }
        queue = queue.drop(1)
        deleteUnusedOutboxFiles(head.op)
        if (head.op is WriteOp.ReviseList) syncAccountCovers(prune = false)
        publish()
    }

    private suspend fun deleteUnusedOutboxFiles(op: WriteOp) {
        val candidates =
            when (op) {
                is WriteOp.Photo -> op.uploads.map { it.file }
                is WriteOp.EditPost -> op.addUploads.map { it.file }
                is WriteOp.ReviseList -> listOfNotNull(op.coverUpload?.file)
                else -> emptyList()
            }
        if (candidates.isEmpty()) return
        val remaining = queuedPhotoFiles(queue)
        candidates.forEach { file ->
            if (file !in remaining) io { files.delete(file) }
        }
    }

    private fun queuedPhotoFiles(ops: List<QueuedOp>): Set<String> =
        ops
            .flatMap { (_, op) ->
                when (op) {
                    is WriteOp.Photo -> op.uploads.map { it.file }
                    is WriteOp.EditPost -> op.addUploads.map { it.file }
                    is WriteOp.ReviseList -> listOfNotNull(op.coverUpload?.file)
                    else -> emptyList()
                }
            }.toSet()

    private suspend fun confirm(
        op: WriteOp,
        result: Any?,
    ) {
        val at = now()
        when (op) {
            is WriteOp.Tag -> {
                val tag = result as? CachedTag
                if (tag != null) updateAccount { cached -> cached.copy(tags = listOf(tag) + cached.tags.filterNot { it.path == tag.path }) }
            }

            is WriteOp.Untag -> {
                val place = normalize(op.place)
                updateAccount { cached ->
                    cached.copy(tags = cached.tags.filterNot { normalize(it.place) == place && it.label == op.label })
                }
            }

            is WriteOp.PostTag -> {
                val canonical = canonicalConfirmPostUri(op.postUri)
                if (op.remove) {
                    updateAccount { cached ->
                        cached.copy(
                            postTags = cached.postTags.filterNot { canonicalConfirmPostUri(it.place) == canonical && it.label == op.label },
                        )
                    }
                } else {
                    val tag = result as? CachedTag
                    if (tag != null) {
                        val normalizedTag = tag.copy(place = canonicalConfirmPostUri(tag.place))
                        updateAccount { cached ->
                            cached.copy(postTags = listOf(normalizedTag) + cached.postTags.filterNot { it.path == normalizedTag.path })
                        }
                    }
                }
            }

            is WriteOp.Save -> {
                val bookmark = result as? CachedBookmark
                if (bookmark != null) {
                    val timed = if (op.savedAt > 0L) bookmark.copy(savedAt = op.savedAt) else bookmark
                    updateAccount { cached -> cached.copy(bookmarks = cached.bookmarks.filterNot { it.path == timed.path } + timed) }
                }
            }

            is WriteOp.Unsave -> {
                val place = normalize(op.place)
                updateAccount { cached -> cached.copy(bookmarks = cached.bookmarks.filterNot { normalize(it.place) == place }) }
            }

            is WriteOp.CreateList, is WriteOp.EditList, is WriteOp.EditListMany, is WriteOp.ReviseList -> {
                val previousCover = if (op is WriteOp.ReviseList) lists.firstOrNull { it.uri == op.list }?.coverImage else null
                val list = result as? OwnList
                if (list != null) {
                    io { store.putList(list) }
                    lists = lists.replaceOrAppend(list.uri, list)
                    editedLists = editedLists + list.uri
                    if (listsLoading) listsSinceScan = listsSinceScan + (list.uri to list)
                }
                if (op is WriteOp.ReviseList) {
                    deleteUnusedOutboxFiles(op)
                    if (op.revision.setCoverImage && previousCover != null && previousCover != list?.coverImage) {
                        scheduleCoverDeleteIfUnused(previousCover)
                    }
                    syncAccountCovers(prune = false)
                }
            }

            is WriteOp.DeleteList -> {
                val previousCover = lists.firstOrNull { it.uri == op.list }?.coverImage
                io { store.deleteList(op.list) }
                lists = lists.filterNot { it.uri == op.list }
                editedLists = editedLists - op.list
                if (listsLoading) listsSinceScan = listsSinceScan - op.list
                if (previousCover != null) scheduleCoverDeleteIfUnused(previousCover)
                syncAccountCovers(prune = true)
            }

            is WriteOp.Post -> {
                val uri = (result as? String) ?: op.uri
                val saved = CachedOwnPost(uri, normalize(op.place), "note", op.text, op.at)
                io { store.putPost(saved) }
                cachedPosts = listOf(saved) + cachedPosts.filterNot { it.uri == uri }
                if (listsLoading) postsSinceScan = postsSinceScan + (uri to saved)
            }

            is WriteOp.Photo -> {
                val uri = (result as? String) ?: op.uri
                val author = signedIn?.user?.publicKey
                val attachments =
                    if (author != null) {
                        op.uploads.map { "pubky://$author${it.filePath}" }
                    } else {
                        emptyList()
                    }
                val saved = CachedOwnPost(uri, normalize(op.place), "image", op.caption.orEmpty(), op.at, attachments, op.attachmentAlts)
                io { store.putPost(saved) }
                cachedPosts = listOf(saved) + cachedPosts.filterNot { it.uri == uri }
                if (listsLoading) postsSinceScan = postsSinceScan + (uri to saved)
            }

            is WriteOp.EditPost -> {
                val existing = cachedPosts.firstOrNull { it.uri == op.postUri }
                val author = signedIn?.user?.publicKey
                val addedUris =
                    if (author != null) op.addUploads.map { "pubky://$author${it.filePath}" } else emptyList()
                val concurrentExtras =
                    if (op.keepAttachments != null && op.baseAttachments != null && existing != null) {
                        val baseSet = op.baseAttachments.toSet()
                        val keepSet = op.keepAttachments.toSet()
                        val addedSet = addedUris.toSet()
                        existing.attachments.mapIndexedNotNull { index, uri ->
                            if (uri !in baseSet && uri !in keepSet && uri !in addedSet) {
                                uri to existing.attachmentAlts.getOrNull(index)
                            } else {
                                null
                            }
                        }
                    } else {
                        emptyList()
                    }
                val fallbackAttachments =
                    when {
                        op.keepAttachments != null -> op.keepAttachments + concurrentExtras.map { it.first } + addedUris
                        else -> existing?.attachments.orEmpty()
                    }
                val fallbackAlts =
                    if (op.keepAttachments != null) {
                        op.keepAttachmentAlts + concurrentExtras.map { it.second } + op.addAttachmentAlts
                    } else {
                        existing?.attachmentAlts.orEmpty()
                    }
                val saved =
                    (result as? CachedOwnPost)?.copy(place = normalize((result).place))
                        ?: CachedOwnPost(
                            uri = op.postUri,
                            place = existing?.place ?: normalize(op.place),
                            kind = existing?.kind ?: if (fallbackAttachments.isNotEmpty()) "image" else "note",
                            text = op.text,
                            at = existing?.at ?: op.at,
                            attachments = fallbackAttachments,
                            attachmentAlts = fallbackAlts,
                        )
                io { store.putPost(saved) }
                cachedPosts = listOf(saved) + cachedPosts.filterNot { it.uri == saved.uri }
                if (listsLoading) postsSinceScan = postsSinceScan + (saved.uri to saved)
                deleteUnusedOutboxFiles(op)
            }

            is WriteOp.DeletePost -> {
                io { store.deletePost(op.uri) }
                cachedPosts = cachedPosts.filterNot { it.uri == op.uri }
                if (listsLoading) postsSinceScan = postsSinceScan - op.uri
            }

            is WriteOp.TypedPost -> {
                val uri = result as? String
                if (op.draft is TypedDraft.Rating && uri != null) {
                    val rating = OwnTypedPost(normalize(op.place), op.draft, op.at, uri)
                    io { store.putRating(rating) }
                    ratings = (ratings.filterNot { it.uri == uri } + rating).sortedByDescending { it.at }
                    if (listsLoading) ratingsSinceScan = ratingsSinceScan + (uri to rating)
                }
            }

            is WriteOp.DeleteTypedPost -> {
                io { store.deleteRating(op.uri) }
                ratings = ratings.filterNot { it.uri == op.uri }
                if (listsLoading) ratingsSinceScan = ratingsSinceScan - op.uri
            }

            is WriteOp.SavePrivateRoute -> {
                val record = result as? PrivateRouteRecord
                if (record != null) {
                    cancelPrivateRoutesReconcile(clearPending = true)
                    if (!hasStoredPrivateRoutes) {
                        hasStoredPrivateRoutes = true
                        ioOrNull { store.setHasPrivateRoutes(true) }
                    }
                    if (privateRoutesEnabled()) {
                        ioOrNull { privateRouteCache?.put(record) }
                        cachedPrivateRoutes =
                            (listOf(record) + cachedPrivateRoutes.filterNot { it.uri == record.uri })
                                .sortedByDescending { it.createdAtMs }
                        if (privateRoutesLoading) privateRoutesSinceScan = privateRoutesSinceScan + (record.uri to record)
                    }
                }
            }

            is WriteOp.RenamePrivateRoute -> {
                val record = result as? PrivateRouteRecord
                if (record != null && privateRoutesEnabled()) {
                    ioOrNull { privateRouteCache?.put(record) }
                    cachedPrivateRoutes =
                        (listOf(record) + cachedPrivateRoutes.filterNot { it.uri == record.uri })
                            .sortedByDescending { it.createdAtMs }
                    if (privateRoutesLoading) privateRoutesSinceScan = privateRoutesSinceScan + (record.uri to record)
                }
            }

            is WriteOp.DeletePrivateRoute -> {
                ioOrNull { privateRouteCache?.delete(op.uri) }
                cachedPrivateRoutes = cachedPrivateRoutes.filterNot { it.uri == op.uri }
                if (privateRoutesLoading) {
                    privateRoutesSinceScan = privateRoutesSinceScan - op.uri
                    privateRouteDeletesSinceScan = privateRouteDeletesSinceScan + op.uri
                }
                if (privateRoutesEnabled()) {
                    if (
                        cachedPrivateRoutes.isEmpty() &&
                        queue.none { it.seq != inFlight && it.op is WriteOp.SavePrivateRoute } &&
                        hasStoredPrivateRoutes
                    ) {
                        val wholeScanFresh =
                            privateRoutesScanWhole &&
                                abs(now() - privateRoutesWholeScanAt) < PRIVATE_ROUTES_WHOLE_SCAN_TRUSTED_MS
                        if (!privateRoutesLoading && wholeScanFresh) {
                            hasStoredPrivateRoutes = false
                            ioOrNull { store.setHasPrivateRoutes(false) }
                            setPrivateRoutesCheckDue(false)
                        } else {
                            // No scan read every route since the cache was last read (one failed, met a
                            // route it could not read or stopped at its limit), the last whole one is too
                            // old to rule out a route saved from another phone since, or one is running: a
                            // scan says whether any is left; until then the flag stays. Should that scan
                            // fail or be cancelled by Experimental going off, the 1-item check asks instead;
                            // a scan that succeeds clears this.
                            setPrivateRoutesCheckDue(true)
                            if (!privateRoutesLoading) {
                                // Offline now: the scan goes out when the account is back online.
                                privateRoutesTried = false
                                loadPrivateRoutes()
                            }
                        }
                    }
                } else if (
                    hasStoredPrivateRoutes &&
                    queue.none { it.seq != inFlight && (it.op is WriteOp.SavePrivateRoute || it.op is WriteOp.DeletePrivateRoute) }
                ) {
                    setPrivateRoutesCheckDue(true)
                    reconcilePrivateRoutesFlag()
                }
            }

            is WriteOp.RetiredTypedPost -> {}
        }
        confirmed = confirmed + Confirmed(op, at, uri = result as? String)
    }

    private fun retryLater() {
        if (retryJob?.isActive == true) return
        val wait = retryDelays[minOf(retries, retryDelays.lastIndex)]
        retries++
        retryJob =
            scope.launch {
                delay(wait)
                enqueue {
                    retryJob = null
                    send()
                }
            }
    }

    // --- Lists ------------------------------------------------------------------------------

    private fun loadLists() {
        if (listsJob?.isActive == true || !canSend()) return
        val made = generation
        val startedAt = now()
        listsTried = true
        listsLoading = true
        listsSinceScan = emptyMap()
        postsSinceScan = emptyMap()
        ratingsSinceScan = emptyMap()
        publish()
        listsJob =
            scope.launch {
                val core = attempt { coreWrites() }.getOrNull()
                // Each root on its own: a homeserver refusing /priv (alpha) still lists the public ones.
                val public = core?.let { c -> attempt { c.lists(private = false, skip = io { store.otherPosts(false) }) } }
                val private = core?.let { c -> attempt { c.lists(private = true, skip = io { store.otherPosts(true) }) } }
                enqueue { listsLoaded(public, private, made, startedAt) }
            }
    }

    private suspend fun listsLoaded(
        public: Result<ListScan>?,
        private: Result<ListScan>?,
        made: Int,
        startedAt: Long,
    ) {
        if (made != generation) return
        listsJob = null
        listsLoading = false
        // Only confirmed deletes stay out of a concurrent scan: a queued DeleteList already hides the
        // collection via ownData(), and keeping it in store/lists lets a refused delete reappear.
        val deleted =
            confirmed
                .map { it.op }
                .filterIsInstance<WriteOp.DeleteList>()
                .map { it.list }
                .toSet()
        val scans = listOf(false to public?.getOrNull(), true to private?.getOrNull())
        scans.forEach { (isPrivate, scan) ->
            if (scan == null) return@forEach
            // A list written while the scan ran is newer than what the scan read.
            val written = listsSinceScan.values.filter { (it.kept == Kept.Private) == isPrivate && it.uri !in deleted }
            // A list whose folder could not be read now, or that lies beyond a capped scan, stays as last known.
            val unread =
                lists.filter { known ->
                    val id = listAddress(known.uri)?.second
                    (known.kept == Kept.Private) == isPrivate &&
                        known.uri !in deleted &&
                        (id in scan.unreadPostIds || isBeyondScan(id, scan))
                }
            val found = scan.lists.filterNot { it.uri in deleted } + unread.filterNot { kept -> scan.lists.any { it.uri == kept.uri } }
            val merged = found.filterNot { list -> written.any { it.uri == list.uri } } + written
            io {
                store.replaceLists(isPrivate, merged)
                store.addOtherPosts(isPrivate, scan.otherPostIds)
            }
            lists = lists.filterNot { (it.kept == Kept.Private) == isPrivate } + merged
        }
        public?.getOrNull()?.let { scan ->
            val deletedPosts =
                confirmed
                    .map { it.op }
                    .filterIsInstance<WriteOp.DeletePost>()
                    .map { it.uri }
                    .toSet()
            val written = postsSinceScan.values.filterNot { it.uri in deletedPosts }
            val unread =
                cachedPosts.filter { known ->
                    if (known.uri in deletedPosts) return@filter false
                    val id = listAddress(known.uri)?.second ?: known.uri.substringAfterLast('/')
                    id in scan.unreadPostIds || isBeyondScan(id, scan)
                }
            val scannedPosts = scan.posts.filterNot { it.uri in deletedPosts }
            val found = scannedPosts + unread.filterNot { kept -> scannedPosts.any { it.uri == kept.uri } }
            val merged = found.filterNot { post -> written.any { it.uri == post.uri } } + written
            io { store.replacePosts(merged) }
            cachedPosts = merged
            postsScannedAt = startedAt
            postsTried = true
            postsLoaded = scan.complete && scan.unreadPostIds.isEmpty()

            val deletedRatings =
                confirmed
                    .map { it.op }
                    .filterIsInstance<WriteOp.DeleteTypedPost>()
                    .map { it.uri }
                    .toSet()
            val scannedRatings =
                scan.ratings.mapNotNull { rating ->
                    val uri = rating.uri ?: return@mapNotNull null
                    if (uri in deletedRatings) return@mapNotNull null
                    rating.copy(place = normalize(rating.place))
                }
            val unreadRatings =
                ratings.filter { known ->
                    val uri = known.uri ?: return@filter false
                    if (uri in deletedRatings) return@filter false
                    val id = listAddress(uri)?.second ?: uri.substringAfterLast('/')
                    id in scan.unreadPostIds || isBeyondScan(id, scan)
                }
            val writtenRatings = ratingsSinceScan.values.filter { it.uri != null && it.uri !in deletedRatings }
            val foundRatings = scannedRatings + unreadRatings.filterNot { kept -> scannedRatings.any { it.uri == kept.uri } }
            val mergedRatings =
                (foundRatings.filterNot { rating -> writtenRatings.any { it.uri == rating.uri } } + writtenRatings)
                    .sortedByDescending { it.at }
            io { store.replaceRatings(mergedRatings) }
            ratings = mergedRatings
        }
        if (scans.any { (_, scan) -> scan != null }) {
            // A root that could not be read keeps its edited lists shown.
            val unread = scans.filter { (_, scan) -> scan == null }.map { (isPrivate, _) -> isPrivate }
            editedLists = listsSinceScan.keys + editedLists.filter { listAddress(it)?.first in unread }
            checkListPages(ask = true)
        }
        // A root that could not be read, a scan stopped at the cap, or unread folders keep their
        // lists as last read; the page says they may be out of date.
        listsLoaded = scans.all { (_, scan) -> scan != null && scan.complete && scan.unreadPostIds.isEmpty() }
        if (listsLoaded && postsLoaded) coverDeletesTriedThisPass = emptySet()
        syncAccountCovers(prune = listsLoaded)
        send()
        publish()
        nameMissing()
    }

    private fun loadPrivateRoutes(useKnownEditIds: Boolean = true) {
        if (!privateRoutesEnabled() || privateRoutesJob?.isActive == true || !canSend()) return
        if (signedIn?.privateRoutesGranted == false) return
        val made = generation
        val scanGen = privateRoutesScanGen
        val knownEditIds = if (useKnownEditIds) cachedPrivateRoutes.associate { it.id to it.editId } else emptyMap()
        privateRoutesTried = true
        privateRoutesRetryOnOnline = false
        privateRoutesLoading = true
        privateRoutesScanWhole = false
        privateRoutesSinceScan = emptyMap()
        privateRouteDeletesSinceScan = emptySet()
        privateRoutesJob =
            scope.launch {
                val scanned = attempt { coreWrites().privateRoutes(MAX_SAVED_ROUTES, knownEditIds) }
                enqueue { privateRoutesLoaded(scanned, made, scanGen, usedKnownEditIds = knownEditIds.isNotEmpty()) }
            }
    }

    private suspend fun privateRoutesLoaded(
        scanned: Result<PrivateRouteScanResult>,
        made: Int,
        scanGen: Long,
        usedKnownEditIds: Boolean,
    ) {
        if (made != generation || scanGen != privateRoutesScanGen) return
        privateRoutesJob = null
        privateRoutesLoading = false
        val scan = scanned.getOrNull()
        if (scan != null && privateRoutesEnabled()) {
            val previousByUri = cachedPrivateRoutes.associateBy { it.uri }
            val previousById = cachedPrivateRoutes.associateBy { it.id }
            val deletedIds = privateRouteDeletesSinceScan.mapNotNull(::privateRouteIdFromUri).toSet()
            if (scan.unchangedIds.any { it !in previousById && it !in deletedIds }) {
                if (usedKnownEditIds && canSend()) {
                    loadPrivateRoutes(useKnownEditIds = false)
                } else {
                    privateRoutesRetryOnOnline = usedKnownEditIds
                    publish()
                }
                return
            }
            val unchanged =
                scan.unchangedIds
                    .mapNotNull { id -> previousById[id] }
                    .filterNot { it.uri in privateRouteDeletesSinceScan }
            val refreshed =
                scan.routes
                    .filterNot { it.uri in privateRouteDeletesSinceScan }
                    .map { rec ->
                        val prev = previousByUri[rec.uri]
                        if (prev != null) {
                            rec.copy(
                                routeSignature = rec.routeSignature ?: prev.routeSignature,
                                gpxHash = rec.gpxHash ?: prev.gpxHash,
                            )
                        } else {
                            rec
                        }
                    }
            val written = privateRoutesSinceScan.values.filterNot { it.uri in privateRouteDeletesSinceScan }
            val byUri = linkedMapOf<String, PrivateRouteRecord>()
            unchanged.forEach { byUri[it.uri] = it }
            refreshed.forEach { byUri[it.uri] = it }
            written.forEach { byUri[it.uri] = it }
            val merged = byUri.values.sortedByDescending { it.createdAtMs }
            val nowHasPrivate =
                merged.isNotEmpty() || scan.unreadable > 0 || queue.any { it.op is WriteOp.SavePrivateRoute }
            setPrivateRoutesCheckDue(false)
            privateRoutesScanWhole = scan.unreadable == 0 && scan.routes.size + scan.unchangedIds.size < MAX_SAVED_ROUTES
            privateRoutesWholeScanAt = now()
            if (hasStoredPrivateRoutes != nowHasPrivate) {
                hasStoredPrivateRoutes = nowHasPrivate
                ioOrNull { store.setHasPrivateRoutes(nowHasPrivate) }
            }
            ioOrNull { privateRouteCache?.replace(merged) }
            cachedPrivateRoutes = merged
            publish()
        } else if (scan == null && privateRoutesEnabled()) {
            privateRoutesRetryOnOnline = scanned.exceptionOrNull() is CoreFailure.Network
        }
    }

    /**
     * Checks `/priv/maps/v1/posts/` with a 1-item scan after a queued [WriteOp.DeletePrivateRoute]
     * succeeds while Settings → Experimental is off (when the phone cache was cleared), clearing
     * [hasStoredPrivateRoutes] if no private routes remain on the homeserver.
     */
    private fun reconcilePrivateRoutesFlag() {
        if (privateRoutesEnabled() || !hasStoredPrivateRoutes || !canSend() || privateRoutesReconcileJob?.isActive == true) return
        if (signedIn?.privateRoutesGranted == false) return
        if (queue.any { it.op is WriteOp.SavePrivateRoute || it.op is WriteOp.DeletePrivateRoute }) return
        val made = generation
        val reconcileGen = ++privateRoutesReconcileGen
        privateRoutesReconcileTried = true
        privateRoutesReconcileJob =
            scope.launch {
                val scanned = attempt { coreWrites().privateRoutes(1, emptyMap()) }
                enqueue {
                    if (made != generation || reconcileGen != privateRoutesReconcileGen) return@enqueue
                    privateRoutesReconcileJob = null
                    if (privateRoutesEnabled()) return@enqueue
                    val scan = scanned.getOrNull()
                    if (scan == null) {
                        // Stays due either way: clearing it on a refusal kept the hidden-routes note for good,
                        // as nothing with Experimental off would ask again.
                        privateRoutesReconcileRefused = scanned.exceptionOrNull() !is CoreFailure.Network
                        return@enqueue
                    }
                    privateRoutesReconcileRefused = false
                    setPrivateRoutesCheckDue(false)
                    if (
                        hasStoredPrivateRoutes &&
                        scan.routes.isEmpty() &&
                        scan.unchangedIds.isEmpty() &&
                        scan.unreadable == 0 &&
                        queue.none { it.op is WriteOp.SavePrivateRoute || it.op is WriteOp.DeletePrivateRoute }
                    ) {
                        hasStoredPrivateRoutes = false
                        ioOrNull { store.setHasPrivateRoutes(false) }
                        publish()
                    }
                }
            }
    }

    private fun isBeyondScan(
        id: String?,
        scan: ListScan,
    ): Boolean {
        if (scan.complete || id == null) return false
        val oldest = scan.oldestScannedId ?: return true
        return id < oldest
    }

    private fun isOwnCoverFileUri(
        uri: String,
        owner: String?,
    ): Boolean {
        if (owner == null || !uri.startsWith("pubky://$owner/")) return false
        val path = uri.substring("pubky://$owner".length)
        return path.startsWith("/priv/pubky.maps/covers/") || path.startsWith("/pub/pubky.maps/covers/")
    }

    private suspend fun clearPendingCoverDeletesForPaths(paths: Iterable<String>) {
        val owner = viewer ?: return
        clearPendingCoverDeletesForUris(paths.map { path -> "pubky://$owner$path" })
    }

    private suspend fun clearPendingCoverDeletesForUris(uris: Iterable<String>) {
        val clear = uris.filter { it in pendingCoverDeletes }.toSet()
        if (clear.isEmpty()) return
        pendingCoverDeletes = pendingCoverDeletes - clear
        coverDeletesTriedThisPass = coverDeletesTriedThisPass - clear
        clear.forEach { uri -> ioOrNull { store.deletePendingCoverDelete(uri) } }
    }

    private fun referencedCoverUris(): Set<String> =
        buildSet {
            lists.mapNotNullTo(this) { it.coverImage }
            cachedPosts.forEach { addAll(it.attachments) }
            queue.forEach { (_, op) ->
                when (op) {
                    is WriteOp.ReviseList -> {
                        op.revision.coverImage?.let(::add)
                    }

                    is WriteOp.Photo -> {
                        val owner = viewer
                        if (owner != null) {
                            op.uploads.forEach { add("pubky://$owner${it.filePath}") }
                        }
                    }

                    else -> {}
                }
            }
        }

    private suspend fun scheduleCoverDeleteIfUnused(uri: String) {
        if (!isOwnCoverFileUri(uri, viewer)) return
        if (uri in referencedCoverUris()) return
        coverDeletesTriedThisPass = coverDeletesTriedThisPass - uri
        if (uri !in pendingCoverDeletes) {
            pendingCoverDeletes = pendingCoverDeletes + uri
            ioOrNull { store.putPendingCoverDelete(uri) }
        }
    }

    private suspend fun pruneUnusedRemoteCoverStep() {
        if (pendingCoverDeletes.isEmpty()) return
        val referenced = referencedCoverUris()
        val drop =
            pendingCoverDeletes.filter { uri ->
                uri in referenced || !isOwnCoverFileUri(uri, viewer)
            }
        if (drop.isNotEmpty()) {
            pendingCoverDeletes = pendingCoverDeletes - drop.toSet()
            drop.forEach { uri -> ioOrNull { store.deletePendingCoverDelete(uri) } }
        }
        val writer = core
        if (!canSend() || writer == null || !listsLoaded || !postsLoaded || listsLoading) return
        val next =
            pendingCoverDeletes.firstOrNull { uri ->
                uri !in referenced && uri !in coverDeletesTriedThisPass && isOwnCoverFileUri(uri, viewer)
            } ?: return
        val made = generation
        coverDeleteInFlight = next
        coverDeletesTriedThisPass = coverDeletesTriedThisPass + next
        sendJob =
            scope.launch {
                val result = attempt { writer.deleteFile(next) }
                enqueue { coverDeleted(next, result, made) }
            }
    }

    private suspend fun coverDeleted(
        uri: String,
        result: Result<Unit>,
        made: Int,
    ) {
        if (made != generation) return
        sendJob = null
        coverDeleteInFlight = null
        if (result.isSuccess && uri !in referencedCoverUris()) {
            pendingCoverDeletes = pendingCoverDeletes - uri
            ioOrNull { store.deletePendingCoverDelete(uri) }
        }
        send()
    }

    private fun neededAccountCoverUris(): Set<String> =
        buildSet {
            lists.mapNotNullTo(this) { it.coverImage?.takeIf { u -> u.startsWith("pubky://", ignoreCase = true) } }
            queue.forEach { (_, op) ->
                val uri = (op as? WriteOp.ReviseList)?.revision?.coverImage
                if (uri != null && uri.startsWith("pubky://", ignoreCase = true)) add(uri)
            }
        }

    private suspend fun syncAccountCovers(prune: Boolean) {
        val needed = neededAccountCoverUris()
        var updated = coverFiles.filterKeys { it in needed }
        for (uri in needed) {
            if (uri !in updated) {
                ioOrNull { covers.uri(uri) }?.let { localUri -> updated = updated + (uri to localUri) }
            }
        }
        if (updated != coverFiles) coverFiles = updated
        if (prune) ioOrNull { covers.pruneAccountCovers(needed) }
        val writer = core
        if (!canSend() || writer == null || coverFetchJob?.isActive == true) return
        val missing = needed.filter { it !in coverFiles && it !in coversFailed }
        if (missing.isEmpty()) return
        val attempted = missing.toSet()
        val made = generation
        coverFetchJob =
            scope.launch {
                val loaded = mutableMapOf<String, String>()
                val failed = mutableSetOf<String>()
                for (uri in missing) {
                    val result = attempt { writer.readFile(uri) }
                    if (result.isFailure) continue
                    val bytes = result.getOrNull()
                    if (bytes != null && bytes.size <= MAX_COLLECTION_COVER_BYTES && isSupportedImageBytes(bytes)) {
                        val localUri = ioOrNull { covers.writeAccountCover(uri, bytes) }
                        if (localUri != null) loaded[uri] = localUri
                    } else {
                        failed += uri
                    }
                }
                enqueue {
                    if (made != generation) return@enqueue
                    coverFetchJob = null
                    val nowNeeded = neededAccountCoverUris()
                    val keptLoaded = loaded.filterKeys { it in nowNeeded }
                    val nextCoverFiles = coverFiles.filterKeys { it in nowNeeded } + keptLoaded
                    val changed = nextCoverFiles != coverFiles
                    coverFiles = nextCoverFiles
                    coversFailed = (coversFailed + failed).filter { it in nowNeeded }.toSet()
                    if (loaded.keys.any { it !in nowNeeded } || prune) {
                        ioOrNull { covers.pruneAccountCovers(nowNeeded) }
                    }
                    if (changed) publish()
                    if (nowNeeded.any { it !in coverFiles && it !in coversFailed && it !in attempted }) {
                        syncAccountCovers(prune = false)
                    }
                }
            }
    }

    /**
     * Shows the items of the homeserver lists on web pages Pinakes already knows as no place as other
     * links, and with [ask] asks Pinakes about the pages it holds no answer for, or a not-a-place one
     * to ask again (at most [to.pubky.maps.account.MAX_PAGE_CHECKS] per scan, the account refresh's
     * way: a page with no answer is shown while no Pinakes server answers for it, one answered no
     * place before stays an other link until its card is a place). The lists show first; each answer changes them only
     * once the checks are done. A new check starts over; the answers given are kept by [webPages].
     */
    private suspend fun checkListPages(ask: Boolean) {
        pagesJob?.cancel()
        pagesJob = null
        val check = ++pagesChecks
        // Also an Error: a core library that did not load must not stop the queue. Off the main
        // thread: the rule is a call into the core per item.
        val current = lists
        val currentPosts = cachedPosts
        val known = attempt { withContext(io) { knownListPages(current, webPages, currentPosts) } }.getOrNull() ?: return
        // A page shown as no place stays so while it is asked again (its answer is an hour old, or
        // this process could not keep it), so a collection does not show and go again under the
        // user's finger; it shows again when its card is a place now.
        val asking = if (ask) known.unchecked.toSet() else emptySet()
        val hidden = if (ask) known.askedAgain + notPlacePages.filter { it in asking } else emptySet()
        notPlacePages = known.notPlaces + hidden
        if (asking.isEmpty()) return
        pagesJob =
            scope.launch {
                val answered = attempt { notPlaces(known.unchecked, webPages, hidden) }.getOrNull()
                enqueue {
                    if (check == pagesChecks) {
                        notPlacePages = known.notPlaces - asking + (answered ?: hidden)
                        publish()
                    }
                }
            }
    }

    /**
     * Supplies normalized place links from the signed-in user's own posts in `TypedPostIndex` so
     * places without a local label can be named by [nameMissing] and [remember].
     */
    fun watchTypedPlaces(places: List<String>) =
        enqueue {
            val normalized = places.map(::normalize).distinct()
            if (normalized == extraTypedPlaces) return@enqueue
            extraTypedPlaces = normalized
            if (normalized.any { it !in mutableOwn.value.names } && canSend()) nameMissing()
        }

    // --- Names ------------------------------------------------------------------------------

    /**
     * Reads the cards of the places the user's homeserver data holds without a name, or a bookmark or
     * collection item without a point ([placesToRead]: bookmarked, tagged or collected on another phone,
     * in another app or before the app was installed again), [NAME_READS_PER_ROUND] at a time, and keeps
     * their names (and a bookmark's or collection item's point, for its pin and the GPX files) as a place
     * page's would be kept, so the Bookmarks and Account pages name them and not "OpenStreetMap node 123".
     * The bookmarks are private, but Pinakes is asked about each of them anyway when its page opens, and the web pages among them at each refresh ([webPages]). Online only;
     * a place no server answered for is asked again after the others, in the same run of rounds unless
     * Pinakes could not be reached ([NameReads.down]), else at the next account change or collections read
     * that comes after the round. A refresh, reconnection or collections read of the same account while
     * a round runs starts no round of its own: a later round of the run asks the places it brought,
     * and when the running round finds Pinakes down (it then starts no next round), those places wait
     * for the next account change or collections read too (were Pinakes down, another round would
     * cost up to three more reads that fail, at nearly every sign-in).
     * A place a server answered with no name, or with no point when it was read for one, is not asked
     * again for [NAMELESS_KEPT_FOR], also after a restart.
     */
    private fun nameMissing() {
        val cards = cards ?: return
        if (namesReading || core == null || !canSend()) return
        // Not asked yet first (-1), then the failed ones by when they failed last (a stable sort).
        val failedOrder = cardsFailed.withIndex().associate { (index, place) -> place to index }
        val missing =
            placesToRead(mutableOwn.value, extraTypedPlaces)
                .filterNot { it in cardsAsked }
                .sortedBy { failedOrder[it] ?: -1 }
                .take(NAME_READS_PER_ROUND)
        if (missing.isEmpty()) return
        val round = ++namesRound
        namesReading = true
        namesJob =
            scope.launch {
                // Also an Error: the round must end on the queue, or no other would start.
                val reads = attempt { readNames(missing, cards) }.getOrElse { NameReads(emptyMap(), emptySet(), down = true) }
                // A web page's read answers its check too ([PinakesWebPagePlaces.card]): its answer goes to the phone.
                attempt { webPages.save() }
                enqueue { namesRead(reads, round) }
            }
    }

    private suspend fun namesRead(
        reads: NameReads,
        round: Int,
    ) {
        // A sign-in or sign-out since (it counts a round too): the answers are about another account's places.
        if (round != namesRound) return
        namesJob = null
        namesReading = false
        val found = reads.names
        cardsAsked = cardsAsked + found.keys
        // Those failed again go to the end, in the order they failed.
        cardsFailed = cardsFailed - found.keys - reads.failed + reads.failed
        val own = mutableOwn.value
        // A collection's places too: its GPX file needs their points.
        val unplaced = unplacedPlaces(own)
        var changed = false
        found.forEach { (place, card) ->
            // A name the user's page gave meanwhile stays.
            if (card.name != null && place !in own.names) {
                io { store.putLabel(place, card.name) }
                labels = labels + (place to card.name)
                changed = true
            }
            if (card.point != null && place in unplaced) {
                io { store.putPoint(place, card.point) }
                points = points + (place to card.point)
                changed = true
            }
        }
        if (changed) publish()
        // So the next start does not ask about them again: those answered with no name, and those
        // answered with no point that were read for one (a named place with its point is not asked anyway).
        val unanswered = found.filter { (place, card) -> card.name == null || (card.point == null && place in unplaced) }.keys
        if (unanswered.isNotEmpty()) ioOrNull { store.putNamelessPlaces(unanswered, now()) }
        // The next round, unless Pinakes could not be reached: then at the next account change or collections
        // read (the places a collections read brought while this round ran wait for it too).
        if (!reads.down) nameMissing()
    }

    /**
     * The user changed the Pinakes server list: the places answered with no name are asked again at
     * once (not after [NAMELESS_KEPT_FOR]), also those kept on the phone, and a round still reading
     * keeps none of its answers (they come from the earlier list, in part). The web pages' answers are
     * asked again ([WebPagePlaces.askAgain]: one shown as no place stays hidden while it is asked), those
     * of the collections at once and the bookmarks' and tags' by an account refresh. Offline, the next
     * collections read and refresh ask them.
     */
    private suspend fun pinakesChanged() {
        webPages.askAgain()
        namesJob?.cancel()
        namesJob = null
        namesRound++
        namesReading = false
        cardsAsked = emptySet()
        cardsFailed = emptySet()
        ioOrNull { store.forgetNamelessPlaces() }
        if (viewer == null) return
        if (canSend()) checkListPages(ask = true)
        nameMissing()
        refreshAccount(false)
    }

    // --- State ------------------------------------------------------------------------------

    /** [place] spelled as the core stores places, to compare it with the user's own data ([OwnData.forPlace]). */
    fun normalize(place: String): String = core?.normalize(place) ?: place

    private suspend fun clearPrivateRoutesState(
        clearReconcilePending: Boolean = false,
        keepRunningReconcile: Boolean = false,
    ) {
        privateRoutesScanGen++
        privateRoutesJob?.cancel()
        privateRoutesJob = null
        privateRoutesLoading = false
        privateRoutesTried = false
        privateRoutesRetryOnOnline = false
        privateRoutesScanWhole = false
        privateRoutesSinceScan = emptyMap()
        privateRouteDeletesSinceScan = emptySet()
        cachedPrivateRoutes = emptyList()
        if (!keepRunningReconcile) cancelPrivateRoutesReconcile(clearPending = clearReconcilePending)
    }

    /**
     * Sets whether the 1-item check of [reconcilePrivateRoutesFlag] is due and keeps it on disk with
     * [hasStoredPrivateRoutes], so a restart with Experimental off still runs it and its note can go.
     */
    private suspend fun setPrivateRoutesCheckDue(due: Boolean) {
        if (due) {
            privateRoutesReconcileTried = false
            privateRoutesReconcileRefused = false
        }
        if (privateRoutesFlagNeedsReconcile == due) return
        privateRoutesFlagNeedsReconcile = due
        ioOrNull { store.setPrivateRoutesCheckDue(due) }
    }

    private suspend fun cancelPrivateRoutesReconcile(clearPending: Boolean = false) {
        privateRoutesReconcileGen++
        privateRoutesReconcileJob?.cancel()
        privateRoutesReconcileJob = null
        privateRoutesReconcileTried = false
        privateRoutesReconcileRefused = false
        if (clearPending) setPrivateRoutesCheckDue(false)
    }

    private suspend fun loadCachedPrivateRoutes(owner: String) {
        privateRoutesScanWhole = false
        cachedPrivateRoutes = ioOrNull { privateRouteCache?.read() }.orEmpty().filter { privateRouteOwner(it.uri) == owner }
        if (cachedPrivateRoutes.isNotEmpty() && !hasStoredPrivateRoutes) {
            hasStoredPrivateRoutes = true
            ioOrNull { store.setHasPrivateRoutes(true) }
        }
    }

    private fun currentSignedInKey(): String? = (account.value as? AccountState.SignedIn)?.takeUnless { it.signingOut }?.user?.publicKey

    private fun activePrivateOwner(expectedAccount: String?): Boolean =
        expectedAccount != null && viewer == expectedAccount && currentSignedInKey() == expectedAccount && privateRoutesEnabled()

    private fun publish() {
        mutableWaiting.value =
            when {
                !accountKnown -> null
                viewer == null -> false
                queue.isNotEmpty() -> true
                outboxRead -> false
                else -> null
            }
        val activePrivate = accountKnown && viewer != null && privateRoutesEnabled()
        mutablePrivateRoutes.value = if (activePrivate) projectPrivateRoutes(cachedPrivateRoutes, queue) else emptyList()
        mutablePrivateRoutesHidden.value =
            accountKnown &&
            viewer != null &&
            !privateRoutesEnabled() &&
            (hasStoredPrivateRoutes || queue.any { it.op is WriteOp.SavePrivateRoute })
        val cached = signedIn?.cached
        mutableOwn.value =
            ownData(
                viewer = viewer,
                cached = cached,
                lists =
                    lists.withoutPagesOf(
                        notPlacePages,
                        editedLists +
                            queue.mapNotNull {
                                when (val op = it.op) {
                                    is WriteOp.EditList -> op.list
                                    is WriteOp.EditListMany -> op.list
                                    is WriteOp.ReviseList -> op.list
                                    else -> null
                                }
                            },
                    ),
                phone = phoneData,
                queue = queue,
                confirmed = confirmed,
                labels = labels,
                points = points,
                summaries = summaries.mapValues { it.value.text },
                cachedPosts = cachedPosts.filterNot { it.place in notPlacePages },
                postsScannedAt = postsScannedAt,
                ratings = ratings,
                normalize = ::normalize,
            ).copy(
                listsLoaded = listsLoaded,
                listsLoading = listsLoading,
                // This phone's copy is read before the queue takes any account state. Also after a read
                // that could not read every root (an alpha homeserver refuses /priv): what it could read
                // is all this phone will know until the next one.
                listsKnown = accountKnown && (viewer == null || (listsTried && !listsLoading)),
                postsLoaded = postsLoaded,
                postsKnown = accountKnown && (viewer == null || postsTried),
                take = if (accountKnown) AccountTake(run, generation) else null,
                offline = offline && queue.isNotEmpty(),
                busy =
                    busy && offline && queue.isNotEmpty(),
                collectionCovers = coverFiles,
            )
    }

    /** [block] with every failure as a [CoreFailure] (cancellation stays cancellation). */
    private suspend fun <T> attempt(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: CoreFailure) {
            Result.failure(e)
        } catch (
            // Also an Error: a Rust library that did not load (UnsatisfiedLinkError) must not crash the app.
            @Suppress("TooGenericExceptionCaught") e: Throwable,
        ) {
            Result.failure(CoreFailure.Other(e.message ?: e::class.simpleName ?: "unexpected error"))
        }
}

/** The line shown when the homeserver refused a write. */
internal fun failedText(
    op: WriteOp,
    reason: String?,
): String {
    val what =
        when (op) {
            is WriteOp.Tag -> {
                "add the tag “${op.label}”"
            }

            is WriteOp.Untag -> {
                "remove the tag “${op.label}”"
            }

            is WriteOp.PostTag -> {
                if (op.remove) "remove your confirmation" else "confirm this condition"
            }

            is WriteOp.Post -> {
                "post your text"
            }

            is WriteOp.TypedPost -> {
                "post “${op.draft.summary().shortened()}”"
            }

            is WriteOp.RetiredTypedPost -> {
                "post “${op.label}”"
            }

            is WriteOp.DeleteTypedPost -> {
                "delete the typed post"
            }

            is WriteOp.EditPost -> {
                "update your post"
            }

            is WriteOp.DeletePost -> {
                "delete your post"
            }

            is WriteOp.Photo -> {
                "post your photo"
            }

            is WriteOp.Save -> {
                "bookmark the place"
            }

            is WriteOp.Unsave -> {
                "remove the bookmark"
            }

            is WriteOp.CreateList -> {
                "create the collection “${op.name}”"
            }

            is WriteOp.EditList -> {
                if (op.remove) "remove the place from the collection" else "add the place to the collection"
            }

            is WriteOp.EditListMany -> {
                if (op.remove) {
                    if (op.places.size == 1) "remove the place from the collection" else "remove the places from the collection"
                } else {
                    if (op.places.size == 1) "add the place to the collection" else "add the places to the collection"
                }
            }

            is WriteOp.ReviseList -> {
                "update the collection"
            }

            is WriteOp.DeleteList -> {
                "delete the collection “${op.name}”"
            }

            is WriteOp.SavePrivateRoute -> {
                "keep the route “${op.draft.name}”"
            }

            is WriteOp.RenamePrivateRoute -> {
                "rename the route to “${op.name}”"
            }

            is WriteOp.DeletePrivateRoute -> {
                "delete the route “${op.name}”"
            }
        }
    return "Couldn't $what" + (reason?.let { ": $it" } ?: ".")
}

private fun List<OwnList>.replaceOrAppend(
    uri: String,
    updated: OwnList,
): List<OwnList> = if (any { it.uri == uri }) map { if (it.uri == uri) updated else it } else this + updated

private fun photoMimeTypeOf(filePath: String): String =
    when {
        filePath.endsWith(".png", ignoreCase = true) -> "image/png"
        filePath.endsWith(".webp", ignoreCase = true) -> "image/webp"
        else -> "image/jpeg"
    }

/** [this] cut to 60 characters with "…", for a message that names what failed. */
private fun String.shortened(): String = if (length <= 60) this else take(59).trimEnd() + "…"

private fun privateRouteIdFromPath(path: String): String {
    val parts = path.trimEnd('/').split('/')
    return parts.getOrNull(parts.lastIndex - 1).orEmpty()
}

private fun privateRouteIdFromUri(uri: String): String? =
    uri
        .trimEnd('/')
        .substringAfterLast('/')
        .takeIf { it.isNotEmpty() }

private fun privateRouteEditIdFromPath(path: String): String {
    val file = path.substringAfterLast('/')
    return file.removeSuffix(".json").substringBefore('-')
}

private fun projectPrivateRoutes(
    cached: List<PrivateRouteRecord>,
    queue: List<QueuedOp>,
): List<OwnPrivateRoute> {
    val projected = linkedMapOf<String, OwnPrivateRoute>()
    for (record in cached) {
        projected[record.uri] = OwnPrivateRoute(record = record, pending = false)
    }
    for ((_, op) in queue) {
        when (op) {
            is WriteOp.SavePrivateRoute -> {
                val record =
                    PrivateRouteRecord(
                        uri = op.uri,
                        path = op.path,
                        id = privateRouteIdFromPath(op.path),
                        editId = privateRouteEditIdFromPath(op.path),
                        createdAtMs = op.at,
                        draft = op.draft,
                        routeSignature = op.routeSignature,
                        gpxHash = op.gpxHash,
                    )
                projected[op.uri] = OwnPrivateRoute(record = record, pending = true)
            }

            is WriteOp.RenamePrivateRoute -> {
                val existing = projected[op.uri] ?: continue
                projected[op.uri] =
                    existing.copy(
                        record = existing.record.copy(draft = existing.record.draft.copy(name = op.name)),
                        pending = true,
                    )
            }

            is WriteOp.DeletePrivateRoute -> {
                projected.remove(op.uri)
            }

            else -> {}
        }
    }
    return projected.values.sortedByDescending { it.record.createdAtMs }
}

/**
 * Whether writes wait in the outbox, for a sign-out that would drop them (signing in again for typed
 * posts): null while this controller has not read the outbox yet, which refuses; no controller at all
 * (no writes in this build) means nothing waits.
 */
fun WriteController?.writesWaiting(): Boolean? = if (this == null) false else waiting.value
