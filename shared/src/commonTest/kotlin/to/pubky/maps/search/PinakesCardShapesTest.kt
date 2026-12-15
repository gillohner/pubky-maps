package to.pubky.maps.search

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PinakesCardShapesTest {
    private val ours = "https://ours.test"
    private val newer = "https://newer.test"
    private val down = "https://down.test"
    private val old = "https://old.test"

    private fun info(shape: Int) = PinakesInfoRead.Read(PinakesInfo(version = "0.$shape.0", apiShape = shape))

    @Test
    fun aServerInAnotherCardShapeIsLeftOutAndTheOthersKeepTheirOrder() =
        runTest(StandardTestDispatcher()) {
            val shapes = PinakesCardShapes()
            val list = listOf(newer, ours, down, old)
            assertEquals(list, shapes.readable(list), "before any answer every server is used")
            val answers =
                mapOf(
                    newer to info(3),
                    ours to info(PINAKES_API_SHAPE),
                    down to PinakesInfoRead.Unreachable(status = null),
                    old to PinakesInfoRead.NotPinakes,
                )
            backgroundScope.launch { shapes.follow(MutableStateFlow(list)) { answers.getValue(it) } }
            runCurrent()

            // Only a server that said it sends another card shape is left out: one that did not answer,
            // or answered as no Pinakes at all, is still tried in its place.
            assertEquals(listOf(ours, down, old), shapes.readable(list))
            assertEquals(mapOf(newer to PinakesInfo("0.3.0", 3)), shapes.otherShapes.value)
            assertEquals(
                mapOf(
                    newer to "Not used. This Pinakes (version 0.3.0) sends places in a form Pubky Maps cannot read (card shape 3, not 2).",
                ),
                pinakesServerNotes(shapes.otherShapes.value),
            )
        }

    @Test
    fun eachServerIsAskedOnceInARunAndOneThatDidNotAnswerAgainWhenTheListChanges() =
        runTest(StandardTestDispatcher()) {
            val shapes = PinakesCardShapes()
            val list = MutableStateFlow(listOf(ours, down))
            val asked = mutableListOf<String>()
            var downAnswers: PinakesInfoRead = PinakesInfoRead.Unreachable(status = 503)
            backgroundScope.launch {
                shapes.follow(list) { server ->
                    asked += server
                    if (server == down) downAnswers else info(PINAKES_API_SHAPE)
                }
            }
            runCurrent()
            assertEquals(listOf(ours, down), asked, "both asked at start")

            // The phone came online and the user added a server: the new one and the one that did not
            // answer are asked, the one that answered is not.
            downAnswers = info(1)
            list.value = listOf(ours, down, newer)
            runCurrent()
            assertEquals(listOf(ours, down, down, newer), asked)
            assertEquals(listOf(ours, newer), shapes.readable(list.value))

            // Reordered: nothing new to ask, and the one in another shape stays out wherever it is.
            list.value = listOf(down, newer, ours)
            runCurrent()
            assertEquals(4, asked.size)
            assertEquals(listOf(newer, ours), shapes.readable(list.value))
        }

    @Test
    fun aSlowServerDoesNotHoldBackTheOthersAndIsNotAskedTwiceWhileItIsAsked() =
        runTest(StandardTestDispatcher()) {
            val shapes = PinakesCardShapes()
            val list = MutableStateFlow(listOf(down, newer))
            val slow = CompletableDeferred<PinakesInfoRead>()
            val asked = mutableListOf<String>()
            backgroundScope.launch {
                shapes.follow(list) { server ->
                    asked += server
                    when (server) {
                        down -> slow.await()
                        newer -> info(3)
                        else -> info(PINAKES_API_SHAPE)
                    }
                }
            }
            runCurrent()
            assertEquals(listOf(down, newer), asked)
            assertEquals(listOf(down), shapes.readable(list.value), "the second answered while the first is still asked")

            list.value = listOf(down, newer, ours)
            runCurrent()
            assertEquals(listOf(down, newer, ours), asked, "the one still being asked is not asked again")

            slow.complete(info(4))
            runCurrent()
            assertEquals(listOf(ours), shapes.readable(list.value))
        }

    @Test
    fun aServerTwiceInTheListIsAskedOnce() =
        runTest(StandardTestDispatcher()) {
            val shapes = PinakesCardShapes()
            val asked = mutableListOf<String>()
            backgroundScope.launch {
                shapes.follow(MutableStateFlow(listOf(ours, ours))) { server ->
                    asked += server
                    info(PINAKES_API_SHAPE)
                }
            }
            runCurrent()
            assertEquals(listOf(ours), asked)
        }

    @Test
    fun aServerRemovedAndAddedAgainIsAskedAgain() =
        runTest(StandardTestDispatcher()) {
            val shapes = PinakesCardShapes()
            val list = MutableStateFlow(listOf(newer, ours))
            var newerShape = 3
            val asked = mutableListOf<String>()
            backgroundScope.launch {
                shapes.follow(list) { server ->
                    asked += server
                    info(if (server == newer) newerShape else PINAKES_API_SHAPE)
                }
            }
            runCurrent()
            assertEquals(listOf(ours), shapes.readable(list.value))

            // Removed: no note for a server no longer on the list.
            list.value = listOf(ours)
            runCurrent()
            assertEquals(emptyMap(), shapes.otherShapes.value)

            // Its operator upgraded it and the user added it again: asked again, and used.
            newerShape = PINAKES_API_SHAPE
            list.value = listOf(newer, ours)
            runCurrent()
            assertEquals(listOf(newer, ours, newer), asked)
            assertEquals(listOf(newer, ours), shapes.readable(list.value))
        }

    @Test
    fun theListsInUseAreGivenAgainWhenAServerIsLeftOut() =
        runTest(StandardTestDispatcher()) {
            val shapes = PinakesCardShapes()
            val list = MutableStateFlow(listOf(newer, ours))
            val given = mutableListOf<List<String>>()
            backgroundScope.launch { shapes.readableAsChanged(list).collect { given += it } }
            runCurrent()
            assertEquals(listOf(listOf(newer, ours)), given)

            val answer = CompletableDeferred<PinakesInfoRead>()
            backgroundScope.launch { shapes.follow(list) { if (it == newer) answer.await() else info(PINAKES_API_SHAPE) } }
            runCurrent()
            answer.complete(info(3))
            runCurrent()
            // The names round starts over with the list it can read.
            assertEquals(listOf(newer, ours), given.first())
            assertEquals(listOf(ours), given.last())
        }

    @Test
    fun theLimitsAndReadKindsOfEachReadableServerAreKeptWhileItIsOnTheList() =
        runTest(StandardTestDispatcher()) {
            val shapes = PinakesCardShapes()
            val list = MutableStateFlow(listOf(ours, newer, down))
            val small = PinakesLimits(lookup = 100, searchPage = 50)
            val answers =
                mapOf(
                    ours to PinakesInfoRead.Read(PinakesInfo("0.2.0", PINAKES_API_SHAPE, small, resolves = setOf("web"))),
                    newer to PinakesInfoRead.Read(PinakesInfo("0.3.0", 3, PinakesLimits(lookup = 10), resolves = setOf("osm"))),
                    down to PinakesInfoRead.Unreachable(status = null),
                )
            assertEquals(null, shapes.limitsOf(ours), "nothing before its info is read")
            backgroundScope.launch { shapes.follow(list) { answers.getValue(it) } }
            runCurrent()

            assertEquals(small, shapes.limitsOf(ours))
            assertEquals(setOf("web"), shapes.resolvesOf(ours))
            // One left out is never asked, and one that did not answer gets the app's own caps and is asked to read links.
            assertEquals(null, shapes.limitsOf(newer))
            assertEquals(null, shapes.resolvesOf(newer))
            assertEquals(null, shapes.limitsOf(down))
            assertEquals(null, shapes.resolvesOf(down))

            list.value = listOf(newer)
            runCurrent()
            assertEquals(null, shapes.limitsOf(ours), "forgotten once it left the list")
            assertEquals(null, shapes.resolvesOf(ours))
        }
}
