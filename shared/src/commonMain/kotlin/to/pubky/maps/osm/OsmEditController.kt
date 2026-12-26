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
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.config.loadedServers
import to.pubky.maps.links.OsmId
import kotlin.time.Clock

/** Where one OpenStreetMap place correction page is: sending, sent, waiting offline, or failed. */
sealed interface OsmEditSend {
    data object Sending : OsmEditSend

    data object Sent : OsmEditSend

    data object Waiting : OsmEditSend

    data class NotSent(
        val answer: OsmEditAnswer,
    ) : OsmEditSend
}

/** Waiting OpenStreetMap place edits listed in Settings alongside waiting notes. */
data class OsmEditsWaiting(
    val edits: List<WaitingOsmEdit>,
    val sending: Set<String> = emptySet(),
)

/**
 * Coordinates reading, sending, queuing offline, and showing optimistic local overrides for
 * OpenStreetMap place corrections. Mirrors [NoteController]'s outbox safety: waiting edits wait for
 * [ready] before marking `onItsWay`, cut-off runs settle as [OsmEditAnswer.NoAnswer], and nearby
 * queued edits flush together in one changeset per batch.
 */
class OsmEditController(
    private val edits: OsmEdits,
    private val scope: CoroutineScope,
    private val outbox: OsmEditOutbox? = null,
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val clock: Clock = Clock.System,
    private val waitingEdits: OsmEdits = edits,
    private val ready: suspend () -> Unit = {},
) {
    private val _sends = MutableStateFlow<Map<String, OsmEditSend>>(emptyMap())
    val sends: StateFlow<Map<String, OsmEditSend>> = _sends.asStateFlow()

    private val _waiting = MutableStateFlow(if (outbox == null) false else null)
    val waiting: StateFlow<Boolean?> = _waiting.asStateFlow()

    private val _editsWaiting = MutableStateFlow(if (outbox == null) OsmEditsWaiting(emptyList()) else null)
    val editsWaiting: StateFlow<OsmEditsWaiting?> = _editsWaiting.asStateFlow()

    private val _localEdits = MutableStateFlow<Map<OsmId, LocalOsmEdit>>(emptyMap())
    val localEdits: StateFlow<Map<OsmId, LocalOsmEdit>> = _localEdits.asStateFlow()

    private val outboxLock = Mutex()
    private var kept = emptyList<WaitingOsmEdit>()
    private var trying = emptySet<String>()
    private var tryingOsms = emptySet<OsmId>()
    private var notTried = emptySet<String>()
    private var settled = emptySet<String>()
    private val flushes = Channel<Unit>(Channel.CONFLATED)

    init {
        outbox?.let { box ->
            scope.launch {
                outboxLock.withLock {
                    kept = read(box)
                    _localEdits.value = onDisk { box.localEdits() } ?: emptyMap()
                    _sends.update { sends -> kept.associate { it.id to it.shownAtStart() } + sends }
                    publish()
                }
                ready()
                flushes.consumeEach { sendWaiting(box) }
            }
            flush()
        }
    }

    suspend fun fetchLive(osm: OsmId): OsmEditFetchResult = edits.fetch(osm)

    fun send(
        pageId: String,
        target: OsmEditTarget,
        patch: OsmEditPatch,
        comment: String,
        surveyed: Boolean,
    ) {
        val earlier = _sends.value[pageId]
        if (patch.isEmpty || earlier == OsmEditSend.Sending || earlier == OsmEditSend.Sent || earlier == OsmEditSend.Waiting) {
            return
        }
        _sends.update { it + (pageId to OsmEditSend.Sending) }
        scope.launch {
            val answer = edits.submit(target, patch, comment, surveyed)
            val now = clock.now().toEpochMilliseconds()
            val send =
                when (answer) {
                    is OsmEditAnswer.Sent -> {
                        recordLocalEdit(LocalOsmEdit(target.osm, patch, sent = true, editedAt = now))
                        OsmEditSend.Sent
                    }

                    OsmEditAnswer.Unreachable -> {
                        val queued = WaitingOsmEdit(pageId, target, patch, comment, surveyed, now)
                        if (keep(queued)) {
                            recordLocalEdit(LocalOsmEdit(target.osm, patch, sent = false, editedAt = now))
                            OsmEditSend.Waiting
                        } else {
                            OsmEditSend.NotSent(answer)
                        }
                    }

                    else -> {
                        OsmEditSend.NotSent(answer)
                    }
                }
            _sends.update { if (pageId in it) it + (pageId to send) else it }
        }
    }

    /** Clears a conflict or failure on [pageId] so the user can edit or try again. */
    fun clearSend(pageId: String) {
        _sends.update { it - pageId }
    }

    fun flush() {
        flushes.trySend(Unit)
    }

    fun forget(pageId: String) = _sends.update { it - pageId }

    fun withdraw(id: String) {
        val box = outbox ?: return
        scope.launch {
            outboxLock.withLock {
                val target = kept.firstOrNull { it.id == id } ?: return@launch
                if (id in trying) return@launch
                if (onDisk { box.delete(id) } == null) return@launch
                kept = kept.filterNot { it.id == id }
                notTried = notTried - id
                settled = settled - id
                val remaining = kept.filter { it.target.osm == target.target.osm }
                if (remaining.isEmpty()) {
                    val existingLocal = _localEdits.value[target.target.osm]
                    if (existingLocal != null && !existingLocal.sent) {
                        onDisk { box.deleteLocalEdit(target.target.osm) }
                        _localEdits.update { it - target.target.osm }
                    }
                } else {
                    val mergedPatch = remaining.drop(1).fold(remaining.first().patch) { acc, w -> acc.merge(w.patch) }
                    val updatedLocal = LocalOsmEdit(target.target.osm, mergedPatch, sent = false, editedAt = remaining.last().writtenAt)
                    onDisk { box.putLocalEdit(updatedLocal) }
                    _localEdits.update { it + (target.target.osm to updatedLocal) }
                }
                publish()
            }
            _sends.update { it - id }
        }
    }

    fun dropSignedInWaiting() {
        val box = outbox ?: return
        scope.launch {
            val removedIds =
                outboxLock.withLock {
                    val inFlightIds = trying
                    val inFlightOsms = tryingOsms
                    if (onDisk { box.deleteAllSignedIn(exceptIds = inFlightIds) } == null) return@launch
                    val removed = kept.filter { it.id !in inFlightIds }.map { it.id }.toSet()
                    kept = kept.filter { it.id in inFlightIds }
                    notTried = notTried - removed
                    settled = settled - removed
                    onDisk { box.deletePendingLocalEdits(exceptOsms = inFlightOsms) }
                    _localEdits.update { map ->
                        map.filter { (osm, edit) -> edit.sent || osm in inFlightOsms }
                    }
                    publish()
                    removed
                }
            if (removedIds.isNotEmpty()) _sends.update { it - removedIds }
        }
    }

    private suspend fun recordLocalEdit(edit: LocalOsmEdit) {
        val box = outbox
        if (box != null) {
            outboxLock.withLock {
                val combined =
                    _localEdits.value[edit.osm]?.let { earlier ->
                        LocalOsmEdit(
                            osm = edit.osm,
                            patch = earlier.patch.merge(edit.patch),
                            sent = earlier.sent && edit.sent,
                            editedAt = edit.editedAt,
                        )
                    } ?: edit
                onDisk { box.putLocalEdit(combined) }
                _localEdits.update { it + (edit.osm to combined) }
            }
        } else {
            _localEdits.update { map ->
                val combined =
                    map[edit.osm]?.let { earlier ->
                        LocalOsmEdit(
                            osm = edit.osm,
                            patch = earlier.patch.merge(edit.patch),
                            sent = earlier.sent && edit.sent,
                            editedAt = edit.editedAt,
                        )
                    } ?: edit
                map + (edit.osm to combined)
            }
        }
    }

    private suspend fun keep(edit: WaitingOsmEdit): Boolean {
        val box = outbox ?: return false
        return outboxLock.withLock {
            val stored = onDisk { box.put(edit) } != null
            if (stored) {
                kept = (kept.filterNot { it.id == edit.id } + edit).sortedBy { it.writtenAt }
                publish()
            }
            stored
        }
    }

    private suspend fun sendWaiting(box: OsmEditOutbox) {
        val read =
            outboxLock.withLock {
                onDisk { box.waiting() }?.also {
                    kept = it
                    publish()
                } ?: emptyList()
            }
        val (mayBeSent, waiting) = read.partition { it.onItsWay && it.id !in notTried }
        for (edit in mayBeSent) {
            settle(box, edit, OsmEditAnswer.NoAnswer.takeUnless { edit.id in settled })
        }
        if (waiting.isEmpty()) return

        val batches =
            groupNearbyEditBatches(
                waiting.map { OsmEditBatchItem(it.id, it.target, it.patch, it.comment, it.surveyed) },
            )
        val byId = waiting.associateBy { it.id }

        for (batch in batches) {
            val markedItems = mutableListOf<OsmEditBatchItem>()
            outboxLock.withLock {
                for (item in batch) {
                    if (kept.none { it.id == item.id }) continue
                    if (onDisk { box.setOnItsWay(item.id, true) } != null) {
                        notTried = notTried - item.id
                        trying = trying + item.id
                        tryingOsms = tryingOsms + item.target.osm
                        kept = kept.map { if (it.id == item.id) it.copy(onItsWay = true) else it }
                        markedItems += item
                    }
                }
                publish()
            }
            if (markedItems.isEmpty()) continue

            val answers = waitingEdits.submitBatch(markedItems)
            var hitUnreachable = false
            for (item in markedItems) {
                val edit = byId.getValue(item.id)
                val answer = answers[item.id] ?: OsmEditAnswer.Failed
                if (answer == OsmEditAnswer.Unreachable) {
                    hitUnreachable = true
                    outboxLock.withLock {
                        if (onDisk { box.setOnItsWay(edit.id, false) } == null) notTried = notTried + edit.id
                        kept = kept.map { if (it.id == edit.id) it.copy(onItsWay = false) else it }
                        trying = trying - edit.id
                        if (trying.isEmpty()) tryingOsms = emptySet()
                        publish()
                    }
                } else {
                    settle(box, edit, answer)
                }
            }
            if (hitUnreachable) return
        }
    }

    private suspend fun settle(
        box: OsmEditOutbox,
        edit: WaitingOsmEdit,
        answer: OsmEditAnswer?,
    ) {
        outboxLock.withLock {
            if (onDisk { box.delete(edit.id) } != null) {
                kept = kept.filterNot { it.id == edit.id }
                settled = settled - edit.id
            } else {
                settled = settled + edit.id
            }
            if (answer is OsmEditAnswer.Sent) {
                onDisk { box.markLocalEditSent(edit.target.osm) }
                _localEdits.update { map ->
                    map[edit.target.osm]?.let { map + (edit.target.osm to it.copy(sent = true)) } ?: map
                }
            } else if (answer != null) {
                val existingLocal = _localEdits.value[edit.target.osm]
                if (existingLocal != null && !existingLocal.sent) {
                    onDisk { box.deleteLocalEdit(edit.target.osm) }
                    _localEdits.update { it - edit.target.osm }
                }
            }
            trying = trying - edit.id
            if (trying.isEmpty()) tryingOsms = emptySet()
            publish()
        }
        if (answer == null) return
        val send = if (answer is OsmEditAnswer.Sent) OsmEditSend.Sent else OsmEditSend.NotSent(answer)
        _sends.update { if (edit.id in it) it + (edit.id to send) else it }
    }

    private fun publish() {
        _waiting.value = kept.isNotEmpty()
        val shown = kept.filter { it.id !in settled && (it.id in trying || !it.onItsWay || it.id in notTried) }
        _editsWaiting.value = OsmEditsWaiting(shown, trying)
    }

    private fun WaitingOsmEdit.shownAtStart(): OsmEditSend =
        if (onItsWay) OsmEditSend.NotSent(OsmEditAnswer.NoAnswer) else OsmEditSend.Waiting

    private suspend fun read(box: OsmEditOutbox): List<WaitingOsmEdit> = onDisk { box.waiting() } ?: emptyList()

    private suspend fun <T> onDisk(block: () -> T): T? =
        withContext(io) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
}

/** Wires [OsmEditController] to [settings]'s `Service.OsmApi` list and OAuth bearer credentials. */
fun settingsOsmEditController(
    client: HttpClient,
    appVersion: String,
    settings: SettingsRepository,
    scope: CoroutineScope,
    outbox: OsmEditOutbox,
    io: CoroutineDispatcher,
    clock: Clock = Clock.System,
    osmAuth: suspend () -> OsmNoteAuth? = { null },
    onOsmUnauthorized: (String) -> Unit = {},
): OsmEditController =
    OsmEditController(
        edits =
            HttpOsmEdits(
                client = client,
                appVersion = appVersion,
                servers = { settings.settings.filterNotNull().loadedServers(Service.OsmApi) },
                auth = osmAuth,
                onUnauthorized = onOsmUnauthorized,
            ),
        scope = scope,
        outbox = outbox,
        io = io,
        clock = clock,
        ready = { settings.stored.first() },
        waitingEdits =
            HttpOsmEdits(
                client = client,
                appVersion = appVersion,
                servers = { settings.stored.loadedServers(Service.OsmApi) },
                auth = osmAuth,
                onUnauthorized = onOsmUnauthorized,
            ),
    )
