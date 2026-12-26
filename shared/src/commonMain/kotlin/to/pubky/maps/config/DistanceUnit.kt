package to.pubky.maps.config

import androidx.compose.runtime.Composable
import kotlin.math.roundToInt

/**
 * How distances and elevations are shown across search, place pages, the scale bar, routes,
 * guidance, voice prompts, street view and tracks. [key] is how the settings file stores it and
 * never changes.
 */
enum class DistanceChoice(
    val key: String,
    val title: String,
) {
    /** Follows the phone's region: kilometres/metres, miles/feet (US) or miles/yards (UK). */
    Automatic("automatic", "Automatic"),
    Kilometres("kilometres", "Kilometres"),
    Miles("miles", "Miles"),
    ;

    /** The concrete unit system this choice uses when the phone's region defaults to [phoneUnit]. */
    fun resolve(phoneUnit: DistanceUnit): DistanceUnit =
        when (this) {
            Automatic -> phoneUnit
            Kilometres -> DistanceUnit.Kilometres
            Miles -> if (phoneUnit == DistanceUnit.MilesYards) DistanceUnit.MilesYards else DistanceUnit.MilesFeet
        }

    /** Summary shown under Settings → Distance for this choice when the phone's region is [phoneUnit]. */
    fun rowSummary(phoneUnit: DistanceUnit): String =
        when (this) {
            Automatic -> "Automatic (${phoneUnit.label})"
            Kilometres -> "Kilometres"
            Miles -> "Miles"
        }

    companion object {
        fun fromKey(key: String): DistanceChoice? = entries.firstOrNull { it.key == key }
    }
}

/** Resolved unit system used to format distances, request Valhalla routes and draw the scale bar. */
enum class DistanceUnit(
    val label: String,
) {
    Kilometres("Kilometres"),
    MilesFeet("Miles, feet"),
    MilesYards("Miles, yards"),
    ;

    /** Valhalla `/route` `units` parameter value. */
    val valhallaUnit: String
        get() = if (this == Kilometres) "kilometers" else "miles"

    /** Metres per length unit returned by Valhalla when [valhallaUnit] was requested. */
    val valhallaMetersPerUnit: Double
        get() = if (this == Kilometres) METERS_PER_KILOMETER else METERS_PER_MILE
}

internal const val METERS_PER_KILOMETER = 1_000.0
internal const val METERS_PER_MILE = 1_609.344
internal const val METERS_PER_FOOT = 0.3048
internal const val METERS_PER_YARD = 0.9144

/** Switch to miles at 0.095 mi (~153 m / ~502 ft / ~167 yd), so 0.1 mi is the first mile label. */
private const val MILE_THRESHOLD_METERS = 0.095 * METERS_PER_MILE

private val REGIONS_USING_FEET_AND_MILES =
    setOf("US", "AS", "GU", "MP", "PR", "VI", "FM", "MH", "PW", "LR")

private val REGIONS_USING_YARDS_AND_MILES =
    setOf(
        "GB",
        "AI",
        "BM",
        "FK",
        "GG",
        "GI",
        "GS",
        "IM",
        "IO",
        "JE",
        "KY",
        "MS",
        "PN",
        "SH",
        "TC",
        "VG",
        "BS",
        "BZ",
        "GD",
        "KN",
        "VC",
        "MM",
    )

/**
 * Fallback [DistanceUnit] for an ISO 3166-1 alpha-2 region code, matching MapLibre's scale bar
 * region sets (`US` and associated territories -> miles/feet, `GB` and Commonwealth/Myanmar ->
 * miles/yards, everywhere else -> kilometres/metres).
 */
fun distanceUnitForRegion(region: String?): DistanceUnit =
    when (region?.uppercase()) {
        in REGIONS_USING_FEET_AND_MILES -> DistanceUnit.MilesFeet
        in REGIONS_USING_YARDS_AND_MILES -> DistanceUnit.MilesYards
        else -> DistanceUnit.Kilometres
    }

/** Phone's current region measurement system without Compose (used by background/controller code). */
expect fun phoneDistanceUnit(): DistanceUnit

/** Phone's current region measurement system, reacting to configuration/locale changes in Compose. */
@Composable
expect fun rememberPhoneDistanceUnit(): DistanceUnit

/**
 * Formats [meters] in [unit] for search rows, place cards, route cards, guidance and tracks:
 * - [DistanceUnit.Kilometres]: `"350 m"`, `"1.2 km"`, `"12 km"`
 * - [DistanceUnit.MilesFeet]: `"330 ft"`, `"0.5 mi"`, `"12 mi"`
 * - [DistanceUnit.MilesYards]: `"110 yd"`, `"0.5 mi"`, `"12 mi"`
 */
fun formatDistanceIn(
    meters: Double,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String =
    when (unit) {
        DistanceUnit.Kilometres -> {
            when {
                // Below 995 m, so 998 m does not round to "1000 m".
                meters < 995 -> "${(meters / 10).roundToInt() * 10} m"

                meters < 9_950 -> formatTenths((meters / 100).roundToInt(), "km")

                else -> "${(meters / METERS_PER_KILOMETER).roundToInt()} km"
            }
        }

        DistanceUnit.MilesFeet -> {
            formatImperialDistance(meters, METERS_PER_FOOT, "ft")
        }

        DistanceUnit.MilesYards -> {
            formatImperialDistance(meters, METERS_PER_YARD, "yd")
        }
    }

private fun formatImperialDistance(
    meters: Double,
    metersPerSmallUnit: Double,
    smallUnit: String,
): String {
    val miles = meters / METERS_PER_MILE
    return when {
        meters < MILE_THRESHOLD_METERS -> "${((meters / metersPerSmallUnit) / 10).roundToInt() * 10} $smallUnit"
        miles < 9.95 -> formatTenths((miles * 10).roundToInt().coerceAtLeast(1), "mi")
        else -> "${miles.roundToInt()} mi"
    }
}

private fun formatTenths(
    tenths: Int,
    unit: String,
): String = if (tenths % 10 == 0) "${tenths / 10} $unit" else "${tenths / 10}.${tenths % 10} $unit"

/**
 * Formats [meters] as spoken English words in [unit] for voice guidance ("450 meters",
 * "1.2 kilometers", "250 feet", "150 yards", "1 mile", "1.2 miles").
 */
fun spokenDistanceIn(
    meters: Double,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String =
    when (unit) {
        DistanceUnit.Kilometres -> {
            val fifties = (meters / 50).roundToInt() * 50
            when {
                fifties < 1_000 -> "${maxOf(fifties, 50)} meters"
                meters < 9_950 -> spokenDecimal((meters / 100).roundToInt(), "kilometer", "kilometers")
                else -> "${(meters / METERS_PER_KILOMETER).roundToInt()} kilometers"
            }
        }

        DistanceUnit.MilesFeet -> {
            spokenImperialDistance(meters, METERS_PER_FOOT, "feet", maxSmallUnit = 500)
        }

        DistanceUnit.MilesYards -> {
            spokenImperialDistance(meters, METERS_PER_YARD, "yards", maxSmallUnit = 150)
        }
    }

private fun spokenImperialDistance(
    meters: Double,
    metersPerSmallUnit: Double,
    smallUnitPlural: String,
    maxSmallUnit: Int,
): String {
    val miles = meters / METERS_PER_MILE
    if (meters < MILE_THRESHOLD_METERS) {
        val fifties = ((meters / metersPerSmallUnit) / 50).roundToInt() * 50
        return "${maxOf(fifties, 50).coerceAtMost(maxSmallUnit)} $smallUnitPlural"
    }
    return if (miles < 9.95) {
        spokenDecimal((miles * 10).roundToInt().coerceAtLeast(1), "mile", "miles")
    } else {
        "${miles.roundToInt()} miles"
    }
}

private fun spokenDecimal(
    tenths: Int,
    singular: String,
    plural: String,
): String {
    val text = if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
    return if (text == "1") "1 $singular" else "$text $plural"
}

/** Formats an elevation [meters] into an integer value and unit symbol (`"m"` or `"ft"`). */
fun elevationValueAndUnit(
    meters: Double,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): Pair<Int, String> =
    if (unit == DistanceUnit.Kilometres) {
        meters.roundToInt() to "m"
    } else {
        (meters / METERS_PER_FOOT).roundToInt() to "ft"
    }

/** Formats a short step distance [meters] (rounded to 1 m / 1 ft / 1 yd, at least 1) for street view TalkBack labels. */
fun formatStepDistanceIn(
    meters: Double,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String =
    when (unit) {
        DistanceUnit.Kilometres -> "${meters.roundToInt().coerceAtLeast(1)} m"
        DistanceUnit.MilesFeet -> "${(meters / METERS_PER_FOOT).roundToInt().coerceAtLeast(1)} ft"
        DistanceUnit.MilesYards -> "${(meters / METERS_PER_YARD).roundToInt().coerceAtLeast(1)} yd"
    }
