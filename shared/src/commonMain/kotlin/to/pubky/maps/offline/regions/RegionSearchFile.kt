package to.pubky.maps.offline.regions

import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.Localities
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.PlaceWords
import to.pubky.maps.offline.WordSearch
import to.pubky.maps.offline.until
import to.pubky.maps.place.BitcoinPlace
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MotorhomePlace
import to.pubky.maps.place.TimedBitcoin
import to.pubky.maps.place.TimedMotorhome
import to.pubky.maps.place.TimedVegan
import to.pubky.maps.place.TimedWheelchair
import to.pubky.maps.place.VeganPlace
import to.pubky.maps.place.WheelchairPlace
import to.pubky.maps.place.expandedForSiteProximity
import to.pubky.maps.place.filterTimedMotorhomes
import to.pubky.maps.place.hasBitcoinFromFacts
import to.pubky.maps.place.isPoiDetailsKind
import to.pubky.maps.place.isWheelchairPlaceKind
import to.pubky.maps.place.motorhomePlaceFromFacts
import to.pubky.maps.place.osmBitcoinPlace
import to.pubky.maps.place.osmTagValues
import to.pubky.maps.place.splitBoxesAround
import to.pubky.maps.place.splitViewBoxes
import to.pubky.maps.place.squaredDegreeDistance
import to.pubky.maps.place.veganFromFacts
import to.pubky.maps.place.wheelchairFromFacts
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.categoryOf
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.matchesNormalizedRequiredFacts
import to.pubky.maps.search.normalizeForMatch
import to.pubky.maps.search.normalizeRequiredFacts
import to.pubky.maps.search.umlautSpellingFolded
import to.pubky.maps.search.umlautsSpelled
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * An SQLite file opened read-only, as a region's search file is read: one statement at a time, with
 * whole numbers, texts and nulls as its arguments. Calls block on disk and may come from any thread.
 */
interface SqliteReader {
    fun <T> query(
        sql: String,
        args: List<Any?> = emptyList(),
        read: (SqliteRow) -> T,
    ): List<T>

    fun close()
}

/** A row of a [SqliteReader]'s answer; columns count from 0. */
interface SqliteRow {
    fun long(column: Int): Long?

    fun text(column: Int): String?

    fun bytes(column: Int): ByteArray?
}

/** The file is not a region search file of a format this app reads. */
class RegionSearchFormatException(
    message: String,
) : Exception(message)

/**
 * The file is no SQLite database, or SQLite finds it damaged. A [SqliteReader] throws it for that
 * alone, opening or asking: any other failure (the disk does not answer) may pass by itself.
 */
class SqliteDamagedException(
    message: String,
) : Exception(message)

/** What a region says of where a point lies: its district and town, or that no label of the region reaches it ([name] null). */
internal class Located(
    val name: String?,
)

/** A house of a street: what a search for "Bahnhofstrasse 12" finds. */
internal data class House(
    val number: String,
    val lat: Long,
    val lon: Long,
    val osm: OsmId?,
    /** The row of its postcode and town in the file's `area` table, or 0 for none. */
    val area: Long,
)

/**
 * A region's search file (`<region>.search.db`, format 1 of the region packs' pipeline): its named
 * places by the words of their names, its addresses by street and house number, the OpenStreetMap
 * details of its places and the district and town of a point. The file stores coordinates as whole
 * numbers of 1e-7 degrees and a place's kind as its OpenStreetMap tag; the kind's name ("Café") is
 * this app's ([categoryOf]), and so are the words a kind is found by.
 */
internal class RegionSearchFile private constructor(
    private val db: SqliteReader,
    /** The box of the file's places, in 1e-7 degrees. */
    private val west: Long,
    private val south: Long,
    private val east: Long,
    private val north: Long,
    private val kinds: Map<Long, Kind>,
) : PlaceWords {
    private class Kind(
        val key: String,
        val value: String,
        val category: String?,
        val places: Long,
        val line: Boolean,
    ) {
        val normalizedKey: String = key.trim().lowercase()
        val words: List<String> = normalizeForMatch(category.orEmpty()).split(' ').filter { it.isNotEmpty() }
    }

    /** The kinds of the town and district labels, which come first among the places with a word. */
    private val labelKinds: List<Long> = kinds.filterValues { it.key == "place" }.keys.sorted()
    private val labelKindSet: Set<Long> = labelKinds.toSet()

    /** The kinds the Motorhomes layer reads (any `;`-delimited value counts), split once per file. */
    private val motorhomeKinds: List<Long> by lazy {
        kinds
            .filterValues { kind ->
                !kind.line && kind.value.osmTagValues().any { (kind.key to it) in MOTORHOME_TAG_PAIRS }
            }.keys
            .sorted()
    }

    /** The region's place labels that name the places around them, read once. */
    private val localities: Localities by lazy {
        val naming = kinds.filterValues { it.key == "place" && Localities.names(it.value) }
        if (naming.isEmpty()) {
            Localities(emptyList())
        } else {
            Localities(
                db
                    .query("SELECT name, kind, lat, lon FROM place WHERE kind IN (${naming.keys.sorted().joinToString(",")})") { row ->
                        val point = pointOrNull(row.long(2) ?: return@query null, row.long(3) ?: return@query null) ?: return@query null
                        OfflinePlace(
                            name = row.text(0).orEmpty(),
                            osm = null,
                            key = "place",
                            value = naming.getValue(row.long(1) ?: 0).value,
                            category = null,
                            point = point,
                        )
                    }.filterNotNull(),
            )
        }
    }

    fun close() = db.close()

    /** Whether the file's places reach [point] (their box, a little widened). */
    fun covers(point: GeoPoint): Boolean {
        val lat = e7(point.lat)
        val lon = e7(point.lon)
        val minLon = west - EDGE
        val maxLon = east + EDGE
        return lat in south - EDGE..north + EDGE &&
            (lon in minLon..maxLon || lon + FULL_CIRCLE_E7 in minLon..maxLon || lon - FULL_CIRCLE_E7 in minLon..maxLon)
    }

    // Words

    /** The numbers of the words that start with [word], which are one range as the file numbers them; null when none does. */
    private fun termsFrom(word: String): LongRange? =
        ranges
            .of(word) {
                // The words are numbered in their order: the first and the last of them are the range.
                db
                    .query("SELECT MIN(id), MAX(id) FROM term WHERE word >= ? AND word < ?", listOf(word, word.until())) { row ->
                        val first = row.long(0)
                        val last = row.long(1)
                        if (first == null || last == null) LongRange.EMPTY else first..last
                    }.firstOrNull() ?: LongRange.EMPTY
            }.takeUnless { it.isEmpty() }

    private fun term(word: String): Long? =
        terms
            .of(word) { db.query("SELECT id FROM term WHERE word = ?", listOf(word)) { it.long(0) }.firstOrNull() ?: NO_TERM }
            .takeUnless { it == NO_TERM }

    /**
     * What the file answered, kept: the file never changes, one search asks about a word or kind set
     * several times, and the next key typed asks about the same words again. Threads may ask
     * together; one that loses its answer to another's asks the file once more.
     */
    private class Kept<K : Any, V : Any>(
        private val maxEntries: Int = KEPT_WORDS,
    ) {
        @Volatile
        private var answers: Map<K, V> = emptyMap()

        inline fun of(
            key: K,
            ask: () -> V,
        ): V {
            answers[key]?.let { return it }
            val answer = ask()
            val known = answers
            answers = if (known.size >= maxEntries) mapOf(key to answer) else known + (key to answer)
            return answer
        }
    }

    private data class KindRowsKey(
        val ofKinds: List<Long>,
        val viewArgs: List<Long>,
        val lat: Long,
        val lon: Long,
        val limit: Long,
        val sortLabels: Boolean,
    )

    private val ranges = Kept<String, LongRange>()
    private val terms = Kept<String, Long>()
    private val countsFrom = Kept<String, Long>()
    private val counts = Kept<String, Long>()
    private val detailKeys = Kept<String, Boolean>()
    private val kindRows = Kept<KindRowsKey, List<Row>>(KEPT_KIND_QUERIES)

    /** Whether any row in this file's `details` table contains JSON key [key]. */
    fun hasDetailKey(key: String): Boolean =
        detailKeys.of(key) {
            db.query("SELECT 1 FROM details WHERE facts LIKE ? LIMIT 1", listOf("%\"$key\"%")) { it.long(0) }.isNotEmpty()
        }

    /** The kinds whose name has a word that starts with [word] (or is [word] itself): "cafe" finds every café. */
    private fun kindsFor(
        word: String,
        whole: Boolean = false,
    ): List<Long> = kinds.filterValues { kind -> kind.words.any { if (whole) it == word else it.startsWith(word) } }.keys.sorted()

    override fun countFrom(word: String): Long =
        countsFrom.of(word) {
            val named =
                if (word.length <= PREFIX_LETTERS) {
                    db.query("SELECT places FROM prefix WHERE prefix = ?", listOf(word)) { it.long(0) }.firstOrNull() ?: 0
                } else {
                    db
                        .query(
                            "SELECT COALESCE(SUM(places), 0) FROM term WHERE word >= ? AND word < ?",
                            listOf(word, word.until()),
                        ) { it.long(0) }
                        .firstOrNull() ?: 0
                }
            named + kindsFor(word).sumOf { kinds.getValue(it).places }
        }

    override fun count(word: String): Long =
        counts.of(word) {
            val named = db.query("SELECT places FROM term WHERE word = ?", listOf(word)) { it.long(0) }.firstOrNull() ?: 0
            named + kindsFor(word, whole = true).sumOf { kinds.getValue(it).places }
        }

    /**
     * Places matching any OSM tag in [tags], also as one value of a `;` list (in view first, then
     * nearest [SearchArea.centre]), used by multilingual category search regardless of the language
     * the user typed.
     */
    fun placesByTags(
        tags: List<OsmTag>,
        area: SearchArea,
        requiredFacts: Map<String, Set<String>> = emptyMap(),
    ): List<OfflinePlace> {
        if (tags.isEmpty()) return emptyList()
        val wanted = tags.mapTo(HashSet(tags.size)) { it.key.trim().lowercase() to it.value.trim().lowercase() }
        val wantedKeys = wanted.mapTo(HashSet(wanted.size)) { it.first }
        // A kind whose value is a `;` list (`restaurant;cafe`) holds each of its values; check the key
        // first so unrelated kinds do not split their values.
        val ofKinds =
            kinds
                .filterValues { kind ->
                    kind.normalizedKey in wantedKeys &&
                        kind.value.osmTagValues().any { (kind.normalizedKey to it) in wanted }
                }.keys
                .sorted()
        if (ofKinds.isEmpty()) return emptyList()
        val normalizedRequired = normalizeRequiredFacts(requiredFacts) ?: return emptyList()
        if (normalizedRequired.isNotEmpty()) return placesByTagsWithFacts(ofKinds, area, normalizedRequired)
        val limit = WordSearch.RESULTS.toLong()
        val at = area.centre
        val near = Near(at)
        val count = ofKinds.sumOf { kinds.getValue(it).places }
        val view = area.viewToAsk
        val inView =
            if (view != null) {
                if (count > THROUGH_WORDS && countIn(view) < count) {
                    inBox(view, terms = null, ofKinds = ofKinds, at = at, limit = limit, labels = true)
                } else {
                    places(ofKinds(ofKinds, view, near, limit, labelsFirst = false))
                }
            } else {
                emptyList()
            }
        val nearest =
            if (count <= THROUGH_WORDS) {
                places(ofKinds(ofKinds, view = null, near = near, limit = limit, labelsFirst = false))
            } else {
                var found: List<OfflinePlace> = emptyList()
                for (half in listOf(0.05, 0.2, 1.0)) {
                    val boxes = splitViewBoxes(at.lon - half, at.lat - half, at.lon + half, at.lat + half)
                    if (boxes.sumOf(::countIn) >= count) break
                    found =
                        boxes
                            .flatMap { inBox(it, terms = null, ofKinds = ofKinds, at = at, limit = limit, labels = true) }
                            .distinctBy { it.osm ?: it }
                            .sortedBy { squaredDegreeDistance(it.point, at) }
                            .take(limit.toInt())
                    if (found.size >= WordSearch.RESULTS) break
                }
                if (found.size >= WordSearch.RESULTS) {
                    found
                } else {
                    places(ofKinds(ofKinds, view = null, near = near, limit = limit, labelsFirst = false))
                }
            }
        return (inView + nearest).distinctBy { it.osm ?: it }
    }

    private fun placesByTagsWithFacts(
        ofKinds: List<Long>,
        area: SearchArea,
        requiredFacts: Map<String, Set<String>>,
    ): List<OfflinePlace> {
        val near = Near(area.centre)
        val clauses = ArrayList<String>()
        val factArgs = ArrayList<Any?>()
        for ((key, allowed) in requiredFacts) {
            clauses += "d.facts LIKE ?"
            factArgs += "%\"$key\"%"
            if ("no" !in allowed) {
                clauses += "d.facts NOT LIKE ? AND d.facts NOT LIKE ?"
                factArgs += "%\"$key\":\"no\"%"
                factArgs += "%\"$key\": \"no\"%"
            }
        }
        val factClauses = clauses.joinToString(" AND ")
        val queryLimit = WordSearch.RESULTS.toLong() * 12

        fun query(view: GeoBox?): List<OfflinePlace> {
            val rows =
                db
                    .query(
                        "SELECT $COLUMNS, d.facts FROM place p " +
                            "JOIN details d ON d.osm_id = p.osm_id AND d.osm_type = p.osm_type " +
                            "WHERE p.kind IN (${ofKinds.joinToString(",")})${inView(view)} AND $factClauses " +
                            "ORDER BY $NEAR LIMIT ?",
                        viewArgs(view) + factArgs + near.args + queryLimit,
                    ) { cursor ->
                        val r = row(cursor)
                        val factsText = cursor.text(12) ?: return@query null
                        val facts =
                            try {
                                SearchJson.decodeFromString(FACTS, factsText)
                            } catch (_: SerializationException) {
                                return@query null
                            } catch (_: IllegalArgumentException) {
                                return@query null
                            }
                        if (!facts.matchesNormalizedRequiredFacts(requiredFacts)) return@query null
                        r to facts
                    }.filterNotNull()
            if (rows.isEmpty()) return emptyList()
            val factsByOsm =
                rows.mapNotNull { (r, facts) -> osmOf(r.osmType, r.osmId)?.let { it to facts } }.toMap()
            return places(rows.map { it.first })
                .map { place -> place.copy(facts = place.osm?.let(factsByOsm::get).orEmpty()) }
                .take(WordSearch.RESULTS)
        }

        val inView = area.viewToAsk?.let(::query).orEmpty()
        val nearest = query(view = null)
        return (inView + nearest).distinctBy { it.osm ?: it }
    }

    override fun from(
        word: String,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> = byWords(termsFrom(word), kindsFor(word), view = null, at, limit, labelsFirst = false)

    override fun fromWithin(
        word: String,
        view: GeoBox,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> {
        val count = countFrom(word)
        // The same places, read through the view's cells when the word is in more places than the view holds.
        return if (count > THROUGH_WORDS && countIn(view) < count) {
            inBox(view, termsFrom(word), kindsFor(word), at, limit, labels = true)
        } else {
            byWords(termsFrom(word), kindsFor(word), view, at, limit, labelsFirst = false)
        }
    }

    override fun exact(
        word: String,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> = byWords(term(word)?.let { it..it }, kindsFor(word, whole = true), view = null, at, limit, labelsFirst = true)

    override fun labels(
        word: String,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> {
        if (labelKinds.isEmpty()) return emptyList()
        val near = Near(at)
        val found = ArrayList<Row>()
        term(word)?.let { named ->
            found +=
                db.query(
                    "SELECT $COLUMNS FROM word w CROSS JOIN place p ON p.id = w.place " +
                        "WHERE w.term = ? AND p.kind IN (${labelKinds.joinToString(",")}) ORDER BY $NEAR LIMIT ?",
                    listOf(named) + near.args + limit,
                    ::row,
                )
        }
        val kindsNamed = kindsFor(word, whole = true).filter { it in labelKinds }
        if (kindsNamed.isNotEmpty()) found += ofKinds(kindsNamed, view = null, near, limit, labelsFirst = false)
        return places(found.distinctBy { it.id }.sortedBy(near::of).take(limit.toInt()))
    }

    override fun fromIn(
        word: String,
        box: GeoBox,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> = inBox(box, termsFrom(word), kindsFor(word), at, limit, labels = true)

    override fun exactIn(
        word: String,
        box: GeoBox,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> = inBox(box, term(word)?.let { it..it }, kindsFor(word, whole = true), at, limit, labels = false)

    override fun countIn(box: GeoBox): Long = Cells.of(box, this)?.let(::held)?.first ?: 0

    /** How many places the grid cells [cells] hold, and how many of the cells hold any. */
    private fun held(cells: Cells): Pair<Long, Long> =
        db
            .query("$BAND SELECT COALESCE(SUM(c.places), 0), COUNT(*) FROM $BAND_CELLS", cells.args) {
                (it.long(0) ?: 0) to
                    (it.long(1) ?: 0)
            }.firstOrNull() ?: (0L to 0L)

    /**
     * The [limit] places nearest [at] with a word of [terms] or of a kind of [ofKinds], in [view] when
     * given, read through the words and through the kinds; town and district labels first when
     * [labelsFirst]. The kinds' numbers are the file's own and go into the statement as they are:
     * a short word names hundreds of kinds, more than a statement takes as arguments on older phones.
     */
    private fun byWords(
        terms: LongRange?,
        ofKinds: List<Long>,
        view: GeoBox?,
        at: GeoPoint,
        limit: Long,
        labelsFirst: Boolean,
    ): List<OfflinePlace> {
        val near = Near(at)
        val found = ArrayList<Row>()
        if (terms != null) {
            found +=
                db.query(
                    "SELECT DISTINCT $COLUMNS FROM word w CROSS JOIN place p ON p.id = w.place " +
                        "WHERE w.term BETWEEN ? AND ?${inView(view)} ORDER BY ${order(labelsFirst)} LIMIT ?",
                    listOf(terms.first, terms.last) + viewArgs(view) + near.args + limit,
                    ::row,
                )
        }
        if (ofKinds.isNotEmpty()) found += ofKinds(ofKinds, view, near, limit, labelsFirst)
        val nearest = compareBy(near::of)
        val ordered = if (labelsFirst) compareBy<Row> { it.kind !in labelKindSet }.then(nearest) else nearest
        return places(found.distinctBy { it.id }.sortedWith(ordered).take(limit.toInt()))
    }

    private fun ofKinds(
        ofKinds: List<Long>,
        view: GeoBox?,
        near: Near,
        limit: Long,
        labelsFirst: Boolean,
    ): List<Row> {
        // When every matching kind is non-label (or every one is a label), SQLite's label sort is constant.
        val sortLabels =
            labelsFirst &&
                labelKindSet.isNotEmpty() &&
                ofKinds.any { it in labelKindSet } &&
                ofKinds.any { it !in labelKindSet }
        val vArgs = viewArgs(view)
        return kindRows.of(KindRowsKey(ofKinds, vArgs, near.lat, near.lon, limit, sortLabels)) {
            db.query(
                "SELECT $COLUMNS FROM place p WHERE p.kind IN (${ofKinds.joinToString(",")})${inView(view)} " +
                    "ORDER BY ${order(sortLabels)} LIMIT ?",
                vArgs + near.args + limit,
                ::row,
            )
        }
    }

    private fun inView(view: GeoBox?): String = if (view == null) "" else " AND p.lat BETWEEN ? AND ? AND p.lon BETWEEN ? AND ?"

    private fun viewArgs(view: GeoBox?): List<Long> = view?.let { listOf(e7(it.south), e7(it.north), e7(it.west), e7(it.east)) }.orEmpty()

    private fun order(labelsFirst: Boolean): String =
        if (labelsFirst && labelKinds.isNotEmpty()) "p.kind IN (${labelKinds.joinToString(",")}) DESC, $NEAR" else NEAR

    /**
     * The [limit] places nearest [at] in [box] with a word of [terms] or of a kind of [ofKinds], read
     * through the box's grid cells; without the town and district labels unless [labels].
     *
     * The places with a word are read through the words of the cells' places (`place_word`, two
     * numbers a row), so a place's own row is read only when it has the word. The places of a kind
     * are read through the index of kinds, a look-up for each cell and kind, unless that is more
     * look-ups than the cells have places ("shop" names four hundred kinds): then the cells' places
     * are read and their kind compared.
     */
    private fun inBox(
        box: GeoBox,
        terms: LongRange?,
        ofKinds: List<Long>,
        at: GeoPoint,
        limit: Long,
        labels: Boolean,
    ): List<OfflinePlace> {
        if (terms == null && ofKinds.isEmpty()) return emptyList()
        val cells = Cells.of(box, this) ?: return emptyList()
        val near = Near(at)
        val noLabels = if (labels || labelKinds.isEmpty()) "" else " AND p.kind NOT IN (${labelKinds.joinToString(",")})"
        val where = "WHERE p.lat BETWEEN ? AND ? AND p.lon BETWEEN ? AND ?$noLabels ORDER BY $NEAR LIMIT ?"
        val args = cells.args + viewArgs(box) + near.args + limit
        val found = ArrayList<Row>()
        if (terms != null) {
            found +=
                db.query(
                    "$BAND SELECT DISTINCT $COLUMNS FROM $BAND_CELLS " +
                        "CROSS JOIN place_word x ON x.place BETWEEN c.first AND c.first + c.places - 1 " +
                        "AND x.term BETWEEN ${terms.first} AND ${terms.last} CROSS JOIN place p ON p.id = x.place $where",
                    args,
                    ::row,
                )
        }
        if (ofKinds.isNotEmpty()) {
            val (places, withPlaces) = held(cells)
            // "+" keeps SQLite from the index of kinds: it then reads the cells' places in their order.
            val kind = if (ofKinds.size * withPlaces <= places) "p.kind" else "+p.kind"
            found +=
                db.query(
                    "$BAND SELECT $COLUMNS FROM $BAND_CELLS CROSS JOIN place p ON $kind IN (${ofKinds.joinToString(",")}) " +
                        "AND p.id BETWEEN c.first AND c.first + c.places - 1 $where",
                    args,
                    ::row,
                )
        }
        return places(found.distinctBy { it.id }.sortedBy(near::of).take(limit.toInt()))
    }

    /** The grid cells a box touches, cut to the file's own box: rows from the south pole, columns from 180 degrees west. */
    private class Cells(
        val southRow: Long,
        val northRow: Long,
        val westColumn: Long,
        val eastColumn: Long,
    ) {
        val args: List<Long> get() = listOf(southRow, northRow, westColumn, eastColumn)

        companion object {
            fun of(
                box: GeoBox,
                file: RegionSearchFile,
            ): Cells? {
                // A NaN edge holds no cell, and e7 would throw on it.
                if (box.south.isNaN() || box.north.isNaN() || box.west.isNaN() || box.east.isNaN()) return null
                val south = maxOf(e7(box.south), file.south)
                val north = minOf(e7(box.north), file.north)
                val west = maxOf(e7(box.west), file.west)
                val east = minOf(e7(box.east), file.east)
                if (south > north || west > east) return null
                return Cells(
                    southRow = (south + SOUTH_POLE) / CELL,
                    northRow = (north + SOUTH_POLE) / CELL,
                    westColumn = (west + DATE_LINE) / CELL,
                    eastColumn = (east + DATE_LINE) / CELL,
                )
            }
        }
    }

    /** A place's row as the queries read it ([COLUMNS]). */
    private class Row(
        val id: Long,
        val name: String,
        val alt: String?,
        val osmType: Long?,
        val osmId: Long?,
        val kind: Long,
        val lat: Long,
        val lon: Long,
        val locality: Long?,
        val street: Long?,
        val number: String?,
        val area: Long?,
    )

    private fun row(row: SqliteRow) =
        Row(
            id = row.long(0) ?: 0,
            name = row.text(1).orEmpty(),
            alt = row.text(2),
            osmType = row.long(3),
            osmId = row.long(4),
            kind = row.long(5) ?: 0,
            lat = row.long(6) ?: 0,
            lon = row.long(7) ?: 0,
            locality = row.long(8),
            street = row.long(9),
            number = row.text(10),
            area = row.long(11),
        )

    /** Squared distances from a point, in the file's units, as the queries order by them. */
    private class Near(
        at: GeoPoint,
    ) {
        val lat = e7(at.lat)
        val lon = e7(at.lon)
        val args: List<Long> = listOf(lat, lat, lon, lon, lon, lon)

        fun of(row: Row): Double = distance(row.lat, row.lon)

        fun distance(
            pointLat: Long,
            pointLon: Long,
        ): Double {
            val dLat = (pointLat - lat).toDouble()
            val rawLon = abs(pointLon - lon)
            val dLon = minOf(rawLon, FULL_CIRCLE_E7 - rawLon).toDouble()
            return dLat * dLat + dLon * dLon
        }
    }

    private fun places(rows: List<Row>): List<OfflinePlace> {
        val localities = names("locality", rows.mapNotNull { it.locality })
        val streets = names("street", rows.mapNotNull { it.street })
        val areas = names("area", rows.mapNotNull { it.area })
        return rows.mapNotNull { row ->
            val point = pointOrNull(row.lat, row.lon) ?: return@mapNotNull null
            val kind = kinds[row.kind]
            val streetName = row.street?.let(streets::get)
            val displayName =
                if (kind != null && kind.key.isNotEmpty()) {
                    to.pubky.maps.place
                        .resolveAddressPlaceName(
                            name = row.name,
                            street = streetName,
                            houseNumber = row.number,
                            osmKey = kind.key,
                            osmValue = kind.value,
                            category = kind.category,
                        ) ?: row.name
                } else {
                    row.name
                }
            OfflinePlace(
                name = displayName,
                osm = osmOf(row.osmType, row.osmId),
                key = kind?.key.orEmpty(),
                value = kind?.value.orEmpty(),
                category = kind?.category,
                point = point,
                locality = row.locality?.let(localities::get),
                otherWords = row.alt,
                address = row.street?.let { addressLine(streetName, row.number, row.area?.let(areas::get)) },
            )
        }
    }

    /** The names of the rows [ids] of [table] (`locality`, `street` or `area`), read together. */
    private fun names(
        table: String,
        ids: Collection<Long>,
    ): Map<Long, String> {
        val wanted = ids.filter { it != 0L }.distinct()
        if (wanted.isEmpty()) return emptyMap()
        // The numbers are the file's own rows, so they go into the statement as they are.
        return db
            .query("SELECT id, name FROM $table WHERE id IN (${wanted.joinToString(",")})") { (it.long(0) ?: 0) to it.text(1).orEmpty() }
            .toMap()
    }

    // Addresses

    /**
     * The houses a query names by street and number ("bahnhofstrasse 12", "12 rue de berne", also
     * with their town or postcode: "bahnhofstrasse 12 winterthur"), up to [limit]: those whose number
     * takes the most of the typed words first ("5 a" before a house 5 in a town that starts with a),
     * then nearest [at] first. [words] are all the query's words as [normalizeForMatch] writes them,
     * a repeated one too ("1.1" is typed as "1 1"). A word that starts with a digit is the house
     * number; the others must each start a word of the street's name, of the house's postcode and
     * town, or of the district and town its point lies in, and one of them a word of the street's name.
     *
     * Words that may spell umlauts as "ae", "oe" or "ue" ([umlautSpellingFolded]: "muehlestrasse 5
     * zuerich") are read a second time, spelled: those houses come after all the houses the words
     * find as typed, so a spelling never takes the place of a house found as typed. Without
     * [umlautSpellings] the words are read only as typed (the tests compare both).
     *
     * After the houses come what a person who types an address also means: the named places with
     * the address of one of the first [WITH_PLACES] houses (the museum at Heimplatz 1), and the
     * street of the first.
     */
    fun houses(
        words: List<String>,
        at: GeoPoint,
        limit: Int,
        umlautSpellings: Boolean = true,
    ): List<OfflinePlace> {
        val numbers = numbersIn(words)
        if (numbers.isEmpty()) return emptyList()
        val near = Near(at)

        class Asked(
            val street: Street,
            val number: String,
            val elsewhere: List<String>,
            val numberWords: Int,
            /** Found with umlauts spelled ([Streets.named]). */
            val spelled: Boolean,
        )

        class Found(
            val asked: Asked,
            val house: House,
        ) {
            val distance = near.distance(house.lat, house.lon)
        }
        val streets = Streets(numbers.map { joined(it.first) }.toSet())
        val spelling = umlautSpellings && words.any { umlautSpellingFolded(it) != null }
        val passes = if (spelling) listOf(false, true) else listOf(false)
        val asked = ArrayList<Asked>()
        for ((typed, others) in numbers) {
            for (spelled in passes) {
                for (street in streets.named(others, spelled)) {
                    // What the street's name does not have must be where the house is: its town, its postcode.
                    val elsewhere = others.filterNot { street.has(it, spelled && umlautSpellingFolded(it) != null) }
                    if (elsewhere.size < others.size) {
                        asked += Asked(street, joined(typed), elsewhere, typed.count { it == ' ' } + 1, spelled)
                    }
                }
            }
        }
        streets.read(asked.map { it.street.id })
        val hits = asked.flatMap { ask -> streets.housesOf(ask.street.id).filter { it.second == ask.number }.map { Found(ask, it.first) } }
        val areas = names("area", hits.map { it.house.area })
        val found = hits.sortedWith(compareByDescending<Found> { it.asked.numberWords }.thenBy { it.distance })

        // The houses of [hits] whose town, postcode or district has the words their street does not;
        // with [spelled], also where those words spell its umlauts.
        fun housesIn(
            hits: List<Found>,
            spelled: Boolean,
        ) = hits.asSequence().mapNotNull { hit ->
            val housePoint = pointOrNull(hit.house.lat, hit.house.lon) ?: return@mapNotNull null
            val area = areas[hit.house.area]
            val locality = localities.at(hit.house.lat / E7, hit.house.lon / E7)
            if (hit.asked.elsewhere.isNotEmpty()) {
                val text = listOfNotNull(area, locality).joinToString(" ")
                val where = normalizeForMatch(text).split(' ')
                val spelledWhere by lazy(LazyThreadSafetyMode.NONE) { umlautsSpelled(text)?.split(' ').orEmpty() }
                val inPlace =
                    hit.asked.elsewhere.all { word ->
                        where.any { it.startsWith(word) } ||
                            (spelled && umlautSpellingFolded(word) != null && spelledWhere.any { it.startsWith(word) })
                    }
                if (!inPlace) return@mapNotNull null
            }
            // As Photon answers a house: a building, named by its street and number.
            hit to
                OfflinePlace(
                    name = "${hit.asked.street.name} ${hit.house.number}",
                    osm = hit.house.osm,
                    key = "building",
                    value = "yes",
                    category = null,
                    point = housePoint,
                    locality = locality,
                    address = area,
                    house = true,
                )
        }
        // The houses as typed first, as without spellings; the spelled ones only after them.
        val asTyped = housesIn(found.filterNot { it.asked.spelled }, spelled = false)
        val kept = ArrayList<OfflinePlace>()
        val listed =
            (if (spelling) asTyped + housesIn(found, spelled = true) else asTyped)
                // One element once for a number.
                .distinctBy { (_, place) -> place.osm?.let { it to place.name } ?: place }
                // A house that is no element of its own is the address of a named place: four shops
                // at Bahnhofplatz 15 are one address, the nearest of them.
                .filter { (_, place) ->
                    val same =
                        place.osm == null &&
                            kept.any {
                                it.name == place.name && it.address == place.address &&
                                    distanceMeters(it.point, place.point) <= SAME_ADDRESS_METERS
                            }
                    if (!same) kept += place
                    !same
                }.take(limit)
                .toList()
        val beside = listed.take(WITH_PLACES).flatMap { (hit, _) -> placesAt(hit.asked.street.id, hit.asked.number, hit.house) }
        val street = listed.firstOrNull()?.let { (hit, _) -> streetOf(hit.asked.street, hit.house) }
        return listed.map { it.second } + (beside + listOfNotNull(street)).distinctBy { it.osm ?: it }
    }

    /** The named places whose own address is the address street [street] and the number [number] ([joined]), around [house]. */
    private fun placesAt(
        street: Long,
        number: String,
        house: House,
    ): List<OfflinePlace> {
        val rows =
            splitBoxesAround(house.lat / E7, house.lon / E7, AT_ADDRESS_METERS).flatMap { box ->
                val cells = Cells.of(box, this) ?: return@flatMap emptyList()
                db.query(
                    "$BAND SELECT $COLUMNS FROM $BAND_CELLS CROSS JOIN place p ON p.id BETWEEN c.first AND c.first + c.places - 1 " +
                        // "+" keeps SQLite from an index of streets it would build over every place for this one question.
                        "WHERE +p.street = ? AND p.lat BETWEEN ? AND ? AND p.lon BETWEEN ? AND ?",
                    cells.args + street + viewArgs(box),
                    ::row,
                )
            }
        return places(rows.filter { row -> row.number?.let { joined(normalizeForMatch(it)) } == number }).distinctBy { it.osm ?: it }
    }

    /** The row of the street an address is on: the street of that name nearest [house], within [STREET_METERS]. */
    private fun streetOf(
        street: Street,
        house: House,
    ): OfflinePlace? {
        val housePoint = pointOrNull(house.lat, house.lon) ?: return null
        val word = street.words.maxByOrNull { it.length } ?: return null
        val named = term(word) ?: return null
        return splitBoxesAround(house.lat / E7, house.lon / E7, STREET_METERS)
            .flatMap { box -> inBox(box, named..named, emptyList(), housePoint, STREETS_NEAR, labels = false) }
            .sortedBy { squaredDegreeDistance(it.point, housePoint) }
            .firstOrNull { it.key == "highway" && it.name == street.name }
    }

    /**
     * What of [words] may be a house number, each with the words left beside it: a word that starts
     * with a digit ("12", "12a"), alone and with the one or two short words after it ("11 1" for
     * 11.1, "4 6" for 4-6, "12 a", "12 bis"); of several such words the last [MAX_NUMBER_WORDS] ("8400
     * Bahnhofstrasse 12": the postcode and the number). Nothing when no word is left beside it.
     */
    private fun numbersIn(words: List<String>): List<Pair<String, List<String>>> {
        val starts = words.indices.filter { words[it].first().isDigit() }.takeLast(MAX_NUMBER_WORDS)
        return starts
            .flatMap { start ->
                (1..MAX_NUMBER_PARTS).mapNotNull { parts ->
                    val end = start + parts
                    if (end > words.size) return@mapNotNull null
                    val more = words.subList(start + 1, end)
                    // A further part starts with a digit ("11 1") or is a few letters ("12 a", "12 bis").
                    if (more.any { it.length > MAX_NUMBER_PART_LETTERS || !(it.first().isDigit() || it.all(Char::isLetter)) }) {
                        return@mapNotNull null
                    }
                    val others = words.subList(0, start) + words.subList(end, words.size)
                    if (others.isEmpty()) null else words.subList(start, end).joinToString(" ") to others
                }
            }.distinct()
    }

    /** An address street as one search reads it: its row, its name and the words of its name. */
    private class Street(
        val id: Long,
        val name: String,
    ) {
        val words: List<String> = normalizeForMatch(name).split(' ').filter { it.isNotEmpty() }

        /** [words] with umlauts spelled "ae", "oe" and "ue" ([umlautsSpelled]); empty for a name without them. */
        private val spelledWords: List<String> by lazy(LazyThreadSafetyMode.NONE) {
            umlautsSpelled(name)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()
        }

        /**
         * Whether the word at [index] starts with [word]; with [spelled] (a [word] that may spell
         * umlauts, [umlautSpellingFolded]) also where the name has them: "bluetenweg" is Blütenweg,
         * "blue" no Blumenweg.
         */
        fun hasAt(
            index: Int,
            word: String,
            spelled: Boolean,
        ): Boolean = words[index].startsWith(word) || (spelled && spelledWords.getOrNull(index)?.startsWith(word) == true)

        /** Whether a word of the name starts with [word], as [hasAt]. */
        fun has(
            word: String,
            spelled: Boolean,
        ): Boolean = words.indices.any { hasAt(it, word, spelled) }

        /** Whether [word] is a whole word of the name, as [hasAt]. */
        fun hasWhole(
            word: String,
            spelled: Boolean,
        ): Boolean = word in words || (spelled && word in spelledWords)
    }

    /** The address streets and houses one search reads, each read once however many numbers the query may hold. */
    private inner class Streets(
        /** The house numbers looked for, as [joined] writes them. */
        private val wanted: Set<String>,
    ) {
        private val counts = HashMap<String, Long>()
        private val rows = HashMap<String, List<Long>>()
        private val read = HashMap<Long, Street?>()
        private val houses = HashMap<Long, List<Pair<House, String>>>()

        /**
         * The address streets with a word that starts with one of [words], at most [MAX_STREETS]. Any
         * of the words may be the street and the others its town, so each is looked up, the rarest
         * first; a word that starts a word of more than [MAX_STREETS_A_WORD] streets ("rue", "de") is
         * looked up only when no word is rarer. A street counts by the typed words that start a word
         * of its name, a word the more the fewer streets it starts a word of: "Grand-Rue" before
         * the hundreds of "Grand ...", "Rue de Berne" before "Rue de ...", and "Hofstr" finds
         * Hofstrasse beside a town that hundreds of streets are named after. Then those with the most
         * typed words whole, then those with the fewest words nobody typed.
         *
         * [spelled] reads the words with umlauts spelled "ae", "oe" or "ue" ([umlautSpellingFolded]):
         * such a word is looked up and counted as the index writes the umlauts ("zuercher" as
         * "zurcher"), and a street has it as typed or where its name has the umlauts ([Street.hasAt]).
         */
        fun named(
            words: List<String>,
            spelled: Boolean,
        ): List<Street> {
            // Each word, the form looked up (with [spelled] its folded umlauts) and that form's streets.
            val typed =
                words
                    .distinct()
                    .map { word -> (if (spelled) umlautSpellingFolded(word) ?: word else word).let { Triple(word, it, count(it)) } }
                    .filter { it.third > 0 }
                    .sortedBy { it.third }
            val ids = LinkedHashSet<Long>()
            for ((index, entry) in typed.withIndex()) {
                if (index > 0 && entry.third > MAX_STREETS_A_WORD) break
                ids += rowsOf(entry.second)
            }
            val unread = ids.filterNot { it in read }
            if (unread.isNotEmpty()) {
                val names = names("street", unread)
                unread.forEach { id -> read[id] = names[id]?.let { Street(id, it) } }
            }

            class Ranked(
                val street: Street,
            ) {
                val weight = typed.sumOf { (word, form, streets) -> if (street.has(word, form != word)) 1.0 / streets else 0.0 }
                val whole = typed.count { (word, form) -> street.hasWhole(word, form != word) }
                val untyped = street.words.indices.count { i -> typed.none { (word, form) -> street.hasAt(i, word, form != word) } }
            }
            return ids
                .mapNotNull { read[it] }
                .map(::Ranked)
                .sortedWith(
                    compareByDescending<Ranked> { it.weight }
                        .thenByDescending { it.whole }
                        .thenBy { it.untyped }
                        .thenBy { it.street.id },
                ).take(MAX_STREETS)
                .map { it.street }
        }

        /** How many address streets have a word that starts with [word]. */
        private fun count(word: String): Long =
            counts.getOrPut(word) {
                db
                    .query("SELECT COALESCE(SUM(streets), 0) FROM term WHERE word >= ? AND word < ?", listOf(word, word.until())) {
                        it.long(0)
                    }.firstOrNull() ?: 0
            }

        /**
         * The address streets with a word that starts with [word]: those with the word itself
         * first, up to [MAX_STREETS_A_WORD] of each.
         */
        private fun rowsOf(word: String): List<Long> =
            rows.getOrPut(word) {
                val terms = termsFrom(word) ?: return@getOrPut emptyList()

                fun streets(range: LongRange) =
                    db.query(
                        "SELECT DISTINCT street FROM street_word WHERE term BETWEEN ? AND ? ORDER BY street LIMIT ?",
                        listOf(range.first, range.last, MAX_STREETS_A_WORD),
                    ) { it.long(0) ?: 0 }
                (term(word)?.let { streets(it..it) }.orEmpty() + streets(terms)).distinct()
            }

        /**
         * Reads the houses of the address streets [streets] with one of the numbers [wanted], in one
         * statement for those not read yet. A street of a country has tens of thousands of houses:
         * the others are passed over in the file's bytes, without a house made of them.
         */
        fun read(streets: List<Long>) {
            val unread = streets.distinct().filterNot { it in houses }
            if (unread.isEmpty()) return
            val found = HashMap<Long, ArrayList<Pair<House, String>>>()
            // The numbers are the file's own rows, so they go into the statement as they are.
            db
                .query(
                    "WITH asked(street) AS (VALUES ${unread.joinToString(",") { "($it)" }}) " +
                        "SELECT a.id, a.houses FROM asked CROSS JOIN address a " +
                        "ON a.id BETWEEN asked.street * $ADDRESS_STREET AND asked.street * $ADDRESS_STREET + ${ADDRESS_STREET - 1}",
                ) { row ->
                    val id = row.long(0) ?: 0
                    val list = found.getOrPut(id / ADDRESS_STREET) { ArrayList() }
                    unpackHouses(id % ADDRESS_STREET, row.bytes(1) ?: ByteArray(0), wanted)
                        .mapTo(list) { it to joined(normalizeForMatch(it.number)) }
                }
            unread.forEach { houses[it] = found[it].orEmpty() }
        }

        /** The houses [read] found for the address street [street], each with its number as [joined] writes it. */
        fun housesOf(street: Long): List<Pair<House, String>> = houses[street].orEmpty()
    }

    // Details and locality

    /**
     * The places in [box] (`south <= lat < north`, `west <= lon < east`) whose OpenStreetMap details
     * hold a `wheelchair` value the app reads (`yes`, `designated`, `limited`, `no`), read through
     * the file's place grid cells and joined with `details`. Streets, paths and platforms are left out.
     */
    fun wheelchairIn(box: GeoBox): List<WheelchairPlace> = timedWheelchairIn(box, 0L).mapNotNull { it.place }

    /**
     * Every qualifying element in [box] (`south <= lat < north`, `west <= lon < east`) with kept
     * `details`, paired with [fetchedAt] (`place = null` when its `details` hold no readable
     * `wheelchair` value, so a newer region suppresses older sources' badges for that element).
     * Streets, paths and platforms are left out.
     */
    fun timedWheelchairIn(
        box: GeoBox,
        fetchedAt: Long,
    ): List<TimedWheelchair> =
        timedDetailsIn(box, "d.facts LIKE '%\"wheelchair\"%'") { osm, lat, lon, name, kind, facts ->
            if (kind != null && !isWheelchairPlaceKind(kind.key, kind.value, kind.line)) return@timedDetailsIn null
            val place =
                facts?.let(::wheelchairFromFacts)?.let { access ->
                    WheelchairPlace(
                        osm = osm,
                        lat = lat,
                        lon = lon,
                        name = name,
                        access = access,
                        toilets = kind?.key == "amenity" && kind.value == "toilets",
                    )
                }
            TimedWheelchair(osm, place, fetchedAt)
        }.distinctBy { it.osm }

    /**
     * The places in [box] (`south <= lat < north`, `west <= lon < east`) whose OpenStreetMap details
     * hold a bitcoin acceptance tag (`currency:XBT`, `payment:lightning*`, `payment:onchain`), read
     * through the file's place grid cells and joined with `details`. Lines and routes are left out.
     */
    fun bitcoinIn(box: GeoBox): List<BitcoinPlace> = timedBitcoinIn(box, 0L).mapNotNull { it.place }

    /**
     * Every qualifying element in [box] (`south <= lat < north`, `west <= lon < east`) with kept
     * `details`, paired with [fetchedAt] (`place = null` when its `details` hold no bitcoin
     * acceptance tag, so a newer region suppresses older sources' badges for that element). Lines
     * and routes are left out.
     */
    fun timedBitcoinIn(
        box: GeoBox,
        fetchedAt: Long,
    ): List<TimedBitcoin> =
        timedDetailsIn(box, BITCOIN_FACTS_SQL) { osm, lat, lon, name, kind, facts ->
            if (kind?.line == true || kind?.key == "route") return@timedDetailsIn null
            val place = if (facts != null && hasBitcoinFromFacts(facts)) osmBitcoinPlace(osm, lat, lon, name) else null
            TimedBitcoin(osm, place, fetchedAt)
        }.distinctBy { it.osm }

    /**
     * The places in [box] (`south <= lat < north`, `west <= lon < east`) whose OpenStreetMap details
     * hold a `diet:vegan` value the app reads (`only`, `yes`, `limited`), read through the file's
     * place grid cells and joined with `details`. Streets, paths and platforms are left out.
     */
    fun veganIn(box: GeoBox): List<VeganPlace> = timedVeganIn(box, 0L).mapNotNull { it.place }

    /**
     * Every qualifying element in [box] (`south <= lat < north`, `west <= lon < east`) with kept
     * `details`, paired with [fetchedAt] (`place = null` when its `details` hold no readable
     * `diet:vegan` value, so a newer region suppresses older sources' badges for that element).
     * Streets, paths and platforms are left out.
     */
    fun timedVeganIn(
        box: GeoBox,
        fetchedAt: Long,
    ): List<TimedVegan> =
        timedDetailsIn(box, "d.facts LIKE '%\"diet:vegan\"%'") { osm, lat, lon, name, kind, facts ->
            if (kind != null && !isPoiDetailsKind(kind.key, kind.value, kind.line)) return@timedDetailsIn null
            val place =
                facts?.let(::veganFromFacts)?.let { vegan ->
                    VeganPlace(osm = osm, lat = lat, lon = lon, name = name, vegan = vegan)
                }
            TimedVegan(osm, place, fetchedAt)
        }.distinctBy { it.osm }

    /**
     * Motorhome sites (`tourism=caravan_site`), campsites (`tourism=camp_site`), sanitary dump
     * stations (`amenity=sanitary_dump_station`) and water points (`amenity=water_point`) in
     * [box] (including `;`-delimited tag values), with any kept details attached.
     */
    fun motorhomeIn(box: GeoBox): List<MotorhomePlace> = timedMotorhomeIn(box, 0L).mapNotNull { it.place }

    /**
     * Every qualifying motorhome/camping/service element in [box], paired with [fetchedAt] and any
     * kept `details` row (`LEFT JOIN`, so sites without optional detail tags still appear).
     */
    fun timedMotorhomeIn(
        box: GeoBox,
        fetchedAt: Long,
    ): List<TimedMotorhome> {
        if (motorhomeKinds.isEmpty()) return emptyList()
        val expanded = box.expandedForSiteProximity()
        val cells = Cells.of(expanded, this) ?: return emptyList()
        val southE7 = e7(expanded.south)
        val northE7 = e7(expanded.north)
        val westE7 = e7(expanded.west)
        val eastE7 = e7(expanded.east)
        val candidates =
            db
                .query(
                    "$BAND SELECT p.osm_type, p.osm_id, p.lat, p.lon, p.name, p.kind, d.facts " +
                        "FROM $BAND_CELLS CROSS JOIN place p ON p.id BETWEEN c.first AND c.first + c.places - 1 " +
                        "LEFT JOIN details d ON d.osm_id = p.osm_id AND d.osm_type = p.osm_type " +
                        "WHERE p.kind IN (${motorhomeKinds.joinToString(",")}) " +
                        "AND p.lat >= ? AND p.lat < ? AND p.lon >= ? AND p.lon < ?",
                    cells.args + listOf(southE7, northE7, westE7, eastE7),
                ) { row ->
                    val osm = osmOf(row.long(0), row.long(1)) ?: return@query null
                    val lat = (row.long(2) ?: return@query null) / E7
                    val lon = (row.long(3) ?: return@query null) / E7
                    val name = row.text(4)?.trim()?.ifEmpty { null }
                    val kind = kinds[row.long(5)] ?: return@query null
                    val place = motorhomePlaceFromFacts(osm, lat, lon, name, kind.key, kind.value, row.text(6)) ?: return@query null
                    TimedMotorhome(osm, place, fetchedAt) to place
                }.filterNotNull()
                .distinctBy { it.first.osm }
        return filterTimedMotorhomes(candidates, box)
    }

    // SQLite filters the JSON string in C and leaves non-matching rows as NULL so large detail
    // blobs without the layer's tag are neither allocated nor parsed while still yielding a decision.
    private inline fun <T : Any> timedDetailsIn(
        box: GeoBox,
        factsFilterSql: String,
        crossinline build: (osm: OsmId, lat: Double, lon: Double, name: String?, kind: Kind?, facts: String?) -> T?,
    ): List<T> {
        val cells = Cells.of(box, this) ?: return emptyList()
        val southE7 = e7(box.south)
        val northE7 = e7(box.north)
        val westE7 = e7(box.west)
        val eastE7 = e7(box.east)
        return db
            .query(
                "$BAND SELECT p.osm_type, p.osm_id, p.lat, p.lon, p.name, p.kind, " +
                    "CASE WHEN ($factsFilterSql) THEN d.facts ELSE NULL END " +
                    "FROM $BAND_CELLS CROSS JOIN place p ON p.id BETWEEN c.first AND c.first + c.places - 1 " +
                    "CROSS JOIN details d ON d.osm_id = p.osm_id AND d.osm_type = p.osm_type " +
                    "WHERE p.lat >= ? AND p.lat < ? AND p.lon >= ? AND p.lon < ?",
                cells.args + listOf(southE7, northE7, westE7, eastE7),
            ) { row ->
                val osm = osmOf(row.long(0), row.long(1)) ?: return@query null
                val lat = (row.long(2) ?: return@query null) / E7
                val lon = (row.long(3) ?: return@query null) / E7
                val point = geoPointOrNull(lat, lon) ?: return@query null
                val name = row.text(4)?.trim()?.ifEmpty { null }
                val kind = kinds[row.long(5)]
                val facts = row.text(6)
                build(osm, point.lat, point.lon, name, kind, facts)
            }.filterNotNull()
    }

    /** The OpenStreetMap details the file keeps for the element [osm] (tag names to values); null when it has none. */
    fun detailsOf(osm: OsmId): Map<String, String>? {
        val facts =
            db
                .query("SELECT facts FROM details WHERE osm_id = ? AND osm_type = ?", listOf(osm.id, typeNumber(osm.type))) { it.text(0) }
                .firstOrNull() ?: return null
        return try {
            SearchJson.decodeFromString(FACTS, facts)
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /**
     * The district and town of a place named [name] at [point] by the region's place labels
     * ([Localities.named]): [Located] with null when no label reaches it. Null itself when the file
     * has no place within [NEAR_METERS] of the point: a point farther from every place lies outside
     * the region's data (the box of a country reaches far over its neighbours), and another source
     * may know it.
     */
    fun localityOf(
        point: GeoPoint,
        name: String?,
    ): Located? {
        if (!covers(point)) return null
        if (splitBoxesAround(point.lat, point.lon, NEAR_METERS).none(::anyIn)) return null
        return Located(localities.named(name, point.lat, point.lon))
    }

    /** Whether a place lies in [box] itself: the grid's cells reach up to a kilometre beyond it. */
    private fun anyIn(box: GeoBox): Boolean {
        val cells = Cells.of(box, this) ?: return false
        return db
            .query(
                "$BAND SELECT 1 FROM $BAND_CELLS CROSS JOIN place p ON p.id BETWEEN c.first AND c.first + c.places - 1 " +
                    "WHERE p.lat BETWEEN ? AND ? AND p.lon BETWEEN ? AND ? LIMIT 1",
                cells.args + viewArgs(box),
            ) { it.long(0) }
            .isNotEmpty()
    }

    companion object {
        /** "PMRS", the file's `application_id`. */
        const val APPLICATION_ID = 0x504D5253L

        /** The format this app reads (`user_version`, and `format` in the file's `meta`). */
        const val FORMAT = 1L

        private const val COLUMNS =
            "p.id, p.name, p.alt, p.osm_type, p.osm_id, p.kind, p.lat, p.lon, p.locality, p.street, p.number, p.area"
        private const val NEAR =
            "(p.lat - ?) * (p.lat - ?) + MIN(CAST(p.lon - ? AS REAL) * (p.lon - ?), (3600000000.0 - ABS(p.lon - ?)) * (3600000000.0 - ABS(p.lon - ?)))"

        private const val E7 = 10_000_000.0
        private const val SOUTH_POLE = 900_000_000L
        private const val DATE_LINE = 1_800_000_000L
        private const val FULL_CIRCLE_E7 = 3_600_000_000L

        /** Side of a cell of the place grid, in 1e-7 degrees, and how many columns a row is numbered with. */
        private const val CELL = 100_000L
        private const val CELL_COLUMNS = 65_536L

        /** The rows of grid cells from the first argument to the second, then each row's cells between two columns. */
        private const val BAND = "WITH RECURSIVE band(y) AS (SELECT ? UNION ALL SELECT y + 1 FROM band WHERE y < ?)"
        private const val BAND_CELLS = "band CROSS JOIN cell c ON c.id BETWEEN band.y * $CELL_COLUMNS + ? AND band.y * $CELL_COLUMNS + ?"

        /** Side of a cell of the address grid, how a row's cells are numbered, and what a street's rows are numbered by. */
        private const val ADDRESS_CELL = 1_000_000L
        private const val ADDRESS_CELL_COLUMNS = 4_096L
        private const val ADDRESS_STREET = 8_388_608L

        /** The file counts the words that start with up to this many letters. */
        private const val PREFIX_LETTERS = 3

        /** How far beyond the box of its places a file still answers for a point, in 1e-7 degrees (about 1 km). */
        private const val EDGE = 100_000L

        /** As for the offline areas: a point farther than this from every place lies outside the map data. */
        private const val NEAR_METERS = 500.0

        /**
         * Streets whose houses are read for one address search, streets looked up for one of its
         * words, and number words tried ("25 Rue du 1er-Août, 2300 ...": the last three).
         */
        private const val MAX_STREETS = 100

        /** Places with a word of a street's name read around a house to find the street's own row. */
        private const val STREETS_NEAR = 50L
        private const val MAX_STREETS_A_WORD = 2_000L
        private const val MAX_NUMBER_WORDS = 3

        /** The words a house number is typed as at most ("11 1 a"), and the letters of each after the first. */
        private const val MAX_NUMBER_PARTS = 3
        private const val MAX_NUMBER_PART_LETTERS = 4

        /** A word in more places than this is read through the cells of a view, not through the words. */
        private const val THROUGH_WORDS = 5_000L

        /** How many words' or kind queries' answers are kept, and what is kept for a word the file does not have. */
        private const val KEPT_WORDS = 256
        private const val KEPT_KIND_QUERIES = 16
        private const val NO_TERM = -1L

        /** The first houses of an answer whose places at the same address are listed too, and how near the house those lie. */
        private const val WITH_PLACES = 3
        private const val AT_ADDRESS_METERS = 150.0

        /** How far from a house its street's own row is looked for: as far as two pieces of one street are one row. */
        private const val STREET_METERS = 1_500.0

        /** Nearer than this, two houses of one street, number, postcode and town that are no elements are one address. */
        private const val SAME_ADDRESS_METERS = 300.0

        private val FACTS = MapSerializer(String.serializer(), String.serializer())

        private const val BITCOIN_FACTS_SQL =
            "d.facts LIKE '%\"currency:XBT\"%' OR d.facts LIKE '%\"payment:lightning\"%' " +
                "OR d.facts LIKE '%\"payment:lightning_contactless\"%' OR d.facts LIKE '%\"payment:onchain\"%'"

        /** The tables read as the file is opened. */
        private val TABLES = listOf("meta", "kind")

        /**
         * Reads [db] as a region search file; closes it and throws [RegionSearchFormatException]
         * when it is another file, another format or damaged. Any other failure of [db] is thrown
         * as it is, the file closed.
         */
        fun open(db: SqliteReader): RegionSearchFile {
            try {
                val id = db.query("PRAGMA application_id") { it.long(0) }.firstOrNull()
                if (id != APPLICATION_ID) throw RegionSearchFormatException("The file is not a region search file")
                val version = db.query("PRAGMA user_version") { it.long(0) }.firstOrNull()
                if (version != FORMAT) throw RegionSearchFormatException("The search file has format $version, not $FORMAT")
                // Asked for before they are read: a table that is not there is another file, not a failing disk.
                val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table'") { it.text(0).orEmpty() }
                TABLES.firstOrNull { it !in tables }?.let { throw RegionSearchFormatException("The search file has no table $it") }
                val meta = db.query("SELECT key, value FROM meta") { it.text(0).orEmpty() to it.text(1).orEmpty() }.toMap()

                fun edge(name: String): Long =
                    meta[name]?.toLongOrNull() ?: throw RegionSearchFormatException("The search file names no $name")
                val kinds =
                    db
                        .query("SELECT id, tag_key, tag_value, line, places FROM kind") { row ->
                            val key = row.text(1).orEmpty()
                            val value = row.text(2).orEmpty()
                            val line = row.long(3) == 1L
                            val street = key == "highway" && line
                            (row.long(0) ?: 0) to
                                Kind(key, value, categoryOf(key, value, if (street) "street" else null), row.long(4) ?: 0, line)
                        }.toMap()
                return RegionSearchFile(db, edge("west"), edge("south"), edge("east"), edge("north"), kinds)
            } catch (e: SqliteDamagedException) {
                runCatching { db.close() }
                throw RegionSearchFormatException("The search file cannot be read: ${e.message}")
            } catch (e: Exception) {
                // Another format, or the disk did not answer: that is not the file's fault, and the caller may try again.
                runCatching { db.close() }
                throw e
            }
        }

        private fun e7(degrees: Double): Long = (degrees * E7).roundToLong()

        /**
         * A house number of several words ([normalizeForMatch]) as numbers are compared: a part that
         * starts with a letter joins the part before it, so "12 a" is "12a", and "4 1" (4.1) stays
         * apart from 41.
         */
        internal fun joined(number: String): String =
            number.split(' ').filter { it.isNotEmpty() }.fold("") { whole, part ->
                if (whole.isEmpty() || part.first().isLetter()) whole + part else "$whole $part"
            }

        private fun pointOrNull(
            lat: Long,
            lon: Long,
        ): GeoPoint? = geoPointOrNull(lat / E7, lon / E7)

        private fun osmOf(
            type: Long?,
            id: Long?,
        ): OsmId? {
            val osmType =
                when (type) {
                    0L -> OsmType.Node
                    1L -> OsmType.Way
                    2L -> OsmType.Relation
                    else -> return null
                }
            val validId = id?.takeIf { it > 0L } ?: return null
            return OsmId(osmType, validId)
        }

        private fun typeNumber(type: OsmType): Long =
            when (type) {
                OsmType.Node -> 0
                OsmType.Way -> 1
                OsmType.Relation -> 2
            }

        /**
         * Whether the house number in [length] bytes of [data] from [start] is one of [wanted]
         * ([joined]). Most numbers are digits and a small letter, which search compares as they
         * are: those are compared byte by byte, and only another one ("11.1", "12 A") is read as text.
         */
        private fun numbered(
            data: ByteArray,
            start: Int,
            length: Int,
            wanted: Set<String>,
        ): Boolean {
            for (index in start until start + length) {
                val byte = data[index].toInt()
                val plain = byte in '0'.code..'9'.code || byte in 'a'.code..'z'.code
                if (!plain) return joined(normalizeForMatch(data.decodeToString(start, start + length))) in wanted
            }
            return wanted.any { number -> number.length == length && number.indices.all { number[it].code == data[start + it].toInt() } }
        }

        /** "Bahnhofstrasse 12, 8001 Zürich", from what of it the place has. */
        internal fun addressLine(
            street: String?,
            number: String?,
            area: String?,
        ): String? =
            listOfNotNull(listOfNotNull(street, number).joinToString(" ").ifEmpty { null }, area).joinToString(", ").ifEmpty { null }

        /**
         * The houses of one row of the file's `address` table, of grid cell [cell]: for each, the
         * length and the UTF-8 bytes of its number, its latitude and longitude as distances from the
         * cell's south-west corner, its element's id times 4 plus its type (0 for none), and the row of its
         * postcode and town (0 for none), every number a varint (7 bits a byte, the lowest first,
         * the high bit set on every byte but the last). A row cut short gives the houses before the cut.
         * With [wanted], only the houses whose number, as [joined] writes it, is one of them.
         */
        internal fun unpackHouses(
            cell: Long,
            data: ByteArray,
            wanted: Set<String>? = null,
        ): List<House> {
            val south = cell / ADDRESS_CELL_COLUMNS * ADDRESS_CELL - SOUTH_POLE
            val west = cell % ADDRESS_CELL_COLUMNS * ADDRESS_CELL - DATE_LINE
            var position = 0

            fun varint(): Long? {
                var value = 0L
                var shift = 0
                while (position < data.size && shift < 64) {
                    val byte = data[position++].toInt() and 0xff
                    value = value or ((byte and 0x7f).toLong() shl shift)
                    if (byte < 0x80) return value
                    shift += 7
                }
                return null
            }

            val houses = ArrayList<House>()
            while (position < data.size) {
                val length = varint()?.toInt() ?: break
                if (length < 0 || length > data.size - position) break
                val number = position
                position += length
                val lat = varint() ?: break
                val lon = varint() ?: break
                val element = varint() ?: break
                val area = varint() ?: break
                if (wanted != null && !numbered(data, number, length, wanted)) continue
                houses +=
                    House(
                        data.decodeToString(number, number + length),
                        south + lat,
                        west + lon,
                        if (element == 0L) null else osmOf(element % 4, element / 4),
                        area,
                    )
            }
            return houses
        }
    }
}

private val MOTORHOME_TAG_PAIRS: Set<Pair<String, String>> =
    setOf(
        "tourism" to "caravan_site",
        "tourism" to "camp_site",
        "amenity" to "sanitary_dump_station",
        "amenity" to "water_point",
    )
