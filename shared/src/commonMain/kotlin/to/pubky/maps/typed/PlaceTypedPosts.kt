package to.pubky.maps.typed

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.write.TypedKind

/**
 * A place's typed posts from Nexus: the posts it read and checked from their authors' homeservers,
 * and how many of each kind Nexus knows (more than were read when there are many).
 */
data class NexusTypedState(
    val links: Set<String>,
    val posts: List<TypedPostView> = emptyList(),
    val counts: TypedCounts = emptyMap(),
    val loading: Boolean = true,
    /** No server of the Experimental Nexus list answered. */
    val unreachable: Boolean = false,
)

/**
 * Reads the typed posts (experimental) of the open place from the Experimental Nexus list: for each
 * of the place's links (at most [maxLinks]) the newest posts whose `parent` it is and the counts by
 * kind. Nexus keeps no `content`, so each post it lists that [known] does not already have is read
 * from its author's homeserver at its address and checked by the core ([reader]), at most
 * [maxReads] per place, [parallel] at a time; a post that cannot be read is left out. Nothing is
 * asked while [enabled] (Settings > Experimental's switch) is off.
 */
class PlaceTypedPosts(
    private val nexus: TypedNexus,
    private val reader: suspend () -> TypedPostReader,
    private val enabled: () -> Boolean,
    private val scope: CoroutineScope,
    private val maxLinks: Int = 3,
    private val pageSize: Int = 50,
    private val maxReads: Int = 30,
    private val parallel: Int = 4,
) {
    private val mutableState = MutableStateFlow<NexusTypedState?>(null)
    val state: StateFlow<NexusTypedState?> = mutableState.asStateFlow()

    private var job: Job? = null

    /**
     * Reads the place whose links are [links] (the first one is the place's own link). [known]: the
     * addresses already read (the app index's), which are not read again.
     */
    fun open(
        links: List<String>,
        known: Set<String>,
    ) {
        val asked = links.distinct().take(maxLinks)
        if (!enabled() || asked.isEmpty()) {
            close()
            return
        }
        if (state.value?.links == asked.toSet()) return
        job?.cancel()
        mutableState.value = NexusTypedState(asked.toSet())
        job = scope.launch { load(asked, known) }
    }

    fun close() {
        job?.cancel()
        job = null
        mutableState.value = null
    }

    private suspend fun load(
        links: List<String>,
        known: Set<String>,
    ) {
        val listed = mutableListOf<NexusTypedPost>()
        val counts = mutableMapOf<TypedKind, Int>()
        var answered = false
        for (link in links) {
            val posts = nexus.posts(link, pageSize)
            if (posts is SourceAnswer.Answered) {
                answered = true
                listed += posts.value
            }
            val linkCounts = nexus.counts(link)
            if (linkCounts is SourceAnswer.Answered) {
                answered = true
                linkCounts.value.forEach { (kind, count) -> counts[kind] = (counts[kind] ?: 0) + count }
            }
        }
        val toRead =
            listed
                .filter { it.kind != null && it.uri !in known }
                .distinctBy { it.uri }
                .sortedByDescending { it.indexedAt }
                .take(maxReads)
        val read = readAll(toRead)
        val current = state.value
        if (current?.links != links.toSet()) return
        mutableState.value = current.copy(posts = read, counts = counts, loading = false, unreachable = !answered)
    }

    private suspend fun readAll(posts: List<NexusTypedPost>): List<TypedPostView> {
        if (posts.isEmpty()) return emptyList()
        val core =
            try {
                reader()
            } catch (e: CancellationException) {
                throw e
            } catch (_: CoreFailure) {
                return emptyList()
            }
        return posts.chunked(parallel).flatMap { chunk ->
            coroutineScope {
                chunk
                    .map { post ->
                        async {
                            try {
                                // The homeserver's copy, checked by the core; never Nexus' word for what it says.
                                core.read(post.versionUri).takeIf { it.uri == post.uri }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: CoreFailure) {
                                null
                            }
                        }
                    }.awaitAll()
                    .filterNotNull()
            }
        }
    }
}

/**
 * A place's typed posts from every source, by address: the app index's ([index], read from
 * homeservers), the user's own sent ones ([own]), and Nexus' ([nexus]), which only adds posts the
 * others do not have and never hides one. Posts in [deleted] (the user's own, being deleted) are left
 * out. Newest first.
 */
fun mergeTypedPosts(
    index: List<TypedPostView>,
    own: List<TypedPostView>,
    nexus: List<TypedPostView>,
    deleted: Set<String> = emptySet(),
): List<TypedPostView> =
    (index + own + nexus)
        .distinctBy { it.uri }
        .filterNot { it.uri in deleted }
        .sortedByDescending { it.createdAt }
