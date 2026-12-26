package to.pubky.maps.osm

import app.cash.sqldelight.db.SqlDriver
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.osm.db.NoteOutboxDatabase

/** A place correction queued while no OpenStreetMap server could be reached. */
data class WaitingOsmEdit(
    val id: String,
    val target: OsmEditTarget,
    val patch: OsmEditPatch,
    val comment: String,
    val surveyed: Boolean,
    val writtenAt: Long,
    val onItsWay: Boolean = false,
)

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
        explicitNulls = false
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
