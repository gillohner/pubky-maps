package to.pubky.maps.write

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routes.PrivateRouteDraft

/** Where one of the user's own things is kept (the "What is stored online" choices). */
@Serializable
enum class Kept {
    /** On this phone only. */
    Phone,

    /** On the homeserver under `/priv`: not public, readable by the homeserver operator. */
    Private,

    /** On the homeserver under `/pub`: anyone can read it. */
    Public,
    ;

    companion object {
        fun of(choice: StorageChoice): Kept =
            when (choice) {
                StorageChoice.PhoneOnly -> Phone
                StorageChoice.HomeserverPrivate -> Private
                StorageChoice.Public -> Public
            }
    }
}

/** One of the user's lists. [uri] is the list's post (`pubky://<me>/{pub|priv}/social/v1/posts/<id>`), or `phone:<id>` on this phone. */
@Serializable
data class OwnList(
    val uri: String,
    val kept: Kept,
    val name: String,
    /** The places in it, as stored. */
    val items: List<String>,
    /** A change to it waits to be sent (or the list itself does). */
    val pending: Boolean = false,
    /** Names of its places, for lists on this phone (homeserver lists name them from the account's labels). */
    val names: Map<String, String> = emptyMap(),
    /**
     * Where its places are, for lists on this phone, as their pages said when they were added or last
     * opened (homeserver lists take them from the account's points, [OwnData.points]): a collection
     * shared as a GPX file needs a point for each place.
     */
    val points: Map<String, GeoPoint> = emptyMap(),
    /** What it is about, as the user wrote it (pubky.app shows it under the name); null when it has none. */
    val description: String? = null,
    /**
     * How many of its items are not places (another app's posts or profiles: pubky.app shares the
     * folder). The core leaves them out of [items] and keeps them in the list when it is edited.
     */
    val otherItems: Int = 0,
    /** Curator notes per place (normalized URI -> note), shown on the collection page. */
    val notes: Map<String, String> = emptyMap(),
    /** Optional cover image URI (`file://...` on phone, `pubky://...` or `https://...` on homeserver). */
    val coverImage: String? = null,
) {
    /** The spec's cap: a list holds at most this many items, places or not. */
    val full: Boolean get() = items.size + otherItems >= MAX_LIST_ITEMS

    /** "1 place", "3 places", for [items]. */
    val placesText: String get() = if (items.size == 1) "1 place" else "${items.size} places"

    /** "3 other links", for [otherItems]. */
    val otherItemsText: String get() = if (otherItems == 1) "1 other link" else "$otherItems other links"

    /** Returns this list with [revision] applied, keeping any item added concurrently at the end. */
    fun withRevision(
        revision: CollectionRevision,
        normalize: (String) -> String = { it },
    ): OwnList {
        val updatedName = revision.name ?: name
        val updatedDescription = if (revision.setDescription) revision.description else description
        val updatedItems =
            revision.order?.let { requested ->
                val existingCounts = items.groupingBy(normalize).eachCount().toMutableMap()
                val reordered = mutableListOf<String>()
                for (rawUri in requested) {
                    val uri = normalize(rawUri)
                    val left = existingCounts[uri] ?: 0
                    if (left > 0) {
                        reordered += uri
                        existingCounts[uri] = left - 1
                    }
                }
                for (rawUri in items) {
                    val uri = normalize(rawUri)
                    val left = existingCounts[uri] ?: 0
                    if (left > 0) {
                        reordered += uri
                        existingCounts[uri] = left - 1
                    }
                }
                reordered
            } ?: items
        val updatedNotes =
            notes.mapKeys { (place, _) -> normalize(place) }.toMutableMap().apply {
                revision.notes.forEach { (rawPlace, note) ->
                    val place = normalize(rawPlace)
                    if (note == null) remove(place) else this[place] = note
                }
            }
        val updatedCoverImage = if (revision.setCoverImage) revision.coverImage else coverImage
        return copy(
            name = updatedName,
            description = updatedDescription,
            items = updatedItems,
            notes = updatedNotes,
            coverImage = updatedCoverImage,
        )
    }

    companion object {
        const val MAX_LIST_ITEMS = 100
        const val PHONE_PREFIX = "phone:"
    }
}

/**
 * One of the user's own public `note` or `image` posts about a place, kept in the account cache so
 * it shows offline and at start before the homeserver answers again.
 */
@Serializable
data class CachedOwnPost(
    val uri: String,
    val place: String,
    val kind: String,
    val text: String,
    val at: Long,
    val attachments: List<String> = emptyList(),
    val attachmentAlts: List<String?> = emptyList(),
)

/** One existing attachment kept (possibly with updated [alt]) when editing an image post. */
data class EditPostAttachment(
    val fileUri: String,
    val alt: String? = null,
)

/**
 * Revisions to an existing collection ([OwnList]): non-null fields update those aspects without
 * dropping places added concurrently on another device.
 */
@Serializable
data class CollectionRevision(
    val name: String? = null,
    val setDescription: Boolean = false,
    val description: String? = null,
    val setCoverImage: Boolean = false,
    val coverImage: String? = null,
    val order: List<String>? = null,
    val notes: Map<String, String?> = emptyMap(),
) {
    val hasChanges: Boolean
        get() = name != null || setDescription || setCoverImage || order != null || notes.isNotEmpty()
}

/**
 * A write about a place, kept in the outbox until the homeserver took it. Posts, photos and lists
 * are built (their ids minted) when the user makes them and tag and bookmark paths follow from the
 * place, so sending a write again (its answer was lost) writes the same path and changes nothing.
 */
@Serializable
sealed interface WriteOp {
    /** The place the write is about, as the user had it. */
    val place: String

    @Serializable
    @SerialName("tag")
    data class Tag(
        override val place: String,
        val label: String,
    ) : WriteOp

    @Serializable
    @SerialName("untag")
    data class Untag(
        override val place: String,
        val label: String,
    ) : WriteOp

    /** Adds or removes a `still-there` / `gone` social tag on a typed condition post [postUri]. */
    @Serializable
    @SerialName("post_tag")
    data class PostTag(
        override val place: String,
        val postUri: String,
        val label: String,
        val remove: Boolean = false,
    ) : WriteOp

    /** A post built when the user wrote it ([path], [uri], [json] from the core's builder). */
    @Serializable
    @SerialName("post")
    data class Post(
        override val place: String,
        val text: String,
        /** When the user wrote it, epoch ms. */
        val at: Long,
        val path: String,
        val uri: String,
        val json: String,
    ) : WriteOp

    /** One prepared photo file on this phone ([file]) and its upload path ([filePath]). */
    @Serializable
    data class PhotoUpload(
        val file: String,
        val filePath: String,
    )

    /**
     * A photo post; each entry in [uploads] holds a prepared photo (metadata stripped) on this phone
     * until it is uploaded before sending the post. Legacy single-photo outbox rows decode [file] and
     * [filePath] into [uploads].
     */
    @Serializable
    @SerialName("photo")
    data class Photo(
        override val place: String,
        val file: String? = null,
        val caption: String?,
        val at: Long,
        val filePath: String? = null,
        val path: String,
        val uri: String,
        val json: String,
        val files: List<PhotoUpload> = emptyList(),
        val attachmentAlts: List<String?> = emptyList(),
    ) : WriteOp {
        /** Single-photo constructor kept compatible with existing callers and tests. */
        constructor(
            place: String,
            file: String,
            caption: String?,
            at: Long,
            filePath: String,
            path: String,
            uri: String,
            json: String,
        ) : this(
            place = place,
            file = file,
            caption = caption,
            at = at,
            filePath = filePath,
            path = path,
            uri = uri,
            json = json,
            files = emptyList(),
        )

        val uploads: List<PhotoUpload>
            get() =
                when {
                    files.isNotEmpty() -> files
                    file != null && filePath != null -> listOf(PhotoUpload(file, filePath))
                    else -> emptyList()
                }
    }

    /**
     * A typed post (experimental) built when the user wrote it: a `maps` post under
     * `/pub/maps/v1/posts/` or a social `rating` post under `/pub/social/v1/posts/`
     * ([path], [uri], [json] from the core's builder), sent like a post.
     */
    @Serializable
    @SerialName("typed_post")
    data class TypedPost(
        override val place: String,
        val draft: TypedDraft,
        /** When the user wrote it, epoch ms. */
        val at: Long,
        val path: String,
        val uri: String,
        val json: String,
    ) : WriteOp

    /**
     * A waiting typed post from the older experimental format decoded on upgrade: never sent, taken
     * back from the outbox with a message for the user.
     */
    @Serializable
    @SerialName("retired_typed_post")
    data class RetiredTypedPost(
        override val place: String,
        val label: String,
        val reason: String,
    ) : WriteOp

    /** Deletes the user's typed post [uri] (every version of it). */
    @Serializable
    @SerialName("typed_post_delete")
    data class DeleteTypedPost(
        override val place: String,
        val uri: String,
    ) : WriteOp

    @Serializable
    @SerialName("save")
    data class Save(
        override val place: String,
        val savedAt: Long = 0L,
    ) : WriteOp

    @Serializable
    @SerialName("unsave")
    data class Unsave(
        override val place: String,
    ) : WriteOp

    /** A new list holding [places] (or [place] for single-place queued writes; empty when created empty). */
    @Serializable
    @SerialName("list_create")
    data class CreateList(
        override val place: String,
        val name: String,
        val private: Boolean,
        val path: String,
        val uri: String,
        val json: String,
        /** The list's description, also inside [json]; here for the list shown before the homeserver has it. */
        val description: String? = null,
        /** Places added at creation when the user creates a collection from several bookmarks. */
        val places: List<String> = emptyList(),
    ) : WriteOp {
        val items: List<String>
            get() =
                when {
                    places.isNotEmpty() -> places
                    place.isNotEmpty() -> listOf(place)
                    else -> emptyList()
                }
    }

    @Serializable
    @SerialName("list_edit")
    data class EditList(
        override val place: String,
        val list: String,
        val remove: Boolean,
    ) : WriteOp

    /** Adds or removes several [places] from [list] in one collection version. */
    @Serializable
    @SerialName("list_edit_many")
    data class EditListMany(
        override val place: String = "",
        val places: List<String>,
        val list: String,
        val remove: Boolean,
    ) : WriteOp

    /** Deletes the collection [list] (every version of it on the homeserver). */
    @Serializable
    @SerialName("list_delete")
    data class DeleteList(
        override val place: String = "",
        val list: String,
        val name: String,
    ) : WriteOp

    /** Edits one of the user's public `note` or `image` place posts by writing a new version on the homeserver. */
    @Serializable
    @SerialName("post_edit")
    data class EditPost(
        override val place: String,
        val postUri: String,
        val text: String,
        val at: Long = 0L,
        val keepAttachments: List<String>? = null,
        val keepAttachmentAlts: List<String?> = emptyList(),
        val addUploads: List<PhotoUpload> = emptyList(),
        val addAttachmentAlts: List<String?> = emptyList(),
        val baseAttachments: List<String>? = null,
    ) : WriteOp

    /** Deletes one of the user's public `note` or `image` place posts (every version in its folder). */
    @Serializable
    @SerialName("post_delete")
    data class DeletePost(
        override val place: String,
        val uri: String,
    ) : WriteOp

    /** Revises [list]'s title, description, cover image, place order and/or per-place notes. */
    @Serializable
    @SerialName("list_revise")
    data class ReviseList(
        override val place: String = "",
        val list: String,
        val revision: CollectionRevision,
        val coverUpload: PhotoUpload? = null,
    ) : WriteOp

    /** A private `route` post under `/priv/maps/v1/posts/` built when the user kept it. */
    @Serializable
    @SerialName("private_route_save")
    data class SavePrivateRoute(
        override val place: String = "",
        val draft: PrivateRouteDraft,
        val at: Long,
        val path: String,
        val uri: String,
        val json: String,
        val routeSignature: String? = null,
        val gpxHash: String? = null,
    ) : WriteOp

    /** Renames an existing private `route` post by writing a new version on the homeserver. */
    @Serializable
    @SerialName("private_route_rename")
    data class RenamePrivateRoute(
        override val place: String = "",
        val uri: String,
        val name: String,
    ) : WriteOp

    /** Deletes an existing private `route` post (every version in its folder). */
    @Serializable
    @SerialName("private_route_delete")
    data class DeletePrivateRoute(
        override val place: String = "",
        val uri: String,
        val name: String,
    ) : WriteOp
}

/** A write in the outbox, in the order it is sent. */
data class QueuedOp(
    val seq: Long,
    val op: WriteOp,
)

/**
 * What a write is about: the place's URI as the user had it, its name for lists of the user's own
 * places, and where it is, for the pin of a saved place on the map (null when the page does not know).
 * [pointPage]: the page is of a point of its own (a dropped pin, typed coordinates), so a save or list
 * keeps it as one ([OwnData.pointPlaces]).
 */
data class WriteTarget(
    val uri: String,
    val name: String?,
    val point: GeoPoint? = null,
    val pointPage: Boolean = false,
    /** What and where the place is ("Café · Napfgasse 4, 8001 Zürich"), kept for the line under its name on the Saved page. */
    val summary: String? = null,
    /** [summary] was taken while Pinakes could not be reached and no card was kept ([KeptSummary.partial]). */
    val summaryPartial: Boolean = false,
)

/** A bookmarked place selected for a batch action (such as removing several bookmarks). */
data class BookmarkActionTarget(
    val kept: Kept,
    val target: WriteTarget,
    val savedAt: Long = 0L,
)

/** What the user wanted to do when the app asked them to sign in first. */
enum class WriteIntent { Save, Tag, ConfirmCondition, Post, Photo, SleptHere, AddToList, TypedPost, AddLink }

/** A write that waits for the user to sign in. */
data class SignInFirst(
    val target: WriteTarget,
    val intent: WriteIntent,
    /** Set when the user tapped an existing tag chip while signed out, so it is applied right after sign-in. */
    val tagLabel: String? = null,
    /** Set when the user tapped Still there / Gone on a condition while signed out. */
    val confirmPostUri: String? = null,
    val confirmLabel: String? = null,
)

/** A photo ready to post: re-encoded on the phone, so it carries no metadata except, when [keptLocation], its GPS spot. */
class PreparedPhoto(
    val bytes: ByteArray,
    val mimeType: String,
    val width: Int,
    val height: Int,
    /** The photo had a GPS spot and it was kept (the user's Photo locations choice is Public). */
    val keptLocation: Boolean,
    /** The photo had a GPS spot and it was removed. */
    val removedLocation: Boolean,
) {
    /**
     * This photo without its GPS spot, for a post that must not say where it was taken to the metre
     * (a stay "Within about 100 m"): a prepared photo keeps its spot in its Exif (APP1) segment, so
     * dropping the JPEG's location-bearing segments removes it; the picture and its colour profile are
     * copied unchanged. Null when the bytes are not a JPEG laid out as expected, so the caller never
     * sends a photo it could not clean.
     */
    fun withoutLocation(): PreparedPhoto? {
        if (!keptLocation) return this
        val cleaned = jpegWithoutMetadata(bytes) ?: return null
        return PreparedPhoto(cleaned, mimeType, width, height, keptLocation = false, removedLocation = true)
    }
}

/** APP1 (Exif, XMP), APP13 (IPTC) and comment markers: the segments that can say where a photo was taken. */
private val LOCATION_SEGMENTS = setOf(0xE1, 0xED, 0xFE)

/**
 * [jpeg] without the segments that can say where it was taken: APP1 (Exif and XMP), APP13 (IPTC) and
 * comments; or null when it is not a well-formed JPEG up to its image data. The rest is kept as it is:
 * JFIF, the colour profile (APP2, which a wide-colour photo needs to keep its colours) and
 * everything from the start of the image data on.
 */
internal fun jpegWithoutMetadata(jpeg: ByteArray): ByteArray? {
    fun byteAt(i: Int) = jpeg[i].toInt() and 0xFF
    if (jpeg.size < 4 || byteAt(0) != 0xFF || byteAt(1) != 0xD8) return null
    // What is kept is never longer than the input.
    val out = ByteArray(jpeg.size)
    var size = 0

    fun keep(
        from: Int,
        to: Int,
    ) {
        jpeg.copyInto(out, size, from, to)
        size += to - from
    }
    keep(0, 2)
    var i = 2
    while (true) {
        if (i + 4 > jpeg.size || byteAt(i) != 0xFF) return null
        val marker = byteAt(i + 1)
        // Start of scan: the image data follows, with no more metadata segments to look for.
        if (marker == 0xDA) {
            keep(i, jpeg.size)
            return out.copyOf(size)
        }
        val length = (byteAt(i + 2) shl 8) or byteAt(i + 3)
        val end = i + 2 + length
        if (length < 2 || end > jpeg.size) return null
        if (marker !in LOCATION_SEGMENTS) keep(i, end)
        i = end
    }
}
