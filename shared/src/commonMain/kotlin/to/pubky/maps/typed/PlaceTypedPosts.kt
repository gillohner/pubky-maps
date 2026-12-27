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
import kotlinx.coroutines.withTimeoutOrNull
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.place.FollowedConfirmations
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.ViewTag
import to.pubky.maps.place.mergePeople
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.write.TypedKind
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A place's typed posts from Nexus: the posts it read and checked from their authors' homeservers,
 * and how many of each kind Nexus knows (more than were read when there are many).
 */
data class NexusTypedState(
    val links: Set<String>,
    val posts: List<TypedPostView> = emptyList(),
    val counts: TypedCounts = emptyMap(),
    val postTags: Map<String, List<ViewTag>> = emptyMap(),
    val followedTags: Map<String, List<ViewTag>> = emptyMap(),
    val people: Map<String, PlacePerson> = emptyMap(),
    val viewer: String? = null,
    val loading: Boolean = true,
    /** No server of the Experimental Nexus list answered. */
    val unreachable: Boolean = false,
)

/**
 * Reads the typed posts (experimental) of the open place from the Experimental Nexus list: for each
 * of the place's links (spelled as the core stores places, at most [maxLinks]) the newest posts whose
 * `parent` it is and the counts by kind, the links asked at the same time. Nexus keeps no `content`,
 * so each post it lists that [open]'s `known` does not already have is read from its author's
 * homeserver at its address and checked by the core ([reader]), at most [maxReads] per place,
 * [parallel] at a time; a post that cannot be read, or whose `parent` is not one of the place's links,
 * is left out. The whole read gets [budget]; what Nexus answered by then is shown. Nothing is asked
 * while [enabled] (Settings > Experimental's switch) is off.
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
    private val budget: Duration = 20.seconds,
    private val followedConfirmations: (suspend (viewer: String, postUris: Set<String>) -> SourceAnswer<FollowedConfirmations>)? = null,
    private val peopleLoader: (suspend (ids: List<String>, viewer: String?) -> SourceAnswer<List<PlacePerson>>)? = null,
) {
    private val mutableState = MutableStateFlow<NexusTypedState?>(null)
    val state: StateFlow<NexusTypedState?> = mutableState.asStateFlow()

    private var job: Job? = null
    private var confirmJob: Job? = null

    /** The links last asked for, as given: a page whose links did not change is not read again. */
    private var opened: List<String>? = null
    private var openedViewer: String? = null
    private var checkedConfirmUris: Set<String> = emptySet()
    private var pendingConfirmUris: Set<String> = emptySet()

    /**
     * Reads the place whose links are [links] (the first one is the place's own link). [known]: the
     * addresses already read (the app index's), which are not read again. [confirmUris]: condition
     * post URIs already in the app index or the user's own posts so their `still-there` / `gone`
     * confirmations are read too. New [confirmUris] arriving while the same place and viewer stay
     * open only read confirmations for the new URIs without clearing or restarting the page's posts.
     */
    fun open(
        links: List<String>,
        known: Set<String>,
        confirmUris: Set<String> = emptySet(),
        viewer: String? = null,
    ) {
        val asked = links.distinct().take(maxLinks)
        if (!enabled() || asked.isEmpty()) {
            close()
            return
        }
        val canonicalConfirm = confirmUris.map(::canonicalConfirmPostUri).toSet()
        if (opened == asked && openedViewer == viewer && state.value != null) {
            val added = canonicalConfirm - checkedConfirmUris
            if (added.isEmpty()) return
            checkedConfirmUris = checkedConfirmUris + added
            pendingConfirmUris = pendingConfirmUris + added
            val toFetch = pendingConfirmUris
            confirmJob?.cancel()
            confirmJob = scope.launch { loadAdditionalConfirmations(asked, viewer, toFetch) }
            return
        }
        job?.cancel()
        confirmJob?.cancel()
        job = null
        confirmJob = null
        opened = asked
        openedViewer = viewer
        checkedConfirmUris = canonicalConfirm
        pendingConfirmUris = emptySet()
        mutableState.value = NexusTypedState(asked.toSet(), viewer = viewer)
        job = scope.launch { load(asked, known, canonicalConfirm, viewer) }
    }

    fun close() {
        job?.cancel()
        confirmJob?.cancel()
        job = null
        confirmJob = null
        opened = null
        openedViewer = null
        checkedConfirmUris = emptySet()
        pendingConfirmUris = emptySet()
        mutableState.value = null
    }

    private suspend fun load(
        given: List<String>,
        known: Set<String>,
        confirmUris: Set<String>,
        viewer: String?,
    ) {
        val core =
            try {
                reader()
            } catch (e: CancellationException) {
                throw e
            } catch (_: CoreFailure) {
                null
            }
        val links = given.map { core?.normalize(it) ?: it }.distinct()
        var listed: List<NexusTypedPost> = emptyList()
        val counts = mutableMapOf<TypedKind, Int>()
        var answered = false
        var read: List<TypedPostView> = emptyList()
        var confirmations = ConfirmationBatch()
        withTimeoutOrNull(budget) {
            val answers =
                coroutineScope {
                    links.map { link -> async { nexus.posts(link, pageSize) to nexus.counts(link) } }.awaitAll()
                }
            for ((posts, linkCounts) in answers) {
                if (posts is SourceAnswer.Answered) {
                    answered = true
                    listed = listed + posts.value
                }
                if (linkCounts is SourceAnswer.Answered) {
                    answered = true
                    linkCounts.value.forEach { (kind, count) -> counts[kind] = (counts[kind] ?: 0) + count }
                }
            }
            publish(given, viewer, read, counts, confirmations, loading = true, answered)
            val toRead =
                listed
                    .filter { it.kind != null && it.uri !in known }
                    .distinctBy { it.uri }
                    .sortedByDescending { it.indexedAt }
                    .take(maxReads)
            if (core != null) {
                for (chunk in toRead.chunked(parallel)) {
                    read = read + readChunk(core, chunk, links.toSet())
                    publish(given, viewer, read, counts, confirmations, loading = true, answered)
                }
            }
            val tagUris =
                (
                    read.filter { it.content is TypedContent.Condition }.map { it.uri } +
                        confirmUris +
                        listed.filter { it.kind == TypedKind.Condition }.map { it.uri }
                ).map(::canonicalConfirmPostUri)
                    .distinct()
                    .take(maxReads)
            if (tagUris.isNotEmpty()) {
                val knownPeople =
                    state.value
                        ?.people
                        .orEmpty()
                        .keys
                confirmations = fetchConfirmations(tagUris, viewer, knownPeople)
            }
        }
        publish(given, viewer, read, counts, confirmations, loading = false, answered)
    }

    private suspend fun loadAdditionalConfirmations(
        given: List<String>,
        viewer: String?,
        uris: Set<String>,
    ) {
        val tagUris = uris.toList().take(maxReads)
        if (tagUris.isEmpty()) {
            pendingConfirmUris = pendingConfirmUris - uris
            return
        }
        var fetched = ConfirmationBatch()
        withTimeoutOrNull(budget) {
            val knownPeople =
                state.value
                    ?.people
                    .orEmpty()
                    .keys
            fetched = fetchConfirmations(tagUris, viewer, knownPeople)
        }
        if (opened == given && openedViewer == viewer) {
            val current = state.value
            if (current != null && current.links == given.toSet()) {
                mutableState.value =
                    current.copy(
                        postTags = current.postTags + fetched.postTags,
                        followedTags = current.followedTags + fetched.followedTags,
                        people = mergePeople(current.people, fetched.people),
                    )
            }
            pendingConfirmUris = pendingConfirmUris - uris
        }
    }

    private suspend fun fetchConfirmations(
        tagUris: List<String>,
        viewer: String?,
        knownPeople: Set<String>,
    ): ConfirmationBatch {
        var postTags: Map<String, List<ViewTag>> = emptyMap()
        var followedTags: Map<String, List<ViewTag>> = emptyMap()
        var people: Map<String, PlacePerson> = emptyMap()
        when (val nexusViews = nexus.postTags(tagUris, viewer)) {
            is PostTagsAnswer.Answered -> {
                postTags =
                    nexusViews.views.associate { view ->
                        canonicalConfirmPostUri(view.uri) to view.tags.filter { it.label in CONFIRM_TAG_LABELS }
                    }
            }

            PostTagsAnswer.NotKnown, PostTagsAnswer.Unreachable -> {
                if (viewer != null && followedConfirmations != null) {
                    val direct = (followedConfirmations(viewer, tagUris.toSet()) as? SourceAnswer.Answered)?.value
                    if (direct != null) {
                        followedTags = direct.byPost
                        people = mergePeople(people, direct.people)
                    }
                }
            }
        }
        val taggerIds =
            (postTags.values.flatten() + followedTags.values.flatten())
                .flatMap { it.taggers }
                .distinct()
                .filter { it != viewer && it !in knownPeople && it !in people }
        if (taggerIds.isNotEmpty() && peopleLoader != null) {
            val loadedPeople = (peopleLoader(taggerIds, viewer) as? SourceAnswer.Answered)?.value
            if (loadedPeople != null) {
                people = mergePeople(people, loadedPeople.associateBy { it.id })
            }
        }
        return ConfirmationBatch(postTags, followedTags, people)
    }

    private data class ConfirmationBatch(
        val postTags: Map<String, List<ViewTag>> = emptyMap(),
        val followedTags: Map<String, List<ViewTag>> = emptyMap(),
        val people: Map<String, PlacePerson> = emptyMap(),
    )

    private fun publish(
        given: List<String>,
        viewer: String?,
        posts: List<TypedPostView>,
        counts: Map<TypedKind, Int>,
        confirmations: ConfirmationBatch,
        loading: Boolean,
        answered: Boolean,
    ) {
        if (opened != given || openedViewer != viewer) return
        val current = state.value ?: return
        if (current.links != given.toSet()) return
        mutableState.value =
            current.copy(
                posts = posts,
                counts = counts.toMap(),
                postTags = current.postTags + confirmations.postTags,
                followedTags = current.followedTags + confirmations.followedTags,
                people = mergePeople(current.people, confirmations.people),
                loading = loading,
                unreachable = !loading && !answered,
            )
    }

    private suspend fun readChunk(
        core: TypedPostReader,
        chunk: List<NexusTypedPost>,
        links: Set<String>,
    ): List<TypedPostView> =
        coroutineScope {
            chunk
                .map { post ->
                    async {
                        try {
                            // The homeserver's copy, checked by the core; never Nexus' word for what it says, nor
                            // for which place it is about.
                            core
                                .read(post.versionUri)
                                .takeIf { it.uri == post.uri && core.normalize(it.parent) in links }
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
