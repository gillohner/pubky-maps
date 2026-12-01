package to.pubky.maps.map

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The clock of the place page and the search results: [now] at once, then again as each minute of the
 * clock begins. A departure's "in 2 min" then counts the minutes between the times shown (at 14:05, the
 * 14:07 tram leaves in 2 min), and "Open · Closes 18:00" turns to closed as 18:00 begins, whenever
 * the page was opened. A read that lands just before the
 * minute (the wait and the wall clock drift apart) is told, then the clock is read again as the
 * minute begins, so no minute is skipped.
 */
internal fun minuteClock(now: () -> Instant = { Clock.System.now() }): Flow<Instant> =
    flow {
        while (true) {
            val instant = now()
            emit(instant)
            delay(MINUTE_MS - instant.toEpochMilliseconds().mod(MINUTE_MS))
        }
    }

private const val MINUTE_MS = 60_000L
