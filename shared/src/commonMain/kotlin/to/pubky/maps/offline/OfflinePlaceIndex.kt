package to.pubky.maps.offline

import app.cash.sqldelight.db.SqlDriver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.db.OfflinePlacesDatabase
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OfflineLocality
import to.pubky.maps.place.osmTagValues
import to.pubky.maps.place.splitBoxesAround
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.matchesNormalizedRequiredFacts
import to.pubky.maps.search.normalizeForMatch
import to.pubky.maps.search.normalizeRequiredFacts

/** Search in the places of the offline areas, for when the search servers cannot be reached. */
fun interface OfflinePlaceSearch {
    /**
     * The places matching [query] (every word starts a word of the name, the category or the
     * locality, accents and case ignored): those in the map's view first ([SearchArea.viewToAsk]),
     * then those elsewhere, each part with a place named exactly as typed first and the others nearest
     * to the map centre first; null when no offline area can be searched.
     */
    suspend fun search(
        query: String,
        area: SearchArea,
    ): List<OfflinePlace>?

    /**
     * Places matching any OSM tag in [tags], nearest [SearchArea.centre] first (in view first when
     * known); null when no offline area or region can be searched for tags.
     */
    suspend fun searchCategory(
        tags: List<OsmTag>,
        area: SearchArea,
        requiredFacts: Map<String, Set<String>> = emptyMap(),
    ): List<OfflinePlace>? = null

    /**
     * Whether any downloaded area or region stores at least one of [keys] in its `details` table;
     * false tells category search with [requiredFacts] (such as `"LPG"`) that offline maps lack
     * those tags rather than claiming zero matching places exist; null when no areas/regions apply.
     */
    suspend fun hasFactKeys(
        keys: Set<String>,
        area: SearchArea,
    ): Boolean? = null
}

/**
 * The places of each offline area in SQLite ([OfflinePlacesDatabase]). [replace], [delete] and
 * [localityOf] block on disk: call them off the main thread; [search] moves to [io] itself.
 */
class SqlOfflinePlaceIndex internal constructor(
    driver: SqlDriver,
    private val io: CoroutineDispatcher,
    /** A word with this many places or fewer is read through its index alone ([WordSearch]); tests set it to read every word so. */
    boxFrom: Long,
) : OfflinePlaceSearch,
    OfflinePlaceStore,
    OfflineLocality {
    constructor(driver: SqlDriver, io: CoroutineDispatcher = Dispatchers.IO) : this(driver, io, WordSearch.BOX_FROM)

    private val queries = OfflinePlacesDatabase(driver).offlinePlacesQueries

    override fun areas(): Map<String, Long> = queries.areas().executeAsList().associate { it.id to it.new_data_at }

    /**
     * Stores the places of [area] in place of those it had, each with its locality ([Localities])
     * from the area's place labels; a place seen twice ([OfflinePlace.sameness]) is stored once.
     */
    override fun replace(
        area: String,
        newDataAt: Long,
        places: Sequence<OfflinePlace>,
    ) = queries.transaction {
        removeArea(area)
        val seen = HashSet<String>()
        // The labels are known only once every tile is read: the places are stored first, keeping
        // their row and point (a few MB for the largest area one download may take), then named.
        val labels = ArrayList<Pair<Long, OfflinePlace>>()
        val others = PlacePoints()
        for (place in places) {
            if (!seen.add(place.sameness)) continue
            val id = insert(area, place)
            if (place.key == "place") labels += id to place else others.add(id, place.point.lat, place.point.lon)
        }
        val localities = Localities(labels.map { it.second })
        for ((id, label) in labels) localities.of(label)?.let { queries.setLocality(it, id) }
        others.forEach { id, lat, lon -> localities.at(lat, lon)?.let { queries.setLocality(it, id) } }
        queries.putArea(area, newDataAt)
    }

    private fun insert(
        area: String,
        place: OfflinePlace,
    ): Long {
        queries.insertPlace(
            area = area,
            name = place.name,
            osm_type = place.osm?.type?.name,
            osm_id = place.osm?.id,
            tag_key = place.key,
            tag_value = place.value,
            category = place.category,
            lat = place.point.lat,
            lon = place.point.lon,
            locality = place.locality,
        )
        val id = queries.lastPlaceId().executeAsOne()
        wordsOf(place).forEach { queries.insertWord(it, id) }
        val tagKey = place.key.trim().lowercase()
        if (tagKey.isNotEmpty()) {
            for (tagValue in place.value.osmTagValues().distinct()) {
                queries.insertPlaceTag(tagKey, tagValue, id)
            }
        }
        return id
    }

    override fun delete(area: String) = queries.transaction { removeArea(area) }

    private fun removeArea(area: String) {
        queries.deleteWords(area)
        queries.deletePlaceTags(area)
        queries.deletePlaces(area)
        queries.deleteArea(area)
    }

    /**
     * The locality stored with the element [osm], as offline search shows it. For a place no area
     * has a locality for (a Pubky pin, a dropped pin, a place the tiles name differently, one at an
     * area's edge that a neighbouring area's label reaches), the one the labels around [point] give
     * ([Localities.named], so a town's page is not named after itself), if the areas have a place in
     * the square of [NEAR_METERS] each way around it: a point farther from every place lies outside
     * their tiles, where a nearer label may be missing.
     */
    override fun localityOf(
        osm: OsmId?,
        point: GeoPoint,
        name: String?,
    ): String? {
        if (osm != null) {
            queries
                .localitiesOf(osm.id, osm.type.name)
                .executeAsList()
                .firstNotNullOfOrNull { it.locality }
                ?.let { return it }
        }
        if (splitBoxesAround(point.lat, point.lon, NEAR_METERS).none { box ->
                queries.anyIn(box.south, box.north, box.west, box.east).executeAsOneOrNull() != null
            }
        ) {
            return null
        }
        val labels =
            splitBoxesAround(point.lat, point.lon, Localities.MAX_REACH_METERS)
                .flatMap { box ->
                    queries.labelsIn(box.south, box.north, box.west, box.east, placeOfRow).executeAsList().skipIdentity(SKIP_PLACE)
                }.distinct()
        return Localities(labels).named(name, point.lat, point.lon)
    }

    override suspend fun search(
        query: String,
        area: SearchArea,
    ): List<OfflinePlace>? =
        withContext(io) {
            if (queries.areas().executeAsList().isEmpty()) return@withContext null
            words.search(query, area)
        }

    override suspend fun searchCategory(
        tags: List<OsmTag>,
        area: SearchArea,
        requiredFacts: Map<String, Set<String>>,
    ): List<OfflinePlace>? =
        withContext(io) {
            if (queries.areas().executeAsList().isEmpty()) return@withContext null
            val normalizedTags =
                tags
                    .mapNotNull { tag ->
                        val key = tag.key.trim().lowercase()
                        val value = tag.value.trim().lowercase()
                        if (key.isEmpty() || value.isEmpty()) null else OsmTag(key, value)
                    }.distinct()
            if (normalizedTags.isEmpty()) return@withContext emptyList()
            val normalizedRequired = normalizeRequiredFacts(requiredFacts) ?: return@withContext emptyList()
            val view = area.viewToAsk
            val unique =
                if (normalizedRequired.isEmpty()) {
                    val limit = WordSearch.RESULTS.toLong()
                    val found = ArrayList<OfflinePlace>()
                    for (tag in normalizedTags) {
                        if (view != null) {
                            found +=
                                queries
                                    .placesByTagIn(
                                        tag.key,
                                        tag.value,
                                        view.south,
                                        view.north,
                                        view.west,
                                        view.east,
                                        area.centre.lat,
                                        area.centre.lon,
                                        limit,
                                        placeOfRow,
                                    ).executeAsList()
                                    .skipIdentity(SKIP_PLACE)
                        }
                        found +=
                            queries
                                .placesByTag(tag.key, tag.value, area.centre.lat, area.centre.lon, limit, placeOfRow)
                                .executeAsList()
                                .skipIdentity(SKIP_PLACE)
                    }
                    found.distinctBy { it.osm ?: it }.sortedBy { distanceMeters(it.point, area.centre) }
                } else {
                    val firstReq = normalizedRequired.entries.first()
                    val factPattern = "%\"${firstReq.key}\"%"
                    val excludedPattern = if ("no" !in firstReq.value) "%\"${firstReq.key}\":\"no\"%" else "__none__"
                    val candidates = ArrayList<OfflinePlace>()
                    val mapper = {
                        id: Long,
                        areaId: String,
                        name: String,
                        osmType: String?,
                        osmId: Long?,
                        key: String,
                        value: String,
                        category: String?,
                        lat: Double,
                        lon: Double,
                        locality: String?,
                        factsText: String,
                        ->
                        val base = placeOfRow(id, areaId, name, osmType, osmId, key, value, category, lat, lon, locality)
                        if (base === SKIP_PLACE) {
                            SKIP_PLACE
                        } else {
                            val facts =
                                try {
                                    SearchJson.decodeFromString(factsSerializer, factsText)
                                } catch (_: SerializationException) {
                                    emptyMap()
                                } catch (_: IllegalArgumentException) {
                                    emptyMap()
                                }
                            if (facts.matchesNormalizedRequiredFacts(normalizedRequired)) {
                                base.copy(facts = facts)
                            } else {
                                base.copy(facts = emptyMap())
                            }
                        }
                    }
                    for (tag in normalizedTags) {
                        if (view != null) {
                            candidates +=
                                queries
                                    .placesByTagInWithDetails(
                                        tag.key,
                                        tag.value,
                                        view.south,
                                        view.north,
                                        view.west,
                                        view.east,
                                        factPattern,
                                        excludedPattern,
                                        area.centre.lat,
                                        area.centre.lon,
                                        REQUIRED_FACT_FETCH_LIMIT,
                                        mapper,
                                    ).executeAsList()
                                    .skipIdentity(SKIP_PLACE)
                        }
                        candidates +=
                            queries
                                .placesByTagWithDetails(
                                    tag.key,
                                    tag.value,
                                    factPattern,
                                    excludedPattern,
                                    area.centre.lat,
                                    area.centre.lon,
                                    REQUIRED_FACT_FETCH_LIMIT,
                                    mapper,
                                ).executeAsList()
                                .skipIdentity(SKIP_PLACE)
                    }
                    candidates
                        .filter { it.facts.matchesNormalizedRequiredFacts(normalizedRequired) }
                        .distinctBy { it.osm ?: it }
                        .sortedBy { distanceMeters(it.point, area.centre) }
                }
            if (view == null) return@withContext unique.take(WordSearch.RESULTS)
            val (inside, outside) = unique.partition { view.contains(it.point) }
            inside.take(WordSearch.RESULTS) + outside.take(WordSearch.RESULTS)
        }

    override suspend fun hasFactKeys(
        keys: Set<String>,
        area: SearchArea,
    ): Boolean? =
        withContext(io) {
            if (queries.areas().executeAsList().isEmpty()) return@withContext null
            if (keys.isEmpty()) return@withContext true
            keys.any { key -> queries.hasDetailKey("%\"$key\"%").executeAsOneOrNull() != null }
        }

    /** [WordSearch.named] in the areas' places, for the tests of how a common word is read. */
    internal fun named(
        word: String,
        at: GeoPoint,
    ): List<OfflinePlace> = words.named(word, at)

    /** The areas' places as [WordSearch] reads them: each word of a name or a category is a row of `word`. */
    private val words =
        WordSearch(
            object : PlaceWords {
                override fun countFrom(word: String): Long = queries.countWordFrom(word, word.until()).executeAsOne()

                override fun count(word: String): Long = queries.countWord(word).executeAsOne()

                override fun from(
                    word: String,
                    at: GeoPoint,
                    limit: Long,
                ): List<OfflinePlace> =
                    queries.withWordFrom(word, word.until(), at.lat, at.lon, limit, placeOfRow).executeAsList().skipIdentity(SKIP_PLACE)

                override fun fromIn(
                    word: String,
                    box: GeoBox,
                    at: GeoPoint,
                    limit: Long,
                ): List<OfflinePlace> =
                    queries
                        .withWordFromIn(box.south, box.north, box.west, box.east, word, word.until(), at.lat, at.lon, limit, placeOfRow)
                        .executeAsList()
                        .skipIdentity(SKIP_PLACE)

                override fun fromWithin(
                    word: String,
                    view: GeoBox,
                    at: GeoPoint,
                    limit: Long,
                ): List<OfflinePlace> =
                    queries
                        .withWordFromWithin(
                            word,
                            word.until(),
                            view.south,
                            view.north,
                            view.west,
                            view.east,
                            at.lat,
                            at.lon,
                            limit,
                            placeOfRow,
                        ).executeAsList()
                        .skipIdentity(SKIP_PLACE)

                override fun exact(
                    word: String,
                    at: GeoPoint,
                    limit: Long,
                ): List<OfflinePlace> = queries.withWord(word, at.lat, at.lon, limit, placeOfRow).executeAsList().skipIdentity(SKIP_PLACE)

                override fun exactIn(
                    word: String,
                    box: GeoBox,
                    at: GeoPoint,
                    limit: Long,
                ): List<OfflinePlace> =
                    queries
                        .withWordIn(box.south, box.north, box.west, box.east, word, at.lat, at.lon, limit, placeOfRow)
                        .executeAsList()
                        .skipIdentity(SKIP_PLACE)

                override fun labels(
                    word: String,
                    at: GeoPoint,
                    limit: Long,
                ): List<OfflinePlace> =
                    queries
                        .labelsWithWord(word, at.lat, at.lon, limit, placeOfRow)
                        .executeAsList()
                        .skipIdentity(SKIP_PLACE)

                override fun countIn(box: GeoBox): Long = queries.countIn(box.south, box.north, box.west, box.east).executeAsOne()
            },
            boxFrom,
        )

    private companion object {
        /** How near a place of the areas (north, south, east or west) a point must be for their labels to name it. */
        const val NEAR_METERS = 500.0
    }
}

/** The first string after every string that starts with this one: the end of its index range. */
internal fun String.until(): String = dropLast(1) + (last() + 1)

/** The words a place is found by: those of its name, of its other names and of its category ("Café", "Street"). */
internal fun wordsOf(place: OfflinePlace): Set<String> =
    (
        normalizeForMatch(place.name).split(' ') + normalizeForMatch(place.category.orEmpty()).split(' ') +
            place.otherWords.orEmpty().split(' ')
    ).filter { it.isNotEmpty() }
        .toSet()

/** The words of a place's name alone. */
internal fun nameWordsOf(place: OfflinePlace): Set<String> = normalizeForMatch(place.name).split(' ').filter { it.isNotEmpty() }.toSet()

/** The words of a place's locality ("Hottingen, Zürich"), which find it too: "bahnhofstrasse winterthur". */
internal fun localityWords(locality: String?): Set<String> =
    normalizeForMatch(locality.orEmpty()).split(' ').filter { it.isNotEmpty() }.toSet()

/** Rows and points of places, in arrays: an area can have a hundred thousand. */
private class PlacePoints {
    private var ids = LongArray(INITIAL)
    private var points = DoubleArray(2 * INITIAL)
    private var size = 0

    fun add(
        id: Long,
        lat: Double,
        lon: Double,
    ) {
        if (size == ids.size) {
            ids = ids.copyOf(2 * size)
            points = points.copyOf(4 * size)
        }
        ids[size] = id
        points[2 * size] = lat
        points[2 * size + 1] = lon
        size++
    }

    fun forEach(action: (id: Long, lat: Double, lon: Double) -> Unit) {
        for (i in 0 until size) action(ids[i], points[2 * i], points[2 * i + 1])
    }

    private companion object {
        const val INITIAL = 1024
    }
}

private val SKIP_PLACE = OfflinePlace("", null, "", "", null, GeoPoint(0.0, 0.0))

internal fun <T : Any> List<T>.skipIdentity(sentinel: T): List<T> = if (none { it === sentinel }) this else filterNot { it === sentinel }

/** A place as the index stores it ([OfflinePlacesDatabase]'s `place` row), or [SKIP_PLACE] if its coordinates are invalid. */
private val placeOfRow: (
    Long,
    String,
    String,
    String?,
    Long?,
    String,
    String,
    String?,
    Double,
    Double,
    String?,
) -> OfflinePlace = {
    _: Long,
    _: String,
    name: String,
    osmType: String?,
    osmId: Long?,
    key: String,
    value: String,
    category: String?,
    lat: Double,
    lon: Double,
    locality: String?,
    ->
    geoPointOrNull(lat, lon)?.let { point ->
        OfflinePlace(name, osmOf(osmType, osmId), key, value, category, point, locality)
    } ?: SKIP_PLACE
}

private fun osmOf(
    type: String?,
    id: Long?,
): OsmId? {
    val osmType = OsmType.entries.firstOrNull { it.name == type } ?: return null
    val validId = id?.takeIf { it > 0L } ?: return null
    return OsmId(osmType, validId)
}

/** Pieces of one street (or other place without an OSM element) closer than this are one result. */
private const val SAME_PIECE_METERS = 1_500.0

private const val REQUIRED_FACT_FETCH_LIMIT = 500L
private val factsSerializer = MapSerializer(String.serializer(), String.serializer())

/**
 * Keeps the first of the places without an OSM element that share a name and a category within
 * [SAME_PIECE_METERS]: the tiles cut a street into a piece per tile. Each name is normalized once,
 * and a place is compared only with the kept pieces of its own name and category.
 */
internal fun List<OfflinePlace>.withoutRepeatedPieces(): List<OfflinePlace> {
    val kept = ArrayList<OfflinePlace>(size)
    val keptPieces = HashMap<Pair<String?, String>, MutableList<GeoPoint>>()
    for (place in this) {
        if (place.osm != null) {
            kept += place
            continue
        }
        val pieces = keptPieces.getOrPut(place.category to normalizeForMatch(place.name)) { ArrayList() }
        if (pieces.none { distanceMeters(it, place.point) <= SAME_PIECE_METERS }) {
            pieces += place.point
            kept += place
        }
    }
    return kept
}
