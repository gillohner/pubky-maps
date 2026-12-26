package to.pubky.maps.osm

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.osm.db.NoteOutboxDatabase
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The notes waiting for a connection on this machine's SQLite (the app uses Android's). */
class SqlNoteOutboxTest {
    private val dir: File = Files.createTempDirectory("notes").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun open(create: Boolean): SqlNoteOutbox {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "note-outbox.db").path}", Properties())
        if (create) NoteOutboxDatabase.Schema.create(driver)
        return SqlNoteOutbox(driver)
    }

    @Test
    fun waitingNotesAreKeptOverARestartOldestFirstWithTheirPlace() {
        val schober = NoteTarget(GeoPoint(47.3722, 8.5446), "Conditorei Schober", OsmId(OsmType.Way, 270803095))
        val pin = NoteTarget(GeoPoint(-33.8568, 151.2153))
        open(create = true).apply {
            put(
                WaitingNote(
                    "b",
                    pin,
                    "A bench is missing here.",
                    20,
                    signedIn = true,
                    serverUrl = "https://api.osm.test",
                    userId = 42L,
                    signInId = "s-42",
                ),
            )
            put(WaitingNote("a", schober, "Closed for good.", 10, signedIn = false))
            put(WaitingNote("c", schober, "Gone.", 30))
            delete("c")
            setOnItsWay("b", true)
        }
        assertEquals(
            listOf(
                WaitingNote("a", schober, "Closed for good.", 10, signedIn = false),
                WaitingNote(
                    "b",
                    pin,
                    "A bench is missing here.",
                    20,
                    onItsWay = true,
                    signedIn = true,
                    serverUrl = "https://api.osm.test",
                    userId = 42L,
                    signInId = "s-42",
                ),
            ),
            open(create = false).waiting(),
        )
        open(create = false).setOnItsWay("b", false)
        assertEquals(listOf(false, false), open(create = false).waiting().map { it.onItsWay })
        open(create = false).apply {
            setOutcome("b", WaitingNoteStatus.NeedsSignIn, OSM_SIGN_IN_ENDED_REASON)
            setUserId("b", 99L)
        }
        val heldB = open(create = false).waiting().first { it.id == "b" }
        assertEquals(WaitingNoteStatus.NeedsSignIn, heldB.status)
        assertEquals(OSM_SIGN_IN_ENDED_REASON, heldB.errorReason)
        assertEquals(99L, heldB.userId)
        assertEquals(false, heldB.onItsWay)

        open(create = false).apply {
            put(WaitingNote("d", pin, "In flight signed-in note.", 40, signedIn = true))
            deleteSignedIn(exceptId = "d")
        }
        assertEquals(listOf("a", "d"), open(create = false).waiting().map { it.id })
        open(create = false).deleteSignedIn()
        assertEquals(listOf("a"), open(create = false).waiting().map { it.id })
    }

    @Test
    fun v1DatabaseMigratesToV2KeepingExistingNotesAsAnonymous() {
        val dbFile = File(dir, "legacy-note-outbox.db")
        val legacyDriver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.path}", Properties())
        legacyDriver.execute(
            null,
            """
            CREATE TABLE waiting_note (
                id TEXT NOT NULL PRIMARY KEY,
                lat REAL NOT NULL,
                lon REAL NOT NULL,
                name TEXT,
                osm TEXT,
                body TEXT NOT NULL,
                written_at INTEGER NOT NULL,
                on_its_way INTEGER NOT NULL DEFAULT 0
            );
            """.trimIndent(),
            0,
        )
        legacyDriver.execute(
            null,
            "INSERT INTO waiting_note(id, lat, lon, name, osm, body, written_at, on_its_way) VALUES ('v1', 47.37, 8.54, 'Café', NULL, 'Old', 100, 0);",
            0,
        )
        legacyDriver.execute(null, "PRAGMA user_version = 1;", 0)
        legacyDriver.close()

        val upgradedDriver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.path}", Properties())
        NoteOutboxDatabase.Schema.migrate(upgradedDriver, 1, NoteOutboxDatabase.Schema.version)
        val outbox = SqlNoteOutbox(upgradedDriver)
        val migrated = outbox.waiting().single()
        assertEquals("v1", migrated.id)
        assertEquals(false, migrated.signedIn)
        assertEquals(WaitingNoteStatus.Waiting, migrated.status)
        assertEquals(null, migrated.errorReason)
        // v3 waiting_osm_edit and local_osm_edit tables exist after migration.
        val editOutbox = SqlOsmEditOutbox(upgradedDriver)
        val target = OsmEditTarget(OsmId(OsmType.Node, 42), "Test Café", GeoPoint(47.37, 8.54))
        val patch = OsmEditPatch(setTags = mapOf("opening_hours" to "Mo-Fr 09:00-18:00"))
        editOutbox.put(WaitingOsmEdit("e1", target, patch, "Update hours", surveyed = true, writtenAt = 200))
        editOutbox.putLocalEdit(LocalOsmEdit(target.osm, patch, sent = false, editedAt = 200))
        assertEquals(listOf("e1"), editOutbox.waiting().map { it.id })
        assertEquals(false, editOutbox.localEdits()[target.osm]?.sent)
        editOutbox.markLocalEditSent(target.osm)
        assertEquals(true, editOutbox.localEdits()[target.osm]?.sent)
        upgradedDriver.close()
    }

    @Test
    fun osmEditOutboxRoundTripsNullExpectedOldClosedTagsConflictsAndSignOutDeletes() {
        val dbFile = File(dir, "osm-edits-outbox.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.path}", Properties())
        NoteOutboxDatabase.Schema.create(driver)
        val outbox = SqlOsmEditOutbox(driver)
        val target = OsmEditTarget(OsmId(OsmType.Node, 42), "Test Café", GeoPoint(47.37, 8.54))
        val target2 = OsmEditTarget(OsmId(OsmType.Way, 99), "Second Place", GeoPoint(47.38, 8.55))

        // Patch with explicit null inside expectedOld and closedForGood primary tags.
        val patchWithNullOld =
            OsmEditPatch(
                setTags = mapOf("opening_hours" to "24/7", "phone" to "+41 44 111 22 33"),
                expectedOld = mapOf("opening_hours" to null, "phone" to "+41 44 000 00 00"),
                hasBaseline = true,
            )
        val closePatch =
            OsmEditPatch(
                closedForGood = true,
                expectedPrimaryKey = "shop",
                expectedPrimaryValue = "bakery",
                expectedPrimaryTags = mapOf("shop" to "bakery", "amenity" to "cafe"),
                hasBaseline = true,
            )
        val storedConflict =
            StoredOsmConflict(
                liveVersion = 7L,
                liveTags = mapOf("opening_hours" to "Mo-Fr 09:00-18:00"),
                conflicts = listOf(OsmTagConflict("opening_hours", "Opening hours", null, "24/7", "Mo-Fr 09:00-18:00")),
            )

        outbox.put(
            WaitingOsmEdit(
                id = "e1",
                target = target,
                patch = patchWithNullOld,
                comment = "Update hours",
                surveyed = true,
                writtenAt = 100L,
                serverUrl = "https://api.openstreetmap.org",
                userId = 777L,
                signInId = "signin-777",
            ),
        )
        outbox.put(
            WaitingOsmEdit(
                id = "e2",
                target = target2,
                patch = closePatch,
                comment = "Mark closed",
                surveyed = false,
                writtenAt = 200L,
                serverUrl = "https://api.openstreetmap.org",
                userId = null,
                signInId = "signin-777",
            ),
        )
        outbox.setUserId("e2", 777L)
        outbox.setOnItsWay("e1", true)
        outbox.setOutcome("e1", WaitingOsmEditStatus.Conflict, "Conflict reason", storedConflict)

        val loaded = outbox.waiting().associateBy { it.id }
        val e1 = loaded.getValue("e1")
        assertEquals(false, e1.onItsWay)
        assertEquals(WaitingOsmEditStatus.Conflict, e1.status)
        assertEquals("Conflict reason", e1.errorReason)
        assertEquals(storedConflict, e1.conflict)
        assertEquals("https://api.openstreetmap.org", e1.serverUrl)
        assertEquals(777L, e1.userId)
        assertEquals("signin-777", e1.signInId)
        assertEquals(true, e1.patch.expectedOld.containsKey("opening_hours"))
        assertEquals(null, e1.patch.expectedOld["opening_hours"])
        assertEquals("+41 44 000 00 00", e1.patch.expectedOld["phone"])

        val e2 = loaded.getValue("e2")
        assertEquals(777L, e2.userId)
        assertEquals("signin-777", e2.signInId)
        assertEquals(mapOf("shop" to "bakery", "amenity" to "cafe"), e2.patch.effectiveExpectedPrimaryTags())

        // Local edits: deletePendingLocalEdits keeps sent=1 and removes sent=0 except exceptOsms.
        outbox.putLocalEdit(LocalOsmEdit(target.osm, patchWithNullOld, sent = true, editedAt = 100L))
        outbox.putLocalEdit(LocalOsmEdit(target2.osm, closePatch, sent = false, editedAt = 200L))
        val target3 = OsmId(OsmType.Node, 100)
        outbox.putLocalEdit(LocalOsmEdit(target3, patchWithNullOld, sent = false, editedAt = 300L))
        outbox.deletePendingLocalEdits(exceptOsms = setOf(target2.osm))
        val locals = outbox.localEdits()
        assertEquals(setOf(target.osm, target2.osm), locals.keys)
        assertEquals(true, locals[target.osm]?.sent)

        // deleteAllSignedIn keeps exceptIds and deletes everything else.
        outbox.deleteAllSignedIn(exceptIds = setOf("e2"))
        assertEquals(listOf("e2"), outbox.waiting().map { it.id })
        outbox.deleteAllSignedIn()
        assertEquals(emptyList<WaitingOsmEdit>(), outbox.waiting())
        driver.close()
    }
}
