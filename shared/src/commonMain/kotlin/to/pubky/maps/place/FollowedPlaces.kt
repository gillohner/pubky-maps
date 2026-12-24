package to.pubky.maps.place

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
import kotlin.time.Clock
import kotlin.time.Duration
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

/** Bounded scan of one followed user's public place tags, posts, and profile name. */
data class FollowedUserScan(
    val user: String,
    val name: String?,
    val tags: List<FollowedTagItem>,
    val posts: List<FollowedPostItem>,
)

/** Direct Pubky SDK reader for the people the signed-in user follows. */
interface FollowedPlaceReader {
    suspend fun follows(): List<String>

    suspend fun scanUser(
        user: String,
        maxTags: Int,
        maxPosts: Int,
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

/**
 * Fallback source that reads public tags and posts directly from the homeservers of people the
 * signed-in user follows when Pinakes and/or Nexus cannot be reached.
 */
interface FollowedPlaceSource {
    suspend fun socialOf(
        links: List<String>,
        viewer: String,
    ): SourceAnswer<FollowedPlaceSocial>

    suspend fun placesIn(
        area: GeoBox,
        viewer: String,
    ): SourceAnswer<List<MapPlace>>
}

/** Bounds for direct followed-homeserver scans so fallback stays fast and finite. */
data class FollowedScanLimits(
    val maxFollowed: Int = 30,
    val maxTagsPerUser: Int = 100,
    val maxPostsPerUser: Int = 30,
    val parallel: Int = 4,
    val budget: Duration = 12.seconds,
    val staleAfter: Duration = 15.minutes,
)

/**
 * Bounded, cached direct homeserver reader for the places tagged or posted about by people the
 * signed-in user follows. Only scans on demand when Pinakes or Nexus is unreachable.
 */
class FollowedPlaceIndex(
    private val reader: suspend () -> FollowedPlaceReader,
    private val clock: Clock = Clock.System,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val limits: FollowedScanLimits = FollowedScanLimits(),
    private val knownPoint: (suspend (String) -> KnownPlacePoint?)? = null,
    private val offlineMode: () -> Boolean = { OfflineMode.on },
) : FollowedPlaceSource {
    private val lock = Mutex()
    private var cached: CachedScan? = null
    private var rotation = 0

    private data class CachedScan(
        val viewer: String,
        val readAtMs: Long,
        val scans: Map<String, FollowedUserScan>,
        val reader: FollowedPlaceReader,
    )

    override suspend fun socialOf(
        links: List<String>,
        viewer: String,
    ): SourceAnswer<FollowedPlaceSocial> {
        val scan = ensureScan(viewer) ?: return SourceAnswer.Unreachable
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

    override suspend fun placesIn(
        area: GeoBox,
        viewer: String,
    ): SourceAnswer<List<MapPlace>> {
        val scan = ensureScan(viewer) ?: return SourceAnswer.Unreachable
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

    private suspend fun ensureScan(viewer: String): CachedScan? =
        lock.withLock {
            val nowMs = clock.now().toEpochMilliseconds()
            val existing = cached
            if (existing != null) {
                if (existing.viewer != viewer) {
                    cached = null
                    rotation = 0
                } else if (nowMs - existing.readAtMs < limits.staleAfter.inWholeMilliseconds) {
                    return@withLock existing
                }
            }
            if (offlineMode()) {
                return@withLock existing?.takeIf { it.viewer == viewer }
            }
            val refreshed = scanFromHomeservers(viewer, nowMs, existing?.takeIf { it.viewer == viewer })
            if (refreshed != null) {
                cached = refreshed
                return@withLock refreshed
            }
            return@withLock existing?.takeIf { it.viewer == viewer }
        }

    private suspend fun scanFromHomeservers(
        viewer: String,
        nowMs: Long,
        previous: CachedScan?,
    ): CachedScan? =
        withContext(io) {
            val activeReader =
                try {
                    reader()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: CoreFailure) {
                    return@withContext null
                }

            var allFollows: List<String>? = null
            val results = linkedMapOf<String, FollowedUserScan>()
            var anyReached = false
            var start = 0
            var asked = 0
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

                start = rotation % list.size
                val ordered = list.drop(start) + list.take(start)
                val batch = ordered.take(limits.maxFollowed)
                previous?.scans?.let { prev ->
                    prev.filterKeys { it in list }.forEach { (k, v) -> results[k] = v }
                }
                for (chunk in batch.chunked(limits.parallel)) {
                    val answers =
                        coroutineScope {
                            chunk
                                .map { user ->
                                    async {
                                        user to
                                            try {
                                                activeReader.scanUser(user, limits.maxTagsPerUser, limits.maxPostsPerUser)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: CoreFailure) {
                                                null
                                            }
                                    }
                                }.awaitAll()
                        }
                    asked += chunk.size
                    for ((user, userScan) in answers) {
                        if (userScan != null) {
                            results[user] = userScan
                            anyReached = true
                        }
                    }
                }
            }

            val resolvedFollows = allFollows ?: return@withContext null
            if (resolvedFollows.isEmpty()) {
                return@withContext CachedScan(viewer, nowMs, emptyMap(), activeReader)
            }
            rotation = (start + asked) % resolvedFollows.size
            if (!anyReached && previous == null) {
                return@withContext null
            }
            CachedScan(viewer, nowMs, results, activeReader)
        }
}
