package to.pubky.maps.ui

import androidx.compose.runtime.Composable

/**
 * Whether the phone asks apps for more contrast: on Android its contrast setting above Standard
 * (Android 14+) or high contrast text (Android 16+), kept up to date while composed; on iOS Increase
 * Contrast, read as the theme composes. The app then draws its higher-contrast colours ([appColorScheme]).
 */
@Composable
expect fun rememberPhoneHighContrast(): Boolean
