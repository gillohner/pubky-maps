package to.pubky.maps.config

import androidx.compose.runtime.Composable
import kotlin.math.roundToInt

/** How temperatures are shown (the Foraging sheet's weather): the phone's temperature preference. */
enum class TemperatureUnit(
    val symbol: String,
) {
    Celsius("°C"),
    Fahrenheit("°F"),
}

/**
 * Regions whose weather is in Fahrenheit: CLDR's temperature preference for weather (`BS BZ KY PR PW US`)
 * and the other US territories, which follow the US National Weather Service.
 */
private val REGIONS_USING_FAHRENHEIT = setOf("US", "AS", "GU", "MP", "PR", "UM", "VI", "BS", "BZ", "KY", "PW")

/** Fallback [TemperatureUnit] for an ISO 3166-1 alpha-2 [region] when the phone names no preference. */
fun temperatureUnitForRegion(region: String?): TemperatureUnit =
    if (region?.uppercase() in REGIONS_USING_FAHRENHEIT) TemperatureUnit.Fahrenheit else TemperatureUnit.Celsius

/** The phone's temperature preference (Android 14 Regional preferences, else its region), reacting to locale changes. */
@Composable
expect fun rememberPhoneTemperatureUnit(): TemperatureUnit

/** [celsius] in [unit], rounded to a whole degree and held to its unit by a no-break space: `"14 °C"`, `"57 °F"`. */
fun formatTemperatureIn(
    celsius: Double,
    unit: TemperatureUnit,
): String {
    val degrees = if (unit == TemperatureUnit.Fahrenheit) celsius * 9 / 5 + 32 else celsius
    return "${degrees.roundToInt()}\u00A0${unit.symbol}"
}

private const val MILLIMETERS_PER_INCH = 25.4

/**
 * [millimeters] of rain in the length unit of [distance], held to its unit by a no-break space: whole
 * millimetres (`"42 mm"`) for kilometres and for miles with yards (the UK gives rain in millimetres),
 * inches to a tenth (`"1.7 in"`, `"0.0 in"` for none) for miles with feet, as US weather does.
 */
fun formatRainIn(
    millimeters: Double,
    distance: DistanceUnit,
): String {
    if (distance != DistanceUnit.MilesFeet) return "${millimeters.roundToInt()}\u00A0mm"
    val tenths = (millimeters / MILLIMETERS_PER_INCH * 10).roundToInt()
    return "${tenths / 10}.${tenths % 10}\u00A0in"
}
