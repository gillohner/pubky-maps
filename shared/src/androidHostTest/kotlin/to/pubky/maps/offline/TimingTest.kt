package to.pubky.maps.offline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class TimingTest {
    @Test
    fun eachOfTheTwoGoesFirstInHalfOfTheCountedRounds() {
        val calls = mutableListOf<Char>()
        fastestOfEach({ calls += 'a' }, { calls += 'b' })
        val rounds = calls.chunked(2)
        assertEquals(13, rounds.size, "13 rounds (3 not counted, 10 counted), each calling both blocks once: $calls")
        assertTrue(rounds.all { it.toSet() == setOf('a', 'b') }, "a round that did not run both once: $calls")
        val counted = rounds.drop(3)
        assertEquals(5, counted.count { it.first() == 'a' }, "a went first in the counted rounds ${counted.map { it.first() }}")
        assertEquals(5, counted.count { it.first() == 'b' }, "b went first in the counted rounds ${counted.map { it.first() }}")
    }

    @Test
    fun eachTimeIsTheFastestRunOfItsOwnBlock() {
        val (slow, fast) = fastestOfEach({ Thread.sleep(20) }, {})
        assertTrue(slow >= 20.milliseconds, "the sleeping block's fastest run took $slow")
        assertTrue(fast < 20.milliseconds, "the empty block's fastest run took $fast")
    }
}
