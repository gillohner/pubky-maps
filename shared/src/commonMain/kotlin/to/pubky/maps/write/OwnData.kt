package to.pubky.maps.write

import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlacePhoto
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceTag
import to.pubky.maps.place.nexusImage
import to.pubky.maps.search.GeoInput
import to.pubky.maps.search.parseGeoInput
import to.pubky.maps.typed.canonicalConfirmPostUri
import to.pubky.maps.typed.isConfirmTagLabel
import to.pubky.maps.typed.isMapsTypedPostUri

/** One of the user's tags. [place] is spelled as the core stores places. */
data class OwnTag(
    val place: String,
    val label: String,
    /** Not on the homeserver yet. */
    val pending: Boolean = false,
)

/** One of the user's `still-there` / `gone` confirmation tags on a typed post. */
data class OwnPostTag(
    val postUri: String,
    val label: String,
    /** Not on the homeserver yet. */
    val pending: Boolean = false,
)

/** A place the user saved. */
data class SavedEntry(
    val place: String,
    val kept: Kept,
    val name: String?,
    val pending: Boolean = false,
    /** Where it is, for its pin on the map: stored when it was saved, else read from a `geo:` link; null when not known. */
    val point: GeoPoint? = null,
    /** Saved from the page of a point of its own (a dropped pin, typed coordinates): see [OwnData.pointPlaces]. */
    val pointPage: Boolean = false,
    /** What and where it is ("Café · Napfgasse 4, 8001 Zürich"), as its page said; null when this phone does not know. */
    val summary: String? = null,
    /** Epoch ms when saved on this phone (or first seen after sign-in); 0 when unknown. */
    val savedAt: Long = 0L,
)

/** A post or photo written by the user about a place (from the homeserver cache, outbox or this run). */
data class OwnPost(
    val place: String,
    val text: String,
    val at: Long,
    /** The post's URI once the homeserver has it. */
    val uri: String?,
    /** The photo files on this phone, for a photo post. */
    val photoFiles: List<String> = emptyList(),
    /** Attached `pubky://` file URIs from the homeserver, when not kept locally. */
    val attachments: List<String> = emptyList(),
    /** Post kind (`"note"` or `"image"`). */
    val kind: String = if (photoFiles.isNotEmpty() || attachments.isNotEmpty()) "image" else "note",
    /** Optional alt text per attached file URI, in the same order as [attachments]. */
    val attachmentAlts: List<String?> = emptyList(),
    /** True while creation or an edit waits in the outbox to be sent to the homeserver. */
    val pending: Boolean = uri == null,
    /** True when an edit was applied locally in this run and should supersede a stale Nexus copy. */
    val edited: Boolean = false,
    /** Local outbox file paths keyed by their remote attachment URI, when still on disk. */
    val localFiles: Map<String, String> = emptyMap(),
) {
    /** Single-photo convenience constructor kept compatible with existing callers and tests. */
    constructor(
        place: String,
        text: String,
        at: Long,
        uri: String?,
        photoFile: String?,
    ) : this(
        place = place,
        text = text,
        at = at,
        uri = uri,
        photoFiles = listOfNotNull(photoFile),
    )

    val photoFile: String? get() = photoFiles.firstOrNull()

    val isPhoto: Boolean get() = kind == "image" || photoFiles.isNotEmpty() || attachments.isNotEmpty()
}

/** A write that went through, kept so the user sees it until the account cache reflects it. */
data class Confirmed(
    val op: WriteOp,
    /** When it went through, epoch ms. */
    val at: Long,
    /** The post's URI, for posts and photos. */
    val uri: String? = null,
)

/**
 * One take of the account by the app: the start's, then one per sign-in and sign-out. [run] tells this
 * run of the app from an earlier one (a screen restored after Android stopped the app keeps state from
 * that one), [number] counts the takes in it.
 */
data class AccountTake(
    val run: Long,
    val number: Int,
)

/** The user's own data as the app shows it: what the homeserver had, plus what this phone sent or still has to send. */
data class OwnData(
    /** The signed-in user, null when signed out. */
    val viewer: String? = null,
    /** True once the user's tags and saved places were read (from the homeserver or the cache). */
    val known: Boolean = false,
    val tags: List<OwnTag> = emptyList(),
    /** The user's `still-there` and `gone` confirmation tags on typed posts (kept separate from place [tags]). */
    val postTags: List<OwnPostTag> = emptyList(),
    /** `(postUri, label)` confirmations removed in this run (also effective while `!known`). */
    val removedPostTags: Set<Pair<String, String>> = emptySet(),
    val saved: List<SavedEntry> = emptyList(),
    val lists: List<OwnList> = emptyList(),
    /** True once the user's lists were read from the homeserver in this run of the app. */
    val listsLoaded: Boolean = false,
    val listsLoading: Boolean = false,
    /**
     * True once [lists] holds every collection this phone knows of: its own copy was read, the account
     * is known (not still loading at start), and signed in, a read of the homeserver's lists finished
     * since this account was taken, also one that could not read all of them. False before, while a read
     * runs, and signed in before the first read (offline, the stored copy may lag behind the homeserver).
     */
    val listsKnown: Boolean = false,
    /** The take of the account this is for; null while the account is not known yet (at start). */
    val take: AccountTake? = null,
    val posts: List<OwnPost> = emptyList(),
    /** True once the user's public posts about places were read completely without unread folders in this run. */
    val postsLoaded: Boolean = false,
    /** True once [posts] holds what the homeserver has (or signed out, where homeserver posts are absent). */
    val postsKnown: Boolean = false,
    /** Typed posts (experimental) written on this phone: waiting, or sent in this run. */
    val typedPosts: List<OwnTypedPost> = emptyList(),
    /** The user's typed posts being deleted or deleted in this run, by address: no source shows them. */
    val deletedTypedPosts: Set<String> = emptySet(),
    /** Of [deletedTypedPosts], those the homeserver confirmed in this run: the kept index forgets them. */
    val sentTypedPostDeletes: Set<String> = emptySet(),
    /** The user's social posts being deleted or deleted in this run, by address: no source shows them. */
    val deletedPosts: Set<String> = emptySet(),
    /** Writes waiting to be sent. */
    val pending: Int = 0,
    /** Writes wait: the last attempt to send failed for lack of a connection (or [busy]). */
    val offline: Boolean = false,
    /** The homeserver was reached but throttled or failed (429, 5xx); the writes wait all the same. */
    val busy: Boolean = false,
    /** Names of places the user wrote about, by place as the core spells it. */
    val names: Map<String, String> = emptyMap(),
    /**
     * The `geo:` places the user saved or put in a list from the page of a point of its own (a dropped
     * pin, typed coordinates), as the core spells them. Reopened from the Saved page or the map's
     * badge they are such a page again, asked of no server; any other `geo:` place (a link from
     * another app, a Pubky place someone tagged) is read as its link is, with its card and tags.
     */
    val pointPlaces: Set<String> = emptySet(),
    /** What and where the places the user wrote about are ([SavedEntry.summary]), by place as the core spells it. */
    val summaries: Map<String, String> = emptyMap(),
    /**
     * Where the places the user wrote about are, by place as the core spells it: the points kept with
     * the bookmarks on this phone and, signed in, those kept for the account's places (a page opened,
     * a write, a card read). A place in a collection on this phone has its own ([OwnList.points]).
     */
    val points: Map<String, GeoPoint> = emptyMap(),
    /** Cached local `file://...` URIs for homeserver collection covers (`coverImage` URI -> local URI). */
    val collectionCovers: Map<String, String> = emptyMap(),
) {
    /** What the user has about the place whose links are [links] (each spelled as the core stores it). */
    fun forPlace(links: Set<String>): OwnPlace {
        val posts = posts.filter { it.place in links }.sortedByDescending { it.at }
        return OwnPlace(
            tags = if (known) tags.filter { it.place in links } else null,
            saved = saved.filter { it.place in links },
            lists = lists.filter { list -> list.items.any { it in links } },
            posts = posts.filter { !it.isPhoto },
            photos = posts.filter { it.isPhoto },
            allLists = lists.map { it.uri }.toSet(),
            typedPosts = typedPosts.filter { it.place in links }.sortedByDescending { it.at },
        )
    }
}

/** The user's own data about one place. */
data class OwnPlace(
    /** The user's tags on it; null while they are not known (signed out, or never read). */
    val tags: List<OwnTag>?,
    val saved: List<SavedEntry>,
    /** The user's lists that hold it. */
    val lists: List<OwnList>,
    /** Posts written about it on this phone, newest first. */
    val posts: List<OwnPost>,
    val photos: List<OwnPost>,
    /** Every list of the user's that is known, holding the place or not. */
    val allLists: Set<String> = emptySet(),
    /** Typed posts (experimental) written about it on this phone, newest first. */
    val typedPosts: List<OwnTypedPost> = emptyList(),
) {
    val isSaved: Boolean get() = saved.isNotEmpty()
    val labels: Set<String>? get() = tags?.map { it.label }?.toSet()

    companion object {
        val None = OwnPlace(tags = null, saved = emptyList(), lists = emptyList(), posts = emptyList(), photos = emptyList())
    }
}

/** What the user saved on this phone only. */
data class PhoneData(
    val saved: List<PhoneSaved> = emptyList(),
    val lists: List<OwnList> = emptyList(),
    /**
     * The `geo:` places the user saved or put in a list from the page of a point of its own (a dropped
     * pin, typed coordinates), as the core spells them: reopened, they are asked of no server.
     */
    val pointPlaces: Set<String> = emptySet(),
    /** Overture Maps GERS ids marked "Not here?" on this phone. */
    val hiddenOverture: Set<String> = emptySet(),
)

data class PhoneSaved(
    val place: String,
    val name: String?,
    val savedAt: Long,
    val point: GeoPoint? = null,
    /** What and where it is, as its page said when it was saved ([SavedEntry.summary]). */
    val summary: String? = null,
    /** [summary] was taken without Pinakes and a card ([KeptSummary.partial]): a full line replaces it. */
    val summaryPartial: Boolean = false,
)

/**
 * The user's own data: [cached] (the homeserver's copy on this phone) with [confirmed] writes the
 * cache does not reflect yet (made after it was read) and the [queue] still to be sent applied on
 * top, in order, so a write shows at once and disappears again when it is dropped. Places are
 * compared as [normalize] spells them. [labels] are the names stored for the places the user wrote
 * about (by place; a stored place may be spelled otherwise than the core spells it, so they are
 * compared by [normalize]), [points] where they are and [summaries] what and where they are (both by
 * place as the core spells it).
 */
internal fun ownData(
    viewer: String?,
    cached: CachedAccount?,
    lists: List<OwnList>,
    phone: PhoneData,
    queue: List<QueuedOp>,
    confirmed: List<Confirmed>,
    labels: Map<String, String>,
    points: Map<String, GeoPoint> = emptyMap(),
    summaries: Map<String, String> = emptyMap(),
    cachedPosts: List<CachedOwnPost> = emptyList(),
    postsScannedAt: Long = 0L,
    ratings: List<OwnTypedPost> = emptyList(),
    normalize: (String) -> String,
): OwnData {
    val signedIn = viewer != null && cached?.publicKey == viewer
    val tags = LinkedHashMap<Pair<String, String>, OwnTag>()
    val postTags = LinkedHashMap<Pair<String, String>, OwnPostTag>()
    val removedPostTags = LinkedHashSet<Pair<String, String>>()
    val saved = LinkedHashMap<String, SavedEntry>()
    val ownLists = LinkedHashMap<String, OwnList>()
    val postsByUri = LinkedHashMap<String, OwnPost>()
    val unkeyedPosts = mutableListOf<OwnPost>()
    val typedPosts = mutableListOf<OwnTypedPost>()
    val deletedTypedPosts = mutableSetOf<String>()
    val sentTypedPostDeletes = mutableSetOf<String>()
    val deletedPosts = mutableSetOf<String>()
    val deletedLists = mutableSetOf<String>()
    val named = labels.mapKeys { normalize(it.key) }
    phone.saved.forEach {
        val place = normalize(it.place)
        saved["phone|$place"] =
            SavedEntry(
                place = place,
                kept = Kept.Phone,
                name = it.name,
                point = it.point ?: geoLinkPoint(it.place),
                summary = it.summary,
                savedAt = it.savedAt,
            )
    }
    phone.lists.forEach {
        ownLists[it.uri] =
            it.copy(
                items = it.items.map(normalize),
                points = it.points.mapKeys { (place, _) -> normalize(place) },
                notes = it.notes.mapKeys { (place, _) -> normalize(place) },
            )
    }
    if (signedIn) {
        ratings.forEach { rating ->
            typedPosts += rating.copy(place = normalize(rating.place))
        }
        cached.tags.forEach { tag ->
            val place = normalize(tag.place)
            tags[place to tag.label] = OwnTag(place, tag.label)
        }
        cached.postTags.forEach { tag ->
            if (isMapsTypedPostUri(tag.place) && isConfirmTagLabel(tag.label)) {
                val postUri = canonicalConfirmPostUri(tag.place)
                postTags[postUri to tag.label] = OwnPostTag(postUri, tag.label)
            }
        }
        cached.bookmarks.forEach { bookmark ->
            val place = normalize(bookmark.place)
            saved["home|$place"] =
                SavedEntry(
                    place = place,
                    kept = Kept.Private,
                    name = named[place],
                    point = pointOf(place, points),
                    summary = summaries[place],
                    savedAt = bookmark.savedAt,
                )
        }
        lists.forEach {
            ownLists[it.uri] =
                it.copy(
                    items = it.items.map(normalize),
                    notes = it.notes.mapKeys { (place, _) -> normalize(place) },
                )
        }
        cachedPosts.forEach { post ->
            postsByUri[post.uri] =
                OwnPost(
                    place = normalize(post.place),
                    text = post.text,
                    at = post.at,
                    uri = post.uri,
                    attachments = post.attachments,
                    kind = post.kind,
                    attachmentAlts = post.attachmentAlts,
                )
        }
        val readAt = cached.refreshedAt ?: 0
        confirmed.forEach { done ->
            // A refresh read after the write already has it; posts merge by URI with [cachedPosts].
            val reflected = done.at <= readAt
            val postScanned = done.at <= postsScannedAt
            val op = done.op
            when {
                op is WriteOp.Post -> {
                    val uri = done.uri
                    if (uri != null) {
                        if (!postScanned && uri !in postsByUri) {
                            postsByUri[uri] = OwnPost(normalize(op.place), op.text, op.at, uri)
                        }
                    } else if (!postScanned) {
                        unkeyedPosts += OwnPost(normalize(op.place), op.text, op.at, uri = null)
                    }
                }

                op is WriteOp.Photo -> {
                    val files = op.uploads.map { it.file }
                    val uri = done.uri
                    if (uri != null) {
                        val existing = postsByUri[uri]
                        val uploadedAttachments = op.uploads.map { "pubky://$viewer${it.filePath}" }
                        val uploadedLocalFiles = uploadedAttachments.zip(files).toMap()
                        if (existing != null) {
                            postsByUri[uri] =
                                existing.copy(
                                    photoFiles = files,
                                    attachments = existing.attachments.ifEmpty { uploadedAttachments },
                                    attachmentAlts = existing.attachmentAlts.ifEmpty { op.attachmentAlts },
                                    localFiles = existing.localFiles.ifEmpty { uploadedLocalFiles },
                                )
                        } else if (!postScanned) {
                            postsByUri[uri] =
                                OwnPost(
                                    normalize(op.place),
                                    op.caption.orEmpty(),
                                    op.at,
                                    uri,
                                    photoFiles = files,
                                    attachments = uploadedAttachments,
                                    attachmentAlts = op.attachmentAlts,
                                    localFiles = uploadedLocalFiles,
                                )
                        }
                    } else if (!postScanned) {
                        unkeyedPosts +=
                            OwnPost(
                                normalize(op.place),
                                op.caption.orEmpty(),
                                op.at,
                                uri = null,
                                photoFiles = files,
                                attachmentAlts = op.attachmentAlts,
                            )
                    }
                }

                op is WriteOp.EditPost -> {
                    if (!postScanned) {
                        postsByUri.applyEditPost(op, viewer, normalize, pending = false)
                    }
                }

                op is WriteOp.DeletePost -> {
                    deletedPosts += op.uri
                    postsByUri.remove(op.uri)
                }

                op is WriteOp.TypedPost -> {
                    if (op.draft !is TypedDraft.Rating || !postScanned) {
                        typedPosts += OwnTypedPost(normalize(op.place), op.draft, op.at, done.uri)
                    }
                }

                op is WriteOp.DeleteTypedPost -> {
                    deletedTypedPosts += op.uri
                    sentTypedPostDeletes += op.uri
                }

                op is WriteOp.DeleteList -> {
                    deletedLists += op.list
                }

                op is WriteOp.RetiredTypedPost -> {}

                // Lists sent are stored as the homeserver returned them (in [lists]).
                op is WriteOp.CreateList || op is WriteOp.EditList || op is WriteOp.EditListMany || op is WriteOp.ReviseList -> {}

                !reflected -> {
                    apply(op, pending = false, tags, postTags, removedPostTags, saved, ownLists, named, points, summaries, normalize)
                }
            }
        }
        queue.forEach { (_, op) ->
            when (op) {
                is WriteOp.Post -> {
                    unkeyedPosts += OwnPost(normalize(op.place), op.text, op.at, uri = null)
                }

                is WriteOp.Photo -> {
                    unkeyedPosts +=
                        OwnPost(
                            normalize(op.place),
                            op.caption.orEmpty(),
                            op.at,
                            uri = null,
                            photoFiles = op.uploads.map { it.file },
                            attachmentAlts = op.attachmentAlts,
                        )
                }

                is WriteOp.EditPost -> {
                    postsByUri.applyEditPost(op, viewer, normalize, pending = true)
                }

                is WriteOp.DeletePost -> {
                    deletedPosts += op.uri
                    postsByUri.remove(op.uri)
                }

                is WriteOp.TypedPost -> {
                    typedPosts +=
                        OwnTypedPost(normalize(op.place), op.draft, op.at, uri = null)
                }

                is WriteOp.DeleteTypedPost -> {
                    deletedTypedPosts += op.uri
                }

                is WriteOp.DeleteList -> {
                    deletedLists += op.list
                }

                is WriteOp.RetiredTypedPost -> {}

                else -> {
                    apply(op, pending = true, tags, postTags, removedPostTags, saved, ownLists, named, points, summaries, normalize)
                }
            }
        }
    }
    val pointPlaces = phone.pointPlaces.map(normalize).toSet()
    return OwnData(
        viewer = viewer.takeIf { signedIn },
        known = signedIn && cached.refreshedAt != null,
        tags = tags.values.toList(),
        postTags = postTags.values.toList(),
        removedPostTags = removedPostTags.toSet(),
        saved =
            saved.values
                .map { if (it.place in pointPlaces) it.copy(pointPage = true) else it }
                .sortedBy { (it.name ?: it.place).lowercase() },
        lists = ownLists.values.filterNot { it.uri in deletedLists },
        posts = (postsByUri.values + unkeyedPosts).sortedByDescending { it.at },
        typedPosts =
            typedPosts
                .filterNot { it.uri in deletedTypedPosts }
                .let { entries ->
                    val seenUris = mutableSetOf<String>()
                    entries.filter { post -> post.uri == null || seenUris.add(post.uri) }
                }.sortedByDescending { it.at },
        deletedTypedPosts = deletedTypedPosts,
        sentTypedPostDeletes = sentTypedPostDeletes,
        deletedPosts = deletedPosts,
        pending = if (signedIn) queue.size else 0,
        names =
            phone.saved.mapNotNull { saved -> saved.name?.let { normalize(saved.place) to it } }.toMap() +
                (if (signedIn) named else emptyMap()),
        pointPlaces = pointPlaces,
        summaries =
            phone.saved.mapNotNull { saved -> saved.summary?.let { normalize(saved.place) to it } }.toMap() +
                (if (signedIn) summaries else emptyMap()),
        points =
            phone.saved.mapNotNull { saved -> saved.point?.let { normalize(saved.place) to it } }.toMap() +
                (if (signedIn) points else emptyMap()),
    )
}

private fun apply(
    op: WriteOp,
    pending: Boolean,
    tags: MutableMap<Pair<String, String>, OwnTag>,
    postTags: MutableMap<Pair<String, String>, OwnPostTag>,
    removedPostTags: MutableSet<Pair<String, String>>,
    saved: MutableMap<String, SavedEntry>,
    lists: MutableMap<String, OwnList>,
    /** Names by place as the core spells it. */
    named: Map<String, String>,
    points: Map<String, GeoPoint>,
    summaries: Map<String, String>,
    normalize: (String) -> String,
) {
    val place = normalize(op.place)
    when (op) {
        is WriteOp.Tag -> {
            tags[place to op.label] = OwnTag(place, op.label, pending)
        }

        is WriteOp.Untag -> {
            tags.remove(place to op.label)
        }

        is WriteOp.PostTag -> {
            val postUri = canonicalConfirmPostUri(op.postUri)
            if (op.remove) {
                postTags.remove(postUri to op.label)
                removedPostTags.add(postUri to op.label)
            } else {
                postTags[postUri to op.label] = OwnPostTag(postUri, op.label, pending)
                removedPostTags.remove(postUri to op.label)
            }
        }

        is WriteOp.Save -> {
            saved["home|$place"] =
                SavedEntry(
                    place = place,
                    kept = Kept.Private,
                    name = named[place],
                    pending = pending,
                    point = pointOf(place, points),
                    summary = summaries[place],
                    savedAt = op.savedAt,
                )
        }

        is WriteOp.Unsave -> {
            saved.remove("home|$place")
        }

        is WriteOp.CreateList -> {
            lists[op.uri] =
                OwnList(
                    op.uri,
                    if (op.private) Kept.Private else Kept.Public,
                    op.name,
                    op.items.map(normalize),
                    pending = pending,
                    description = op.description,
                )
        }

        is WriteOp.EditList -> {
            val list = lists[op.list] ?: return
            val items = if (op.remove) list.items.filterNot { normalize(it) == place } else (list.items + place).distinct()
            val notes = if (op.remove) list.notes - place else list.notes
            lists[op.list] = list.copy(items = items, notes = notes, pending = list.pending || pending)
        }

        is WriteOp.EditListMany -> {
            val list = lists[op.list] ?: return
            val targets = op.places.map(normalize)
            val targetSet = targets.toSet()
            val items = if (op.remove) list.items.filterNot { normalize(it) in targetSet } else (list.items + targets).distinct()
            val notes = if (op.remove) list.notes - targetSet else list.notes
            lists[op.list] = list.copy(items = items, notes = notes, pending = list.pending || pending)
        }

        is WriteOp.ReviseList -> {
            val list = lists[op.list] ?: return
            lists[op.list] = list.withRevision(op.revision, normalize).copy(pending = list.pending || pending)
        }

        is WriteOp.Post,
        is WriteOp.Photo,
        is WriteOp.EditPost,
        is WriteOp.DeletePost,
        is WriteOp.TypedPost,
        is WriteOp.DeleteTypedPost,
        is WriteOp.DeleteList,
        is WriteOp.RetiredTypedPost,
        is WriteOp.SavePrivateRoute,
        is WriteOp.RenamePrivateRoute,
        is WriteOp.DeletePrivateRoute,
        -> {
        }
    }
}

/** Where the place [place] (as the core spells it) is: the point stored for it, else its `geo:` link's. */
private fun pointOf(
    place: String,
    points: Map<String, GeoPoint>,
): GeoPoint? = points[place] ?: geoLinkPoint(place)

/** The point a `geo:` link names ("geo:47.37,8.54"); null for any other link, or a `geo:` search without one. */
internal fun geoLinkPoint(place: String): GeoPoint? =
    if (place.startsWith("geo:", ignoreCase = true)) (parseGeoInput(place) as? GeoInput.Point)?.point else null

/**
 * The place's tags from Nexus with the user's own [mine] put in: Nexus lags behind the homeserver,
 * so a tag the user just added counts them and one they removed no longer does. [mine] null: the
 * user's tags are not known, Nexus' own word stands.
 */
fun mergeOwnTags(
    tags: List<PlaceTag>,
    mine: Set<String>?,
    viewer: String?,
): List<PlaceTag> {
    if (mine == null || viewer == null) return tags
    val merged =
        tags.mapNotNull { tag ->
            when {
                tag.label in mine && !tag.mine -> {
                    tag.copy(mine = true, count = tag.count + 1, taggers = listOf(viewer) + tag.taggers)
                }

                tag.label !in mine && tag.mine -> {
                    val count = tag.count - 1
                    if (count <= 0) null else tag.copy(mine = false, count = count, taggers = tag.taggers - viewer)
                }

                else -> {
                    tag
                }
            }
        }
    val added = mine.filter { label -> tags.none { it.label == label } }.map { PlaceTag(it, 1, listOf(viewer), mine = true) }
    return (merged + added).sortedWith(compareByDescending<PlaceTag> { it.mine }.thenByDescending { it.count })
}

/** The user's own posts and photos about the place as page rows, newest first, minus those Nexus already shows. */
private fun MutableMap<String, OwnPost>.applyEditPost(
    op: WriteOp.EditPost,
    viewer: String,
    normalize: (String) -> String,
    pending: Boolean,
) {
    val existing = this[op.postUri]
    val addedAttachments = op.addUploads.map { "pubky://$viewer${it.filePath}" }
    val existingAttachments = existing?.attachments.orEmpty()
    val existingAlts = existing?.attachmentAlts.orEmpty()
    val concurrentExtras =
        if (op.keepAttachments != null && op.baseAttachments != null) {
            val baseSet = op.baseAttachments.toSet()
            val keepSet = op.keepAttachments.toSet()
            val addedSet = addedAttachments.toSet()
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
    val attachments =
        when {
            op.keepAttachments != null -> op.keepAttachments + concurrentExtras.map { it.first } + addedAttachments
            addedAttachments.isNotEmpty() -> existingAttachments + addedAttachments.filterNot { it in existingAttachments }
            else -> existingAttachments
        }
    val alts =
        when {
            op.keepAttachments != null -> {
                op.keepAttachmentAlts + concurrentExtras.map { it.second } + op.addAttachmentAlts
            }

            addedAttachments.isNotEmpty() -> {
                val newIndices = addedAttachments.indices.filter { index -> addedAttachments[index] !in existingAttachments }
                existingAlts + newIndices.map { op.addAttachmentAlts.getOrNull(it) }
            }

            else -> {
                existingAlts
            }
        }
    val existingLocalFiles =
        existing
            ?.let { post ->
                post.localFiles.ifEmpty {
                    if (post.attachments.size == post.photoFiles.size) post.attachments.zip(post.photoFiles).toMap() else emptyMap()
                }
            }.orEmpty()
    val keptLocalFiles =
        if (op.keepAttachments != null) {
            val keptSet = op.keepAttachments.toSet() + concurrentExtras.map { it.first }
            existingLocalFiles.filterKeys { it in keptSet }
        } else {
            existingLocalFiles
        }
    // confirm() deletes EditPost's outbox files once accepted by the homeserver, so only queued edits reference addUploads on disk.
    val addedLocalFiles =
        if (pending) addedAttachments.zip(op.addUploads.map { it.file }).toMap() else emptyMap()
    val mergedLocalFiles = keptLocalFiles + addedLocalFiles
    this[op.postUri] =
        (
            existing ?: OwnPost(
                place = normalize(op.place),
                text = op.text,
                at = op.at,
                uri = op.postUri,
                kind = if (attachments.isNotEmpty()) "image" else "note",
            )
        ).copy(
            text = op.text,
            attachments = attachments,
            attachmentAlts = alts,
            photoFiles = attachments.mapNotNull { mergedLocalFiles[it] },
            localFiles = mergedLocalFiles,
            pending = if (pending) true else existing?.pending == true,
            edited = true,
        )
}

fun ownPostRows(
    own: List<OwnPost>,
    shown: List<PlacePost>,
    viewer: String,
    nexusServers: List<String> = emptyList(),
): List<PlacePost> {
    val shownUris = shown.map { it.uri }.toSet()
    val firstNexus = nexusServers.firstOrNull()
    return own
        .filter { it.uri == null || it.uri !in shownUris }
        .sortedByDescending { it.at }
        .map { post ->
            val images =
                if (post.attachments.isNotEmpty()) {
                    post.attachments.mapNotNull { attachment ->
                        post.localFiles[attachment]?.let { local ->
                            PlacePhoto(viewer, url = "file://$local", thumbnailUrl = "file://$local")
                        } ?: firstNexus?.let { nexusImage(attachment, it) }
                    }
                } else if (post.photoFiles.isNotEmpty()) {
                    post.photoFiles.map { PlacePhoto(viewer, url = "file://$it", thumbnailUrl = "file://$it") }
                } else {
                    emptyList()
                }
            PlacePost(
                uri = post.uri ?: "pending:${post.at}",
                author = viewer,
                kind = if (post.isPhoto) "image" else "note",
                content = post.text,
                indexedAt = post.at,
                images = images,
                pending = post.pending,
            )
        }
}
