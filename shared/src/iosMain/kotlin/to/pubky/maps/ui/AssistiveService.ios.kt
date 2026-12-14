package to.pubky.maps.ui

import androidx.compose.runtime.Composable
import platform.UIKit.UIAccessibilityIsSwitchControlRunning
import platform.UIKit.UIAccessibilityIsVoiceOverRunning

/** VoiceOver or Switch Control, as the screen is made. */
@Composable
actual fun rememberAssistiveService(): Boolean = UIAccessibilityIsVoiceOverRunning() || UIAccessibilityIsSwitchControlRunning()
