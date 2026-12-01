package to.pubky.maps.map

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class MinuteClockTest {
    /** 2026-12-01 14:04:35.500 UTC. */
    private val opened = 1_796_133_875_500L

    private fun TestScope.clock(start: Long): () -> Instant = { Instant.fromEpochMilliseconds(start + currentTime) }

    @Test
    fun ticksWhenEachMinuteOfTheClockBegins() =
        runTest {
            val ticks = minuteClock(clock(opened)).take(4).toList().map { it.toEpochMilliseconds() }

            // Opened at 14:04:35.5: now, then 14:05:00, 14:06:00 and 14:07:00, not 14:05:35.5 and on.
            assertEquals(listOf(opened, opened + 24_500, opened + 84_500, opened + 144_500), ticks)
            ticks.drop(1).forEach { assertEquals(0L, it % 60_000) }
        }

    @Test
    fun aPageOpenedOnTheMinuteWaitsTheWholeMinute() =
        runTest {
            val minute = opened - 35_500
            val ticks = minuteClock(clock(minute)).take(3).toList().map { it.toEpochMilliseconds() }

            assertEquals(listOf(minute, minute + 60_000, minute + 120_000), ticks)
        }

    @Test
    fun aReadJustBeforeTheMinuteIsToldAgainOnceTheMinuteBegins() =
        runTest {
            // Once, the wall clock lags the wait by 3 ms: the 14:05 read says 14:04:59.997.
            var lagged = false
            val ticks =
                minuteClock {
                    val read = opened + currentTime
                    Instant.fromEpochMilliseconds(
                        if (!lagged && currentTime == 24_500L) {
                            lagged = true
                            read - 3
                        } else {
                            read
                        },
                    )
                }.take(4).toList().map { it.toEpochMilliseconds() }

            assertEquals(listOf(opened, opened + 24_497, opened + 24_503, opened + 84_500), ticks)
        }
}
