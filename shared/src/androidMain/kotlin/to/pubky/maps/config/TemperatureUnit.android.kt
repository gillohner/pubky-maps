package to.pubky.maps.config

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import java.util.Locale

@Composable
actual fun rememberPhoneTemperatureUnit(): TemperatureUnit {
    val locales = LocalConfiguration.current.locales
    val locale = if (locales.isEmpty) Locale.getDefault() else locales[0]
    return remember(locale) { temperatureUnitForLocale(locale) }
}

/**
 * The temperature unit [locale] asks for: Android 14's Regional preferences put the user's choice in the
 * locale's `mu` extension (`en-DE-u-mu-fahrenhe`); without one, the region's usual unit.
 */
internal fun temperatureUnitForLocale(locale: Locale): TemperatureUnit =
    when (locale.getUnicodeLocaleType("mu")?.lowercase()) {
        "fahrenhe" -> TemperatureUnit.Fahrenheit

        // Kelvin is no weather unit the sheet shows; it is the metric side.
        "celsius", "kelvin" -> TemperatureUnit.Celsius

        else -> temperatureUnitForRegion(locale.country)
    }
