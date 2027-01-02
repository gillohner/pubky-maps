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
import kotlin.test.assertNull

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
            put(
                WaitingNote(
                    "d",
                    pin,
                    "In flight signed-in note.",
                    40,
                    signedIn = true,
                    serverUrl = "https://api.osm.test",
                    userId = 202L,
                    signInId = "s-202",
                ),
            )
            put(
                WaitingNote(
                    "e",
                    pin,
                    "Other account note.",
                    50,
                    signedIn = true,
                    serverUrl = "https://api.osm.test",
                    userId = 101L,
                    signInId = "s-101",
                ),
            )
            // Scoped sign-out of account 99 deletes only "b", keeping anonymous "a", in-flight "d", and account 101's "e".
            deleteSignedIn(exceptId = "d", account = OsmAccountKey("https://api.osm.test", userId = 99L, signInId = "s-42"))
        }
        assertEquals(listOf("a", "d", "e"), open(create = false).waiting().map { it.id })
        // Scoped sign-out of account 202 deletes only "d" (not in exceptId), keeping "a" and account 101's "e".
        open(create = false).deleteSignedIn(account = OsmAccountKey("https://api.osm.test", userId = 202L, signInId = "s-202"))
        assertEquals(listOf("a", "e"), open(create = false).waiting().map { it.id })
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

        // Scoped deleteAllSignedIn removes only matching account's edits not in exceptIds, keeping other accounts untouched.
        outbox.put(
            WaitingOsmEdit(
                id = "e-other",
                target = target2,
                patch = closePatch,
                comment = "Other account edit",
                surveyed = false,
                writtenAt = 300L,
                serverUrl = "https://api.openstreetmap.org",
                userId = 888L,
                signInId = "signin-888",
            ),
        )
        val account777 = OsmAccountKey("https://api.openstreetmap.org", userId = 777L, signInId = "signin-777")
        outbox.deleteAllSignedIn(exceptIds = setOf("e2"), account = account777)
        assertEquals(listOf("e2", "e-other"), outbox.waiting().map { it.id })
        outbox.deleteAllSignedIn(account = account777)
        assertEquals(listOf("e-other"), outbox.waiting().map { it.id })
        outbox.deleteAllSignedIn()
        assertEquals(emptyList<WaitingOsmEdit>(), outbox.waiting())

        // Create targets, DuplicateNearby snapshots, and LocalCreatedOsmPlace round-trip across restart.
        val pin = GeoPoint(47.3722, 8.5446)
        val createTarget =
            OsmCreateTarget(
                point = pin,
                name = "Café Luna",
                categoryLabel = "Café",
                primaryKey = "amenity",
                primaryValue = "cafe",
                nearbyConfirmed = true,
                confirmedOsmIds = setOf("Node/10", "Way/20"),
            )
        val nearby =
            OsmNearbyPlace(
                osm = OsmId(OsmType.Node, 555),
                name = "Café Luna",
                categoryLabel = "Café",
                primaryKey = "amenity",
                primaryValue = "cafe",
                point = pin,
                distanceMeters = 12.0,
                tags = mapOf("amenity" to "cafe", "name" to "Café Luna"),
            )
        outbox.put(
            WaitingOsmEdit(
                id = "c1",
                target = null,
                patch = OsmEditPatch(setTags = mapOf("amenity" to "cafe", "name" to "Café Luna")),
                comment = "Add Café Luna (Café)",
                surveyed = true,
                writtenAt = 500L,
                serverUrl = "https://api.openstreetmap.org",
                userId = 777L,
                signInId = "signin-777",
                createTarget = createTarget,
            ),
        )
        outbox.setOutcome(
            "c1",
            WaitingOsmEditStatus.DuplicateNearby,
            "Duplicate found",
            StoredOsmConflict.fromNearby(OsmEditAnswer.NearbyDuplicate(listOf(nearby))),
        )
        outbox.putLocalCreatedPlace(
            LocalCreatedOsmPlace(
                id = "c-sent",
                point = pin,
                osm = OsmId(OsmType.Node, 88001),
                tags = mapOf("amenity" to "cafe", "name" to "Café Luna"),
                sent = true,
                createdAt = 600L,
            ),
        )
        driver.close()

        val reopenedDriver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.path}", Properties())
        val reopened = SqlOsmEditOutbox(reopenedDriver)
        val restoredCreate = reopened.waiting().single()
        assertEquals(createTarget, restoredCreate.createTarget)
        assertEquals(WaitingOsmEditStatus.DuplicateNearby, restoredCreate.status)
        assertEquals(
            OsmId(OsmType.Node, 555),
            restoredCreate.conflict
                ?.nearbyPlaces
                ?.single()
                ?.toNearbyPlace()
                ?.osm,
        )
        val restoredCreatedLocal = reopened.localCreatedPlaces().single()
        assertEquals(OsmId(OsmType.Node, 88001), restoredCreatedLocal.osm)
        assertEquals("Café Luna", restoredCreatedLocal.tags["name"])
        reopened.deleteLocalCreatedPlace("c-sent")
        assertEquals(emptyList<LocalCreatedOsmPlace>(), reopened.localCreatedPlaces())

        // Waiting edits preserve target.siteKind (CaravanSite / CampSite / Parking) across restarts.
        val campTarget = OsmEditTarget(OsmId(OsmType.Node, 700), "Karura Camp", pin, OsmSiteKind.CampSite)
        reopened.put(
            WaitingOsmEdit(
                id = "e-camp",
                target = campTarget,
                patch = OsmEditPatch(setTags = mapOf("water_point" to "yes"), hasBaseline = false),
                comment = "Update services for Karura Camp",
                surveyed = true,
                writtenAt = 700L,
            ),
        )
        reopenedDriver.close()

        val reopenedAgain = JdbcSqliteDriver("jdbc:sqlite:${dbFile.path}", Properties())
        val campEdit = SqlOsmEditOutbox(reopenedAgain).waiting().first { it.id == "e-camp" }
        assertEquals(OsmSiteKind.CampSite, campEdit.target?.siteKind)
        assertNull(campEdit.createTarget)
        reopenedAgain.close()
    }

    @Test
    fun v4DatabaseMigratesToV5KeepingWaitingNoteAndHeldCorrectionAndAddingCreateColumns() {
        val dbFile = File(dir, "v4-note-outbox.db")
        val v4Driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.path}", Properties())
        val stmts =
            listOf(
                """
                CREATE TABLE waiting_note (
                    id TEXT NOT NULL PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL, name TEXT, osm TEXT,
                    body TEXT NOT NULL, written_at INTEGER NOT NULL, on_its_way INTEGER NOT NULL DEFAULT 0,
                    signed_in INTEGER NOT NULL DEFAULT 0, server_url TEXT, user_id INTEGER, sign_in_id TEXT,
                    status TEXT NOT NULL DEFAULT 'waiting', error_reason TEXT
                )
                """.trimIndent(),
                """
                CREATE TABLE waiting_osm_edit (
                    id TEXT NOT NULL PRIMARY KEY, osm TEXT NOT NULL, name TEXT, lat REAL, lon REAL,
                    patch_json TEXT NOT NULL, comment TEXT NOT NULL, surveyed INTEGER NOT NULL DEFAULT 0,
                    written_at INTEGER NOT NULL, on_its_way INTEGER NOT NULL DEFAULT 0, server_url TEXT,
                    user_id INTEGER, sign_in_id TEXT, status TEXT NOT NULL DEFAULT 'waiting',
                    error_reason TEXT, conflict_json TEXT
                )
                """.trimIndent(),
                """
                CREATE TABLE local_osm_edit (
                    osm TEXT NOT NULL PRIMARY KEY, patch_json TEXT NOT NULL, sent INTEGER NOT NULL DEFAULT 0,
                    edited_at INTEGER NOT NULL
                )
                """.trimIndent(),
                """
                INSERT INTO waiting_note(
                    id, lat, lon, name, osm, body, written_at, on_its_way, signed_in,
                    server_url, user_id, sign_in_id, status, error_reason
                ) VALUES (
                    'note-v4', 47.37, 8.54, 'Test Café', 'Node/42', 'Hours changed', 100, 0, 1,
                    'https://api.openstreetmap.org', 777, 'signin-777', 'needs_sign_in', 'Sign in ended'
                )
                """.trimIndent(),
                """
                INSERT INTO waiting_osm_edit(
                    id, osm, name, lat, lon, patch_json, comment, surveyed, written_at, on_its_way,
                    server_url, user_id, sign_in_id, status, error_reason, conflict_json
                ) VALUES (
                    'held-v4', 'Node/42', 'Test Café', 47.37, 8.54, '{"setTags":{"phone":"123"}}',
                    'Fix phone', 1, 150, 0, 'https://api.openstreetmap.org', 777, 'signin-777',
                    'conflict', 'Someone updated this place',
                    '{"liveVersion":5,"liveTags":{"phone":"999"},"conflicts":[]}'
                )
                """.trimIndent(),
                "PRAGMA user_version = 4",
            )
        stmts.forEach { v4Driver.execute(null, it, 0) }
        v4Driver.close()

        val upgraded = JdbcSqliteDriver("jdbc:sqlite:${dbFile.path}", Properties())
        NoteOutboxDatabase.Schema.migrate(upgraded, 4, NoteOutboxDatabase.Schema.version)

        val noteOutbox = SqlNoteOutbox(upgraded)
        val migratedNote = noteOutbox.waiting().single()
        assertEquals("note-v4", migratedNote.id)
        assertEquals(true, migratedNote.signedIn)
        assertEquals(WaitingNoteStatus.NeedsSignIn, migratedNote.status)
        assertEquals("Sign in ended", migratedNote.errorReason)
        assertEquals(777L, migratedNote.userId)
        assertEquals("signin-777", migratedNote.signInId)

        val editOutbox = SqlOsmEditOutbox(upgraded)
        val existingEdit = editOutbox.waiting().single()
        assertEquals("held-v4", existingEdit.id)
        assertEquals(OsmId(OsmType.Node, 42), existingEdit.target?.osm)
        assertEquals(WaitingOsmEditStatus.Conflict, existingEdit.status)
        assertEquals("Someone updated this place", existingEdit.errorReason)
        assertEquals(5L, existingEdit.conflict?.liveVersion)
        assertEquals(false, existingEdit.checkNearbyFirst)
        assertEquals(null, existingEdit.createTarget)

        val createTarget = OsmCreateTarget(GeoPoint(47.37, 8.54), "Café", "Café", "amenity", "cafe")
        editOutbox.put(
            WaitingOsmEdit(
                id = "c-check",
                target = null,
                patch = OsmEditPatch(setTags = mapOf("amenity" to "cafe", "name" to "Café")),
                comment = "Add Café",
                surveyed = true,
                writtenAt = 300L,
                serverUrl = "https://api.openstreetmap.org",
                userId = 777L,
                signInId = "signin-777",
                createTarget = createTarget,
                checkNearbyFirst = true,
            ),
        )
        val insertedCreate = editOutbox.waiting().first { it.id == "c-check" }
        assertEquals(true, insertedCreate.checkNearbyFirst)
        editOutbox.setOutcome("c-check", WaitingOsmEditStatus.MaybeSent, OSM_CREATE_MAYBE_SENT_REASON, null)
        val heldMaybeSent = editOutbox.waiting().first { it.id == "c-check" }
        assertEquals(WaitingOsmEditStatus.MaybeSent, heldMaybeSent.status)
        assertEquals(false, heldMaybeSent.checkNearbyFirst)
        assertEquals(OSM_CREATE_MAYBE_SENT_REASON, heldMaybeSent.errorReason)

        editOutbox.putLocalCreatedPlace(
            LocalCreatedOsmPlace("c1", GeoPoint(47.37, 8.54), OsmId(OsmType.Node, 99), mapOf("amenity" to "cafe"), true, 200L),
        )
        assertEquals(1, editOutbox.localCreatedPlaces().size)
        upgraded.close()
    }

    @Test
    fun corruptOutOfRangeCoordinatesInSqliteSkipInvalidRowsWithoutHidingValidItems() {
        val dbFile = File(dir, "corrupt-note-outbox.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.path}", Properties())
        NoteOutboxDatabase.Schema.create(driver)
        val noteOutbox = SqlNoteOutbox(driver)
        val editOutbox = SqlOsmEditOutbox(driver)

        noteOutbox.put(WaitingNote("n-ok", NoteTarget(GeoPoint(47.37, 8.54), "Good Café"), "Bench", 10L))
        driver.execute(
            null,
            "INSERT INTO waiting_note(id, lat, lon, name, osm, body, written_at) VALUES ('n-bad', 999.0, 8.54, 'Bad', NULL, 'Bad', 20);",
            0,
        )
        assertEquals(listOf("n-ok"), noteOutbox.waiting().map { it.id })

        val validTarget = OsmEditTarget(OsmId(OsmType.Node, 42), "Test Café", GeoPoint(47.37, 8.54))
        editOutbox.put(WaitingOsmEdit("e-ok", validTarget, OsmEditPatch(setTags = mapOf("phone" to "123")), "Fix", true, 10L))
        driver.execute(
            null,
            """
            INSERT INTO waiting_osm_edit(
                id, action, osm, name, lat, lon, patch_json, comment, surveyed, written_at, status
            ) VALUES (
                'e-bad', 'edit', 'Node/99', 'Bad', 999.0, 8.54, '{"setTags":{"phone":"1"}}', 'Bad', 0, 20, 'waiting'
            );
            """.trimIndent(),
            0,
        )
        val dupPin = GeoPoint(47.3722, 8.5446)
        editOutbox.put(
            WaitingOsmEdit(
                id = "c-dup",
                target = null,
                patch = OsmEditPatch(setTags = mapOf("amenity" to "cafe")),
                comment = "Add",
                surveyed = true,
                writtenAt = 30L,
                createTarget = OsmCreateTarget(dupPin, "Café", "Café", "amenity", "cafe"),
            ),
        )
        editOutbox.setOutcome(
            "c-dup",
            WaitingOsmEditStatus.DuplicateNearby,
            "Duplicate",
            StoredOsmConflict(
                nearbyPlaces =
                    listOf(
                        StoredOsmNearbyPlace("Node/1", "Bad", null, null, null, 999.0, 8.5, 5.0),
                        StoredOsmNearbyPlace("Node/2", "Bad Dist", null, null, null, 47.37, 8.54, -1.0),
                        StoredOsmNearbyPlace("Node/3", "Valid Café", "Café", "amenity", "cafe", 47.372, 8.544, 12.0),
                    ),
            ),
        )
        val edits = editOutbox.waiting()
        assertEquals(listOf("e-ok", "c-dup"), edits.map { it.id })
        val dupAnswer = edits.last().toAnswer() as OsmEditAnswer.NearbyDuplicate
        assertEquals(listOf(OsmId(OsmType.Node, 3)), dupAnswer.matches.map { it.osm })

        editOutbox.putLocalCreatedPlace(
            LocalCreatedOsmPlace("c-ok", dupPin, OsmId(OsmType.Node, 7), mapOf("amenity" to "cafe"), true, 100L),
        )
        driver.execute(
            null,
            "INSERT INTO local_created_osm_place(id, lat, lon, osm, tags_json, sent, created_at) VALUES ('c-bad', 47.0, 999.0, NULL, '{\"amenity\":\"cafe\"}', 1, 200);",
            0,
        )
        assertEquals(listOf("c-ok"), editOutbox.localCreatedPlaces().map { it.id })
        driver.close()
    }
}
