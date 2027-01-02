package to.pubky.maps.config

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class AndroidTemperatureUnitTest {
    @Test
    fun followsAndroid14sTemperaturePreferenceElseTheRegion() {
        assertEquals(TemperatureUnit.Fahrenheit, temperatureUnitForLocale(Locale.US))
        assertEquals(TemperatureUnit.Fahrenheit, temperatureUnitForLocale(Locale.forLanguageTag("es-US")))
        assertEquals(TemperatureUnit.Celsius, temperatureUnitForLocale(Locale.UK))
        assertEquals(TemperatureUnit.Celsius, temperatureUnitForLocale(Locale.forLanguageTag("de-CH")))
        assertEquals(TemperatureUnit.Celsius, temperatureUnitForLocale(Locale.JAPAN))
        // Regional preferences' Temperature setting, as Android 14 writes it into the locale.
        assertEquals(TemperatureUnit.Fahrenheit, temperatureUnitForLocale(Locale.forLanguageTag("en-DE-u-mu-fahrenhe")))
        assertEquals(TemperatureUnit.Celsius, temperatureUnitForLocale(Locale.forLanguageTag("en-US-u-mu-celsius")))
        assertEquals(TemperatureUnit.Celsius, temperatureUnitForLocale(Locale.forLanguageTag("en-US-u-mu-kelvin")))
    }
}
