package to.pubky.maps.config

import to.pubky.maps.place.ChargerPlug
import to.pubky.maps.place.OsmDetails
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Vehicle type selected in Settings → My vehicle (kept on this phone only). */
enum class VehicleKind(
    val key: String,
    val title: String,
) {
    Car("car", "Car"),
    Motorhome("motorhome", "Motorhome"),
    Van("van", "Van"),
    ;

    companion object {
        fun fromKey(key: String): VehicleKind? = entries.firstOrNull { it.key == key }
    }
}

/**
 * European vehicle emission standard stored in Settings → My vehicle (kept on this phone only).
 * Used locally to evaluate low emission zones along planned car routes.
 */
enum class EmissionClass(
    val key: String,
    val label: String,
    val euroNumber: Int,
) {
    Euro1("euro_1", "Euro 1", 1),
    Euro2("euro_2", "Euro 2", 2),
    Euro3("euro_3", "Euro 3", 3),
    Euro4("euro_4", "Euro 4", 4),
    Euro5("euro_5", "Euro 5", 5),
    Euro6("euro_6", "Euro 6", 6),
    Euro6d("euro_6d", "Euro 6d", 6),
    ;

    companion object {
        fun fromKey(key: String): EmissionClass? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Windscreen environmental sticker carried by the vehicle (kept on this phone only).
 * Checked locally against German Umweltzonen and French Crit'Air zones.
 */
enum class VehicleSticker(
    val key: String,
    val title: String,
    val shortLabel: String,
    val critAirLevel: Int? = null,
) {
    GermanGreen("de_green", "German green sticker", "Green sticker"),
    CritAir0("crit_air_0", "Crit'Air 0 (Electric / H₂)", "Crit'Air 0", critAirLevel = 0),
    CritAir1("crit_air_1", "Crit'Air 1", "Crit'Air 1", critAirLevel = 1),
    CritAir2("crit_air_2", "Crit'Air 2", "Crit'Air 2", critAirLevel = 2),
    CritAir3("crit_air_3", "Crit'Air 3", "Crit'Air 3", critAirLevel = 3),
    CritAir4("crit_air_4", "Crit'Air 4", "Crit'Air 4", critAirLevel = 4),
    CritAir5("crit_air_5", "Crit'Air 5", "Crit'Air 5", critAirLevel = 5),
    ;

    companion object {
        fun fromKey(key: String): VehicleSticker? = entries.firstOrNull { it.key == key }
    }
}

/** One vehicle size or weight dimension edited in Settings → My vehicle. */
enum class VehicleDimension(
    val title: String,
    internal val minCanonical: Double,
    internal val maxCanonical: Double,
) {
    Height("Height", minCanonical = 0.5, maxCanonical = 10.0),
    Width("Width", minCanonical = 0.5, maxCanonical = 5.0),
    Length("Length", minCanonical = 1.0, maxCanonical = 30.0),
    Weight("Weight", minCanonical = 0.1, maxCanonical = 100.0),
}

/** Result of parsing a user-entered vehicle dimension or weight. */
sealed interface ParseDimensionResult {
    data object Cleared : ParseDimensionResult

    data class Valid(
        val canonicalValue: Double,
    ) : ParseDimensionResult

    data class Invalid(
        val reason: String,
    ) : ParseDimensionResult
}

/**
 * Vehicle profile stored on this phone only ([AppSettings.vehicle]).
 *
 * Dimensions are stored canonically in metres and metric tonnes (matching Valhalla's `costing_options.auto`
 * schema) and shown/edited in the active [DistanceUnit]. Routing sizes and avoid toggles apply to
 * [to.pubky.maps.routing.TravelMode.Car]; [fuelOrPlug] informs EV charger and fuel station searches;
 * [emissionClass] and [stickers] stay on this phone only for offline low emission zone checks.
 */
data class VehicleProfile(
    val kind: VehicleKind = VehicleKind.Car,
    val heightMeters: Double? = null,
    val widthMeters: Double? = null,
    val lengthMeters: Double? = null,
    val weightTonnes: Double? = null,
    val fuelOrPlug: String? = null,
    val avoidTolls: Boolean = false,
    val avoidFerries: Boolean = false,
    val avoidMotorways: Boolean = false,
    val emissionClass: EmissionClass? = null,
    val stickers: Set<VehicleSticker> = emptySet(),
) {
    val hasDimensions: Boolean
        get() = heightMeters != null || widthMeters != null || lengthMeters != null || weightTonnes != null

    val hasAvoids: Boolean
        get() = avoidTolls || avoidFerries || avoidMotorways

    val hasRoutingOptions: Boolean
        get() = hasDimensions || hasAvoids

    /** Whether this profile enables the exact same avoid toggles as [other]. */
    fun sameAvoidsAs(other: VehicleProfile?): Boolean =
        other != null &&
            avoidTolls == other.avoidTolls &&
            avoidFerries == other.avoidFerries &&
            avoidMotorways == other.avoidMotorways

    val isDefault: Boolean
        get() = this == Default

    /** EV plug `osmKey` when [fuelOrPlug] names a socket (`"socket:type2_combo"` -> `"type2_combo"`), else null. */
    fun plugKey(): String? {
        val raw = fuelOrPlug ?: return null
        if (!raw.startsWith(SOCKET_PREFIX)) return null
        val key = raw.removePrefix(SOCKET_PREFIX)
        return key.takeIf { PLUG_OPTIONS.any { it.first == raw } }
    }

    /** OSM fuel tag key (`"fuel:diesel"`, `"fuel:lpg"`, etc.) when [fuelOrPlug] names a fuel, else null. */
    fun fuelKey(): String? {
        val raw = fuelOrPlug ?: return null
        return raw.takeIf { key -> FUEL_OPTIONS.any { it.first == key } }
    }

    /** True when the vehicle uses zero-tailpipe-emission propulsion (EV plug or hydrogen). */
    fun isElectricOrHydrogen(): Boolean = plugKey() != null || fuelOrPlug == "fuel:hydrogen"

    /** True when [fuelOrPlug] selects a diesel fuel. */
    fun isDiesel(): Boolean = fuelOrPlug == "fuel:diesel" || fuelOrPlug == "fuel:HGV_diesel" || fuelOrPlug == "fuel:biodiesel"

    /** True when [fuelOrPlug] selects a petrol/gasoline fuel. */
    fun isPetrol(): Boolean = fuelOrPlug in PETROL_FUEL_KEYS

    /** True when [fuelOrPlug] selects LPG, CNG, or LNG gas. */
    fun isGas(): Boolean = fuelOrPlug == "fuel:lpg" || fuelOrPlug == "fuel:cng" || fuelOrPlug == "fuel:lng"

    /** Best (lowest numeric) Crit'Air sticker held by this vehicle, or null when none is selected. */
    fun bestCritAirLevel(): Int? = stickers.mapNotNull { it.critAirLevel }.minOrNull()

    /**
     * Best French Crit'Air class this vehicle could obtain from its [fuelOrPlug] and [emissionClass],
     * or null when unclassified (Euro 1 combustion) or unknown.
     */
    fun inferredMinCritAirLevel(): Int? {
        if (isElectricOrHydrogen()) return 0
        if (isGas()) return 1
        val euro = emissionClass?.euroNumber ?: return null
        return when {
            isPetrol() -> {
                when {
                    euro >= 5 -> 1
                    euro == 4 -> 2
                    euro >= 2 -> 3
                    else -> null
                }
            }

            isDiesel() -> {
                when {
                    euro >= 5 -> 2
                    euro == 4 -> 3
                    euro == 3 -> 4
                    euro == 2 -> 5
                    else -> null
                }
            }

            else -> {
                null
            }
        }
    }

    /** Drops non-finite/out-of-range dimensions and unknown fuel/plug keys. */
    fun sanitized(): VehicleProfile =
        copy(
            heightMeters = heightMeters?.takeIf { it.isValidFor(VehicleDimension.Height) },
            widthMeters = widthMeters?.takeIf { it.isValidFor(VehicleDimension.Width) },
            lengthMeters = lengthMeters?.takeIf { it.isValidFor(VehicleDimension.Length) },
            weightTonnes = weightTonnes?.takeIf { it.isValidFor(VehicleDimension.Weight) },
            fuelOrPlug = fuelOrPlug?.takeIf { key -> ALL_FUEL_OR_PLUG_KEYS.contains(key) },
        )

    /** Returns the subset of fields sent to Valhalla `/route` and `/trace_attributes` (without LEZ-only fields). */
    fun routingOnly(): VehicleProfile =
        copy(
            fuelOrPlug = null,
            emissionClass = null,
            stickers = emptySet(),
        ).sanitized()

    /** Returns a Car profile carrying only routing dimensions/weight with all avoid toggles off. */
    fun withoutAvoidsForRouting(): VehicleProfile =
        routingOnly()
            .copy(
                kind = VehicleKind.Car,
                avoidTolls = false,
                avoidFerries = false,
                avoidMotorways = false,
            ).sanitized()

    fun valueOf(dimension: VehicleDimension): Double? =
        when (dimension) {
            VehicleDimension.Height -> heightMeters
            VehicleDimension.Width -> widthMeters
            VehicleDimension.Length -> lengthMeters
            VehicleDimension.Weight -> weightTonnes
        }

    fun withDimension(
        dimension: VehicleDimension,
        canonicalValue: Double?,
    ): VehicleProfile =
        when (dimension) {
            VehicleDimension.Height -> copy(heightMeters = canonicalValue)
            VehicleDimension.Width -> copy(widthMeters = canonicalValue)
            VehicleDimension.Length -> copy(lengthMeters = canonicalValue)
            VehicleDimension.Weight -> copy(weightTonnes = canonicalValue)
        }.sanitized()

    companion object {
        val Default = VehicleProfile()

        private const val SOCKET_PREFIX = "socket:"

        /** EV plugs offered in Settings → My vehicle, matching the search plug filter. */
        val PLUG_OPTIONS: List<Pair<String, String>> =
            ChargerPlug.entries.filter { it.inFilter }.map { "$SOCKET_PREFIX${it.osmKey}" to it.label }

        /** Fuels offered in Settings → My vehicle (excluding electricity, covered by [PLUG_OPTIONS], and AdBlue additive). */
        val FUEL_OPTIONS: List<Pair<String, String>> =
            OsmDetails.FUEL_TAG_LABELS.filter { (key, _) -> key != "fuel:electricity" && key != "fuel:adblue" }

        private val PETROL_FUEL_KEYS: Set<String> =
            setOf(
                "fuel:octane_95",
                "fuel:e10",
                "fuel:e5",
                "fuel:octane_98",
                "fuel:octane_91",
                "fuel:octane_87",
                "fuel:octane_100",
                "fuel:e85",
            )

        private val ALL_FUEL_OR_PLUG_KEYS: Map<String, String> = (PLUG_OPTIONS + FUEL_OPTIONS).toMap()

        fun labelForFuelOrPlug(key: String?): String? = key?.let(ALL_FUEL_OR_PLUG_KEYS::get)
    }
}

private const val TONNES_PER_SHORT_TON = 0.90718474
private const val ONE_DECIMAL = 10.0
private const val TWO_DECIMALS = 100.0
private const val DISPLAY_ROUNDING_EPSILON = 1e-9

private fun Double.isValidFor(dimension: VehicleDimension): Boolean = isFinite() && this in dimension.minCanonical..dimension.maxCanonical

/** Converts a canonical value (metres or metric tonnes) to display units for [dimension] and [unit]. */
private fun toDisplayValue(
    canonical: Double,
    dimension: VehicleDimension,
    unit: DistanceUnit,
): Double =
    when (dimension) {
        VehicleDimension.Weight -> {
            if (unit == DistanceUnit.MilesFeet) canonical / TONNES_PER_SHORT_TON else canonical
        }

        VehicleDimension.Height, VehicleDimension.Width, VehicleDimension.Length -> {
            if (unit == DistanceUnit.Kilometres) canonical else canonical / METERS_PER_FOOT
        }
    }

/** Converts a user-entered value in display units back to canonical metres or metric tonnes. */
private fun toCanonicalValue(
    displayValue: Double,
    dimension: VehicleDimension,
    unit: DistanceUnit,
): Double =
    when (dimension) {
        VehicleDimension.Weight -> {
            if (unit == DistanceUnit.MilesFeet) displayValue * TONNES_PER_SHORT_TON else displayValue
        }

        VehicleDimension.Height, VehicleDimension.Width, VehicleDimension.Length -> {
            if (unit == DistanceUnit.Kilometres) displayValue else displayValue * METERS_PER_FOOT
        }
    }

/** Unit suffix shown after formatted values for [dimension] in [unit]. */
fun vehicleDimensionUnitSuffix(
    dimension: VehicleDimension,
    unit: DistanceUnit,
): String =
    when (dimension) {
        VehicleDimension.Weight -> if (unit == DistanceUnit.MilesFeet) "tons" else "t"
        VehicleDimension.Height, VehicleDimension.Width, VehicleDimension.Length -> if (unit == DistanceUnit.Kilometres) "m" else "ft"
    }

private fun usesTwoDecimals(
    dimension: VehicleDimension,
    unit: DistanceUnit,
): Boolean =
    when (dimension) {
        VehicleDimension.Weight -> unit != DistanceUnit.MilesFeet
        VehicleDimension.Height, VehicleDimension.Width, VehicleDimension.Length -> unit == DistanceUnit.Kilometres
    }

private fun roundDisplayUp(
    canonicalValue: Double,
    dimension: VehicleDimension,
    unit: DistanceUnit,
): Pair<Double, Boolean> {
    val display = toDisplayValue(canonicalValue, dimension, unit)
    val twoDecimals = usesTwoDecimals(dimension, unit)
    val decimals = if (twoDecimals) TWO_DECIMALS else ONE_DECIMAL
    // Round up so displayed sizes (e.g. "Checked for 11.4 ft") never under-report the stored/checked limit,
    // capped at the inward edit-range ceiling when valid so max sizes never display or prefill past the accepted bound.
    val rounded = ceil(display * decimals - DISPLAY_ROUNDING_EPSILON).roundToInt() / decimals
    val maxDisplay = displayRangeBounds(dimension, unit).second
    val capped = if (canonicalValue <= dimension.maxCanonical) minOf(rounded, maxDisplay) else rounded
    return capped to twoDecimals
}

/** Formats [canonicalValue] for [dimension] in [unit] (e.g. `"3.2 m"`, `"10.5 ft"`, `"3.44 t"`, `"3.9 tons"`). */
fun formatVehicleDimension(
    canonicalValue: Double,
    dimension: VehicleDimension,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String {
    val (rounded, twoDecimals) = roundDisplayUp(canonicalValue, dimension, unit)
    return "${formatCleanDecimal(rounded, twoDecimals)} ${vehicleDimensionUnitSuffix(dimension, unit)}"
}

/** Numeric text prefilled when editing [dimension] in [unit]. */
fun editVehicleDimensionText(
    canonicalValue: Double,
    dimension: VehicleDimension,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String {
    val (rounded, twoDecimals) = roundDisplayUp(canonicalValue, dimension, unit)
    return formatCleanDecimal(rounded, twoDecimals)
}

private fun displayRangeBounds(
    dimension: VehicleDimension,
    unit: DistanceUnit,
): Pair<Double, Double> {
    val rawMin = toDisplayValue(dimension.minCanonical, dimension, unit)
    val rawMax = toDisplayValue(dimension.maxCanonical, dimension, unit)
    // Round bounds inward (min up, max down) so any value entered within the advertised range converts inside [minCanonical, maxCanonical].
    val minRounded = ceil((rawMin - 1e-9) * ONE_DECIMAL) / ONE_DECIMAL
    val maxRounded = floor((rawMax + 1e-9) * ONE_DECIMAL) / ONE_DECIMAL
    return minRounded to maxRounded
}

/** Prompt text naming the unit and accepted range when editing [dimension] in [unit]. */
fun vehicleDimensionRangeHint(
    dimension: VehicleDimension,
    unit: DistanceUnit,
): String {
    val (minDisplay, maxDisplay) = displayRangeBounds(dimension, unit)
    val minShown = formatCleanDecimal(minDisplay, twoDecimals = false)
    val maxShown = formatCleanDecimal(maxDisplay, twoDecimals = false)
    val unitName =
        when (dimension) {
            VehicleDimension.Weight -> if (unit == DistanceUnit.MilesFeet) "short tons" else "tonnes"
            else -> if (unit == DistanceUnit.Kilometres) "metres" else "feet"
        }
    return "In $unitName ($minShown–$maxShown). Leave blank to clear."
}

/** Parses user input for [dimension] in [unit], accepting either `.` or `,` as decimal separator. */
fun parseVehicleDimension(
    input: String,
    dimension: VehicleDimension,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): ParseDimensionResult {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return ParseDimensionResult.Cleared
    val normalized = trimmed.replace(',', '.')
    val parsed = normalized.toDoubleOrNull()
    if (parsed == null || !parsed.isFinite()) {
        return ParseDimensionResult.Invalid("Enter a number")
    }
    val canonical = toCanonicalValue(parsed, dimension, unit)
    if (!canonical.isValidFor(dimension)) {
        val (minDisplay, maxDisplay) = displayRangeBounds(dimension, unit)
        val suffix = vehicleDimensionUnitSuffix(dimension, unit)
        val minText = "${formatCleanDecimal(minDisplay, twoDecimals = false)} $suffix"
        val maxText = "${formatCleanDecimal(maxDisplay, twoDecimals = false)} $suffix"
        return ParseDimensionResult.Invalid("Enter between $minText and $maxText")
    }
    return ParseDimensionResult.Valid(canonical)
}

private fun formatCleanDecimal(
    value: Double,
    twoDecimals: Boolean,
): String {
    val scaled = if (twoDecimals) (value * TWO_DECIMALS).roundToInt() else (value * ONE_DECIMAL).roundToInt()
    val scale = if (twoDecimals) 100 else 10
    val whole = scaled / scale
    val frac = scaled % scale
    if (frac == 0) return whole.toString()
    return if (twoDecimals) {
        if (frac % 10 == 0) "$whole.${frac / 10}" else "$whole.${frac.toString().padStart(2, '0')}"
    } else {
        "$whole.$frac"
    }
}

/** Concise one-line summary for Settings → My vehicle. */
fun vehicleSettingsSummary(
    vehicle: VehicleProfile,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String {
    val parts =
        buildList {
            add(vehicle.kind.title)
            vehicle.heightMeters?.let { add("${formatVehicleDimension(it, VehicleDimension.Height, unit)} high") }
            vehicle.widthMeters?.let { add("${formatVehicleDimension(it, VehicleDimension.Width, unit)} wide") }
            vehicle.lengthMeters?.let { add("${formatVehicleDimension(it, VehicleDimension.Length, unit)} long") }
            vehicle.weightTonnes?.let { add(formatVehicleDimension(it, VehicleDimension.Weight, unit)) }
            VehicleProfile.labelForFuelOrPlug(vehicle.fuelOrPlug)?.let(::add)
            vehicle.emissionClass?.label?.let(::add)
            if (vehicle.stickers.isNotEmpty()) {
                add(VehicleSticker.entries.filter { it in vehicle.stickers }.joinToString(", ") { it.shortLabel })
            }
            if (vehicle.hasAvoids) add(avoidPhrase(vehicle))
        }
    return parts.joinToString(" · ")
}

private fun avoidItems(vehicle: VehicleProfile): List<String> =
    buildList {
        if (vehicle.avoidTolls) add("tolls")
        if (vehicle.avoidFerries) add("ferries")
        if (vehicle.avoidMotorways) add("motorways")
    }

private fun joinAvoidItems(
    items: List<String>,
    conjunction: String,
): String =
    when (items.size) {
        0 -> ""
        1 -> items[0]
        2 -> "${items[0]} $conjunction ${items[1]}"
        else -> "${items[0]}, ${items[1]} $conjunction ${items[2]}"
    }

internal fun avoidPhrase(vehicle: VehicleProfile): String =
    joinAvoidItems(avoidItems(vehicle), "and").takeIf { it.isNotEmpty() }?.let { "Avoids $it" } ?: ""

internal fun withoutAvoidsPhrase(vehicle: VehicleProfile): String =
    joinAvoidItems(avoidItems(vehicle), "or").takeIf { it.isNotEmpty() }?.let { "without $it" } ?: ""
