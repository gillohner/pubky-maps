package to.pubky.maps.ui

import androidx.compose.runtime.Composable
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIAccessibilityDarkerSystemColorsEnabled
import platform.UIKit.UIAccessibilityDarkerSystemColorsStatusDidChangeNotification

@Composable
actual fun rememberPhoneHighContrast(): Boolean =
    rememberObservedHighContrast(
        key = Unit,
        readHighContrast = { UIAccessibilityDarkerSystemColorsEnabled() },
        observeHighContrast = ::observeIncreaseContrast,
    )

private fun observeIncreaseContrast(onChange: () -> Unit): () -> Unit {
    val center = NSNotificationCenter.defaultCenter
    val observer =
        center.addObserverForName(
            name = UIAccessibilityDarkerSystemColorsStatusDidChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { _ ->
            onChange()
        }
    return { center.removeObserver(observer) }
}
