package to.pubky.maps.place

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.search.GeoInput
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.parseGeoInput
import to.pubky.maps.typed.canonicalConfirmPostUri
import to.pubky.maps.typed.isConfirmTagLabel
import to.pubky.maps.typed.isMapsTypedPostUri
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A public tag on a place read directly from a followed user's homeserver. */
data class FollowedTagItem(
    val place: String,
    val label: String,
    val createdAtMs: Long,
)

/** A public post on a place read directly from a followed user's homeserver. */
data class FollowedPostItem(
    val id: String,
    val uri: String,
    val place: String,
    val kind: String,
    val content: String,
    val createdAtMs: Long,
)

/** Bounded scan of one followed user's public place tags, post confirmations, posts, and profile name. */
data class FollowedUserScan(
    val user: String,
    val name: String?,
    val tags: List<FollowedTagItem>,
    val posts: List<FollowedPostItem>,
    val tagsNextCursor: String? = null,
    val tagsComplete: Boolean = true,
    val postsRangeComplete: Boolean = true,
    val postsFolderEnded: Boolean = true,
    val postsOldestMs: Long? = null,
    val postTags: List<FollowedTagItem> = emptyList(),
)

/** Direct Pubky SDK reader for the people the signed-in user follows. */
interface FollowedPlaceReader {
    suspend fun follows(): List<String>

    suspend fun scanUser(
        user: String,
        maxTags: Int,
        tagsCursor: String? = null,
        maxPosts: Int,
        budgetMs: Int = 4_000,
    ): FollowedUserScan

    fun normalizeUri(uri: String): String
}

/** Tags, posts, and profiles for a place read from followed users' homeservers. */
data class FollowedPlaceSocial(
    val social: PlaceSocial,
    val posts: List<PlacePost>,
    val people: Map<String, PlacePerson>,
)

/** Cached coordinates and optional metadata for a place URI not carrying coordinates in the URI itself. */
data class KnownPlacePoint(
    val point: GeoPoint,
    val name: String? = null,
    val type: String? = null,
    val category: String? = null,
)

/** Confirmation tags (`still-there`, `gone`) and profile names read directly from followed users' homeservers. */
data class FollowedConfirmations(
    val byPost: Map<String, List<ViewTag>>,
    val people: Map<String, PlacePerson>,
)

/**
 * Fallback source that reads public tags and posts directly from the homeservers of people the
 * signed-in user follows when Pinakes and/or Nexus cannot be reached.
 */
interface FollowedPlaceSource {
    suspend fun socialOf(
        links: List<String>,
        viewer: String,
        force: Boolean = false,
    ): SourceAnswer<FollowedPlaceSocial>

    suspend fun placesIn(
        area: GeoBox,
        viewer: String,
        force: Boolean = false,
    ): SourceAnswer<List<MapPlace>>

    suspend fun confirmationsOf(
        postUris: Set<String>,
        viewer: String,
        force: Boolean = false,
    ): SourceAnswer<FollowedConfirmations> = SourceAnswer.Unreachable
}

/** Bounds for direct followed-homeserver scans so fallback stays fast and finite. */
data class FollowedScanLimits(
    val maxFollowed: Int = 30,
    val maxTagsPerUser: Int = 100,
    val maxPostsPerUser: Int = 30,
    val parallel: Int = 4,
    val coreUserBudget: Duration = 4.seconds,
    val perUserTimeout: Duration = 4500.milliseconds,
    val budget: Duration = 12.seconds,
    val staleAfter: Duration = 15.minutes,
    val retryCooldown: Duration = 90.seconds,
)

/**
 * Bounded, cached direct homeserver reader for the places tagged or posted about by people the
 * signed-in user follows. Runs one shared scan in [scope] so cancelling a caller (for example a
 * panning map or closed sheet) never discards an in-flight scan, and waits [FollowedScanLimits.retryCooldown]
 * after a failed scan unless [force] is true.
 */
class FollowedPlaceIndex(
    private val reader: suspend () -> FollowedPlaceReader,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: Clock = Clock.System,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val limits: FollowedScanLimits = FollowedScanLimits(),
    private val knownPoint: (suspend (String) -> KnownPlacePoint?)? = null,
    private val offlineMode: () -> Boolean = { OfflineMode.on },
) : FollowedPlaceSource {
    private val lock = Mutex()
    private var activeViewer: String? = null
    private var cached: CachedScan? = null
    private var inFlight: InFlightScan? = null
    private var lastFailedAtMs: Long? = null
    private var rotation = 0

    private data class ScanAttempt(
        val scan: CachedScan?,
        val nextRotation: Int?,
    )

    private data class CachedScan(
        val viewer: String,
        val readAtMs: Long,
        val scans: Map<String, FollowedUserScan>,
        val tagCursors: Map<String, String?>,
        val reader: FollowedPlaceReader,
    )

    private class InFlightScan(
        val viewer: String,
        val job: Deferred<CachedScan?>,
    )

    override suspend fun socialOf(
        links: List<String>,
        viewer: String,
        force: Boolean,
    ): SourceAnswer<FollowedPlaceSocial> {
        val scan = ensureScan(viewer, force) ?: return SourceAnswer.Unreachable
        val normalizedLinks =
            links
                .map { link -> scan.reader.normalizeUri(link) }
                .filter { it.isNotEmpty() }
                .toSet()
        if (normalizedLinks.isEmpty()) {
            return SourceAnswer.Answered(
                FollowedPlaceSocial(PlaceSocial(emptyList(), emptyList(), 0, 0), emptyList(), emptyMap()),
                "homeservers",
            )
        }

        val taggersByLabel = linkedMapOf<String, MutableList<String>>()
        val posts = mutableListOf<PlacePost>()
        val people = linkedMapOf<String, PlacePerson>()

        for ((user, userScan) in scan.scans) {
            var matched = false
            for (tag in userScan.tags) {
                if (tag.place in normalizedLinks) {
                    taggersByLabel.getOrPut(tag.label) { mutableListOf() }.add(user)
                    matched = true
                }
            }
            for (post in userScan.posts) {
                if (post.place in normalizedLinks) {
                    posts +=
                        PlacePost(
                            uri = post.uri,
                            author = user,
                            kind = post.kind,
                            content = post.content,
                            indexedAt = post.createdAtMs,
                            images = emptyList(),
                        )
                    matched = true
                }
            }
            if (matched) {
                people[user] = PlacePerson(id = user, name = userScan.name, avatarUrl = null, followed = true)
            }
        }

        val tags =
            taggersByLabel
                .map { (label, taggers) ->
                    val distinct = taggers.distinct()
                    PlaceTag(
                        label = label,
                        count = distinct.size,
                        taggers = distinct,
                        mine = viewer in distinct,
                    )
                }.sortedByDescending { it.count }

        val sortedPosts = posts.distinctBy { it.uri }.sortedByDescending { it.indexedAt }
        val social =
            PlaceSocial(
                tags = tags,
                resourceIds = emptyList(),
                replyCount = sortedPosts.size,
                embedCount = 0,
            )
        return SourceAnswer.Answered(FollowedPlaceSocial(social, sortedPosts, people), "homeservers")
    }

    override suspend fun confirmationsOf(
        postUris: Set<String>,
        viewer: String,
        force: Boolean,
    ): SourceAnswer<FollowedConfirmations> {
        val canonicalUris =
            postUris
                .asSequence()
                .map(::canonicalConfirmPostUri)
                .filter(::isMapsTypedPostUri)
                .toSet()
        if (canonicalUris.isEmpty()) {
            return SourceAnswer.Answered(FollowedConfirmations(emptyMap(), emptyMap()), "homeservers")
        }
        val scan = ensureScan(viewer, force) ?: return SourceAnswer.Unreachable
        val byPostAndLabel = linkedMapOf<String, LinkedHashMap<String, MutableList<String>>>()
        val people = linkedMapOf<String, PlacePerson>()

        for ((user, userScan) in scan.scans) {
            var matched = false
            for (tag in userScan.postTags) {
                val uri = canonicalConfirmPostUri(tag.place)
                if (uri in canonicalUris && isConfirmTagLabel(tag.label)) {
                    byPostAndLabel
                        .getOrPut(uri) { linkedMapOf() }
                        .getOrPut(tag.label) { mutableListOf() }
                        .add(user)
                    matched = true
                }
            }
            if (matched) {
                people[user] = PlacePerson(id = user, name = userScan.name, avatarUrl = null, followed = true)
            }
        }
        val byPost =
            byPostAndLabel.mapValues { (_, byLabel) ->
                byLabel.map { (label, taggers) ->
                    val distinct = taggers.distinct()
                    ViewTag(
                        label = label,
                        taggers = distinct,
                        count = distinct.size,
                        tagUri = null,
                    )
                }
            }
        return SourceAnswer.Answered(FollowedConfirmations(byPost, people), "homeservers")
    }

    override suspend fun placesIn(
        area: GeoBox,
        viewer: String,
        force: Boolean,
    ): SourceAnswer<List<MapPlace>> {
        val scan = ensureScan(viewer, force) ?: return SourceAnswer.Unreachable
        val uris = linkedSetOf<String>()
        for (userScan in scan.scans.values) {
            userScan.tags.forEach { uris += it.place }
            userScan.posts.forEach { uris += it.place }
        }
        val places = mutableListOf<MapPlace>()
        for (uri in uris) {
            val geo = parseGeoInput(uri) as? GeoInput.Point
            val known =
                if (geo != null) {
                    KnownPlacePoint(geo.point, name = geo.label)
                } else {
                    knownPoint?.let { lookup -> withContext(io) { lookup(uri) } }
                }
            if (known != null && area.contains(known.point)) {
                places +=
                    MapPlace(
                        uri = uri,
                        name = known.name,
                        lat = known.point.lat,
                        lon = known.point.lon,
                        type = known.type,
                        category = known.category,
                    )
            }
        }
        return SourceAnswer.Answered(places, "homeservers")
    }

    private suspend fun ensureScan(
        viewer: String,
        force: Boolean,
    ): CachedScan? {
        val running: Deferred<CachedScan?> =
            lock.withLock {
                val nowMs = clock.now().toEpochMilliseconds()
                if (activeViewer != null && activeViewer != viewer) {
                    cached = null
                    lastFailedAtMs = null
                    rotation = 0
                }
                activeViewer = viewer
                val current = cached?.takeIf { it.viewer == viewer }
                if (!force && current != null && nowMs - current.readAtMs < limits.staleAfter.inWholeMilliseconds) {
                    return current
                }
                if (offlineMode()) {
                    return current
                }
                val failedAt = lastFailedAtMs
                if (!force && failedAt != null && nowMs - failedAt < limits.retryCooldown.inWholeMilliseconds) {
                    return current
                }
                val active = inFlight?.takeIf { it.viewer == viewer && it.job.isActive }
                if (active != null) {
                    active.job
                } else {
                    val startRotation = rotation
                    val job =
                        scope.async {
                            runSharedScan(viewer, current, startRotation)
                        }
                    inFlight = InFlightScan(viewer, job)
                    job
                }
            }
        return running.await()
    }

    private suspend fun runSharedScan(
        viewer: String,
        previous: CachedScan?,
        startRotation: Int,
    ): CachedScan? {
        val scanTimeMs = clock.now().toEpochMilliseconds()
        var recorded = false
        try {
            val attempt = scanFromHomeservers(viewer, scanTimeMs, previous, startRotation)
            return lock.withLock {
                if (inFlight?.viewer == viewer) {
                    inFlight = null
                }
                recorded = true
                if (activeViewer != null && activeViewer != viewer) {
                    return@withLock previous
                }
                attempt.nextRotation?.let { rotation = it }
                val outcome = attempt.scan
                if (outcome != null) {
                    cached = outcome
                    lastFailedAtMs = null
                    outcome
                } else {
                    lastFailedAtMs = clock.now().toEpochMilliseconds()
                    // Keep the previous scan's original readAtMs so failed refreshes never extend freshness.
                    previous
                }
            }
        } finally {
            if (!recorded) {
                withContext(NonCancellable) {
                    lock.withLock {
                        if (inFlight?.viewer == viewer) {
                            inFlight = null
                        }
                    }
                }
            }
        }
    }

    private suspend fun scanFromHomeservers(
        viewer: String,
        nowMs: Long,
        previous: CachedScan?,
        startRotation: Int,
    ): ScanAttempt =
        withContext(io) {
            val activeReader =
                try {
                    reader()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: CoreFailure) {
                    return@withContext ScanAttempt(null, null)
                }

            var allFollows: List<String>? = null
            val results = linkedMapOf<String, FollowedUserScan>()
            val cursors = linkedMapOf<String, String?>()
            var anyReached = false
            var start = 0
            var asked = 0
            val scanLock = Mutex()
            withTimeoutOrNull(limits.budget) {
                val list =
                    try {
                        activeReader.follows()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: CoreFailure) {
                        return@withTimeoutOrNull
                    }
                allFollows = list
                if (list.isEmpty()) return@withTimeoutOrNull

                start = startRotation % list.size
                val ordered = list.drop(start) + list.take(start)
                val batch = ordered.take(limits.maxFollowed)
                previous?.scans?.let { prev ->
                    prev.filterKeys { it in list }.forEach { (k, v) -> results[k] = v }
                }
                previous?.tagCursors?.let { prev ->
                    prev.filterKeys { it in list }.forEach { (k, v) -> cursors[k] = v }
                }
                var nextIndex = 0
                val workers = minOf(limits.parallel.coerceAtLeast(1), batch.size)
                coroutineScope {
                    repeat(workers) {
                        launch {
                            while (true) {
                                val next =
                                    scanLock.withLock {
                                        if (nextIndex >= batch.size) {
                                            null
                                        } else {
                                            val u = batch[nextIndex++]
                                            asked += 1
                                            u to cursors[u]
                                        }
                                    } ?: break
                                val (user, startCursor) = next
                                val userScan =
                                    withTimeoutOrNull(limits.perUserTimeout) {
                                        try {
                                            activeReader.scanUser(
                                                user = user,
                                                maxTags = limits.maxTagsPerUser,
                                                tagsCursor = startCursor,
                                                maxPosts = limits.maxPostsPerUser,
                                                budgetMs = limits.coreUserBudget.inWholeMilliseconds.toInt(),
                                            )
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: CoreFailure) {
                                            null
                                        }
                                    }
                                if (userScan != null) {
                                    scanLock.withLock {
                                        results[user] = mergeUserScan(results[user], userScan, startCursor)
                                        cursors[user] = userScan.tagsNextCursor
                                        anyReached = true
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val resolvedFollows = allFollows ?: return@withContext ScanAttempt(null, null)
            if (resolvedFollows.isEmpty()) {
                return@withContext ScanAttempt(CachedScan(viewer, nowMs, emptyMap(), emptyMap(), activeReader), 0)
            }
            val nextRotation = (start + asked) % resolvedFollows.size
            if (!anyReached) {
                return@withContext ScanAttempt(null, nextRotation)
            }
            ScanAttempt(CachedScan(viewer, nowMs, results, cursors, activeReader), nextRotation)
        }

    private fun mergeUserScan(
        previous: FollowedUserScan?,
        incoming: FollowedUserScan,
        startCursor: String?,
    ): FollowedUserScan {
        if (previous == null) return incoming
        // Replace tags only when the full folder was read cleanly from start to end; cut-off or paged reads merge.
        val fullTagsRead = incoming.tagsComplete && startCursor == null && incoming.tagsNextCursor == null
        val mergedTags =
            if (fullTagsRead) {
                incoming.tags.distinctBy { it.place to it.label }
            } else {
                (previous.tags + incoming.tags).distinctBy { it.place to it.label }
            }
        val mergedPostTags =
            if (fullTagsRead) {
                incoming.postTags.distinctBy { it.place to it.label }
            } else {
                (previous.postTags + incoming.postTags).distinctBy { it.place to it.label }
            }
        // Replace posts inside the range read when the range completed cleanly:
        // - folder ended -> replace all (deleted posts gone);
        // - range completed with older folders beyond postsOldestMs -> replace >= postsOldestMs, keep < postsOldestMs;
        // - cut-off / failed posts read -> add only, never drop existing posts.
        val mergedPosts =
            when {
                !incoming.postsRangeComplete -> {
                    (incoming.posts + previous.posts)
                        .distinctBy { it.uri }
                        .sortedByDescending { it.createdAtMs }
                }

                incoming.postsFolderEnded -> {
                    incoming.posts.distinctBy { it.uri }.sortedByDescending { it.createdAtMs }
                }

                incoming.postsOldestMs != null -> {
                    val older = previous.posts.filter { it.createdAtMs < incoming.postsOldestMs }
                    (incoming.posts + older)
                        .distinctBy { it.uri }
                        .sortedByDescending { it.createdAtMs }
                }

                else -> {
                    (incoming.posts + previous.posts)
                        .distinctBy { it.uri }
                        .sortedByDescending { it.createdAtMs }
                }
            }
        return incoming.copy(
            name = incoming.name ?: previous.name,
            tags = mergedTags,
            posts = mergedPosts,
            postTags = mergedPostTags,
        )
    }
}
