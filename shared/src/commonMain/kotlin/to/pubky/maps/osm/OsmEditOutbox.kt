package to.pubky.maps.osm

import app.cash.sqldelight.db.SqlDriver
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.osm.db.NoteOutboxDatabase
import to.pubky.maps.search.geoPointOrNull

/** Lifecycle state of a place correction or creation in `waiting_osm_edit`. */
@Serializable
enum class WaitingOsmEditStatus(
    val dbValue: String,
) {
    /** Waiting to be sent automatically (offline or transient server error). */
    Waiting("waiting"),

    /** Held until the same OpenStreetMap account signs in again (HTTP 401 or account mismatch). */
    NeedsSignIn("needs_sign_in"),

    /** Held for user review because live OpenStreetMap has conflicting tags. */
    Conflict("conflict"),

    /** Held for user review because a matching place already exists nearby on OpenStreetMap. */
    DuplicateNearby("duplicate_nearby"),

    /** Held after a place-creation upload got no answer/5xx/cut-off and nothing was found nearby yet. */
    MaybeSent("maybe_sent"),

    /** Held for user review because OpenStreetMap refused the edit. */
    Refused("refused"),

    /** Place was deleted on OpenStreetMap. */
    Deleted("deleted"),
    ;

    val autoRetry: Boolean get() = this == Waiting

    companion object {
        fun fromDb(value: String?): WaitingOsmEditStatus = entries.firstOrNull { it.dbValue == value } ?: Waiting
    }
}

/** Serializable form of [OsmNearbyPlace] stored in `waiting_osm_edit.conflict_json`. */
@Serializable
data class StoredOsmNearbyPlace(
    val osm: String,
    val name: String? = null,
    val categoryLabel: String? = null,
    val primaryKey: String? = null,
    val primaryValue: String? = null,
    val lat: Double,
    val lon: Double,
    val distanceMeters: Double,
    val tags: Map<String, String> = emptyMap(),
) {
    fun toNearbyPlace(): OsmNearbyPlace? {
        val parsed = osmIdOfRouteText(osm) ?: return null
        val point = geoPointOrNull(lat, lon) ?: return null
        if (!distanceMeters.isFinite() || distanceMeters < 0.0) return null
        return OsmNearbyPlace(
            osm = parsed,
            name = name,
            categoryLabel = categoryLabel,
            primaryKey = primaryKey,
            primaryValue = primaryValue,
            point = point,
            distanceMeters = distanceMeters,
            tags = tags,
        )
    }

    companion object {
        fun from(place: OsmNearbyPlace): StoredOsmNearbyPlace =
            StoredOsmNearbyPlace(
                osm = place.osm.routeText,
                name = place.name,
                categoryLabel = place.categoryLabel,
                primaryKey = place.primaryKey,
                primaryValue = place.primaryValue,
                lat = place.point.lat,
                lon = place.point.lon,
                distanceMeters = place.distanceMeters,
                tags = place.tags,
            )
    }
}

/** Persisted snapshot of a tag conflict or nearby duplicate match so tapping a held item restores Review. */
@Serializable
data class StoredOsmConflict(
    val liveVersion: Long? = null,
    val liveTags: Map<String, String>? = null,
    val conflicts: List<OsmTagConflict> = emptyList(),
    val nearbyPlaces: List<StoredOsmNearbyPlace> = emptyList(),
) {
    fun toAnswer(osm: OsmId): OsmEditAnswer.Conflict =
        OsmEditAnswer.Conflict(
            liveElement = liveTags?.let { OsmElementSnapshot(osm = osm, version = liveVersion ?: 0L, tags = it) },
            conflicts = conflicts,
        )

    companion object {
        fun from(answer: OsmEditAnswer.Conflict): StoredOsmConflict =
            StoredOsmConflict(
                liveVersion = answer.liveElement?.version,
                liveTags = answer.liveElement?.tags,
                conflicts = answer.conflicts,
            )

        fun fromNearby(answer: OsmEditAnswer.NearbyDuplicate): StoredOsmConflict =
            StoredOsmConflict(nearbyPlaces = answer.matches.map(StoredOsmNearbyPlace::from))
    }
}

internal const val OSM_SIGN_IN_ENDED_REASON = "Your OpenStreetMap sign-in ended. Sign in again to send."
internal const val OSM_WRONG_ACCOUNT_REASON = "Waiting for the OpenStreetMap account that wrote it."
internal const val OSM_CREATE_MAYBE_SENT_REASON = "Maybe already on the map. Check before you send again."

/** True when [account] belongs to the OpenStreetMap server and account (by user id or sign-in id) that wrote an item. */
internal fun osmAccountMatches(
    expectedServerUrl: String?,
    expectedUserId: Long?,
    expectedSignInId: String?,
    account: OsmAccountKey?,
): Boolean {
    val expectedServer = expectedServerUrl ?: return true
    if (account == null) return false
    if (ServerUrl.parse(account.serverUrl) != ServerUrl.parse(expectedServer)) return false
    if (expectedUserId != null && account.userId != null) return expectedUserId == account.userId
    if (expectedSignInId != null && account.signInId != null) return expectedSignInId == account.signInId
    return false
}

/** True when [auth] belongs to the OpenStreetMap server and account (by user id or sign-in id) that wrote an item. */
internal fun osmAccountMatches(
    expectedServerUrl: String?,
    expectedUserId: Long?,
    expectedSignInId: String?,
    auth: OsmNoteAuth?,
): Boolean = osmAccountMatches(expectedServerUrl, expectedUserId, expectedSignInId, auth?.accountKey())

internal enum class OutboxKeepResult {
    Kept,
    SignedOut,
    Failed,
}

/**
 * True when [current] still belongs to the same sign-in session as [expected] (same server, plus
 * matching `signInId` or `userId` when `signInId` is absent), so an explicit sign-out followed by a
 * fresh sign-in never inherits a previous session's in-flight write into the outbox.
 */
internal fun sameOsmSignInSession(
    expected: OsmNoteAuth,
    current: OsmNoteAuth?,
): Boolean {
    if (current == null) return false
    if (ServerUrl.parse(current.serverUrl) != ServerUrl.parse(expected.serverUrl)) return false
    if (expected.signInId != null || current.signInId != null) {
        return expected.signInId != null && expected.signInId == current.signInId
    }
    if (expected.userId != null || current.userId != null) {
        return expected.userId == current.userId
    }
    return expected.accessToken == current.accessToken
}

/** Picks the user ID for a queued item from [latestAuth] when it shares the same sign-in session as [authAtStart]. */
internal fun boundOsmUserId(
    authAtStart: OsmNoteAuth?,
    latestAuth: OsmNoteAuth?,
): Long? =
    if (
        latestAuth != null &&
        authAtStart != null &&
        ServerUrl.parse(latestAuth.serverUrl) == ServerUrl.parse(authAtStart.serverUrl) &&
        latestAuth.signInId != null &&
        latestAuth.signInId == authAtStart.signInId
    ) {
        latestAuth.userId ?: authAtStart.userId
    } else {
        authAtStart?.userId
    }

/** A place correction or creation queued while no OpenStreetMap server could be reached or held for attention. */
data class WaitingOsmEdit(
    val id: String,
    val target: OsmEditTarget?,
    val patch: OsmEditPatch,
    val comment: String,
    val surveyed: Boolean,
    val writtenAt: Long,
    val onItsWay: Boolean = false,
    val serverUrl: String? = null,
    val userId: Long? = null,
    val signInId: String? = null,
    val status: WaitingOsmEditStatus = WaitingOsmEditStatus.Waiting,
    val errorReason: String? = null,
    val conflict: StoredOsmConflict? = null,
    val createTarget: OsmCreateTarget? = null,
    val checkNearbyFirst: Boolean = false,
) {
    constructor(
        id: String,
        target: OsmEditTarget,
        patch: OsmEditPatch,
        comment: String,
        surveyed: Boolean,
        writtenAt: Long,
        onItsWay: Boolean = false,
        serverUrl: String? = null,
        userId: Long? = null,
        signInId: String? = null,
        status: WaitingOsmEditStatus = WaitingOsmEditStatus.Waiting,
        errorReason: String? = null,
        conflict: StoredOsmConflict? = null,
    ) : this(
        id = id,
        target = target,
        patch = patch,
        comment = comment,
        surveyed = surveyed,
        writtenAt = writtenAt,
        onItsWay = onItsWay,
        serverUrl = serverUrl,
        userId = userId,
        signInId = signInId,
        status = status,
        errorReason = errorReason,
        conflict = conflict,
        createTarget = null,
        checkNearbyFirst = false,
    )

    val isCreate: Boolean get() = createTarget != null

    val point: GeoPoint? get() = target?.point ?: createTarget?.point

    val placeLabel: String
        get() =
            target?.let { it.name ?: it.osm.routeText }
                ?: createTarget?.let { it.name?.trim()?.ifEmpty { null } ?: it.categoryLabel }
                ?: comment

    /** True when [account] belongs to the OpenStreetMap server and account that wrote this edit. */
    fun matchesAccount(account: OsmAccountKey?): Boolean = osmAccountMatches(serverUrl, userId, signInId, account)

    /** True when [auth] belongs to the OpenStreetMap server and account that wrote this edit. */
    fun matchesAccount(auth: OsmNoteAuth?): Boolean = matchesAccount(auth?.accountKey())

    fun toAnswer(): OsmEditAnswer =
        when (status) {
            WaitingOsmEditStatus.Waiting -> {
                OsmEditAnswer.Unreachable
            }

            WaitingOsmEditStatus.NeedsSignIn -> {
                OsmEditAnswer.Unauthorized
            }

            WaitingOsmEditStatus.Conflict -> {
                val osm = target?.osm
                if (osm != null && conflict != null) conflict.toAnswer(osm) else OsmEditAnswer.Conflict(null, emptyList())
            }

            WaitingOsmEditStatus.DuplicateNearby -> {
                OsmEditAnswer.NearbyDuplicate(conflict?.nearbyPlaces?.mapNotNull { it.toNearbyPlace() }.orEmpty())
            }

            WaitingOsmEditStatus.MaybeSent -> {
                OsmEditAnswer.MaybeSent
            }

            WaitingOsmEditStatus.Refused -> {
                OsmEditAnswer.Refused(errorReason ?: "Edit refused")
            }

            WaitingOsmEditStatus.Deleted -> {
                OsmEditAnswer.Deleted
            }
        }
}

/** A place correction applied optimistically on the phone so the place page shows it at once. */
data class LocalOsmEdit(
    val osm: OsmId,
    val patch: OsmEditPatch,
    /** True once OpenStreetMap took the edit; false while it waits in the outbox. */
    val sent: Boolean,
    val editedAt: Long,
)

/** A newly created OpenStreetMap place kept optimistically on the phone until the map catches up. */
data class LocalCreatedOsmPlace(
    val id: String,
    val point: GeoPoint,
    val osm: OsmId? = null,
    val tags: Map<String, String>,
    val sent: Boolean,
    val createdAt: Long,
)

/** Storage for queued OpenStreetMap edits and optimistic local place-page overrides. Calls block on disk. */
interface OsmEditOutbox {
    fun waiting(): List<WaitingOsmEdit>

    fun put(edit: WaitingOsmEdit)

    fun delete(id: String)

    fun setOnItsWay(
        id: String,
        onItsWay: Boolean,
    )

    fun setCheckNearbyFirst(
        id: String,
        checkNearbyFirst: Boolean,
    ) {}

    fun setUserId(
        id: String,
        userId: Long,
    ) {}

    fun setOutcome(
        id: String,
        status: WaitingOsmEditStatus,
        errorReason: String? = null,
        conflict: StoredOsmConflict? = null,
    ) {}

    fun deleteAllSignedIn(
        exceptIds: Set<String> = emptySet(),
        account: OsmAccountKey? = null,
    ) {}

    fun localEdits(): Map<OsmId, LocalOsmEdit> = emptyMap()

    fun putLocalEdit(edit: LocalOsmEdit) {}

    fun markLocalEditSent(osm: OsmId) {}

    fun deleteLocalEdit(osm: OsmId) {}

    fun deletePendingLocalEdits(exceptOsms: Set<OsmId> = emptySet()) {}

    fun localCreatedPlaces(): List<LocalCreatedOsmPlace> = emptyList()

    fun putLocalCreatedPlace(place: LocalCreatedOsmPlace) {}

    fun deleteLocalCreatedPlace(id: String) {}
}

private val patchJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

private val tagsMapSerializer = MapSerializer(String.serializer(), String.serializer())

internal fun encodeOsmTagsMap(tags: Map<String, String>): String = patchJson.encodeToString(tagsMapSerializer, tags)

internal fun decodeOsmTagsMap(raw: String): Map<String, String>? =
    try {
        patchJson.decodeFromString(tagsMapSerializer, raw)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

internal fun encodeOsmEditPatch(patch: OsmEditPatch): String = patchJson.encodeToString(OsmEditPatch.serializer(), patch)

internal fun decodeOsmEditPatch(raw: String): OsmEditPatch? =
    try {
        patchJson.decodeFromString(OsmEditPatch.serializer(), raw)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

internal fun encodeStoredOsmConflict(conflict: StoredOsmConflict): String =
    patchJson.encodeToString(StoredOsmConflict.serializer(), conflict)

internal fun decodeStoredOsmConflict(raw: String): StoredOsmConflict? =
    try {
        patchJson.decodeFromString(StoredOsmConflict.serializer(), raw)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

/** [OsmEditOutbox] stored in `note-outbox.db` alongside waiting map notes. */
class SqlOsmEditOutbox(
    driver: SqlDriver,
) : OsmEditOutbox {
    private val queries = NoteOutboxDatabase(driver).noteOutboxQueries

    override fun waiting(): List<WaitingOsmEdit> =
        queries
            .waitingOsmEdits()
            .executeAsList()
            .mapNotNull { row ->
                val patch = decodeOsmEditPatch(row.patch_json) ?: return@mapNotNull null
                val point =
                    if (row.lat != null && row.lon != null) {
                        geoPointOrNull(row.lat, row.lon) ?: return@mapNotNull null
                    } else {
                        null
                    }
                val isCreate = row.action == "create"
                val editTarget =
                    if (!isCreate) {
                        val osm = row.osm?.let(::osmIdOfRouteText) ?: return@mapNotNull null
                        val siteKind =
                            if (row.create_category_key != null && row.create_category_value != null) {
                                osmSiteKindOfTag(row.create_category_key, row.create_category_value)
                            } else {
                                null
                            }
                        OsmEditTarget(osm = osm, name = row.name, point = point, siteKind = siteKind)
                    } else {
                        null
                    }
                val createTarget =
                    if (isCreate) {
                        val createPt = point ?: return@mapNotNull null
                        val key = row.create_category_key ?: return@mapNotNull null
                        val value = row.create_category_value ?: return@mapNotNull null
                        OsmCreateTarget(
                            point = createPt,
                            name = row.name,
                            categoryLabel = row.create_category_label,
                            primaryKey = key,
                            primaryValue = value,
                            nearbyConfirmed = row.nearby_confirmed != 0L,
                            confirmedOsmIds =
                                row.confirmed_osm_ids
                                    ?.split(',')
                                    ?.filter { it.isNotEmpty() }
                                    ?.toSet()
                                    .orEmpty(),
                        )
                    } else {
                        null
                    }
                WaitingOsmEdit(
                    id = row.id,
                    target = editTarget,
                    patch = patch,
                    comment = row.comment,
                    surveyed = row.surveyed != 0L,
                    writtenAt = row.written_at,
                    onItsWay = row.on_its_way != 0L,
                    serverUrl = row.server_url,
                    userId = row.user_id,
                    signInId = row.sign_in_id,
                    status = WaitingOsmEditStatus.fromDb(row.status),
                    errorReason = row.error_reason,
                    conflict = row.conflict_json?.let(::decodeStoredOsmConflict),
                    createTarget = createTarget,
                    checkNearbyFirst = row.check_nearby_first != 0L,
                )
            }

    override fun put(edit: WaitingOsmEdit) {
        val create = edit.createTarget
        val editSiteTag = edit.target?.siteKind?.tag
        queries.putWaitingOsmEdit(
            id = edit.id,
            action = if (create != null) "create" else "edit",
            osm = edit.target?.osm?.routeText,
            name = edit.target?.name ?: create?.name,
            lat = edit.point?.lat,
            lon = edit.point?.lon,
            patch_json = encodeOsmEditPatch(edit.patch),
            comment = edit.comment,
            surveyed = if (edit.surveyed) 1L else 0L,
            written_at = edit.writtenAt,
            server_url = edit.serverUrl,
            user_id = edit.userId,
            sign_in_id = edit.signInId,
            status = edit.status.dbValue,
            error_reason = edit.errorReason,
            conflict_json = edit.conflict?.let(::encodeStoredOsmConflict),
            create_category_key = create?.primaryKey ?: editSiteTag?.key,
            create_category_value = create?.primaryValue ?: editSiteTag?.value,
            create_category_label = create?.categoryLabel,
            nearby_confirmed = if (create?.nearbyConfirmed == true) 1L else 0L,
            confirmed_osm_ids =
                create
                    ?.confirmedOsmIds
                    ?.takeIf { it.isNotEmpty() }
                    ?.sorted()
                    ?.joinToString(","),
            check_nearby_first = if (edit.checkNearbyFirst) 1L else 0L,
        )
    }

    override fun delete(id: String) {
        queries.deleteWaitingOsmEdit(id)
    }

    override fun setOnItsWay(
        id: String,
        onItsWay: Boolean,
    ) {
        queries.setOsmEditOnItsWay(if (onItsWay) 1L else 0L, id)
    }

    override fun setCheckNearbyFirst(
        id: String,
        checkNearbyFirst: Boolean,
    ) {
        queries.setOsmEditCheckNearby(if (checkNearbyFirst) 1L else 0L, id)
    }

    override fun setUserId(
        id: String,
        userId: Long,
    ) {
        queries.setOsmEditUserId(userId, id)
    }

    override fun setOutcome(
        id: String,
        status: WaitingOsmEditStatus,
        errorReason: String?,
        conflict: StoredOsmConflict?,
    ) {
        queries.transaction {
            queries.setOsmEditStatus(
                status = status.dbValue,
                error_reason = errorReason,
                conflict_json = conflict?.let(::encodeStoredOsmConflict),
                id = id,
            )
            if (status == WaitingOsmEditStatus.MaybeSent) {
                queries.setOsmEditCheckNearby(0L, id)
            }
        }
    }

    override fun deleteAllSignedIn(
        exceptIds: Set<String>,
        account: OsmAccountKey?,
    ) {
        queries.transaction {
            for (row in queries.waitingOsmEdits().executeAsList()) {
                if (
                    row.id !in exceptIds &&
                    (account == null || osmAccountMatches(row.server_url, row.user_id, row.sign_in_id, account))
                ) {
                    queries.deleteWaitingOsmEdit(row.id)
                }
            }
        }
    }

    override fun localEdits(): Map<OsmId, LocalOsmEdit> =
        queries
            .localOsmEdits()
            .executeAsList()
            .mapNotNull { row ->
                val osm = osmIdOfRouteText(row.osm) ?: return@mapNotNull null
                val patch = decodeOsmEditPatch(row.patch_json) ?: return@mapNotNull null
                osm to LocalOsmEdit(osm = osm, patch = patch, sent = row.sent != 0L, editedAt = row.edited_at)
            }.toMap()

    override fun putLocalEdit(edit: LocalOsmEdit) {
        queries.putLocalOsmEdit(
            osm = edit.osm.routeText,
            patch_json = encodeOsmEditPatch(edit.patch),
            sent = if (edit.sent) 1L else 0L,
            edited_at = edit.editedAt,
        )
    }

    override fun markLocalEditSent(osm: OsmId) {
        queries.markLocalOsmEditSent(osm.routeText)
    }

    override fun deleteLocalEdit(osm: OsmId) {
        queries.deleteLocalOsmEdit(osm.routeText)
    }

    override fun deletePendingLocalEdits(exceptOsms: Set<OsmId>) {
        val skip = exceptOsms.mapTo(HashSet()) { it.routeText }
        queries.transaction {
            for (row in queries.localOsmEdits().executeAsList()) {
                if (row.sent == 0L && row.osm !in skip) queries.deleteLocalOsmEdit(row.osm)
            }
        }
    }

    override fun localCreatedPlaces(): List<LocalCreatedOsmPlace> =
        queries
            .localCreatedOsmPlaces()
            .executeAsList()
            .mapNotNull { row ->
                val point = geoPointOrNull(row.lat, row.lon) ?: return@mapNotNull null
                val tags = decodeOsmTagsMap(row.tags_json) ?: return@mapNotNull null
                val osm = row.osm?.let(::osmIdOfRouteText)
                LocalCreatedOsmPlace(
                    id = row.id,
                    point = point,
                    osm = osm,
                    tags = tags,
                    sent = row.sent != 0L,
                    createdAt = row.created_at,
                )
            }

    override fun putLocalCreatedPlace(place: LocalCreatedOsmPlace) {
        queries.putLocalCreatedOsmPlace(
            id = place.id,
            lat = place.point.lat,
            lon = place.point.lon,
            osm = place.osm?.routeText,
            tags_json = encodeOsmTagsMap(place.tags),
            sent = if (place.sent) 1L else 0L,
            created_at = place.createdAt,
        )
    }

    override fun deleteLocalCreatedPlace(id: String) {
        queries.deleteLocalCreatedOsmPlace(id)
    }
}
