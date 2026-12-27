package to.pubky.maps.place

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.normalizeForMatch

/** Maximum distance (meters) allowed when matching an EV charger whose operator matches. */
internal const val MAX_CHARGER_BRAND_MATCH_METERS = 120.0

/** Maximum distance (meters) allowed when one side omits operator/brand. */
internal const val MAX_CHARGER_DISTANCE_ONLY_METERS = 60.0

/** Maximum distance (meters) allowed when both sides explicitly name different operators. */
internal const val MAX_CHARGER_CONFLICT_METERS = 15.0

private const val CHARGER_BRAND_MATCH_BONUS = 200.0

private val OPERATOR_STRIP_SUFFIXES =
    setOf(
        "b.v.",
        "bv",
        "n.v.",
        "nv",
        "gmbh",
        "ag",
        "s.a.",
        "sa",
        "by",
        "road",
        "charging",
        "charge",
        "nl",
        "nederland",
        "services",
        "energy",
        "solutions",
    )

private val OPERATOR_ALIASES =
    mapOf(
        "nuon" to "vattenfall",
        "vattenfall incharge" to "vattenfall",
        "vattenfall" to "vattenfall",
        "newmotion" to "shell recharge",
        "the new motion" to "shell recharge",
        "shell" to "shell recharge",
        "shell recharge" to "shell recharge",
        "ev box" to "evbox",
        "ev-box" to "evbox",
        "evbox" to "evbox",
        "e flux" to "e-flux",
        "e-flux" to "e-flux",
        "e flux by road" to "e-flux",
        "totalenergies" to "total",
        "total" to "total",
        "engie" to "equans",
        "equans" to "equans",
        "allego" to "allego",
        "fastned" to "fastned",
        "ionity" to "ionity",
        "tesla" to "tesla",
        "tesla supercharger" to "tesla",
        "eneco" to "eneco",
        "greenflux" to "greenflux",
        "ecotap" to "ecotap",
        "alfen" to "alfen",
        "pitpoint" to "total",
        "vandebron" to "vandebron",
        "last mile solutions" to "last mile solutions",
        "bp pulse" to "bp pulse",
    )

/** One OSM charging station candidate for 1-to-1 matching against live [LiveChargerStatus] locations. */
data class OsmChargerCandidate(
    val key: String,
    val point: GeoPoint,
    val name: String? = null,
    val operator: String? = null,
    val brand: String? = null,
)

/** Result of matching [OsmChargerCandidate]s against a [ChargerStatusIndex]. */
data class ChargerMatchResult(
    val matchedByOsmKey: Map<String, LiveChargerStatus>,
    val unmatchedStations: List<LiveChargerStatus>,
)

/** Normalizes a charging operator/brand string across OSM and NDW feeds. */
internal fun normalizeChargerOperator(raw: String?): String? {
    val cleaned =
        raw
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::normalizeForMatch)
            ?.takeIf { it.isNotEmpty() }
            ?: return null
    OPERATOR_ALIASES[cleaned]?.let { return it }
    val tokens = cleaned.split(' ').filter { it.isNotEmpty() && it !in OPERATOR_STRIP_SUFFIXES }
    if (tokens.isEmpty()) return null
    val joined = tokens.joinToString(" ")
    OPERATOR_ALIASES[joined]?.let { return it }
    return OPERATOR_ALIASES[tokens.first()] ?: joined
}

/** True when normalized operators [a] and [b] agree. */
internal fun chargerOperatorsMatch(
    a: String?,
    b: String?,
): Boolean {
    if (a == null || b == null) return false
    if (a == b) return true
    val shorter = if (a.length <= b.length) a else b
    val longer = if (a.length <= b.length) b else a
    if (shorter.length < 4) return false
    return " $longer ".contains(" $shorter ")
}

private fun candidateOperators(candidate: OsmChargerCandidate): List<String> =
    listOfNotNull(
        normalizeChargerOperator(candidate.operator),
        normalizeChargerOperator(candidate.brand),
        normalizeChargerOperator(candidate.name),
    ).distinct()

private fun matchScore(
    candidate: OsmChargerCandidate,
    station: LiveChargerStatus,
    dist: Double,
): Double? {
    val stationOp = normalizeChargerOperator(station.operator)
    val candOps = candidateOperators(candidate)
    return when {
        stationOp != null && candOps.any { chargerOperatorsMatch(it, stationOp) } -> {
            if (dist <= MAX_CHARGER_BRAND_MATCH_METERS) dist - CHARGER_BRAND_MATCH_BONUS else null
        }

        stationOp != null && (candidate.operator != null || candidate.brand != null) -> {
            val explicitOps =
                listOfNotNull(
                    normalizeChargerOperator(candidate.operator),
                    normalizeChargerOperator(candidate.brand),
                )
            if (explicitOps.isNotEmpty()) {
                if (dist <= MAX_CHARGER_CONFLICT_METERS) dist else null
            } else {
                if (dist <= MAX_CHARGER_DISTANCE_ONLY_METERS) dist else null
            }
        }

        else -> {
            if (dist <= MAX_CHARGER_DISTANCE_ONLY_METERS) dist else null
        }
    }
}

/**
 * Matches [candidates] 1-to-1 against nearby [LiveChargerStatus] entries in [index], and returns
 * any remaining unmatched stations inside [box] (up to [maxUnmatched], nearest to [box] centre).
 */
fun matchChargers(
    candidates: List<OsmChargerCandidate>,
    index: ChargerStatusIndex,
    box: GeoBox? = null,
    maxUnmatched: Int = 100,
): ChargerMatchResult {
    if (index.stations.isEmpty()) return ChargerMatchResult(emptyMap(), emptyList())

    data class PairScore(
        val candIdx: Int,
        val station: LiveChargerStatus,
        val score: Double,
        val dist: Double,
    )
    val pairs = ArrayList<PairScore>(candidates.size * 2)
    for (i in candidates.indices) {
        val candidate = candidates[i]
        val nearby = index.near(candidate.point, MAX_CHARGER_BRAND_MATCH_METERS)
        for (station in nearby) {
            val dist = distanceMeters(candidate.point, station.point)
            val score = matchScore(candidate, station, dist) ?: continue
            pairs.add(PairScore(i, station, score, dist))
        }
    }
    pairs.sortWith(compareBy<PairScore> { it.score }.thenBy { it.dist })

    val matchedCand = BooleanArray(candidates.size)
    val usedStationIds = HashSet<String>(pairs.size)
    val matched = LinkedHashMap<String, LiveChargerStatus>(candidates.size)
    for (pair in pairs) {
        if (matchedCand[pair.candIdx]) continue
        if (pair.station.stationId in usedStationIds) continue
        matchedCand[pair.candIdx] = true
        usedStationIds.add(pair.station.stationId)
        matched[candidates[pair.candIdx].key] = pair.station
    }

    val unmatched =
        if (box != null && maxUnmatched > 0) {
            val centre = box.center
            index
                .inBox(box)
                .asSequence()
                .filter { it.stationId !in usedStationIds }
                .sortedBy { distanceMeters(centre, it.point) }
                .take(maxUnmatched)
                .toList()
        } else {
            emptyList()
        }

    return ChargerMatchResult(matched, unmatched)
}

/** Matches a single opened charging station to its nearest compatible [LiveChargerStatus] in [index]. */
fun matchSingleCharger(
    point: GeoPoint,
    name: String? = null,
    operator: String? = null,
    brand: String? = null,
    stationId: String? = null,
    index: ChargerStatusIndex,
): LiveChargerStatus? {
    if (stationId != null) {
        index.near(point, 50.0).firstOrNull { it.stationId == stationId }?.let { return it }
    }
    val candidate = OsmChargerCandidate(key = "single", point = point, name = name, operator = operator, brand = brand)
    return matchChargers(listOf(candidate), index, box = null, maxUnmatched = 0).matchedByOsmKey["single"]
}
