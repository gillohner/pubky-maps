package to.pubky.maps.typed

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.Connection
import to.pubky.maps.account.CoreFailure
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What the app index keeps on the phone: the typed posts [viewer]'s last read found, and when. */
@Serializable
data class StoredTypedIndex(
    val viewer: String,
    /** Epoch ms of the read. */
    val readAt: Long,
    val posts: List<TypedPostView>,
)

/** Where the app index is kept on the phone (`typed-posts.json` in the no-backup folder on Android). */
interface TypedIndexStore {
    /** The stored index, or null when there is none or it cannot be read. */
    fun read(): StoredTypedIndex?

    fun write(index: StoredTypedIndex)

    fun clear()
}

/** How much one read of the app index may take: posts per person, people, posts in all, and time. */
data class TypedIndexLimits(
    val perUser: Int = 20,
    val followed: Int = 200,
    val total: Int = 2000,
    /** The whole read, the user's own posts and the follows list included. */
    val budget: Duration = 30.seconds,
    val parallel: Int = 4,
    /** An index read this long ago is read again when the app is online. */
    val staleAfter: Duration = 15.minutes,
)

/** The app index as the place page and the map read it. [readAt] is null until a read was kept. */
data class TypedIndexState(
    val viewer: String? = null,
    val posts: List<TypedPostView> = emptyList(),
    val readAt: Long? = null,
)

/**
 * The app index of typed posts (experimental): the signed-in user's and those of the people they
 * follow, read from their homeservers (never from an indexer), bounded by [limits], kept on the phone
 * ([store]) so they read offline, and read again once [TypedIndexLimits.staleAfter] passed while the
 * homeserver can be reached. Nothing is read or written while [enabled] (Settings > Experimental's
 * switch) is off: switching it off stops a running read and drops the kept index, as a sign-out or
 * another account does.
 */
class TypedPostIndex(
    private val reader: suspend () -> TypedPostReader,
    private val store: TypedIndexStore,
    private val account: Flow<AccountState>,
    private val enabled: Flow<Boolean>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val now: () -> Long,
    private val limits: TypedIndexLimits = TypedIndexLimits(),
    /**
     * The user's typed posts whose delete the homeserver confirmed (the outbox's); each is forgotten.
     * A delete that waits or was refused leaves the post in the index: the outbox hides a waiting one.
     */
    private val deleted: Flow<Set<String>> = emptyFlow(),
) {
    private val mutableState = MutableStateFlow(TypedIndexState())
    val state: StateFlow<TypedIndexState> = mutableState.asStateFlow()

    private var readJob: Job? = null
    private var online = false
    private var on = false

    /** One store operation at a time, so a write that was running cannot land after a clear. */
    private val storeTurn = Mutex()

    /** Posts the user deleted in this run: no read puts them back. */
    private val forgotten = mutableSetOf<String>()

    /** Where the next read starts in the follows list, so a list longer than one read reaches is read in turns. */
    private var rotation = 0

    /** Follows the account and the switch; call once. */
    fun start() {
        scope.launch { deleted.collect { uris -> uris.forEach(::forget) } }
        scope.launch {
            combine(account, enabled) { account, on -> Triple(viewerOf(account), onlineOf(account), on) }
                .distinctUntilChanged()
                .collect { (viewer, online, on) -> changed(viewer, online, on) }
        }
    }

    /** Reads the index again now when it is older than [TypedIndexLimits.staleAfter], or always with [force]. */
    fun refresh(force: Boolean = false) {
        val viewer = state.value.viewer ?: return
        if (!on || !online || readJob?.isActive == true) return
        val readAt = state.value.readAt
        if (!force && readAt != null && now() - readAt < limits.staleAfter.inWholeMilliseconds) return
        readJob = scope.launch { read(viewer) }
    }

    /**
     * Drops the post [uri] from the index and its kept copy (its delete was confirmed); no read in this
     * run puts it back, so it is not shown again, also after a restart.
     */
    private fun forget(uri: String) {
        if (!forgotten.add(uri)) return
        val current = state.value
        val viewer = current.viewer ?: return
        if (current.posts.none { it.uri == uri }) return
        val posts = current.posts.filterNot { it.uri == uri }
        mutableState.value = current.copy(posts = posts)
        val readAt = current.readAt ?: return
        scope.launch { keep(StoredTypedIndex(viewer, readAt, posts)) }
    }

    private suspend fun changed(
        viewer: String?,
        online: Boolean,
        on: Boolean,
    ) {
        this.online = online
        val wasOn = this.on
        this.on = on
        if (viewer != state.value.viewer || (wasOn && !on)) {
            // Another account, signed out, or switched off: what was kept is not for now.
            readJob?.cancel()
            readJob = null
            rotation = 0
            // Leaving an account (signed out, another one) or switching off drops the kept index; a
            // sign-in from nobody reads it ([load] drops one of another account).
            val leaving = (state.value.viewer != null && viewer != state.value.viewer) || (wasOn && !on)
            mutableState.value = TypedIndexState(viewer = viewer)
            if (leaving) storeTurn.withLock { withContext(io) { runCatching { store.clear() } } }
            if (viewer == null || !on) return
            load(viewer)
        } else if (on && viewer != null && state.value.readAt == null) {
            load(viewer)
        }
        if (on && viewer != null) refresh()
    }

    private suspend fun load(viewer: String) {
        val kept = storeTurn.withLock { withContext(io) { runCatching { store.read() }.getOrNull() } }
        if (state.value.viewer != viewer || !on) return
        if (kept != null && kept.viewer == viewer) {
            mutableState.value = state.value.copy(posts = kept.posts.filterNot { it.uri in forgotten }, readAt = kept.readAt)
        } else if (kept != null) {
            storeTurn.withLock { withContext(io) { runCatching { store.clear() } } }
        }
    }

    /** Writes [index] unless the account or the switch changed meanwhile (checked inside the store's turn). */
    private suspend fun keep(index: StoredTypedIndex) {
        storeTurn.withLock {
            if (state.value.viewer != index.viewer || !on) return
            withContext(io) { runCatching { store.write(index) } }
        }
    }

    private suspend fun read(viewer: String) {
        val read =
            try {
                readAll(viewer)
            } catch (e: CancellationException) {
                throw e
            } catch (_: CoreFailure) {
                null
            }
        if (state.value.viewer != viewer || !on) return
        // The homeserver could not be reached, or not within the budget: what was kept stays.
        if (read == null) return
        val posts =
            read
                .filterNot { it.uri in forgotten }
                .sortedByDescending { it.createdAt }
                .distinctBy { it.uri }
                .take(limits.total)
        val index = StoredTypedIndex(viewer, now(), posts)
        mutableState.value = state.value.copy(posts = posts, readAt = index.readAt)
        keep(index)
    }

    /**
     * Within [TypedIndexLimits.budget]: the user's own posts, then those of up to
     * [TypedIndexLimits.followed] people they follow, [TypedIndexLimits.parallel] at a time, until
     * [TypedIndexLimits.total] posts. What is read when the budget ends is kept, and the people not
     * reached keep what the last read found; the next read starts after the last person asked. A
     * person whose homeserver cannot be reached is left out of this read. Null when the user's own
     * posts could not be read within the budget; throws when their homeserver cannot be reached. When
     * the follows cannot be read, every other person keeps what the last read found.
     */
    private suspend fun readAll(viewer: String): List<TypedPostView>? {
        val core = reader()
        val found = mutableListOf<TypedPostView>()
        val reached = mutableSetOf<String>()
        val previous = state.value.posts.filter { it.author != viewer }
        var ownRead = false
        var follows: List<String>? = null
        var start = 0
        var asked = 0
        withTimeoutOrNull(limits.budget) {
            found += core.own(limits.perUser)
            ownRead = true
            val list =
                try {
                    core.follows().take(limits.followed)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: CoreFailure) {
                    return@withTimeoutOrNull
                }
            follows = list
            start = if (list.isEmpty()) 0 else rotation % list.size
            val turn = list.drop(start) + list.take(start)
            for (chunk in turn.chunked(limits.parallel)) {
                if (found.size >= limits.total) break
                val answers =
                    coroutineScope {
                        chunk
                            .map { user ->
                                async {
                                    user to
                                        try {
                                            core.of(user, limits.perUser)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: CoreFailure) {
                                            null
                                        }
                                }
                            }.awaitAll()
                    }
                asked += chunk.size
                for ((user, posts) in answers) {
                    if (posts != null) {
                        found += posts
                        reached += user
                    }
                }
            }
        }
        if (!ownRead) return null
        val read = follows ?: return found + previous
        rotation = if (read.isEmpty()) 0 else (start + asked) % read.size
        return found + previous.filter { it.author in read && it.author !in reached }
    }

    private fun viewerOf(account: AccountState): String? =
        (account as? AccountState.SignedIn)?.takeUnless { it.signingOut }?.user?.publicKey

    private fun onlineOf(account: AccountState): Boolean = (account as? AccountState.SignedIn)?.connection == Connection.Online
}

/** The posts of [posts] about the place whose links are [links] (spelled as the core stores them, [normalize]). */
fun postsAbout(
    posts: List<TypedPostView>,
    links: Set<String>,
    normalize: (String) -> String,
): List<TypedPostView> = posts.filter { normalize(it.parent) in links }
