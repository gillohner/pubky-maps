package to.pubky.maps.offline

import kotlin.time.Duration
import kotlin.time.measureTime

/**
 * The fastest of 10 runs of [block], after 3 runs that are not counted.
 *
 * A time bound in a host test is about the code's cost, not the machine's: on a shared CI runner a
 * single run can wait for the CPU, a garbage collection or the JIT (new code runs interpreted at
 * first), so one measurement fails now and then on code that is fast. Code that is slow (a query
 * that misses its index) is slow in every run, so the fastest run still fails its bound.
 */
internal fun fastestOf(block: () -> Unit): Duration {
    repeat(WARM_UP_ROUNDS) { block() }
    return (1..COUNTED_ROUNDS).minOf { measureTime(block) }
}

/**
 * The fastest run of each of [a] and [b], as [fastestOf] takes it, with the two run in turns so that
 * both see the same state of the machine (a compiled path, a busy CPU) when their times are compared.
 * Which of the two goes first changes every round: the one that runs right after the other can find
 * caches the other just warmed (the CPU's, the JVM's, and the file's pages when both read one file).
 */
internal fun fastestOfEach(
    a: () -> Unit,
    b: () -> Unit,
): Pair<Duration, Duration> {
    val rounds =
        (0 until WARM_UP_ROUNDS + COUNTED_ROUNDS).map { round ->
            if (round % 2 == 0) {
                val timeA = measureTime(a)
                timeA to measureTime(b)
            } else {
                val timeB = measureTime(b)
                measureTime(a) to timeB
            }
        }
    val counted = rounds.drop(WARM_UP_ROUNDS)
    return counted.minOf { it.first } to counted.minOf { it.second }
}

private const val WARM_UP_ROUNDS = 3
private const val COUNTED_ROUNDS = 10
