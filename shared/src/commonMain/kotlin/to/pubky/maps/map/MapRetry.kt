package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import to.pubky.maps.config.ServerEntry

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
 * Holds the map's position in [sources] ([StyleFallback]) and whether an automatic retry of the list
 * is running under "The map could not load".
 */
@Stable
class MapStyleRetry internal constructor(
    private val sources: List<ServerEntry>,
    indexState: MutableIntState,
    autoTryingState: MutableState<Boolean>,
) {
    private var index by indexState
    private var autoTrying by autoTryingState

    val fallback: StyleFallback get() = StyleFallback(sources, index)
    val current: ServerEntry? get() = fallback.current
    val allFailed: Boolean get() = fallback.allFailed
    val unavailable: Boolean get() = fallback.allFailed || autoTrying

    /** Moves past [styleUrl] in [sources] when that style failed to load. */
    fun onStyleFailed(styleUrl: String) {
        index = StyleFallback(sources, index).failed(styleUrl).index
    }

    /** Clears the automatic-retry hold on the unavailable notice once a style loaded. */
    fun onStyleReady() {
        autoTrying = false
    }

    internal fun retryAutomatically() {
        autoTrying = true
        index = StyleFallback(sources, index).retry().index
    }

    /** Starts again from the first style after the user tapped Retry. */
    fun retryNow() {
        autoTrying = false
        index = StyleFallback(sources, index).retry().index
    }
}

/**
 * Remembers the map's [StyleFallback] position and automatic retry state across Settings and
 * rotation, and runs [retryUnavailableMap] while the map is on screen and the phone has a
 * connection.
 */
@Composable
fun rememberMapStyleRetry(
    sources: List<ServerEntry>,
    connected: Boolean,
): MapStyleRetry {
    // Saved, so a trip to Settings does not start again from a style that already failed.
    val index = rememberSaveable(sources) { mutableIntStateOf(0) }
    // An automatic try of the list runs under "The map could not load" until a style loads: the
    // blank map keeps saying why, and Retry stays where the user's finger may be.
    val autoTrying = rememberSaveable(sources) { mutableStateOf(false) }
    val state = remember(sources, index, autoTrying) { MapStyleRetry(sources, index, autoTrying) }
    val connectedNow by rememberUpdatedState(connected)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(sources, lifecycle) {
        retryUnavailableMap(
            unavailable = snapshotFlow { state.allFailed },
            connected = snapshotFlow { connectedNow },
            started = lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) },
            retry = state::retryAutomatically,
        )
    }
    return state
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
