package to.pubky.maps.osm

import app.cash.sqldelight.db.SqlDriver
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.osm.db.NoteOutboxDatabase

/** Lifecycle state of a place correction in `waiting_osm_edit`. */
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

/** Persisted snapshot of a tag conflict so tapping a held edit in Settings restores the Conflict view. */
@Serializable
data class StoredOsmConflict(
    val liveVersion: Long? = null,
    val liveTags: Map<String, String>? = null,
    val conflicts: List<OsmTagConflict> = emptyList(),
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
    }
}

internal const val OSM_SIGN_IN_ENDED_REASON = "Your OpenStreetMap sign-in ended. Sign in again to send."
internal const val OSM_WRONG_ACCOUNT_REASON = "Waiting for the OpenStreetMap account that wrote it."

/** True when [auth] belongs to the OpenStreetMap server and account (by user id or sign-in id) that wrote an item. */
internal fun osmAccountMatches(
    expectedServerUrl: String?,
    expectedUserId: Long?,
    expectedSignInId: String?,
    auth: OsmNoteAuth?,
): Boolean {
    val expectedServer = expectedServerUrl ?: return true
    if (auth == null) return false
    if (ServerUrl.parse(auth.serverUrl) != ServerUrl.parse(expectedServer)) return false
    if (expectedUserId != null && auth.userId != null) return expectedUserId == auth.userId
    if (expectedSignInId != null && auth.signInId != null) return expectedSignInId == auth.signInId
    return false
}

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

/** A place correction queued while no OpenStreetMap server could be reached or held for attention. */
data class WaitingOsmEdit(
    val id: String,
    val target: OsmEditTarget,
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
) {
    /** True when [auth] belongs to the OpenStreetMap server and account that wrote this edit. */
    fun matchesAccount(auth: OsmNoteAuth?): Boolean = osmAccountMatches(serverUrl, userId, signInId, auth)

    fun toAnswer(): OsmEditAnswer =
        when (status) {
            WaitingOsmEditStatus.Waiting -> OsmEditAnswer.Unreachable
            WaitingOsmEditStatus.NeedsSignIn -> OsmEditAnswer.Unauthorized
            WaitingOsmEditStatus.Conflict -> conflict?.toAnswer(target.osm) ?: OsmEditAnswer.Conflict(null, emptyList())
            WaitingOsmEditStatus.Refused -> OsmEditAnswer.Refused(errorReason ?: "Edit refused")
            WaitingOsmEditStatus.Deleted -> OsmEditAnswer.Deleted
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

/** Storage for queued OpenStreetMap edits and optimistic local place-page overrides. Calls block on disk. */
interface OsmEditOutbox {
    fun waiting(): List<WaitingOsmEdit>

    fun put(edit: WaitingOsmEdit)

    fun delete(id: String)

    fun setOnItsWay(
        id: String,
        onItsWay: Boolean,
    )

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

    fun deleteAllSignedIn(exceptIds: Set<String> = emptySet()) {}

    fun localEdits(): Map<OsmId, LocalOsmEdit> = emptyMap()

    fun putLocalEdit(edit: LocalOsmEdit) {}

    fun markLocalEditSent(osm: OsmId) {}

    fun deleteLocalEdit(osm: OsmId) {}

    fun deletePendingLocalEdits(exceptOsms: Set<OsmId> = emptySet()) {}
}

private val patchJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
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
                val osm = osmIdOfRouteText(row.osm) ?: return@mapNotNull null
                val patch = decodeOsmEditPatch(row.patch_json) ?: return@mapNotNull null
                val point = if (row.lat != null && row.lon != null) GeoPoint(row.lat, row.lon) else null
                WaitingOsmEdit(
                    id = row.id,
                    target = OsmEditTarget(osm = osm, name = row.name, point = point),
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
                )
            }

    override fun put(edit: WaitingOsmEdit) {
        queries.putWaitingOsmEdit(
            id = edit.id,
            osm = edit.target.osm.routeText,
            name = edit.target.name,
            lat = edit.target.point?.lat,
            lon = edit.target.point?.lon,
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
        queries.setOsmEditStatus(
            status = status.dbValue,
            error_reason = errorReason,
            conflict_json = conflict?.let(::encodeStoredOsmConflict),
            id = id,
        )
    }

    override fun deleteAllSignedIn(exceptIds: Set<String>) {
        queries.transaction {
            for (row in queries.waitingOsmEdits().executeAsList()) {
                if (row.id !in exceptIds) queries.deleteWaitingOsmEdit(row.id)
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
}
