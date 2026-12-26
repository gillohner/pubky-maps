package to.pubky.maps.config

import androidx.compose.runtime.Composable
import platform.Foundation.NSLocale
import platform.Foundation.NSLocaleCountryCode
import platform.Foundation.NSLocaleMeasurementSystem
import platform.Foundation.autoupdatingCurrentLocale

actual fun phoneDistanceUnit(): DistanceUnit = currentIosDistanceUnit()

@Composable
actual fun rememberPhoneDistanceUnit(): DistanceUnit = currentIosDistanceUnit()

private fun currentIosDistanceUnit(): DistanceUnit {
    val locale = NSLocale.autoupdatingCurrentLocale
    val system = locale.objectForKey(NSLocaleMeasurementSystem) as? String
    return when (system) {
        "Metric" -> DistanceUnit.Kilometres
        "U.S." -> DistanceUnit.MilesFeet
        "U.K." -> DistanceUnit.MilesYards
        else -> distanceUnitForRegion(locale.objectForKey(NSLocaleCountryCode) as? String)
    }
}
