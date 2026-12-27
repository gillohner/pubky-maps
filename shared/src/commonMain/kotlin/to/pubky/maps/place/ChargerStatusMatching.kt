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
    val stationsExamined: Int = 0,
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

private fun explicitCandidateOperators(candidate: OsmChargerCandidate): List<String> =
    listOfNotNull(
        normalizeChargerOperator(candidate.operator),
        normalizeChargerOperator(candidate.brand),
    ).distinct()

private data class ChargerCandidatePair(
    val candIdx: Int,
    val stationIdx: Int,
    val dist: Double,
)

private data class NearbyStationCandidate(
    val stationIdx: Int,
    val dist: Double,
    val stationOp: String?,
)

/**
 * Matches [candidates] 1-to-1 against nearby live stations in [index], and returns any remaining
 * unmatched stations inside [box] (up to [maxUnmatched], nearest to [box] centre).
 */
fun matchChargers(
    candidates: List<OsmChargerCandidate>,
    index: ChargerStatusIndex,
    box: GeoBox? = null,
    maxUnmatched: Int = 100,
): ChargerMatchResult {
    if (index.size == 0) return ChargerMatchResult(emptyMap(), emptyList(), stationsExamined = 0)

    val candOpsByIdx = Array(candidates.size) { candidateOperators(candidates[it]) }
    val explicitOpsByIdx = Array(candidates.size) { explicitCandidateOperators(candidates[it]) }
    val nearby60ByCand = Array(candidates.size) { ArrayList<NearbyStationCandidate>(4) }
    val brandPairs = ArrayList<ChargerCandidatePair>(candidates.size * 2)
    val examinedIds = HashSet<Int>(candidates.size * 4)

    for (i in candidates.indices) {
        val candidate = candidates[i]
        val candOps = candOpsByIdx[i]
        index.forEachNear(candidate.point, MAX_CHARGER_BRAND_MATCH_METERS) { stationIdx, dist ->
            examinedIds.add(stationIdx)
            val stationOp = normalizeChargerOperator(index.operatorAt(stationIdx))
            if (stationOp != null && candOps.any { chargerOperatorsMatch(it, stationOp) }) {
                if (dist <= MAX_CHARGER_BRAND_MATCH_METERS) {
                    brandPairs.add(ChargerCandidatePair(i, stationIdx, dist))
                }
            }
            if (dist <= MAX_CHARGER_DISTANCE_ONLY_METERS) {
                nearby60ByCand[i].add(NearbyStationCandidate(stationIdx, dist, stationOp))
            }
        }
    }
    brandPairs.sortBy { it.dist }

    val matchedCand = BooleanArray(candidates.size)
    val matchedStationIndices = HashSet<Int>(brandPairs.size + candidates.size)
    val matched = LinkedHashMap<String, LiveChargerStatus>(candidates.size)
    selectGreedyOneToOne(
        sortedPairs = brandPairs,
        candCount = candidates.size,
        candIndexOf = { it.candIdx },
        officialKeyOf = { it.stationIdx },
    ) { pair ->
        matchedCand[pair.candIdx] = true
        matchedStationIndices.add(pair.stationIdx)
        matched[candidates[pair.candIdx].key] = index.stationAt(pair.stationIdx)
    }

    val fallbackPairs = ArrayList<ChargerCandidatePair>(candidates.size)
    for (i in candidates.indices) {
        if (matchedCand[i]) continue
        val unclaimedNearby =
            nearby60ByCand[i].filter { it.stationIdx !in matchedStationIndices }
        // Only match without operator agreement when a single official station lies within 60 m.
        if (unclaimedNearby.size != 1) continue
        val only = unclaimedNearby[0]
        val isExplicitConflict = only.stationOp != null && explicitOpsByIdx[i].isNotEmpty()
        if (isExplicitConflict) {
            if (only.dist > MAX_CHARGER_CONFLICT_METERS) continue
            val stationPoint = GeoPoint(index.latAt(only.stationIdx), index.lonAt(only.stationIdx))
            val competingOsmWithin60 =
                candidates.indices.any { j ->
                    j != i &&
                        !matchedCand[j] &&
                        distanceMeters(candidates[j].point, stationPoint) <= MAX_CHARGER_DISTANCE_ONLY_METERS
                }
            if (competingOsmWithin60) continue
        }
        fallbackPairs.add(ChargerCandidatePair(i, only.stationIdx, only.dist))
    }
    fallbackPairs.sortBy { it.dist }
    selectGreedyOneToOne(
        sortedPairs = fallbackPairs,
        candCount = candidates.size,
        candIndexOf = { it.candIdx },
        officialKeyOf = { it.stationIdx },
    ) { pair ->
        if (pair.stationIdx !in matchedStationIndices && !matchedCand[pair.candIdx]) {
            matchedCand[pair.candIdx] = true
            matchedStationIndices.add(pair.stationIdx)
            matched[candidates[pair.candIdx].key] = index.stationAt(pair.stationIdx)
        }
    }

    val unmatched =
        if (box != null && maxUnmatched > 0) {
            val centre = box.center
            val unmatchedCandidates = ArrayList<Pair<Int, Double>>()
            index.forEachInBox(box) { stationIdx ->
                examinedIds.add(stationIdx)
                if (stationIdx !in matchedStationIndices) {
                    val dist = distanceMeters(centre, GeoPoint(index.latAt(stationIdx), index.lonAt(stationIdx)))
                    unmatchedCandidates.add(stationIdx to dist)
                }
            }
            unmatchedCandidates.sortBy { it.second }
            val limit = minOf(maxUnmatched, unmatchedCandidates.size)
            List(limit) { index.stationAt(unmatchedCandidates[it].first) }
        } else {
            emptyList()
        }

    return ChargerMatchResult(
        matchedByOsmKey = matched,
        unmatchedStations = unmatched,
        stationsExamined = examinedIds.size,
    )
}

/** Matches a single opened charging station against nearby OSM chargers 1-to-1 in [index]. */
fun matchSingleCharger(
    point: GeoPoint,
    name: String? = null,
    operator: String? = null,
    brand: String? = null,
    stationId: String? = null,
    nearbyOsmCandidates: List<OsmChargerCandidate> = emptyList(),
    targetKey: String? = null,
    index: ChargerStatusIndex,
): LiveChargerStatus? {
    if (stationId != null) {
        var foundIdx = -1
        index.forEachNear(point, 50.0) { idx, _ ->
            if (foundIdx < 0 && index.stationIdAt(idx) == stationId) {
                foundIdx = idx
            }
        }
        return if (foundIdx >= 0) index.stationAt(foundIdx) else null
    }
    val key = targetKey ?: "single"
    val target = OsmChargerCandidate(key = key, point = point, name = name, operator = operator, brand = brand)
    val candidates =
        if (nearbyOsmCandidates.isEmpty()) {
            listOf(target)
        } else {
            buildList(nearbyOsmCandidates.size + 1) {
                add(target)
                for (other in nearbyOsmCandidates) {
                    if (other.key != key) add(other)
                }
            }
        }
    return matchChargers(candidates, index, box = null, maxUnmatched = 0).matchedByOsmKey[key]
}
