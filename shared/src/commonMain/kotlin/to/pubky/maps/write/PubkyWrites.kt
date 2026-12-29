package to.pubky.maps.write

import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.routes.PrivateRouteDraft
import to.pubky.maps.routes.PrivateRouteRecord

/**
 * The Rust core's writes about places, as the app uses them. Every object is built and validated by
 * the core's spec builders (ids, paths, validation come from pubky-social-specs); nothing here builds
 * a path or an id by hand. On Android it wraps the UniFFI bindings; tests use a fake. Every `suspend`
 * function talks to the user's homeserver and throws [to.pubky.maps.account.CoreFailure].
 */
interface PubkyWrites {
    /** Tags [place] with [label] (`/pub/social/v1/tags/…`); an identical stored tag is not written again. */
    suspend fun tag(
        place: String,
        label: String,
    ): CachedTag

    /** Deletes the user's tag [label] on [place]; a tag that is not there is no error. */
    suspend fun untag(
        place: String,
        label: String,
    )

    /**
     * A post about [place] by [author]: a `note` whose `parent` is the place. Built (its id minted)
     * now, so it can wait in the outbox and is sent with [put] to this same path, however often.
     */
    fun buildPost(
        author: String,
        place: String,
        text: String,
    ): BuiltWrite

    /** Maximum photos allowed in one photo post, from the Rust core's spec limits. */
    val maxPhotoAttachments: Int

    /**
     * One photo post of [place] attaching all [photos] (each JPEG, PNG or WebP with metadata
     * stripped). Returns all uploaded file paths in order alongside the single `image` post.
     */
    fun buildPhotos(
        author: String,
        place: String,
        photos: List<PhotoAttachmentInput>,
        caption: String?,
    ): BuiltPhotoSet

    /**
     * A photo of [place]: the file's address (from the bytes' hash) and an `image` post with `embed`
     * = the place and the file attached. [image] is JPEG, PNG or WebP with its metadata stripped.
     */
    fun buildPhoto(
        author: String,
        place: String,
        image: ByteArray,
        mimeType: String,
        alt: String?,
        caption: String?,
    ): BuiltPhoto {
        val built = buildPhotos(author, place, listOf(PhotoAttachmentInput(image, mimeType, alt)), caption)
        return BuiltPhoto(filePath = built.filePaths.single(), post = built.post)
    }

    /**
     * A collection cover photo's remote path (`/pub/social/v1/files/<hash>.<ext>` when public, or
     * `/priv/pubky.maps/covers/<hash>.<ext>` when [private]) and `pubky://` URI.
     */
    fun buildCoverFile(
        author: String,
        image: ByteArray,
        mimeType: String,
        private: Boolean,
    ): BuiltCoverFile = throw UnsupportedOperationException("cover uploads are not supported in this test fake")

    /**
     * Reads a stored file URI (`pubky://<owner>/{pub/social/v1/files|priv/pubky.maps/covers|priv/social/v1/files}/<name>`)
     * for caching collection covers locally; returns null when missing or unsupported.
     */
    suspend fun readFile(uri: String): ByteArray? = null

    /**
     * Deletes one of the user's own uploaded cover files; a file that is already gone is no error.
     */
    suspend fun deleteFile(uri: String) {}

    /** A list holding [places], with [description] when not null: public under `/pub`, [private] under `/priv`. */
    fun buildList(
        author: String,
        name: String,
        description: String?,
        places: List<String>,
        private: Boolean,
    ): BuiltWrite

    /**
     * A typed post (experimental) about [place] by [author]: a `maps` post under `/pub/maps/v1/posts/`,
     * built and checked by the core with the specs' `maps` kinds, its id minted now, so it can wait in
     * the outbox and is sent with [putTypedPost] to this same path.
     */
    fun buildTypedPost(
        author: String,
        place: String,
        draft: TypedDraft,
    ): BuiltWrite

    /**
     * Writes a typed post built by [buildTypedPost]. Refused ([to.pubky.maps.account.CoreFailure.Other])
     * when the sign-in does not allow typed posts.
     */
    suspend fun putTypedPost(
        path: String,
        json: String,
    )

    /** Deletes the user's typed post [uri] with every version of it; one that is gone is no error. */
    suspend fun deleteTypedPost(uri: String)

    /** Builds a private `route` post under `/priv/maps/v1/posts/` for [author]. */
    fun buildPrivateRoute(
        author: String,
        draft: PrivateRouteDraft,
    ): BuiltWrite = throw UnsupportedOperationException("private routes are not supported in this test fake")

    /** Writes a private `route` post built by [buildPrivateRoute] to `/priv/maps/v1/posts/`. */
    suspend fun putPrivateRoute(
        path: String,
        json: String,
    ) {}

    /** Renames a private `route` post at [uri] by writing a new version on the homeserver. */
    suspend fun renamePrivateRoute(
        uri: String,
        name: String,
    ): PrivateRouteRecord = throw UnsupportedOperationException("private routes are not supported in this test fake")

    /** Deletes a private `route` post at [uri] with every version of it; one that is gone is no error. */
    suspend fun deletePrivateRoute(uri: String) {}

    /** Lists the signed-in user's private `route` posts under `/priv/maps/v1/posts/`, skipping unchanged [knownEditIds]. */
    suspend fun privateRoutes(
        limit: Int = 500,
        knownEditIds: Map<String, String> = emptyMap(),
    ): PrivateRouteScanResult = PrivateRouteScanResult(emptyList(), emptySet())

    /** Writes a built object to the user's homeserver. */
    suspend fun put(
        path: String,
        json: String,
    )

    /** Uploads a file unless it is already there (files are named by their content). */
    suspend fun putFile(
        path: String,
        bytes: ByteArray,
    )

    /**
     * Adds [place] to, or with [remove] removes it from, the newest version of the list [listUri] (the
     * core reads that version from the homeserver, never from an indexer).
     */
    suspend fun editList(
        listUri: String,
        place: String,
        remove: Boolean,
    ): OwnList

    /**
     * Adds all [places] to, or with [remove] removes them from, the newest version of [listUri] in
     * one collection version.
     */
    suspend fun editListMany(
        listUri: String,
        places: List<String>,
        remove: Boolean,
    ): OwnList

    /**
     * Revises the newest version of [listUri]: title, description, item order and/or per-item notes
     * (the core reads that version from the homeserver, never from an indexer).
     */
    suspend fun reviseList(
        listUri: String,
        revision: CollectionRevision,
    ): OwnList

    /** Deletes the collection post at [listUri] with every version of it; one that is gone is no error. */
    suspend fun deleteList(listUri: String)

    /**
     * Edits the user's public `note` or `image` post at [postUri] by uploading [addPhotos] and
     * writing a new version on the homeserver; returns the updated post. When [baseAttachments] is
     * provided alongside [keepAttachments], any attachment added concurrently on the homeserver
     * since that snapshot is preserved.
     */
    suspend fun editPost(
        postUri: String,
        text: String,
        keepAttachments: List<EditPostAttachment>?,
        addPhotos: List<PhotoAttachmentInput>,
        baseAttachments: List<String>? = null,
    ): CachedOwnPost = throw UnsupportedOperationException("editPost not supported")

    /** Deletes the user's public `note` or `image` post at [uri] with every version of it; one that is gone is no error. */
    suspend fun deletePost(uri: String) {}

    /** The user's lists in `/pub` (or [private]: `/priv`), reading no post in [skip]. */
    suspend fun lists(
        private: Boolean,
        skip: List<String>,
    ): ListScan

    /** Saves [place] privately (`/priv/social/v1/bookmarks/`). */
    suspend fun save(place: String): CachedBookmark

    /** Removes the saved [place]; one that is not saved is no error. */
    suspend fun unsave(place: String)

    /** [place] spelled as the core stores it (OSM URLs canonical, `geo:` rounded); [place] itself when it is not a place URI. */
    fun normalize(place: String): String
}

/** An object built by the core's spec builders, ready to PUT. */
data class BuiltWrite(
    val path: String,
    val uri: String,
    val json: String,
)

/** One photo attached to a multi-photo post: image bytes (metadata stripped), MIME type, and optional alt text. */
class PhotoAttachmentInput(
    val image: ByteArray,
    val mimeType: String,
    val alt: String?,
)

/** A photo post and the paths of all files it attaches, in attachment order. */
data class BuiltPhotoSet(
    val filePaths: List<String>,
    val post: BuiltWrite,
)

/** A photo post and the path of the file it attaches. */
data class BuiltPhoto(
    val filePath: String,
    val post: BuiltWrite,
)

/** A collection cover photo's upload path and `pubky://` URI. */
data class BuiltCoverFile(
    val path: String,
    val uri: String,
)

/** Result of scanning private `route` posts under `/priv/maps/v1/posts/`. */
data class PrivateRouteScanResult(
    val routes: List<PrivateRouteRecord>,
    val unchangedIds: Set<String> = emptySet(),
    val unreadable: Int = 0,
    val complete: Boolean = true,
)

/** The lists, place posts and place ratings found in one root, and the posts read that are none of them (pass as `skip`). */
data class ListScan(
    val lists: List<OwnList>,
    val otherPostIds: List<String>,
    /** Posts whose folder could not be read now: what was known of them stays, the next scan tries again. */
    val unreadPostIds: List<String> = emptyList(),
    /** Public `note` and `image` posts about places, newest first. */
    val posts: List<CachedOwnPost> = emptyList(),
    /** Public social `rating` posts about places, newest first. */
    val ratings: List<OwnTypedPost> = emptyList(),
    /** True when the listing reached the end without stopping at the scan cap. */
    val complete: Boolean = true,
    /** Oldest post id in the scanned batch, when any post folder was scanned; older cached items stay when ![complete]. */
    val oldestScannedId: String? = null,
)
