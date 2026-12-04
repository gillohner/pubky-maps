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
import kotlinx.coroutines.launch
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
    val perUser: Int = 50,
    val followed: Int = 200,
    val total: Int = 2000,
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
    val reading: Boolean = false,
)

/**
 * The app index of typed posts (experimental): the signed-in user's and those of the people they
 * follow, read from their homeservers (never from an indexer), bounded by [limits], kept on the phone
 * ([store]) so they read offline, and read again once [TypedIndexLimits.staleAfter] passed while the
 * homeserver can be reached. Nothing is read or written while [enabled] (Settings > Experimental's
 * switch) is off; the kept index goes at sign-out or with another account.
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
) {
    private val mutableState = MutableStateFlow(TypedIndexState())
    val state: StateFlow<TypedIndexState> = mutableState.asStateFlow()

    private var readJob: Job? = null
    private var online = false
    private var on = false

    /** Follows the account and the switch; call once. */
    fun start() {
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
     * Drops the post [uri] from the index and its kept copy (the user deleted it), so it is not shown
     * again before the next read, also after a restart.
     */
    fun forget(uri: String) {
        val current = state.value
        val viewer = current.viewer ?: return
        if (current.posts.none { it.uri == uri }) return
        val posts = current.posts.filterNot { it.uri == uri }
        mutableState.value = current.copy(posts = posts)
        val readAt = current.readAt ?: return
        scope.launch { withContext(io) { runCatching { store.write(StoredTypedIndex(viewer, readAt, posts)) } } }
    }

    private suspend fun changed(
        viewer: String?,
        online: Boolean,
        on: Boolean,
    ) {
        this.online = online
        this.on = on
        if (viewer != state.value.viewer) {
            readJob?.cancel()
            readJob = null
            mutableState.value = TypedIndexState(viewer = viewer)
            if (viewer == null) {
                // Signed out (or another account): the kept index was that account's.
                withContext(io) { runCatching { store.clear() } }
                return
            }
            if (on) load(viewer)
        } else if (on && viewer != null && state.value.readAt == null) {
            load(viewer)
        }
        if (on && viewer != null) refresh()
    }

    private suspend fun load(viewer: String) {
        val kept = withContext(io) { runCatching { store.read() }.getOrNull() }
        if (state.value.viewer != viewer) return
        if (kept != null && kept.viewer == viewer) {
            mutableState.value = state.value.copy(posts = kept.posts, readAt = kept.readAt)
        } else if (kept != null) {
            withContext(io) { runCatching { store.clear() } }
        }
    }

    private suspend fun read(viewer: String) {
        mutableState.value = state.value.copy(reading = true)
        val read =
            try {
                readAll()
            } catch (e: CancellationException) {
                throw e
            } catch (_: CoreFailure) {
                null
            }
        if (state.value.viewer != viewer) return
        if (read == null) {
            // The homeserver could not be reached: what was kept stays, and is read again later.
            mutableState.value = state.value.copy(reading = false)
            return
        }
        val posts = read.sortedByDescending { it.createdAt }.distinctBy { it.uri }.take(limits.total)
        val index = StoredTypedIndex(viewer, now(), posts)
        withContext(io) { runCatching { store.write(index) } }
        mutableState.value = state.value.copy(posts = posts, readAt = index.readAt, reading = false)
    }

    /**
     * The user's own posts, then those of up to [TypedIndexLimits.followed] people they follow,
     * [TypedIndexLimits.parallel] at a time, within [TypedIndexLimits.budget]: what is read by then is
     * kept, the people not reached keep what the last read found. A person whose homeserver cannot be
     * reached is left out of this read. Null when the user's own homeserver cannot be reached.
     */
    private suspend fun readAll(): List<TypedPostView>? {
        val core = reader()
        val own = core.own(limits.perUser)
        val found = own.toMutableList()
        val reached = mutableSetOf<String>()
        val follows =
            try {
                core.follows().take(limits.followed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: CoreFailure) {
                emptyList()
            }
        withTimeoutOrNull(limits.budget) {
            for (chunk in follows.chunked(limits.parallel)) {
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
                for ((user, posts) in answers) {
                    if (posts != null) {
                        found += posts
                        reached += user
                    }
                }
            }
        }
        // People the budget did not reach (or whose homeserver failed) keep what the last read found.
        val kept = state.value.posts.filter { it.author in follows && it.author !in reached }
        return found + kept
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
