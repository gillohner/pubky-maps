package to.pubky.maps.ui

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

@Composable
actual fun rememberPhoneHighContrast(): Boolean {
    val context = LocalContext.current.applicationContext
    return rememberObservedHighContrast(
        key = context,
        readHighContrast = { phoneAsksForHighContrast(context) },
        observeHighContrast = { onChange -> registerContrastListeners(context, onChange) },
    )
}

private fun registerContrastListeners(
    context: Context,
    onChange: () -> Unit,
): () -> Unit {
    val unregisterContrast =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.getSystemService(UiModeManager::class.java)?.let { uiMode ->
                Api34Contrast.register(context, uiMode, onChange)
            }
        } else {
            null
        }
    val unregisterText =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            context.getSystemService(AccessibilityManager::class.java)?.let { accessibility ->
                Api36HighContrastText.register(context, accessibility, onChange)
            }
        } else {
            null
        }
    return {
        unregisterContrast?.invoke()
        unregisterText?.invoke()
    }
}

private fun phoneAsksForHighContrast(context: Context): Boolean {
    val contrast =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Api34Contrast.contrast(context)
        } else {
            0f
        }
    val highText =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            Api36HighContrastText.isEnabled(context)
    return asksForHighContrast(contrast, highText)
}

// Keep API-gated listener types inside @RequiresApi helpers so R8 lambda merging never hoists a
// check-cast onto an interface missing on older Android versions.
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private object Api34Contrast {
    fun contrast(context: Context): Float = context.getSystemService(UiModeManager::class.java)?.contrast ?: 0f

    fun register(
        context: Context,
        uiMode: UiModeManager,
        onChange: () -> Unit,
    ): () -> Unit {
        val listener = UiModeManager.ContrastChangeListener { onChange() }
        uiMode.addContrastChangeListener(context.mainExecutor, listener)
        return { uiMode.removeContrastChangeListener(listener) }
    }
}

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
private object Api36HighContrastText {
    fun isEnabled(context: Context): Boolean = context.getSystemService(AccessibilityManager::class.java)?.isHighContrastTextEnabled == true

    fun register(
        context: Context,
        accessibility: AccessibilityManager,
        onChange: () -> Unit,
    ): () -> Unit {
        val listener = AccessibilityManager.HighContrastTextStateChangeListener { onChange() }
        accessibility.addHighContrastTextStateChangeListener(context.mainExecutor, listener)
        return { accessibility.removeHighContrastTextStateChangeListener(listener) }
    }
}

/**
 * The phone's [contrast] (-1 to 1: Standard is 0, Medium 0.5, High 1) above Standard, or high
 * contrast text ([highContrastText]): one higher-contrast set serves both Medium and High.
 */
internal fun asksForHighContrast(
    contrast: Float,
    highContrastText: Boolean,
): Boolean = highContrastText || contrast > 0f
