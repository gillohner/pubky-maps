package to.pubky.maps.tracks

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@OptIn(ExperimentalCoroutinesApi::class)
class ShareCooldownTest {
    @Test
    fun runNowIgnoresRepeatedTapsUntilCooldownEnds() =
        runTest {
            val cooldown = ShareCooldown(this, cooldownMs = 1_000L)
            var count = 0

            cooldown.runNow {
                count++
                true
            }
            cooldown.runNow {
                count++
                true
            }
            advanceTimeBy(999)
            runCurrent()
            cooldown.runNow {
                count++
                true
            }
            assertEquals(1, count)

            advanceTimeBy(1)
            runCurrent()
            cooldown.runNow {
                count++
                true
            }
            assertEquals(2, count)
            advanceTimeBy(1_000)
            runCurrent()
        }

    @Test
    fun runNowClearsImmediatelyWhenNothingWasSharedOrOnThrow() =
        runTest {
            val cooldown = ShareCooldown(this, cooldownMs = 1_000L)
            var count = 0

            cooldown.runNow { false }
            assertFailsWith<IllegalStateException> {
                cooldown.runNow { error("boom") }
            }
            cooldown.runNow {
                count++
                true
            }
            assertEquals(1, count)
            advanceTimeBy(1_000)
            runCurrent()
        }

    @Test
    fun launchClearsImmediatelyOnCancellation() =
        runTest {
            val cooldown = ShareCooldown(this, cooldownMs = 1_000L)
            var count = 0

            cooldown.launch {
                throw CancellationException("cancelled")
            }
            runCurrent()

            cooldown.launch {
                count++
                true
            }
            runCurrent()
            assertEquals(1, count)
            advanceTimeBy(1_000)
            runCurrent()
        }

    @Test
    fun launchIgnoresTapsWhileRunningAndDuringCooldown() =
        runTest {
            val cooldown = ShareCooldown(this, cooldownMs = 1_000L)
            val gate = CompletableDeferred<Unit>()
            var started = 0
            var shared = 0

            cooldown.launch {
                started++
                gate.await()
                shared++
                true
            }
            runCurrent()
            assertEquals(1, started)
            assertEquals(0, shared)

            // Ignored while writing.
            cooldown.launch {
                started++
                true
            }
            assertEquals(1, started)

            gate.complete(Unit)
            runCurrent()
            assertEquals(1, shared)

            // Still ignored for 1 s after sharing.
            advanceTimeBy(999)
            runCurrent()
            cooldown.launch {
                started++
                true
            }
            assertEquals(1, started)

            advanceTimeBy(1)
            runCurrent()
            cooldown.launch {
                started++
                false
            }
            runCurrent()
            assertEquals(2, started)

            // Returning false skips the cooldown.
            cooldown.launch {
                started++
                false
            }
            runCurrent()
            assertEquals(3, started)
        }
}
