package to.pubky.maps.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * Touch exploration, or an enabled accessibility service that can perform gestures. Followed as it
 * changes: touch exploration and accessibility as a whole going on or off, from Android 13 also any
 * change of the enabled services (Switch Access switched on beside a password manager's service),
 * and read again whenever the screen comes back, as those services are switched in Android's
 * settings.
 */
@Composable
actual fun rememberAssistiveService(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) } ?: return false
    var on by remember(manager) { mutableStateOf(manager.assistiveServiceOn()) }
    DisposableEffect(manager) {
        val touch = AccessibilityManager.TouchExplorationStateChangeListener { on = manager.assistiveServiceOn() }
        val state = AccessibilityManager.AccessibilityStateChangeListener { on = manager.assistiveServiceOn() }
        manager.addTouchExplorationStateChangeListener(touch)
        manager.addAccessibilityStateChangeListener(state)
        val unregisterServices =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Api33AccessibilityServices.register(manager) { on = it.assistiveServiceOn() }
            } else {
                null
            }
        on = manager.assistiveServiceOn()
        onDispose {
            manager.removeTouchExplorationStateChangeListener(touch)
            manager.removeAccessibilityStateChangeListener(state)
            unregisterServices?.invoke()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { on = manager.assistiveServiceOn() }
    return on
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object Api33AccessibilityServices {
    fun register(
        manager: AccessibilityManager,
        onChange: (AccessibilityManager) -> Unit,
    ): () -> Unit {
        val listener = AccessibilityManager.AccessibilityServicesStateChangeListener { onChange(it) }
        manager.addAccessibilityServicesStateChangeListener(listener)
        return { manager.removeAccessibilityServicesStateChangeListener(listener) }
    }
}

/** Whether touch exploration is on or an enabled service can perform gestures for the user. */
fun AccessibilityManager.assistiveServiceOn(): Boolean {
    if (!isEnabled) return false
    if (isTouchExplorationEnabled) return true
    return getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { service ->
        service.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0
    }
}
