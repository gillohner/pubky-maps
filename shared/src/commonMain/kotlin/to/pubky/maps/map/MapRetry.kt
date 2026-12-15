package to.pubky.maps.map

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * How long the map waits before it starts its style list again by itself after every style failed:
 * short at first, as a phone that just got a signal answers within seconds, then once a minute.
 */
internal object MapRetry {
    val delaysMs: List<Long> = listOf(2_000L, 5_000L, 15_000L, 30_000L, 60_000L)

    /** The wait before try number [attempt] (from 0); the last wait repeats. */
    fun delayMs(attempt: Int): Long = delaysMs[attempt.coerceIn(0, delaysMs.lastIndex)]
}

/**
 * Starts the map's style list again ([retry]) while every style failed ([unavailable]), the phone
 * has a connection ([connected]) and the map is on screen ([started]), after the waits of
 * [MapRetry]. A map opened before the phone had a signal, or while every style server was down,
 * then draws once one answers, without a tap on Retry.
 *
 * Without a connection or with the map off screen (another page, the app in the background) nothing
 * is tried, and the next try after the connection or the map comes back waits the first, short wait.
 * Never returns; cancel it with the map.
 */
internal suspend fun retryUnavailableMap(
    unavailable: Flow<Boolean>,
    connected: Flow<Boolean>,
    started: Flow<Boolean>,
    retry: () -> Unit,
) {
    var attempt = 0
    combine(unavailable, connected, started, ::Triple)
        .distinctUntilChanged()
        .collectLatest { (failed, online, onScreen) ->
            if (!online || !onScreen) {
                attempt = 0
                return@collectLatest
            }
            // Until the map has a style again: a retry that fails before the map reported it
            // loading (the same state twice) still counts as a try, and the next wait follows.
            while (failed) {
                delay(MapRetry.delayMs(attempt))
                attempt++
                retry()
            }
        }
}
