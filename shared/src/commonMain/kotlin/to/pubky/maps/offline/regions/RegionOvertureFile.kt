package to.pubky.maps.offline.regions

import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.PlaceWords
import to.pubky.maps.offline.until
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.splitViewBoxes
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.normalizeForMatch
import kotlin.concurrent.Volatile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToLong

/**
 * A region's Overture Maps places file (`<region>.overture.db`, format 1): places missing from
 * OpenStreetMap, kept separately so Overture data never mixes into OpenStreetMap's database.
 *
 * The schema mirrors [RegionSearchFile]'s word and grid tables (`meta`, `kind`, `place`, `cell`,
 * `term`, `prefix`, `word`, `place_word`, `details`). Each `place` row carries an indexed `uri`
 * column filled by the region builder across the whole Overture release (the place's own link, or
 * `NULL` when shared with no unique coordinates); the app uses `uri` as stored.
 */
internal class RegionOvertureFile private constructor(
    private val db: SqliteReader,
    private val west: Long,
    private val south: Long,
    private val east: Long,
    private val north: Long,
    private val kinds: Map<Long, Kind>,
) : PlaceWords {
    private class Kind(
        val rawName: String,
        val category: String?,
        val places: Long,
    ) {
        val words: List<String> = normalizeForMatch(rawName).split(' ').filter { it.isNotEmpty() }
    }

    private class Kept<V : Any> {
        @Volatile
        private var answers: Map<String, V> = emptyMap()

        inline fun of(
            word: String,
            ask: () -> V,
        ): V {
            answers[word]?.let { return it }
            val answer = ask()
            val known = answers
            answers = if (known.size >= KEPT_WORDS) mapOf(word to answer) else known + (word to answer)
            return answer
        }
    }

    private val ranges = Kept<LongRange>()
    private val terms = Kept<Long>()
    private val countsFrom = Kept<Long>()
    private val counts = Kept<Long>()

    fun close() = db.close()

    /** Whether the file's places reach [point] (their box, widened by ~1 km). */
    fun covers(point: GeoPoint): Boolean {
        val lat = e7(point.lat)
        if (lat !in south - EDGE..north + EDGE) return false
        val lon = e7(point.lon)
        return lonIntervals().any { (w, e) ->
            val minLon = w - EDGE
            val maxLon = e + EDGE
            lon in minLon..maxLon || lon + FULL_CIRCLE_E7 in minLon..maxLon || lon - FULL_CIRCLE_E7 in minLon..maxLon
        }
    }

    private fun lonIntervals(): List<Pair<Long, Long>> =
        if (west <= east) {
            listOf(west to east)
        } else {
            listOf(west to DATE_LINE, -DATE_LINE to east)
        }

    private fun termsFrom(word: String): LongRange? =
        ranges
            .of(word) {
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

    override fun from(
        word: String,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> = byWords(termsFrom(word), kindsFor(word), view = null, at, limit)

    override fun fromWithin(
        word: String,
        view: GeoBox,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> {
        val count = countFrom(word)
        return if (count > THROUGH_WORDS && countIn(view) < count) {
            inBox(view, termsFrom(word), kindsFor(word), at, limit)
        } else {
            byWords(termsFrom(word), kindsFor(word), view, at, limit)
        }
    }

    override fun exact(
        word: String,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> = byWords(term(word)?.let { it..it }, kindsFor(word, whole = true), view = null, at, limit)

    override fun labels(
        word: String,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> = emptyList()

    override fun fromIn(
        word: String,
        box: GeoBox,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> = inBox(box, termsFrom(word), kindsFor(word), at, limit)

    override fun exactIn(
        word: String,
        box: GeoBox,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> = inBox(box, term(word)?.let { it..it }, kindsFor(word, whole = true), at, limit)

    override fun countIn(box: GeoBox): Long =
        splitNormalized(box).sumOf { part ->
            Cells.allOf(part, this).sumOf { held(it).first }
        }

    private fun held(cells: Cells): Pair<Long, Long> =
        db
            .query("$BAND SELECT COALESCE(SUM(c.places), 0), COUNT(*) FROM $BAND_CELLS", cells.args) {
                (it.long(0) ?: 0) to (it.long(1) ?: 0)
            }.firstOrNull() ?: (0L to 0L)

    private fun byWords(
        terms: LongRange?,
        ofKinds: List<Long>,
        view: GeoBox?,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> {
        val near = Near(at)
        val views = if (view == null) listOf<GeoBox?>(null) else splitNormalized(view)
        val found = ArrayList<Row>()
        for (box in views) {
            if (terms != null) {
                found +=
                    db.query(
                        "SELECT DISTINCT $COLUMNS FROM word w CROSS JOIN place p ON p.id = w.place " +
                            "WHERE w.term BETWEEN ? AND ?${inView(box)} ORDER BY $NEAR LIMIT ?",
                        listOf(terms.first, terms.last) + viewArgs(box) + near.args + limit,
                        ::row,
                    )
            }
            if (ofKinds.isNotEmpty()) {
                found +=
                    db.query(
                        "SELECT $COLUMNS FROM place p WHERE p.kind IN (${ofKinds.joinToString(",")})${inView(box)} " +
                            "ORDER BY $NEAR LIMIT ?",
                        viewArgs(box) + near.args + limit,
                        ::row,
                    )
            }
        }
        return places(found.distinctBy { it.id }.sortedBy(near::of).take(limit.toInt()))
    }

    private fun inView(view: GeoBox?): String = if (view == null) "" else " AND p.lat BETWEEN ? AND ? AND p.lon BETWEEN ? AND ?"

    private fun viewArgs(view: GeoBox?): List<Long> = view?.let { listOf(e7(it.south), e7(it.north), e7(it.west), e7(it.east)) }.orEmpty()

    private fun inBox(
        box: GeoBox,
        terms: LongRange?,
        ofKinds: List<Long>,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace> {
        if (terms == null && ofKinds.isEmpty()) return emptyList()
        val near = Near(at)
        val where = "WHERE p.lat BETWEEN ? AND ? AND p.lon BETWEEN ? AND ? ORDER BY $NEAR LIMIT ?"
        val found = ArrayList<Row>()
        for (part in splitNormalized(box)) {
            for (cells in Cells.allOf(part, this)) {
                val args = cells.args + viewArgs(part) + near.args + limit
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
                    val kind = if (ofKinds.size * withPlaces <= places) "p.kind" else "+p.kind"
                    found +=
                        db.query(
                            "$BAND SELECT $COLUMNS FROM $BAND_CELLS CROSS JOIN place p ON $kind IN (${ofKinds.joinToString(",")}) " +
                                "AND p.id BETWEEN c.first AND c.first + c.places - 1 $where",
                            args,
                            ::row,
                        )
                }
            }
        }
        return places(found.distinctBy { it.id }.sortedBy(near::of).take(limit.toInt()))
    }

    /**
     * [box] on the globe as one or two boxes, none when it holds no point of it: north below south,
     * wholly beyond a pole, or a latitude that is not a number. Clamping such a box would leave a
     * row at one latitude, and its places would count and show.
     */
    private fun splitNormalized(box: GeoBox): List<GeoBox> {
        if (!(box.south <= box.north) || box.south > 90.0 || box.north < -90.0) return emptyList()
        val s = box.south.coerceIn(-90.0, 90.0)
        val n = box.north.coerceIn(s, 90.0)
        return if (box.west in -180.0..180.0 && box.east in -180.0..180.0 && box.west <= box.east) {
            listOf(GeoBox(box.west, s, box.east, n))
        } else {
            splitViewBoxes(box.west, s, box.east, n)
        }
    }

    private fun places(rows: List<Row>): List<OfflinePlace> =
        rows.mapNotNull { row ->
            val point = geoPointOrNull(row.lat / E7, row.lon / E7) ?: return@mapNotNull null
            val kind = kinds[row.kind]
            OfflinePlace(
                name = row.name,
                osm = null,
                key = "overture",
                value = kind?.rawName ?: "place",
                category = kind?.category,
                point = point,
                locality = row.locality,
                address = row.address,
                overtureId = row.ovId,
                uri = row.uri,
            )
        }

    /** Looks up a saved or bookmarked Overture place by its indexed [uri]. */
    fun findPlace(uri: String): OfflinePlace? =
        db
            .query("SELECT $COLUMNS FROM place p WHERE p.uri = ? LIMIT 1", listOf(uri), ::row)
            .firstOrNull()
            ?.let { places(listOf(it)).firstOrNull() }

    /** The Overture details (website, phone, email) kept for [ovId], searching near [point] when known. */
    fun detailsOf(
        ovId: String,
        point: GeoPoint?,
    ): Map<String, String>? {
        val facts =
            if (point != null) {
                val lat = NEAR_METERS / METERS_PER_DEGREE
                val lon = lat / cos(point.lat * PI / 180).coerceAtLeast(0.01)
                splitViewBoxes(point.lon - lon, point.lat - lat, point.lon + lon, point.lat + lat)
                    .firstNotNullOfOrNull { box ->
                        Cells.allOf(box, this).firstNotNullOfOrNull { cells ->
                            db
                                .query(
                                    "$BAND SELECT d.facts FROM $BAND_CELLS " +
                                        "CROSS JOIN place p ON p.id BETWEEN c.first AND c.first + c.places - 1 " +
                                        "JOIN details d ON d.place = p.id WHERE p.ov_id = ? LIMIT 1",
                                    cells.args + ovId,
                                ) { it.text(0) }
                                .firstOrNull()
                        }
                    }
                    ?: return null
            } else {
                db
                    .query(
                        "SELECT d.facts FROM place p JOIN details d ON d.place = p.id WHERE p.ov_id = ? LIMIT 1",
                        listOf(ovId),
                    ) { it.text(0) }
                    .firstOrNull()
                    ?: return null
            }
        return decodeFacts(facts)
    }

    private class Cells(
        val southRow: Long,
        val northRow: Long,
        val westColumn: Long,
        val eastColumn: Long,
    ) {
        val args: List<Long> get() = listOf(southRow, northRow, westColumn, eastColumn)

        companion object {
            fun allOf(
                box: GeoBox,
                file: RegionOvertureFile,
            ): List<Cells> {
                val south = maxOf(e7(box.south), file.south)
                val north = minOf(e7(box.north), file.north)
                if (south > north) return emptyList()
                val boxWest = e7(box.west)
                val boxEast = e7(box.east)
                return file.lonIntervals().mapNotNull { (fileWest, fileEast) ->
                    val west = maxOf(boxWest, fileWest)
                    val east = minOf(boxEast, fileEast)
                    if (west > east) {
                        null
                    } else {
                        Cells(
                            southRow = (south + SOUTH_POLE) / CELL,
                            northRow = (north + SOUTH_POLE) / CELL,
                            westColumn = (west + DATE_LINE) / CELL,
                            eastColumn = (east + DATE_LINE) / CELL,
                        )
                    }
                }
            }
        }
    }

    private class Row(
        val id: Long,
        val ovId: String,
        val name: String,
        val kind: Long,
        val lat: Long,
        val lon: Long,
        val locality: String?,
        val address: String?,
        val uri: String?,
    )

    private fun row(row: SqliteRow) =
        Row(
            id = row.long(0) ?: 0,
            ovId = row.text(1).orEmpty(),
            name = row.text(2).orEmpty(),
            kind = row.long(3) ?: 0,
            lat = row.long(4) ?: 0,
            lon = row.long(5) ?: 0,
            locality = row.text(6)?.trim()?.ifEmpty { null },
            address = row.text(7)?.trim()?.ifEmpty { null },
            uri = row.text(8)?.trim()?.ifEmpty { null },
        )

    private class Near(
        at: GeoPoint,
    ) {
        private val lat = e7(at.lat)
        private val lon = e7(at.lon)
        val args: List<Long> = listOf(lat, lat, lon, lon, lon, lon)

        fun of(row: Row): Double {
            val dLat = (row.lat - lat).toDouble()
            val rawLon = abs(row.lon - lon)
            val dLon = minOf(rawLon, FULL_CIRCLE_E7 - rawLon).toDouble()
            return dLat * dLat + dLon * dLon
        }
    }

    companion object {
        /** "PMRO", the file's `application_id`. */
        const val APPLICATION_ID = 0x504D524FL

        /** The format this app reads (`user_version`). */
        const val FORMAT = 1L

        private const val COLUMNS = "p.id, p.ov_id, p.name, p.kind, p.lat, p.lon, p.locality, p.address, p.uri"
        private const val E7 = 10_000_000.0
        private const val SOUTH_POLE = 900_000_000L
        private const val DATE_LINE = 1_800_000_000L
        private const val FULL_CIRCLE_E7 = 3_600_000_000L
        private const val NEAR =
            "(p.lat - ?) * (p.lat - ?) + MIN(" +
                "CAST(p.lon - ? AS REAL) * (p.lon - ?), " +
                "($FULL_CIRCLE_E7.0 - ABS(p.lon - ?)) * ($FULL_CIRCLE_E7.0 - ABS(p.lon - ?)))"
        private const val CELL = 100_000L
        private const val CELL_COLUMNS = 65_536L
        private const val BAND = "WITH RECURSIVE band(y) AS (SELECT ? UNION ALL SELECT y + 1 FROM band WHERE y < ?)"
        private const val BAND_CELLS = "band CROSS JOIN cell c ON c.id BETWEEN band.y * $CELL_COLUMNS + ? AND band.y * $CELL_COLUMNS + ?"
        private const val PREFIX_LETTERS = 3
        private const val EDGE = 100_000L
        private const val NEAR_METERS = 500.0
        private const val METERS_PER_DEGREE = 111_320.0
        private const val THROUGH_WORDS = 5_000L
        private const val KEPT_WORDS = 256
        private const val NO_TERM = -1L

        private val FACTS = MapSerializer(String.serializer(), String.serializer())
        private val TABLES = listOf("meta", "kind", "place", "cell", "term", "prefix", "word", "place_word", "details")

        fun open(db: SqliteReader): RegionOvertureFile {
            try {
                val id = db.query("PRAGMA application_id") { it.long(0) }.firstOrNull()
                if (id != APPLICATION_ID) throw RegionSearchFormatException("The file is not an Overture places file")
                val version = db.query("PRAGMA user_version") { it.long(0) }.firstOrNull()
                if (version != FORMAT) throw RegionSearchFormatException("The Overture places file has format $version, not $FORMAT")
                val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table'") { it.text(0).orEmpty() }
                TABLES.firstOrNull { it !in tables }?.let { throw RegionSearchFormatException("The Overture places file has no table $it") }
                val placeColumns = db.query("PRAGMA table_info(place)") { it.text(1).orEmpty() }
                if ("uri" !in placeColumns) throw RegionSearchFormatException("The Overture places file has no uri column")
                val meta = db.query("SELECT key, value FROM meta") { it.text(0).orEmpty() to it.text(1).orEmpty() }.toMap()
                val bounds =
                    listOf("west", "south", "east", "north").map { meta[it]?.toLongOrNull() }.let { edges ->
                        if (edges.all { it != null }) {
                            edges.map { it!! }
                        } else {
                            db
                                .query("SELECT MIN(lon), MIN(lat), MAX(lon), MAX(lat) FROM place") { row ->
                                    listOf(row.long(0) ?: 0L, row.long(1) ?: 0L, row.long(2) ?: 0L, row.long(3) ?: 0L)
                                }.firstOrNull() ?: listOf(0L, 0L, 0L, 0L)
                        }
                    }
                val kinds =
                    db
                        .query("SELECT id, name, places FROM kind") { row ->
                            val rawName = row.text(1).orEmpty()
                            (row.long(0) ?: 0) to Kind(rawName, categoryOfOverture(rawName), row.long(2) ?: 0)
                        }.toMap()
                return RegionOvertureFile(db, bounds[0], bounds[1], bounds[2], bounds[3], kinds)
            } catch (e: SqliteDamagedException) {
                runCatching { db.close() }
                throw RegionSearchFormatException("The Overture places file cannot be read: ${e.message}")
            } catch (e: Exception) {
                runCatching { db.close() }
                throw e
            }
        }

        private fun e7(degrees: Double): Long = (degrees * E7).roundToLong()

        private fun decodeFacts(raw: String): Map<String, String>? =
            try {
                SearchJson.decodeFromString(FACTS, raw)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}

/** Human-readable category for an Overture category token (`coffee_shop` -> `"Coffee shop"`), or null for generic `"place"`. */
internal fun categoryOfOverture(rawName: String): String? {
    val clean = rawName.trim()
    if (clean.isEmpty() || clean.equals("place", ignoreCase = true)) return null
    return clean.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
}
