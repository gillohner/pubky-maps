package to.pubky.maps.config

import android.icu.util.LocaleData
import android.icu.util.ULocale
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import java.util.Locale

actual fun phoneDistanceUnit(): DistanceUnit = distanceUnitForLocale(Locale.getDefault())

@Composable
actual fun rememberPhoneDistanceUnit(): DistanceUnit {
    val locales = LocalConfiguration.current.locales
    val locale = if (locales.isEmpty) Locale.getDefault() else locales[0]
    return remember(locale) { distanceUnitForLocale(locale) }
}

internal fun distanceUnitForLocale(locale: Locale): DistanceUnit {
    when (locale.getUnicodeLocaleType("ms")?.lowercase()) {
        "ussystem" -> return DistanceUnit.MilesFeet
        "uksystem" -> return DistanceUnit.MilesYards
        "metric" -> return DistanceUnit.Kilometres
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val system = LocaleData.getMeasurementSystem(ULocale.forLocale(locale))
        when (system) {
            LocaleData.MeasurementSystem.SI -> return DistanceUnit.Kilometres
            LocaleData.MeasurementSystem.US -> return DistanceUnit.MilesFeet
            LocaleData.MeasurementSystem.UK -> return DistanceUnit.MilesYards
        }
    }
    return distanceUnitForRegion(locale.country)
}
