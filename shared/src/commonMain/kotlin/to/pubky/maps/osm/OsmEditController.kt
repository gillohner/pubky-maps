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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.search.distanceMeters
import kotlin.concurrent.Volatile
import kotlin.time.Clock

/** Sent local place-page overrides expire after 7 days even if Pinakes or tiles did not catch up yet. */
internal const val LOCAL_OSM_EDIT_TTL_MS = 7L * 24 * 60 * 60 * 1000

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
 * OpenStreetMap place corrections.
 *
 * Unlike [NoteController], server errors, rate limits (`429`), request timeouts (`NoAnswer`), and
 * cut-off runs (`onItsWay`) keep the edit in the outbox and try again rather than hitting a dead
 * end: [HttpOsmEdits] reads the live OpenStreetMap element before writing and checks conflicts, so an
 * edit that already landed on the live object settles cleanly as [OsmEditAnswer.Sent] without
 * duplicating changes. Edits are bound to the account (`serverUrl` and `userId`) that wrote them,
 * `401` holds them until that same account signs in again, and conflicts, refusals, or deleted
 * places stay in Settings for the user to review or delete without keeping the background job
 * running.
 */
class OsmEditController(
    private val edits: OsmEdits,
    private val scope: CoroutineScope,
    private val outbox: OsmEditOutbox? = null,
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val clock: Clock = Clock.System,
    private val waitingEdits: OsmEdits = edits,
    private val ready: suspend () -> Unit = {},
    private val currentAuth: suspend () -> OsmNoteAuth? = { null },
) {
    private val _sends = MutableStateFlow<Map<String, OsmEditSend>>(emptyMap())
    val sends: StateFlow<Map<String, OsmEditSend>> = _sends.asStateFlow()

    private val _waiting = MutableStateFlow(if (outbox == null) false else null)
    val waiting: StateFlow<Boolean?> = _waiting.asStateFlow()

    private val _editsWaiting = MutableStateFlow(if (outbox == null) OsmEditsWaiting(emptyList()) else null)
    val editsWaiting: StateFlow<OsmEditsWaiting?> = _editsWaiting.asStateFlow()

    private val _localEdits = MutableStateFlow<Map<OsmId, LocalOsmEdit>>(emptyMap())
    val localEdits: StateFlow<Map<OsmId, LocalOsmEdit>> = _localEdits.asStateFlow()

    private val _localCreatedPlaces = MutableStateFlow<List<LocalCreatedOsmPlace>>(emptyList())
    val localCreatedPlaces: StateFlow<List<LocalCreatedOsmPlace>> = _localCreatedPlaces.asStateFlow()

    private val outboxLock = Mutex()
    private var kept = emptyList<WaitingOsmEdit>()
    private var sentLocals = mutableMapOf<OsmId, LocalOsmEdit>()
    private var sentCreated = mutableMapOf<String, LocalCreatedOsmPlace>()
    private var trying = emptySet<String>()
    private var notTried = emptySet<String>()
    private var settled = emptySet<String>()
    private var dropAfterRun = emptySet<String>()
    private var hasKnownAuth = false
    private var lastKnownAuth: OsmNoteAuth? = null

    @Volatile
    private var signedOutEpoch = 0L
    private val flushes = Channel<Unit>(Channel.CONFLATED)

    init {
        outbox?.let { box ->
            scope.launch {
                outboxLock.withLock {
                    kept = read(box)
                    val storedLocals = onDisk { box.localEdits() } ?: emptyMap()
                    val now = clock.now().toEpochMilliseconds()
                    for ((osm, local) in storedLocals) {
                        if (local.sent && now - local.editedAt < LOCAL_OSM_EDIT_TTL_MS) {
                            sentLocals[osm] = local
                        } else {
                            onDisk { box.deleteLocalEdit(osm) }
                        }
                    }
                    val storedCreated = onDisk { box.localCreatedPlaces() } ?: emptyList()
                    for (created in storedCreated) {
                        if (created.sent && now - created.createdAt < LOCAL_OSM_EDIT_TTL_MS) {
                            sentCreated[created.id] = created
                        } else {
                            onDisk { box.deleteLocalCreatedPlace(created.id) }
                        }
                    }
                    republishLocalEdits()
                    _sends.update { sends -> kept.associate { it.id to it.shownAtStart() } + sends }
                    publish()
                }
                ready()
                flushes.consumeEach { sendWaiting(box) }
            }
            flush()
        }
    }

    /** Looks up a currently kept waiting/held edit by [id], for reopening from Settings. */
    fun waitingEdit(id: String): WaitingOsmEdit? = _editsWaiting.value?.edits?.firstOrNull { it.id == id }

    /** Reads nearby existing OpenStreetMap places around [point] from the active OpenStreetMap server. */
    suspend fun fetchNearby(point: GeoPoint): OsmNearbyFetchResult = edits.fetchNearby(point)

    /** Reads the live OpenStreetMap object and clears any sent local override that live OSM already reverted or superseded. */
    suspend fun fetchLive(osm: OsmId): OsmEditFetchResult {
        val result = edits.fetch(osm)
        when (result) {
            is OsmEditFetchResult.Loaded -> reconcileWithLive(osm, result.element.tags)
            OsmEditFetchResult.Deleted -> clearSentLocalForOsm(osm)
            OsmEditFetchResult.Unreachable, OsmEditFetchResult.Failed -> Unit
        }
        return result
    }

    /** Reconciles a sent local override against live OpenStreetMap tags read for [osm]. */
    suspend fun reconcileWithLive(
        osm: OsmId,
        liveTags: Map<String, String>,
    ) {
        outboxLock.withLock {
            val sent = sentLocals[osm] ?: return
            if (!sent.patch.isAlreadyAppliedTo(liveTags)) {
                sentLocals.remove(osm)
                outbox?.let { box -> onDisk { box.deleteLocalEdit(osm) } }
                republishLocalEdits()
            }
        }
    }

    /**
     * Reconciles a sent local override against newly loaded Pinakes [cardFacts], newer [keptDetails]
     * from offline areas/layers, or the 7-day expiry.
     */
    fun reconcileWithCard(
        osm: OsmId,
        cardFacts: Map<String, String>?,
        keptDetails: KeptDetails?,
    ) {
        scope.launch {
            outboxLock.withLock {
                var changed = false
                val sent = sentLocals[osm]
                val now = clock.now().toEpochMilliseconds()
                if (sent != null) {
                    val expired = now - sent.editedAt >= LOCAL_OSM_EDIT_TTL_MS
                    val newerKept = keptDetails != null && keptDetails.fetchedAt > sent.editedAt
                    val cardCaughtUp = !cardFacts.isNullOrEmpty() && sent.patch.isAlreadyAppliedTo(cardFacts)
                    if (expired || newerKept || cardCaughtUp) {
                        sentLocals.remove(osm)
                        outbox?.let { box -> onDisk { box.deleteLocalEdit(osm) } }
                        changed = true
                    }
                }
                val matchingCreated = sentCreated.values.filter { it.osm == osm }
                for (created in matchingCreated) {
                    val expired = now - created.createdAt >= LOCAL_OSM_EDIT_TTL_MS
                    val newerKept = keptDetails != null && keptDetails.fetchedAt > created.createdAt
                    val cardCaughtUp =
                        !cardFacts.isNullOrEmpty() &&
                            primaryPoiTag(created.tags)?.let { (k, v) -> cardFacts[k] == v } == true
                    if (expired || newerKept || cardCaughtUp) {
                        sentCreated.remove(created.id)
                        outbox?.let { box -> onDisk { box.deleteLocalCreatedPlace(created.id) } }
                        changed = true
                    }
                }
                if (changed) republishLocalEdits()
            }
        }
    }

    private suspend fun clearSentLocalForOsm(osm: OsmId) {
        outboxLock.withLock {
            var changed = false
            if (sentLocals.remove(osm) != null) {
                outbox?.let { box -> onDisk { box.deleteLocalEdit(osm) } }
                changed = true
            }
            val matchingCreated = sentCreated.values.filter { it.osm == osm }
            for (created in matchingCreated) {
                sentCreated.remove(created.id)
                outbox?.let { box -> onDisk { box.deleteLocalCreatedPlace(created.id) } }
                changed = true
            }
            if (changed) republishLocalEdits()
        }
    }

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
            val epochAtStart = signedOutEpoch
            val authAtStart = currentAuth()
            val sentPrior = outboxLock.withLock { sentLocals[target.osm]?.patch }
            val answer = edits.submit(target, patch.withPriorBaseline(sentPrior), comment, surveyed)
            val now = clock.now().toEpochMilliseconds()
            val send =
                when (answer) {
                    is OsmEditAnswer.Sent -> {
                        removeIfWaiting(pageId)
                        recordSentLocalEdit(target.osm, patch, now)
                        OsmEditSend.Sent
                    }

                    OsmEditAnswer.Unreachable -> {
                        val latestAuth = currentAuth()
                        val signedOutDuringSend =
                            signedOutEpoch != epochAtStart ||
                                (authAtStart != null && !sameOsmSignInSession(authAtStart, latestAuth))
                        if (signedOutDuringSend) {
                            OsmEditSend.NotSent(OsmEditAnswer.Unauthorized)
                        } else {
                            val boundUserId = boundOsmUserId(authAtStart, latestAuth)
                            val queued =
                                WaitingOsmEdit(
                                    id = pageId,
                                    target = target,
                                    patch = patch,
                                    comment = comment,
                                    surveyed = surveyed,
                                    writtenAt = now,
                                    serverUrl = authAtStart?.serverUrl,
                                    userId = boundUserId,
                                    signInId = authAtStart?.signInId,
                                    status = WaitingOsmEditStatus.Waiting,
                                )
                            when (keep(queued, expectedEpoch = epochAtStart)) {
                                OutboxKeepResult.Kept -> OsmEditSend.Waiting
                                OutboxKeepResult.SignedOut -> OsmEditSend.NotSent(OsmEditAnswer.Unauthorized)
                                OutboxKeepResult.Failed -> OsmEditSend.NotSent(answer)
                            }
                        }
                    }

                    else -> {
                        updateHeldIfWaiting(pageId, target, null, patch, comment, surveyed, authAtStart, answer)
                        OsmEditSend.NotSent(answer)
                    }
                }
            _sends.update { if (pageId in it) it + (pageId to send) else it }
        }
    }

    /** Sends a new OpenStreetMap node creation for [target], queuing in the outbox when offline. */
    fun sendCreate(
        pageId: String,
        target: OsmCreateTarget,
        tags: Map<String, String>,
        comment: String,
        surveyed: Boolean,
    ) {
        val earlier = _sends.value[pageId]
        if (tags.isEmpty() || earlier == OsmEditSend.Sending || earlier == OsmEditSend.Sent || earlier == OsmEditSend.Waiting) {
            return
        }
        val patch = OsmEditPatch(setTags = tags)
        _sends.update { it + (pageId to OsmEditSend.Sending) }
        scope.launch {
            val epochAtStart = signedOutEpoch
            val authAtStart = currentAuth()
            val answer = edits.submitCreate(target, tags, comment, surveyed)
            val now = clock.now().toEpochMilliseconds()
            val send =
                when (answer) {
                    is OsmEditAnswer.Sent -> {
                        removeIfWaiting(pageId)
                        recordSentCreatedPlace(pageId, target.point, answer.createdOsm, tags, now)
                        OsmEditSend.Sent
                    }

                    OsmEditAnswer.Unreachable -> {
                        val latestAuth = currentAuth()
                        val signedOutDuringSend =
                            signedOutEpoch != epochAtStart ||
                                (authAtStart != null && !sameOsmSignInSession(authAtStart, latestAuth))
                        if (signedOutDuringSend) {
                            OsmEditSend.NotSent(OsmEditAnswer.Unauthorized)
                        } else {
                            val boundUserId = boundOsmUserId(authAtStart, latestAuth)
                            val queued =
                                WaitingOsmEdit(
                                    id = pageId,
                                    target = null,
                                    patch = patch,
                                    comment = comment,
                                    surveyed = surveyed,
                                    writtenAt = now,
                                    serverUrl = authAtStart?.serverUrl,
                                    userId = boundUserId,
                                    signInId = authAtStart?.signInId,
                                    status = WaitingOsmEditStatus.Waiting,
                                    createTarget = target,
                                    checkNearbyFirst = false,
                                )
                            when (keep(queued, expectedEpoch = epochAtStart)) {
                                OutboxKeepResult.Kept -> OsmEditSend.Waiting
                                OutboxKeepResult.SignedOut -> OsmEditSend.NotSent(OsmEditAnswer.Unauthorized)
                                OutboxKeepResult.Failed -> OsmEditSend.NotSent(answer)
                            }
                        }
                    }

                    OsmEditAnswer.NoAnswer, OsmEditAnswer.MaybeSent -> {
                        updateHeldIfWaiting(
                            pageId,
                            null,
                            target,
                            patch,
                            comment,
                            surveyed,
                            authAtStart,
                            OsmEditAnswer.MaybeSent,
                        )
                        OsmEditSend.NotSent(answer)
                    }

                    else -> {
                        updateHeldIfWaiting(pageId, null, target, patch, comment, surveyed, authAtStart, answer)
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

    /** Promotes any `NeedsSignIn` edits matching the newly signed-in account and flushes the outbox. */
    fun onSignedIn() {
        val box = outbox ?: return
        scope.launch {
            val auth = currentAuth() ?: return@launch
            outboxLock.withLock {
                lastKnownAuth = auth
                hasKnownAuth = true
                bindKnownUserIdLocked(box, auth)
                val resumed = kept.filter { it.status == WaitingOsmEditStatus.NeedsSignIn && it.matchesAccount(auth) }
                if (resumed.isNotEmpty()) {
                    for (edit in resumed) {
                        promoteToWaiting(box, edit)
                    }
                    republishLocalEdits()
                }
                publish()
            }
            flush()
        }
    }

    fun forget(pageId: String) = _sends.update { it - pageId }

    fun withdraw(id: String) {
        val box = outbox ?: return
        scope.launch {
            outboxLock.withLock {
                if (kept.none { it.id == id } || id in trying) return@launch
                if (onDisk { box.delete(id) } == null) return@launch
                kept = kept.filterNot { it.id == id }
                notTried = notTried - id
                settled = settled - id
                dropAfterRun = dropAfterRun - id
                republishLocalEdits()
                publish()
            }
            _sends.update { it - id }
        }
    }

    /**
     * Deletes waiting edits and pending local overrides before sign-out finishes (scoped to [account]
     * when provided, leaving held edits from other accounts untouched); any matching batch edit
     * currently in flight is marked to be dropped as soon as its HTTP call finishes.
     */
    suspend fun clearSignedInWaiting(account: OsmAccountKey? = null) {
        signedOutEpoch++
        val box = outbox ?: return
        val removedIds =
            outboxLock.withLock {
                val inFlightIds =
                    trying.filterTo(HashSet()) { id ->
                        account == null || kept.any { it.id == id && it.matchesAccount(account) }
                    }
                if (onDisk { box.deleteAllSignedIn(exceptIds = inFlightIds, account = account) } == null) return
                dropAfterRun = dropAfterRun + inFlightIds
                val removed =
                    kept
                        .filter { it.id !in trying && (account == null || it.matchesAccount(account)) }
                        .map { it.id }
                        .toSet()
                kept = kept.filterNot { it.id in removed }
                notTried = notTried - removed
                settled = settled - removed
                lastKnownAuth = null
                hasKnownAuth = true
                republishLocalEdits()
                publish()
                removed
            }
        if (removedIds.isNotEmpty()) _sends.update { it - removedIds }
    }

    fun dropSignedInWaiting(account: OsmAccountKey? = null) {
        signedOutEpoch++
        if (outbox == null) return
        scope.launch { clearSignedInWaiting(account) }
    }

    private suspend fun removeIfWaiting(id: String) {
        val box = outbox ?: return
        outboxLock.withLock {
            if (kept.none { it.id == id }) return@withLock
            if (onDisk { box.delete(id) } != null) {
                kept = kept.filterNot { it.id == id }
                notTried = notTried - id
                settled = settled - id
            } else {
                settled = settled + id
            }
            republishLocalEdits()
            publish()
        }
    }

    private suspend fun updateHeldIfWaiting(
        id: String,
        target: OsmEditTarget?,
        createTarget: OsmCreateTarget?,
        patch: OsmEditPatch,
        comment: String,
        surveyed: Boolean,
        auth: OsmNoteAuth?,
        answer: OsmEditAnswer,
    ) {
        val box = outbox ?: return
        val newStatus =
            when (answer) {
                is OsmEditAnswer.Conflict -> WaitingOsmEditStatus.Conflict
                is OsmEditAnswer.NearbyDuplicate -> WaitingOsmEditStatus.DuplicateNearby
                OsmEditAnswer.MaybeSent -> WaitingOsmEditStatus.MaybeSent
                is OsmEditAnswer.Refused -> WaitingOsmEditStatus.Refused
                OsmEditAnswer.Deleted -> WaitingOsmEditStatus.Deleted
                OsmEditAnswer.Unauthorized -> WaitingOsmEditStatus.NeedsSignIn
                else -> return
            }
        val storedConflict =
            when (answer) {
                is OsmEditAnswer.Conflict -> StoredOsmConflict.from(answer)
                is OsmEditAnswer.NearbyDuplicate -> StoredOsmConflict.fromNearby(answer)
                else -> null
            }
        outboxLock.withLock {
            val existing = kept.firstOrNull { it.id == id } ?: return@withLock
            val sameSignIn =
                auth != null &&
                    existing.serverUrl != null &&
                    ServerUrl.parse(auth.serverUrl) == ServerUrl.parse(existing.serverUrl) &&
                    (
                        (auth.signInId != null && auth.signInId == existing.signInId) ||
                            (auth.userId != null && auth.userId == existing.userId)
                    )
            val updated =
                existing.copy(
                    target = target,
                    createTarget = createTarget,
                    patch = patch,
                    comment = comment,
                    surveyed = surveyed,
                    onItsWay = false,
                    serverUrl = auth?.serverUrl ?: existing.serverUrl,
                    userId =
                        when {
                            auth == null -> existing.userId
                            sameSignIn -> auth.userId ?: existing.userId
                            else -> auth.userId
                        },
                    signInId =
                        when {
                            auth == null -> existing.signInId
                            sameSignIn -> auth.signInId ?: existing.signInId
                            else -> auth.signInId
                        },
                    status = newStatus,
                    errorReason = reasonFor(answer),
                    conflict = storedConflict,
                    checkNearbyFirst = if (newStatus == WaitingOsmEditStatus.MaybeSent) false else existing.checkNearbyFirst,
                )
            if (onDisk { box.put(updated) } != null) {
                kept = kept.map { if (it.id == id) updated else it }
                republishLocalEdits()
                publish()
            }
        }
    }

    private suspend fun recordSentLocalEdit(
        osm: OsmId,
        patch: OsmEditPatch,
        now: Long,
    ) {
        outboxLock.withLock {
            val mergedPatch = sentLocals[osm]?.patch?.merge(patch) ?: patch
            val edit = LocalOsmEdit(osm = osm, patch = mergedPatch, sent = true, editedAt = now)
            sentLocals[osm] = edit
            outbox?.let { box -> onDisk { box.putLocalEdit(edit) } }
            republishLocalEdits()
        }
    }

    private suspend fun recordSentCreatedPlace(
        id: String,
        point: GeoPoint,
        osm: OsmId?,
        tags: Map<String, String>,
        now: Long,
    ) {
        outboxLock.withLock {
            val created = LocalCreatedOsmPlace(id = id, point = point, osm = osm, tags = tags, sent = true, createdAt = now)
            sentCreated[id] = created
            outbox?.let { box -> onDisk { box.putLocalCreatedPlace(created) } }
            republishLocalEdits()
        }
    }

    private suspend fun keep(
        edit: WaitingOsmEdit,
        expectedEpoch: Long,
    ): OutboxKeepResult {
        val box = outbox ?: return OutboxKeepResult.Failed
        return outboxLock.withLock {
            if (signedOutEpoch != expectedEpoch) return@withLock OutboxKeepResult.SignedOut
            val stored = onDisk { box.put(edit) } != null
            if (stored) {
                kept = (kept.filterNot { it.id == edit.id } + edit).sortedBy { it.writtenAt }
                republishLocalEdits()
                publish()
                OutboxKeepResult.Kept
            } else {
                OutboxKeepResult.Failed
            }
        }
    }

    private suspend fun sendWaiting(box: OsmEditOutbox) {
        val read =
            outboxLock.withLock {
                onDisk { box.waiting() }?.also {
                    kept = it
                    republishLocalEdits()
                    publish()
                } ?: emptyList()
            }
        // Cut-off runs (onItsWay == true): edits can safely re-read live OSM before writing, whereas
        // creations may already have created a node and must read nearby first before any retry.
        val cutOff = read.filter { it.onItsWay && it.id !in notTried && it.status == WaitingOsmEditStatus.Waiting }
        if (cutOff.isNotEmpty()) {
            outboxLock.withLock {
                for (edit in cutOff) {
                    if (edit.isCreate) {
                        if (onDisk { box.setCheckNearbyFirst(edit.id, true) } != null) {
                            kept =
                                kept.map {
                                    if (it.id == edit.id) it.copy(onItsWay = false, checkNearbyFirst = true) else it
                                }
                        } else {
                            notTried = notTried + edit.id
                        }
                    } else if (onDisk { box.setOnItsWay(edit.id, false) } != null) {
                        kept = kept.map { if (it.id == edit.id) it.copy(onItsWay = false) else it }
                    } else {
                        notTried = notTried + edit.id
                    }
                }
                publish()
            }
        }

        val auth = currentAuth()
        val waiting =
            outboxLock.withLock {
                lastKnownAuth = auth
                hasKnownAuth = true
                if (auth == null) {
                    val needSignIn = kept.filter { it.status == WaitingOsmEditStatus.Waiting && it.serverUrl != null }
                    for (edit in needSignIn) {
                        holdWithOutcomeLocked(
                            box,
                            edit,
                            WaitingOsmEditStatus.NeedsSignIn,
                            OSM_SIGN_IN_ENDED_REASON,
                            null,
                        )
                    }
                } else {
                    bindKnownUserIdLocked(box, auth)
                    val resumed = kept.filter { it.status == WaitingOsmEditStatus.NeedsSignIn && it.matchesAccount(auth) }
                    for (edit in resumed) {
                        promoteToWaiting(box, edit)
                    }
                    val mismatched = kept.filter { it.status == WaitingOsmEditStatus.Waiting && !it.matchesAccount(auth) }
                    for (edit in mismatched) {
                        holdWithOutcomeLocked(
                            box,
                            edit,
                            WaitingOsmEditStatus.NeedsSignIn,
                            OSM_WRONG_ACCOUNT_REASON,
                            null,
                        )
                    }
                }
                republishLocalEdits()
                publish()
                kept.filter {
                    it.id !in settled &&
                        it.status == WaitingOsmEditStatus.Waiting &&
                        it.matchesAccount(auth) &&
                        (!it.isCreate || (it.id !in notTried && !it.onItsWay))
                }
            }
        if (waiting.isEmpty()) return

        val (toVerifyCreate, toUpload) = waiting.partition { it.isCreate && it.checkNearbyFirst }
        if (toVerifyCreate.isNotEmpty()) {
            if (!verifyPendingCreates(box, toVerifyCreate)) return
        }
        if (toUpload.isEmpty()) return

        val batches =
            groupNearbyEditBatches(
                toUpload.map {
                    OsmEditBatchItem(
                        id = it.id,
                        target = it.target,
                        patch = it.patch,
                        comment = it.comment,
                        surveyed = it.surveyed,
                        expectedServerUrl = it.serverUrl,
                        expectedUserId = it.userId,
                        expectedSignInId = it.signInId,
                        createTarget = it.createTarget,
                    )
                },
            )
        val byId = toUpload.associateBy { it.id }

        for (batch in batches) {
            val markedItems = mutableListOf<OsmEditBatchItem>()
            outboxLock.withLock {
                for (item in batch) {
                    val current = kept.firstOrNull { it.id == item.id } ?: continue
                    if (current.status != WaitingOsmEditStatus.Waiting || (current.isCreate && current.checkNearbyFirst)) continue
                    if (onDisk { box.setOnItsWay(item.id, true) } != null) {
                        notTried = notTried - item.id
                        trying = trying + item.id
                        kept = kept.map { if (it.id == item.id) it.copy(onItsWay = true) else it }
                        val targetOsm = current.target?.osm
                        markedItems +=
                            item.copy(
                                patch =
                                    if (targetOsm != null) {
                                        current.patch.withPriorBaseline(sentLocals[targetOsm]?.patch)
                                    } else {
                                        current.patch
                                    },
                                expectedUserId = current.userId,
                                expectedSignInId = current.signInId,
                            )
                    }
                }
                publish()
            }
            if (markedItems.isEmpty()) continue

            val answers = waitingEdits.submitBatch(markedItems)
            var stopRemaining = false
            for (item in markedItems) {
                val edit = byId.getValue(item.id)
                val answer = answers[item.id] ?: OsmEditAnswer.Failed
                when (answer) {
                    is OsmEditAnswer.Sent -> {
                        settleSent(box, edit, answer.createdOsm)
                    }

                    OsmEditAnswer.Unreachable, OsmEditAnswer.Failed -> {
                        if (answer == OsmEditAnswer.Unreachable) stopRemaining = true
                        var dropped = false
                        outboxLock.withLock {
                            if (edit.id in dropAfterRun) {
                                deleteDroppedLocked(box, edit)
                                dropped = true
                            } else {
                                if (onDisk { box.setOnItsWay(edit.id, false) } == null) notTried = notTried + edit.id
                                kept = kept.map { if (it.id == edit.id) it.copy(onItsWay = false) else it }
                            }
                            trying = trying - edit.id
                            republishLocalEdits()
                            publish()
                        }
                        if (dropped) {
                            _sends.update { if (edit.id in it) it + (edit.id to OsmEditSend.NotSent(OsmEditAnswer.Unauthorized)) else it }
                        }
                    }

                    OsmEditAnswer.NoAnswer, OsmEditAnswer.MaybeSent -> {
                        var dropped = false
                        outboxLock.withLock {
                            if (edit.id in dropAfterRun) {
                                deleteDroppedLocked(box, edit)
                                dropped = true
                            } else if (edit.isCreate) {
                                if (onDisk { box.setCheckNearbyFirst(edit.id, true) } != null) {
                                    kept =
                                        kept.map {
                                            if (it.id == edit.id) it.copy(onItsWay = false, checkNearbyFirst = true) else it
                                        }
                                } else {
                                    notTried = notTried + edit.id
                                    kept = kept.map { if (it.id == edit.id) it.copy(onItsWay = false) else it }
                                }
                            } else {
                                if (onDisk { box.setOnItsWay(edit.id, false) } == null) notTried = notTried + edit.id
                                kept = kept.map { if (it.id == edit.id) it.copy(onItsWay = false) else it }
                            }
                            trying = trying - edit.id
                            republishLocalEdits()
                            publish()
                        }
                        if (dropped) {
                            _sends.update { if (edit.id in it) it + (edit.id to OsmEditSend.NotSent(OsmEditAnswer.Unauthorized)) else it }
                        }
                    }

                    OsmEditAnswer.Unauthorized -> {
                        stopRemaining = true
                        holdFromRun(
                            box,
                            edit,
                            WaitingOsmEditStatus.NeedsSignIn,
                            OSM_SIGN_IN_ENDED_REASON,
                            null,
                            answer,
                        )
                    }

                    is OsmEditAnswer.Conflict -> {
                        holdFromRun(
                            box,
                            edit,
                            WaitingOsmEditStatus.Conflict,
                            editNotSentText(answer),
                            StoredOsmConflict.from(answer),
                            answer,
                        )
                    }

                    is OsmEditAnswer.NearbyDuplicate -> {
                        holdFromRun(
                            box,
                            edit,
                            WaitingOsmEditStatus.DuplicateNearby,
                            editNotSentText(answer),
                            StoredOsmConflict.fromNearby(answer),
                            answer,
                        )
                    }

                    is OsmEditAnswer.Refused -> {
                        holdFromRun(
                            box,
                            edit,
                            WaitingOsmEditStatus.Refused,
                            answer.reason,
                            null,
                            answer,
                        )
                    }

                    OsmEditAnswer.Deleted -> {
                        holdFromRun(
                            box,
                            edit,
                            WaitingOsmEditStatus.Deleted,
                            editNotSentText(answer),
                            null,
                            answer,
                        )
                    }
                }
            }
            if (stopRemaining) return
        }
    }

    /**
     * Checks nearby OpenStreetMap places for creations whose upload may have reached the server.
     * Returns false when an unreachable response should stop the rest of this flush round.
     */
    private suspend fun verifyPendingCreates(
        box: OsmEditOutbox,
        items: List<WaitingOsmEdit>,
    ): Boolean {
        for (edit in items) {
            val create = edit.createTarget ?: continue
            val marked =
                outboxLock.withLock {
                    val current = kept.firstOrNull { it.id == edit.id }
                    if (current == null || current.status != WaitingOsmEditStatus.Waiting || !current.checkNearbyFirst) {
                        false
                    } else {
                        trying = trying + edit.id
                        publish()
                        true
                    }
                }
            if (!marked) continue

            val nearby = waitingEdits.fetchNearby(create.point)
            val dropped =
                outboxLock.withLock {
                    if (edit.id in dropAfterRun) {
                        deleteDroppedLocked(box, edit)
                        trying = trying - edit.id
                        republishLocalEdits()
                        publish()
                        true
                    } else {
                        false
                    }
                }
            if (dropped) {
                _sends.update { if (edit.id in it) it + (edit.id to OsmEditSend.NotSent(OsmEditAnswer.Unauthorized)) else it }
                continue
            }

            when (nearby) {
                is OsmNearbyFetchResult.Loaded -> {
                    val match = findCreatedNodeMatch(nearby.places, create.point, edit.patch.setTags)
                    if (match != null) {
                        settleSent(box, edit, match.osm)
                    } else {
                        holdFromRun(
                            box,
                            edit,
                            WaitingOsmEditStatus.MaybeSent,
                            OSM_CREATE_MAYBE_SENT_REASON,
                            null,
                            OsmEditAnswer.MaybeSent,
                        )
                    }
                }

                OsmNearbyFetchResult.Unreachable, OsmNearbyFetchResult.Failed -> {
                    outboxLock.withLock {
                        trying = trying - edit.id
                        republishLocalEdits()
                        publish()
                    }
                    if (nearby == OsmNearbyFetchResult.Unreachable) return false
                }
            }
        }
        return true
    }

    private suspend fun settleSent(
        box: OsmEditOutbox,
        edit: WaitingOsmEdit,
        createdOsm: OsmId?,
    ) {
        val now = clock.now().toEpochMilliseconds()
        outboxLock.withLock {
            if (onDisk { box.delete(edit.id) } != null) {
                kept = kept.filterNot { it.id == edit.id }
                settled = settled - edit.id
            } else {
                settled = settled + edit.id
            }
            dropAfterRun = dropAfterRun - edit.id
            val editTarget = edit.target
            val createTarget = edit.createTarget
            if (editTarget != null) {
                val mergedPatch = sentLocals[editTarget.osm]?.patch?.merge(edit.patch) ?: edit.patch
                val localEdit = LocalOsmEdit(editTarget.osm, mergedPatch, sent = true, editedAt = now)
                sentLocals[editTarget.osm] = localEdit
                onDisk { box.putLocalEdit(localEdit) }
            } else if (createTarget != null) {
                val created =
                    LocalCreatedOsmPlace(
                        id = edit.id,
                        point = createTarget.point,
                        osm = createdOsm,
                        tags = edit.patch.setTags,
                        sent = true,
                        createdAt = now,
                    )
                sentCreated[edit.id] = created
                onDisk { box.putLocalCreatedPlace(created) }
            }
            trying = trying - edit.id
            republishLocalEdits()
            publish()
        }
        _sends.update { if (edit.id in it) it + (edit.id to OsmEditSend.Sent) else it }
    }

    private suspend fun holdFromRun(
        box: OsmEditOutbox,
        edit: WaitingOsmEdit,
        status: WaitingOsmEditStatus,
        reason: String?,
        conflict: StoredOsmConflict?,
        answer: OsmEditAnswer,
    ) {
        var dropped = false
        outboxLock.withLock {
            if (edit.id in dropAfterRun) {
                deleteDroppedLocked(box, edit)
                dropped = true
            } else {
                holdWithOutcomeLocked(box, edit, status, reason, conflict)
            }
            trying = trying - edit.id
            republishLocalEdits()
            publish()
        }
        val send = if (dropped) OsmEditSend.NotSent(OsmEditAnswer.Unauthorized) else OsmEditSend.NotSent(answer)
        _sends.update { if (edit.id in it) it + (edit.id to send) else it }
    }

    private suspend fun deleteDroppedLocked(
        box: OsmEditOutbox,
        edit: WaitingOsmEdit,
    ) {
        dropAfterRun = dropAfterRun - edit.id
        if (onDisk { box.delete(edit.id) } != null) {
            kept = kept.filterNot { it.id == edit.id }
            settled = settled - edit.id
        } else {
            settled = settled + edit.id
        }
    }

    private suspend fun holdWithOutcomeLocked(
        box: OsmEditOutbox,
        edit: WaitingOsmEdit,
        status: WaitingOsmEditStatus,
        reason: String?,
        conflict: StoredOsmConflict?,
    ) {
        onDisk { box.setOutcome(edit.id, status, reason, conflict) }
        kept =
            kept.map {
                if (it.id == edit.id) {
                    it.copy(
                        onItsWay = false,
                        status = status,
                        errorReason = reason,
                        conflict = conflict,
                        checkNearbyFirst = if (status == WaitingOsmEditStatus.MaybeSent) false else it.checkNearbyFirst,
                    )
                } else {
                    it
                }
            }
    }

    private suspend fun bindKnownUserIdLocked(
        box: OsmEditOutbox,
        auth: OsmNoteAuth,
    ) {
        val knownId = auth.userId ?: return
        val knownSignIn = auth.signInId ?: return
        val authServer = ServerUrl.parse(auth.serverUrl)
        val toBind =
            kept.filter { edit ->
                edit.userId == null &&
                    edit.serverUrl != null &&
                    ServerUrl.parse(edit.serverUrl) == authServer &&
                    edit.signInId == knownSignIn
            }
        if (toBind.isEmpty()) return
        val boundIds = mutableSetOf<String>()
        for (edit in toBind) {
            if (onDisk { box.setUserId(edit.id, knownId) } != null) {
                boundIds += edit.id
            }
        }
        if (boundIds.isNotEmpty()) {
            kept = kept.map { if (it.id in boundIds) it.copy(userId = knownId) else it }
        }
    }

    private suspend fun promoteToWaiting(
        box: OsmEditOutbox,
        edit: WaitingOsmEdit,
    ) {
        if (onDisk { box.setOutcome(edit.id, WaitingOsmEditStatus.Waiting, null, null) } != null) {
            kept =
                kept.map {
                    if (it.id == edit.id) {
                        it.copy(onItsWay = false, status = WaitingOsmEditStatus.Waiting, errorReason = null, conflict = null)
                    } else {
                        it
                    }
                }
        }
    }

    private suspend fun republishLocalEdits() {
        val now = clock.now().toEpochMilliseconds()
        val expiredOsms =
            sentLocals.entries
                .filter { (_, local) -> now - local.editedAt >= LOCAL_OSM_EDIT_TTL_MS }
                .map { it.key }
        for (osm in expiredOsms) {
            sentLocals.remove(osm)
            outbox?.let { box -> onDisk { box.deleteLocalEdit(osm) } }
        }
        val activePending =
            kept
                .filter {
                    it.target != null &&
                        it.id !in settled &&
                        it.id !in dropAfterRun &&
                        (it.status == WaitingOsmEditStatus.Waiting || it.status == WaitingOsmEditStatus.NeedsSignIn)
                }.groupBy { it.target!!.osm }
        val allOsms = sentLocals.keys + activePending.keys
        val next = mutableMapOf<OsmId, LocalOsmEdit>()
        for (osm in allOsms) {
            val sentBase = sentLocals[osm]
            val pending = activePending[osm].orEmpty()
            var patch: OsmEditPatch? = sentBase?.patch
            for (edit in pending) {
                patch = patch?.merge(edit.patch) ?: edit.patch
            }
            if (patch != null) {
                val editedAt = pending.lastOrNull()?.writtenAt ?: sentBase!!.editedAt
                next[osm] = LocalOsmEdit(osm = osm, patch = patch, sent = pending.isEmpty(), editedAt = editedAt)
            }
        }
        _localEdits.value = next

        val expiredCreatedIds =
            sentCreated.entries
                .filter { (_, created) -> now - created.createdAt >= LOCAL_OSM_EDIT_TTL_MS }
                .map { it.key }
        for (id in expiredCreatedIds) {
            sentCreated.remove(id)
            outbox?.let { box -> onDisk { box.deleteLocalCreatedPlace(id) } }
        }
        val pendingCreates =
            kept.mapNotNull { edit ->
                val create = edit.createTarget ?: return@mapNotNull null
                if (
                    edit.id in settled ||
                    edit.id in dropAfterRun ||
                    (edit.status != WaitingOsmEditStatus.Waiting && edit.status != WaitingOsmEditStatus.NeedsSignIn)
                ) {
                    return@mapNotNull null
                }
                LocalCreatedOsmPlace(
                    id = edit.id,
                    point = create.point,
                    osm = null,
                    tags = edit.patch.setTags,
                    sent = false,
                    createdAt = edit.writtenAt,
                )
            }
        val sentList = sentCreated.values.filter { s -> pendingCreates.none { it.id == s.id } }
        _localCreatedPlaces.value = (sentList + pendingCreates).sortedBy { it.createdAt }
    }

    private fun publish() {
        val visible = kept.filter { it.id !in settled }
        _editsWaiting.value = OsmEditsWaiting(visible, trying)
        _waiting.value =
            visible.any { edit ->
                edit.status.autoRetry && (!hasKnownAuth || edit.matchesAccount(lastKnownAuth))
            }
    }

    private fun reasonFor(answer: OsmEditAnswer): String? =
        when (answer) {
            is OsmEditAnswer.Refused -> answer.reason
            OsmEditAnswer.Deleted -> editNotSentText(answer)
            OsmEditAnswer.Unauthorized -> OSM_SIGN_IN_ENDED_REASON
            OsmEditAnswer.MaybeSent -> OSM_CREATE_MAYBE_SENT_REASON
            is OsmEditAnswer.Conflict -> editNotSentText(answer)
            is OsmEditAnswer.NearbyDuplicate -> editNotSentText(answer)
            else -> null
        }

    private fun WaitingOsmEdit.shownAtStart(): OsmEditSend =
        when (status) {
            WaitingOsmEditStatus.Waiting -> OsmEditSend.Waiting

            WaitingOsmEditStatus.NeedsSignIn,
            WaitingOsmEditStatus.Conflict,
            WaitingOsmEditStatus.DuplicateNearby,
            WaitingOsmEditStatus.MaybeSent,
            WaitingOsmEditStatus.Refused,
            WaitingOsmEditStatus.Deleted,
            -> OsmEditSend.NotSent(toAnswer())
        }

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
        currentAuth = osmAuth,
        waitingEdits =
            HttpOsmEdits(
                client = client,
                appVersion = appVersion,
                servers = { settings.stored.loadedServers(Service.OsmApi) },
                auth = osmAuth,
                onUnauthorized = onOsmUnauthorized,
            ),
    )
