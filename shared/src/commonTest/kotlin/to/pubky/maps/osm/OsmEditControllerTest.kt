package to.pubky.maps.osm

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

        override suspend fun fetch(osm: OsmId): OsmEditFetchResult = onFetch?.invoke(osm) ?: OsmEditFetchResult.Unreachable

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
                    )
            }
        }

        override fun deleteAllSignedIn(exceptIds: Set<String>) {
            edits.removeAll { it.id !in exceptIds }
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
}
