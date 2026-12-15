package to.pubky.maps.map

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class MapRetryTest {
    /**
     * The map as [retryUnavailableMap] sees it; each retry is noted at its virtual time. A retry
     * draws the map when it [answers]; else the map stays failed, or with [loadMs] it reports the
     * list loading again and fails that long after.
     */
    private class FakeMap {
        val unavailable = MutableStateFlow(false)
        val connected = MutableStateFlow(true)
        val started = MutableStateFlow(true)
        var answers = false
        var loadMs = 0L
        val retries = mutableListOf<Long>()
    }

    private fun TestScope.follow(map: FakeMap) {
        backgroundScope.launch {
            retryUnavailableMap(map.unavailable, map.connected, map.started) {
                map.retries += currentTime
                if (map.answers) {
                    map.unavailable.value = false
                } else if (map.loadMs > 0) {
                    map.unavailable.value = false
                    backgroundScope.launch {
                        delay(map.loadMs)
                        map.unavailable.value = true
                    }
                }
            }
        }
        runCurrent()
    }

    @Test
    fun theWaitsAreShortFirstThenOnceAMinute() {
        assertEquals(listOf(2_000L, 5_000L, 15_000L, 30_000L, 60_000L, 60_000L), (0..5).map(MapRetry::delayMs))
    }

    @Test
    fun aMapWhoseEveryStyleFailedTriesAgainByItselfAfterEachWait() =
        runTest {
            val map = FakeMap()
            follow(map)

            map.unavailable.value = true
            advanceTimeBy(2_000L + 5_000L + 15_000L + 30_000L + 60_000L + 60_000L + 1)

            assertEquals(listOf(2_000L, 7_000L, 22_000L, 52_000L, 112_000L, 172_000L), map.retries)
        }

    @Test
    fun aMapThatDrewTriesNothingMore() =
        runTest {
            val map = FakeMap()
            follow(map)

            map.unavailable.value = true
            map.answers = true
            advanceTimeBy(10 * 60_000L)

            assertEquals(listOf(2_000L), map.retries)
        }

    @Test
    fun aMapThatLoadsTriesNothing() =
        runTest {
            val map = FakeMap()
            follow(map)

            advanceTimeBy(10 * 60_000L)

            assertEquals(emptyList(), map.retries)
        }

    @Test
    fun withoutAConnectionNothingIsTriedAndItsReturnTriesAfterTheFirstWait() =
        runTest {
            val map = FakeMap()
            follow(map)
            map.unavailable.value = true
            advanceTimeBy(2_000L + 5_000L + 1) // two tries, the next waits 15 s
            map.connected.value = false
            runCurrent()

            advanceTimeBy(10 * 60_000L)
            assertEquals(listOf(2_000L, 7_000L), map.retries)

            val back = currentTime
            map.connected.value = true
            advanceTimeBy(2_000L + 1)
            assertEquals(listOf(2_000L, 7_000L, back + 2_000L), map.retries)
        }

    @Test
    fun inTheBackgroundNothingIsTriedAndBackOnScreenItTriesAfterTheFirstWait() =
        runTest {
            val map = FakeMap()
            follow(map)
            map.unavailable.value = true
            advanceTimeBy(2_000L + 5_000L + 15_000L + 1) // three tries, the next waits 30 s
            map.started.value = false
            runCurrent()

            advanceTimeBy(10 * 60_000L)
            assertEquals(listOf(2_000L, 7_000L, 22_000L), map.retries)

            val back = currentTime
            map.started.value = true
            advanceTimeBy(2_000L + 1)
            assertEquals(listOf(2_000L, 7_000L, 22_000L, back + 2_000L), map.retries)
        }

    @Test
    fun aTapOnRetryThatFailsAgainWaitsTheNextWaitNotTheFirst() =
        runTest {
            val map = FakeMap()
            follow(map)
            map.unavailable.value = true
            advanceTimeBy(2_000L + 1) // one try, the next waits 5 s

            // The user's Retry fails again 1 s later: the wait starts over from then, not at 2 s.
            advanceTimeBy(1_000L)
            map.unavailable.value = false
            runCurrent()
            map.unavailable.value = true
            val tapped = currentTime
            advanceTimeBy(5_000L + 1)

            assertEquals(listOf(2_000L, tapped + 5_000L), map.retries)
        }

    @Test
    fun aRetryThatLoadsAndFailsAgainCountsAsATry() =
        runTest {
            val map = FakeMap()
            map.loadMs = 100L
            follow(map)

            map.unavailable.value = true
            advanceTimeBy(2_000L + 100L + 5_000L + 100L + 15_000L + 1)

            assertEquals(listOf(2_000L, 7_100L, 22_200L), map.retries)
        }
}
