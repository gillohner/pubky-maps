package to.pubky.maps.tracks

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long a second tap on a GPX share control is ignored while the share sheet starts. */
internal const val SHARE_COOLDOWN_MS = 1_000L

/**
 * Ignores repeated taps on a GPX share control while a file is being built or for [cooldownMs]
 * after handing a file to the share sheet, so a quick double tap does not open two share sheets.
 * Callers must invoke [runNow] and [launch] on [scope]'s single-threaded main dispatcher.
 */
internal class ShareCooldown(
    private val scope: CoroutineScope,
    private val cooldownMs: Long = SHARE_COOLDOWN_MS,
) {
    private var active = false

    /**
     * Runs [action] on the caller's thread when idle; if it returns `true` (a share started),
     * ignores further taps for [cooldownMs].
     */
    fun runNow(action: () -> Boolean) {
        if (active) return
        active = true
        val started =
            try {
                action()
            } catch (t: Throwable) {
                active = false
                throw t
            }
        if (!started) {
            active = false
            return
        }
        scope.launch {
            try {
                delay(cooldownMs)
            } finally {
                active = false
            }
        }
    }

    /**
     * Launches [action] when idle; keeps ignoring taps while [action] runs and, if it returns
     * `true` (a share started), for [cooldownMs] afterwards.
     */
    fun launch(action: suspend () -> Boolean) {
        if (active) return
        active = true
        scope.launch {
            try {
                if (action()) delay(cooldownMs)
            } finally {
                active = false
            }
        }
    }
}

/** Remembers a [ShareCooldown] tied to [key] and this composition's coroutine scope. */
@Composable
internal fun rememberShareCooldown(
    key: Any? = Unit,
    cooldownMs: Long = SHARE_COOLDOWN_MS,
): ShareCooldown {
    val scope = rememberCoroutineScope()
    return remember(scope, key, cooldownMs) { ShareCooldown(scope, cooldownMs) }
}
