package to.pubky.maps.search

import io.ktor.client.HttpClient
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.overpassRecords
import to.pubky.maps.place.ChargerPlug
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.OverpassCellAnswer
import to.pubky.maps.place.fetchOverpassCell
import to.pubky.maps.place.normalizedOsmKey
import to.pubky.maps.place.osmTagValues
import to.pubky.maps.place.spatialExpandBox
import kotlin.concurrent.Volatile
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * Queries Overpass for a typed or grid-selected [SearchCategory] around [SearchArea.centre] and
 * within [SearchArea.view], so category searches ("pharmacy", "apotheke", "cafe", "ATM", "toilet")
 * find nearby OpenStreetMap places in every city worldwide without depending on Photon name matching.
 */
internal class OverpassCategorySearch(
    private val client: HttpClient,
    private val fallback: ServerFallback,
    private val servers: () -> List<String>,
    private val clock: Clock = Clock.System,
    private val cacheTtl: Duration = DEFAULT_CACHE_TTL,
) {
    private data class CorridorBandKey(
        val radiusMeters: Int,
        val limit: Int,
        val pointsE3: List<Pair<Long, Long>>,
    )

    private data class CacheKey(
        val tags: List<OsmTag>,
        val allowsUnnamed: Boolean,
        val requiredFacts: Map<String, Set<String>>,
        val tagFacts: Map<OsmTag, TagFacts>,
        val centreLatE3: Long,
        val centreLonE3: Long,
        val westE2: Long,
        val southE2: Long,
        val eastE2: Long,
        val northE2: Long,
        val corridor: List<CorridorBandKey> = emptyList(),
    )

    private data class CacheEntry(
        val places: List<OfflinePlace>,
        val server: String,
        val at: Instant,
    )

    private val cacheMutex = Mutex()
    private val cache = LinkedHashMap<CacheKey, CacheEntry>()

    suspend fun search(
        category: SearchCategory,
        area: SearchArea,
    ): SourceAnswer<List<OfflinePlace>> {
        val list = servers()
        if (list.isEmpty()) return SourceAnswer.Unreachable
        val box = overpassCategoryBox(area)
        val key =
            CacheKey(
                tags = category.tags,
                allowsUnnamed = category.allowsUnnamed,
                requiredFacts = category.requiredFacts,
                tagFacts = category.tagFacts,
                centreLatE3 = floor(area.centre.lat * 1000.0).roundToLong(),
                centreLonE3 = floor(area.centre.lon * 1000.0).roundToLong(),
                westE2 = floor(box.west * 100.0).roundToLong(),
                southE2 = floor(box.south * 100.0).roundToLong(),
                eastE2 = floor(box.east * 100.0).roundToLong(),
                northE2 = floor(box.north * 100.0).roundToLong(),
            )
        val now = clock.now()
        cacheMutex.withLock {
            cache[key]?.takeIf { now - it.at < cacheTtl }?.let { entry ->
                return SourceAnswer.Answered(entry.places, entry.server)
            }
        }
        val query = overpassCategoryQuery(category, box, area.centre)
        return fetchAndCache(key, list, box, query, category, area.centre)
    }

    /** Queries [category] in near-to-far [bands] around the route inside [box]. */
    suspend fun searchCorridor(
        category: SearchCategory,
        bands: List<CorridorBand>,
        box: GeoBox,
        centre: GeoPoint,
    ): SourceAnswer<List<OfflinePlace>> {
        val list = servers()
        if (list.isEmpty() || bands.isEmpty()) return SourceAnswer.Unreachable
        val key =
            CacheKey(
                tags = category.tags,
                allowsUnnamed = category.allowsUnnamed,
                requiredFacts = category.requiredFacts,
                tagFacts = category.tagFacts,
                centreLatE3 = floor(centre.lat * 1000.0).roundToLong(),
                centreLonE3 = floor(centre.lon * 1000.0).roundToLong(),
                westE2 = floor(box.west * 100.0).roundToLong(),
                southE2 = floor(box.south * 100.0).roundToLong(),
                eastE2 = floor(box.east * 100.0).roundToLong(),
                northE2 = floor(box.north * 100.0).roundToLong(),
                corridor =
                    bands.map { band ->
                        CorridorBandKey(
                            radiusMeters = band.radiusMeters,
                            limit = band.limit,
                            pointsE3 =
                                band.points.map { point ->
                                    floor(point.lat * 1000.0).roundToLong() to floor(point.lon * 1000.0).roundToLong()
                                },
                        )
                    },
            )
        val now = clock.now()
        cacheMutex.withLock {
            cache[key]?.takeIf { now - it.at < cacheTtl }?.let { entry ->
                return SourceAnswer.Answered(entry.places, entry.server)
            }
        }
        val query = overpassCorridorQuery(category, bands, box, centre)
        return fetchAndCache(key, list, box, query, category, centre, maxPlaces = Int.MAX_VALUE)
    }

    private suspend fun fetchAndCache(
        key: CacheKey,
        servers: List<String>,
        box: GeoBox,
        query: String,
        category: SearchCategory,
        centre: GeoPoint,
        maxPlaces: Int = MAX_PLACES,
    ): SourceAnswer<List<OfflinePlace>> {
        val outcome = ParseOutcome()
        val answer =
            fetchOverpassCell(
                client = client,
                fallback = fallback,
                servers = servers,
                box = box,
                query = query,
                timeoutSeconds = QUERY_TIMEOUT_S,
            ) { text ->
                val parsed = parseOverpassCategoryResult(text, category, centre, maxPlaces = maxPlaces)
                outcome.complete = parsed?.complete == true
                parsed?.answer
            }
        if (answer is SourceAnswer.Answered && outcome.complete) {
            cacheMutex.withLock {
                if (cache.size >= MAX_CACHE_ENTRIES) {
                    val oldest = cache.entries.minByOrNull { it.value.at }?.key
                    if (oldest != null) cache.remove(oldest)
                }
                cache[key] = CacheEntry(answer.value, answer.server, clock.now())
            }
        }
        return answer
    }

    companion object {
        const val QUERY_TIMEOUT_S = 8
        const val MAX_PLACES = 200
        private const val MAX_CACHE_ENTRIES = 48
        private val DEFAULT_CACHE_TTL = 1.hours
    }
}

/**
 * The bounding box for a category Overpass search: covers [SearchArea.view] expanded to at least
 * ~3 km around [SearchArea.centre] and clamped to ~8.9 km each way so zoomed-out views stay fast.
 */
internal fun overpassCategoryBox(area: SearchArea): GeoBox {
    val cosLat = cos(area.centre.lat * PI / 180.0).coerceAtLeast(0.2)
    val minHalfLat = 0.027
    val minHalfLon = (minHalfLat / cosLat).coerceAtMost(1.0)
    val maxHalfLat = 0.08
    val maxHalfLon = (maxHalfLat / cosLat).coerceAtMost(2.0)
    val cLat = area.centre.lat
    val cLon = area.centre.lon
    val view = area.view
    val south =
        (if (view != null) minOf(view.south, cLat - minHalfLat) else cLat - minHalfLat)
            .coerceAtLeast(cLat - maxHalfLat)
            .coerceAtLeast(-89.9)
    val north =
        (if (view != null) maxOf(view.north, cLat + minHalfLat) else cLat + minHalfLat)
            .coerceAtMost(cLat + maxHalfLat)
            .coerceAtMost(89.9)
    val west =
        (if (view != null) minOf(view.west, cLon - minHalfLon) else cLon - minHalfLon)
            .coerceAtLeast(cLon - maxHalfLon)
            .coerceAtLeast(-180.0)
    val east =
        (if (view != null) maxOf(view.east, cLon + minHalfLon) else cLon + minHalfLon)
            .coerceAtMost(cLon + maxHalfLon)
            .coerceAtMost(180.0)
    return GeoBox(west = west, south = south, east = east, north = north)
}

internal fun overpassCategoryQuery(
    category: SearchCategory,
    box: GeoBox,
    centre: GeoPoint,
): String {
    val cLat = formatCoord(centre.lat)
    val cLon = formatCoord(centre.lon)
    val rings =
        listOf(
            "(around:$INNER_RING_METERS,$cLat,$cLon)",
            "(around:$MIDDLE_RING_METERS,$cLat,$cLon)",
            "",
        )
    val queryTags = category.tags.map { it.normalized() }.distinct()
    val filters =
        rings
            .mapIndexed { idx, areaFilter ->
                val body = categoryTagQueryBody(category, queryTags, areaFilter, OverpassCategorySearch.MAX_PLACES)
                val marker = if (idx < rings.lastIndex) "make $RING_LINE;out;" else "make $END_LINE;out;"
                body + marker
            }.joinToString("")
    return buildOverpassCsvQuery(category, box, centre, filters)
}

internal fun overpassCorridorQuery(
    category: SearchCategory,
    bands: List<CorridorBand>,
    box: GeoBox,
    centre: GeoPoint,
): String {
    val queryTags = category.tags.map { it.normalized() }.distinct()
    val filters =
        bands
            .mapIndexed { idx, band ->
                val poly = band.points.joinToString(",") { "${formatCoord(it.lat)},${formatCoord(it.lon)}" }
                val body = categoryTagQueryBody(category, queryTags, "(around:${band.radiusMeters},$poly)", band.limit)
                val marker = if (idx < bands.lastIndex) "make $RING_LINE;out;" else "make $END_LINE;out;"
                body + marker
            }.joinToString("")
    return buildOverpassCsvQuery(category, box, centre, filters)
}

private fun categoryTagQueryBody(
    category: SearchCategory,
    queryTags: List<OsmTag>,
    areaFilter: String,
    outLimit: Int,
): String {
    val baseRequired = category.normalizedRequiredFacts ?: return ""
    val filter = if (category.allowsUnnamed) "" else "[name]"
    val factFilter = requiredFactFilter(baseRequired)
    return queryTags.joinToString("") { tag ->
        if (category.mergedRequiredFor(tag) == null) return@joinToString ""
        val tagFilter = tagFactFilter(category.rulesFor(tag)) ?: return@joinToString ""
        "nwr[\"${tag.key}\"=\"${tag.value}\"]$filter$factFilter$tagFilter$areaFilter;" +
            "out center qt $outLimit;"
    }
}

private val OVERPASS_REGEX_META: Set<Char> =
    setOf('\\', '.', '^', '$', '*', '+', '?', '(', ')', '[', ']', '{', '}', '|')

private fun overpassString(text: String): String = text.replace("\\", "\\\\").replace("\"", "\\\"")

private fun overpassRegexLiteral(text: String): String =
    buildString(text.length) {
        for (ch in text) {
            when {
                ch == '\\' -> append("\\\\\\\\")
                ch == '"' -> append("\\\"")
                ch in OVERPASS_REGEX_META -> append("\\\\").append(ch)
                else -> append(ch)
            }
        }
    }

private fun requiredFactFilter(requiredFacts: Map<String, Set<String>>): String =
    requiredFacts.entries.joinToString("") { (key, values) ->
        val k = overpassString(key)
        when {
            values.isEmpty() -> "[\"$k\"]"
            values.size == 1 -> "[\"$k\"=\"${overpassString(values.single())}\"]"
            else -> "[\"$k\"~\"^(${values.sorted().joinToString("|", transform = ::overpassRegexLiteral)})$\"]"
        }
    }

private fun tagFactFilter(rules: List<TagFacts>): String? {
    if (rules.isEmpty()) return ""
    val out = StringBuilder()
    for (rule in rules) {
        val req = rule.normalizedRequired ?: return null
        for ((key, of) in req) {
            val k = overpassString(key)
            out.append(if (of.isEmpty()) "[\"$k\"]" else "[\"$k\"~${overpassCaseInsensitiveValues(of)}]")
        }
        for ((key, of) in rule.normalizedRefused) {
            out.append("[\"${overpassString(key)}\"!~${overpassCaseInsensitiveValues(of)}]")
        }
    }
    return out.toString()
}

private fun overpassCaseInsensitiveValues(of: Set<String>): String =
    "\"^(${of.sorted().joinToString("|", transform = ::overpassRegexLiteral)})$\",i"

internal fun extraDetailKeysFor(category: SearchCategory): List<String> {
    val normalizedTags = category.tags.map { it.normalized() }.distinct()
    val hasCharger = normalizedTags.any { it.key == "amenity" && it.value == "charging_station" }
    val hasFuel = normalizedTags.any { it.key == "amenity" && it.value == "fuel" }
    val hasMotorhome = normalizedTags.any { (it.key to it.value) in MOTORHOME_SEARCH_TAGS }
    val isParkingOnly = normalizedTags == listOf(OsmTag("amenity", "parking"))
    val ruleKeys =
        category.requiredFacts.keys.map { it.normalizedOsmKey() } +
            category.tagFacts.values.flatMap { rule -> rule.keys.map { it.normalizedOsmKey() } }
    if (!hasCharger && !hasFuel && !hasMotorhome && !isParkingOnly) return ruleKeys.distinct()
    return buildList {
        if (isParkingOnly) {
            add("park_ride")
            addAll(ruleKeys)
            return@buildList
        }
        add("fee")
        add("charge")
        if (hasCharger || hasFuel) {
            addAll(OsmDetails.PAYMENT_TAG_LABELS.map { it.first })
        }
        if (hasCharger) {
            for (plug in ChargerPlug.entries) {
                add("socket:${plug.osmKey}")
                add("socket:${plug.osmKey}:output")
            }
        }
        if (hasFuel) {
            add("brand")
            addAll(OsmDetails.FUEL_TAG_LABELS.map { it.first })
            add("fuel:hgv_diesel")
            add("fuel:octane_92")
        }
        if (hasMotorhome) {
            addAll(MOTORHOME_DETAIL_KEYS)
        }
        addAll(ruleKeys)
    }.distinct()
}

private val MOTORHOME_DETAIL_KEYS: List<String> =
    listOf(
        "motorhome",
        "caravans",
        "caravan",
        "power_supply",
        "water_point",
        "drinking_water",
        "sanitary_dump_station",
        "sanitary_dump_station:grey_water",
        "sanitary_dump_station:chemical_toilet",
        "maxlength",
        "maxheight",
        "seasonal",
        "toilets",
        "shower",
        "dog",
        "washing_machine",
        "laundry",
    )

private fun buildOverpassCsvQuery(
    category: SearchCategory,
    box: GeoBox,
    centre: GeoPoint,
    filters: String,
): String {
    val tagKeys = category.tags.map { it.normalized().key }.distinct()
    val extraKeys = extraDetailKeysFor(category)
    val cols =
        listOf(
            "::type",
            "::id",
            "::lat",
            "::lon",
            "\"name\"",
            "\"brand\"",
            "\"operator\"",
            "\"addr:street\"",
            "\"addr:housenumber\"",
            "\"addr:postcode\"",
            "\"addr:city\"",
            "\"opening_hours\"",
        ) + tagKeys.map { "\"$it\"" } + extraKeys.map { "\"$it\"" }
    val bbox = listOf(box.south, box.west, box.north, box.east).joinToString(",") { formatCoord(it) }
    val probeHalf = 0.015
    val probeBox =
        listOf(
            (centre.lat - probeHalf).coerceAtLeast(-89.9),
            (centre.lon - probeHalf).coerceAtLeast(-180.0),
            (centre.lat + probeHalf).coerceAtMost(89.9),
            (centre.lon + probeHalf).coerceAtMost(180.0),
        ).joinToString(",") { formatCoord(it) }
    val probe = "way[highway]($probeBox);make $PROBE_LINE name=count(ways);out;"
    return "[out:csv(${cols.joinToString(",")};false)][timeout:${OverpassCategorySearch.QUERY_TIMEOUT_S}][bbox:$bbox];" +
        probe +
        filters
}

private class ParseOutcome {
    @Volatile
    var complete: Boolean = false
}

internal data class OverpassCategoryParseResult(
    val answer: OverpassCellAnswer<OfflinePlace>,
    val complete: Boolean,
)

internal fun parseOverpassCategory(
    text: String,
    category: SearchCategory,
    centre: GeoPoint,
    maxPlaces: Int = OverpassCategorySearch.MAX_PLACES,
): OverpassCellAnswer<OfflinePlace>? = parseOverpassCategoryResult(text, category, centre, maxPlaces)?.answer

internal fun parseOverpassCategoryResult(
    text: String,
    category: SearchCategory,
    centre: GeoPoint,
    maxPlaces: Int = OverpassCategorySearch.MAX_PLACES,
): OverpassCategoryParseResult? {
    val normalizedTags = category.tags.map { it.normalized() }.distinct()
    val tagKeys = normalizedTags.map { it.key }.distinct()
    val extraKeys = extraDetailKeysFor(category)
    val expectedCols = BASE_COLS + tagKeys.size + extraKeys.size
    val hasCharger = normalizedTags.any { it.key == "amenity" && it.value == "charging_station" }
    val places = ArrayList<OfflinePlace>()
    val seen = HashSet<OsmId>()
    val pending = ArrayList<OfflinePlace>()
    val pendingSeen = HashSet<OsmId>()
    var roads: Long? = null
    var completedRings = 0
    var complete = false

    fun commitRing() {
        for (place in pending) {
            val osm = place.osm ?: continue
            if (seen.add(osm)) places += place
        }
        pending.clear()
        pendingSeen.clear()
        completedRings++
    }

    for (cells in overpassRecords(text)) {
        if (cells.size == 1 && cells[0].isBlank()) continue
        if (cells.size != expectedCols) continue
        when (cells[0]) {
            END_LINE -> {
                commitRing()
                complete = true
                continue
            }

            RING_LINE -> {
                commitRing()
                continue
            }

            PROBE_LINE -> {
                roads = cells[4].trim().toLongOrNull()
                continue
            }
        }
        val type =
            when (cells[0]) {
                "node" -> OsmType.Node
                "way" -> OsmType.Way
                "relation" -> OsmType.Relation
                else -> continue
            }
        val id = cells[1].toLongOrNull()?.takeIf { it > 0 } ?: continue
        val osm = OsmId(type, id)
        if (osm in seen || osm in pendingSeen) continue
        val lat = cells[2].toDoubleOrNull() ?: continue
        val lon = cells[3].toDoubleOrNull() ?: continue
        val point = geoPointOrNull(lat, lon) ?: continue
        val rawName = cells[4].trim()
        val brand = cells[5].trim()
        val operator = cells[6].trim()
        val street = cells[7].trim().ifEmpty { null }
        val houseNumber = cells[8].trim().ifEmpty { null }
        val postcode = cells[9].trim().ifEmpty { null }
        val city = cells[10].trim().ifEmpty { null }
        val openingHours = cells[11].trim().ifEmpty { null }

        val matchedTagCell =
            normalizedTags.firstNotNullOfOrNull { tag ->
                val idx = tagKeys.indexOf(tag.key)
                if (idx < 0) return@firstNotNullOfOrNull null
                val raw = cells[BASE_COLS + idx].trim()
                if (tag.value in raw.osmTagValues()) tag to raw else null
            }
        val matchedTag = matchedTagCell?.first ?: normalizedTags.first()
        val matchedValue = matchedTagCell?.second?.ifEmpty { null } ?: matchedTag.value
        val categoryLabel = categoryOf(matchedTag.key, matchedValue, photonType = null)
        val title =
            rawName
                .ifEmpty { brand }
                .ifEmpty { operator }
                .ifEmpty { if (category.allowsUnnamed) categoryLabel.orEmpty() else "" }
        if (title.isEmpty()) continue

        val streetLine = street?.let { listOfNotNull(it, houseNumber).joinToString(" ") }
        val town = listOfNotNull(postcode, city).joinToString(" ").ifEmpty { null }
        val address =
            listOfNotNull(streetLine, town)
                .filter { it != title }
                .distinct()
                .joinToString(", ")
                .ifEmpty { null }

        val facts =
            if (extraKeys.isEmpty()) {
                emptyMap()
            } else {
                buildMap {
                    if (matchedTag.key == "amenity" || matchedTag.key == "tourism") put(matchedTag.key, matchedValue)
                    if (operator.isNotEmpty()) put("operator", operator)
                    if (openingHours != null) put("opening_hours", openingHours)
                    extraKeys.forEachIndexed { index, key ->
                        cells[BASE_COLS + tagKeys.size + index].trim().takeIf { it.isNotEmpty() }?.let { put(key, it) }
                    }
                }
            }
        if (!category.admitsRequiredFacts(facts)) continue
        if (!category.admits(matchedTag.key, matchedValue, facts)) continue

        pendingSeen.add(osm)
        pending +=
            OfflinePlace(
                name = title,
                osm = osm,
                key = matchedTag.key,
                value = matchedValue,
                category = categoryLabel,
                point = point,
                address = address,
                openingHours = openingHours,
                facts = facts,
                askedPlugs = hasCharger,
                fromOverpass = true,
            )
    }
    val probed = roads ?: return null
    if (!complete && (completedRings == 0 || places.isEmpty())) return null
    val nearest =
        places
            .sortedBy { distanceMeters(centre, it.point) }
            .take(maxPlaces)
    return OverpassCategoryParseResult(
        answer = OverpassCellAnswer(nearest, mapped = probed > 0),
        complete = complete,
    )
}

private const val INNER_RING_METERS = 300
private const val MIDDLE_RING_METERS = 1_000
private const val BASE_COLS = 12
private const val PROBE_LINE = "probe"
private const val RING_LINE = "ring"
private const val END_LINE = "end"

private fun formatCoord(v: Double): String = ((v * 1_000_000.0).roundToLong() / 1_000_000.0).toString()

internal const val NEARBY_OSM_STATION_METERS = 350.0

/**
 * Queries Overpass for OpenStreetMap places matching [category] within 350 m of [point] for 1-to-1
 * place matching (shared by fuel prices and live EV charger status).
 */
internal class NearbyOsmCategoryLookup(
    client: HttpClient,
    fallback: ServerFallback,
    servers: () -> List<String>,
    private val category: SearchCategory,
) {
    private val overpass = OverpassCategorySearch(client, fallback, servers)

    suspend fun findNear(point: GeoPoint): List<OfflinePlace> {
        val box = spatialExpandBox(point, NEARBY_OSM_STATION_METERS)
        val area = SearchArea(centre = point, zoom = 16.0, halfDiagonalMeters = NEARBY_OSM_STATION_METERS, view = box)
        val ans = overpass.search(category, area)
        return (ans as? SourceAnswer.Answered)?.value ?: emptyList()
    }
}
