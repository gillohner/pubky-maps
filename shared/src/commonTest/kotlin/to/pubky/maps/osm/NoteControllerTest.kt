package to.pubky.maps.osm

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.TestClock
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.config.unopenableSettings
import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class NoteControllerTest {
    private val target = NoteTarget(GeoPoint(47.3722, 8.5446), "Conditorei Schober")

    /** Answers each note with the next of [answers], once the test lets it through [hold] when one is set. */
    private class FakeNotes(
        vararg answers: NoteAnswer,
    ) : OsmNotes {
        val texts = ArrayList<String>()
        val signedIns = ArrayList<Boolean>()
        var hold: CompletableDeferred<Unit>? = null
        private val left = answers.toMutableList()

        override suspend fun create(
            target: NoteTarget,
            text: String,
        ): NoteAnswer = create(target, text, signedIn = false)

        override suspend fun create(
            target: NoteTarget,
            text: String,
            signedIn: Boolean,
        ): NoteAnswer {
            texts += text
            signedIns += signedIn
            hold?.await()
            return left.removeAt(0)
        }
    }

    private fun TestScope.controller(notes: OsmNotes) = NoteController(notes, backgroundScope)

    /** The outbox in memory; [failPut], [failMark], [failUnmark] and [failDelete] stand for a phone whose storage refuses the write. */
    private class FakeOutbox(
        vararg kept: WaitingNote,
    ) : NoteOutbox {
        val notes = kept.toMutableList()
        var failPut = false

        /** Reads that fail before the outbox answers, as a phone's storage may once. */
        var failReads = 0

        override fun waiting(): List<WaitingNote> {
            if (failReads > 0) {
                failReads--
                error("disk busy")
            }
            return notes.sortedBy { it.writtenAt }
        }

        override fun put(note: WaitingNote) {
            if (failPut) error("disk full")
            notes.removeAll { it.id == note.id }
            notes += note
        }

        var failDelete = false

        override fun delete(id: String) {
            if (failDelete) error("disk full")
            notes.removeAll { it.id == id }
        }

        var failMark = false
        var failUnmark = false
        val marks = ArrayList<Pair<String, Boolean>>()

        override fun setOnItsWay(
            id: String,
            onItsWay: Boolean,
        ) {
            if (failMark || (failUnmark && !onItsWay)) error("disk full")
            marks += id to onItsWay
            val i = notes.indexOfFirst { it.id == id }
            if (i >= 0) notes[i] = notes[i].copy(onItsWay = onItsWay)
        }

        override fun setUserId(
            id: String,
            userId: Long,
        ) {
            if (failMark) error("disk full")
            val i = notes.indexOfFirst { it.id == id }
            if (i >= 0) notes[i] = notes[i].copy(userId = userId)
        }

        override fun setOutcome(
            id: String,
            status: WaitingNoteStatus,
            errorReason: String?,
        ) {
            if (failMark || failUnmark) error("disk full")
            val i = notes.indexOfFirst { it.id == id }
            if (i >= 0) notes[i] = notes[i].copy(onItsWay = false, status = status, errorReason = errorReason)
        }

        override fun deleteSignedIn(
            exceptId: String?,
            account: OsmAccountKey?,
        ) {
            if (failDelete) error("disk full")
            notes.removeAll { it.signedIn && it.id != exceptId && (account == null || it.matchesAccount(account)) }
        }
    }

    private val at = TestClock(1_000)

    private fun TestScope.controller(
        notes: OsmNotes,
        outbox: NoteOutbox,
        currentAuth: suspend () -> OsmNoteAuth? = { null },
    ) = NoteController(notes, backgroundScope, outbox, io = StandardTestDispatcher(testScheduler), clock = at, currentAuth = currentAuth)

    private fun waiting(
        id: String,
        text: String,
        writtenAt: Long,
    ) = WaitingNote(id, target, text, writtenAt)

    @Test
    fun aSentNoteShowsOnItsPageOnly() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent)
            val controller = controller(notes)
            notes.hold = CompletableDeferred()
            controller.send("a", target, "Closed for good.")
            runCurrent()
            assertEquals(mapOf("a" to NoteSend.Sending), controller.sends.value)
            notes.hold!!.complete(Unit)
            runCurrent()
            assertEquals(NoteSend.Sent, controller.sends.value["a"])
            assertNull(controller.sends.value["b"])
            assertEquals(listOf("Closed for good."), notes.texts)
        }

    @Test
    fun aPageSendsOnceWhileItsNoteIsOnItsWayAndNotAgainOnceSent() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent, NoteAnswer.Sent)
            val controller = controller(notes)
            notes.hold = CompletableDeferred()
            controller.send("a", target, "Closed.")
            controller.send("a", target, "Closed.")
            notes.hold!!.complete(Unit)
            runCurrent()
            controller.send("a", target, "Closed.")
            runCurrent()
            assertEquals(1, notes.texts.size)
        }

    @Test
    fun aNoteNotSentKeepsWhyAndCanBeSentAgain() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Sent)
            val controller = controller(notes)
            controller.send("a", target, "Closed.")
            runCurrent()
            assertEquals(NoteSend.NotSent(NoteAnswer.Unreachable), controller.sends.value["a"])
            controller.send("a", target, "Closed.")
            runCurrent()
            assertEquals(NoteSend.Sent, controller.sends.value["a"])
        }

    @Test
    fun anEmptyOrTooLongNoteIsNotSent() =
        runTest {
            val notes = FakeNotes()
            val controller = controller(notes)
            controller.send("a", target, "  ")
            controller.send("a", target, "a".repeat(NOTE_MAX))
            runCurrent()
            assertEquals(emptyList(), notes.texts)
            assertEquals(emptyMap(), controller.sends.value)
        }

    @Test
    fun aPageClosedWhileItsNoteIsOnItsWayStillSendsItAndShowsNothing() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent)
            val controller = controller(notes)
            notes.hold = CompletableDeferred()
            controller.send("a", target, "Closed.")
            runCurrent()
            controller.forget("a")
            notes.hold!!.complete(Unit)
            runCurrent()
            assertEquals(listOf("Closed."), notes.texts)
            assertEquals(emptyMap(), controller.sends.value)
        }

    @Test
    fun aNoteNoServerCouldBeReachedForWaitsOnThePhoneAndCannotBeSentTwice() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable)
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox)
            runCurrent()
            assertEquals(false, controller.waiting.value)
            controller.send("a", target, "Closed.")
            runCurrent()
            assertEquals(NoteSend.Waiting, controller.sends.value["a"])
            assertEquals(listOf(WaitingNote("a", target, "Closed.", 1_000)), outbox.notes)
            assertEquals(true, controller.waiting.value)
            controller.send("a", target, "Closed.")
            runCurrent()
            assertEquals(1, notes.texts.size)
        }

    @Test
    fun aWaitingNoteGoesWhenThePhoneIsOnlineAndItsOpenPageThanks() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Unreachable, NoteAnswer.Sent)
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox)
            // The start's round has nothing to send.
            runCurrent()
            controller.send("a", target, "Closed.")
            runCurrent()
            // Still offline: the note stays.
            controller.flush()
            runCurrent()
            assertEquals(NoteSend.Waiting, controller.sends.value["a"])
            assertEquals(1, outbox.notes.size)
            controller.flush()
            runCurrent()
            assertEquals(NoteSend.Sent, controller.sends.value["a"])
            assertEquals(emptyList(), outbox.notes)
            assertEquals(false, controller.waiting.value)
            assertEquals(listOf("Closed.", "Closed.", "Closed."), notes.texts)
        }

    @Test
    fun waitingNotesGoAtTheStartOldestFirstAndStopWhileNoServerCanBeReached() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent, NoteAnswer.Unreachable)
            val outbox = FakeOutbox(waiting("new", "Second.", 20), waiting("old", "First.", 10), waiting("newest", "Third.", 30))
            val controller = controller(notes, outbox)
            assertNull(controller.waiting.value)
            runCurrent()
            assertEquals(listOf("First.", "Second."), notes.texts)
            assertEquals(listOf("new", "newest"), outbox.notes.map { it.id })
            assertEquals(true, controller.waiting.value)
        }

    @Test
    fun aPageBroughtBackAfterTheAppWasStoppedFindsItsNoteWaitingThenSent() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent)
            notes.hold = CompletableDeferred()
            val controller = controller(notes, FakeOutbox(waiting("a", "Closed.", 10)))
            runCurrent()
            assertEquals(mapOf("a" to NoteSend.Waiting), controller.sends.value)
            notes.hold!!.complete(Unit)
            runCurrent()
            assertEquals(mapOf("a" to NoteSend.Sent), controller.sends.value)
        }

    @Test
    fun aWaitingNoteRefusedOrUnansweredLeavesThePhoneAndItsPageSaysWhy() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Refused("Anonymous notes are off"), NoteAnswer.NoAnswer)
            val outbox = FakeOutbox(waiting("a", "First.", 10), waiting("b", "Second.", 20))
            val controller = controller(notes, outbox)
            runCurrent()
            assertEquals(emptyList(), outbox.notes)
            assertEquals(false, controller.waiting.value)
            assertEquals(NoteSend.NotSent(NoteAnswer.Refused("Anonymous notes are off")), controller.sends.value["a"])
            assertEquals(NoteSend.NotSent(NoteAnswer.NoAnswer), controller.sends.value["b"])
        }

    @Test
    fun aPageClosedBeforeItsWaitingNoteWentShowsNothingButTheNoteGoes() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Sent)
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox)
            runCurrent()
            controller.send("a", target, "Closed.")
            runCurrent()
            controller.forget("a")
            controller.flush()
            runCurrent()
            assertEquals(emptyMap(), controller.sends.value)
            assertEquals(emptyList(), outbox.notes)
        }

    @Test
    fun aNoteThePhoneCouldNotKeepIsNotSentAndKeepsItsText() =
        runTest {
            val outbox = FakeOutbox().apply { failPut = true }
            val controller = controller(FakeNotes(NoteAnswer.Unreachable), outbox)
            controller.send("a", target, "Closed.")
            runCurrent()
            assertEquals(NoteSend.NotSent(NoteAnswer.Unreachable), controller.sends.value["a"])
            assertEquals(false, controller.waiting.value)
        }

    @Test
    fun eachTryIsMarkedFirstAndANoteNoServerReachedWaitsUnmarked() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable)
            val outbox = FakeOutbox(waiting("a", "Closed.", 10))
            controller(notes, outbox)
            runCurrent()
            assertEquals(listOf("a" to true, "a" to false), outbox.marks)
            assertEquals(listOf(false), outbox.notes.map { it.onItsWay })
        }

    @Test
    fun aNoteWhoseTryWasCutOffIsNotSentAgainAndItsPageSaysItMayBeOnTheMap() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent)
            val outbox = FakeOutbox(waiting("a", "Cut off.", 10).copy(onItsWay = true), waiting("b", "Waiting.", 20))
            val controller = controller(notes, outbox)
            runCurrent()
            assertEquals(listOf("Waiting."), notes.texts)
            assertEquals(emptyList(), outbox.notes)
            assertEquals(NoteSend.NotSent(NoteAnswer.NoAnswer), controller.sends.value["a"])
            assertEquals(NoteSend.Sent, controller.sends.value["b"])
        }

    @Test
    fun aNoteNoServerReachedThatCannotBeUnmarkedStillWaitsAndGoesNextTime() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Sent)
            val outbox = FakeOutbox(waiting("a", "Closed.", 10)).apply { failUnmark = true }
            val controller = controller(notes, outbox)
            runCurrent()
            assertEquals(listOf(true), outbox.notes.map { it.onItsWay })
            assertEquals(NoteSend.Waiting, controller.sends.value["a"])
            controller.flush()
            runCurrent()
            assertEquals(listOf("Closed.", "Closed."), notes.texts)
            assertEquals(NoteSend.Sent, controller.sends.value["a"])
            assertEquals(emptyList(), outbox.notes)
        }

    @Test
    fun aNoteThatCannotBeMarkedIsNotTried() =
        runTest {
            val notes = FakeNotes()
            val outbox = FakeOutbox(waiting("a", "Closed.", 10)).apply { failMark = true }
            val controller = controller(notes, outbox)
            runCurrent()
            assertEquals(emptyList(), notes.texts)
            assertEquals(1, outbox.notes.size)
            assertEquals(true, controller.waiting.value)
        }

    @Test
    fun aNoteAServerMayHaveIsNotKeptToGoAgain() =
        runTest {
            val outbox = FakeOutbox()
            val controller = controller(FakeNotes(NoteAnswer.Failed), outbox)
            controller.send("a", target, "Closed.")
            runCurrent()
            assertEquals(NoteSend.NotSent(NoteAnswer.Failed), controller.sends.value["a"])
            assertEquals(emptyList(), outbox.notes)
        }

    @Test
    fun aWaitingNoteThatGotItsAnswerButCouldNotBeDeletedKeepsItAndIsOnlyDeletedNextTime() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent)
            val outbox = FakeOutbox(waiting("a", "Closed.", 10)).apply { failDelete = true }
            val controller = controller(notes, outbox)
            runCurrent()
            assertEquals(NoteSend.Sent, controller.sends.value["a"])
            assertEquals(true, controller.waiting.value)
            outbox.failDelete = false
            controller.flush()
            runCurrent()
            assertEquals(NoteSend.Sent, controller.sends.value["a"])
            assertEquals(listOf("Closed."), notes.texts)
            assertEquals(emptyList(), outbox.notes)
            assertEquals(false, controller.waiting.value)
        }

    /** The settings of a user whose OpenStreetMap API list holds only their own server. */
    private val ownOsmApi = AppSettings(serverOverrides = mapOf(Service.OsmApi to listOf(ServerEntry("Own", "https://api.own.test"))))

    /** An OpenStreetMap API that takes every note, and the host of each request it got. */
    private fun osmApi(hosts: MutableList<String>) =
        HttpClient(
            MockEngine { request ->
                hosts += request.url.host
                respond(
                    """{"type":"Feature","properties":{"id":4711}}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            },
        )

    @Test
    fun whileTheSettingsFileCannotBeOpenedWaitingNotesWaitAndThenGoOnlyToTheUsersOwnServers() =
        runTest {
            val hosts = ArrayList<String>()
            val (settings, files) = unopenableSettings(ownOsmApi, backgroundScope)
            val outbox = FakeOutbox(waiting("a", "Closed.", 10))
            val controller =
                settingsNoteController(osmApi(hosts), settings, backgroundScope, outbox, StandardTestDispatcher(testScheduler), at)
            advanceTimeBy(10.seconds)
            runCurrent()
            // The app runs on the built-in list, which holds a server the user removed: nothing goes,
            // and nothing is marked, so a stop now leaves the note waiting.
            assertEquals(AppSettings.afterLostFile(), settings.settings.value)
            assertEquals(emptyList(), hosts)
            assertEquals(emptyList(), outbox.marks)
            assertEquals(NoteSend.Waiting, controller.sends.value["a"])

            // A note the user sends meanwhile goes to the list in use, never waiting on the storage.
            controller.send("page", target, "Opened again.")
            // The mock engine answers on its own threads.
            controller.sends.first { it["page"] == NoteSend.Sent }
            assertEquals(listOf("api.openstreetmap.org"), hosts)

            files.opens = true
            controller.sends.first { it["a"] == NoteSend.Sent }
            assertEquals(listOf("api.openstreetmap.org", "api.own.test"), hosts)
        }

    @Test
    fun waitingNotesGoToTheListReadFromThePhoneEvenBeforeTheListInUseFollows() =
        runTest {
            val hosts = ArrayList<String>()
            val settings =
                object : SettingsRepository {
                    // The moment the user's list is read but the list in use still holds the built-in one.
                    override val settings = MutableStateFlow<AppSettings?>(AppSettings.afterLostFile())
                    override val stored = MutableStateFlow(ownOsmApi)
                    override val storedState = stored

                    override fun update(transform: (AppSettings) -> AppSettings) = error("not changed")
                }
            val controller =
                settingsNoteController(
                    osmApi(hosts),
                    settings,
                    backgroundScope,
                    FakeOutbox(waiting("a", "Closed.", 10)),
                    StandardTestDispatcher(testScheduler),
                    at,
                )
            controller.sends.first { it["a"] == NoteSend.Sent }
            assertEquals(listOf("api.own.test"), hosts)
        }

    @Test
    fun waitingNotesAreNotMarkedOrSentBeforeTheControllerIsReady() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent)
            val outbox = FakeOutbox(waiting("a", "Closed.", 10))
            val ready = CompletableDeferred<Unit>()
            val controller =
                NoteController(
                    notes,
                    backgroundScope,
                    outbox,
                    io = StandardTestDispatcher(testScheduler),
                    clock = at,
                    ready = { ready.await() },
                )
            runCurrent()
            // The page finds its note waiting, but nothing is marked: a stop now leaves it waiting.
            assertEquals(NoteSend.Waiting, controller.sends.value["a"])
            assertEquals(emptyList(), outbox.marks)
            assertEquals(emptyList(), notes.texts)
            ready.complete(Unit)
            runCurrent()
            assertEquals(listOf("Closed."), notes.texts)
            assertEquals(NoteSend.Sent, controller.sends.value["a"])
        }

    @Test
    fun theNotesWaitingListShowsWaitingNotesOldestFirstAndTheOneOnItsWay() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Unreachable)
            notes.hold = CompletableDeferred()
            val cutOff = waiting("cut", "Cut off.", 5).copy(onItsWay = true)
            val outbox = FakeOutbox(waiting("b", "Second.", 20), waiting("a", "First.", 10), cutOff)
            val controller = controller(notes, outbox)
            assertNull(controller.notesWaiting.value)
            runCurrent()
            // A note whose try the app stopped in may be on the map: it is not listed as waiting.
            assertEquals(
                NotesWaiting(listOf(waiting("a", "First.", 10).copy(onItsWay = true), waiting("b", "Second.", 20)), sending = "a"),
                controller.notesWaiting.value,
            )
            notes.hold!!.complete(Unit)
            runCurrent()
            assertEquals(NotesWaiting(listOf(waiting("a", "First.", 10), waiting("b", "Second.", 20))), controller.notesWaiting.value)
            controller.send("c", target, "Third.")
            runCurrent()
            assertEquals(
                listOf("a", "b", "c"),
                controller.notesWaiting.value!!
                    .notes
                    .map { it.id },
            )
        }

    @Test
    fun aWithdrawnNoteLeavesThePhoneAndNeverGoes() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Sent)
            val outbox = FakeOutbox(waiting("a", "First.", 10), waiting("b", "Second.", 20))
            val controller = controller(notes, outbox)
            runCurrent()
            controller.withdraw("a")
            runCurrent()
            assertEquals(listOf("b"), outbox.notes.map { it.id })
            assertEquals(
                listOf("b"),
                controller.notesWaiting.value!!
                    .notes
                    .map { it.id },
            )
            assertNull(controller.sends.value["a"])
            controller.flush()
            runCurrent()
            assertEquals(listOf("First.", "Second."), notes.texts)
            assertEquals(emptyList(), outbox.notes)
            assertEquals(false, controller.waiting.value)
        }

    @Test
    fun aNoteOnItsWayCannotBeWithdrawn() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent)
            notes.hold = CompletableDeferred()
            val outbox = FakeOutbox(waiting("a", "Closed.", 10))
            val controller = controller(notes, outbox)
            runCurrent()
            controller.withdraw("a")
            runCurrent()
            assertEquals(listOf("a"), outbox.notes.map { it.id })
            assertEquals("a", controller.notesWaiting.value!!.sending)
            notes.hold!!.complete(Unit)
            runCurrent()
            assertEquals(NoteSend.Sent, controller.sends.value["a"])
        }

    @Test
    fun aNoteWithdrawnWhileTheRoundSendsAnEarlierOneIsNotTried() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent, NoteAnswer.Sent)
            notes.hold = CompletableDeferred()
            val outbox = FakeOutbox(waiting("a", "First.", 10), waiting("b", "Second.", 20))
            val controller = controller(notes, outbox)
            runCurrent()
            // The round read both notes and is sending "a".
            controller.withdraw("b")
            runCurrent()
            notes.hold!!.complete(Unit)
            runCurrent()
            assertEquals(listOf("First."), notes.texts)
            assertEquals(emptyList(), outbox.marks.filter { it.first == "b" })
            assertEquals(NotesWaiting(emptyList()), controller.notesWaiting.value)
        }

    @Test
    fun aNoteThePhoneCouldNotDeleteStaysListed() =
        runTest {
            val outbox = FakeOutbox(waiting("a", "Closed.", 10))
            val controller = controller(FakeNotes(NoteAnswer.Unreachable), outbox)
            runCurrent()
            outbox.failDelete = true
            controller.withdraw("a")
            runCurrent()
            assertEquals(
                listOf("a"),
                controller.notesWaiting.value!!
                    .notes
                    .map { it.id },
            )
            assertEquals(true, controller.waiting.value)
        }

    @Test
    fun notesTheStartCouldNotReadAreListedAndGoInALaterRound() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent)
            val outbox = FakeOutbox(waiting("a", "Closed.", 10)).apply { failReads = 2 }
            val controller = controller(notes, outbox)
            runCurrent()
            assertEquals(emptyList(), notes.texts)
            controller.flush()
            runCurrent()
            assertEquals(listOf("Closed."), notes.texts)
            assertEquals(emptyList(), outbox.notes)
        }

    @Test
    fun deletingTheLastNoteLeavesNothingWaiting() =
        runTest {
            val outbox = FakeOutbox(waiting("a", "Closed.", 10))
            val controller = controller(FakeNotes(NoteAnswer.Unreachable), outbox)
            runCurrent()
            assertEquals(true, controller.waiting.value)
            controller.withdraw("a")
            runCurrent()
            assertEquals(false, controller.waiting.value)
            assertEquals(NotesWaiting(emptyList()), controller.notesWaiting.value)
        }

    @Test
    fun aNoteThatCouldNotBeUnmarkedIsListedAsWaitingAndCanBeDeleted() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable)
            val outbox = FakeOutbox(waiting("a", "Closed.", 10)).apply { failUnmark = true }
            val controller = controller(notes, outbox)
            runCurrent()
            // Read again by the next round, it is still marked on the phone, but it reached no server.
            controller.flush()
            outbox.failMark = true
            runCurrent()
            assertEquals(
                listOf("a"),
                controller.notesWaiting.value!!
                    .notes
                    .map { it.id },
            )
            controller.withdraw("a")
            runCurrent()
            assertEquals(emptyList(), outbox.notes)
            assertEquals(false, controller.waiting.value)
        }

    @Test
    fun signedInWaitingNotesKeepTheirFlagAndLeaveOnSignOutWhileAnonymousOnesStay() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Unreachable, NoteAnswer.Sent)
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox)
            runCurrent()
            controller.send("anon", target, "Anonymous note", signedIn = false)
            controller.send("osm", target, "Signed-in note", signedIn = true)
            runCurrent()

            assertEquals(listOf(false, true), outbox.notes.map { it.signedIn })
            assertEquals(listOf(false, true), notes.signedIns)

            controller.dropSignedInWaiting()
            runCurrent()

            assertEquals(listOf("anon"), outbox.notes.map { it.id })
            assertEquals(null, controller.sends.value["osm"])
            assertEquals(NoteSend.Waiting, controller.sends.value["anon"])

            controller.flush()
            runCurrent()
            assertEquals(listOf(false, true, false), notes.signedIns)
            assertEquals(emptyList(), outbox.notes)
        }

    @Test
    fun dropSignedInWaitingKeepsInFlightTryingNoteInOutboxAndMemory() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Sent, NoteAnswer.Unreachable)
            val held = CompletableDeferred<Unit>()
            val outbox =
                FakeOutbox(
                    waiting("trying-osm", "In flight.", 10).copy(signedIn = true),
                    waiting("idle-osm", "Idle signed-in.", 20).copy(signedIn = true),
                    waiting("anon", "Anonymous.", 30).copy(signedIn = false),
                )
            notes.hold = held
            val controller = controller(notes, outbox)
            runCurrent()

            controller.dropSignedInWaiting()
            runCurrent()

            assertEquals(listOf("trying-osm", "anon"), outbox.notes.map { it.id })
            assertEquals(
                listOf("trying-osm", "anon"),
                controller.notesWaiting.value!!
                    .notes
                    .map { it.id },
            )

            notes.hold = null
            held.complete(Unit)
            runCurrent()

            assertEquals(listOf("anon"), outbox.notes.map { it.id })
        }

    @Test
    fun inFlightSignedInNoteReturningUnreachableAfterSignOutAndReSignInDoesNotQueue() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            val accountB = OsmNoteAuth("https://api.osm.test", "tok-b", userId = 202L, signInId = "sign-in-b")
            var activeAuth: OsmNoteAuth? = accountA
            val notes = FakeNotes(NoteAnswer.Unreachable)
            val held = CompletableDeferred<Unit>()
            notes.hold = held
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox, currentAuth = { activeAuth })
            runCurrent()

            controller.send("n1", target, "Signed-in note.", signedIn = true)
            runCurrent()
            assertEquals(mapOf("n1" to NoteSend.Sending), controller.sends.value)

            // User signs out and signs into a different account before the HTTP timeout returns.
            activeAuth = null
            controller.dropSignedInWaiting()
            runCurrent()
            activeAuth = accountB

            notes.hold = null
            held.complete(Unit)
            runCurrent()

            assertEquals(NoteSend.NotSent(NoteAnswer.Unauthorized), controller.sends.value["n1"])
            assertEquals(emptyList(), outbox.notes)
            assertEquals(false, controller.waiting.value)
        }

    @Test
    fun inFlightSignedInNoteReturningUnreachableAfterDropSignedInWaitingDoesNotQueueWithoutAuthProvider() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable)
            val held = CompletableDeferred<Unit>()
            notes.hold = held
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox)
            runCurrent()

            controller.send("n1", target, "Signed-in note.", signedIn = true)
            runCurrent()

            controller.dropSignedInWaiting()
            runCurrent()

            notes.hold = null
            held.complete(Unit)
            runCurrent()

            assertEquals(NoteSend.NotSent(NoteAnswer.Unauthorized), controller.sends.value["n1"])
            assertEquals(emptyList(), outbox.notes)
            assertEquals(false, controller.waiting.value)
        }

    @Test
    fun dropSignedInWaitingDeletesInFlightTryingNoteOnceUnreachableFinishes() =
        runTest {
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Unreachable)
            val held = CompletableDeferred<Unit>()
            val outbox =
                FakeOutbox(
                    waiting("trying-osm", "In flight.", 10).copy(signedIn = true),
                    waiting("anon", "Anonymous.", 20).copy(signedIn = false),
                )
            notes.hold = held
            val controller = controller(notes, outbox)
            runCurrent()

            controller.dropSignedInWaiting()
            runCurrent()
            assertEquals(listOf("trying-osm", "anon"), outbox.notes.map { it.id })

            notes.hold = null
            held.complete(Unit)
            runCurrent()

            assertEquals(listOf("anon"), outbox.notes.map { it.id })
            assertEquals(NoteSend.NotSent(NoteAnswer.Unauthorized), controller.sends.value["trying-osm"])
        }

    @Test
    fun waitingSignedInNoteBoundToAccountAIsNeverSentUnderAccountBAfterSessionExpiry() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            val accountB = OsmNoteAuth("https://api.osm.test", "tok-b", userId = 202L, signInId = "sign-in-b")
            var activeAuth: OsmNoteAuth? = accountA
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Sent)
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox, currentAuth = { activeAuth })
            runCurrent()

            controller.send("n1", target, "Note A", signedIn = true)
            runCurrent()
            assertEquals(listOf("n1"), outbox.notes.map { it.id })
            assertEquals(101L, outbox.notes.single().userId)

            // 401 clears A's session without dropSignedInWaiting, then B signs in.
            activeAuth = accountB
            controller.flush()
            runCurrent()

            // Only the initial attempt under A happened; flush held A's note instead of deleting or sending under B.
            assertEquals(1, notes.texts.size)
            val held = outbox.notes.single()
            assertEquals("n1", held.id)
            assertEquals(WaitingNoteStatus.NeedsSignIn, held.status)
            assertEquals(OSM_WRONG_ACCOUNT_REASON, held.errorReason)
            assertEquals(listOf(held), controller.notesWaiting.value?.notes)
            assertEquals(false, controller.waiting.value)

            // When A signs back in, the held note promotes and goes out once.
            activeAuth = OsmNoteAuth("https://api.osm.test", "tok-a2", userId = 101L, signInId = "sign-in-a2")
            controller.onSignedIn()
            runCurrent()
            assertEquals(2, notes.texts.size)
            assertEquals(emptyList(), outbox.notes)
            assertEquals(false, controller.waiting.value)
        }

    @Test
    fun waitingSignedInNoteHeldOn401SurvivesRestartHoldsForAccountBAndSendsWhenAccountAReturns() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            val accountA2 = OsmNoteAuth("https://api.osm.test", "tok-a2", userId = 101L, signInId = "sign-in-a2")
            val accountB = OsmNoteAuth("https://api.osm.test", "tok-b", userId = 202L, signInId = "sign-in-b")
            var activeAuth: OsmNoteAuth? = accountA
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Unauthorized, NoteAnswer.Sent)
            val outbox = FakeOutbox()
            val firstRun = controller(notes, outbox, currentAuth = { activeAuth })
            runCurrent()

            firstRun.send("n1", target, "Note A", signedIn = true)
            runCurrent()
            assertEquals(listOf("n1"), outbox.notes.map { it.id })

            // Online retry gets 401 Unauthorized -> note stays held in outbox with reason, background job stops.
            firstRun.flush()
            runCurrent()
            val after401 = outbox.notes.single()
            assertEquals("n1", after401.id)
            assertEquals(WaitingNoteStatus.NeedsSignIn, after401.status)
            assertEquals(OSM_SIGN_IN_ENDED_REASON, after401.errorReason)
            assertEquals(false, firstRun.waiting.value)
            assertEquals(listOf(after401), firstRun.notesWaiting.value?.notes)

            // App starts again with session cleared -> note stays held with its reason, not retried, job stays off.
            activeAuth = null
            val restarted = controller(notes, outbox, currentAuth = { activeAuth })
            runCurrent()
            assertEquals(2, notes.texts.size)
            val afterRestart = outbox.notes.single()
            assertEquals(WaitingNoteStatus.NeedsSignIn, afterRestart.status)
            assertEquals(OSM_SIGN_IN_ENDED_REASON, afterRestart.errorReason)
            assertEquals(false, restarted.waiting.value)
            assertEquals(listOf(afterRestart), restarted.notesWaiting.value?.notes)

            // Account B signs in -> note still stays held with wrong-account reason, not sent.
            activeAuth = accountB
            restarted.onSignedIn()
            runCurrent()
            assertEquals(2, notes.texts.size)
            val underB = outbox.notes.single()
            assertEquals(WaitingNoteStatus.NeedsSignIn, underB.status)
            assertEquals(OSM_WRONG_ACCOUNT_REASON, underB.errorReason)
            assertEquals(false, restarted.waiting.value)

            // Account A signs in again -> note goes out once.
            activeAuth = accountA2
            restarted.onSignedIn()
            runCurrent()
            assertEquals(3, notes.texts.size)
            assertEquals(emptyList(), outbox.notes)
            assertEquals(emptyList(), restarted.notesWaiting.value?.notes)
            assertEquals(false, restarted.waiting.value)
        }

    @Test
    fun heldSignedInNoteCanBeWithdrawnManuallyAndClearedOnExplicitSignOut() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Unreachable, NoteAnswer.Unauthorized)
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox, currentAuth = { accountA })
            runCurrent()

            controller.send("n1", target, "Held 1", signedIn = true)
            controller.send("n2", target, "Held 2", signedIn = true)
            runCurrent()
            controller.flush()
            runCurrent()

            assertEquals(listOf("n1", "n2"), outbox.notes.map { it.id })
            assertEquals(listOf(WaitingNoteStatus.NeedsSignIn, WaitingNoteStatus.NeedsSignIn), outbox.notes.map { it.status })
            assertEquals(false, controller.waiting.value)

            // User deletes one held note by hand.
            controller.withdraw("n1")
            runCurrent()
            assertEquals(listOf("n2"), outbox.notes.map { it.id })

            // Explicit sign-out removes remaining signed-in held notes.
            controller.clearSignedInWaiting()
            assertEquals(emptyList(), outbox.notes)
            assertEquals(false, controller.waiting.value)
        }

    @Test
    fun heldSignedInNoteDoesNotBlockSubsequentAnonymousNoteAndStopsJobAfterAnonSends() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Unreachable, NoteAnswer.Unauthorized, NoteAnswer.Sent)
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox, currentAuth = { accountA })
            runCurrent()

            controller.send("signed", target, "Signed", signedIn = true)
            controller.send("anon", target, "Anon", signedIn = false)
            runCurrent()
            assertEquals(listOf("signed", "anon"), outbox.notes.map { it.id })

            controller.flush()
            runCurrent()

            val held = outbox.notes.single()
            assertEquals("signed", held.id)
            assertEquals(WaitingNoteStatus.NeedsSignIn, held.status)
            assertEquals(false, controller.waiting.value)
        }

    @Test
    fun unknownAccountNoteBindsUserIdWhenKnownOnSameSignInAndResumesAfter401ReSignIn() =
        runTest {
            var activeAuth: OsmNoteAuth? = OsmNoteAuth("https://api.osm.test", "tok-a", userId = null, signInId = "sign-in-a")
            val notes = FakeNotes(NoteAnswer.Unreachable, NoteAnswer.Unauthorized, NoteAnswer.Sent)
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox, currentAuth = { activeAuth })
            runCurrent()

            controller.send("n1", target, "Note A", signedIn = true)
            runCurrent()
            assertNull(outbox.notes.single().userId)

            // Same sign-in learns userId -> note binds 101L, hits 401 -> held.
            activeAuth = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            controller.onSignedIn()
            runCurrent()
            assertEquals(101L, outbox.notes.single().userId)
            assertEquals(WaitingNoteStatus.NeedsSignIn, outbox.notes.single().status)

            // Re-sign-in with new signInId and same userId -> note goes out.
            activeAuth = OsmNoteAuth("https://api.osm.test", "tok-a2", userId = 101L, signInId = "sign-in-a2")
            controller.onSignedIn()
            runCurrent()
            assertEquals(emptyList(), outbox.notes)
            assertEquals(3, notes.texts.size)
        }

    @Test
    fun queuingSignedInNoteAfterClearSignedInWaitingUpdatesWaitingSignalImmediately() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            var activeAuth: OsmNoteAuth? = null
            val notes = FakeNotes(NoteAnswer.Unreachable)
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox, currentAuth = { activeAuth })
            runCurrent()

            controller.clearSignedInWaiting()
            activeAuth = accountA
            controller.send("n1", target, "Queued right after sign-in", signedIn = true)
            runCurrent()

            assertEquals(NoteSend.Waiting, controller.sends.value["n1"])
            assertEquals(true, controller.waiting.value)
        }

    @Test
    fun inFlightSignedInNoteDoesNotQueueWhenSignOutRunsWhilePostCheckSuspends() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            var activeAuth: OsmNoteAuth? = accountA
            var calls = 0
            val postAuthGate = CompletableDeferred<Unit>()
            val notes = FakeNotes(NoteAnswer.Unreachable)
            val outbox = FakeOutbox()
            val controller =
                controller(
                    notes,
                    outbox,
                    currentAuth = {
                        calls++
                        if (calls == 2) postAuthGate.await()
                        activeAuth
                    },
                )
            runCurrent()

            controller.send("n1", target, "Note A", signedIn = true)
            runCurrent()

            // While send() suspends on the post-create auth check, clearSignedInWaiting increments signedOutEpoch.
            activeAuth = null
            controller.clearSignedInWaiting()
            activeAuth = accountA
            postAuthGate.complete(Unit)
            runCurrent()

            assertEquals(NoteSend.NotSent(NoteAnswer.Unauthorized), controller.sends.value["n1"])
            assertEquals(emptyList(), outbox.notes)
            assertEquals(false, controller.waiting.value)
        }

    @Test
    fun signingOutAccountBKeepsAccountAHeldNoteAndAnonymousNoteWhileDeletingAccountBNote() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            val accountB = OsmNoteAuth("https://api.osm.test", "tok-b", userId = 202L, signInId = "sign-in-b")
            var activeAuth: OsmNoteAuth? = accountA
            val notes =
                FakeNotes(
                    NoteAnswer.Unreachable,
                    NoteAnswer.Unreachable,
                    NoteAnswer.Unauthorized,
                    NoteAnswer.Unreachable,
                    NoteAnswer.Unreachable,
                    NoteAnswer.Unreachable,
                )
            val outbox = FakeOutbox()
            val controller = controller(notes, outbox, currentAuth = { activeAuth })
            runCurrent()

            controller.send("n-a", target, "Note A", signedIn = true)
            controller.send("n-anon", target, "Anon", signedIn = false)
            runCurrent()
            controller.flush()
            runCurrent()

            activeAuth = accountB
            controller.onSignedIn()
            runCurrent()
            controller.send("n-b", target, "Note B", signedIn = true)
            runCurrent()

            assertEquals(listOf("n-a", "n-anon", "n-b"), outbox.notes.map { it.id })
            activeAuth = null
            controller.clearSignedInWaiting(accountB.accountKey())

            assertEquals(listOf("n-a", "n-anon"), outbox.notes.map { it.id })
            assertEquals(WaitingNoteStatus.NeedsSignIn, outbox.notes.first { it.id == "n-a" }.status)
            assertEquals(NoteSend.NotSent(NoteAnswer.Unauthorized), controller.sends.value["n-a"])
            assertEquals(null, controller.sends.value["n-b"])
            assertEquals(true, controller.waiting.value)
        }

    @Test
    fun scopedSignOutLeavesOtherServerNoteAndSparesInFlightTryingOnlyForMatchingAccount() =
        runTest {
            val accountDev = OsmNoteAuth("https://dev.osm.test", "tok-dev", userId = 202L, signInId = "sign-in-dev")
            val accountMain = OsmNoteAuth("https://api.osm.test", "tok-main", userId = 202L, signInId = "sign-in-main")
            var activeAuth: OsmNoteAuth? = accountMain
            val gate = CompletableDeferred<Unit>()
            val notes =
                FakeNotes(
                    NoteAnswer.Unreachable,
                    NoteAnswer.Unreachable,
                    NoteAnswer.Unreachable,
                ).apply { hold = gate }
            val otherServerNote =
                WaitingNote(
                    id = "n-dev",
                    target = target,
                    text = "Dev server note",
                    writtenAt = 50L,
                    signedIn = true,
                    serverUrl = accountDev.serverUrl,
                    userId = 202L,
                    signInId = "sign-in-dev",
                    status = WaitingNoteStatus.NeedsSignIn,
                )
            val outbox = FakeOutbox(otherServerNote)
            val controller = controller(notes, outbox, currentAuth = { activeAuth })
            runCurrent()

            gate.complete(Unit)
            controller.send("n-main", target, "Main server note", signedIn = true)
            runCurrent()
            assertEquals(listOf("n-dev", "n-main"), outbox.notes.map { it.id })

            // Hold next flush while n-main is in flight, then sign out of accountMain.
            notes.hold = CompletableDeferred()
            controller.flush()
            runCurrent()
            assertEquals("n-main", controller.notesWaiting.value?.sending)

            activeAuth = null
            controller.clearSignedInWaiting(accountMain.accountKey())
            // n-dev (same userId on another server) stayed; n-main stayed only until its HTTP call finishes.
            assertEquals(listOf("n-dev", "n-main"), outbox.notes.map { it.id })

            notes.hold?.complete(Unit)
            runCurrent()
            assertEquals(listOf("n-dev"), outbox.notes.map { it.id })
        }
}
