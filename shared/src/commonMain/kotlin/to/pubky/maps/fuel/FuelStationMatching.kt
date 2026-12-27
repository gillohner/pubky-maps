package to.pubky.maps.fuel

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.distanceMeters

/** Maximum distance (in meters) allowed when matching an official fuel station with a matching brand. */
internal const val MAX_BRAND_MATCH_METERS = 150.0

/** Maximum distance (in meters) allowed when one side has no brand (e.g. France). */
internal const val MAX_DISTANCE_ONLY_MATCH_METERS = 100.0

/** Maximum distance (in meters) allowed when both sides explicitly name different brands. */
internal const val MAX_BRAND_CONFLICT_METERS = 20.0

private const val BRAND_MATCH_SCORE_BONUS = 200.0

private val BRAND_STRIP_SUFFIXES =
    setOf(
        "s.p.a.",
        "spa",
        "s.r.l.",
        "srl",
        "d.o.o.",
        "doo",
        "gmbh",
        "sas",
        "s.a.",
        "sa",
        "ag",
        "s.l.",
        "sl",
        "lda",
        "station",
        "service",
        "tankstelle",
        "diskont",
        "estacion",
        "gasolinera",
        "area",
        "di",
        "servizio",
        "posto",
        "de",
        "des",
        "du",
        "la",
        "le",
        "d",
        "e.s.",
    )

private val BRAND_ALIASES =
    mapOf(
        "agip" to "eni",
        "agip eni" to "eni",
        "enimoov" to "eni",
        "totalenergies" to "total",
        "total access" to "total",
        "totalenergies access" to "total",
        "cepsa" to "moeve",
        "e.leclerc" to "leclerc",
        "systeme u" to "u",
        "super u" to "u",
        "hyper u" to "u",
        "italiana petroli" to "ip",
        "api" to "ip",
        "api ip" to "ip",
        "exxon" to "esso",
        "es" to "esso",
        "turmol" to "turmol",
        "avanti" to "omv",
        "mol & ina" to "mol",
    )

/** One OpenStreetMap fuel station candidate for 1-to-1 matching against official price stations. */
data class OsmFuelCandidate(
    val key: String,
    val point: GeoPoint,
    val name: String? = null,
    val brand: String? = null,
    val operator: String? = null,
)

/** Result of matching [OsmFuelCandidate]s against a list of [FuelStation]s. */
data class FuelMatchResult(
    val matchedByOsmKey: Map<String, FuelStationPrices>,
    val unmatchedStations: List<FuelStationPrices>,
)

/** Normalizes a fuel station brand/operator string for comparison across OSM and national feeds. */
internal fun normalizeFuelBrand(raw: String?): String? {
    val cleaned =
        raw
            ?.trim()
            ?.lowercase()
            ?.let(::stripAccents)
            ?.replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
    BRAND_ALIASES[cleaned]?.let { return it }
    val tokens =
        cleaned
            .split(' ')
            .filter { it.isNotEmpty() && it !in BRAND_STRIP_SUFFIXES }
    if (tokens.isEmpty()) return null
    val joined = tokens.joinToString(" ")
    BRAND_ALIASES[joined]?.let { return it }
    // Check if the first token is a well-known brand alias (e.g. "Petrol Ljubljana" -> "petrol").
    return BRAND_ALIASES[tokens.first()] ?: joined
}

/** True when normalized brands [a] and [b] agree (equal or one contains the other as whole word). */
internal fun fuelBrandsMatch(
    a: String?,
    b: String?,
): Boolean {
    if (a == null || b == null) return false
    if (a == b) return true
    val wordsA = a.split(' ').filter { it.length >= 2 }
    val wordsB = b.split(' ').filter { it.length >= 2 }
    return wordsA.any { it in wordsB }
}

private fun stripAccents(text: String): String =
    buildString(text.length) {
        for (ch in text) {
            append(
                when (ch) {
                    'à', 'á', 'â', 'ã', 'ä', 'å' -> 'a'
                    'ç', 'č', 'ć' -> 'c'
                    'è', 'é', 'ê', 'ë' -> 'e'
                    'ì', 'í', 'î', 'ï' -> 'i'
                    'ñ' -> 'n'
                    'ò', 'ó', 'ô', 'õ', 'ö' -> 'o'
                    'š' -> 's'
                    'ù', 'ú', 'û', 'ü' -> 'u'
                    'ý', 'ÿ' -> 'y'
                    'ž' -> 'z'
                    'đ' -> 'd'
                    else -> ch
                },
            )
        }
    }

private fun matchScore(
    osmPoint: GeoPoint,
    osmBrands: List<String>,
    station: FuelStation,
): Double? {
    // Cheap degree-delta pre-filter avoids trig Haversine and brand normalization on ~20k country stations.
    if (kotlin.math.abs(osmPoint.lat - station.lat) > 0.0025 || kotlin.math.abs(osmPoint.lon - station.lon) > 0.006) {
        return null
    }
    val dist = distanceMeters(osmPoint, station.point)
    if (dist > MAX_BRAND_MATCH_METERS) return null
    val stationBrands = listOfNotNull(normalizeFuelBrand(station.brand), normalizeFuelBrand(station.name)).distinct()
    val hasBrandMatch = osmBrands.any { ob -> stationBrands.any { sb -> fuelBrandsMatch(ob, sb) } }
    if (hasBrandMatch) {
        return dist - BRAND_MATCH_SCORE_BONUS
    }
    if (osmBrands.isEmpty() || stationBrands.isEmpty()) {
        return if (dist <= MAX_DISTANCE_ONLY_MATCH_METERS) dist else null
    }
    // Both sides specify distinct brands: only match if virtually co-located (e.g. rebranded station).
    return if (dist <= MAX_BRAND_CONFLICT_METERS) dist else null
}

/**
 * Matches [osmCandidates] to official stations from [countries] 1-to-1 by distance and brand, and
 * returns unmatched official stations so they can be shown as their own map pins.
 */
fun matchFuelStations(
    osmCandidates: List<OsmFuelCandidate>,
    countries: Map<String, LoadedFuelCountry>,
): FuelMatchResult {
    if (countries.isEmpty()) return FuelMatchResult(emptyMap(), emptyList())
    val allOfficial =
        countries.values.flatMap { loaded ->
            loaded.stations.map { st -> FuelStationPrices(st, loaded.meta) }
        }
    if (allOfficial.isEmpty()) return FuelMatchResult(emptyMap(), emptyList())

    val pairs = ArrayList<Triple<Double, Int, Int>>()
    for (i in osmCandidates.indices) {
        val cand = osmCandidates[i]
        val osmBrands =
            listOfNotNull(
                normalizeFuelBrand(cand.brand),
                normalizeFuelBrand(cand.operator),
                normalizeFuelBrand(cand.name),
            ).distinct()
        for (j in allOfficial.indices) {
            val score = matchScore(cand.point, osmBrands, allOfficial[j].station) ?: continue
            pairs += Triple(score, i, j)
        }
    }
    pairs.sortBy { it.first }

    val matchedOsm = HashSet<Int>()
    val matchedOfficial = HashSet<Int>()
    val byOsmKey = LinkedHashMap<String, FuelStationPrices>()
    for ((_, i, j) in pairs) {
        if (i in matchedOsm || j in matchedOfficial) continue
        matchedOsm += i
        matchedOfficial += j
        byOsmKey[osmCandidates[i].key] = allOfficial[j]
    }
    val unmatched =
        allOfficial.indices
            .filter { it !in matchedOfficial }
            .map { allOfficial[it] }
    return FuelMatchResult(byOsmKey, unmatched)
}

/** Finds the single best matching official station for an opened OSM fuel station. */
fun matchSingleFuelStation(
    point: GeoPoint,
    name: String?,
    brand: String?,
    operator: String?,
    loaded: LoadedFuelCountry,
): FuelStationPrices? {
    val osmBrands =
        listOfNotNull(
            normalizeFuelBrand(brand),
            normalizeFuelBrand(operator),
            normalizeFuelBrand(name),
        ).distinct()
    var bestScore = Double.POSITIVE_INFINITY
    var bestStation: FuelStation? = null
    for (station in loaded.stations) {
        val score = matchScore(point, osmBrands, station) ?: continue
        if (score < bestScore) {
            bestScore = score
            bestStation = station
        }
    }
    return bestStation?.let { FuelStationPrices(it, loaded.meta) }
}
