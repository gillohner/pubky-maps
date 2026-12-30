package to.pubky.maps.offline

import to.pubky.maps.place.wrappedLongitudeDelta
import to.pubky.maps.search.normalizeForMatch
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Where the places of an offline area lie, "Hottingen, Zürich", read from the area's own place
 * labels ([labels], the area's places with the `place` key): the district (borough, suburb, quarter,
 * neighbourhood, hamlet) and the settlement (city, town, village) whose label is nearest, each
 * distance divided by how far a label of its kind reaches (a city 12 km, a village 2 km), so a
 * point a few kilometres from a city's centre is named after the city and not after the village
 * next to it. A label farther than its reach names nothing. The map tiles have no boundaries: a place near one can be
 * named after the neighbour, as Photon's nearest-label answers can.
 */
internal class Localities(
    labels: List<OfflinePlace>,
) {
    private val districts = Grid(labels.filter { it.key == "place" && it.value in DISTRICT_REACH })
    private val settlements = Grid(labels.filter { it.key == "place" && it.value in SETTLEMENT_REACH })

    /**
     * The district and settlement of [place], comma separated, or null when no label reaches it.
     * A settlement's own label gets none (it is the place people name others by), a
     * district's label only its settlement, and a label never names itself.
     */
    fun of(place: OfflinePlace): String? {
        if (place.key != "place") return at(place.point.lat, place.point.lon)
        if (place.value in SETTLEMENT_REACH) return null
        return name(place.point.lat, place.point.lon, own = normalizeForMatch(place.name), withDistrict = place.value !in DISTRICT_REACH)
    }

    /** The district and settlement of a place that is not a label, at [lat], [lon]. */
    fun at(
        lat: Double,
        lon: Double,
    ): String? = name(lat, lon, own = null, withDistrict = true)

    /**
     * The district and settlement of a place named [name] at [lat], [lon], which may be a label
     * (a town's page opened from its relation, which the tiles do not have): a settlement's label
     * of that name within its reach makes it the settlement (null, as [of] gives), a district's the
     * district (its settlement only); a label of its name never names it.
     */
    fun named(
        name: String?,
        lat: Double,
        lon: Double,
    ): String? {
        val own = name?.let(::normalizeForMatch)?.ifEmpty { null } ?: return at(lat, lon)
        if (settlements.has(lat, lon, own)) return null
        return name(lat, lon, own, withDistrict = !districts.has(lat, lon, own))
    }

    private fun name(
        lat: Double,
        lon: Double,
        own: String?,
        withDistrict: Boolean,
    ): String? {
        val settlement = settlements.nearest(lat, lon, own)
        // "Winterthur, Winterthur" says it once.
        val district = if (withDistrict) districts.nearest(lat, lon, own)?.takeIf { it.match != settlement?.match } else null
        return listOfNotNull(district?.name, settlement?.name).joinToString(", ").ifEmpty { null }
    }

    /** A label as the grid keeps it: its [match] name ([normalizeForMatch]) and [reach] worked out once. */
    private class Label(
        val name: String,
        val match: String,
        val lat: Double,
        val lon: Double,
        val reach: Double,
    )

    /** Labels in cells of [CELL_DEGREES], each in every cell its reach touches, so a point looks in its own cell only. */
    private class Grid(
        labels: List<OfflinePlace>,
    ) {
        private val cells = HashMap<Long, MutableList<Label>>()

        init {
            for (place in labels) {
                val reach = REACH.getValue(place.value)
                val label = Label(place.name, normalizeForMatch(place.name), place.point.lat, place.point.lon, reach)
                forEachCell(label.lat, label.lon, reach) { r, c ->
                    cells.getOrPut(key(r, c)) { ArrayList() } += label
                }
            }
        }

        /** The label nearest [lat], [lon] for its reach, not named [own]; null when none reaches it. */
        fun nearest(
            lat: Double,
            lon: Double,
            own: String?,
        ): Label? {
            var best: Label? = null
            var bestShare = Double.MAX_VALUE
            for (label in cells[cellKey(lat, lon)].orEmpty()) {
                val share = metersBetween(lat, lon, label.lat, label.lon) / label.reach
                if (share > 1.0 || share >= bestShare || label.match == own) continue
                best = label
                bestShare = share
            }
            return best
        }

        /** True when a label named [match] reaches [lat], [lon]. */
        fun has(
            lat: Double,
            lon: Double,
            match: String,
        ): Boolean =
            cells[cellKey(lat, lon)].orEmpty().any {
                it.match == match && metersBetween(lat, lon, it.lat, it.lon) <= it.reach
            }

        private fun cellKey(
            lat: Double,
            lon: Double,
        ): Long = key(floor(lat / CELL_DEGREES).toInt(), wrapColumn(floor(lon / CELL_DEGREES).toInt()))

        private fun key(
            row: Int,
            column: Int,
        ): Long = (row.toLong() shl 32) or (column.toLong() and 0xffffffffL)
    }

    companion object {
        /** True when a label of [kind] names the places around it (a town, a district). */
        fun names(kind: String): Boolean = kind in REACH

        /** The farthest any label names a place, in meters: a point's labels lie within it. */
        val MAX_REACH_METERS: Double get() = REACH.values.max()

        /** How far a settlement's label names the places around it, in meters. */
        private val SETTLEMENT_REACH = mapOf("city" to 12_000.0, "town" to 5_000.0, "village" to 2_000.0)

        /** How far a district's label names the places around it, in meters. */
        private val DISTRICT_REACH =
            mapOf("borough" to 4_000.0, "suburb" to 2_500.0, "quarter" to 1_200.0, "neighbourhood" to 600.0, "hamlet" to 800.0)

        /** Every kind of label that names others, with its reach. */
        private val REACH: Map<String, Double> = SETTLEMENT_REACH + DISTRICT_REACH

        /** About 2 km: a city's reach spans some 12 cells each way, a district's one or two. */
        internal const val CELL_DEGREES = 0.02

        internal const val GRID_COLUMNS = 18_000

        internal const val METERS_PER_DEGREE = 111_320.0

        /** Keeps the cells of a label near a pole finite. */
        internal const val MIN_COS = 0.01

        internal fun wrapColumn(column: Int): Int = ((column % GRID_COLUMNS) + GRID_COLUMNS) % GRID_COLUMNS

        /** Calls [action] once for each `(row, column)` grid cell touched by [reachMeters] around ([lat], [lon]). */
        internal inline fun forEachCell(
            lat: Double,
            lon: Double,
            reachMeters: Double,
            action: (row: Int, column: Int) -> Unit,
        ) {
            if (!lat.isFinite() || !lon.isFinite() || !reachMeters.isFinite() || reachMeters < 0.0) return
            val latCells = reachMeters / METERS_PER_DEGREE / CELL_DEGREES
            val lonCells = latCells / cos(lat * PI / 180).coerceAtLeast(MIN_COS)
            val row = lat / CELL_DEGREES
            val column = lon / CELL_DEGREES
            val firstRow = floor(row - latCells).toInt()
            val lastRow = ceil(row + latCells).toInt()
            val rawFirstColumn = floor(column - lonCells).toInt()
            val rawLastColumn = ceil(column + lonCells).toInt()
            val fullCircle = rawLastColumn.toLong() - rawFirstColumn + 1 >= GRID_COLUMNS
            val firstColumn = if (fullCircle) 0 else rawFirstColumn
            val lastColumn = if (fullCircle) GRID_COLUMNS - 1 else rawLastColumn
            for (rawC in firstColumn..lastColumn) {
                val c = if (fullCircle) rawC else wrapColumn(rawC)
                for (r in firstRow..lastRow) {
                    action(r, c)
                }
            }
        }

        /** Distance on a plane, enough within a few kilometres and much cheaper than a great circle. */
        private fun metersBetween(
            lat1: Double,
            lon1: Double,
            lat2: Double,
            lon2: Double,
        ): Double {
            val dLat = (lat1 - lat2) * METERS_PER_DEGREE
            val dLon = wrappedLongitudeDelta(lon2, lon1) * METERS_PER_DEGREE * cos((lat1 + lat2) / 2 * PI / 180)
            return sqrt(dLat * dLat + dLon * dLon)
        }
    }
}
