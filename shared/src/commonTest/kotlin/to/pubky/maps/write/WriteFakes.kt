package to.pubky.maps.write

import kotlinx.coroutines.CompletableDeferred
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.links.GeoPoint

/** A [PubkyWrites] that records what it was asked and answers as the test says. */
class FakePubkyWrites : PubkyWrites {
    /** Every call, as `name(arguments)`. */
    val calls = mutableListOf<String>()

    /** Failures for the next calls, in order; a null entry lets that call through. */
    val failures = ArrayDeque<Throwable?>()

    /** When set, every call waits for it (a slow homeserver). */
    var gate: CompletableDeferred<Unit>? = null

    val photos = mutableListOf<ByteArray>()

    /** Objects built, as `kind(arguments)`: what the core's builders were asked for. */
    val builds = mutableListOf<String>()

    /** When set, reading the lists waits for it. */
    var listGate: CompletableDeferred<Unit>? = null

    /** Called as a read of the public or the private lists ([lists]) returns. */
    var listsRead: (private: Boolean) -> Unit = {}

    /** Thrown when the private lists are read (a homeserver refusing /priv). */
    var privateListsFailure: Throwable? = null
    var scans: Map<Boolean, ListScan> =
        mapOf(
            true to ListScan(emptyList(), emptyList()),
            false to ListScan(emptyList(), emptyList()),
        )
    val skipped = mutableListOf<List<String>>()
    override var maxPhotoAttachments: Int = 10
    private var posts = 0

    private suspend fun call(name: String) {
        calls += name
        gate?.await()
        failures.removeFirstOrNull()?.let { throw it }
    }

    override suspend fun tag(
        place: String,
        label: String,
    ): CachedTag {
        call("tag($place, $label)")
        return CachedTag("/pub/social/v1/tags/${normalize(place).hashCode()}-$label.json", normalize(place), label, 1)
    }

    override suspend fun untag(
        place: String,
        label: String,
    ) = call("untag($place, $label)")

    override fun buildPost(
        author: String,
        place: String,
        text: String,
    ): BuiltWrite {
        builds += "post($place, $text)"
        val id = "P${++posts}"
        return BuiltWrite(
            "/pub/social/v1/posts/$id/$id.json",
            "pubky://$author/pub/social/v1/posts/$id",
            """{"kind":"note","parent":"$place"}""",
        )
    }

    override fun buildPhotos(
        author: String,
        place: String,
        photos: List<PhotoAttachmentInput>,
        caption: String?,
    ): BuiltPhotoSet {
        if (photos.size > maxPhotoAttachments) {
            throw to.pubky.maps.account.CoreFailure
                .Other("attachments: at most $maxPhotoAttachments")
        }
        val summary = photos.joinToString(";") { "${it.mimeType}:${it.alt}" }
        builds += "photos($place, $summary, $caption)"
        val id = "I${++posts}"
        val filePaths =
            photos.mapIndexed { index, item ->
                "/pub/social/v1/files/F${item.image.size}-$index.jpg"
            }
        return BuiltPhotoSet(
            filePaths = filePaths,
            post =
                BuiltWrite(
                    "/pub/social/v1/posts/$id/$id.json",
                    "pubky://$author/pub/social/v1/posts/$id",
                    """{"kind":"image","files":${filePaths.size},"caption":"$caption"}""",
                ),
        )
    }

    override fun buildCoverFile(
        author: String,
        image: ByteArray,
        mimeType: String,
        private: Boolean,
    ): BuiltCoverFile {
        builds += "cover(${image.size}, $mimeType, private=$private)"
        val id = "C${image.size}"
        val path = if (private) "/priv/pubky.maps/covers/$id.jpg" else "/pub/social/v1/files/$id.jpg"
        return BuiltCoverFile(
            path = path,
            uri = "pubky://$author$path",
        )
    }

    var readableFiles: Map<String, ByteArray> = emptyMap()
    val readFileFailures = ArrayDeque<Throwable?>()
    val deleteFileFailures = ArrayDeque<Throwable?>()

    override suspend fun readFile(uri: String): ByteArray? {
        call("readFile($uri)")
        readFileFailures.removeFirstOrNull()?.let { throw it }
        return readableFiles[uri]
    }

    override suspend fun deleteFile(uri: String) {
        call("deleteFile($uri)")
        deleteFileFailures.removeFirstOrNull()?.let { throw it }
    }

    override fun buildList(
        author: String,
        name: String,
        description: String?,
        places: List<String>,
        private: Boolean,
    ): BuiltWrite {
        if (name.length > 100) {
            throw to.pubky.maps.account.CoreFailure
                .Other("name: at most 100 characters")
        }
        builds += "list($name, $places, private=$private" + (description?.let { ", description=$it" } ?: "") + ")"
        val root = if (private) "priv" else "pub"
        return BuiltWrite("/$root/social/v1/posts/L$name/L$name.json", "pubky://$author/$root/social/v1/posts/L$name", "{}")
    }

    override fun buildTypedPost(
        author: String,
        place: String,
        draft: TypedDraft,
    ): BuiltWrite {
        builds += "typed($place, $draft)"
        val id = "T${++posts}"
        val dir = if (draft is TypedDraft.Rating) "/pub/social/v1/posts/" else "/pub/maps/v1/posts/"
        return BuiltWrite(
            "$dir$id/$id.json",
            "pubky://$author$dir$id",
            """{"kind":"${draft.kind.key}","parent":"$place"}""",
        )
    }

    override suspend fun putTypedPost(
        path: String,
        json: String,
    ) = call("putTyped($path)")

    override suspend fun deleteTypedPost(uri: String) = call("deleteTyped($uri)")

    override suspend fun put(
        path: String,
        json: String,
    ) = call("put($path)")

    override suspend fun putFile(
        path: String,
        bytes: ByteArray,
    ) {
        call("putFile($path)")
        photos += bytes
    }

    override suspend fun editList(
        listUri: String,
        place: String,
        remove: Boolean,
    ): OwnList {
        call("editList($listUri, $place, remove=$remove)")
        val list = scans.values.flatMap { it.lists }.first { it.uri == listUri }
        val norm = normalize(place)
        val items = if (remove) list.items.filterNot { normalize(it) == norm } else (list.items + norm).distinct()
        val notes = if (remove) list.notes - norm else list.notes
        val updated = list.copy(items = items, notes = notes)
        scans =
            scans.mapValues { (_, scan) ->
                scan.copy(lists = scan.lists.map { if (it.uri == listUri) updated else it })
            }
        return updated
    }

    override suspend fun reviseList(
        listUri: String,
        revision: CollectionRevision,
    ): OwnList {
        call(
            "reviseList($listUri, name=${revision.name}, setDesc=${revision.setDescription}, " +
                "setCover=${revision.setCoverImage}, cover=${revision.coverImage}, " +
                "order=${revision.order}, notes=${revision.notes})",
        )
        val list = scans.values.flatMap { it.lists }.first { it.uri == listUri }
        val updated = list.withRevision(revision, ::normalize)
        scans =
            scans.mapValues { (_, scan) ->
                scan.copy(lists = scan.lists.map { if (it.uri == listUri) updated else it })
            }
        return updated
    }

    override suspend fun editListMany(
        listUri: String,
        places: List<String>,
        remove: Boolean,
    ): OwnList {
        call("editListMany($listUri, count=${places.size}, remove=$remove)")
        val list = scans.values.flatMap { it.lists }.first { it.uri == listUri }
        val normalized = places.map(::normalize)
        val targetSet = normalized.toSet()
        val items =
            if (remove) {
                list.items.filterNot { normalize(it) in targetSet }
            } else {
                val existing = list.items.map(::normalize).toSet()
                val toAdd = normalized.distinct().filter { it !in existing }
                val room = (OwnList.MAX_LIST_ITEMS - list.items.size - list.otherItems).coerceAtLeast(0)
                if (toAdd.size > room) throw CoreFailure.Other("a collection holds at most ${OwnList.MAX_LIST_ITEMS} places")
                (list.items + toAdd).distinct()
            }
        val notes = if (remove) list.notes.filterKeys { normalize(it) !in targetSet } else list.notes
        val updated = list.copy(items = items, notes = notes)
        scans =
            scans.mapValues { (_, scan) ->
                scan.copy(lists = scan.lists.map { if (it.uri == listUri) updated else it })
            }
        return updated
    }

    override suspend fun deleteList(listUri: String) {
        call("deleteList($listUri)")
        scans = scans.mapValues { (_, scan) -> scan.copy(lists = scan.lists.filterNot { it.uri == listUri }) }
    }

    override suspend fun editPost(
        postUri: String,
        text: String,
        keepAttachments: List<EditPostAttachment>?,
        addPhotos: List<PhotoAttachmentInput>,
        baseAttachments: List<String>?,
    ): CachedOwnPost {
        call("editPost($postUri, text=$text, keep=${keepAttachments?.size}, add=${addPhotos.size})")
        val existing = scans[false]?.posts?.firstOrNull { it.uri == postUri }
        val author =
            postUri
                .removePrefix("pubky://")
                .substringBefore('/', "")
                .ifEmpty { "author" }
        val addedUris =
            addPhotos.mapIndexed { index, item ->
                "pubky://$author/pub/social/v1/files/F${item.image.size}-$index.jpg"
            }
        val existingAttachments = existing?.attachments.orEmpty()
        val existingAlts = existing?.attachmentAlts.orEmpty()
        val concurrentExtras =
            if (keepAttachments != null && baseAttachments != null) {
                val baseSet = baseAttachments.toSet()
                val keepSet = keepAttachments.map { it.fileUri }.toSet()
                val addedSet = addedUris.toSet()
                existingAttachments.mapIndexedNotNull { index, uri ->
                    if (uri !in baseSet && uri !in keepSet && uri !in addedSet) {
                        uri to existingAlts.getOrNull(index)
                    } else {
                        null
                    }
                }
            } else {
                emptyList()
            }
        val nextAttachments =
            when {
                keepAttachments != null -> keepAttachments.map { it.fileUri } + concurrentExtras.map { it.first } + addedUris
                else -> existingAttachments + addedUris.filterNot { it in existingAttachments }
            }
        val nextAlts =
            when {
                keepAttachments != null -> {
                    keepAttachments.map { it.alt } + concurrentExtras.map { it.second } + addPhotos.map { it.alt }
                }

                else -> {
                    val newIndices = addedUris.indices.filter { index -> addedUris[index] !in existingAttachments }
                    existingAlts + newIndices.map { addPhotos[it].alt }
                }
            }
        val updated =
            CachedOwnPost(
                uri = postUri,
                place = existing?.place ?: "",
                kind = existing?.kind ?: if (nextAttachments.isNotEmpty()) "image" else "note",
                text = frozenTrim(text),
                at = existing?.at ?: 0L,
                attachments = nextAttachments,
                attachmentAlts = nextAlts,
            )
        scans =
            scans.mapValues { (isPrivate, scan) ->
                if (isPrivate) {
                    scan
                } else {
                    scan.copy(posts = scan.posts.map { if (it.uri == postUri) updated else it })
                }
            }
        return updated
    }

    override suspend fun deletePost(uri: String) {
        call("deletePost($uri)")
        scans =
            scans.mapValues { (isPrivate, scan) ->
                if (isPrivate) {
                    scan
                } else {
                    scan.copy(posts = scan.posts.filterNot { it.uri == uri })
                }
            }
    }

    override suspend fun lists(
        private: Boolean,
        skip: List<String>,
    ): ListScan {
        call("lists(private=$private)")
        listGate?.await()
        if (private) privateListsFailure?.let { throw it }
        skipped += skip
        listsRead(private)
        return scans.getValue(private)
    }

    override suspend fun save(place: String): CachedBookmark {
        call("save($place)")
        return CachedBookmark("/priv/social/v1/bookmarks/${normalize(place).hashCode()}.json", normalize(place))
    }

    override suspend fun unsave(place: String) = call("unsave($place)")

    /** Like the core: osm.org links become www.openstreetmap.org links. */
    override fun normalize(place: String): String = place.replace("https://osm.org/", "https://www.openstreetmap.org/")
}

open class MemoryWriteStore : WriteStore {
    val outbox = mutableListOf<QueuedOp>()
    private var seq = 0L
    var stored = listOf<OwnList>()
    var storedPosts = listOf<CachedOwnPost>()
    val storedRatings = mutableListOf<OwnTypedPost>()
    val others = mutableMapOf<Boolean, MutableSet<String>>()
    val names = mutableMapOf<String, String>()
    val placePoints = mutableMapOf<String, GeoPoint>()
    val placeSummaries = mutableMapOf<String, KeptSummary>()

    override fun queue(): List<QueuedOp> = outbox.toList()

    override fun enqueue(op: WriteOp): QueuedOp = QueuedOp(++seq, op).also { outbox += it }

    override fun remove(seq: Long) {
        outbox.removeAll { it.seq == seq }
    }

    override fun lists(): List<OwnList> = stored

    override fun replaceLists(
        private: Boolean,
        lists: List<OwnList>,
    ) {
        stored = stored.filterNot { (it.kept == Kept.Private) == private } + lists
    }

    override fun putList(list: OwnList) {
        stored = stored.filterNot { it.uri == list.uri } + list
    }

    override fun deleteList(uri: String) {
        stored = stored.filterNot { it.uri == uri }
    }

    override fun posts(): List<CachedOwnPost> = storedPosts

    override fun replacePosts(posts: List<CachedOwnPost>) {
        storedPosts = posts
    }

    override fun putPost(post: CachedOwnPost) {
        storedPosts = listOf(post) + storedPosts.filterNot { it.uri == post.uri }
    }

    override fun deletePost(uri: String) {
        storedPosts = storedPosts.filterNot { it.uri == uri }
    }

    override fun otherPosts(private: Boolean): List<String> = others[private].orEmpty().toList()

    override fun addOtherPosts(
        private: Boolean,
        ids: List<String>,
    ) {
        others.getOrPut(private) { mutableSetOf() } += ids
    }

    override fun labels(): Map<String, String> = names.toMap()

    override fun putLabel(
        place: String,
        name: String,
    ) {
        names[place] = name
    }

    override fun points(): Map<String, GeoPoint> = placePoints.toMap()

    override fun putPoint(
        place: String,
        point: GeoPoint,
    ) {
        placePoints[place] = point
    }

    override fun summaries(): Map<String, KeptSummary> = placeSummaries.toMap()

    override fun putSummary(
        place: String,
        summary: KeptSummary,
    ) {
        placeSummaries[place] = summary
    }

    /** When a card read answered each place with no name. */
    val nameless = mutableMapOf<String, Long>()

    /** Reading and writing [nameless] fail as a full or broken disk does. */
    var namelessFails = false
    var privateRoutesKnown = false

    override fun hasPrivateRoutes(): Boolean = privateRoutesKnown

    override fun setHasPrivateRoutes(has: Boolean) {
        privateRoutesKnown = has
    }

    var privateRoutesCheck = false

    override fun privateRoutesCheckDue(): Boolean = privateRoutesCheck

    override fun setPrivateRoutesCheckDue(due: Boolean) {
        privateRoutesCheck = due
    }

    override fun namelessPlaces(
        since: Long,
        until: Long,
    ): Set<String> {
        check(!namelessFails) { "disk I/O error" }
        nameless.values.removeAll { it < since || it > until }
        return nameless.keys.toSet()
    }

    override fun putNamelessPlaces(
        places: Set<String>,
        answeredAt: Long,
    ) {
        check(!namelessFails) { "disk I/O error" }
        places.forEach { nameless[it] = answeredAt }
    }

    override fun forgetNamelessPlaces() {
        check(!namelessFails) { "disk I/O error" }
        nameless.clear()
    }

    override fun ratings(): List<OwnTypedPost> = storedRatings.toList()

    override fun replaceRatings(ratings: List<OwnTypedPost>) {
        storedRatings.clear()
        storedRatings += ratings
    }

    override fun putRating(rating: OwnTypedPost) {
        val uri = rating.uri ?: return
        storedRatings.removeAll { it.uri == uri }
        storedRatings += rating
    }

    override fun deleteRating(uri: String) {
        storedRatings.removeAll { it.uri == uri }
    }

    val coverDeletes = mutableSetOf<String>()

    override fun pendingCoverDeletes(): Set<String> = coverDeletes.toSet()

    override fun putPendingCoverDelete(uri: String) {
        coverDeletes += uri
    }

    override fun deletePendingCoverDelete(uri: String) {
        coverDeletes -= uri
    }
}

class MemoryPhoneStore : PhoneStore {
    var data = PhoneData()
    val flags = mutableSetOf<String>()

    override fun read(): PhoneData = data

    override fun save(saved: PhoneSaved) {
        data = data.copy(saved = data.saved.filterNot { it.place == saved.place } + saved)
    }

    override fun unsave(place: String) {
        data = data.copy(saved = data.saved.filterNot { it.place == place })
    }

    override fun putList(list: OwnList) {
        data = data.copy(lists = data.lists.filterNot { it.uri == list.uri } + list)
    }

    override fun deleteList(uri: String) {
        data = data.copy(lists = data.lists.filterNot { it.uri == uri })
    }

    override fun putPointPlace(place: String) {
        data = data.copy(pointPlaces = data.pointPlaces + place)
    }

    override fun deletePointPlace(place: String) {
        data = data.copy(pointPlaces = data.pointPlaces - place)
    }

    override fun flag(name: String): Boolean = name in flags

    override fun setFlag(name: String) {
        flags += name
    }

    override fun putHiddenOverture(ovId: String) {
        data = data.copy(hiddenOverture = data.hiddenOverture + ovId)
    }

    override fun deleteHiddenOverture(ovId: String) {
        data = data.copy(hiddenOverture = data.hiddenOverture - ovId)
    }
}

class MemoryOutboxFiles : OutboxFiles {
    val files = mutableMapOf<String, ByteArray>()
    private var n = 0

    override fun write(bytes: ByteArray): String = "/outbox/${++n}.photo".also { files[it] = bytes }

    override fun read(path: String): ByteArray? = files[path]

    override fun delete(path: String) {
        files.remove(path)
    }

    override fun deleteAllBut(keep: Set<String>) {
        files.keys.retainAll(keep)
    }
}

/** A [WebPagePlaces] that takes no link for a web page: no collection item is checked. */
object NoWebPages : WebPagePlaces {
    override fun needsCard(target: String): Boolean = false

    override suspend fun known(uri: String): PageAnswer? = null

    override suspend fun forget() {}

    override suspend fun askAgain() {}

    override suspend fun isPlace(uri: String): Boolean? = null

    override suspend fun save() {}
}
