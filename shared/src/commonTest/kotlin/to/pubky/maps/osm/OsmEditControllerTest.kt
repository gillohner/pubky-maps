package to.pubky.maps.osm

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class OsmEditControllerTest {
    private val bakery = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", GeoPoint(47.3722, 8.5446))
    private val cafe = OsmEditTarget(OsmId(OsmType.Way, 9001), "Café Central", GeoPoint(47.3730, 8.5450))
    private val patchHours = OsmEditPatch(setTags = mapOf("opening_hours" to "Mo-Fr 08:00-18:00"))
    private val patchPhone = OsmEditPatch(setTags = mapOf("phone" to "+41 44 111 22 33"))
    private val clock =
        object : Clock {
            var nowMs = 1_700_000_000_000L

            override fun now(): Instant = Instant.fromEpochMilliseconds(nowMs++)
        }

    private class FakeEdits(
        vararg answers: OsmEditAnswer,
    ) : OsmEdits {
        private val queue = ArrayDeque(answers.toList())
        val batches = mutableListOf<List<OsmEditBatchItem>>()
        var hold: CompletableDeferred<Unit>? = null
        var onFetch: ((OsmId) -> OsmEditFetchResult)? = null
        var onFetchNearby: ((GeoPoint) -> OsmNearbyFetchResult)? = null

        override suspend fun fetch(osm: OsmId): OsmEditFetchResult = onFetch?.invoke(osm) ?: OsmEditFetchResult.Unreachable

        override suspend fun fetchNearby(point: GeoPoint): OsmNearbyFetchResult =
            onFetchNearby?.invoke(point) ?: OsmNearbyFetchResult.Unreachable

        override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
            batches += items
            hold?.await()
            val answer = if (queue.isNotEmpty()) queue.removeFirst() else OsmEditAnswer.Sent(2, emptyMap())
            return items.associate { it.id to answer }
        }
    }

    private class FakeEditOutbox(
        vararg initial: WaitingOsmEdit,
    ) : OsmEditOutbox {
        val edits = initial.toMutableList()
        val locals = mutableMapOf<OsmId, LocalOsmEdit>()
        val createdPlaces = mutableListOf<LocalCreatedOsmPlace>()

        override fun waiting(): List<WaitingOsmEdit> = edits.sortedWith(compareBy({ it.writtenAt }, { it.id }))

        override fun put(edit: WaitingOsmEdit) {
            edits.removeAll { it.id == edit.id }
            edits += edit.copy(onItsWay = false)
        }

        override fun delete(id: String) {
            edits.removeAll { it.id == id }
        }

        override fun setOnItsWay(
            id: String,
            onItsWay: Boolean,
        ) {
            val i = edits.indexOfFirst { it.id == id }
            if (i >= 0) edits[i] = edits[i].copy(onItsWay = onItsWay)
        }

        override fun setCheckNearbyFirst(
            id: String,
            checkNearbyFirst: Boolean,
        ) {
            val i = edits.indexOfFirst { it.id == id }
            if (i >= 0) edits[i] = edits[i].copy(onItsWay = false, checkNearbyFirst = checkNearbyFirst)
        }

        override fun setUserId(
            id: String,
            userId: Long,
        ) {
            val i = edits.indexOfFirst { it.id == id }
            if (i >= 0) edits[i] = edits[i].copy(userId = userId)
        }

        override fun setOutcome(
            id: String,
            status: WaitingOsmEditStatus,
            errorReason: String?,
            conflict: StoredOsmConflict?,
        ) {
            val i = edits.indexOfFirst { it.id == id }
            if (i >= 0) {
                edits[i] =
                    edits[i].copy(
                        onItsWay = false,
                        status = status,
                        errorReason = errorReason,
                        conflict = conflict,
                        checkNearbyFirst = if (status == WaitingOsmEditStatus.MaybeSent) false else edits[i].checkNearbyFirst,
                    )
            }
        }

        override fun deleteAllSignedIn(
            exceptIds: Set<String>,
            account: OsmAccountKey?,
        ) {
            edits.removeAll { it.id !in exceptIds && (account == null || it.matchesAccount(account)) }
        }

        override fun localEdits(): Map<OsmId, LocalOsmEdit> = locals.toMap()

        override fun putLocalEdit(edit: LocalOsmEdit) {
            locals[edit.osm] = edit
        }

        override fun markLocalEditSent(osm: OsmId) {
            locals[osm]?.let { locals[osm] = it.copy(sent = true) }
        }

        override fun deleteLocalEdit(osm: OsmId) {
            locals.remove(osm)
        }

        override fun deletePendingLocalEdits(exceptOsms: Set<OsmId>) {
            locals.entries.removeAll { (osm, edit) -> !edit.sent && osm !in exceptOsms }
        }

        override fun localCreatedPlaces(): List<LocalCreatedOsmPlace> = createdPlaces.toList()

        override fun putLocalCreatedPlace(place: LocalCreatedOsmPlace) {
            createdPlaces.removeAll { it.id == place.id }
            createdPlaces += place
        }

        override fun deleteLocalCreatedPlace(id: String) {
            createdPlaces.removeAll { it.id == id }
        }
    }

    private fun TestScope.controller(
        edits: OsmEdits,
        outbox: FakeEditOutbox = FakeEditOutbox(),
        currentAuth: suspend () -> OsmNoteAuth? = { null },
        ready: suspend () -> Unit = {},
    ) = OsmEditController(
        edits = edits,
        scope = backgroundScope,
        outbox = outbox,
        io = StandardTestDispatcher(testScheduler),
        clock = clock,
        ready = ready,
        currentAuth = currentAuth,
    )

    @Test
    fun offlineEditQueuesUpdatesPlacePageImmediatelyAndFlushesInOneBatch() =
        runTest {
            val outbox = FakeEditOutbox()
            val fake = FakeEdits(OsmEditAnswer.Unreachable, OsmEditAnswer.Unreachable, OsmEditAnswer.Sent(5, emptyMap()))
            val ctrl = controller(fake, outbox)
            runCurrent()

            ctrl.send("e1", bakery, patchHours, "Update hours", surveyed = false)
            ctrl.send("e2", cafe, patchPhone, "Update phone", surveyed = false)
            runCurrent()

            assertEquals(OsmEditSend.Waiting, ctrl.sends.value["e1"])
            assertEquals(OsmEditSend.Waiting, ctrl.sends.value["e2"])
            assertEquals(true, ctrl.waiting.value)
            assertEquals(false, ctrl.localEdits.value[bakery.osm]?.sent)
            assertEquals(false, ctrl.localEdits.value[cafe.osm]?.sent)

            ctrl.flush()
            runCurrent()

            // Both nearby edits were batched into a single submitBatch call.
            assertEquals(listOf("e1", "e2"), fake.batches.last().map { it.id })
            assertEquals(OsmEditSend.Sent, ctrl.sends.value["e1"])
            assertEquals(OsmEditSend.Sent, ctrl.sends.value["e2"])
            assertEquals(false, ctrl.waiting.value)
            assertEquals(true, ctrl.localEdits.value[bakery.osm]?.sent)
            assertEquals(true, ctrl.localEdits.value[cafe.osm]?.sent)
        }

    @Test
    fun cutOffRunRetriesSafelyAndSettlesSentWithoutDuplicatingWhenAlreadyApplied() =
        runTest {
            val outbox =
                FakeEditOutbox(
                    WaitingOsmEdit("cut", bakery, patchHours, "c", surveyed = false, writtenAt = 10, onItsWay = true),
                )
            val fake = FakeEdits(OsmEditAnswer.Sent(5, mapOf("opening_hours" to "Mo-Fr 08:00-18:00")))
            val ctrl = controller(fake, outbox)
            runCurrent()

            assertEquals(1, fake.batches.size)
            assertEquals(OsmEditSend.Sent, ctrl.sends.value["cut"])
            assertEquals(true, ctrl.localEdits.value[bakery.osm]?.sent)
            assertEquals(false, ctrl.waiting.value)
        }

    @Test
    fun withdrawAndSignOutRemovePendingEditsAndKeepSentLocalOverrides() =
        runTest {
            val outbox = FakeEditOutbox()
            val fake = FakeEdits(OsmEditAnswer.Sent(5, emptyMap()), OsmEditAnswer.Unreachable)
            val ctrl = controller(fake, outbox)
            runCurrent()

            ctrl.send("sent", bakery, patchHours, "c1", surveyed = false)
            runCurrent()
            ctrl.send("queued", cafe, patchPhone, "c2", surveyed = false)
            runCurrent()

            assertEquals(true, ctrl.localEdits.value[bakery.osm]?.sent)
            assertEquals(false, ctrl.localEdits.value[cafe.osm]?.sent)

            ctrl.dropSignedInWaiting()
            runCurrent()

            assertEquals(false, ctrl.waiting.value)
            assertEquals(true, ctrl.localEdits.value[bakery.osm]?.sent)
            assertNull(ctrl.localEdits.value[cafe.osm])
        }

    @Test
    fun readyGateHoldsFlushUntilSettingsAreLoaded() =
        runTest {
            val ready = CompletableDeferred<Unit>()
            val outbox = FakeEditOutbox(WaitingOsmEdit("w1", bakery, patchHours, "c", surveyed = false, writtenAt = 10))
            val fake = FakeEdits(OsmEditAnswer.Sent(5, emptyMap()))
            val ctrl = controller(fake, outbox, ready = { ready.await() })
            runCurrent()
            assertTrue(fake.batches.isEmpty())
            assertEquals(
                1,
                ctrl.editsWaiting.value
                    ?.edits
                    ?.size,
            )

            ready.complete(Unit)
            runCurrent()
            assertEquals(1, fake.batches.size)
            assertEquals(false, ctrl.waiting.value)
        }

    @Test
    fun consecutiveOfflineEditsOnSamePlaceMergeInLocalPreviewAndWithdrawKeepsRemaining() =
        runTest {
            val outbox = FakeEditOutbox()
            val fake = FakeEdits(OsmEditAnswer.Unreachable, OsmEditAnswer.Unreachable, OsmEditAnswer.Sent(6, emptyMap()))
            val ctrl = controller(fake, outbox)
            runCurrent()

            ctrl.send("e1", bakery, patchHours, "c1", surveyed = false)
            runCurrent()
            ctrl.send("e2", bakery, patchPhone, "c2", surveyed = false)
            runCurrent()

            val mergedLocal = ctrl.localEdits.value[bakery.osm]
            assertEquals("Mo-Fr 08:00-18:00", mergedLocal?.patch?.setTags?.get("opening_hours"))
            assertEquals("+41 44 111 22 33", mergedLocal?.patch?.setTags?.get("phone"))
            assertEquals(false, mergedLocal?.sent)

            ctrl.withdraw("e1")
            runCurrent()
            val afterWithdraw = ctrl.localEdits.value[bakery.osm]
            assertNull(afterWithdraw?.patch?.setTags?.get("opening_hours"))
            assertEquals("+41 44 111 22 33", afterWithdraw?.patch?.setTags?.get("phone"))
        }

    @Test
    fun dropSignedInWaitingKeepsAllInFlightBatchEdits() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val blocked =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
                        gate.await()
                        return items.associate { it.id to OsmEditAnswer.Sent(5, emptyMap()) }
                    }
                }
            val outbox =
                FakeEditOutbox(
                    WaitingOsmEdit("e1", bakery, patchHours, "c1", surveyed = false, writtenAt = 1),
                    WaitingOsmEdit("e2", cafe, patchPhone, "c2", surveyed = false, writtenAt = 2),
                )
            val ctrl = controller(blocked, outbox)
            runCurrent()

            // Wait until both e1 and e2 are actively in flight, then drop waiting edits on sign-out.
            assertEquals(setOf("e1", "e2"), ctrl.editsWaiting.value?.sending)
            ctrl.dropSignedInWaiting()
            runCurrent()

            assertEquals(listOf("e1", "e2"), outbox.waiting().map { it.id })
            gate.complete(Unit)
            runCurrent()
            assertEquals(false, ctrl.waiting.value)
        }

    @Test
    fun waitingEditSurvives503And429AndTimeoutAndRetries() =
        runTest {
            val outbox =
                FakeEditOutbox(
                    WaitingOsmEdit("w1", bakery, patchHours, "Update hours", surveyed = false, writtenAt = 10),
                )
            outbox.putLocalEdit(LocalOsmEdit(bakery.osm, patchHours, sent = false, editedAt = 10))
            val fake =
                FakeEdits(
                    OsmEditAnswer.Failed, // e.g. 503 / 429 / read timeout
                    OsmEditAnswer.Failed,
                    OsmEditAnswer.NoAnswer, // e.g. request timeout
                    OsmEditAnswer.Sent(6, emptyMap()),
                )
            val ctrl = controller(fake, outbox)
            runCurrent()

            // First flush got Failed (503): stays waiting and retryable.
            assertEquals(true, ctrl.waiting.value)
            assertEquals(
                listOf("w1"),
                ctrl.editsWaiting.value
                    ?.edits
                    ?.map { it.id },
            )
            assertEquals(false, ctrl.localEdits.value[bakery.osm]?.sent)

            ctrl.flush()
            runCurrent()
            // Second flush got Failed (429): still waiting.
            assertEquals(true, ctrl.waiting.value)
            assertEquals(
                listOf("w1"),
                ctrl.editsWaiting.value
                    ?.edits
                    ?.map { it.id },
            )

            ctrl.flush()
            runCurrent()
            // Third flush got NoAnswer (timeout): still waiting.
            assertEquals(true, ctrl.waiting.value)
            assertEquals(
                listOf("w1"),
                ctrl.editsWaiting.value
                    ?.edits
                    ?.map { it.id },
            )

            ctrl.flush()
            runCurrent()
            // Fourth flush succeeded: leaves waiting outbox and marks local override sent.
            assertEquals(false, ctrl.waiting.value)
            assertTrue(
                ctrl.editsWaiting.value
                    ?.edits
                    .orEmpty()
                    .isEmpty(),
            )
            assertEquals(true, ctrl.localEdits.value[bakery.osm]?.sent)
        }

    @Test
    fun waitingConflictWithPageClosedStaysInListAndDoesNotLoopBackgroundJob() =
        runTest {
            val outbox =
                FakeEditOutbox(
                    WaitingOsmEdit("w1", bakery, patchHours, "Update hours", surveyed = false, writtenAt = 10),
                )
            val conflict =
                OsmEditAnswer.Conflict(
                    liveElement =
                        OsmElementSnapshot(
                            bakery.osm,
                            5,
                            latText = "47.3722",
                            lonText = "8.5446",
                            tags =
                                mapOf("opening_hours" to "24/7"),
                        ),
                    conflicts = listOf(OsmTagConflict("opening_hours", "Opening hours", null, "Mo-Fr 08:00-18:00", "24/7")),
                )
            val fake = FakeEdits(conflict)
            val ctrl = controller(fake, outbox)
            runCurrent()

            assertEquals(false, ctrl.waiting.value)
            assertEquals(
                listOf("w1"),
                ctrl.editsWaiting.value
                    ?.edits
                    ?.map { it.id },
            )
            assertNull(ctrl.localEdits.value[bakery.osm])

            // Subsequent background flushes do not retry the conflict automatically.
            ctrl.flush()
            runCurrent()
            assertEquals(1, fake.batches.size)
        }

    @Test
    fun accountAEditIsNeverSentWhileAccountBIsSignedInAndResumesForAccountA() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L)
            val accountB = OsmNoteAuth("https://api.osm.test", "tok-b", userId = 202L)
            var activeAuth: OsmNoteAuth? = accountA
            val outbox = FakeEditOutbox()
            val fake =
                FakeEdits(
                    OsmEditAnswer.Unreachable, // queued by Account A
                    OsmEditAnswer.Sent(9, emptyMap()), // sent only when Account A returns
                )
            val ctrl = controller(fake, outbox, currentAuth = { activeAuth })
            runCurrent()

            ctrl.send("e1", bakery, patchHours, "Update hours", surveyed = false)
            runCurrent()
            assertEquals(101L, outbox.waiting().single().userId)
            assertEquals("https://api.osm.test", outbox.waiting().single().serverUrl)

            // Account A's session ends (401) and Account B signs in before flush.
            activeAuth = null
            ctrl.flush()
            runCurrent()
            assertEquals(WaitingOsmEditStatus.NeedsSignIn, outbox.waiting().single().status)
            assertEquals(false, ctrl.waiting.value)

            activeAuth = accountB
            ctrl.onSignedIn()
            runCurrent()
            // Initial send() tried once before queuing; Account B never triggered another batch.
            assertEquals(1, fake.batches.size)
            assertEquals(WaitingOsmEditStatus.NeedsSignIn, outbox.waiting().single().status)
            assertEquals(false, ctrl.waiting.value)

            // Account A signs back in: resumes and sends.
            activeAuth = accountA
            ctrl.onSignedIn()
            runCurrent()
            assertEquals(2, fake.batches.size)
            assertEquals(OsmEditSend.Sent, ctrl.sends.value["e1"])
            assertTrue(outbox.waiting().isEmpty())
        }

    @Test
    fun twoWaitingEditsRecomputeLocalOverrideWhenOneSettlesAsSentOrConflict() =
        runTest {
            val outbox = FakeEditOutbox()
            val sentThenConflict =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> =
                        if (items.size == 1 && items[0].id == "single") {
                            mapOf("single" to OsmEditAnswer.Unreachable)
                        } else {
                            mapOf(
                                "e1" to OsmEditAnswer.Sent(5, emptyMap()),
                                "e2" to
                                    OsmEditAnswer.Conflict(
                                        null,
                                        listOf(OsmTagConflict("phone", "Phone", null, "+41 44 111 22 33", "+41 44 999 99 99")),
                                    ),
                            )
                        }
                }
            val ctrl = controller(sentThenConflict, outbox)
            runCurrent()

            ctrl.send("e1", bakery, patchHours, "c1", surveyed = false)
            runCurrent()
            ctrl.send("e2", bakery, patchPhone, "c2", surveyed = false)
            runCurrent()
            assertEquals(false, ctrl.localEdits.value[bakery.osm]?.sent)

            ctrl.flush()
            runCurrent()

            // e1 settled as Sent and stays in local overlay; e2 hit Conflict so it leaves local overlay and stays for review.
            val after = ctrl.localEdits.value[bakery.osm]
            assertEquals(true, after?.sent)
            assertEquals("Mo-Fr 08:00-18:00", after?.patch?.setTags?.get("opening_hours"))
            assertNull(after?.patch?.setTags?.get("phone"))
            assertEquals(
                listOf("e2"),
                ctrl.editsWaiting.value
                    ?.edits
                    ?.map { it.id },
            )
            assertEquals(
                WaitingOsmEditStatus.Conflict,
                ctrl.editsWaiting.value
                    ?.edits
                    ?.single()
                    ?.status,
            )
            assertEquals(false, ctrl.waiting.value)
        }

    @Test
    fun sentLocalEditExpiresAfterSevenDaysClearsOnLiveMismatchAndNewerCardAndClearsClosedForGoodOnReopen() =
        runTest {
            val outbox = FakeEditOutbox()
            val closePatch = OsmEditPatch(closedForGood = true, expectedPrimaryKey = "shop", expectedPrimaryValue = "bakery")
            val fake = FakeEdits(OsmEditAnswer.Sent(5, emptyMap()), OsmEditAnswer.Sent(6, emptyMap()))
            val ctrl = controller(fake, outbox)
            runCurrent()

            // 1. Mark closed for good -> then reopen with a tag edit clears closedForGood.
            ctrl.send("close", bakery, closePatch, "close", surveyed = false)
            runCurrent()
            assertEquals(
                true,
                ctrl.localEdits.value[bakery.osm]
                    ?.patch
                    ?.closedForGood,
            )

            ctrl.send("reopen", bakery, patchHours, "reopen", surveyed = false)
            runCurrent()
            assertEquals(
                false,
                ctrl.localEdits.value[bakery.osm]
                    ?.patch
                    ?.closedForGood,
            )
            assertEquals(
                "Mo-Fr 08:00-18:00",
                ctrl.localEdits.value[bakery.osm]
                    ?.patch
                    ?.setTags
                    ?.get("opening_hours"),
            )

            // 2. Live object read showing different opening_hours clears the sent override.
            fake.onFetch = {
                OsmEditFetchResult.Loaded(
                    OsmElementSnapshot(bakery.osm, 7, latText = "47.3722", lonText = "8.5446", tags = mapOf("opening_hours" to "24/7")),
                )
            }
            ctrl.fetchLive(bakery.osm)
            runCurrent()
            assertNull(ctrl.localEdits.value[bakery.osm])

            // 3. Re-send and test card caught up + 7 day expiry.
            ctrl.send("again", bakery, patchHours, "again", surveyed = false)
            runCurrent()
            ctrl.reconcileWithCard(bakery.osm, cardFacts = mapOf("opening_hours" to "Mo-Fr 08:00-18:00"), keptDetails = null)
            runCurrent()
            assertNull(ctrl.localEdits.value[bakery.osm])

            ctrl.send("ttl", bakery, patchHours, "ttl", surveyed = false)
            runCurrent()
            clock.nowMs += LOCAL_OSM_EDIT_TTL_MS + 1_000L
            ctrl.reconcileWithCard(bakery.osm, cardFacts = null, keptDetails = null)
            runCurrent()
            assertNull(ctrl.localEdits.value[bakery.osm])
        }

    @Test
    fun twoUnknownAccountsNeverMatch() {
        val unknownEdit =
            WaitingOsmEdit(
                id = "w1",
                target = bakery,
                patch = patchHours,
                comment = "c",
                surveyed = false,
                writtenAt = 10,
                serverUrl = "https://api.osm.test",
                userId = null,
            )
        assertFalse(unknownEdit.matchesAccount(OsmNoteAuth("https://api.osm.test", "tok-b", userId = null)))
    }

    @Test
    fun unknownAccountEditDoesNotGoOutAsAnotherUnknownAccount() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = null, signInId = "sign-in-a")
            val accountB = OsmNoteAuth("https://api.osm.test", "tok-b", userId = null, signInId = "sign-in-b")
            var activeAuth: OsmNoteAuth? = accountA
            val outbox = FakeEditOutbox()
            val fake = FakeEdits(OsmEditAnswer.Unreachable, OsmEditAnswer.Sent(9, emptyMap()))
            val ctrl = controller(fake, outbox, currentAuth = { activeAuth })
            runCurrent()

            ctrl.send("e1", bakery, patchHours, "Update hours", surveyed = false)
            runCurrent()
            assertEquals("sign-in-a", outbox.waiting().single().signInId)
            assertNull(outbox.waiting().single().userId)

            activeAuth = null
            ctrl.flush()
            runCurrent()
            assertEquals(WaitingOsmEditStatus.NeedsSignIn, outbox.waiting().single().status)

            activeAuth = accountB
            ctrl.onSignedIn()
            runCurrent()
            assertEquals(1, fake.batches.size)
            assertEquals(WaitingOsmEditStatus.NeedsSignIn, outbox.waiting().single().status)
            assertEquals(false, ctrl.waiting.value)
        }

    @Test
    fun unknownAccountEditGoesOutOnceIdIsKnownForSameSignInAndSurvives401ReSignIn() =
        runTest {
            var activeAuth: OsmNoteAuth? = OsmNoteAuth("https://api.osm.test", "tok-a", userId = null, signInId = "sign-in-a")
            val outbox = FakeEditOutbox()
            val fake =
                FakeEdits(
                    OsmEditAnswer.Unreachable, // queued while userId is unknown
                    OsmEditAnswer.Unauthorized, // 401 after userId became known for sign-in-a
                    OsmEditAnswer.Sent(10, emptyMap()), // sent after A signs in again with known id
                )
            val ctrl = controller(fake, outbox, currentAuth = { activeAuth })
            runCurrent()

            ctrl.send("e1", bakery, patchHours, "Update hours", surveyed = false)
            runCurrent()
            assertNull(outbox.waiting().single().userId)

            // Same sign-in learns A's user id; flush writes it into the waiting edit, then hits 401.
            activeAuth = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            ctrl.onSignedIn()
            runCurrent()
            assertEquals(2, fake.batches.size)
            assertEquals(101L, outbox.waiting().single().userId)
            assertEquals(WaitingOsmEditStatus.NeedsSignIn, outbox.waiting().single().status)

            // A signs in again (new signInId) with the known user id -> edit goes out.
            activeAuth = null
            ctrl.flush()
            runCurrent()
            activeAuth = OsmNoteAuth("https://api.osm.test", "tok-a2", userId = 101L, signInId = "sign-in-a2")
            ctrl.onSignedIn()
            runCurrent()
            assertEquals(3, fake.batches.size)
            assertEquals(OsmEditSend.Sent, ctrl.sends.value["e1"])
            assertTrue(outbox.waiting().isEmpty())
        }

    @Test
    fun unknownAccountEditGoesOutImmediatelyWhenIdBecomesKnownOnSameSignIn() =
        runTest {
            var activeAuth: OsmNoteAuth? = OsmNoteAuth("https://api.osm.test", "tok-a", userId = null, signInId = "sign-in-a")
            val outbox = FakeEditOutbox()
            val fake = FakeEdits(OsmEditAnswer.Unreachable, OsmEditAnswer.Sent(11, emptyMap()))
            val ctrl = controller(fake, outbox, currentAuth = { activeAuth })
            runCurrent()

            ctrl.send("e1", bakery, patchHours, "Update hours", surveyed = false)
            runCurrent()
            assertEquals(OsmEditSend.Waiting, ctrl.sends.value["e1"])

            activeAuth = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            ctrl.onSignedIn()
            runCurrent()
            assertEquals(OsmEditSend.Sent, ctrl.sends.value["e1"])
            assertTrue(outbox.waiting().isEmpty())
        }

    @Test
    fun twoOfflineCorrectionsOfSamePlaceAcrossSeparateBatchesDoNotConflictWithOwnFirstEdit() =
        runTest {
            var online = false
            var version = 4L
            var livePhone: String? = null
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val engine =
                MockEngine(
                    MockEngineConfig().apply {
                        dispatcher = testDispatcher
                        addHandler { request ->
                            if (!online) throw ConnectTimeoutException("offline")
                            when {
                                request.method == HttpMethod.Get -> {
                                    val phoneJson = livePhone?.let { ""","phone":"$it"""" }.orEmpty()
                                    respond(
                                        """{"version":"0.6","elements":[{"type":"node","id":270803095,"lat":47.3722,"lon":8.5446,"version":$version,"visible":true,"tags":{"shop":"bakery"$phoneJson}}]}""",
                                        HttpStatusCode.OK,
                                        headersOf(HttpHeaders.ContentType, "application/json"),
                                    )
                                }

                                request.url.encodedPath == "/api/0.6/changeset/create" -> {
                                    respond("701", HttpStatusCode.OK)
                                }

                                request.url.encodedPath.endsWith("/close") -> {
                                    respond("", HttpStatusCode.OK)
                                }

                                else -> {
                                    val body = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                                    livePhone = Regex("""k="phone" v="([^"]+)"""").find(body)?.groupValues?.get(1)
                                    version++
                                    respond(version.toString(), HttpStatusCode.OK)
                                }
                            }
                        }
                    },
                )
            val auth = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L)
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { auth },
                )
            val outbox = FakeEditOutbox()
            val ctrl = controller(edits, outbox, currentAuth = { auth })
            runCurrent()

            val patch1 = OsmEditPatch(setTags = mapOf("phone" to "+41 44 111 22 33"), hasBaseline = false)
            val patch2 = OsmEditPatch(setTags = mapOf("phone" to "+41 44 111 22 44"), hasBaseline = false)
            // Distinct surveyed flags force separate changeset batches in sendWaiting.
            ctrl.send("e1", bakery, patch1, "c1", surveyed = false)
            runCurrent()
            ctrl.send("e2", bakery, patch2, "c2", surveyed = true)
            runCurrent()
            assertEquals(listOf("e1", "e2"), outbox.waiting().map { it.id })

            online = true
            ctrl.flush()
            runCurrent()

            assertTrue(outbox.waiting().isEmpty())
            assertEquals(OsmEditSend.Sent, ctrl.sends.value["e1"])
            assertEquals(OsmEditSend.Sent, ctrl.sends.value["e2"])
            assertEquals("+41 44 111 22 44", livePhone)
            assertEquals(
                "+41 44 111 22 44",
                ctrl.localEdits.value[bakery.osm]
                    ?.patch
                    ?.setTags
                    ?.get("phone"),
            )
        }

    @Test
    fun heldEditResentByDifferentUnknownAccountClearsOldUserIdAndBindsToNewAccount() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            val accountBUnknown = OsmNoteAuth("https://api.osm.test", "tok-b", userId = null, signInId = "sign-in-b")
            val accountBKnown = OsmNoteAuth("https://api.osm.test", "tok-b", userId = 202L, signInId = "sign-in-b")
            var activeAuth: OsmNoteAuth? = accountA
            val outbox = FakeEditOutbox()
            val fake =
                FakeEdits(
                    OsmEditAnswer.Refused("First refusal"),
                    OsmEditAnswer.Refused("Second refusal"),
                    OsmEditAnswer.Sent(12, emptyMap()),
                )
            val ctrl = controller(fake, outbox, currentAuth = { activeAuth })
            runCurrent()

            // Account A leaves a held correction in the outbox.
            outbox.put(
                WaitingOsmEdit(
                    id = "held-1",
                    target = bakery,
                    patch = patchHours,
                    comment = "c",
                    surveyed = false,
                    writtenAt = 10L,
                    serverUrl = accountA.serverUrl,
                    userId = accountA.userId,
                    signInId = accountA.signInId,
                    status = WaitingOsmEditStatus.Refused,
                    errorReason = "Old refusal",
                ),
            )
            // Reload controller from outbox so kept has held-1.
            val reloaded = controller(fake, outbox, currentAuth = { activeAuth })
            runCurrent()

            // Account B (with userId still unknown) edits and resends the held correction, hitting Refused again.
            activeAuth = accountBUnknown
            reloaded.send("held-1", bakery, patchHours, "c2", surveyed = false)
            runCurrent()

            val afterResend = outbox.waiting().single()
            assertNull(afterResend.userId)
            assertEquals("sign-in-b", afterResend.signInId)
            assertFalse(afterResend.matchesAccount(accountA))

            // Account B learns its userId; held edit binds to B (202L), never A (101L).
            activeAuth = accountBKnown
            reloaded.onSignedIn()
            runCurrent()
            assertEquals(202L, outbox.waiting().single().userId)
        }

    @Test
    fun heldEditResentBySameSignInWithNullUserIdPreservesExistingUserId() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            val accountAWithoutId = OsmNoteAuth("https://api.osm.test", "tok-a", userId = null, signInId = "sign-in-a")
            var activeAuth: OsmNoteAuth? = accountAWithoutId
            val outbox = FakeEditOutbox()
            val fake = FakeEdits(OsmEditAnswer.Refused("Still refused"))
            outbox.put(
                WaitingOsmEdit(
                    id = "held-same",
                    target = bakery,
                    patch = patchHours,
                    comment = "c",
                    surveyed = false,
                    writtenAt = 10L,
                    serverUrl = accountA.serverUrl,
                    userId = accountA.userId,
                    signInId = accountA.signInId,
                    status = WaitingOsmEditStatus.Refused,
                    errorReason = "Old refusal",
                ),
            )
            val ctrl = controller(fake, outbox, currentAuth = { activeAuth })
            runCurrent()

            ctrl.send("held-same", bakery, patchHours, "c2", surveyed = false)
            runCurrent()

            val afterResend = outbox.waiting().single()
            assertEquals(101L, afterResend.userId)
            assertEquals("sign-in-a", afterResend.signInId)
        }

    @Test
    fun inFlightSignedInEditReturningUnreachableAfterSignOutAndReSignInDoesNotQueue() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            val accountA2 = OsmNoteAuth("https://api.osm.test", "tok-a2", userId = 101L, signInId = "sign-in-a2")
            var activeAuth: OsmNoteAuth? = accountA
            val gate = CompletableDeferred<Unit>()
            val edits = FakeEdits(OsmEditAnswer.Unreachable).apply { hold = gate }
            val outbox = FakeEditOutbox()
            val ctrl = controller(edits, outbox, currentAuth = { activeAuth })
            runCurrent()

            ctrl.send("e1", bakery, patchHours, "Update hours", surveyed = false)
            runCurrent()
            assertEquals(OsmEditSend.Sending, ctrl.sends.value["e1"])

            // User signs out and signs back in with a new session (even on the same user id) before Unreachable returns.
            activeAuth = null
            ctrl.clearSignedInWaiting()
            runCurrent()
            activeAuth = accountA2

            edits.hold = null
            gate.complete(Unit)
            runCurrent()

            assertEquals(OsmEditSend.NotSent(OsmEditAnswer.Unauthorized), ctrl.sends.value["e1"])
            assertTrue(outbox.waiting().isEmpty())
            assertEquals(false, ctrl.waiting.value)
            assertTrue(ctrl.localEdits.value.isEmpty())
        }

    @Test
    fun inFlightEditReturningUnreachableAfterClearSignedInWaitingDoesNotQueueWithoutAuthProvider() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val edits = FakeEdits(OsmEditAnswer.Unreachable).apply { hold = gate }
            val outbox = FakeEditOutbox()
            val ctrl = controller(edits, outbox)
            runCurrent()

            ctrl.send("e1", bakery, patchHours, "Update hours", surveyed = false)
            runCurrent()

            ctrl.clearSignedInWaiting()
            runCurrent()

            edits.hold = null
            gate.complete(Unit)
            runCurrent()

            assertEquals(OsmEditSend.NotSent(OsmEditAnswer.Unauthorized), ctrl.sends.value["e1"])
            assertTrue(outbox.waiting().isEmpty())
            assertEquals(false, ctrl.waiting.value)
            assertTrue(ctrl.localEdits.value.isEmpty())
        }

    @Test
    fun dropSignedInWaitingDeletesInFlightBatchEditsOnceUnreachableFinishes() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val blocked =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
                        gate.await()
                        return items.associate { it.id to OsmEditAnswer.Unreachable }
                    }
                }
            val outbox =
                FakeEditOutbox(
                    WaitingOsmEdit("e1", bakery, patchHours, "c1", surveyed = false, writtenAt = 1),
                    WaitingOsmEdit("e2", cafe, patchPhone, "c2", surveyed = false, writtenAt = 2),
                )
            val ctrl = controller(blocked, outbox)
            runCurrent()

            assertEquals(setOf("e1", "e2"), ctrl.editsWaiting.value?.sending)
            ctrl.dropSignedInWaiting()
            runCurrent()

            // Kept while the batch HTTP call is still in flight.
            assertEquals(listOf("e1", "e2"), outbox.waiting().map { it.id })

            gate.complete(Unit)
            runCurrent()

            assertTrue(outbox.waiting().isEmpty())
            assertEquals(false, ctrl.waiting.value)
            assertTrue(ctrl.localEdits.value.isEmpty())
            assertEquals(OsmEditSend.NotSent(OsmEditAnswer.Unauthorized), ctrl.sends.value["e1"])
            assertEquals(OsmEditSend.NotSent(OsmEditAnswer.Unauthorized), ctrl.sends.value["e2"])
        }

    @Test
    fun inFlightEditDoesNotQueueWhenClearSignedInWaitingRunsDuringPostCheck() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            var activeAuth: OsmNoteAuth? = accountA
            var calls = 0
            val postAuthGate = CompletableDeferred<Unit>()
            val edits = FakeEdits(OsmEditAnswer.Unreachable)
            val outbox = FakeEditOutbox()
            val ctrl =
                controller(
                    edits,
                    outbox,
                    currentAuth = {
                        calls++
                        if (calls == 2) postAuthGate.await()
                        activeAuth
                    },
                )
            runCurrent()

            ctrl.send("e1", bakery, patchHours, "Update hours", surveyed = false)
            runCurrent()

            activeAuth = null
            ctrl.clearSignedInWaiting()
            activeAuth = accountA
            postAuthGate.complete(Unit)
            runCurrent()

            assertEquals(OsmEditSend.NotSent(OsmEditAnswer.Unauthorized), ctrl.sends.value["e1"])
            assertTrue(outbox.waiting().isEmpty())
            assertEquals(false, ctrl.waiting.value)
            assertTrue(ctrl.localEdits.value.isEmpty())
        }

    @Test
    fun sendCreateQueuesOfflineShowsLocalPlaceAndFlushesWithCreatedOsmId() =
        runTest {
            val outbox = FakeEditOutbox()
            val fake =
                FakeEdits(
                    OsmEditAnswer.Unreachable,
                    OsmEditAnswer.Sent(1L, mapOf("amenity" to "cafe", "name" to "Café Luna"), OsmId(OsmType.Node, 88001)),
                )
            val auth = OsmNoteAuth("https://api.osm.test", "tok", userId = 42L, signInId = "s1")
            val ctrl = controller(fake, outbox, currentAuth = { auth })
            runCurrent()

            val pin = GeoPoint(47.3722, 8.5446)
            val create = OsmCreateTarget(pin, "Café Luna", "Café", "amenity", "cafe")
            val tags = mapOf("amenity" to "cafe", "name" to "Café Luna")
            ctrl.sendCreate("c1", create, tags, "Add Café Luna (Café)", surveyed = true)
            runCurrent()

            assertEquals(OsmEditSend.Waiting, ctrl.sends.value["c1"])
            assertEquals(true, ctrl.waiting.value)
            val pendingLocal = ctrl.localCreatedPlaces.value.single()
            assertEquals(false, pendingLocal.sent)
            assertNull(pendingLocal.osm)
            assertEquals("Café Luna", pendingLocal.tags["name"])

            ctrl.flush()
            runCurrent()

            assertEquals(OsmEditSend.Sent, ctrl.sends.value["c1"])
            assertEquals(false, ctrl.waiting.value)
            val sentLocal = ctrl.localCreatedPlaces.value.single()
            assertEquals(true, sentLocal.sent)
            assertEquals(OsmId(OsmType.Node, 88001), sentLocal.osm)
            assertTrue(outbox.waiting().isEmpty())

            // Card catching up clears the local created place.
            ctrl.reconcileWithCard(OsmId(OsmType.Node, 88001), mapOf("amenity" to "cafe", "name" to "Café Luna"), null)
            runCurrent()
            assertTrue(ctrl.localCreatedPlaces.value.isEmpty())
        }

    @Test
    fun queuedCreateHeldAsDuplicateNearbyWhenLiveCheckFindsMatchAndClearsOnWithdraw() =
        runTest {
            val outbox = FakeEditOutbox()
            val pin = GeoPoint(47.3722, 8.5446)
            val existing =
                OsmNearbyPlace(
                    OsmId(OsmType.Node, 555),
                    "Café Luna",
                    "Café",
                    "amenity",
                    "cafe",
                    pin,
                    10.0,
                    mapOf("amenity" to "cafe", "name" to "Café Luna"),
                )
            val fake = FakeEdits(OsmEditAnswer.Unreachable, OsmEditAnswer.NearbyDuplicate(listOf(existing)))
            val auth = OsmNoteAuth("https://api.osm.test", "tok", userId = 42L, signInId = "s1")
            val ctrl = controller(fake, outbox, currentAuth = { auth })
            runCurrent()

            val create = OsmCreateTarget(pin, "Café Luna", "Café", "amenity", "cafe")
            ctrl.sendCreate("c2", create, mapOf("amenity" to "cafe", "name" to "Café Luna"), "Add Café Luna", surveyed = false)
            runCurrent()
            assertEquals(1, ctrl.localCreatedPlaces.value.size)

            ctrl.flush()
            runCurrent()

            val held =
                ctrl.editsWaiting.value!!
                    .edits
                    .single()
            assertEquals(WaitingOsmEditStatus.DuplicateNearby, held.status)
            assertEquals(false, ctrl.waiting.value)
            assertTrue(ctrl.localCreatedPlaces.value.isEmpty())

            ctrl.withdraw("c2")
            runCurrent()
            assertTrue(
                ctrl.editsWaiting.value!!
                    .edits
                    .isEmpty(),
            )
        }

    @Test
    fun createNoAnswerThenNearbyFindsCreatedNodeSettlesAsSentWithOneUpload() =
        runTest {
            val outbox = FakeEditOutbox()
            val pin = GeoPoint(47.3722, 8.5446)
            val tags = mapOf("amenity" to "cafe", "name" to "Café Luna")
            val create = OsmCreateTarget(pin, "Café Luna", "Café", "amenity", "cafe", nearbyConfirmed = true)
            var uploads = 0
            var nearbyReads = 0
            var nearbyResult: OsmNearbyFetchResult = OsmNearbyFetchResult.Loaded(emptyList())
            val fake =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun fetchNearby(point: GeoPoint): OsmNearbyFetchResult {
                        nearbyReads++
                        return nearbyResult
                    }

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
                        uploads++
                        return if (uploads == 1) {
                            items.associate { it.id to OsmEditAnswer.Unreachable }
                        } else {
                            items.associate { it.id to OsmEditAnswer.NoAnswer }
                        }
                    }
                }
            val auth = OsmNoteAuth("https://api.osm.test", "tok", userId = 42L, signInId = "s1")
            val ctrl = controller(fake, outbox, currentAuth = { auth })
            runCurrent()

            // Offline sendCreate queues (submitBatch #1 returns Unreachable).
            ctrl.sendCreate("c-noans-found", create, tags, "Add Café Luna", surveyed = false)
            runCurrent()
            assertEquals(OsmEditSend.Waiting, ctrl.sends.value["c-noans-found"])

            // Round 1 upload (submitBatch #2) gets NoAnswer; only 1 real upload attempt happened.
            ctrl.flush()
            runCurrent()
            assertEquals(2, fake.let { uploads })

            // Round 2 reads nearby first; node with same tags at same point is already there -> settles as Sent, no 2nd upload.
            val createdNode =
                OsmNearbyPlace(
                    osm = OsmId(OsmType.Node, 91001),
                    name = "Café Luna",
                    categoryLabel = "Café",
                    primaryKey = "amenity",
                    primaryValue = "cafe",
                    point = pin,
                    distanceMeters = 0.2,
                    tags = tags,
                )
            nearbyResult = OsmNearbyFetchResult.Loaded(listOf(createdNode))
            ctrl.flush()
            runCurrent()

            assertEquals(1, nearbyReads)
            assertEquals(2, uploads)
            assertEquals(OsmEditSend.Sent, ctrl.sends.value["c-noans-found"])
            assertEquals(false, ctrl.waiting.value)
            assertTrue(outbox.waiting().isEmpty())
            val local = ctrl.localCreatedPlaces.value.single()
            assertEquals(true, local.sent)
            assertEquals(OsmId(OsmType.Node, 91001), local.osm)
        }

    @Test
    fun createNoAnswerThenNearbyFindsNothingHoldsWithOneUploadAndStopsBackgroundJob() =
        runTest {
            val outbox = FakeEditOutbox()
            val pin = GeoPoint(47.3722, 8.5446)
            val tags = mapOf("amenity" to "cafe", "name" to "Café Luna")
            val create = OsmCreateTarget(pin, "Café Luna", "Café", "amenity", "cafe", nearbyConfirmed = true)
            var uploads = 0
            var nearbyReads = 0
            val fake =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun fetchNearby(point: GeoPoint): OsmNearbyFetchResult {
                        nearbyReads++
                        return OsmNearbyFetchResult.Loaded(emptyList())
                    }

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
                        uploads++
                        return if (uploads == 1) {
                            items.associate { it.id to OsmEditAnswer.Unreachable }
                        } else {
                            items.associate { it.id to OsmEditAnswer.NoAnswer }
                        }
                    }
                }
            val auth = OsmNoteAuth("https://api.osm.test", "tok", userId = 42L, signInId = "s1")
            val ctrl = controller(fake, outbox, currentAuth = { auth })
            runCurrent()

            ctrl.sendCreate("c-noans-empty", create, tags, "Add Café Luna", surveyed = false)
            runCurrent()

            // Upload returns NoAnswer.
            ctrl.flush()
            runCurrent()
            assertEquals(2, uploads)

            // Next round reads nearby, finds nothing -> holds row, stops background job, never uploads again.
            ctrl.flush()
            runCurrent()
            ctrl.flush()
            runCurrent()

            assertEquals(1, nearbyReads)
            assertEquals(2, uploads)
            assertEquals(false, ctrl.waiting.value)
            val held = outbox.waiting().single()
            assertEquals(WaitingOsmEditStatus.MaybeSent, held.status)
            assertFalse(held.status.autoRetry)
            assertEquals("Maybe already on the map. Check before you send again.", held.errorReason)
        }

    @Test
    fun createCutOffMidUploadOnItsWayReadsNearbyFirstAndHandlesFoundAndEmpty() =
        runTest {
            val pin = GeoPoint(47.3722, 8.5446)
            val tags = mapOf("amenity" to "toilets")
            val create = OsmCreateTarget(pin, null, "Toilets", "amenity", "toilets", nearbyConfirmed = true)
            val auth = OsmNoteAuth("https://api.osm.test", "tok", userId = 42L, signInId = "s1")

            // Case A: node is already on OSM -> settles as Sent, zero uploads.
            var uploadsA = 0
            val outboxA =
                FakeEditOutbox(
                    WaitingOsmEdit(
                        id = "c-cut-a",
                        target = null,
                        patch = OsmEditPatch(setTags = tags),
                        comment = "Add Toilets",
                        surveyed = false,
                        writtenAt = 10L,
                        onItsWay = true,
                        serverUrl = auth.serverUrl,
                        userId = auth.userId,
                        signInId = auth.signInId,
                        createTarget = create,
                    ),
                )
            val fakeA =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun fetchNearby(point: GeoPoint): OsmNearbyFetchResult =
                        OsmNearbyFetchResult.Loaded(
                            listOf(
                                OsmNearbyPlace(
                                    osm = OsmId(OsmType.Node, 92002),
                                    name = null,
                                    categoryLabel = "Toilets",
                                    primaryKey = "amenity",
                                    primaryValue = "toilets",
                                    point = pin,
                                    distanceMeters = 0.5,
                                    tags = tags,
                                ),
                            ),
                        )

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
                        uploadsA++
                        return items.associate { it.id to OsmEditAnswer.Sent(1L, tags, OsmId(OsmType.Node, 99999)) }
                    }
                }
            val ctrlA = controller(fakeA, outboxA, currentAuth = { auth })
            runCurrent()
            assertEquals(0, uploadsA)
            assertEquals(false, ctrlA.waiting.value)
            assertEquals(
                OsmId(OsmType.Node, 92002),
                ctrlA.localCreatedPlaces.value
                    .single()
                    .osm,
            )

            // Case B: nothing found nearby -> held, background job stopped, zero uploads.
            var uploadsB = 0
            val outboxB =
                FakeEditOutbox(
                    WaitingOsmEdit(
                        id = "c-cut-b",
                        target = null,
                        patch = OsmEditPatch(setTags = tags),
                        comment = "Add Toilets",
                        surveyed = false,
                        writtenAt = 10L,
                        onItsWay = true,
                        serverUrl = auth.serverUrl,
                        userId = auth.userId,
                        signInId = auth.signInId,
                        createTarget = create,
                    ),
                )
            val fakeB =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun fetchNearby(point: GeoPoint) = OsmNearbyFetchResult.Loaded(emptyList())

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
                        uploadsB++
                        return items.associate { it.id to OsmEditAnswer.Sent(1L, tags, OsmId(OsmType.Node, 99999)) }
                    }
                }
            val ctrlB = controller(fakeB, outboxB, currentAuth = { auth })
            runCurrent()
            assertEquals(0, uploadsB)
            assertEquals(false, ctrlB.waiting.value)
            val heldB = outboxB.waiting().single()
            assertEquals(WaitingOsmEditStatus.MaybeSent, heldB.status)
            assertFalse(heldB.status.autoRetry)
            assertEquals("Maybe already on the map. Check before you send again.", heldB.errorReason)
        }

    @Test
    fun createPreUploadNearbyNoAnswerStaysWaitingAndUploadsLater() =
        runTest {
            val outbox = FakeEditOutbox()
            val pin = GeoPoint(47.3722, 8.5446)
            val tags = mapOf("amenity" to "cafe", "name" to "Café Luna")
            val create = OsmCreateTarget(pin, "Café Luna", "Café", "amenity", "cafe", nearbyConfirmed = true)
            var nearbyReads = 0
            // Round 0: sendCreate -> Unreachable; Round 1: pre-upload nearby/changeset Failed; Round 2: Sent.
            val fake =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun fetchNearby(point: GeoPoint): OsmNearbyFetchResult {
                        nearbyReads++
                        return OsmNearbyFetchResult.Loaded(emptyList())
                    }

                    private var calls = 0

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
                        calls++
                        val ans =
                            when (calls) {
                                1 -> OsmEditAnswer.Unreachable
                                2 -> OsmEditAnswer.Failed
                                else -> OsmEditAnswer.Sent(1L, tags, OsmId(OsmType.Node, 93003))
                            }
                        return items.associate { it.id to ans }
                    }
                }
            val auth = OsmNoteAuth("https://api.osm.test", "tok", userId = 42L, signInId = "s1")
            val ctrl = controller(fake, outbox, currentAuth = { auth })
            runCurrent()

            ctrl.sendCreate("c-pre-fail", create, tags, "Add Café Luna", surveyed = false)
            runCurrent()

            // Round 1 fails before upload -> stays Waiting with checkNearbyFirst=false.
            ctrl.flush()
            runCurrent()
            assertEquals(true, ctrl.waiting.value)
            val kept = outbox.waiting().single()
            assertEquals(WaitingOsmEditStatus.Waiting, kept.status)
            assertFalse(kept.checkNearbyFirst)

            // Round 2 uploads and succeeds without triggering post-upload nearby verification.
            ctrl.flush()
            runCurrent()
            assertEquals(0, nearbyReads)
            assertEquals(OsmEditSend.Sent, ctrl.sends.value["c-pre-fail"])
            assertEquals(
                OsmId(OsmType.Node, 93003),
                ctrl.localCreatedPlaces.value
                    .single()
                    .osm,
            )
        }

    @Test
    fun createPostUploadNearbyNoAnswerWaitsChecksAgainWithoutSecondUploadAndSurvivesSignInSwitch() =
        runTest {
            val outbox = FakeEditOutbox()
            val pin = GeoPoint(47.3722, 8.5446)
            val tags = mapOf("amenity" to "cafe", "name" to "Café Luna")
            val create = OsmCreateTarget(pin, "Café Luna", "Café", "amenity", "cafe", nearbyConfirmed = true)
            val auth = OsmNoteAuth("https://api.osm.test", "tok", userId = 42L, signInId = "s1")
            var activeAuth: OsmNoteAuth? = auth
            var uploads = 0
            var nearbyReads = 0
            var nearbyResult: OsmNearbyFetchResult = OsmNearbyFetchResult.Unreachable
            val fake =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun fetchNearby(point: GeoPoint): OsmNearbyFetchResult {
                        nearbyReads++
                        return nearbyResult
                    }

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
                        uploads++
                        return if (uploads == 1) {
                            items.associate { it.id to OsmEditAnswer.Unreachable }
                        } else {
                            items.associate { it.id to OsmEditAnswer.MaybeSent }
                        }
                    }
                }
            val ctrl = controller(fake, outbox, currentAuth = { activeAuth })
            runCurrent()

            ctrl.sendCreate("c-post-retry", create, tags, "Add Café Luna", surveyed = false)
            runCurrent()

            // Round 1 upload returns MaybeSent (5xx/broken connection).
            ctrl.flush()
            runCurrent()
            assertEquals(2, uploads)
            assertTrue(outbox.waiting().single().checkNearbyFirst)

            // Round 2 nearby read gets Unreachable -> stays Waiting with checkNearbyFirst=true, no upload.
            ctrl.flush()
            runCurrent()
            assertEquals(1, nearbyReads)
            assertEquals(2, uploads)
            assertEquals(true, ctrl.waiting.value)
            assertTrue(outbox.waiting().single().checkNearbyFirst)

            // Sign out holds as NeedsSignIn while preserving checkNearbyFirst; signing back in still checks nearby first.
            activeAuth = null
            ctrl.flush()
            runCurrent()
            assertEquals(WaitingOsmEditStatus.NeedsSignIn, outbox.waiting().single().status)
            assertTrue(outbox.waiting().single().checkNearbyFirst)

            nearbyResult =
                OsmNearbyFetchResult.Loaded(
                    listOf(
                        OsmNearbyPlace(
                            osm = OsmId(OsmType.Node, 94004),
                            name = "Café Luna",
                            categoryLabel = "Café",
                            primaryKey = "amenity",
                            primaryValue = "cafe",
                            point = pin,
                            distanceMeters = 0.4,
                            tags = tags,
                        ),
                    ),
                )
            activeAuth = auth
            ctrl.onSignedIn()
            runCurrent()

            assertEquals(2, nearbyReads)
            assertEquals(2, uploads)
            assertEquals(OsmEditSend.Sent, ctrl.sends.value["c-post-retry"])
            assertEquals(
                OsmId(OsmType.Node, 94004),
                ctrl.localCreatedPlaces.value
                    .single()
                    .osm,
            )
        }

    @Test
    fun signingOutAccountBKeepsAccountAHeldEditAndDeletesOnlyAccountBEdit() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            val accountB = OsmNoteAuth("https://api.osm.test", "tok-b", userId = 202L, signInId = "sign-in-b")
            val osmA = OsmId(OsmType.Node, 111)
            val osmB = OsmId(OsmType.Node, 222)
            val targetA = OsmEditTarget(osmA, "Café A", GeoPoint(47.37, 8.54))
            val targetB = OsmEditTarget(osmB, "Café B", GeoPoint(47.38, 8.55))
            var activeAuth: OsmNoteAuth? = accountA
            val outbox = FakeEditOutbox()
            val edits =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>) = items.associate { it.id to OsmEditAnswer.Unreachable }
                }
            val ctrl =
                OsmEditController(edits, backgroundScope, outbox, io = StandardTestDispatcher(testScheduler), currentAuth = { activeAuth })
            runCurrent()

            ctrl.send("e-a", targetA, OsmEditPatch(setTags = mapOf("phone" to "+41 44 111")), "Fix A", surveyed = false)
            runCurrent()

            activeAuth = accountB
            ctrl.onSignedIn()
            runCurrent()
            ctrl.send("e-b", targetB, OsmEditPatch(setTags = mapOf("phone" to "+41 44 222")), "Fix B", surveyed = false)
            runCurrent()

            assertEquals(listOf("e-a", "e-b"), outbox.waiting().map { it.id })
            assertEquals(WaitingOsmEditStatus.NeedsSignIn, outbox.waiting().first { it.id == "e-a" }.status)
            assertEquals(setOf(osmA, osmB), ctrl.localEdits.value.keys)

            activeAuth = null
            ctrl.clearSignedInWaiting(accountB.accountKey())

            assertEquals(listOf("e-a"), outbox.waiting().map { it.id })
            assertEquals(WaitingOsmEditStatus.NeedsSignIn, outbox.waiting().single().status)
            assertEquals(setOf(osmA), ctrl.localEdits.value.keys)
            assertEquals(false, ctrl.waiting.value)
        }

    @Test
    fun scopedSignOutKeepsSentLocalsOtherServerEditsAndAccountACreatedPlacesWhileRemovingAccountBCreate() =
        runTest {
            val accountA = OsmNoteAuth("https://api.osm.test", "tok-a", userId = 101L, signInId = "sign-in-a")
            val accountDev = OsmNoteAuth("https://dev.osm.test", "tok-dev", userId = 202L, signInId = "sign-in-dev")
            val accountB = OsmNoteAuth("https://api.osm.test", "tok-b", userId = 202L, signInId = "sign-in-b")
            val sentOsm = OsmId(OsmType.Node, 10)
            val devOsm = OsmId(OsmType.Node, 20)
            val pinA = GeoPoint(47.37, 8.54)
            val pinB = GeoPoint(47.38, 8.55)
            val createA = OsmCreateTarget(pinA, "Place A", "Café", "amenity", "cafe")
            val createB = OsmCreateTarget(pinB, "Place B", "Bakery", "shop", "bakery")
            val devEdit =
                WaitingOsmEdit(
                    id = "e-dev",
                    target = OsmEditTarget(devOsm, "Dev Café", pinA),
                    patch = OsmEditPatch(setTags = mapOf("phone" to "+41 44 000")),
                    comment = "Dev fix",
                    surveyed = false,
                    writtenAt = 50L,
                    serverUrl = accountDev.serverUrl,
                    userId = 202L,
                    signInId = "sign-in-dev",
                    status = WaitingOsmEditStatus.NeedsSignIn,
                )
            val outbox =
                FakeEditOutbox(devEdit).apply {
                    locals[sentOsm] =
                        LocalOsmEdit(
                            sentOsm,
                            OsmEditPatch(setTags = mapOf("website" to "https://a.example")),
                            sent = true,
                            editedAt = clock.nowMs - 1_000L,
                        )
                }
            var activeAuth: OsmNoteAuth? = accountA
            val edits =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>) = items.associate { it.id to OsmEditAnswer.Unreachable }
                }
            val ctrl =
                OsmEditController(
                    edits,
                    backgroundScope,
                    outbox,
                    io = StandardTestDispatcher(testScheduler),
                    clock = clock,
                    currentAuth = { activeAuth },
                )
            runCurrent()

            ctrl.sendCreate("c-a", createA, mapOf("amenity" to "cafe", "name" to "Place A"), "Add A", surveyed = false)
            runCurrent()

            activeAuth = accountB
            ctrl.onSignedIn()
            runCurrent()
            ctrl.sendCreate("c-b", createB, mapOf("shop" to "bakery", "name" to "Place B"), "Add B", surveyed = false)
            runCurrent()

            assertEquals(setOf("e-dev", "c-a", "c-b"), outbox.waiting().map { it.id }.toSet())
            assertEquals(
                setOf("c-a", "c-b"),
                ctrl.localCreatedPlaces.value
                    .map { it.id }
                    .toSet(),
            )

            activeAuth = null
            ctrl.clearSignedInWaiting(accountB.accountKey())

            assertEquals(listOf("e-dev", "c-a"), outbox.waiting().map { it.id })
            assertEquals(listOf("c-a"), ctrl.localCreatedPlaces.value.map { it.id })
            assertEquals(setOf(sentOsm, devOsm), ctrl.localEdits.value.keys)
        }
}
