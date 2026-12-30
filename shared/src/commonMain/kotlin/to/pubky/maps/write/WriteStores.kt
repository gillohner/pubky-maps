package to.pubky.maps.write

import app.cash.sqldelight.db.SqlDriver
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import to.pubky.maps.cache.db.CacheDatabase
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.isRefinedStopSummary
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.write.db.PhoneDataDatabase

private val storeJson =
    Json {
        ignoreUnknownKeys = true
        classDiscriminator = "type"
    }

/**
 * The signed-in user's writes on this phone: the outbox, their lists as last read, the posts known
 * not to be lists, the names, points and summaries of places they wrote about, and the places Pinakes
 * knows no name for. It lives in the account cache's
 * database, so sign-out deletes it with the rest of the account. Calls block on disk.
 */
interface WriteStore {
    fun queue(): List<QueuedOp>

    fun enqueue(op: WriteOp): QueuedOp

    /**
     * Enqueues every op in [ops] together, or throws leaving none of them in the outbox. SQLite
     * runs all inserts in one transaction; other stores fall back to removing already-enqueued
     * items on failure.
     */
    fun enqueueAll(ops: List<WriteOp>): List<QueuedOp> {
        val added = mutableListOf<QueuedOp>()
        try {
            for (op in ops) added += enqueue(op)
            return added
        } catch (t: Throwable) {
            added.forEach { queued -> runCatching { remove(queued.seq) } }
            throw t
        }
    }

    fun remove(seq: Long)

    fun lists(): List<OwnList>

    /** Replaces every list kept under `/priv` ([private]) or `/pub` with [lists]. */
    fun replaceLists(
        private: Boolean,
        lists: List<OwnList>,
    )

    fun putList(list: OwnList)

    fun deleteList(uri: String)

    /** The user's public `note` and `image` posts about places as last read or written. */
    fun posts(): List<CachedOwnPost> = emptyList()

    /** Replaces all cached own place posts with [posts]. */
    fun replacePosts(posts: List<CachedOwnPost>) {}

    /** Inserts or updates one cached own place post. */
    fun putPost(post: CachedOwnPost) {}

    /** Removes a deleted cached own place post by [uri]. */
    fun deletePost(uri: String) {}

    fun otherPosts(private: Boolean): List<String>

    fun addOtherPosts(
        private: Boolean,
        ids: List<String>,
    )

    fun labels(): Map<String, String>

    fun putLabel(
        place: String,
        name: String,
    )

    /** Where the places the user wrote about are, by place as the core spells it. */
    fun points(): Map<String, GeoPoint>

    fun putPoint(
        place: String,
        point: GeoPoint,
    )

    /** What and where the places the user wrote about are ("Café · Napfgasse 4, 8001 Zürich"), by place as the core spells it. */
    fun summaries(): Map<String, KeptSummary>

    fun putSummary(
        place: String,
        summary: KeptSummary,
    )

    /**
     * The places a Pinakes server answered a card read for with no name, or with no point when it was
     * read for one ([unplacedPlaces]), between [since] and [until] (epoch ms); the answers outside that
     * time (older, or timed after a clock set back) are deleted first.
     */
    fun namelessPlaces(
        since: Long,
        until: Long,
    ): Set<String>

    /** Keeps that a card read for each of [places] was answered without what it was read for at [answeredAt], all in one write. */
    fun putNamelessPlaces(
        places: Set<String>,
        answeredAt: Long,
    )

    /** Forgets every no-name answer: they came from a Pinakes server list the user changed since. */
    fun forgetNamelessPlaces()

    /** The signed-in user's own social `rating` posts kept for this account. */
    fun ratings(): List<OwnTypedPost> = emptyList()

    /** Replaces the kept social `rating` posts for this account with [ratings]. */
    fun replaceRatings(ratings: List<OwnTypedPost>) {}

    /** Stores or replaces one sent social `rating` post. */
    fun putRating(rating: OwnTypedPost) {}

    /** Removes a deleted social `rating` post by [uri]. */
    fun deleteRating(uri: String) {}

    /** Cover file URIs on the homeserver scheduled for deletion once a complete scan confirms nothing uses them. */
    fun pendingCoverDeletes(): Set<String> = emptySet()

    fun putPendingCoverDelete(uri: String) {}

    fun deletePendingCoverDelete(uri: String) {}

    /** Whether this signed-in account has private `route` posts on its homeserver. */
    fun hasPrivateRoutes(): Boolean = false

    /** Stores whether this signed-in account has private `route` posts on its homeserver. */
    fun setHasPrivateRoutes(has: Boolean) {}

    /** Whether a 1-item check of the homeserver's private routes is still due (a delete left [hasPrivateRoutes] unsure). */
    fun privateRoutesCheckDue(): Boolean = false

    /** Stores whether that 1-item check is still due, so a restart with Experimental off still runs it. */
    fun setPrivateRoutesCheckDue(due: Boolean) {}
}

/**
 * A place's line as its page said it: [partial] when Pinakes could not be reached and no card was kept
 * ([to.pubky.maps.place.summaryPartial]), so a later full line replaces it ([replacedBy]).
 */
data class KeptSummary(
    val text: String,
    val partial: Boolean = false,
)

/**
 * Whether [summary] (a page's line, [partial] as [KeptSummary.partial]) is kept over this one: when none
 * is kept, or a full line comes for a partial one. A full line kept stays, so a later offline page
 * with less to say does not replace it; a partial one stays until a full one comes, as another
 * offline page says no more for certain.
 */
internal fun KeptSummary?.replacedBy(
    summary: String?,
    partial: Boolean,
): Boolean =
    summary != null &&
        (
            this == null ||
                (this.partial && !partial) ||
                (!partial && isRefinedStopSummary(this.text, summary))
        )

/** [WriteStore] in the account cache's SQLite database ([to.pubky.maps.cache.SqlAccountCache] clears it). */
class SqlWriteStore(
    driver: SqlDriver,
) : WriteStore {
    private val queries = CacheDatabase(driver).cacheQueries

    override fun queue(): List<QueuedOp> =
        queries.outbox().executeAsList().mapNotNull { row ->
            decodeOutboxOp(row.op)?.let { QueuedOp(row.seq, it) }
        }

    private fun enqueueInTransaction(op: WriteOp): QueuedOp {
        queries.putOutbox(storeJson.encodeToString(WriteOp.serializer(), op))
        return QueuedOp(queries.lastSeq().executeAsOne(), op)
    }

    override fun enqueue(op: WriteOp): QueuedOp = queries.transactionWithResult { enqueueInTransaction(op) }

    override fun enqueueAll(ops: List<WriteOp>): List<QueuedOp> = queries.transactionWithResult { ops.map(::enqueueInTransaction) }

    override fun remove(seq: Long) {
        queries.deleteOutboxItem(seq)
    }

    override fun lists(): List<OwnList> =
        queries.ownLists().executeAsList().mapNotNull { runCatching { storeJson.decodeFromString(OwnList.serializer(), it) }.getOrNull() }

    override fun replaceLists(
        private: Boolean,
        lists: List<OwnList>,
    ) = queries.transaction {
        queries.deleteOwnListsIn(if (private) 1L else 0L)
        lists.forEach { putList(it) }
    }

    override fun putList(list: OwnList) {
        queries.putOwnList(list.uri, if (list.kept == Kept.Private) 1L else 0L, storeJson.encodeToString(OwnList.serializer(), list))
    }

    override fun deleteList(uri: String) {
        queries.deleteOwnList(uri)
    }

    override fun posts(): List<CachedOwnPost> =
        queries
            .ownPosts()
            .executeAsList()
            .map { row ->
                val attachments =
                    runCatching {
                        storeJson.decodeFromString(
                            ListSerializer(String.serializer()),
                            row.attachments,
                        )
                    }.getOrDefault(emptyList())
                val attachmentAlts =
                    runCatching {
                        storeJson.decodeFromString(
                            ListSerializer(String.serializer().nullable),
                            row.attachment_alts,
                        )
                    }.getOrDefault(emptyList())
                CachedOwnPost(
                    uri = row.uri,
                    place = row.place,
                    kind = row.kind,
                    text = row.text,
                    at = row.at,
                    attachments = attachments,
                    attachmentAlts = attachmentAlts,
                )
            }

    override fun replacePosts(posts: List<CachedOwnPost>) =
        queries.transaction {
            queries.deleteOwnPosts()
            posts.forEach { putPost(it) }
        }

    override fun putPost(post: CachedOwnPost) {
        queries.putOwnPost(
            uri = post.uri,
            place = post.place,
            kind = post.kind,
            text = post.text,
            at = post.at,
            attachments = storeJson.encodeToString(ListSerializer(String.serializer()), post.attachments),
            attachment_alts =
                storeJson.encodeToString(
                    ListSerializer(String.serializer().nullable),
                    post.attachmentAlts,
                ),
        )
    }

    override fun deletePost(uri: String) {
        queries.deleteOwnPost(uri)
    }

    override fun otherPosts(private: Boolean): List<String> = queries.otherPosts(if (private) 1L else 0L).executeAsList()

    override fun addOtherPosts(
        private: Boolean,
        ids: List<String>,
    ) = queries.transaction { ids.forEach { queries.putOtherPost(if (private) 1L else 0L, it) } }

    override fun labels(): Map<String, String> = queries.placeLabels().executeAsList().associate { it.place to it.name }

    override fun putLabel(
        place: String,
        name: String,
    ) {
        queries.putPlaceLabel(place, name)
    }

    override fun points(): Map<String, GeoPoint> =
        queries
            .placePoints()
            .executeAsList()
            .mapNotNull { row -> geoPointOrNull(row.lat, row.lon)?.let { row.place to it } }
            .toMap()

    override fun putPoint(
        place: String,
        point: GeoPoint,
    ) {
        queries.putPlacePoint(place, point.lat, point.lon)
    }

    override fun summaries(): Map<String, KeptSummary> =
        queries.placeSummaries().executeAsList().associate { it.place to KeptSummary(it.summary, it.partial != 0L) }

    override fun putSummary(
        place: String,
        summary: KeptSummary,
    ) {
        queries.putPlaceSummary(place, summary.text, if (summary.partial) 1L else 0L)
    }

    override fun namelessPlaces(
        since: Long,
        until: Long,
    ): Set<String> =
        queries.transactionWithResult {
            queries.deleteNamelessPlacesOutside(since, until)
            queries.namelessPlaces().executeAsList().toSet()
        }

    override fun putNamelessPlaces(
        places: Set<String>,
        answeredAt: Long,
    ) {
        // One transaction: a round answers up to 50 places, and each write of its own waits for the disk.
        queries.transaction { places.forEach { queries.putNamelessPlace(it, answeredAt) } }
    }

    override fun forgetNamelessPlaces() {
        queries.deleteNamelessPlaces()
    }

    override fun ratings(): List<OwnTypedPost> =
        queries.ownRatings().executeAsList().map { row ->
            OwnTypedPost(
                place = row.place,
                draft = TypedDraft.Rating(row.rating.toInt(), row.text),
                at = row.created_at,
                uri = row.uri,
            )
        }

    override fun replaceRatings(ratings: List<OwnTypedPost>) =
        queries.transaction {
            queries.deleteOwnRatings()
            ratings.forEach { putRating(it) }
        }

    override fun putRating(rating: OwnTypedPost) {
        val uri = rating.uri ?: return
        val draft = rating.draft as? TypedDraft.Rating ?: return
        queries.putOwnRating(uri, rating.place, draft.rating.toLong(), draft.text, rating.at)
    }

    override fun deleteRating(uri: String) {
        queries.deleteOwnRating(uri)
    }

    override fun pendingCoverDeletes(): Set<String> = queries.pendingCoverDeletes().executeAsList().toSet()

    override fun putPendingCoverDelete(uri: String) {
        queries.putPendingCoverDelete(uri)
    }

    override fun deletePendingCoverDelete(uri: String) {
        queries.deletePendingCoverDelete(uri)
    }

    override fun hasPrivateRoutes(): Boolean = queries.accountFlag(FLAG_PRIVATE_ROUTES).executeAsOneOrNull()?.let { it != 0L } ?: false

    override fun setHasPrivateRoutes(has: Boolean) {
        queries.putAccountFlag(FLAG_PRIVATE_ROUTES, if (has) 1L else 0L)
    }

    override fun privateRoutesCheckDue(): Boolean =
        queries.accountFlag(FLAG_PRIVATE_ROUTES_CHECK).executeAsOneOrNull()?.let { it != 0L } ?: false

    override fun setPrivateRoutesCheckDue(due: Boolean) {
        queries.putAccountFlag(FLAG_PRIVATE_ROUTES_CHECK, if (due) 1L else 0L)
    }

    private companion object {
        const val FLAG_PRIVATE_ROUTES = "private_routes"
        const val FLAG_PRIVATE_ROUTES_CHECK = "private_routes_check"
    }
}

/** What the user keeps on this phone only. Calls block on disk. */
interface PhoneStore {
    fun read(): PhoneData

    fun save(saved: PhoneSaved)

    fun unsave(place: String)

    fun putList(list: OwnList)

    fun deleteList(uri: String)

    /** Marks [place] (a `geo:` link) as saved from the page of a point of its own ([PhoneData.pointPlaces]). */
    fun putPointPlace(place: String)

    /** [place] was saved from another page: it is read as its link is again. */
    fun deletePointPlace(place: String)

    /** Whether [name] was set on this phone. */
    fun flag(name: String): Boolean

    fun setFlag(name: String)

    /** Marks an Overture place ([ovId]) as "Not here?" on this phone. */
    fun putHiddenOverture(ovId: String)

    /** Restores an Overture place ([ovId]) hidden on this phone. */
    fun deleteHiddenOverture(ovId: String)
}

/** [PhoneStore] in its own SQLite database, kept when the user signs out. */
class SqlPhoneStore(
    driver: SqlDriver,
) : PhoneStore {
    private val queries = PhoneDataDatabase(driver).phoneDataQueries

    override fun read(): PhoneData =
        PhoneData(
            saved =
                queries
                    .savedPlaces { place, name, savedAt, lat, lon, summary, summaryPartial ->
                        val point = if (lat != null && lon != null) geoPointOrNull(lat, lon) else null
                        PhoneSaved(place, name, savedAt, point, summary, summaryPartial != 0L)
                    }.executeAsList(),
            lists =
                queries.lists().executeAsList().mapNotNull {
                    runCatching { storeJson.decodeFromString(OwnList.serializer(), it) }.getOrNull()
                },
            pointPlaces = queries.pointPlaces().executeAsList().toSet(),
            hiddenOverture = queries.hiddenOverture().executeAsList().toSet(),
        )

    override fun save(saved: PhoneSaved) {
        queries.putSavedPlace(
            saved.place,
            saved.name,
            saved.savedAt,
            saved.point?.lat,
            saved.point?.lon,
            saved.summary,
            if (saved.summaryPartial) 1L else 0L,
        )
    }

    override fun unsave(place: String) {
        queries.deleteSavedPlace(place)
    }

    override fun putList(list: OwnList) {
        queries.putList(list.uri, storeJson.encodeToString(OwnList.serializer(), list))
    }

    override fun deleteList(uri: String) {
        queries.deleteList(uri)
    }

    override fun putPointPlace(place: String) {
        queries.putPointPlace(place)
    }

    override fun deletePointPlace(place: String) {
        queries.deletePointPlace(place)
    }

    override fun flag(name: String): Boolean = queries.flag(name).executeAsOneOrNull() != null

    override fun setFlag(name: String) {
        queries.putFlag(name)
    }

    override fun putHiddenOverture(ovId: String) {
        queries.putHiddenOverture(ovId)
    }

    override fun deleteHiddenOverture(ovId: String) {
        queries.deleteHiddenOverture(ovId)
    }
}

internal fun encodeOutboxOp(op: WriteOp): String = storeJson.encodeToString(WriteOp.serializer(), op)

/**
 * Decodes one queued [WriteOp] from JSON; an older experimental `"typed_post"` (`paid`, `access`,
 * `review`, old `condition`/`found`) returns [WriteOp.RetiredTypedPost] so the outbox takes it back
 * with a message instead of leaving it stuck on disk.
 */
internal fun decodeOutboxOp(raw: String): WriteOp? {
    val decoded = runCatching { storeJson.decodeFromString(WriteOp.serializer(), raw) }.getOrNull()
    if (decoded != null) {
        // Older `condition` drafts used the same `about` key name without an `osmKey=value` `=`.
        val isOldCondition =
            decoded is WriteOp.TypedPost &&
                decoded.draft is TypedDraft.Condition &&
                !isValidConditionAbout(decoded.draft.about)
        if (!isOldCondition) return decoded
    }
    return decodeRetiredTypedPost(raw)
}

private fun decodeRetiredTypedPost(raw: String): WriteOp.RetiredTypedPost? =
    runCatching {
        val obj = storeJson.parseToJsonElement(raw).jsonObject
        if (obj["type"]?.jsonPrimitive?.contentOrNull != "typed_post") return null
        val place = obj["place"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val draftKind =
            obj["draft"]
                ?.jsonObject
                ?.get("type")
                ?.jsonPrimitive
                ?.contentOrNull
        val label =
            when (draftKind) {
                "paid" -> "Paid here"
                "condition" -> "Condition"
                "review" -> "Review"
                "access" -> "Access"
                "found" -> "Found"
                else -> "typed post"
            }
        WriteOp.RetiredTypedPost(
            place = place,
            label = label,
            reason = "Your waiting $label used an older format and was taken back. Post it again if still needed.",
        )
    }.getOrNull()
