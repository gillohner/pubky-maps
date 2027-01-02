package to.pubky.maps.write

import to.pubky.maps.account.CoreFailure
import to.pubky.maps.account.mapped
import to.pubky.maps.account.parseTag
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.core.BuiltObject
import to.pubky.maps.core.CollectionEdit
import to.pubky.maps.core.CollectionItem
import to.pubky.maps.core.ConditionState
import to.pubky.maps.core.CoreException
import to.pubky.maps.core.FoundSpot
import to.pubky.maps.core.HazardType
import to.pubky.maps.core.ListOptions
import to.pubky.maps.core.NewPhoto
import to.pubky.maps.core.OwnCollection
import to.pubky.maps.core.PaymentMethod
import to.pubky.maps.core.PhotoAttachment
import to.pubky.maps.core.PrivateRoute
import to.pubky.maps.core.PubkyMapsCore
import to.pubky.maps.core.RouteActivity
import to.pubky.maps.core.RouteWaypointDraft
import to.pubky.maps.core.TypedPostDraft
import to.pubky.maps.core.buildCollectionCoverFile
import to.pubky.maps.core.buildPhotoFile
import to.pubky.maps.core.buildPhotoPost
import to.pubky.maps.core.buildPrivateRoute
import to.pubky.maps.core.buildReview
import to.pubky.maps.core.buildTypedPost
import to.pubky.maps.core.maxPostAttachments
import to.pubky.maps.core.normalizePlaceUri
import to.pubky.maps.routes.PrivateRouteActivity
import to.pubky.maps.routes.PrivateRouteDraft
import to.pubky.maps.routes.PrivateRouteRecord
import to.pubky.maps.routes.PrivateRouteWaypoint
import to.pubky.maps.core.PrivateRouteDraft as CorePrivateRouteDraft
import to.pubky.maps.core.buildList as coreBuildList

/**
 * [PubkyWrites] on the Rust core's UniFFI bindings: every object comes from the core's spec builders.
 * The builders and [normalize] need no core; [core] is asked for only by a call to the homeserver,
 * so a user who never signs in makes the app build no core (no DHT node).
 */
class UniffiPubkyWrites(
    private val core: suspend () -> PubkyMapsCore,
) : PubkyWrites {
    override suspend fun tag(
        place: String,
        label: String,
    ): CachedTag =
        mapped {
            val built = core().tagPlace(place, label)
            parseTag(built.path, built.json.encodeToByteArray()) ?: throw CoreFailure.Other("the core built an unreadable tag")
        }

    override suspend fun untag(
        place: String,
        label: String,
    ) = mapped { core().untagPlace(place, label) }

    override val maxPhotoAttachments: Int
        get() = maxPostAttachments().toInt()

    override fun buildPost(
        author: String,
        place: String,
        text: String,
    ): BuiltWrite = mapped { buildReview(author, place, text).toWrite() }

    override fun buildPhotos(
        author: String,
        place: String,
        photos: List<PhotoAttachmentInput>,
        caption: String?,
    ): BuiltPhotoSet =
        mapped {
            val builtFiles = photos.map { item -> buildPhotoFile(author, item.image, item.mimeType) }
            val attachments =
                builtFiles.mapIndexed { index, file ->
                    PhotoAttachment(fileUri = file.uri, alt = photos[index].alt)
                }
            BuiltPhotoSet(
                filePaths = builtFiles.map { it.path },
                post = buildPhotoPost(author, place, attachments, caption).toWrite(),
            )
        }

    override fun buildCoverFile(
        author: String,
        image: ByteArray,
        mimeType: String,
        private: Boolean,
    ): BuiltCoverFile =
        mapped {
            val built = buildCollectionCoverFile(author, image, mimeType, private)
            BuiltCoverFile(path = built.path, uri = built.uri)
        }

    private fun coverFileAddress(uri: String): Pair<String, String>? {
        val rest = uri.removePrefix("pubky://")
        if (rest == uri) return null
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val owner = rest.substring(0, slash)
        val path = rest.substring(slash)
        val supported =
            path.startsWith("/pub/social/v1/files/") ||
                path.startsWith("/priv/pubky.maps/covers/") ||
                path.startsWith("/pub/pubky.maps/covers/") ||
                path.startsWith("/priv/social/v1/files/")
        if (!supported) return null
        return owner to path
    }

    private fun isAppCoverPath(path: String): Boolean =
        path.startsWith("/priv/pubky.maps/covers/") || path.startsWith("/pub/pubky.maps/covers/")

    override suspend fun readFile(uri: String): ByteArray? {
        val (owner, path) = coverFileAddress(uri) ?: return null
        return try {
            mapped {
                val c = core()
                if (path.startsWith("/priv/")) {
                    if (c.currentSession()?.publicKey == owner) c.get(path) else null
                } else {
                    try {
                        c.publicGetBounded(uri, MAX_COLLECTION_COVER_BYTES.toULong())
                    } catch (e: CoreException.NotFound) {
                        throw e
                    } catch (e: CoreException) {
                        // Public file of the signed-in user may still be readable via own storage.
                        if (c.currentSession()?.publicKey == owner) c.get(path) else throw e
                    }
                }
            }
        } catch (_: CoreFailure.NotFound) {
            null
        } catch (_: CoreFailure.Other) {
            null
        }
    }

    override suspend fun deleteFile(uri: String) {
        val (owner, path) = coverFileAddress(uri) ?: return
        if (!isAppCoverPath(path)) {
            throw CoreFailure.Other("refusing to delete shared file outside app covers")
        }
        mapped {
            val c = core()
            if (c.currentSession()?.publicKey != owner) {
                throw CoreFailure.Auth("not signed in as the cover owner")
            }
            c.delete(path)
        }
    }

    override fun buildList(
        author: String,
        name: String,
        description: String?,
        places: List<String>,
        private: Boolean,
    ): BuiltWrite = mapped { coreBuildList(author, name, description, places.map { CollectionItem(it, null) }, private).toWrite() }

    override fun buildTypedPost(
        author: String,
        place: String,
        draft: TypedDraft,
    ): BuiltWrite = mapped { buildTypedPost(author, place, draft.toCore()).toWrite() }

    override suspend fun putTypedPost(
        path: String,
        json: String,
    ) = mapped { core().putTypedPost(path, json) }

    override suspend fun deleteTypedPost(uri: String) = mapped { core().deleteTypedPost(uri) }

    override fun buildPrivateRoute(
        author: String,
        draft: PrivateRouteDraft,
    ): BuiltWrite = mapped { buildPrivateRoute(author, draft.toCore()).toWrite() }

    override suspend fun putPrivateRoute(
        path: String,
        json: String,
    ) = mapped { core().putPrivateRoute(path, json) }

    override suspend fun renamePrivateRoute(
        uri: String,
        name: String,
    ): PrivateRouteRecord = mapped { core().renamePrivateRoute(uri, name).toRecord() }

    override suspend fun deletePrivateRoute(uri: String) = mapped { core().deletePrivateRoute(uri) }

    override suspend fun privateRoutes(
        limit: Int,
        knownEditIds: Map<String, String>,
    ): PrivateRouteScanResult =
        mapped {
            val scan = core().listPrivateRoutes(limit.coerceIn(1, 500).toUInt(), knownEditIds)
            PrivateRouteScanResult(
                routes = scan.routes.map { it.toRecord() },
                unchangedIds = scan.unchangedIds.toSet(),
                unreadable = scan.unreadable.toInt(),
            )
        }

    override suspend fun put(
        path: String,
        json: String,
    ) = mapped { core().put(path, json.encodeToByteArray()) }

    override suspend fun putFile(
        path: String,
        bytes: ByteArray,
    ) = mapped {
        val core = core()
        if (!core.exists(path)) core.put(path, bytes)
    }

    override suspend fun editList(
        listUri: String,
        place: String,
        remove: Boolean,
    ): OwnList {
        val (private, id) = listAddress(listUri) ?: throw CoreFailure.Other("not a collection: $listUri")
        val edit = if (remove) CollectionEdit.Remove(place) else CollectionEdit.Add(place, null)
        return mapped { core().editCollection(id, edit, private).toOwnList() }
    }

    override suspend fun editListMany(
        listUri: String,
        places: List<String>,
        remove: Boolean,
    ): OwnList {
        val (private, id) = listAddress(listUri) ?: throw CoreFailure.Other("not a collection: $listUri")
        val edit = if (remove) CollectionEdit.RemoveMany(places) else CollectionEdit.AddMany(places)
        return mapped { core().editCollection(id, edit, private).toOwnList() }
    }

    override suspend fun reviseList(
        listUri: String,
        revision: CollectionRevision,
    ): OwnList {
        val (private, id) = listAddress(listUri) ?: throw CoreFailure.Other("not a collection: $listUri")
        val edit =
            CollectionEdit.Revise(
                name = revision.name,
                setDescription = revision.setDescription,
                description = revision.description,
                setCoverImage = revision.setCoverImage,
                coverImage = revision.coverImage,
                order = revision.order,
                notes = revision.notes.map { (uri, note) -> CollectionItem(uri, note) },
            )
        return mapped { core().editCollection(id, edit, private).toOwnList() }
    }

    override suspend fun deleteList(listUri: String) {
        val (private, id) = listAddress(listUri) ?: throw CoreFailure.Other("not a collection: $listUri")
        val root = if (private) "/priv" else "/pub"
        val dir = "$root/social/v1/posts/$id/"
        mapped {
            val core = core()
            var prev = emptyList<String>()
            while (true) {
                val page =
                    try {
                        core.list(dir, ListOptions(limit = 100u, reverse = false, shallow = false))
                    } catch (_: CoreException.NotFound) {
                        return@mapped
                    }
                val paths = page.entries.map { it.path }
                if (paths.isEmpty()) return@mapped
                if (paths == prev) throw CoreFailure.Other("could not delete collection $listUri")
                prev = paths
                paths.forEach { path -> core.delete(path) }
            }
        }
    }

    override suspend fun editPost(
        postUri: String,
        text: String,
        keepAttachments: List<EditPostAttachment>?,
        addPhotos: List<PhotoAttachmentInput>,
        baseAttachments: List<String>?,
    ): CachedOwnPost =
        mapped {
            val updated =
                core().editPost(
                    uri = postUri,
                    text = text,
                    keepAttachments = keepAttachments?.map { PhotoAttachment(fileUri = it.fileUri, alt = it.alt) },
                    addPhotos =
                        addPhotos.map { item ->
                            NewPhoto(image = item.image, mimeType = item.mimeType, alt = item.alt)
                        },
                    baseAttachments = baseAttachments,
                )
            CachedOwnPost(
                uri = updated.uri,
                place = updated.place,
                kind = updated.kind,
                text = updated.content,
                at = updated.at,
                attachments = updated.attachments,
                attachmentAlts = updated.attachmentAlts,
            )
        }

    override suspend fun deletePost(uri: String) = mapped { core().deletePost(uri) }

    override suspend fun lists(
        private: Boolean,
        skip: List<String>,
    ): ListScan =
        mapped {
            val scan = core().listCollections(private, skip)
            ListScan(
                lists = scan.collections.map { it.toOwnList() },
                otherPostIds = scan.otherPostIds,
                unreadPostIds = scan.unreadPostIds,
                posts =
                    scan.posts.map { post ->
                        CachedOwnPost(
                            uri = post.uri,
                            place = post.place,
                            kind = post.kind,
                            text = post.content,
                            at = post.at,
                            attachments = post.attachments,
                            attachmentAlts = post.attachmentAlts,
                        )
                    },
                ratings =
                    scan.ratings.map { rating ->
                        OwnTypedPost(
                            place = rating.place,
                            draft = TypedDraft.Rating(rating.rating.toInt(), rating.text),
                            at = rating.at,
                            uri = rating.uri,
                        )
                    },
                complete = scan.complete,
                oldestScannedId = scan.oldestScannedId,
            )
        }

    override suspend fun save(place: String): CachedBookmark =
        mapped {
            val built = core().bookmarkPlace(place)
            CachedBookmark(path = built.path, place = normalize(place))
        }

    override suspend fun unsave(place: String) = mapped { core().removeBookmark(place) }

    override fun normalize(place: String): String =
        try {
            normalizePlaceUri(place)
        } catch (_: CoreException) {
            place
        }
}

/**
 * A list as the core read it from the homeserver, its description (written here or on pubky.app) kept.
 * The core gives only a list's places in its items; the other items are counted, never shown or dropped.
 * An edit that took the last place out of a list that also holds other links leaves it shown with no
 * places until the next scan leaves it out, so the user can still tick it again in Add to collection; a
 * list with no items at all stays.
 */
internal fun OwnCollection.toOwnList() =
    OwnList(
        uri = uri,
        kept = if (private) Kept.Private else Kept.Public,
        name = name,
        items = items.map { it.uri },
        description = listDescription(description),
        otherItems = otherItems.toInt(),
        notes = items.mapNotNull { item -> listItemNote(item.note)?.let { item.uri to it } }.toMap(),
        coverImage = coverImage?.trim()?.takeIf { it.isNotEmpty() },
    )

private fun BuiltObject.toWrite() = BuiltWrite(path = path, uri = uri, json = json)

/** A typed post's draft as the core takes it. */
internal fun TypedDraft.toCore(): TypedPostDraft =
    when (this) {
        is TypedDraft.Paid -> {
            TypedPostDraft.Payment(
                accepted = accepted,
                methods = methods.map { it.toCore() },
                note = note,
            )
        }

        is TypedDraft.Condition -> {
            TypedPostDraft.Condition(about, state.toCore(), note, expiresAtMs = null)
        }

        is TypedDraft.Hazard -> {
            TypedPostDraft.Hazard(
                hazardType = type.toCore(),
                heading = heading?.toUShort(),
                note = note,
                expiresAtMs = null,
            )
        }

        is TypedDraft.Rating -> {
            TypedPostDraft.Rating(rating.coerceIn(0, 255).toUByte(), text)
        }

        is TypedDraft.Facts -> {
            TypedPostDraft.Facts(tags, note)
        }

        is TypedDraft.Found -> {
            TypedPostDraft.Found(
                scientificName = scientificName,
                vernacularName = vernacularName,
                individualCount = count?.coerceAtLeast(0)?.toUInt(),
                eventDate = eventDate,
                embed = embed,
                note = note,
                spot =
                    when (val where = where) {
                        FoundWhere.Place -> FoundSpot.Place
                        is FoundWhere.Coarse -> FoundSpot.Coarse(where.point.lat, where.point.lon)
                        is FoundWhere.Exact -> FoundSpot.Exact(where.point.lat, where.point.lon)
                    },
            )
        }
    }

internal fun PaidHow.toCore(): PaymentMethod =
    when (this) {
        PaidHow.Lightning -> PaymentMethod.LIGHTNING
        PaidHow.LightningContactless -> PaymentMethod.LIGHTNING_CONTACTLESS
        PaidHow.Onchain -> PaymentMethod.ONCHAIN
    }

internal fun ConditionIs.toCore(): ConditionState =
    when (this) {
        ConditionIs.Ok -> ConditionState.OK
        ConditionIs.Closed -> ConditionState.CLOSED
        ConditionIs.Dirty -> ConditionState.DIRTY
        ConditionIs.Broken -> ConditionState.BROKEN
        ConditionIs.Dry -> ConditionState.DRY
        ConditionIs.Blocked -> ConditionState.BLOCKED
        ConditionIs.Muddy -> ConditionState.MUDDY
        ConditionIs.Icy -> ConditionState.ICY
        ConditionIs.Snow -> ConditionState.SNOW
    }

internal fun HazardKind.toCore(): HazardType =
    when (this) {
        HazardKind.Accident -> HazardType.ACCIDENT
        HazardKind.Closure -> HazardType.CLOSURE
        HazardKind.Roadworks -> HazardType.ROADWORKS
        HazardKind.Obstacle -> HazardType.OBSTACLE
        HazardKind.Congestion -> HazardType.CONGESTION
        HazardKind.Ice -> HazardType.ICE
        HazardKind.Flooding -> HazardType.FLOODING
        HazardKind.PoorVisibility -> HazardType.POOR_VISIBILITY
        HazardKind.Police -> HazardType.POLICE
        HazardKind.SpeedCamera -> HazardType.SPEED_CAMERA
        HazardKind.Other -> HazardType.OTHER
    }

internal fun PrivateRouteDraft.toCore(): CorePrivateRouteDraft =
    CorePrivateRouteDraft(
        name = name,
        activity = activity.toCore(),
        waypoints = waypoints.map { RouteWaypointDraft(uri = it.uri, name = it.name) },
        line = line,
        distanceM = distanceMeters,
        ascentM = ascentMeters,
        descentM = descentMeters,
        durationS = durationSeconds,
        recorded = recorded,
        note = note,
    )

internal fun PrivateRouteActivity.toCore(): RouteActivity =
    when (this) {
        PrivateRouteActivity.Hiking -> RouteActivity.HIKING
        PrivateRouteActivity.Foot -> RouteActivity.FOOT
        PrivateRouteActivity.Running -> RouteActivity.RUNNING
        PrivateRouteActivity.Bicycle -> RouteActivity.BICYCLE
        PrivateRouteActivity.Mtb -> RouteActivity.MTB
        PrivateRouteActivity.Horse -> RouteActivity.HORSE
        PrivateRouteActivity.Ski -> RouteActivity.SKI
        PrivateRouteActivity.Road -> RouteActivity.ROAD
    }

internal fun RouteActivity.toApp(): PrivateRouteActivity =
    when (this) {
        RouteActivity.HIKING -> PrivateRouteActivity.Hiking
        RouteActivity.FOOT -> PrivateRouteActivity.Foot
        RouteActivity.RUNNING -> PrivateRouteActivity.Running
        RouteActivity.BICYCLE -> PrivateRouteActivity.Bicycle
        RouteActivity.MTB -> PrivateRouteActivity.Mtb
        RouteActivity.HORSE -> PrivateRouteActivity.Horse
        RouteActivity.SKI -> PrivateRouteActivity.Ski
        RouteActivity.ROAD -> PrivateRouteActivity.Road
    }

internal fun PrivateRoute.toRecord(): PrivateRouteRecord =
    PrivateRouteRecord(
        uri = uri,
        path = path,
        id = id,
        editId = editId,
        createdAtMs = createdAtMs,
        draft =
            PrivateRouteDraft(
                name = name,
                activity = activity.toApp(),
                waypoints = waypoints.map { PrivateRouteWaypoint(uri = it.uri, name = it.name) },
                line = line,
                distanceMeters = distanceM,
                ascentMeters = ascentM,
                descentMeters = descentM,
                durationSeconds = durationS,
                recorded = recorded,
                note = note,
            ),
    )
