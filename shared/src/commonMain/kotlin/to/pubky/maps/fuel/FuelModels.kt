package to.pubky.maps.fuel

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.DEFAULT_SPATIAL_GRID_STEP_DEG
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.spatialCellCoord
import to.pubky.maps.place.spatialCellKey
import to.pubky.maps.place.spatialCellRangeForBox
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.namesFuelStations
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlin.time.Instant

/** Supported keyless countries whose fuel-price feeds are built into per-country files. */
val SUPPORTED_FUEL_COUNTRIES: Set<String> = setOf("fr", "es", "it", "at", "pt", "si", "hr", "dk", "lu", "be", "is", "au", "mx", "tw")

/** Supported countries whose feed holds only the legal maximum price, no station's own price. */
val COUNTRY_MAX_ONLY_FUEL_COUNTRIES: Set<String> = setOf("lu", "be")

/**
 * Supported countries whose feed holds only country-wide maximum or list prices (no station-level
 * prices), so map zoom-15+ fuel pills do not fetch them.
 */
val COUNTRY_WIDE_ONLY_FUEL_COUNTRIES: Set<String> = setOf("lu", "be", "tw")

/**
 * Company rule for a country whose feed holds national retail [LoadedFuelCountry.listPrices] for
 * one company rather than statutory maximums: [label] names the company in UI labels (such as
 * `"CPC list: …"` and `"CPC reference price"`), and [matchesStation] checks whether a station's
 * `brand`, `operator`, or `name` belongs to that company.
 */
data class CountryListCompany(
    val label: String,
    val latinNames: Set<String> = emptySet(),
    val nonLatinNames: Set<String> = emptySet(),
) {
    private fun matchesText(raw: String?): Boolean {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val lower = text.lowercase()
        if (nonLatinNames.any { lower.contains(it) }) return true
        if (latinNames.isEmpty()) return false
        val words = lower.split(LIST_COMPANY_WORD_SPLIT).filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val joined = words.joinToString(" ")
        return latinNames.any { alias ->
            joined == alias || " $joined ".contains(" $alias ")
        }
    }

    /** True when the station's [name], [brand], [operator], or localized `facts` identify this company. */
    fun matchesStation(
        name: String? = null,
        brand: String? = null,
        operator: String? = null,
        facts: Map<String, String> = emptyMap(),
    ): Boolean =
        listOf(
            brand,
            osmTagValue(facts, "brand"),
            osmTagValue(facts, "brand:zh"),
            osmTagValue(facts, "brand:en"),
            operator,
            osmTagValue(facts, "operator"),
            osmTagValue(facts, "operator:zh"),
            osmTagValue(facts, "operator:en"),
            name,
            osmTagValue(facts, "name:zh"),
            osmTagValue(facts, "name:en"),
        ).any(::matchesText)
}

private val LIST_COMPANY_WORD_SPLIT = Regex("""[^\p{L}\p{N}]+""")

/**
 * Per-country company rules for national retail `listPrices` feeds. Unlike legal maximums
 * (`maxPrices`), a company's list prices apply only to stations matching its [CountryListCompany]
 * in `brand`, `operator`, or `name`.
 */
val COUNTRY_LIST_COMPANIES: Map<String, CountryListCompany> =
    mapOf(
        "tw" to
            CountryListCompany(
                label = "CPC",
                latinNames = setOf("cpc"),
                nonLatinNames = setOf("中油", "台灣中油", "臺灣中油", "中國石油"),
            ),
    )

/** Minimum plausible fuel price in EUR/unit (drops 0.001 placeholders such as goriva.si). */
internal const val MIN_PLAUSIBLE_FUEL_PRICE = 0.05

/** Minimum plausible fuel price in DKK/unit. */
internal const val MIN_PLAUSIBLE_DKK_FUEL_PRICE = 3.0

/** Minimum plausible fuel price in ISK/unit. */
internal const val MIN_PLAUSIBLE_ISK_FUEL_PRICE = 50.0

/** Minimum plausible fuel price in AUD/unit. */
internal const val MIN_PLAUSIBLE_AUD_FUEL_PRICE = 0.50

/** Minimum plausible fuel price in MXN/unit. */
internal const val MIN_PLAUSIBLE_MXN_FUEL_PRICE = 10.0

/** Minimum plausible fuel price in TWD/unit. */
internal const val MIN_PLAUSIBLE_TWD_FUEL_PRICE = 10.0

/** Maximum plausible fuel price in EUR/unit. */
internal const val MAX_PLAUSIBLE_FUEL_PRICE = 10.0

/** Maximum plausible fuel price in DKK/unit. */
internal const val MAX_PLAUSIBLE_DKK_FUEL_PRICE = 100.0

/** Maximum plausible fuel price in ISK/unit. */
internal const val MAX_PLAUSIBLE_ISK_FUEL_PRICE = 1000.0

/** Maximum plausible fuel price in AUD/unit. */
internal const val MAX_PLAUSIBLE_AUD_FUEL_PRICE = 10.0

/** Maximum plausible fuel price in MXN/unit. */
internal const val MAX_PLAUSIBLE_MXN_FUEL_PRICE = 100.0

/** Maximum plausible fuel price in TWD/unit. */
internal const val MAX_PLAUSIBLE_TWD_FUEL_PRICE = 100.0

/** Fixed DKK-to-EUR peg used only for relative cheapest-fuel sorting across currencies. */
internal const val DKK_PER_EUR_FOR_SORT = 7.46

/** Fixed ISK-to-EUR peg used only for relative cheapest-fuel sorting across currencies. */
internal const val ISK_PER_EUR_FOR_SORT = 145.0

/** Fixed AUD-to-EUR peg used only for relative cheapest-fuel sorting across currencies. */
internal const val AUD_PER_EUR_FOR_SORT = 1.67

/** Fixed MXN-to-EUR peg used only for relative cheapest-fuel sorting across currencies. */
internal const val MXN_PER_EUR_FOR_SORT = 21.0

/** Fixed TWD-to-EUR peg used only for relative cheapest-fuel sorting across currencies. */
internal const val TWD_PER_EUR_FOR_SORT = 34.0

/** Returns the default ISO 4217 currency code for a supported fuel-price [country]. */
fun defaultCurrencyForCountry(country: String): String =
    when (country.lowercase()) {
        "dk" -> "DKK"
        "is" -> "ISK"
        "au" -> "AUD"
        "mx" -> "MXN"
        "tw" -> "TWD"
        else -> "EUR"
    }

internal fun minPlausibleFuelPrice(currency: String): Double =
    when (currency.trim().uppercase()) {
        "DKK" -> MIN_PLAUSIBLE_DKK_FUEL_PRICE
        "ISK" -> MIN_PLAUSIBLE_ISK_FUEL_PRICE
        "AUD" -> MIN_PLAUSIBLE_AUD_FUEL_PRICE
        "MXN" -> MIN_PLAUSIBLE_MXN_FUEL_PRICE
        "TWD" -> MIN_PLAUSIBLE_TWD_FUEL_PRICE
        else -> MIN_PLAUSIBLE_FUEL_PRICE
    }

internal fun maxPlausibleFuelPrice(currency: String): Double =
    when (currency.trim().uppercase()) {
        "DKK" -> MAX_PLAUSIBLE_DKK_FUEL_PRICE
        "ISK" -> MAX_PLAUSIBLE_ISK_FUEL_PRICE
        "AUD" -> MAX_PLAUSIBLE_AUD_FUEL_PRICE
        "MXN" -> MAX_PLAUSIBLE_MXN_FUEL_PRICE
        "TWD" -> MAX_PLAUSIBLE_TWD_FUEL_PRICE
        else -> MAX_PLAUSIBLE_FUEL_PRICE
    }

/** Euro-equivalent price for cheapest-fuel sorting only; never displayed. */
internal fun FuelPriceEntry.euroPriceForSort(): Double =
    when (currency.trim().uppercase()) {
        "EUR" -> price
        "DKK" -> price / DKK_PER_EUR_FOR_SORT
        "ISK" -> price / ISK_PER_EUR_FOR_SORT
        "AUD" -> price / AUD_PER_EUR_FOR_SORT
        "MXN" -> price / MXN_PER_EUR_FOR_SORT
        "TWD" -> price / TWD_PER_EUR_FOR_SORT
        else -> Double.POSITIVE_INFINITY
    }

/**
 * Euro-equivalent price for cheapest-fuel sorting only; never displayed. Country-wide maximums and
 * reference list prices sort as no price.
 */
internal fun FuelStationPrices?.cheapestEuroPriceForSort(grade: FuelGrade): Double {
    if (this == null || isCountryWide) return Double.POSITIVE_INFINITY
    return bestPriceFor(grade)?.euroPriceForSort() ?: Double.POSITIVE_INFINITY
}

/** Upper timestamp bound (9999-12-31T23:59:59Z) accepted from wire fuel prices. */
internal const val MAX_FUEL_EPOCH_SEC = 253_402_300_799L

/** Canonical fuel grade across the national fuel-price feeds. */
enum class FuelGrade(
    val key: String,
    val label: String,
    val osmKeys: List<String>,
    val defaultUnit: String = "L",
) {
    Diesel("diesel", "Diesel", listOf("fuel:diesel", "fuel:HGV_diesel")),
    DieselPlus("diesel_plus", "Diesel+", listOf("fuel:diesel")),
    Petrol95("petrol95", "Petrol 95", listOf("fuel:octane_95", "fuel:e5")),
    E10("e10", "E10", listOf("fuel:e10")),
    Petrol98("petrol98", "Petrol 98", listOf("fuel:octane_98")),
    Petrol100("petrol100", "Petrol 100", listOf("fuel:octane_100")),
    Petrol91("petrol91", "Petrol 91", listOf("fuel:octane_91")),
    Petrol92("petrol92", "Petrol 92", listOf("fuel:octane_92")),
    Petrol87("petrol87", "Petrol 87", listOf("fuel:octane_87")),
    Lpg("lpg", "LPG", listOf("fuel:lpg")),
    Cng("cng", "CNG", listOf("fuel:cng"), defaultUnit = "kg"),
    CngM3("cng_m3", "CNG (m³)", listOf("fuel:cng"), defaultUnit = "m³"),
    Lng("lng", "LNG", listOf("fuel:lng"), defaultUnit = "kg"),
    E85("e85", "E85", listOf("fuel:e85")),
    Hvo("hvo", "HVO", listOf("fuel:hvo", "fuel:diesel")),
    AdBlue("adblue", "AdBlue", listOf("fuel:adblue")),
    Biodiesel("biodiesel", "Biodiesel", listOf("fuel:biodiesel")),
    H2("h2", "Hydrogen", listOf("fuel:hydrogen"), defaultUnit = "kg"),
    ;

    companion object {
        fun fromKey(key: String): FuelGrade? = entries.firstOrNull { it.key == key }
    }
}

/** One price entry for a fuel grade at a station. */
data class FuelPriceEntry(
    val grade: FuelGrade,
    val price: Double,
    val updatedAtEpochSec: Long? = null,
    val selfServe: Boolean? = null,
    val unit: String = grade.defaultUnit,
    val currency: String = "EUR",
) {
    /** True when the feed or this individual price is older than [meta]'s reporting rhythm. */
    fun isOld(
        meta: FuelCountryMeta,
        nowEpochSec: Long,
    ): Boolean {
        val feedAt = meta.sourceUpdatedAt ?: meta.fetchedAt
        if (feedAt > nowEpochSec + CLOCK_SKEW_GRACE_SEC) return false
        if (nowEpochSec - feedAt > meta.rhythmHours.coerceAtLeast(0) * 3600L) return true
        val priceAt = updatedAtEpochSec ?: return false
        if (priceAt > nowEpochSec + CLOCK_SKEW_GRACE_SEC) return false
        return nowEpochSec - priceAt > meta.priceRhythmHours.coerceAtLeast(0) * 3600L
    }

    /** Formats the price for a search row (`€1.649` / `13.49 kr`) or place page (`€1.649/L` / `13.49 kr/L`). */
    fun formattedPrice(includeLiterUnit: Boolean = true): String = formatFuelPrice(price, unit, includeLiterUnit, currency)

    /** Label including self-service vs served distinction when the source reports both. */
    fun gradeLabel(): String =
        when (selfServe) {
            true -> "${grade.label} (self)"
            false -> "${grade.label} (served)"
            null -> grade.label
        }
}

private const val CLOCK_SKEW_GRACE_SEC = 300L

/** One fuel station from a national fuel-price feed. */
data class FuelStation(
    val id: String,
    val country: String,
    val lat: Double,
    val lon: Double,
    val brand: String? = null,
    val name: String? = null,
    val address: String? = null,
    val prices: List<FuelPriceEntry>,
) {
    val point: GeoPoint get() = GeoPoint(lat, lon)

    val displayTitle: String
        get() =
            when {
                !name.isNullOrBlank() && !brand.isNullOrBlank() && !name.contains(brand, ignoreCase = true) -> "$brand · $name"
                !name.isNullOrBlank() -> name
                !brand.isNullOrBlank() -> brand
                !address.isNullOrBlank() -> address
                else -> "Petrol station"
            }

    /** Lowest valid price for [grade] (preferring self-serve over served at the same station). */
    fun bestPriceFor(grade: FuelGrade): FuelPriceEntry? {
        val matches =
            prices.filter {
                val minPrice = minPlausibleFuelPrice(it.currency)
                val valid = if (minPrice == MIN_PLAUSIBLE_FUEL_PRICE) it.price > minPrice else it.price >= minPrice
                it.grade == grade && valid
            }
        if (matches.isEmpty()) return null
        return matches.minWithOrNull(compareBy<FuelPriceEntry> { it.selfServe == false }.thenBy { it.price })
    }

    /** Builds a standalone [PlaceRef] when no OpenStreetMap fuel station matched this station. */
    fun toPlaceRef(): PlaceRef {
        val facts =
            buildMap {
                put("amenity", "fuel")
                brand?.takeIf { it.isNotBlank() }?.let { put("brand", it) }
                for (entry in prices) {
                    for (key in entry.grade.osmKeys) {
                        put(key, "yes")
                    }
                }
            }
        return PlaceRef(
            uri = fuelStationUri(country, id),
            name = displayTitle,
            point = point,
            osm = null,
            source = PlaceSource.FuelPrice,
            address = address,
            category = "Petrol station",
            hasPubkyUri = false,
            facts = facts,
        )
    }
}

/** Metadata for one country's built fuel-price file in `fuel-manifest.json`. */
@Serializable
data class FuelCountryMeta(
    val country: String,
    val sourceName: String,
    val sourceUrl: String,
    val rhythmHours: Int,
    val priceRhythmHours: Int,
    val fetchedAt: Long,
    val sourceUpdatedAt: Long? = null,
    val stationCount: Int = 0,
    val file: String,
    val sha256: String = "",
    val sizeBytes: Long = 0L,
    val currency: String = "EUR",
)

/** Top-level index `fuel-manifest.json`. */
@Serializable
data class FuelManifest(
    val version: Int = 1,
    val builtAt: Long = 0L,
    val countries: List<FuelCountryMeta> = emptyList(),
)

/**
 * Spatial index bucketing a country's fuel stations into 0.02° (~2.2 km) cells once on decode so
 * viewport, corridor, and place lookups inspect only nearby stations instead of walking all ~21k.
 */
class FuelStationGrid private constructor(
    private val cells: Map<Long, List<FuelStation>>,
) {
    /** Returns stations in grid cells within [radiusMeters] around [point]. */
    fun stationsNear(
        point: GeoPoint,
        radiusMeters: Double,
    ): List<FuelStation> =
        stationsInBox(
            GeoBox(west = point.lon, south = point.lat, east = point.lon, north = point.lat),
            marginMeters = radiusMeters,
        )

    /** Returns stations in grid cells overlapping [box] expanded by [marginMeters]. */
    fun stationsInBox(
        box: GeoBox,
        marginMeters: Double = 200.0,
    ): List<FuelStation> {
        if (cells.isEmpty()) return emptyList()
        val out = ArrayList<FuelStation>()
        collectCellsInBox(box, marginMeters, seenKeys = null, out)
        return out
    }

    /** Returns deduplicated stations from grid cells within [radiusMeters] along the polyline [points]. */
    fun stationsNearPoints(
        points: List<GeoPoint>,
        radiusMeters: Double,
    ): List<FuelStation> {
        if (cells.isEmpty() || points.isEmpty()) return emptyList()
        val seenKeys = HashSet<Long>()
        val out = ArrayList<FuelStation>()
        if (points.size == 1) {
            val pt = points[0]
            collectCellsInBox(GeoBox(pt.lon, pt.lat, pt.lon, pt.lat), radiusMeters, seenKeys, out)
            return out
        }
        val stepMeters = (radiusMeters * 0.5).coerceAtLeast(1_000.0)
        for (i in 0 until points.lastIndex) {
            val a = points[i]
            val b = points[i + 1]
            val segMeters = distanceMeters(a, b)
            val steps = if (segMeters <= stepMeters) 1 else ceil(segMeters / stepMeters).toInt()
            var prev = a
            for (step in 1..steps) {
                val next =
                    if (step == steps) {
                        b
                    } else {
                        val t = step.toDouble() / steps
                        GeoPoint(
                            (a.lat + t * (b.lat - a.lat)).coerceIn(-90.0, 90.0),
                            (a.lon + t * (b.lon - a.lon)).coerceIn(-180.0, 180.0),
                        )
                    }
                val box =
                    GeoBox(
                        west = minOf(prev.lon, next.lon),
                        south = minOf(prev.lat, next.lat),
                        east = maxOf(prev.lon, next.lon),
                        north = maxOf(prev.lat, next.lat),
                    )
                collectCellsInBox(box, radiusMeters, seenKeys, out)
                prev = next
            }
        }
        return out
    }

    private fun collectCellsInBox(
        box: GeoBox,
        marginMeters: Double,
        seenKeys: HashSet<Long>?,
        out: MutableList<FuelStation>,
    ) {
        val range = spatialCellRangeForBox(box, marginMeters, DEFAULT_SPATIAL_GRID_STEP_DEG)
        for (latC in range.minLatCell..range.maxLatCell) {
            for (lonC in range.minLonCell..range.maxLonCell) {
                val key = spatialCellKey(latC, lonC)
                if (seenKeys == null || seenKeys.add(key)) {
                    cells[key]?.let { out.addAll(it) }
                }
            }
        }
    }

    companion object {
        fun build(stations: List<FuelStation>): FuelStationGrid {
            if (stations.isEmpty()) return FuelStationGrid(emptyMap())
            val map = HashMap<Long, MutableList<FuelStation>>()
            for (st in stations) {
                if (st.lat !in -90.0..90.0 || st.lon !in -180.0..180.0) continue
                val key = spatialCellKey(spatialCellCoord(st.lat), spatialCellCoord(st.lon))
                map.getOrPut(key) { ArrayList(2) }.add(st)
            }
            return FuelStationGrid(map)
        }
    }
}

/** Loaded stations and optional country-wide legal maximum or reference list prices for one country. */
class LoadedFuelCountry(
    val meta: FuelCountryMeta,
    val stations: List<FuelStation>,
    val grid: FuelStationGrid = FuelStationGrid.build(stations),
    val maxPrices: List<FuelPriceEntry> = emptyList(),
    val listPrices: List<FuelPriceEntry> = emptyList(),
    val listCompany: CountryListCompany? = COUNTRY_LIST_COMPANIES[meta.country.lowercase()],
) {
    /** True when the bundle supplies country-wide prices (`maxPrices` or `listPrices`). */
    val hasCountryWidePrices: Boolean get() = maxPrices.isNotEmpty() || listPrices.isNotEmpty()

    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is LoadedFuelCountry &&
                    meta == other.meta &&
                    stations == other.stations &&
                    maxPrices == other.maxPrices &&
                    listPrices == other.listPrices &&
                    listCompany == other.listCompany
            )

    override fun hashCode(): Int {
        var result = meta.hashCode()
        result = 31 * result + stations.hashCode()
        result = 31 * result + maxPrices.hashCode()
        result = 31 * result + listPrices.hashCode()
        result = 31 * result + (listCompany?.hashCode() ?: 0)
        return result
    }
}

/**
 * Fuel prices attached to a single matched, standalone, or country-wide station, with source
 * and age metadata. When [isCountryMax] is true, prices represent the country's legal maximum
 * ("at most") for stations without a station-level price. When [isCountryList] is true, prices
 * represent a company's national official retail list price (e.g. `"CPC reference price"` / `"CPC list: …"`).
 */
data class FuelStationPrices(
    val station: FuelStation,
    val meta: FuelCountryMeta,
    val isCountryMax: Boolean = false,
    val isCountryList: Boolean = false,
    val listCompanyLabel: String? = null,
) {
    /** True for any country-wide price (legal maximum or national list price), never a station-level price. */
    val isCountryWide: Boolean get() = isCountryMax || isCountryList

    /** Company label for a national retail list price (such as `"CPC"` in Taiwan), or null when generic. */
    val effectiveListCompanyLabel: String?
        get() =
            if (!isCountryList) {
                null
            } else {
                listCompanyLabel ?: COUNTRY_LIST_COMPANIES[meta.country.lowercase()]?.label
            }

    fun bestPriceFor(grade: FuelGrade): FuelPriceEntry? = station.bestPriceFor(grade)

    /**
     * Returns the lowest fresh station-level pump price for [grade] at [nowEpochSec], returning `null`
     * for country-wide prices (`isCountryWide`) or entries older than [meta]'s rhythm.
     */
    fun freshPriceFor(
        grade: FuelGrade,
        nowEpochSec: Long,
    ): FuelPriceEntry? {
        if (isCountryWide) return null
        return bestPriceFor(grade)?.takeUnless { it.isOld(meta, nowEpochSec) }
    }

    /** Most recent timestamp among [station]'s prices (falling back to the feed timestamp). */
    fun latestTimestampEpochSec(): Long? =
        station.prices.mapNotNull { it.updatedAtEpochSec }.maxOrNull() ?: meta.sourceUpdatedAt ?: meta.fetchedAt

    /** True when the feed itself is older than [meta]'s rhythm. */
    fun isFeedOld(nowEpochSec: Long): Boolean {
        val feedAt = meta.sourceUpdatedAt ?: meta.fetchedAt
        if (feedAt > nowEpochSec + CLOCK_SKEW_GRACE_SEC) return false
        return nowEpochSec - feedAt > meta.rhythmHours.coerceAtLeast(0) * 3600L
    }

    /** True when the displayed [latestTimestampEpochSec] line itself is older than [meta]'s rhythm. */
    fun isLatestTimestampOld(nowEpochSec: Long): Boolean {
        if (isFeedOld(nowEpochSec)) return true
        val ts = latestTimestampEpochSec() ?: return false
        if (ts > nowEpochSec + CLOCK_SKEW_GRACE_SEC) return false
        return nowEpochSec - ts > meta.priceRhythmHours.coerceAtLeast(0) * 3600L
    }

    /** True when any price of [station] is older than [meta]'s rhythm. */
    fun isAnyOld(nowEpochSec: Long): Boolean = station.prices.any { it.isOld(meta, nowEpochSec) }

    /** True when all prices of [station] are older than [meta]'s rhythm. */
    fun isAllOld(nowEpochSec: Long): Boolean = station.prices.isNotEmpty() && station.prices.all { it.isOld(meta, nowEpochSec) }

    /** Orders prices cleanly for display: primary grades first, self-serve before served. */
    fun orderedPrices(): List<FuelPriceEntry> =
        station.prices.sortedWith(
            compareBy<FuelPriceEntry> { it.grade.ordinal }.thenBy { it.selfServe == false }.thenBy { it.price },
        )
}

@Serializable
private data class WireFuelCountry(
    val country: String,
    val currency: String? = null,
    val fetchedAt: Long = 0L,
    val sourceUpdatedAt: Long? = null,
    val stations: List<WireFuelStation> = emptyList(),
    val maxPrices: List<WireFuelPrice> = emptyList(),
    val listPrices: List<WireFuelPrice> = emptyList(),
)

@Serializable
private data class WireFuelStation(
    val id: String,
    val lat: Double,
    val lon: Double,
    val brand: String? = null,
    val name: String? = null,
    val address: String? = null,
    val prices: List<WireFuelPrice> = emptyList(),
)

@Serializable
private data class WireFuelPrice(
    val grade: String,
    val price: Double,
    val at: Long? = null,
    @SerialName("self")
    val selfServe: Boolean? = null,
    val unit: String = "L",
)

private val FuelJson = Json { ignoreUnknownKeys = true }

private const val FUEL_URI_PREFIX = "fuel:"

/** Stable local URI for an unmatched official fuel-price station. */
fun fuelStationUri(
    country: String,
    id: String,
): String = "$FUEL_URI_PREFIX${country.lowercase()}:$id"

/** Extracts `(country, id)` from [fuelStationUri], or null for any other URI. */
fun parseFuelStationUri(uri: String): Pair<String, String>? {
    if (!uri.startsWith(FUEL_URI_PREFIX)) return null
    val rest = uri.removePrefix(FUEL_URI_PREFIX)
    val sep = rest.indexOf(':')
    if (sep <= 0 || sep >= rest.lastIndex) return null
    val country = rest.substring(0, sep).lowercase()
    val id = rest.substring(sep + 1)
    if (country !in SUPPORTED_FUEL_COUNTRIES || id.isBlank()) return null
    return country to id
}

/** Parsed station list and optional country-wide legal maximum or list prices from one country bundle. */
data class ParsedFuelCountry(
    val stations: List<FuelStation>,
    val maxPrices: List<FuelPriceEntry> = emptyList(),
    val listPrices: List<FuelPriceEntry> = emptyList(),
)

/** Parses `fuel-manifest.json`. */
fun parseFuelManifest(json: String): FuelManifest = FuelJson.decodeFromString<FuelManifest>(json)

private fun parseWireFuelPrices(
    rawPrices: List<WireFuelPrice>,
    currency: String,
    minPrice: Double,
    maxPrice: Double,
): List<FuelPriceEntry> =
    rawPrices.mapNotNull { p ->
        val grade = FuelGrade.fromKey(p.grade) ?: return@mapNotNull null
        if (p.price !in minPrice..maxPrice) return@mapNotNull null
        FuelPriceEntry(
            grade = grade,
            price = p.price,
            updatedAtEpochSec = p.at?.takeIf { it in 0L..MAX_FUEL_EPOCH_SEC },
            selfServe = p.selfServe,
            unit = normalizeFuelUnit(p.unit, grade.defaultUnit),
            currency = currency,
        )
    }

/** Parses one country's unpacked `<cc>.json` payload into stations and country-wide legal maximum prices. */
fun parseFuelCountryBundle(
    json: String,
    expectedCountry: String? = null,
): ParsedFuelCountry {
    val payload = FuelJson.decodeFromString<WireFuelCountry>(json)
    val country = payload.country.lowercase()
    if (expectedCountry != null && country != expectedCountry.lowercase()) return ParsedFuelCountry(emptyList())
    val currency =
        payload.currency
            ?.trim()
            ?.uppercase()
            ?.takeIf { it.length == 3 && it.all { c -> c in 'A'..'Z' } } ?: defaultCurrencyForCountry(country)
    val minPrice = minPlausibleFuelPrice(currency)
    val maxPrice = maxPlausibleFuelPrice(currency)
    val stations =
        payload.stations.mapNotNull { st ->
            if (st.id.isBlank()) return@mapNotNull null
            if (st.lat !in -90.0..90.0 || st.lon !in -180.0..180.0) return@mapNotNull null
            val prices = parseWireFuelPrices(st.prices, currency, minPrice, maxPrice)
            if (prices.isEmpty()) return@mapNotNull null
            FuelStation(
                id = st.id,
                country = country,
                lat = st.lat,
                lon = st.lon,
                brand = st.brand?.trim()?.takeIf { it.isNotEmpty() },
                name = st.name?.trim()?.takeIf { it.isNotEmpty() },
                address = st.address?.trim()?.takeIf { it.isNotEmpty() },
                prices = prices,
            )
        }
    val maxPrices = parseWireFuelPrices(payload.maxPrices, currency, minPrice, maxPrice).distinctBy { it.grade }
    val listPrices = parseWireFuelPrices(payload.listPrices, currency, minPrice, maxPrice).distinctBy { it.grade }
    return ParsedFuelCountry(stations = stations, maxPrices = maxPrices, listPrices = listPrices)
}

/** Parses one country's unpacked `<cc>.json` payload, dropping any invalid coordinates or implausible prices. */
fun parseFuelCountryJson(
    json: String,
    expectedCountry: String? = null,
): List<FuelStation> = parseFuelCountryBundle(json, expectedCountry).stations

private fun osmTagValue(
    facts: Map<String, String>,
    key: String,
): String? =
    (facts[key] ?: facts.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value)
        ?.trim()
        ?.lowercase()

/**
 * Builds [FuelStationPrices] from [loaded]'s country-wide legal maximum (`maxPrices`) or official
 * company retail list (`listPrices`) prices when a station has no station-level price. List prices
 * apply only when the station's `brand`, `operator`, or `name` matches [loaded]'s company rule.
 * Explicit `fuel:*=no` tags exclude those grades; when any positive `fuel:*` tag is present, only
 * matching grades are included.
 */
fun countryWidePricesForStation(
    loaded: LoadedFuelCountry,
    point: GeoPoint,
    name: String? = null,
    brand: String? = null,
    address: String? = null,
    facts: Map<String, String> = emptyMap(),
    operator: String? = null,
): FuelStationPrices? {
    val isMax = loaded.maxPrices.isNotEmpty()
    val widePrices = if (isMax) loaded.maxPrices else loaded.listPrices
    if (widePrices.isEmpty()) return null
    val listCompany = if (isMax) null else loaded.listCompany ?: COUNTRY_LIST_COMPANIES[loaded.meta.country.lowercase()]
    if (!isMax && (listCompany == null || !listCompany.matchesStation(name = name, brand = brand, operator = operator, facts = facts))) {
        return null
    }
    val hasPositiveFuelTag =
        facts.any { (key, value) ->
            key.startsWith("fuel:", ignoreCase = true) &&
                !key.equals("fuel:electricity", ignoreCase = true) &&
                !key.equals("fuel:adblue", ignoreCase = true) &&
                value.trim().lowercase().let { it == "yes" || it == "only" }
        }
    val hasE10InWide = widePrices.any { it.grade == FuelGrade.E10 }
    val filtered =
        widePrices.filter { entry ->
            val keys =
                if (!hasE10InWide && entry.grade == FuelGrade.Petrol95) {
                    entry.grade.osmKeys + "fuel:e10"
                } else {
                    entry.grade.osmKeys
                }
            val anyPositive = keys.any { key -> osmTagValue(facts, key).let { it == "yes" || it == "only" } }
            val anyNo = entry.grade.osmKeys.any { key -> osmTagValue(facts, key) == "no" } && !anyPositive
            if (anyNo) return@filter false
            if (hasPositiveFuelTag) anyPositive else true
        }
    if (filtered.isEmpty()) return null
    return FuelStationPrices(
        station =
            FuelStation(
                id = "${if (isMax) "max" else "list"}:${loaded.meta.country}",
                country = loaded.meta.country,
                lat = point.lat,
                lon = point.lon,
                brand = brand,
                name = name,
                address = address,
                prices = filtered,
            ),
        meta = loaded.meta,
        isCountryMax = isMax,
        isCountryList = !isMax,
        listCompanyLabel = listCompany?.label,
    )
}

/** Alias for [countryWidePricesForStation]. */
fun countryMaxPricesForStation(
    loaded: LoadedFuelCountry,
    point: GeoPoint,
    name: String? = null,
    brand: String? = null,
    address: String? = null,
    facts: Map<String, String> = emptyMap(),
    operator: String? = null,
): FuelStationPrices? = countryWidePricesForStation(loaded, point, name, brand, address, facts, operator)

/** Deterministic signature of `fuel:*` OSM tags in [facts] for cache-key invalidation. */
fun fuelTagSignature(facts: Map<String, String>): String =
    facts.entries
        .filter { (k, _) -> k.startsWith("fuel:", ignoreCase = true) }
        .sortedBy { it.key.lowercase() }
        .joinToString(",") { (k, v) -> "${k.lowercase()}=${v.trim().lowercase()}" }

/** Distance from another country within which an untagged border station withholds country-wide prices. */
internal const val COUNTRY_MAX_BORDER_MARGIN_METERS = 3_000.0

/** Returns an explicit lowercase ISO 3166-1 alpha-2 `addr:country` tag when present and valid. */
internal fun explicitFuelCountryCode(facts: Map<String, String>): String? =
    osmTagValue(facts, "addr:country")
        ?.takeIf { it.length == 2 && it[0] in 'a'..'z' && it[1] in 'a'..'z' }

/**
 * Looks up the country at [point] (honouring `addr:country` first, and withholding country-wide
 * prices without `addr:country` within 3 km of another country's border) and returns its
 * [FuelStationPrices] when that country is present in [countries] with `maxPrices` or `listPrices`.
 */
fun countryWidePricesAt(
    countries: Map<String, LoadedFuelCountry>,
    point: GeoPoint?,
    name: String? = null,
    brand: String? = null,
    address: String? = null,
    facts: Map<String, String> = emptyMap(),
    operator: String? = null,
): FuelStationPrices? {
    val pt = point ?: return null
    val explicitCc = explicitFuelCountryCode(facts)
    val cc =
        if (explicitCc != null) {
            explicitCc
        } else {
            val polyCc = CountryLanguages.countryCodeIfLoaded(pt)?.lowercase() ?: return null
            if (CountryLanguages.isNearAnotherCountryIfLoaded(pt, polyCc, COUNTRY_MAX_BORDER_MARGIN_METERS)) {
                return null
            }
            polyCc
        }
    val loaded = countries[cc] ?: return null
    if (!loaded.hasCountryWidePrices) return null
    return countryWidePricesForStation(
        loaded = loaded,
        point = pt,
        name = name,
        brand = brand,
        address = address,
        facts = facts,
        operator = operator,
    )
}

/** Alias for [countryWidePricesAt]. */
fun countryMaxPricesAt(
    countries: Map<String, LoadedFuelCountry>,
    point: GeoPoint?,
    name: String? = null,
    brand: String? = null,
    address: String? = null,
    facts: Map<String, String> = emptyMap(),
    operator: String? = null,
): FuelStationPrices? = countryWidePricesAt(countries, point, name, brand, address, facts, operator)

/** Normalizes a fuel price unit to `"L"`, `"kg"`, or `"m³"`, falling back to [defaultUnit]. */
internal fun normalizeFuelUnit(
    raw: String?,
    defaultUnit: String,
): String =
    when (raw?.trim()?.lowercase()) {
        "l" -> "L"
        "kg" -> "kg"
        "m³" -> "m³"
        else -> defaultUnit
    }

/**
 * Formats a fuel price in [currency] (`EUR` 3 decimals with `€`, `AUD` 3 decimals with `A$`,
 * `MXN` 2 decimals with `MX$`, `TWD` 2 decimals with `NT$`, `DKK` 2 decimals with `kr`, `ISK` 1
 * decimal with `ISK`, others 2 decimals with ISO code).
 */
fun formatFuelPrice(
    price: Double,
    unit: String = "L",
    includeLiterUnit: Boolean = true,
    currency: String = "EUR",
): String {
    val safeUnit = normalizeFuelUnit(unit, defaultUnit = "L")
    val suffix = if (safeUnit == "L" && !includeLiterUnit) "" else "/$safeUnit"
    val code = currency.trim().uppercase().ifEmpty { "EUR" }
    if (code == "EUR" || code == "AUD") {
        val millis = (price * 1000.0).roundToLong().coerceAtLeast(0L)
        val whole = millis / 1000L
        val frac = (millis % 1000L).toString().padStart(3, '0')
        val symbol = if (code == "AUD") "A$" else "€"
        return "$symbol$whole.$frac$suffix"
    }
    if (code == "ISK") {
        val tenths = (price * 10.0).roundToLong().coerceAtLeast(0L)
        val whole = tenths / 10L
        val frac = tenths % 10L
        return "$whole.$frac ISK$suffix"
    }
    val cents = (price * 100.0).roundToLong().coerceAtLeast(0L)
    val whole = cents / 100L
    val frac = (cents % 100L).toString().padStart(2, '0')
    return when (code) {
        "DKK" -> "$whole.$frac kr$suffix"
        "MXN" -> "MX\$$whole.$frac$suffix"
        "TWD" -> "NT\$$whole.$frac$suffix"
        else -> "$whole.$frac $code$suffix"
    }
}

/** Formats a fuel price in euros with 3 decimal places without JVM-only formatters. */
fun formatEuroPrice(
    price: Double,
    unit: String = "L",
    includeLiterUnit: Boolean = true,
): String = formatFuelPrice(price, unit, includeLiterUnit, currency = "EUR")

/** Formats a price timestamp in the station's local time zone (`"Today 08:00"`, `"Yesterday 19:30"`, or `"22 Oct, 09:08"`). */
fun formatFuelTimestamp(
    epochSec: Long,
    nowEpochSec: Long,
    timeZone: TimeZone,
): String {
    val dt = Instant.fromEpochSeconds(epochSec.coerceIn(0L, MAX_FUEL_EPOCH_SEC)).toLocalDateTime(timeZone)
    val nowDt = Instant.fromEpochSeconds(nowEpochSec.coerceIn(0L, MAX_FUEL_EPOCH_SEC)).toLocalDateTime(timeZone)
    val hh = dt.hour.toString().padStart(2, '0')
    val mm = dt.minute.toString().padStart(2, '0')
    val timePart = "$hh:$mm"
    return when (dt.date) {
        nowDt.date -> {
            "Today $timePart"
        }

        nowDt.date.minus(1, DateTimeUnit.DAY) -> {
            "Yesterday $timePart"
        }

        else -> {
            val month = MONTH_SHORT[dt.month.ordinal]
            if (dt.year != nowDt.year) "${dt.day} $month ${dt.year}" else "${dt.day} $month, $timePart"
        }
    }
}

private val MONTH_SHORT =
    listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/**
 * Concise single-line fuel price summary for search and along-route rows, putting [preferredGrade]
 * first when available and marking stale prices with `Old`.
 */
fun fuelSummaryText(
    prices: FuelStationPrices,
    preferredGrade: FuelGrade?,
    nowEpochSec: Long,
): String? {
    val shown = ArrayList<FuelPriceEntry>(2)
    val preferred = preferredGrade?.let { prices.bestPriceFor(it) }
    if (preferred != null) shown += preferred
    for (grade in FUEL_FALLBACK_GRADES) {
        if (shown.size >= 2) break
        if (shown.any { it.grade == grade }) continue
        prices.bestPriceFor(grade)?.let { shown += it }
    }
    if (shown.isEmpty()) {
        prices.orderedPrices().firstOrNull()?.let { shown += it }
    }
    if (shown.isEmpty()) return null
    val parts =
        shown.map { entry ->
            val oldTag = if (entry.isOld(prices.meta, nowEpochSec)) " (Old)" else ""
            "${entry.grade.label} ${entry.formattedPrice(includeLiterUnit = false)}$oldTag"
        }
    val joined = parts.joinToString(" · ")
    val listPrefix = prices.effectiveListCompanyLabel?.let { "$it list: " } ?: "List: "
    return when {
        prices.isCountryMax -> "At most: $joined"
        prices.isCountryList -> "$listPrefix$joined"
        else -> joined
    }
}

/**
 * Ordered list of distinct grades with at least one station-level pump price across [pricesList],
 * prioritizing common driver fuels. Country-wide prices (`isCountryWide`) are excluded so they
 * never enable the **Cheapest** sort chip on their own.
 */
fun availableFuelGrades(pricesList: List<FuelStationPrices>): List<FuelGrade> {
    val present =
        pricesList
            .asSequence()
            .filter { !it.isCountryWide }
            .flatMap { sp -> sp.station.prices }
            .mapTo(LinkedHashSet()) { it.grade }
    return FuelGrade.entries.filter { it in present }
}

/**
 * Word edges and digits beside non-ASCII text differ between the JVM and Android: the JVM's `\b` (since Java 19) and
 * `\d` know only ASCII letters and digits, Android's (ICU) every letter and digit, so the host tests would pass on
 * queries a phone reads otherwise (`sans plombé`, `ulp ٩٥`). Fuel-word patterns are written with `\b` and `\d` and
 * compiled with both spelled out close to how Android reads them (not ICU's skipping of format characters such as a
 * left-to-right mark), the same on every platform.
 */
private fun queryRegex(pattern: String): Regex = Regex(pattern.replace("""\b""", UNICODE_WORD_EDGE).replace("""\d""", """\p{Nd}"""))

// ICU's word character: a letter, mark, decimal digit, connector (`_`) or zero-width (non-)joiner.
private const val WORD_CHAR = "[\\p{L}\\p{M}\\p{Nd}\\p{Pc}\u200C\u200D]"

private const val UNICODE_WORD_EDGE = "(?:(?<=$WORD_CHAR)(?!$WORD_CHAR)|(?<!$WORD_CHAR)(?=$WORD_CHAR))"

private val ICELANDIC_PETROL_QUERY_REGEX = queryRegex("""\bbens[ií]n\b""")

/**
 * Petrol 91 as its own fuel word ("ULP", "ULP91", "unleaded 91", "RON 91"), never a bare 91: a postcode, house
 * or road number ("station 91000", "N91") must not pick a grade that most countries do not sell. ULP with another
 * grade (`ULP 98`, `95 ULP`) or premium (`premium ULP`) is that grade.
 */
private val PETROL_91_QUERY_REGEX =
    queryRegex(
        """(?<!premium[\s-])(?<!9[58][\s-])\bulp(?:[\s-]*91)?\b(?![\s-]*\d)(?![\s-]+premium)|""" +
            """\b(?:petrol|gasolina|unleaded|octane|ron|aki)\s*91\b""",
    )

private val PETROL_92_QUERY_REGEX =
    queryRegex("""(?<!\d)92無鉛(?:汽油)?|\b(?:ulp[\s-]*|(?:petrol|gasolina|unleaded|octane|ron|aki)\s*)92\b""")

private val CHINESE_PETROL_95_QUERY_REGEX = queryRegex("""(?<!\d)95無鉛(?:汽油)?""")
private val CHINESE_PETROL_98_QUERY_REGEX = queryRegex("""(?<!\d)98無鉛(?:汽油)?""")

/**
 * Words for unleaded petrol without a grade ("unleaded", "ULP", "sans plomb", "bleifrei", "essence" but not "station
 * essence", "station d'essence" or "pompe à essence", the station): they ask for petrol ([REGULAR_PETROL_GRADES]), never Diesel.
 * ULP reaches this only where no Petrol 91 is sold; where it is, [PETROL_91_QUERY_REGEX] picks 91 whatever the car.
 */
private val UNLEADED_QUERY_REGEX =
    queryRegex(
        """\b(?:unleaded|ulp(?:[\s-]*9[12])?|sans[\s-]+plomb|sin[\s-]+plomo|sem[\s-]+chumbo|senza[\s-]+piombo|bleifrei|blyfri|""" +
            """bencin)\b|(?<!station[\s-])(?<!stations[\s-])(?<!d')(?<!d’)(?<!à\s)(?<!a\s)\bessence\b""",
    )

/**
 * A word for petrol without a grade picks the vehicle's petrol grade when it is sold (an E10 or 98 car), else the
 * lowest grade sold, the regular one: Petrol 87 in Mexico, 91 in Australia (ULP; 95 there is premium), 92 in Taiwan,
 * else 95 and E10.
 */
private val REGULAR_PETROL_GRADES =
    listOf(FuelGrade.Petrol87, FuelGrade.Petrol91, FuelGrade.Petrol92, FuelGrade.Petrol95, FuelGrade.E10)

private val PETROL_GRADES = REGULAR_PETROL_GRADES + listOf(FuelGrade.Petrol98, FuelGrade.Petrol100)

/** Petrol 87 / Magna / regular as its own fuel word, never a bare 87. */
private val PETROL_87_QUERY_REGEX = queryRegex("""\bmagna\b|\bregular\b|\b(?:petrol|gasolina|unleaded|octane|ron|aki)\s*87\b""")

/**
 * Petrol 98 / 95 as their own fuel words (`super 98`, `SP-95`, `Euro 95`, `sin plomo 95`, `98 oktan`, `95 E5`), or as
 * a number on its own beside petrol station words ([asksLoneGrade]), so a postcode (`98000 Monaco`), a road (`A95`,
 * `I-95`) or a house number picks no grade.
 */
private const val PETROL_WORDS_EITHER_SIDE =
    """super[\s-]*plus|eurosuper|super|e5|octane|oktan|ron|petrol|nafta|unleaded|pulp|ulp|essence|benzin|benzina|bencin|bens[ií]n|""" +
        """blyfri|bleifrei|gasolina|sans[\s-]+plomb|sin[\s-]+plomo|sem[\s-]+chumbo|senza[\s-]+piombo"""

// After the number, `SP` is a state (`Rua Augusta 95 SP`), `Euro` a price, `premium` a shop (`95 Premium Outlets`) and
// `gas` beside other words a street or a road (`95 Gas Street`, `I 95 gas`), so they count only before it, and `95 gas`
// only as the whole query.
private const val PETROL_WORDS_BEFORE_GRADE = "sp|euro|premium|gas|$PETROL_WORDS_EITHER_SIDE"

// The number after a fuel word, or followed by one but not glued to a road's letter (`I-95 unleaded`).
private fun petrolGradeQueryPattern(grade: Int): String =
    """\b(?:$PETROL_WORDS_BEFORE_GRADE)[\s-]*$grade\b|""" +
        """(?<![\p{L}\p{N}-])$grade[\s-]*(?:$PETROL_WORDS_EITHER_SIDE)\b|^$grade[\s-]*gas$"""

private val PETROL_98_QUERY_REGEX = queryRegex(petrolGradeQueryPattern(98))

/** Words that only ask for places near the phone, as in `95 near me`. */
private val NEAR_ME_WORDS = setOf("near", "nearby", "nearest", "closest", "around", "here")

private val QUERY_WORD_SPLIT = Regex("""\s+""")

/**
 * Whether [q] names [grade] as a word of its own with nothing else but words for petrol stations
 * ([namesFuelStations]: `fuel 95`, `Tankstelle 98`, `95 gas station`) or near-me words (`95 near me`). A number glued to
 * letters or digits (`A95`, `I-95`, `98000`) or beside any other word (`Shell Route 98`) is a road, postcode or address.
 */
private fun asksLoneGrade(
    q: String,
    grade: String,
): Boolean {
    // "me" only counts after "near": `ME 95` is a road in Maine.
    val words = q.replace("near me", " ").split(QUERY_WORD_SPLIT).map { word -> word.trim { !it.isLetterOrDigit() } }
    if (grade !in words) return false
    val rest = words.filter { it.isNotEmpty() && it != grade && it !in NEAR_ME_WORDS }
    return rest.isEmpty() || namesFuelStations(rest.joinToString(" "))
}

/**
 * Petrol 95 also by `E5` alone, the European pump label for it, and by Australia's premium unleaded (`PULP`,
 * `premium unleaded`, `ULP premium`; in Mexico `premium` is Petrol 91 first).
 */
private val PETROL_95_QUERY_REGEX =
    queryRegex(
        """\be5\b|\bpulp\b|\bpremium[\s-]+(?:unleaded|ulp)\b|\b(?:unleaded|ulp)[\s-]+premium\b|""" +
            petrolGradeQueryPattern(95),
    )

/** Mexican Premium gasoline (`"premium"` / `"gasolina premium"`), matched only where Petrol 87 coexists. */
private val MX_PREMIUM_QUERY_REGEX = queryRegex("""\b(?:gasolina\s+)?premium\b""")

/** Grades shown, in this order, when a station has no price for the grade the user looks for. */
internal val FUEL_FALLBACK_GRADES =
    listOf(
        FuelGrade.Diesel,
        FuelGrade.Petrol95,
        FuelGrade.E10,
        FuelGrade.Petrol98,
        FuelGrade.Petrol91,
        FuelGrade.Petrol92,
        FuelGrade.Petrol87,
        FuelGrade.Lpg,
        FuelGrade.Cng,
    )

/**
 * Picks the best default [FuelGrade] for a fuel query (`"lpg"`, `"petrol 95"`, etc.), consulting
 * [preferredFuel] (from My vehicle) when neither [requiredFactKeys] nor [query] names a fuel, and first among the
 * petrol grades when [query] names petrol without a grade (a bare ULP is Petrol 91 where it is sold, whatever the car).
 * Returns null when the named or vehicle fuel has no prices in [available] instead of falling back
 * to Diesel.
 */
fun preferredFuelGradeForQuery(
    query: String,
    available: List<FuelGrade>,
    requiredFactKeys: Set<String> = emptySet(),
    preferredFuel: String? = null,
): FuelGrade? {
    if (available.isEmpty()) return null
    // Every space, also a no-break one from a keyboard or a paste (`sans plomb`), is a plain space: the JVM's `\s`
    // takes only ASCII ones, Android's all, and `contains("petrol station")` only the plain one.
    val q =
        query
            .trim()
            .lowercase()
            .map { if (it.isWhitespace()) ' ' else it }
            .joinToString("")
    val normalizedPreferred =
        preferredFuel
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { if (it.startsWith("fuel:")) it else "fuel:$it" }
    val vehicleCandidates =
        normalizedPreferred?.let { key ->
            when (key) {
                "fuel:octane_91" -> listOf(FuelGrade.Petrol91, FuelGrade.Petrol92)
                "fuel:octane_92" -> listOf(FuelGrade.Petrol92, FuelGrade.Petrol91)
                else -> FuelGrade.entries.filter { key in it.osmKeys }
            }
        }
    val explicitCandidates: List<FuelGrade>? =
        when {
            "fuel:lpg" in requiredFactKeys ||
                "fuel:lpg=yes" in requiredFactKeys ||
                "fuel=lpg" in requiredFactKeys ||
                q.contains("lpg") ||
                q.contains("autogas") ||
                q.contains("gpl") ||
                q.contains("glp") -> {
                listOf(FuelGrade.Lpg)
            }

            "fuel:cng" in requiredFactKeys || q.contains("cng") || q.contains("metano") || q.contains("gnv") -> {
                listOf(FuelGrade.Cng, FuelGrade.CngM3)
            }

            "fuel:biodiesel" in requiredFactKeys || q.contains("biodiesel") -> {
                listOf(FuelGrade.Biodiesel)
            }

            "fuel:diesel" in requiredFactKeys ||
                "fuel:HGV_diesel" in requiredFactKeys ||
                q.contains("diesel") ||
                q.contains("diésel") ||
                q.contains("dísel") ||
                q.contains("disel") ||
                q.contains("gazole") ||
                q.contains("gasolio") ||
                q.contains("gasoleo") ||
                q.contains("dizel") ||
                q.contains("柴油") -> {
                listOf(FuelGrade.Diesel, FuelGrade.DieselPlus)
            }

            "fuel:octane_98" in requiredFactKeys ||
                PETROL_98_QUERY_REGEX.containsMatchIn(q) ||
                CHINESE_PETROL_98_QUERY_REGEX.containsMatchIn(q) ||
                asksLoneGrade(q, "98") -> {
                listOf(FuelGrade.Petrol98)
            }

            "fuel:octane_100" in requiredFactKeys ||
                q.contains("octane 100") ||
                q.contains("petrol 100") ||
                q.contains("super 100") -> {
                listOf(FuelGrade.Petrol100)
            }

            "fuel:e85" in requiredFactKeys || q.contains("e85") -> {
                listOf(FuelGrade.E85)
            }

            "fuel:lng" in requiredFactKeys || q.contains("lng") -> {
                listOf(FuelGrade.Lng)
            }

            "fuel:hydrogen" in requiredFactKeys || q.contains("hydrogen") -> {
                listOf(FuelGrade.H2)
            }

            "fuel:hvo" in requiredFactKeys || q.contains("hvo") -> {
                listOf(FuelGrade.Hvo)
            }

            "fuel:adblue" in requiredFactKeys || q.contains("adblue") -> {
                listOf(FuelGrade.AdBlue)
            }

            "fuel:e10" in requiredFactKeys || q.contains("e10") -> {
                listOf(FuelGrade.E10, FuelGrade.Petrol95)
            }

            // A Petrol 92 / 91 / 87 word where nobody sells it falls through to petrol or the defaults.
            "fuel:octane_92" in requiredFactKeys ||
                (
                    (PETROL_92_QUERY_REGEX.containsMatchIn(q) || asksLoneGrade(q, "92")) &&
                        (FuelGrade.Petrol92 in available || FuelGrade.Petrol91 in available)
                ) -> {
                listOf(FuelGrade.Petrol92, FuelGrade.Petrol91)
            }

            "fuel:octane_91" in requiredFactKeys ||
                (
                    (
                        PETROL_91_QUERY_REGEX.containsMatchIn(q) ||
                            (FuelGrade.Petrol87 in available && MX_PREMIUM_QUERY_REGEX.containsMatchIn(q))
                    ) &&
                        (FuelGrade.Petrol91 in available || FuelGrade.Petrol92 in available)
                ) -> {
                listOf(FuelGrade.Petrol91, FuelGrade.Petrol92)
            }

            "fuel:octane_87" in requiredFactKeys ||
                (PETROL_87_QUERY_REGEX.containsMatchIn(q) && FuelGrade.Petrol87 in available) -> {
                listOf(FuelGrade.Petrol87)
            }

            "fuel:octane_95" in requiredFactKeys ||
                "fuel:e5" in requiredFactKeys ||
                PETROL_95_QUERY_REGEX.containsMatchIn(q) ||
                CHINESE_PETROL_95_QUERY_REGEX.containsMatchIn(q) ||
                asksLoneGrade(q, "95") -> {
                listOf(FuelGrade.Petrol95, FuelGrade.E10)
            }

            UNLEADED_QUERY_REGEX.containsMatchIn(q) ||
                (
                    !q.contains("petrol station") &&
                        (
                            q.contains("petrol") ||
                                q.contains("benzin") ||
                                ICELANDIC_PETROL_QUERY_REGEX.containsMatchIn(q) ||
                                q.contains("benzina") ||
                                q.contains("gasolina") ||
                                q.contains("無鉛") ||
                                q.contains("汽油")
                        )
                ) -> {
                vehicleCandidates.orEmpty().filter { it in PETROL_GRADES } + REGULAR_PETROL_GRADES
            }

            else -> {
                FuelGrade.entries.filter { grade -> grade.osmKeys.any { it in requiredFactKeys } }.ifEmpty { null }
            }
        }
    if (explicitCandidates != null) {
        return explicitCandidates.firstOrNull { it in available }
    }
    if (vehicleCandidates != null) {
        return vehicleCandidates.firstOrNull { it in available }
    }
    return FUEL_FALLBACK_GRADES.firstOrNull { it in available } ?: available.firstOrNull()
}
