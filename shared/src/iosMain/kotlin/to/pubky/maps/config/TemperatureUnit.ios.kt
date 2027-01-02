package to.pubky.maps.config

import androidx.compose.runtime.Composable
import platform.Foundation.NSLocale
import platform.Foundation.NSLocaleCountryCode
import platform.Foundation.autoupdatingCurrentLocale

@Composable
actual fun rememberPhoneTemperatureUnit(): TemperatureUnit =
    temperatureUnitForRegion(NSLocale.autoupdatingCurrentLocale.objectForKey(NSLocaleCountryCode) as? String)
