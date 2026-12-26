package to.pubky.maps.osm

import app.cash.sqldelight.db.SqlDriver
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.osm.db.NoteOutboxDatabase

/** Lifecycle state of a queued map note in `waiting_note`. */
enum class WaitingNoteStatus(
    val dbValue: String,
) {
    /** Waiting to be sent automatically (no server could be reached). */
    Waiting("waiting"),

    /** Held until the same OpenStreetMap account signs in again (HTTP 401 or account mismatch). */
    NeedsSignIn("needs_sign_in"),
    ;

    val autoRetry: Boolean get() = this == Waiting

    companion object {
        fun fromDb(value: String?): WaitingNoteStatus = entries.firstOrNull { it.dbValue == value } ?: Waiting
    }
}

/** A note no server could take when it was written, waiting on the phone for a connection. */
data class WaitingNote(
    /** The id of the note page it was written on, so a page still open shows when it went. */
    val id: String,
    val target: NoteTarget,
    /** What the user wrote, without the place and the app's tag ([noteText] adds them when it goes). */
    val text: String,
    /** When it was written, in epoch milliseconds: notes go in this order. */
    val writtenAt: Long,
    /** A try to send it was under way and its answer never came back: it may be on the map. */
    val onItsWay: Boolean = false,
    /** Whether the note was written to go under the user's OpenStreetMap account instead of anonymously. */
    val signedIn: Boolean = false,
    /** OpenStreetMap server and account bound to a [signedIn] waiting note so another account never sends it. */
    val serverUrl: String? = null,
    val userId: Long? = null,
    val signInId: String? = null,
    val status: WaitingNoteStatus = WaitingNoteStatus.Waiting,
    val errorReason: String? = null,
) {
    /** True when anonymous or [account] belongs to the OpenStreetMap server and account that wrote this note. */
    fun matchesAccount(account: OsmAccountKey?): Boolean = !signedIn || osmAccountMatches(serverUrl, userId, signInId, account)

    /** True when anonymous or [auth] belongs to the OpenStreetMap server and account that wrote this note. */
    fun matchesAccount(auth: OsmNoteAuth?): Boolean = matchesAccount(auth?.accountKey())
}

/** The notes waiting for a connection, oldest first. Calls block on disk. */
interface NoteOutbox {
    fun waiting(): List<WaitingNote>

    fun put(note: WaitingNote)

    fun delete(id: String)

    /** Marks note [id] as on its way (before a try to send it) or as waiting again (no server reached). */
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
        status: WaitingNoteStatus,
        errorReason: String? = null,
    ) {}

    /**
     * Removes waiting notes tied to a signed-in OpenStreetMap account (scoped to [account] when
     * provided, or all signed-in notes when null), except [exceptId] while in flight.
     */
    fun deleteSignedIn(
        exceptId: String? = null,
        account: OsmAccountKey? = null,
    ) {}
}

/** [NoteOutbox] in its own SQLite database: anonymous notes stay at sign-out; signed-in notes leave. */
class SqlNoteOutbox(
    driver: SqlDriver,
) : NoteOutbox {
    private val queries = NoteOutboxDatabase(driver).noteOutboxQueries

    override fun waiting(): List<WaitingNote> =
        queries
            .waitingNotes {
                id,
                lat,
                lon,
                name,
                osm,
                body,
                writtenAt,
                onItsWay,
                signedIn,
                serverUrl,
                userId,
                signInId,
                status,
                errorReason,
                ->
                WaitingNote(
                    id = id,
                    target = NoteTarget(GeoPoint(lat, lon), name, osm?.let(::osmIdOfRouteText)),
                    text = body,
                    writtenAt = writtenAt,
                    onItsWay = onItsWay != 0L,
                    signedIn = signedIn != 0L,
                    serverUrl = serverUrl,
                    userId = userId,
                    signInId = signInId,
                    status = WaitingNoteStatus.fromDb(status),
                    errorReason = errorReason,
                )
            }.executeAsList()

    override fun put(note: WaitingNote) {
        queries.putWaitingNote(
            note.id,
            note.target.point.lat,
            note.target.point.lon,
            note.target.name,
            note.target.osm?.routeText,
            note.text,
            note.writtenAt,
            if (note.signedIn) 1L else 0L,
            note.serverUrl,
            note.userId,
            note.signInId,
            note.status.dbValue,
            note.errorReason,
        )
    }

    override fun delete(id: String) {
        queries.deleteWaitingNote(id)
    }

    override fun setOnItsWay(
        id: String,
        onItsWay: Boolean,
    ) {
        queries.setOnItsWay(if (onItsWay) 1L else 0L, id)
    }

    override fun setUserId(
        id: String,
        userId: Long,
    ) {
        queries.setWaitingNoteUserId(userId, id)
    }

    override fun setOutcome(
        id: String,
        status: WaitingNoteStatus,
        errorReason: String?,
    ) {
        queries.setWaitingNoteStatus(status = status.dbValue, error_reason = errorReason, id = id)
    }

    override fun deleteSignedIn(
        exceptId: String?,
        account: OsmAccountKey?,
    ) {
        if (account == null) {
            queries.deleteSignedInWaitingNotes(exceptId ?: "")
            return
        }
        queries.transaction {
            for (note in waiting()) {
                if (note.signedIn && note.id != exceptId && note.matchesAccount(account)) {
                    queries.deleteWaitingNote(note.id)
                }
            }
        }
    }
}
