package to.pubky.maps

import kotlinx.coroutines.test.TestScope
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The phone's clock for a test: it shows [now] and moves only when the test moves it, forward or back
 * (`clock.now += 6.minutes`, `clock.millis -= 60_000`).
 */
internal class TestClock(
    var now: Instant = Instant.fromEpochMilliseconds(START),
) : Clock {
    constructor(millis: Long) : this(Instant.fromEpochMilliseconds(millis))

    /** [now] in milliseconds since 1970. */
    var millis: Long
        get() = now.toEpochMilliseconds()
        set(value) {
            now = Instant.fromEpochMilliseconds(value)
        }

    override fun now(): Instant = now

    companion object {
        /** Where a [TestClock] starts unless told otherwise: 2027-01-15 08:00 UTC. */
        const val START: Long = 1_800_000_000_000L
    }
}

/** A clock that runs with this test's virtual time, from [start] milliseconds since 1970. */
internal fun TestScope.schedulerClock(start: Long = TestClock.START): Clock =
    object : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(start + testScheduler.currentTime)
    }
