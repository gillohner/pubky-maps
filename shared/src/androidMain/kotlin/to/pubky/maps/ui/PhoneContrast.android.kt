package to.pubky.maps.ui

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityManager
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
    val uiMode = context.getSystemService(UiModeManager::class.java)
    val accessibility = context.getSystemService(AccessibilityManager::class.java)
    val contrastListener =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && uiMode != null) {
            UiModeManager.ContrastChangeListener { onChange() }.also {
                uiMode.addContrastChangeListener(context.mainExecutor, it)
            }
        } else {
            null
        }
    val textListener =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && accessibility != null) {
            AccessibilityManager
                .HighContrastTextStateChangeListener { onChange() }
                .also { accessibility.addHighContrastTextStateChangeListener(context.mainExecutor, it) }
        } else {
            null
        }
    return {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && contrastListener != null) {
            uiMode?.removeContrastChangeListener(contrastListener)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && textListener != null) {
            accessibility?.removeHighContrastTextStateChangeListener(textListener)
        }
    }
}

private fun phoneAsksForHighContrast(context: Context): Boolean {
    val contrast =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.getSystemService(UiModeManager::class.java)?.contrast ?: 0f
        } else {
            0f
        }
    val highText =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            context.getSystemService(AccessibilityManager::class.java)?.isHighContrastTextEnabled == true
    return asksForHighContrast(contrast, highText)
}

/**
 * The phone's [contrast] (-1 to 1: Standard is 0, Medium 0.5, High 1) above Standard, or high
 * contrast text ([highContrastText]): one higher-contrast set serves both Medium and High.
 */
internal fun asksForHighContrast(
    contrast: Float,
    highContrastText: Boolean,
): Boolean = highContrastText || contrast > 0f
