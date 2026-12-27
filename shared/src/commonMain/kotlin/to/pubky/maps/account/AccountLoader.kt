package to.pubky.maps.account

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.typed.canonicalConfirmPostUri
import to.pubky.maps.typed.isConfirmTagLabel
import to.pubky.maps.typed.isMapsTypedPostUri

/** The profile, where Pubky social specs v1 keeps it, then where older apps did. */
internal val PROFILE_PATHS = listOf("/pub/social/v1/profile.json", "/pub/pubky.app/profile.json")

internal const val TAGS_DIR = "/pub/social/v1/tags/"

/** Maximum byte size accepted for a user profile JSON fetched from a homeserver. */
internal const val MAX_PROFILE_BYTES = 256 * 1024

/** At most this many saved places are read (a page holds 100). */
internal const val MAX_ITEMS = 2000

/**
 * At most this many tag files are read in one refresh. A refresh reads only the files it does not know
 * from the last one, so the next refresh goes on with the files this one left; the tags folder is listed
 * up to [MAX_PAGE_READS] pages (10 000 files), the files after that are not seen.
 */
internal const val MAX_TAG_READS = 2000

/**
 * At most this many pages are asked for in one listing. A page of saved places can be empty and not be
 * the last (the core skips other apps' bookmarks), so the listing ends on a missing cursor, and this
 * bounds it against a cursor that never ends.
 */
internal const val MAX_PAGE_READS = 100

/** Tag files are read this many at a time. */
private const val PARALLEL_READS = 6

private val json = Json { ignoreUnknownKeys = true }

/** Account data and resolved profile avatar read from the user's homeserver. */
internal data class LoadedAccount(
    val account: CachedAccount,
    val avatarUrl: String?,
)

private data class ProfileMeta(
    val name: String?,
    val image: String?,
)

private val ALLOWED_AVATAR_TYPES = setOf("image/jpeg", "image/png", "image/webp")

/** Reads the signed-in user's own data from their homeserver. Throws [CoreFailure]. */
internal class AccountLoader(
    private val core: PubkyCore,
    private val avatars: AvatarStore = NoAvatarStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long,
) {
    /**
     * The user's data; its `refreshedAt` is when reading began, so a write made after that is known to be
     * newer. The tag files [known] (the data of the last refresh) holds are not read again. A refresh that
     * left listed tag files unread keeps [known]'s `refreshedAt`: a tag written since may be one of them,
     * so the writes since the last refresh still show over the data read.
     */
    suspend fun load(
        publicKey: String,
        known: CachedAccount? = null,
    ): CachedAccount = loadProfiled(publicKey, known).account

    internal suspend fun loadProfiled(
        publicKey: String,
        known: CachedAccount? = null,
    ): LoadedAccount =
        coroutineScope {
            val startedAt = now()
            val last = known?.takeIf { it.publicKey == publicKey }
            val profile = async { profileMeta(publicKey) }
            val tags = async { tags(last) }
            val bookmarks = async { bookmarks(last, startedAt) }
            val meta = profile.await()
            val avatar = resolveAvatar(publicKey, meta.image)
            val read = tags.await()
            LoadedAccount(
                account =
                    CachedAccount(
                        publicKey = publicKey,
                        name = meta.name,
                        refreshedAt = if (read.complete) startedAt else last?.refreshedAt ?: startedAt,
                        tags = read.tags,
                        bookmarks = bookmarks.await(),
                        otherTags = read.others,
                        postTags = read.postTags,
                    ),
                avatarUrl = avatar,
            )
        }

    /** The profile's name and image link, when any profile file exists. */
    private suspend fun profileMeta(publicKey: String): ProfileMeta {
        for (path in PROFILE_PATHS) {
            val bytes =
                try {
                    core.publicGetBounded("pubky://$publicKey$path", MAX_PROFILE_BYTES)
                } catch (_: CoreFailure.NotFound) {
                    continue
                } catch (_: CoreFailure.Other) {
                    continue
                }
            val obj = parseObject(bytes)
            val name =
                obj
                    ?.stringOrNull("name")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            val image =
                obj
                    ?.stringOrNull("image")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            return ProfileMeta(name = name, image = image)
        }
        return ProfileMeta(name = null, image = null)
    }

    /** Resolves [image] (`https://...` or `pubky://...` file/blob) into an avatar URI on the phone or HTTPS. */
    private suspend fun resolveAvatar(
        publicKey: String,
        image: String?,
    ): String? {
        if (image == null) {
            withContext(io) { avatars.clear() }
            return null
        }
        if (image.startsWith("https://", ignoreCase = true)) {
            withContext(io) { avatars.clear() }
            return image
        }
        if (!image.startsWith("pubky://", ignoreCase = true)) {
            withContext(io) { avatars.clear() }
            return null
        }
        return when (val fetched = fetchPubkyAvatarBytes(image)) {
            is AvatarFetch.Bytes -> {
                withContext(io) { avatars.write(publicKey, fetched.bytes) }
            }

            AvatarFetch.InvalidOrMissing -> {
                withContext(io) { avatars.clear() }
                null
            }

            AvatarFetch.NetworkError -> {
                null
            }
        }
    }

    private sealed interface AvatarFetch {
        class Bytes(
            val bytes: ByteArray,
        ) : AvatarFetch

        data object InvalidOrMissing : AvatarFetch

        data object NetworkError : AvatarFetch
    }

    private suspend fun fetchPubkyAvatarBytes(uri: String): AvatarFetch =
        try {
            val first = core.publicGetBounded(uri, MAX_AVATAR_BYTES)
            val imageBytes =
                if (first.firstNonSpace() == '{'.code.toByte()) {
                    val fileObj = parseObject(first) ?: return AvatarFetch.InvalidOrMissing
                    val rawSize = fileObj["size"]
                    val declaredSize =
                        if (rawSize != null && rawSize !is JsonNull) {
                            fileObj.longOrNull("size") ?: return AvatarFetch.InvalidOrMissing
                        } else {
                            null
                        }
                    if (declaredSize != null && declaredSize !in 1L..MAX_AVATAR_BYTES.toLong()) return AvatarFetch.InvalidOrMissing
                    val rawType = fileObj["content_type"]
                    val contentType =
                        if (rawType != null && rawType !is JsonNull) {
                            fileObj.stringOrNull("content_type")?.lowercase() ?: return AvatarFetch.InvalidOrMissing
                        } else {
                            null
                        }
                    if (contentType != null && contentType !in ALLOWED_AVATAR_TYPES) return AvatarFetch.InvalidOrMissing
                    val src =
                        fileObj
                            .stringOrNull("src")
                            ?.trim()
                            ?.takeIf { it.startsWith("pubky://", ignoreCase = true) }
                            ?: return AvatarFetch.InvalidOrMissing
                    core.publicGetBounded(src, MAX_AVATAR_BYTES)
                } else {
                    first
                }
            if (imageBytes.size in 1..MAX_AVATAR_BYTES && isSupportedImageBytes(imageBytes)) {
                AvatarFetch.Bytes(imageBytes)
            } else {
                AvatarFetch.InvalidOrMissing
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: CoreFailure.Network) {
            AvatarFetch.NetworkError
        } catch (_: CoreFailure) {
            AvatarFetch.InvalidOrMissing
        }

    /**
     * The user's tags on places, and the other files of the tags folder (see [CachedAccount.otherTags]).
     * The tags folder is shared with other apps: tags on a pubky.app post or profile are left out by the
     * core's rule ([PubkyCore.mayBeMapPlace]), as the core leaves out such bookmarks. A tag file names
     * its target only inside, so every listed file [known] does not hold is read, at most
     * [MAX_TAG_READS] of them. A known file whose target the rule now judges otherwise is read again;
     * on upgrade from v12 (`12.sqm`), `other_tag` rows pointing at `/pub/maps/v1/posts/` are cleared
     * once so confirmation tags move to `post_tag` while other labels on maps posts stay in `others`.
     * Files that hold no tag, and tags on web pages Pinakes answered no place (left out of the cached
     * tags by [withoutPagesOf], not other files: the answer can change), are read on each refresh.
     */
    private suspend fun tags(known: CachedAccount?): TagFiles {
        // Every listed file, up to MAX_PAGE_READS pages: a known file costs no read.
        val paths = pages(Int.MAX_VALUE) { core.list(TAGS_DIR, it) }.filter { it.endsWith(".json") }
        val knownTags = known?.tags?.associateBy { it.path }.orEmpty()
        val knownPostTags = known?.postTags?.associateBy { it.path }.orEmpty()
        val knownOthers = known?.otherTags.orEmpty()
        val tags = ArrayList<CachedTag>()
        val postTags = ArrayList<CachedTag>()
        val others = LinkedHashMap<String, String>()
        val unread = ArrayList<String>()
        for (path in paths) {
            val tag = knownTags[path]
            val postTag = knownPostTags[path]
            when {
                tag != null && core.mayBeMapPlace(tag.place) -> {
                    tags += tag
                }

                postTag != null && isMapsTypedPostUri(postTag.place) && isConfirmTagLabel(postTag.label) -> {
                    postTags += postTag
                }

                path in knownOthers && !core.mayBeMapPlace(knownOthers.getValue(path)) -> {
                    others[path] = knownOthers.getValue(path)
                }

                else -> {
                    unread += path
                }
            }
        }
        val permits = Semaphore(PARALLEL_READS)
        val read =
            coroutineScope {
                unread
                    .take(MAX_TAG_READS)
                    .map { path ->
                        async {
                            permits.withPermit {
                                val bytes =
                                    try {
                                        core.get(path)
                                    } catch (_: CoreFailure.NotFound) {
                                        // Listed but deleted since: nothing to keep.
                                        return@withPermit null
                                    } catch (_: CoreFailure.Other) {
                                        // Oversized or invalid file in the shared folder: skip it.
                                        return@withPermit null
                                    }
                                path to parseTag(path, bytes)
                            }
                        }
                    }.awaitAll()
                    .filterNotNull()
            }
        for ((path, tag) in read) {
            when {
                tag == null -> {}

                core.mayBeMapPlace(tag.place) -> {
                    tags += tag
                }

                isMapsTypedPostUri(tag.place) && isConfirmTagLabel(tag.label) -> {
                    postTags += tag.copy(place = canonicalConfirmPostUri(tag.place))
                }

                else -> {
                    others[path] = tag.place
                }
            }
        }
        return TagFiles(
            tags = tags.sortedWith(compareByDescending<CachedTag> { it.createdAt }.thenBy { it.path }),
            postTags = postTags.sortedWith(compareByDescending<CachedTag> { it.createdAt }.thenBy { it.path }),
            others = others,
            complete = unread.size <= MAX_TAG_READS,
        )
    }

    /** The place tags, post confirmation tags, and other tag files read, and whether every listed file was. */
    private class TagFiles(
        val tags: List<CachedTag>,
        val postTags: List<CachedTag>,
        val others: Map<String, String>,
        val complete: Boolean,
    )

    private suspend fun bookmarks(
        last: CachedAccount?,
        startedAt: Long,
    ): List<CachedBookmark> {
        val previous = last?.bookmarks?.associateBy({ it.path }, { it.savedAt }).orEmpty()
        val synced = last?.refreshedAt != null
        return pages(MAX_ITEMS) { core.listBookmarks(it) }
            .map {
                val savedAt = previous[it.path] ?: if (synced) startedAt else 0L
                CachedBookmark(path = it.path, place = it.place, savedAt = savedAt)
            }.sortedBy { it.place }
    }

    /** The items of a listing, at most [max] of them. */
    private suspend fun <T> pages(
        max: Int,
        read: suspend (cursor: String?) -> Page<T>,
    ): List<T> {
        val items = mutableListOf<T>()
        var cursor: String? = null
        var reads = 0
        do {
            val page =
                try {
                    read(cursor)
                } catch (_: CoreFailure.NotFound) {
                    // A folder nothing was ever written to does not exist on the homeserver (404).
                    break
                }
            items += page.items
            cursor = page.nextCursor
            reads++
        } while (cursor != null && items.size < max && reads < MAX_PAGE_READS)
        return items.take(max)
    }
}

/** A tag file (`{"uri", "label", "created_at"}`), or null when it is not one. */
internal fun parseTag(
    path: String,
    bytes: ByteArray,
): CachedTag? {
    val obj = parseObject(bytes) ?: return null
    val place = obj.stringOrNull("uri") ?: return null
    val label = obj.stringOrNull("label") ?: return null
    // created_at is in microseconds (specs Timestamp).
    val createdAt = obj.longOrNull("created_at") ?: 0L
    return CachedTag(path = path, place = place, label = label, createdAt = createdAt)
}

private fun JsonObject.stringOrNull(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.longOrNull(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

private fun ByteArray.firstNonSpace(): Byte? =
    firstOrNull {
        it != ' '.code.toByte() && it != '\n'.code.toByte() && it != '\r'.code.toByte() &&
            it != '\t'.code.toByte()
    }

private fun parseObject(bytes: ByteArray): JsonObject? =
    runCatching {
        json.parseToJsonElement(bytes.decodeToString()).jsonObject
    }.getOrNull()
