package to.pubky.maps.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * Whether the phone asks apps for more contrast: on Android its contrast setting above Standard
 * (Android 14+) or high contrast text (Android 16+), kept up to date while composed and when the
 * screen resumes; on iOS Increase Contrast, kept up to date while composed and when the screen
 * resumes. The app then draws its higher-contrast colours ([appColorScheme]).
 */
@Composable
expect fun rememberPhoneHighContrast(): Boolean

/**
 * Tracks a platform high-contrast setting across composition lifetime using [observeHighContrast]
 * and refreshes it on [Lifecycle.Event.ON_RESUME] in case a change happened while paused.
 */
@Composable
fun rememberObservedHighContrast(
    key: Any?,
    readHighContrast: () -> Boolean,
    observeHighContrast: (onChange: () -> Unit) -> () -> Unit,
): Boolean {
    val currentRead by rememberUpdatedState(readHighContrast)
    var high by remember(key) { mutableStateOf(readHighContrast()) }
    DisposableEffect(key) {
        val update = { high = currentRead() }
        val unregister = observeHighContrast(update)
        // A change made while the observers were not yet registered.
        update()
        onDispose(unregister)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { high = currentRead() }
    return high
}
