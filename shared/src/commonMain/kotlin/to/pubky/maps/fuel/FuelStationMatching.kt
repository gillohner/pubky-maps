package to.pubky.maps.fuel

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.selectGreedyOneToOne
import to.pubky.maps.search.distanceMeters

/** Maximum distance (in meters) allowed when matching an official fuel station with a matching brand. */
internal const val MAX_BRAND_MATCH_METERS = 150.0

/** Maximum distance (in meters) allowed when one side has no brand (e.g. France). */
internal const val MAX_DISTANCE_ONLY_MATCH_METERS = 100.0

/** Radius within which a second official station blocks an unbranded single-station match. */
internal const val AMBIGUOUS_SECOND_STATION_METERS = 200.0

private const val BRAND_MATCH_SCORE_BONUS = 200.0

private val BRAND_STRIP_SUFFIXES =
    setOf(
        "s.p.a.",
        "spa",
        "s.r.l.",
        "srl",
        "d.o.o.",
        "doo",
        "d.d.",
        "dd",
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
        "b.p.",
        "ehf",
        "hf",
        "pty",
        "ltd",
        "cv",
        "rl",
    )

private val UNBRANDED_VALUES =
    setOf(
        "pompe bianche",
        "pompa bianca",
        "generico",
        "independent",
        "independiente",
        "independant",
        "sin rotulo",
        "sans enseigne",
        "no brand",
        "none",
        "unknown",
        "bensinstod",
        "-",
    )

private val BRAND_ALIASES: Map<String, String> =
    mapOf(
        "agip" to "eni",
        "agip eni" to "eni",
        "enimoov" to "eni",
        "enilive" to "eni",
        "eni fuel" to "eni",
        "eni gutmann" to "eni",
        "eni24" to "eni",
        "eni" to "eni",
        "totalenergies" to "total",
        "total access" to "total",
        "totalenergies access" to "total",
        "total" to "total",
        "totalerg" to "totalerg",
        "total erg" to "totalerg",
        "cepsa" to "moeve",
        "moeve" to "moeve",
        "plenoil" to "plenergy",
        "plenergy" to "plenergy",
        "e.leclerc" to "leclerc",
        "e leclerc" to "leclerc",
        "leclerc" to "leclerc",
        "systeme u" to "u",
        "super u" to "u",
        "hyper u" to "u",
        "italiana petroli" to "ip",
        "api" to "ip",
        "api ip" to "ip",
        "ip" to "ip",
        "exxon" to "esso",
        "esso" to "esso",
        "turmol" to "turmol",
        "turmol quick" to "turmol",
        "avanti" to "omv",
        "omv" to "omv",
        "shell" to "shell",
        "shell austria" to "shell",
        "shell adria" to "shell",
        "shell express" to "shell",
        "shell reddy express" to "shell",
        "shell v power" to "shell",
        "reddy express" to "shell",
        "coles express" to "shell",
        "coral" to "shell",
        "coral croatia" to "shell",
        "ampol" to "ampol",
        "ampol foodary" to "ampol",
        "eg ampol" to "ampol",
        "amplify" to "ampol",
        "caltex" to "caltex",
        "caltex star mart" to "caltex",
        "7 eleven" to "7 eleven",
        "united petroleum" to "united",
        "liberty oil" to "liberty",
        "puma" to "puma",
        "puma energy" to "puma",
        "vibe service station" to "vibe",
        "atlas fuel" to "atlas",
        "solo oil" to "solo",
        "u go" to "ugo",
        "fastfuel 24 7" to "fastfuel 24 7",
        "fast fuel 24 7" to "fastfuel 24 7",
        "metro petroleum" to "metro petroleum",
        "better choice" to "better choice",
        "petro fuels" to "petro fuels",
        "burk" to "burk",
        "astron" to "astron",
        "x convenience" to "x convenience",
        "fdwa" to "fdwa",
        "ior" to "ior",
        "wa fuels" to "wa fuels",
        "bp" to "bp",
        "q8" to "q8",
        "kuwait petroleum" to "q8",
        "f24" to "f24",
        "ok" to "ok",
        "ok plus" to "ok",
        "ok benzin" to "ok",
        "atlantsolia" to "atlantsolia",
        "costco" to "costco",
        "costco iceland" to "costco",
        "n1" to "n1",
        "olis" to "olis",
        "oliuverzlun islands" to "olis",
        "oliuverslun islands" to "olis",
        "orkan" to "orkan",
        "orkan x" to "orkan",
        "skeljungur" to "orkan",
        "repsol" to "repsol",
        "galp" to "galp",
        "tamoil" to "tamoil",
        "avia" to "avia",
        "avia xpress" to "avia",
        "jet" to "jet",
        "petrol" to "petrol",
        "petrol ljubljana" to "petrol",
        "petrol d d ljubljana" to "petrol",
        "mol" to "mol",
        "ina" to "ina",
        "ina industrija nafte" to "ina",
        "tifon" to "tifon",
        "lukoil" to "lukoil",
        "lukoil croatia" to "lukoil",
        "carrefour" to "carrefour",
        "intermarche" to "intermarche",
        "auchan" to "auchan",
        "alcampo" to "alcampo",
        "bonarea" to "bonarea",
        "campsa" to "campsa",
        "petronor" to "petronor",
        "disa" to "disa",
        "ballenoil" to "ballenoil",
        "petroprix" to "petroprix",
        "prio" to "prio",
        "alves bandeira" to "alves bandeira",
        "pingo doce" to "pingo doce",
        "oz energia" to "oz energia",
        "rede energia" to "rede energia",
        "socar" to "socar",
        "genol" to "genol",
        "lagerhaus" to "lagerhaus",
        "hofer" to "hofer",
        "diskont" to "diskont",
        "retitalia" to "retitalia",
        "europam" to "europam",
        "energas" to "energas",
        "giap" to "giap",
        "keropetrol" to "keropetrol",
        "vega" to "vega",
        "costantin" to "costantin",
        "beyfin" to "beyfin",
        "conad" to "conad",
        "sarni oil" to "sarni oil",
        "san marco petroli" to "san marco petroli",
        "meroil" to "meroil",
        "petrocat" to "petrocat",
        "petrocat directe" to "petrocat",
        "oilprix" to "oilprix",
        "b oil" to "b oil",
        "esclatoil" to "esclatoil",
        "valcarce" to "valcarce",
        "agla" to "agla",
        "beroil" to "beroil",
        "eroski" to "eroski",
        "naturgy" to "naturgy",
        "logo" to "logo",
        "m energija" to "maxen",
        "maxen" to "maxen",
        "adria oil" to "adria oil",
        "ktc" to "ktc",
        "coil" to "coil",
        "toil" to "toil",
        "aquila" to "aquila",
        "sommese petroli" to "sommese petroli",
        "itala petroli" to "itala petroli",
        "migliorgas" to "miglior gas",
        "miglior gas" to "miglior gas",
        "f leitner" to "f leitner",
        "staroil" to "staroil",
        "elan" to "elan",
        "dyneff" to "dyneff",
        "casino" to "casino",
        "cora" to "cora",
        "pemex" to "pemex",
        "oxxo gas" to "oxxo gas",
        "petromax" to "petro seven",
        "petro seven" to "petro seven",
        "petro 7" to "petro seven",
        "g500" to "g500",
        "hidrosina" to "hidrosina",
        "rendichicas" to "rendichicas",
        "orsan" to "orsan",
        "corpogas" to "corpogas",
        "servifacil" to "servifacil",
        "valero" to "valero",
        "chevron" to "chevron",
        "fullgas" to "fullgas",
        "la gas" to "la gas",
        "redpetrol" to "redpetrol",
        "akron" to "akron",
        "windstar" to "windstar",
        "combu express" to "combu express",
        "grupo octano" to "grupo octano",
    )

private val EXACT_BRAND_OR_OPERATOR_ALIASES: Map<String, String> =
    mapOf(
        "ob" to "ob",
        "solo" to "solo",
        "ugo" to "ugo",
        "peak" to "peak",
        "united" to "united",
        "oxxo" to "oxxo gas",
        "gulf" to "gulf",
        "arco" to "arco",
        // Common words in other languages ("Mobil" in German, "Gull" in Icelandic): a brand only as the whole tag.
        "liberty" to "liberty",
        "vibe" to "vibe",
        "atlas" to "atlas",
        "gull" to "gull",
        "mobil" to "mobil",
    )

private val MULTI_BRAND_ALIASES: Map<String, Set<String>> =
    mapOf(
        "mol ina" to setOf("mol", "ina"),
        "genol lagerhaus" to setOf("genol", "lagerhaus"),
        "bp lagerhaus" to setOf("bp", "lagerhaus"),
    )

private val KNOWN_BRAND_PHRASES: List<String> =
    (BRAND_ALIASES.keys + MULTI_BRAND_ALIASES.keys)
        .distinct()
        .sortedByDescending { it.length }

/** One OpenStreetMap fuel station candidate for 1-to-1 matching against official price stations. */
data class OsmFuelCandidate(
    val key: String,
    val point: GeoPoint,
    val name: String? = null,
    val brand: String? = null,
    val operator: String? = null,
)

/** Result of matching [OsmFuelCandidate]s against official [FuelStation]s. */
data class FuelMatchResult(
    val matchedByOsmKey: Map<String, FuelStationPrices>,
    val unmatchedStations: List<FuelStationPrices>,
    val stationsExamined: Int = 0,
)

private data class BrandSet(
    val brands: Set<String>,
    val conflictBrands: Set<String>,
)

private fun cleanBrandText(raw: String?): String? =
    raw
        ?.trim()
        ?.lowercase()
        ?.let(::stripAccents)
        ?.replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
        ?.replace(Regex("""\s+"""), " ")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

private fun canonicalizeKnownPhrase(
    phrase: String,
    includeExactBrandOrOperatorOnly: Boolean = false,
): Set<String>? {
    MULTI_BRAND_ALIASES[phrase]?.let { return it }
    BRAND_ALIASES[phrase]?.let { return setOf(it) }
    if (includeExactBrandOrOperatorOnly) {
        EXACT_BRAND_OR_OPERATOR_ALIASES[phrase]?.let { return setOf(it) }
    }
    return null
}

private fun knownBrandsInCleanText(
    cleaned: String,
    includeExactBrandOrOperatorOnly: Boolean = false,
): Set<String> {
    if (cleaned in UNBRANDED_VALUES) return emptySet()
    canonicalizeKnownPhrase(cleaned, includeExactBrandOrOperatorOnly)?.let { return it }
    val withoutGenericCategory =
        cleaned
            .replace(Regex("""\bpetrol stations?\b"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    if (withoutGenericCategory.isEmpty() || withoutGenericCategory in UNBRANDED_VALUES) return emptySet()
    canonicalizeKnownPhrase(withoutGenericCategory, includeExactBrandOrOperatorOnly)?.let { return it }
    val tokens = withoutGenericCategory.split(' ').filter { it.isNotEmpty() && it !in BRAND_STRIP_SUFFIXES }
    if (tokens.isEmpty()) return emptySet()
    val joined = tokens.joinToString(" ")
    canonicalizeKnownPhrase(joined, includeExactBrandOrOperatorOnly)?.let { return it }
    val padded = " $withoutGenericCategory "
    val found = LinkedHashSet<String>()
    for (phrase in KNOWN_BRAND_PHRASES) {
        if (padded.contains(" $phrase ")) {
            canonicalizeKnownPhrase(phrase)?.let { found.addAll(it) }
        }
    }
    return found
}

/** Normalizes a fuel station brand/operator string for comparison across OSM and national feeds. */
internal fun normalizeFuelBrand(raw: String?): String? {
    val cleaned = cleanBrandText(raw) ?: return null
    if (cleaned in UNBRANDED_VALUES) return null
    BRAND_ALIASES[cleaned]?.let { return it }
    EXACT_BRAND_OR_OPERATOR_ALIASES[cleaned]?.let { return it }
    val tokens = cleaned.split(' ').filter { it.isNotEmpty() && it !in BRAND_STRIP_SUFFIXES }
    if (tokens.isEmpty()) return null
    val joined = tokens.joinToString(" ")
    if (joined in UNBRANDED_VALUES) return null
    BRAND_ALIASES[joined]?.let { return it }
    EXACT_BRAND_OR_OPERATOR_ALIASES[joined]?.let { return it }
    val known = knownBrandsInCleanText(cleaned, includeExactBrandOrOperatorOnly = true)
    return known.firstOrNull() ?: joined
}

/** Extracts ONLY known brands from a station's [name], ignoring generic/place words. */
internal fun knownFuelBrandsFromName(name: String?): Set<String> {
    val cleaned = cleanBrandText(name) ?: return emptySet()
    return knownBrandsInCleanText(cleaned, includeExactBrandOrOperatorOnly = false)
}

private fun extractBrandSet(
    brand: String?,
    operator: String?,
    name: String?,
    useNameWhenBrandPresent: Boolean = true,
): BrandSet {
    val brands = LinkedHashSet<String>()
    val conflictBrands = LinkedHashSet<String>()

    fun addExplicit(
        raw: String?,
        alwaysConflictable: Boolean,
        suppressCanonicalBrands: Set<String> = emptySet(),
    ) {
        val cleaned = cleanBrandText(raw) ?: return
        if (cleaned in UNBRANDED_VALUES) return
        val known = knownBrandsInCleanText(cleaned, includeExactBrandOrOperatorOnly = true)
        if (known.isNotEmpty()) {
            val filtered = if (suppressCanonicalBrands.isEmpty()) known else known - suppressCanonicalBrands
            brands.addAll(filtered)
            conflictBrands.addAll(filtered)
        } else {
            val norm = normalizeFuelBrand(raw) ?: return
            if (norm in suppressCanonicalBrands) return
            brands.add(norm)
            if (alwaysConflictable) conflictBrands.add(norm)
        }
    }

    addExplicit(brand, alwaysConflictable = true)
    // OSM tags ÓB discount stations with brand=ÓB, operator=Olís (parent company); keep ÓB so
    // an ÓB station cannot match a nearby higher-priced Olís station.
    val suppressOperatorBrands = if ("ob" in brands) setOf("olis") else emptySet()
    addExplicit(operator, alwaysConflictable = false, suppressCanonicalBrands = suppressOperatorBrands)
    if (useNameWhenBrandPresent || brands.isEmpty()) {
        val fromName = knownFuelBrandsFromName(name)
        brands.addAll(fromName)
        conflictBrands.addAll(fromName)
    }
    return BrandSet(brands, conflictBrands)
}

/** True when normalized brands [a] and [b] agree (exact canonical equality after alias resolution). */
internal fun fuelBrandsMatch(
    a: String?,
    b: String?,
): Boolean {
    if (a == null || b == null) return false
    return a == b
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
                    'ò', 'ó', 'ô', 'õ', 'ö', 'ø' -> 'o'
                    'š' -> 's'
                    'ù', 'ú', 'û', 'ü' -> 'u'
                    'ý', 'ÿ' -> 'y'
                    'ž' -> 'z'
                    'đ', 'ð' -> 'd'
                    'þ' -> "th"
                    'æ' -> "ae"
                    else -> ch
                },
            )
        }
    }

private data class ScoredMatch(
    val score: Double,
    val isBrandMatch: Boolean,
)

private fun matchScore(
    osmPoint: GeoPoint,
    osmBrands: BrandSet,
    station: FuelStation,
): ScoredMatch? {
    // Cheap degree-delta pre-filter avoids trig Haversine and brand normalization on nearby candidates.
    if (kotlin.math.abs(osmPoint.lat - station.lat) > 0.0025 || kotlin.math.abs(osmPoint.lon - station.lon) > 0.006) {
        return null
    }
    val dist = distanceMeters(osmPoint, station.point)
    if (dist > MAX_BRAND_MATCH_METERS) return null
    val stationBrands =
        extractBrandSet(
            brand = station.brand,
            operator = null,
            name = station.name,
            useNameWhenBrandPresent = false,
        )
    val hasBrandMatch = osmBrands.brands.any { it in stationBrands.brands }
    if (hasBrandMatch) {
        return ScoredMatch(dist - BRAND_MATCH_SCORE_BONUS, isBrandMatch = true)
    }
    // A conflict of two known (or explicitly tagged) brands never matches, even when co-located.
    if (osmBrands.conflictBrands.isNotEmpty() && stationBrands.conflictBrands.isNotEmpty()) {
        return null
    }
    return if (dist <= MAX_DISTANCE_ONLY_MATCH_METERS) ScoredMatch(dist, isBrandMatch = false) else null
}

private data class MatchPair(
    val score: Double,
    val isBrandMatch: Boolean,
    val candIndex: Int,
    val officialKey: String,
)

/**
 * Matches [osmCandidates] to official stations from [countries] 1-to-1 by distance and brand using
 * each country's spatial [FuelStationGrid], returning unmatched official stations in [unmatchedBox]
 * (or [unmatchedPoints] for corridor searches).
 */
fun matchFuelStations(
    osmCandidates: List<OsmFuelCandidate>,
    countries: Map<String, LoadedFuelCountry>,
    unmatchedBox: GeoBox? = null,
    unmatchedPoints: List<GeoPoint>? = null,
    unmatchedRadiusMeters: Double = MAX_BRAND_MATCH_METERS,
    includeUnmatched: Boolean = true,
): FuelMatchResult {
    if (countries.isEmpty()) return FuelMatchResult(emptyMap(), emptyList(), stationsExamined = 0)
    val examinedKeys = HashSet<String>()
    val officialByKey = HashMap<String, FuelStationPrices>()
    val pairs = ArrayList<MatchPair>()

    for (i in osmCandidates.indices) {
        val cand = osmCandidates[i]
        val osmBrands = extractBrandSet(cand.brand, cand.operator, cand.name)
        for ((countryCode, loaded) in countries) {
            val nearby = loaded.grid.stationsNear(cand.point, MAX_BRAND_MATCH_METERS)
            for (st in nearby) {
                val offKey = "$countryCode:${st.id}"
                examinedKeys += offKey
                val scored = matchScore(cand.point, osmBrands, st) ?: continue
                officialByKey.getOrPut(offKey) { FuelStationPrices(st, loaded.meta) }
                pairs += MatchPair(scored.score, scored.isBrandMatch, i, offKey)
            }
        }
    }
    pairs.sortBy { it.score }

    val matchedOfficial = HashSet<String>(pairs.size)
    val byOsmKey = LinkedHashMap<String, FuelStationPrices>(osmCandidates.size)
    selectGreedyOneToOne(pairs, osmCandidates.size, { it.candIndex }, { it.officialKey }) { pair ->
        matchedOfficial += pair.officialKey
        byOsmKey[osmCandidates[pair.candIndex].key] = officialByKey.getValue(pair.officialKey)
    }

    if (!includeUnmatched) {
        return FuelMatchResult(byOsmKey, emptyList(), stationsExamined = examinedKeys.size)
    }

    val unmatched = ArrayList<FuelStationPrices>()
    val seenUnmatched = HashSet<String>()
    for ((countryCode, loaded) in countries) {
        val pool =
            when {
                unmatchedBox != null -> loaded.grid.stationsInBox(unmatchedBox, MAX_BRAND_MATCH_METERS)
                unmatchedPoints != null -> loaded.grid.stationsNearPoints(unmatchedPoints, unmatchedRadiusMeters)
                else -> loaded.stations
            }
        for (st in pool) {
            val offKey = "$countryCode:${st.id}"
            examinedKeys += offKey
            if (offKey !in matchedOfficial && seenUnmatched.add(offKey)) {
                unmatched += FuelStationPrices(st, loaded.meta)
            }
        }
    }
    return FuelMatchResult(byOsmKey, unmatched, stationsExamined = examinedKeys.size)
}

private const val SINGLE_TARGET_KEY = "__target__"
private const val SINGLE_LOOKUP_GRID_RADIUS_METERS = 350.0

/**
 * Finds the best matching official station for an opened OSM fuel station using 1-to-1 matching
 * against known nearby OSM stations, and requiring an unambiguous single station within 100 m
 * (with no second unclaimed station within 200 m) when neither side matched by brand.
 */
fun matchSingleFuelStation(
    point: GeoPoint,
    name: String?,
    brand: String?,
    operator: String?,
    loaded: LoadedFuelCountry,
    nearbyOsmCandidates: List<OsmFuelCandidate> = emptyList(),
    targetKey: String? = null,
): FuelStationPrices? {
    val targetCandidate =
        OsmFuelCandidate(
            key = SINGLE_TARGET_KEY,
            point = point,
            name = name,
            brand = brand,
            operator = operator,
        )
    val others =
        nearbyOsmCandidates.filter { cand ->
            cand.key != SINGLE_TARGET_KEY &&
                (targetKey == null || cand.key != targetKey) &&
                distanceMeters(point, cand.point) > 1.0
        }
    val allCandidates = listOf(targetCandidate) + others
    val nearbyPool = loaded.grid.stationsNear(point, SINGLE_LOOKUP_GRID_RADIUS_METERS)
    if (nearbyPool.isEmpty()) return null

    val pairs = ArrayList<MatchPair>()
    val byId = HashMap<String, FuelStation>(nearbyPool.size)
    for (st in nearbyPool) byId[st.id] = st
    val brandsByCand = allCandidates.map { extractBrandSet(it.brand, it.operator, it.name) }
    for (i in allCandidates.indices) {
        val cand = allCandidates[i]
        val osmBrands = brandsByCand[i]
        for (st in nearbyPool) {
            val scored = matchScore(cand.point, osmBrands, st) ?: continue
            pairs += MatchPair(scored.score, scored.isBrandMatch, i, st.id)
        }
    }
    pairs.sortBy { it.score }

    val matchedOfficial = HashSet<String>(pairs.size)
    var targetPair: MatchPair? = null
    selectGreedyOneToOne(pairs, allCandidates.size, { it.candIndex }, { it.officialKey }) { pair ->
        matchedOfficial += pair.officialKey
        if (pair.candIndex == 0) targetPair = pair
    }
    val chosen = targetPair ?: return null
    val chosenStation = byId.getValue(chosen.officialKey)
    if (chosen.isBrandMatch) {
        return FuelStationPrices(chosenStation, loaded.meta)
    }

    // Without a brand match on either side, accept only when exactly one unclaimed official station
    // lies within 100 m and no second unclaimed official station lies within 200 m.
    val within200 =
        loaded.grid.stationsNear(point, AMBIGUOUS_SECOND_STATION_METERS).filter { st ->
            val d = distanceMeters(point, st.point)
            d <= AMBIGUOUS_SECOND_STATION_METERS && (st.id == chosen.officialKey || st.id !in matchedOfficial)
        }
    val within100Count = within200.count { distanceMeters(point, it.point) <= MAX_DISTANCE_ONLY_MATCH_METERS }
    if (within100Count != 1 || within200.size != 1) return null
    return FuelStationPrices(chosenStation, loaded.meta)
}
