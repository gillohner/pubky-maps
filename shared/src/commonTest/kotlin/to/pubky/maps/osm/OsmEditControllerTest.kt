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

        override suspend fun fetch(osm: OsmId): OsmEditFetchResult = OsmEditFetchResult.Unreachable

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
        ready: suspend () -> Unit = {},
    ) = OsmEditController(
        edits = edits,
        scope = backgroundScope,
        outbox = outbox,
        io = StandardTestDispatcher(testScheduler),
        clock = clock,
        ready = ready,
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
    fun cutOffRunSettlesAsNoAnswerAndDropsPendingLocalOverride() =
        runTest {
            val outbox =
                FakeEditOutbox(
                    WaitingOsmEdit("cut", bakery, patchHours, "c", surveyed = false, writtenAt = 10, onItsWay = true),
                )
            outbox.putLocalEdit(LocalOsmEdit(bakery.osm, patchHours, sent = false, editedAt = 10))
            val fake = FakeEdits()
            val ctrl = controller(fake, outbox)
            runCurrent()

            assertEquals(OsmEditSend.NotSent(OsmEditAnswer.NoAnswer), ctrl.sends.value["cut"])
            assertTrue(fake.batches.isEmpty())
            assertNull(ctrl.localEdits.value[bakery.osm])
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
            val ctrl = controller(fake, outbox) { ready.await() }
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
}
