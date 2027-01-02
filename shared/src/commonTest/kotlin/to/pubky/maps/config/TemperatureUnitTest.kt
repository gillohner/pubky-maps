package to.pubky.maps.config

import kotlin.test.Test
import kotlin.test.assertEquals

class TemperatureUnitTest {
    @Test
    fun theUsAndItsTerritoriesAndCldrsFahrenheitRegionsUseFahrenheitTheRestCelsius() {
        for (region in listOf("US", "us", "PR", "GU", "VI", "BS", "BZ", "KY", "PW")) {
            assertEquals(TemperatureUnit.Fahrenheit, temperatureUnitForRegion(region), region)
        }
        for (region in listOf("GB", "CH", "DE", "CA", "BR", "KE", "AE", "TH", "JP", "AU", "LR", "")) {
            assertEquals(TemperatureUnit.Celsius, temperatureUnitForRegion(region), region)
        }
        assertEquals(TemperatureUnit.Celsius, temperatureUnitForRegion(null))
    }

    @Test
    fun temperaturesRoundToAWholeDegreeHeldToTheirUnit() {
        assertEquals("14\u00A0°C", formatTemperatureIn(14.0, TemperatureUnit.Celsius))
        assertEquals("57\u00A0°F", formatTemperatureIn(14.0, TemperatureUnit.Fahrenheit))
        assertEquals("32\u00A0°F", formatTemperatureIn(0.0, TemperatureUnit.Fahrenheit))
        assertEquals("-4\u00A0°F", formatTemperatureIn(-20.0, TemperatureUnit.Fahrenheit))
        assertEquals("0\u00A0°C", formatTemperatureIn(-0.4, TemperatureUnit.Celsius))
    }

    @Test
    fun rainIsInInchesOnlyWithMilesAndFeet() {
        assertEquals("42\u00A0mm", formatRainIn(42.0, DistanceUnit.Kilometres))
        assertEquals("42\u00A0mm", formatRainIn(42.0, DistanceUnit.MilesYards))
        assertEquals("1.7\u00A0in", formatRainIn(42.0, DistanceUnit.MilesFeet))
        assertEquals("0.6\u00A0in", formatRainIn(14.0, DistanceUnit.MilesFeet))
        assertEquals("1.0\u00A0in", formatRainIn(25.4, DistanceUnit.MilesFeet))
        assertEquals("0.0\u00A0in", formatRainIn(1.0, DistanceUnit.MilesFeet))
        assertEquals("0\u00A0mm", formatRainIn(0.0, DistanceUnit.Kilometres))
    }
}
