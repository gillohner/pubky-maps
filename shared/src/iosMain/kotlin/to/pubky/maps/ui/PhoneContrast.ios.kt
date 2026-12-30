package to.pubky.maps.ui

import androidx.compose.runtime.Composable
import platform.UIKit.UIAccessibilityDarkerSystemColorsEnabled

@Composable
actual fun rememberPhoneHighContrast(): Boolean = UIAccessibilityDarkerSystemColorsEnabled()
