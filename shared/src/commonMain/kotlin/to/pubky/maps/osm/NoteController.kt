package to.pubky.maps.osm

import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.config.loadedServers
import kotlin.concurrent.Volatile
import kotlin.time.Clock

/** Where a note of one note page is: on its way, taken, waiting for a connection, or not sent and why. */
sealed interface NoteSend {
    data object Sending : NoteSend

    data object Sent : NoteSend

    /** No server could be reached: the note waits on the phone and is tried again once it is online. */
    data object Waiting : NoteSend

    /** Not sent: [answer] says whether a server refused it or none answered. The text stays on the page. */
    data class NotSent(
        val answer: NoteAnswer,
    ) : NoteSend
}

/**
 * The notes that wait on the phone for a connection, oldest first, as the Notes waiting page lists
 * them; [sending] is the one on its way now, which can no longer be deleted.
 */
data class NotesWaiting(
    val notes: List<WaitingNote>,
    val sending: String? = null,
)

/**
 * Sends the notes of the note pages, each named by its page's [pageId] (kept over the page being laid
 * out anew), so a page rotated or reopened while its note is on its way shows how it went, and a new
 * page starts empty. Runs in [scope], which outlives the page: closing the page while the note is
 * sent does not stop it. One note per page: a page sends again only after its note was not sent.
 *
 * A note no server could be reached for ([NoteAnswer.Unreachable]: the request reached none, so it
 * cannot become two) waits in the [outbox] on the phone instead of being lost, and goes when asked
 * ([flush]: the phone has a network again, the app comes to the front or starts, the outbox job runs),
 * oldest first, until the servers still cannot be reached. A waiting note that is not taken otherwise
 * (refused, failed, or no answer in time: it may be on the map) leaves the outbox, and the page, when
 * still open, says why. The first round waits for [ready], and waiting notes go through [waitingNotes]
 * ([settingsNoteController]: the user's own list read from the phone, so a note never goes to a server
 * the user removed). Each try is marked in the outbox before it goes: a note still marked when the app
 * starts (it stopped before the answer, or the phone could not delete the note) may be on the map, so
 * it leaves as one with no answer, never going twice; a note that cannot be marked is not tried. While
 * the app runs, a note that reached no server but could not be unmarked is remembered and still waits,
 * and a note that got its answer but could not be deleted is remembered too: the next round only
 * deletes it, and its page keeps the answer it had. The user may delete a waiting note ([withdraw])
 * until its try starts; a round never tries a note deleted after it read the outbox. Without an outbox
 * such a note is not sent, and the page keeps its text to send again.
 */
class NoteController(
    private val notes: OsmNotes,
    private val scope: CoroutineScope,
    private val outbox: NoteOutbox? = null,
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val clock: Clock = Clock.System,
    /** Sends the outbox's waiting notes; the user's own notes go through [notes]. */
    private val waitingNotes: OsmNotes = notes,
    private val ready: suspend () -> Unit = {},
    private val currentAuth: suspend () -> OsmNoteAuth? = { null },
) {
    private val _sends = MutableStateFlow<Map<String, NoteSend>>(emptyMap())

    /** The note of each page that sent one. */
    val sends: StateFlow<Map<String, NoteSend>> = _sends.asStateFlow()

    private val _waiting = MutableStateFlow(if (outbox == null) false else null)

    /** Whether notes wait in the outbox for a connection; null until the outbox was read. */
    val waiting: StateFlow<Boolean?> = _waiting.asStateFlow()

    private val _notesWaiting = MutableStateFlow(if (outbox == null) NotesWaiting(emptyList()) else null)

    /**
     * The notes the user can see waiting: not those that got their answer or may be on the map from a
     * try the app stopped in (they leave in the next round); null until the outbox was read.
     */
    val notesWaiting: StateFlow<NotesWaiting?> = _notesWaiting.asStateFlow()

    /** One change of the outbox at a time, so [waiting] and [notesWaiting] follow what it holds. */
    private val outboxLock = Mutex()

    /** What the outbox holds, as last read or changed. */
    private var kept = emptyList<WaitingNote>()

    /** The note whose try is under way: its request may reach a server, so it is not deleted. */
    private var trying: String? = null

    /** Notes still marked on their way although their last try reached no server (the unmark failed). */
    private var notTried = emptySet<String>()

    /** Notes still in the outbox although they got their answer (the delete failed); their pages show it. */
    private var settled = emptySet<String>()

    /** In-flight signed-in trying note marked for deletion once its current HTTP call finishes without sending. */
    private var dropAfterRun = emptySet<String>()

    private var hasKnownAuth = false
    private var lastKnownAuth: OsmNoteAuth? = null

    @Volatile
    private var signedOutEpoch = 0L

    /** Asks for the waiting notes to be sent; asks that come while they are sent make one more round. */
    private val flushes = Channel<Unit>(Channel.CONFLATED)

    init {
        outbox?.let { box ->
            scope.launch {
                outboxLock.withLock {
                    kept = read(box)
                    // A page Android brought back after stopping the app finds how its note is.
                    _sends.update { sends -> kept.associate { it.id to it.shownAtStart() } + sends }
                    publish()
                }
                // Before any note is marked, so waiting here never makes one look maybe sent.
                ready()
                flushes.consumeEach { sendWaiting(box) }
            }
            flush()
        }
    }

    fun send(
        pageId: String,
        target: NoteTarget,
        text: String,
        signedIn: Boolean = false,
    ) {
        val earlier = _sends.value[pageId]
        if (!canSendNote(target, text) || earlier == NoteSend.Sending || earlier == NoteSend.Sent || earlier == NoteSend.Waiting) {
            return
        }
        _sends.update { it + (pageId to NoteSend.Sending) }
        scope.launch {
            val epochAtStart = signedOutEpoch
            val authAtStart = if (signedIn) currentAuth() else null
            val answer = notes.create(target, text, signedIn)
            val send =
                when {
                    answer == NoteAnswer.Sent -> {
                        removeIfWaiting(pageId)
                        NoteSend.Sent
                    }

                    answer == NoteAnswer.NoAnswer -> {
                        removeIfWaiting(pageId)
                        NoteSend.NotSent(answer)
                    }

                    answer == NoteAnswer.Unreachable -> {
                        val latestAuth = if (signedIn) currentAuth() else null
                        if (signedIn &&
                            (signedOutEpoch != epochAtStart || (authAtStart != null && !sameOsmSignInSession(authAtStart, latestAuth)))
                        ) {
                            NoteSend.NotSent(NoteAnswer.Unauthorized)
                        } else {
                            val boundUserId = if (signedIn) boundOsmUserId(authAtStart, latestAuth) else null
                            val queued =
                                WaitingNote(
                                    id = pageId,
                                    target = target,
                                    text = text,
                                    writtenAt = clock.now().toEpochMilliseconds(),
                                    signedIn = signedIn,
                                    serverUrl = if (signedIn) authAtStart?.serverUrl else null,
                                    userId = boundUserId,
                                    signInId = if (signedIn) authAtStart?.signInId else null,
                                )
                            when (
                                keep(
                                    queued,
                                    expectedEpoch = if (signedIn) epochAtStart else null,
                                    auth = if (signedIn) latestAuth ?: authAtStart else null,
                                )
                            ) {
                                OutboxKeepResult.Kept -> NoteSend.Waiting
                                OutboxKeepResult.SignedOut -> NoteSend.NotSent(NoteAnswer.Unauthorized)
                                OutboxKeepResult.Failed -> NoteSend.NotSent(NoteAnswer.Unreachable)
                            }
                        }
                    }

                    else -> {
                        NoteSend.NotSent(answer)
                    }
                }
            // A page closed for good while its note was on its way has nothing to show it on.
            _sends.update { if (pageId in it) it + (pageId to send) else it }
        }
    }

    /** Sends the notes that wait for a connection, now; nothing when none waits. */
    fun flush() {
        flushes.trySend(Unit)
    }

    /** Promotes any `NeedsSignIn` notes matching the newly signed-in account and flushes the outbox. */
    fun onSignedIn() {
        val box = outbox ?: return
        scope.launch {
            val auth = currentAuth() ?: return@launch
            outboxLock.withLock {
                lastKnownAuth = auth
                hasKnownAuth = true
                bindKnownUserIdLocked(box, auth)
                val resumed =
                    kept.filter {
                        it.id !in settled && it.status == WaitingNoteStatus.NeedsSignIn && it.matchesAccount(auth)
                    }
                for (note in resumed) {
                    promoteToWaitingLocked(box, note)
                }
                publish()
            }
            flush()
        }
    }

    /** The page [pageId] was closed for good: a note on its way still goes, but nothing shows how it went. */
    fun forget(pageId: String) = _sends.update { it - pageId }

    /**
     * Deletes the waiting note [id] from the phone: it never goes. Nothing happens while its try is under
     * way ([NotesWaiting.sending]) or when the phone's storage fails the delete (it stays listed).
     */
    fun withdraw(id: String) {
        val box = outbox ?: return
        scope.launch {
            outboxLock.withLock {
                if (id == trying || kept.none { it.id == id }) return@launch
                if (onDisk { box.delete(id) } == null) return@launch
                kept = kept.filterNot { it.id == id }
                notTried = notTried - id
                settled = settled - id
                dropAfterRun = dropAfterRun - id
                publish()
            }
            _sends.update { it - id }
        }
    }

    /**
     * Deletes waiting notes tied to a signed-in OpenStreetMap account when the user signs out (scoped
     * to [account] when provided, keeping held items belonging to other accounts untouched),
     * suspending until the outbox and memory state reflect the removal. Any matching in-flight batch
     * note is marked in [dropAfterRun] to be deleted once its call finishes without sending.
     */
    suspend fun clearSignedInWaiting(account: OsmAccountKey? = null) {
        signedOutEpoch++
        val box = outbox ?: return
        val removedIds =
            outboxLock.withLock {
                if (onDisk { box.deleteSignedIn(exceptId = trying, account = account) } == null) return
                val tryingMatches =
                    trying?.takeIf { id ->
                        kept.any { it.id == id && it.signedIn && (account == null || it.matchesAccount(account)) }
                    }
                if (tryingMatches != null) dropAfterRun = dropAfterRun + tryingMatches
                val removed =
                    kept
                        .filter { it.signedIn && it.id != trying && (account == null || it.matchesAccount(account)) }
                        .map { it.id }
                        .toSet()
                kept = kept.filterNot { it.id in removed }
                notTried = notTried - removed
                settled = settled - removed
                lastKnownAuth = null
                hasKnownAuth = true
                publish()
                removed
            }
        if (removedIds.isNotEmpty()) _sends.update { it - removedIds }
    }

    private suspend fun removeIfWaiting(id: String) {
        val box = outbox ?: return
        outboxLock.withLock {
            if (kept.none { it.id == id }) return@withLock
            if (onDisk { box.delete(id) } != null) {
                kept = kept.filterNot { it.id == id }
                settled = settled - id
            } else {
                settled = settled + id
            }
            notTried = notTried - id
            dropAfterRun = dropAfterRun - id
            publish()
        }
    }

    /** Launches [clearSignedInWaiting] in [scope] without waiting for completion. */
    fun dropSignedInWaiting(account: OsmAccountKey? = null) {
        signedOutEpoch++
        if (outbox == null) return
        scope.launch { clearSignedInWaiting(account) }
    }

    /** Puts [note] in the outbox unless [expectedEpoch] was invalidated by sign-out while in flight. */
    private suspend fun keep(
        note: WaitingNote,
        expectedEpoch: Long?,
        auth: OsmNoteAuth? = null,
    ): OutboxKeepResult {
        val box = outbox ?: return OutboxKeepResult.Failed
        return outboxLock.withLock {
            if (expectedEpoch != null && signedOutEpoch != expectedEpoch) return@withLock OutboxKeepResult.SignedOut
            val stored = onDisk { box.put(note) } != null
            if (stored) {
                if (note.signedIn && auth != null) {
                    lastKnownAuth = auth
                    hasKnownAuth = true
                }
                kept = (kept.filterNot { it.id == note.id } + note).sortedBy { it.writtenAt }
                publish()
                OutboxKeepResult.Kept
            } else {
                OutboxKeepResult.Failed
            }
        }
    }

    private suspend fun sendWaiting(box: NoteOutbox) {
        val read =
            outboxLock.withLock {
                // What the phone holds now: also notes an earlier read failed to see. A note missing
                // from [kept] below was deleted by the user after this read.
                onDisk { box.waiting() }?.also {
                    kept = it
                    publish()
                } ?: emptyList()
            }
        val (mayBeSent, _) = read.partition { it.onItsWay && it.id !in notTried && it.status == WaitingNoteStatus.Waiting }
        for (note in mayBeSent) settle(box, note, NoteAnswer.NoAnswer.takeUnless { note.id in settled })

        val hasSignedIn = outboxLock.withLock { kept.any { it.id !in settled && it.signedIn } }
        val auth = if (hasSignedIn) currentAuth() else null
        val toSend =
            outboxLock.withLock {
                if (hasSignedIn) {
                    lastKnownAuth = auth
                    hasKnownAuth = true
                    if (auth == null) {
                        val needSignIn =
                            kept.filter {
                                it.id !in settled &&
                                    it.signedIn &&
                                    it.serverUrl != null &&
                                    (it.status == WaitingNoteStatus.Waiting || it.errorReason != OSM_SIGN_IN_ENDED_REASON)
                            }
                        for (note in needSignIn) {
                            holdWithOutcomeLocked(box, note, WaitingNoteStatus.NeedsSignIn, OSM_SIGN_IN_ENDED_REASON)
                        }
                    } else {
                        bindKnownUserIdLocked(box, auth)
                        val resumed =
                            kept.filter {
                                it.id !in settled && it.status == WaitingNoteStatus.NeedsSignIn && it.matchesAccount(auth)
                            }
                        for (note in resumed) {
                            promoteToWaitingLocked(box, note)
                        }
                        val mismatched =
                            kept.filter {
                                it.id !in settled &&
                                    it.signedIn &&
                                    !it.matchesAccount(auth) &&
                                    (it.status == WaitingNoteStatus.Waiting || it.errorReason != OSM_WRONG_ACCOUNT_REASON)
                            }
                        for (note in mismatched) {
                            holdWithOutcomeLocked(box, note, WaitingNoteStatus.NeedsSignIn, OSM_WRONG_ACCOUNT_REASON)
                        }
                    }
                    publish()
                }
                kept.filter {
                    it.id !in settled &&
                        it.status == WaitingNoteStatus.Waiting &&
                        (!it.signedIn || it.matchesAccount(auth))
                }
            }

        for (note in toSend) {
            val current =
                outboxLock.withLock {
                    // The user deleted or held it after this round read the outbox.
                    val fresh = kept.firstOrNull { it.id == note.id } ?: return@withLock null
                    if (fresh.id in settled || fresh.status != WaitingNoteStatus.Waiting || fresh.id in dropAfterRun) {
                        return@withLock null
                    }
                    val done = onDisk { box.setOnItsWay(fresh.id, true) } != null
                    if (!done) return@withLock null
                    notTried = notTried - fresh.id
                    trying = fresh.id
                    val updated = fresh.copy(onItsWay = true)
                    kept = kept.map { if (it.id == fresh.id) updated else it }
                    publish()
                    updated
                } ?: continue

            val answer =
                waitingNotes.create(
                    current.target,
                    current.text,
                    current.signedIn,
                    current.serverUrl,
                    current.userId,
                    current.signInId,
                )
            if (answer == NoteAnswer.Unreachable) {
                var droppedAfterSignOut = false
                outboxLock.withLock {
                    if (current.id in dropAfterRun) {
                        droppedAfterSignOut = true
                        deleteDroppedLocked(box, current)
                    } else {
                        // A mark left on a note that reached no server would settle it as maybe sent: remember it.
                        if (onDisk { box.setOnItsWay(current.id, false) } == null) notTried = notTried + current.id
                        kept = kept.map { if (it.id == current.id) it.copy(onItsWay = false) else it }
                    }
                    trying = null
                    publish()
                }
                if (droppedAfterSignOut) {
                    _sends.update { if (current.id in it) it + (current.id to NoteSend.NotSent(NoteAnswer.Unauthorized)) else it }
                    continue
                }
                // Still no server reached: the later notes would reach none either.
                return
            }
            if (answer == NoteAnswer.Unauthorized) {
                val droppedAlready = outboxLock.withLock { current.id in dropAfterRun }
                val latestAuth = if (!droppedAlready && current.signedIn) currentAuth() else null
                var heldIds = emptyList<String>()
                var handledAsHeldOrDropped = false
                outboxLock.withLock {
                    if (current.id in dropAfterRun) {
                        deleteDroppedLocked(box, current)
                        heldIds = listOf(current.id)
                        handledAsHeldOrDropped = true
                    } else if (current.signedIn) {
                        val reason =
                            if (latestAuth != null && !current.matchesAccount(latestAuth)) {
                                OSM_WRONG_ACCOUNT_REASON
                            } else {
                                OSM_SIGN_IN_ENDED_REASON
                            }
                        holdWithOutcomeLocked(box, current, WaitingNoteStatus.NeedsSignIn, reason)
                        val newlyHeld = mutableListOf(current.id)
                        for (other in kept) {
                            if (other.id != current.id &&
                                other.id !in settled &&
                                other.status == WaitingNoteStatus.Waiting &&
                                sameAccountBinding(current, other)
                            ) {
                                holdWithOutcomeLocked(box, other, WaitingNoteStatus.NeedsSignIn, reason)
                                newlyHeld += other.id
                            }
                        }
                        heldIds = newlyHeld
                        if (reason == OSM_SIGN_IN_ENDED_REASON) {
                            lastKnownAuth = null
                            hasKnownAuth = true
                        }
                        handledAsHeldOrDropped = true
                    }
                    if (handledAsHeldOrDropped) {
                        trying = null
                        publish()
                    }
                }
                if (handledAsHeldOrDropped) {
                    _sends.update { sends ->
                        heldIds.fold(sends) { acc, id ->
                            if (id in acc) acc + (id to NoteSend.NotSent(NoteAnswer.Unauthorized)) else acc
                        }
                    }
                    continue
                }
            }
            settle(box, current, answer)
        }
    }

    private suspend fun deleteDroppedLocked(
        box: NoteOutbox,
        note: WaitingNote,
    ) {
        dropAfterRun = dropAfterRun - note.id
        if (onDisk { box.delete(note.id) } != null) {
            kept = kept.filterNot { it.id == note.id }
            settled = settled - note.id
        } else {
            settled = settled + note.id
        }
    }

    private suspend fun holdWithOutcomeLocked(
        box: NoteOutbox,
        note: WaitingNote,
        status: WaitingNoteStatus,
        reason: String?,
    ) {
        if (onDisk { box.setOutcome(note.id, status, reason) } == null && note.onItsWay) {
            notTried = notTried + note.id
        }
        kept =
            kept.map {
                if (it.id == note.id) it.copy(onItsWay = false, status = status, errorReason = reason) else it
            }
    }

    private suspend fun bindKnownUserIdLocked(
        box: NoteOutbox,
        auth: OsmNoteAuth,
    ) {
        val knownId = auth.userId ?: return
        val knownSignIn = auth.signInId ?: return
        val authServer = ServerUrl.parse(auth.serverUrl)
        val toBind =
            kept.filter { note ->
                note.signedIn &&
                    note.userId == null &&
                    note.serverUrl != null &&
                    ServerUrl.parse(note.serverUrl) == authServer &&
                    note.signInId == knownSignIn
            }
        if (toBind.isEmpty()) return
        val boundIds = mutableSetOf<String>()
        for (note in toBind) {
            if (onDisk { box.setUserId(note.id, knownId) } != null) {
                boundIds += note.id
            }
        }
        if (boundIds.isNotEmpty()) {
            kept = kept.map { if (it.id in boundIds) it.copy(userId = knownId) else it }
        }
    }

    private suspend fun promoteToWaitingLocked(
        box: NoteOutbox,
        note: WaitingNote,
    ) {
        if (onDisk { box.setOutcome(note.id, WaitingNoteStatus.Waiting, null) } != null) {
            kept =
                kept.map {
                    if (it.id == note.id) it.copy(onItsWay = false, status = WaitingNoteStatus.Waiting, errorReason = null) else it
                }
        }
    }

    private fun sameAccountBinding(
        first: WaitingNote,
        second: WaitingNote,
    ): Boolean {
        if (!first.signedIn || !second.signedIn) return false
        val firstServer = first.serverUrl ?: return false
        val secondServer = second.serverUrl ?: return false
        if (ServerUrl.parse(firstServer) != ServerUrl.parse(secondServer)) return false
        if (first.userId != null && second.userId != null) return first.userId == second.userId
        if (first.signInId != null && second.signInId != null) return first.signInId == second.signInId
        return false
    }

    /**
     * [note] got its [answer]: it leaves the outbox, and its page, when open, shows the answer; a null
     * [answer] only deletes a note that got one in an earlier round.
     */
    private suspend fun settle(
        box: NoteOutbox,
        note: WaitingNote,
        answer: NoteAnswer?,
    ) {
        outboxLock.withLock {
            dropAfterRun = dropAfterRun - note.id
            // A delete the phone's storage failed leaves the note marked: the next round deletes it
            // again, without sending it, and its page keeps this answer.
            if (onDisk { box.delete(note.id) } != null) {
                kept = kept.filterNot { it.id == note.id }
                settled = settled - note.id
            } else {
                settled = settled + note.id
            }
            if (trying == note.id) trying = null
            publish()
        }
        if (answer == null) return
        val send = if (answer == NoteAnswer.Sent) NoteSend.Sent else NoteSend.NotSent(answer)
        _sends.update { if (note.id in it) it + (note.id to send) else it }
    }

    /** Shows what the outbox holds; called with [outboxLock] held. */
    private fun publish() {
        _waiting.value =
            kept.any { note ->
                note.id in settled ||
                    (note.status.autoRetry && (!note.signedIn || !hasKnownAuth || note.matchesAccount(lastKnownAuth)))
            }
        val shown = kept.filter { it.id !in settled && (it.id == trying || !it.onItsWay || it.id in notTried) }
        _notesWaiting.value = NotesWaiting(shown, trying)
    }

    /** How a page finds a kept note when the app starts: waiting, held for sign-in, or maybe on the map when a try was cut off. */
    private fun WaitingNote.shownAtStart(): NoteSend =
        when (status) {
            WaitingNoteStatus.Waiting -> if (onItsWay) NoteSend.NotSent(NoteAnswer.NoAnswer) else NoteSend.Waiting
            WaitingNoteStatus.NeedsSignIn -> NoteSend.NotSent(NoteAnswer.Unauthorized)
        }

    private suspend fun read(box: NoteOutbox): List<WaitingNote> = onDisk { box.waiting() } ?: emptyList()

    /** [block] on [io]; null when the phone's storage failed it. */
    private suspend fun <T> onDisk(block: () -> T): T? =
        withContext(io) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
}

/**
 * The notes of the app, sent through [client] to the OpenStreetMap API servers of [settings]. A note
 * the user sends goes to the list in use: the built-in one while the settings file cannot be opened,
 * so it never waits on failing storage. The notes waiting in [outbox] go only once the settings were
 * read from the phone, and only to the user's own list ([SettingsRepository.stored]), never to a
 * built-in server the user removed.
 */
fun settingsNoteController(
    client: HttpClient,
    settings: SettingsRepository,
    scope: CoroutineScope,
    outbox: NoteOutbox,
    io: CoroutineDispatcher,
    clock: Clock = Clock.System,
    osmAuth: suspend () -> OsmNoteAuth? = { null },
    onOsmUnauthorized: (String) -> Unit = {},
): NoteController =
    NoteController(
        HttpOsmNotes(
            client,
            servers = { settings.settings.filterNotNull().loadedServers(Service.OsmApi) },
            auth = osmAuth,
            onUnauthorized = onOsmUnauthorized,
        ),
        scope,
        outbox = outbox,
        io = io,
        clock = clock,
        // Before any note is marked: one stopped while it waits for its servers would look maybe sent.
        ready = { settings.stored.first() },
        waitingNotes =
            HttpOsmNotes(
                client,
                servers = { settings.stored.loadedServers(Service.OsmApi) },
                auth = osmAuth,
                onUnauthorized = onOsmUnauthorized,
            ),
        currentAuth = osmAuth,
    )
