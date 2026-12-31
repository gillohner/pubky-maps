package to.pubky.maps.routing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import to.pubky.maps.config.BundledAssetLoader
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.config.hasBundledAssets
import to.pubky.maps.config.readBundledAssetLines
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.BoundaryPolygon
import to.pubky.maps.place.BoundaryRing
import to.pubky.maps.place.parseBoundaryBounds
import to.pubky.maps.place.parseBoundaryRing
import to.pubky.maps.search.formatDistance
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.unbrokenFact
import kotlin.concurrent.Volatile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** What a fixed enforcement camera checks, from the bundled `routing/cameras.tsv.gz`. */
enum class CameraKind(
    internal val key: String,
    internal val word: String,
) {
    Speed("speed", "speed"),
    RedLight("red_light", "red light"),
    SpeedAndRedLight("speed_and_red_light", "speed and red light"),

    /** An average speed section: counted once, where the route enters it and only when it also leaves it at its end. */
    AverageSpeed("average_speed", "average speed"),
}

/** How "Camera rules by country" treats the cameras in one country. */
enum class CameraCountryRule {
    /** Every camera is shown and warned. */
    Show,

    /** Counted and shown on planned routes, no live warnings while driving: Germany (StVO § 23 Abs. 1c). */
    NoWarnings,

    /** None is shown: Switzerland (SVG Art. 98a) and Liechtenstein (SVG Art. 53a). */
    Hide,

    /** Shown and warned only as danger zones, without the exact spot: France (Code de la route R413-15). */
    DangerZone,

    /** Counted as a danger zone without an exact spot, never warned while driving: FR+DE border sections. */
    DangerZoneNoWarnings,
}

/** One country's verified enforcement camera rule for Settings → Local rules → Camera rules by country. */
data class CameraRuleSource(
    val region: String,
    val detail: String,
    val source: String,
    val checkedDate: String,
)

private const val CAMERA_RULES_CHECKED = "30 Dec 2026"

/**
 * Countries with verified enforcement camera rules listed on Settings → Local rules → Camera
 * rules by country, with each entry's legal source and check date.
 */
val CAMERA_RULE_SOURCES: List<CameraRuleSource> =
    listOf(
        CameraRuleSource(
            region = "Switzerland",
            detail = "Showing speed cameras and public warnings is banned; no cameras are shown while this switch is on.",
            source = "SVG Art. 98a (fedlex.admin.ch)",
            checkedDate = CAMERA_RULES_CHECKED,
        ),
        CameraRuleSource(
            region = "Liechtenstein",
            detail = "Showing speed cameras and public warnings is banned; no cameras are shown while this switch is on.",
            source = "SVG Art. 53a (gesetze.li)",
            checkedDate = CAMERA_RULES_CHECKED,
        ),
        CameraRuleSource(
            region = "France",
            detail = "Exact camera locations are not shown; cameras within 4 km along the route are grouped as danger zones.",
            source = "Code de la route Art. R413-15 (legifrance.gouv.fr)",
            checkedDate = CAMERA_RULES_CHECKED,
        ),
        CameraRuleSource(
            region = "Germany",
            detail =
                "Warnings while driving are banned; planned routes still count mapped cameras " +
                    "(no live warnings are shown while guiding).",
            source = "StVO § 23 Abs. 1c (gesetze-im-internet.de)",
            checkedDate = CAMERA_RULES_CHECKED,
        ),
    )

private val EMPTY_AXES = IntArray(0)

private const val RULE_CODE_SHOW: Byte = 0
private const val RULE_CODE_HIDE: Byte = 1
private const val RULE_CODE_DANGER_ZONE: Byte = 2
private const val RULE_CODE_NO_WARNINGS: Byte = 3
private const val RULE_CODE_DANGER_ZONE_NO_WARNINGS: Byte = 4

/**
 * The bundled fixed enforcement cameras (OpenStreetMap, built by `scripts/cameras/build-cameras.py`)
 * packed into primitive arrays and a flat sorted grid of [CELL_DEGREES] cells, so a route checks
 * only the cells it passes with minimal heap overhead.
 */
class FixedCameras internal constructor(
    internal val lat: DoubleArray,
    internal val lon: DoubleArray,
    private val kindCodes: ByteArray,
    private val ruleCodes: ByteArray,
    /** Speed limit encoded as `> 0` for km/h, `< 0` for `-mph`, or `0` when unknown. */
    private val maxSpeedCodes: ShortArray,
    /** Travel bearing of the enforced carriageway in degrees, or -1. */
    private val travel: ShortArray,
    /** Compass bearings from the camera's `direction` tag, used as an axis (either way), or [EMPTY_AXES]. */
    internal val axes: Array<IntArray>,
    private val endCameraIndices: IntArray,
    private val endLats: DoubleArray,
    private val endLons: DoubleArray,
) {
    val size: Int get() = lat.size

    private val cellKeys: LongArray
    private val cellOffsets: IntArray
    private val cellCameraIndices: IntArray

    init {
        val n = lat.size
        val keys = LongArray(n) { i -> cellKey(lat[i], lon[i]) }
        val order = IntArray(n) { it }
        if (n > 1) sortByCellKey(keys, order, 0, n - 1)

        var unique = 0
        var prevKey = 0L
        for (idx in 0 until n) {
            val k = keys[order[idx]]
            if (idx == 0 || k != prevKey) {
                unique++
                prevKey = k
            }
        }
        cellKeys = LongArray(unique)
        cellOffsets = IntArray(unique + 1)
        cellCameraIndices = order
        var u = 0
        for (idx in 0 until n) {
            val k = keys[order[idx]]
            if (idx == 0 || k != prevKey) {
                cellKeys[u] = k
                cellOffsets[u] = idx
                u++
                prevKey = k
            }
        }
        cellOffsets[unique] = n
    }

    internal fun kindAt(i: Int): CameraKind = CameraKind.entries[kindCodes[i].toInt()]

    internal fun ruleAt(i: Int): CameraCountryRule =
        when (ruleCodes[i]) {
            RULE_CODE_HIDE -> CameraCountryRule.Hide
            RULE_CODE_DANGER_ZONE -> CameraCountryRule.DangerZone
            RULE_CODE_NO_WARNINGS -> CameraCountryRule.NoWarnings
            RULE_CODE_DANGER_ZONE_NO_WARNINGS -> CameraCountryRule.DangerZoneNoWarnings
            else -> CameraCountryRule.Show
        }

    internal fun maxSpeedAt(i: Int): Int? = maxSpeedCodes[i].toInt().let { if (it == 0) null else abs(it) }

    internal fun isMphAt(i: Int): Boolean = maxSpeedCodes[i] < 0

    internal fun travelAt(i: Int): Int = travel[i].toInt()

    internal fun endSlot(i: Int): Int = binarySearchIndex(endCameraIndices.size) { endCameraIndices[it].compareTo(i) }

    internal fun endLatAtSlot(slot: Int): Double = endLats[slot]

    internal fun endLonAtSlot(slot: Int): Double = endLons[slot]

    internal fun endLatAt(i: Int): Double = endSlot(i).let { if (it >= 0) endLats[it] else Double.NaN }

    internal fun endLonAt(i: Int): Double = endSlot(i).let { if (it >= 0) endLons[it] else Double.NaN }

    internal inline fun forEachInCell(
        latCell: Int,
        lonCell: Int,
        action: (Int) -> Unit,
    ) {
        val target = cellKey(latCell, lonCell)
        val pos = binarySearchIndex(cellKeys.size) { cellKeys[it].compareTo(target) }
        if (pos < 0) return
        val start = cellOffsets[pos]
        val end = cellOffsets[pos + 1]
        for (k in start until end) {
            action(cellCameraIndices[k])
        }
    }

    internal companion object {
        const val CELL_DEGREES = 0.01

        fun cellOf(degrees: Double): Int = floor(degrees / CELL_DEGREES).toInt()

        fun cellKey(
            latCell: Int,
            lonCell: Int,
        ): Long = (latCell.toLong() shl 32) or (lonCell.toLong() and 0xffffffffL)

        fun cellKey(
            lat: Double,
            lon: Double,
        ): Long = cellKey(cellOf(lat), cellOf(lon))
    }
}

private fun sortByCellKey(
    keys: LongArray,
    order: IntArray,
    lo: Int,
    hi: Int,
) {
    var i = lo
    var j = hi
    val midIdx = order[(lo + hi) ushr 1]
    val pivotKey = keys[midIdx]
    while (i <= j) {
        while (keys[order[i]] < pivotKey || (keys[order[i]] == pivotKey && order[i] < midIdx)) i++
        while (keys[order[j]] > pivotKey || (keys[order[j]] == pivotKey && order[j] > midIdx)) j--
        if (i <= j) {
            val tmp = order[i]
            order[i] = order[j]
            order[j] = tmp
            i++
            j--
        }
    }
    if (lo < j) sortByCellKey(keys, order, lo, j)
    if (i < hi) sortByCellKey(keys, order, i, hi)
}

private class FixedCameraBuilder(
    initialCapacity: Int = 1024,
) {
    private var capacity = initialCapacity.coerceAtLeast(16)
    private var size = 0
    private var lat = DoubleArray(capacity)
    private var lon = DoubleArray(capacity)
    private var kindCodes = ByteArray(capacity)
    private var ruleCodes = ByteArray(capacity)
    private var maxSpeedCodes = ShortArray(capacity)
    private var travel = ShortArray(capacity)
    private var axes = Array(capacity) { EMPTY_AXES }

    private var endCap = 64
    private var endSize = 0
    private var endCameraIndices = IntArray(endCap)
    private var endLats = DoubleArray(endCap)
    private var endLons = DoubleArray(endCap)
    private var headerParsed = false

    fun acceptLine(line: String) {
        if (!headerParsed && line.startsWith("#\t")) {
            headerParsed = true
            val secondTab = line.indexOf('\t', 2)
            if (secondTab > 2) {
                val expected = line.substring(secondTab + 1).trim().toIntOrNull()
                if (expected != null && expected in (size + 1)..250_000 && expected > capacity) {
                    resizeMain(expected)
                }
            }
            return
        }
        if (!line.startsWith("C\t")) return
        val t1 = line.indexOf('\t', 2)
        if (t1 < 0) return
        val t2 = line.indexOf('\t', t1 + 1)
        if (t2 < 0) return
        val t3 = line.indexOf('\t', t2 + 1)
        if (t3 < 0) return
        val t4 = line.indexOf('\t', t3 + 1)
        if (t4 < 0) return
        val t5 = line.indexOf('\t', t4 + 1)
        if (t5 < 0) return
        val t6 = line.indexOf('\t', t5 + 1)
        val dirEnd = if (t6 < 0) line.length else t6

        val la = line.substring(t1 + 1, t2).toDoubleOrNull() ?: return
        val lo = line.substring(t2 + 1, t3).toDoubleOrNull() ?: return
        if (!la.isFinite() || !lo.isFinite() || la !in -90.0..90.0 || lo !in -180.0..180.0) return

        val kindCode = parseKindCode(line, t3 + 1, t4)
        if (kindCode < 0) return

        val speedCode = parseSpeedCode(line, t4 + 1, t5)

        var travelDeg: Short = -1
        var rowAxes = EMPTY_AXES
        val dirStart = t5 + 1
        if (dirEnd > dirStart) {
            if (line.regionMatches(dirStart, "t:", 0, 2)) {
                val parsed = line.substring(dirStart + 2, dirEnd).toIntOrNull()
                if (parsed != null) travelDeg = parsed.mod(360).toShort()
            } else if (line.regionMatches(dirStart, "n:", 0, 2)) {
                rowAxes = parseAxes(line, dirStart + 2, dirEnd)
            }
        }

        var endLa = Double.NaN
        var endLo = Double.NaN
        var ruleCode = RULE_CODE_HIDE
        if (t6 >= 0) {
            val t7 = line.indexOf('\t', t6 + 1)
            if (t7 >= 0) {
                val t8 = line.indexOf('\t', t7 + 1)
                val endLonEnd = if (t8 < 0) line.length else t8
                if (t7 > t6 + 1 && endLonEnd > t7 + 1) {
                    val parsedLat = line.substring(t6 + 1, t7).toDoubleOrNull()
                    val parsedLon = line.substring(t7 + 1, endLonEnd).toDoubleOrNull()
                    if (
                        parsedLat != null &&
                        parsedLon != null &&
                        parsedLat.isFinite() &&
                        parsedLon.isFinite() &&
                        parsedLat in -90.0..90.0 &&
                        parsedLon in -180.0..180.0
                    ) {
                        endLa = parsedLat
                        endLo = parsedLon
                    }
                }
                if (t8 >= 0) {
                    ruleCode = parseRuleCode(line, t8 + 1, line.length)
                }
            }
        }

        if (size == capacity) resizeMain(capacity + (capacity ushr 1))
        val idx = size++
        lat[idx] = la
        lon[idx] = lo
        kindCodes[idx] = kindCode.toByte()
        ruleCodes[idx] = ruleCode
        maxSpeedCodes[idx] = speedCode
        travel[idx] = travelDeg
        axes[idx] = rowAxes

        if (!endLa.isNaN()) {
            if (endSize == endCap) {
                val nextEndCap = endCap shl 1
                endCameraIndices = endCameraIndices.copyOf(nextEndCap)
                endLats = endLats.copyOf(nextEndCap)
                endLons = endLons.copyOf(nextEndCap)
                endCap = nextEndCap
            }
            endCameraIndices[endSize] = idx
            endLats[endSize] = endLa
            endLons[endSize] = endLo
            endSize++
        }
    }

    private fun resizeMain(newCap: Int) {
        lat = lat.copyOf(newCap)
        lon = lon.copyOf(newCap)
        kindCodes = kindCodes.copyOf(newCap)
        ruleCodes = ruleCodes.copyOf(newCap)
        maxSpeedCodes = maxSpeedCodes.copyOf(newCap)
        travel = travel.copyOf(newCap)
        axes = Array(newCap) { i -> if (i < size) axes[i] else EMPTY_AXES }
        capacity = newCap
    }

    fun build(): FixedCameras =
        FixedCameras(
            lat = if (size == lat.size) lat else lat.copyOf(size),
            lon = if (size == lon.size) lon else lon.copyOf(size),
            kindCodes = if (size == kindCodes.size) kindCodes else kindCodes.copyOf(size),
            ruleCodes = if (size == ruleCodes.size) ruleCodes else ruleCodes.copyOf(size),
            maxSpeedCodes = if (size == maxSpeedCodes.size) maxSpeedCodes else maxSpeedCodes.copyOf(size),
            travel = if (size == travel.size) travel else travel.copyOf(size),
            axes = if (size == axes.size) axes else Array(size) { i -> axes[i] },
            endCameraIndices = if (endSize == endCameraIndices.size) endCameraIndices else endCameraIndices.copyOf(endSize),
            endLats = if (endSize == endLats.size) endLats else endLats.copyOf(endSize),
            endLons = if (endSize == endLons.size) endLons else endLons.copyOf(endSize),
        )
}

private fun parseKindCode(
    line: String,
    start: Int,
    end: Int,
): Int {
    val len = end - start
    return when {
        len == 5 && line.regionMatches(start, "speed", 0, 5) -> CameraKind.Speed.ordinal
        len == 9 && line.regionMatches(start, "red_light", 0, 9) -> CameraKind.RedLight.ordinal
        len == 19 && line.regionMatches(start, "speed_and_red_light", 0, 19) -> CameraKind.SpeedAndRedLight.ordinal
        len == 13 && line.regionMatches(start, "average_speed", 0, 13) -> CameraKind.AverageSpeed.ordinal
        else -> -1
    }
}

private fun parseRuleCode(
    line: String,
    start: Int,
    end: Int,
): Byte {
    val len = end - start
    return when {
        len == 0 || (len == 1 && line[start] == 's') -> RULE_CODE_SHOW
        len == 1 && line[start] == 'h' -> RULE_CODE_HIDE
        len == 1 && line[start] == 'z' -> RULE_CODE_DANGER_ZONE
        len == 1 && line[start] == 'w' -> RULE_CODE_NO_WARNINGS
        len == 1 && line[start] == 'x' -> RULE_CODE_DANGER_ZONE_NO_WARNINGS
        else -> RULE_CODE_HIDE
    }
}

private fun parseSpeedCode(
    line: String,
    start: Int,
    end: Int,
): Short {
    if (start >= end) return 0
    val raw = line.substring(start, end).trim()
    if (raw.isEmpty()) return 0
    val mph = raw.endsWith(" mph", ignoreCase = true)
    val numText = if (mph) raw.substring(0, raw.length - 4).trim() else raw
    val value = numText.toIntOrNull()?.takeIf { it in 1..500 } ?: return 0
    return (if (mph) -value else value).toShort()
}

private fun parseAxes(
    line: String,
    start: Int,
    end: Int,
): IntArray {
    if (start >= end) return EMPTY_AXES
    var count = 0
    var pos = start
    while (pos < end) {
        val comma = line.indexOf(',', pos).let { if (it < 0 || it > end) end else it }
        if (line.substring(pos, comma).toIntOrNull() != null) count++
        pos = comma + 1
    }
    if (count == 0) return EMPTY_AXES
    val out = IntArray(count)
    var outIdx = 0
    pos = start
    while (pos < end) {
        val comma = line.indexOf(',', pos).let { if (it < 0 || it > end) end else it }
        val parsed = line.substring(pos, comma).toIntOrNull()
        if (parsed != null) out[outIdx++] = parsed.mod(360)
        pos = comma + 1
    }
    return out
}

/** Parses the TSV written by `scripts/cameras/build-cameras.py`; malformed lines are skipped. */
internal fun parseFixedCameras(text: String): FixedCameras {
    val builder = FixedCameraBuilder(initialCapacity = 32)
    text.lineSequence().forEach(builder::acceptLine)
    return builder.build()
}

private fun loadFixedCamerasFromAsset(path: String): FixedCameras? {
    val builder = FixedCameraBuilder(initialCapacity = 1024)
    if (!readBundledAssetLines(path, builder::acceptLine)) return null
    return builder.build()
}

/** Loads the bundled cameras once, off the main thread, remembering a missing or unreadable file. */
object FixedCameraStore {
    private const val ASSET_PATH = "routing/cameras.tsv.gz"

    private val loadMutex = Mutex()

    @Volatile
    private var loadAttempted = false

    @Volatile
    private var loaded: FixedCameras? = null

    suspend fun load(io: CoroutineDispatcher = Dispatchers.IO): FixedCameras? {
        if (loadAttempted) return loaded
        return loadMutex.withLock {
            if (loadAttempted) return@withLock loaded
            if (!hasBundledAssets()) return@withLock null
            val parsed = withContext(io) { loadFixedCamerasFromAsset(ASSET_PATH) }
            loaded = parsed
            loadAttempted = true
            parsed
        }
    }

    @TestOnlyReset
    internal fun clearForTest() {
        loaded = null
        loadAttempted = false
    }
}

/** One camera the route passes, [metersAlong] from its start. */
data class RouteCamera(
    val kind: CameraKind,
    val point: GeoPoint,
    val metersAlong: Double,
    val maxSpeed: Int? = null,
    val maxSpeedMph: Boolean = false,
    val endMetersAlong: Double? = null,
    val warnable: Boolean = true,
)

/** One French danger zone stretch along the route without revealing the exact camera spot. */
data class DangerZoneRange(
    val startMeters: Double,
    val endMeters: Double,
)

/** One stretch along the route (metres from start) where a country's driving rule holds. */
data class RouteStretch(
    val startMeters: Double,
    val endMeters: Double,
)

/** The fixed cameras on a planned Car route after the country rules: exact ones, and danger zones without a spot. */
data class RouteCameras(
    val cameras: List<RouteCamera>,
    val dangerZones: Int,
    val dangerZoneRanges: List<DangerZoneRange> = emptyList(),
    val noWarningStretches: List<RouteStretch> = emptyList(),
    val dangerZoneOnlyStretches: List<RouteStretch> = emptyList(),
) {
    val isEmpty: Boolean get() = cameras.isEmpty() && dangerZones == 0

    internal fun isInNoWarningStretch(along: Double): Boolean = noWarningStretches.any { along >= it.startMeters && along <= it.endMeters }

    internal fun isInDangerZoneOnlyStretch(along: Double): Boolean =
        dangerZoneOnlyStretches.any { along >= it.startMeters && along <= it.endMeters }
}

/** An active enforcement camera or zone warning during Car guidance. */
data class CameraWarning(
    /** Stable key for this camera or zone on the route (prevents repeating voice prompts). */
    val key: String,
    /** Camera kind for an exact camera or average-speed zone, or null for a danger zone. */
    val kind: CameraKind?,
    /** Distance ahead to the camera (or remaining in an average-speed zone), or null for danger zones. */
    val metersAhead: Double?,
    val maxSpeed: Int? = null,
    val maxSpeedMph: Boolean = false,
    /** True while inside an average-speed zone or danger zone. */
    val inZone: Boolean = false,
)

/** A roadside camera this far from the route's line is on another road. */
internal const val CAMERA_ROUTE_METERS = 25.0

/** A road-snapped camera (`t:` enforcement relation) this far from the route's line is on another road. */
internal const val CAMERA_ROAD_METERS = 10.0

/** A camera near a turn or beyond a segment's end, this far from the line/end is still on the route. */
internal const val CAMERA_CORNER_METERS = 10.0

/** A turn of at least this angle tightens the corridor on both sides of the corner. */
internal const val CAMERA_TURN_DEGREES = 20.0

/** Distance along the route on either side of a turn vertex where [CAMERA_CORNER_METERS] applies. */
internal const val CAMERA_TURN_MARGIN_METERS = 25.0

/** A camera whose direction is further off the route's than this checks other traffic. */
internal const val CAMERA_BEARING_DEGREES = 45

/** Cameras in France closer than this along the route make one danger zone. */
internal const val DANGER_ZONE_METERS = 4_000.0

private const val NEAREST_SEGMENT_TIE_METERS = 0.5
private const val RADIANS_PER_DEGREE = PI / 180.0
private const val METERS_PER_DEGREE_EARTH = EARTH_RADIUS_METERS * RADIANS_PER_DEGREE
private const val CELLS_PER_CIRCLE = 36_000
private const val HALF_CIRCLE_CELLS = 18_000
private const val DEFAULT_BORDER_PAD_METERS = 250.0
private const val BORDER_STRIP_DEGREES = 0.05
private const val BORDER_SAMPLE_STEP_METERS = 25.0

/**
 * Simplified country polygons for runtime guidance border rules (`CH`/`LI`/`DE` suppress all
 * warnings; `FR` allows only danger zones and hides exact spots), built from OpenStreetMap
 * boundaries (`scripts/cameras/build-cameras.py`).
 */
class CameraBorders internal constructor(
    internal val noWarningPolygons: List<StrippedBorderPolygon>,
    internal val dangerZonePolygons: List<StrippedBorderPolygon>,
    internal val borderPadMeters: Double = DEFAULT_BORDER_PAD_METERS,
    internal val hasAllRequiredCountries: Boolean = false,
)

internal class StrippedBorderRing(
    private val ring: BoundaryRing,
) {
    private val bandBase: Int
    private val bandOffsets: IntArray
    private val bandEdges: IntArray

    init {
        val n = ring.count
        if (n < 2) {
            bandBase = 0
            bandOffsets = IntArray(1)
            bandEdges = IntArray(0)
        } else {
            var minB = Int.MAX_VALUE
            var maxB = Int.MIN_VALUE
            for (i in 0 until n) {
                val next = if (i + 1 < n) i + 1 else 0
                val y1 = ring.coords[2 * i + 1].toDouble()
                val y2 = ring.coords[2 * next + 1].toDouble()
                val lo = stripOf(minOf(y1, y2))
                val hi = stripOf(maxOf(y1, y2))
                if (lo < minB) minB = lo
                if (hi > maxB) maxB = hi
            }
            bandBase = minB
            val numBands = (maxB - minB + 1).coerceAtLeast(1)
            val counts = IntArray(numBands)
            for (i in 0 until n) {
                val next = if (i + 1 < n) i + 1 else 0
                val y1 = ring.coords[2 * i + 1].toDouble()
                val y2 = ring.coords[2 * next + 1].toDouble()
                val lo = stripOf(minOf(y1, y2))
                val hi = stripOf(maxOf(y1, y2))
                for (b in lo..hi) counts[b - bandBase]++
            }
            val offsets = IntArray(numBands + 1)
            for (b in 0 until numBands) offsets[b + 1] = offsets[b] + counts[b]
            val edges = IntArray(offsets[numBands])
            val cursors = offsets.copyOf()
            for (i in 0 until n) {
                val next = if (i + 1 < n) i + 1 else 0
                val y1 = ring.coords[2 * i + 1].toDouble()
                val y2 = ring.coords[2 * next + 1].toDouble()
                val lo = stripOf(minOf(y1, y2))
                val hi = stripOf(maxOf(y1, y2))
                for (b in lo..hi) {
                    val slot = cursors[b - bandBase]++
                    edges[slot] = i
                }
            }
            bandOffsets = offsets
            bandEdges = edges
        }
    }

    fun contains(
        lon: Double,
        lat: Double,
    ): Boolean {
        val band = stripOf(lat) - bandBase
        if (band < 0 || band >= bandOffsets.size - 1) return false
        val n = ring.count
        var inside = false
        for (k in bandOffsets[band] until bandOffsets[band + 1]) {
            val i = bandEdges[k]
            val j = if (i + 1 < n) i + 1 else 0
            val xi = ring.coords[2 * i].toDouble()
            val yi = ring.coords[2 * i + 1].toDouble()
            val xj = ring.coords[2 * j].toDouble()
            val yj = ring.coords[2 * j + 1].toDouble()
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) {
                inside = !inside
            }
        }
        return inside
    }

    fun withinMeters(
        lon: Double,
        lat: Double,
        padMeters: Double,
    ): Boolean {
        val padLat = padMeters / METERS_PER_DEGREE_EARTH
        val loBand = (stripOf(lat - padLat) - bandBase).coerceAtLeast(0)
        val hiBand = (stripOf(lat + padLat) - bandBase).coerceAtMost(bandOffsets.size - 2)
        if (loBand > hiBand) return false
        val cosLat = cos(lat * RADIANS_PER_DEGREE).coerceAtLeast(0.05)
        val metersPerDegLon = METERS_PER_DEGREE_EARTH * cosLat
        val padSq = padMeters * padMeters
        val n = ring.count
        for (b in loBand..hiBand) {
            for (k in bandOffsets[b] until bandOffsets[b + 1]) {
                val i = bandEdges[k]
                val next = if (i + 1 < n) i + 1 else 0
                val ax = wrapDeltaLon(ring.coords[2 * i].toDouble(), lon) * metersPerDegLon
                val ay = (ring.coords[2 * i + 1].toDouble() - lat) * METERS_PER_DEGREE_EARTH
                val bx = wrapDeltaLon(ring.coords[2 * next].toDouble(), lon) * metersPerDegLon
                val by = (ring.coords[2 * next + 1].toDouble() - lat) * METERS_PER_DEGREE_EARTH
                if (pointToSegmentDistSq(0.0, 0.0, ax, ay, bx, by) <= padSq) return true
            }
        }
        return false
    }

    fun segmentCrossesOrWithinMeters(
        axLon: Double,
        ayLat: Double,
        bxLon: Double,
        byLat: Double,
        padMeters: Double,
    ): Boolean {
        val padLat = padMeters / METERS_PER_DEGREE_EARTH
        val loBand = (stripOf(minOf(ayLat, byLat) - padLat) - bandBase).coerceAtLeast(0)
        val hiBand = (stripOf(maxOf(ayLat, byLat) + padLat) - bandBase).coerceAtMost(bandOffsets.size - 2)
        if (loBand > hiBand) return false
        val midLat = (ayLat + byLat) * 0.5
        val cosLat = cos(midLat * RADIANS_PER_DEGREE).coerceAtLeast(0.05)
        val metersPerDegLon = METERS_PER_DEGREE_EARTH * cosLat
        val ax = 0.0
        val ay = (ayLat - midLat) * METERS_PER_DEGREE_EARTH
        val bx = wrapDeltaLon(bxLon, axLon) * metersPerDegLon
        val by = (byLat - midLat) * METERS_PER_DEGREE_EARTH
        val padSq = padMeters * padMeters
        val segMinX = minOf(ax, bx) - padMeters
        val segMaxX = maxOf(ax, bx) + padMeters
        val n = ring.count
        for (b in loBand..hiBand) {
            for (k in bandOffsets[b] until bandOffsets[b + 1]) {
                val i = bandEdges[k]
                val next = if (i + 1 < n) i + 1 else 0
                val cx = wrapDeltaLon(ring.coords[2 * i].toDouble(), axLon) * metersPerDegLon
                val dx = wrapDeltaLon(ring.coords[2 * next].toDouble(), axLon) * metersPerDegLon
                if (maxOf(cx, dx) < segMinX || minOf(cx, dx) > segMaxX) continue
                val cy = (ring.coords[2 * i + 1].toDouble() - midLat) * METERS_PER_DEGREE_EARTH
                val dy = (ring.coords[2 * next + 1].toDouble() - midLat) * METERS_PER_DEGREE_EARTH
                if (segmentsWithinSq(ax, ay, bx, by, cx, cy, dx, dy, padSq)) return true
            }
        }
        return false
    }

    private companion object {
        fun stripOf(lat: Double): Int = floor(lat / BORDER_STRIP_DEGREES).toInt()
    }
}

internal class StrippedBorderPolygon(
    private val poly: BoundaryPolygon,
) {
    private val outer = StrippedBorderRing(poly.outer)
    private val holes = poly.holes.map(::StrippedBorderRing)

    fun mayOverlapSegment(
        axLon: Double,
        ayLat: Double,
        bxLon: Double,
        byLat: Double,
        padLat: Double,
        padLon: Double,
    ): Boolean {
        val segMinLat = minOf(ayLat, byLat)
        val segMaxLat = maxOf(ayLat, byLat)
        if (segMaxLat < poly.south - padLat || segMinLat > poly.north + padLat) return false
        val dLon = wrapDeltaLon(bxLon, axLon)
        val segMinLon = minOf(axLon, axLon + dLon)
        val segMaxLon = maxOf(axLon, axLon + dLon)
        return segMaxLon >= poly.west - padLon && segMinLon <= poly.east + padLon
    }

    fun quietContains(
        lon: Double,
        lat: Double,
        padMeters: Double,
    ): Boolean {
        val cosLat = cos(lat * RADIANS_PER_DEGREE).coerceAtLeast(0.05)
        val padLat = padMeters / METERS_PER_DEGREE_EARTH
        val padLon = padLat / cosLat
        if (lon !in (poly.west - padLon)..(poly.east + padLon) || lat !in (poly.south - padLat)..(poly.north + padLat)) {
            return false
        }
        val inOuter = outer.contains(lon, lat) || outer.withinMeters(lon, lat, padMeters)
        if (!inOuter) return false
        return holes.none { hole -> hole.contains(lon, lat) && !hole.withinMeters(lon, lat, padMeters) }
    }

    fun nearBoundary(
        axLon: Double,
        ayLat: Double,
        bxLon: Double,
        byLat: Double,
        padMeters: Double,
    ): Boolean {
        if (outer.segmentCrossesOrWithinMeters(axLon, ayLat, bxLon, byLat, padMeters)) return true
        return holes.any { it.segmentCrossesOrWithinMeters(axLon, ayLat, bxLon, byLat, padMeters) }
    }
}

private fun wrapDeltaLon(
    lon: Double,
    originLon: Double,
): Double = ((lon - originLon + 540.0) % 360.0) - 180.0

private fun pointToSegmentDistSq(
    px: Double,
    py: Double,
    ax: Double,
    ay: Double,
    bx: Double,
    by: Double,
): Double {
    val dx = bx - ax
    val dy = by - ay
    val len2 = dx * dx + dy * dy
    val t = if (len2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
    val ex = px - (ax + t * dx)
    val ey = py - (ay + t * dy)
    return ex * ex + ey * ey
}

private fun segmentsWithinSq(
    ax: Double,
    ay: Double,
    bx: Double,
    by: Double,
    cx: Double,
    cy: Double,
    dx: Double,
    dy: Double,
    maxDistSq: Double,
): Boolean {
    val abx = bx - ax
    val aby = by - ay
    val cdx = dx - cx
    val cdy = dy - cy
    val denom = abx * cdy - aby * cdx
    if (abs(denom) > 1e-9) {
        val acx = cx - ax
        val acy = cy - ay
        val t = (acx * cdy - acy * cdx) / denom
        val u = (acx * aby - acy * abx) / denom
        if (t in 0.0..1.0 && u in 0.0..1.0) return true
    }
    return pointToSegmentDistSq(ax, ay, cx, cy, dx, dy) <= maxDistSq ||
        pointToSegmentDistSq(bx, by, cx, cy, dx, dy) <= maxDistSq ||
        pointToSegmentDistSq(cx, cy, ax, ay, bx, by) <= maxDistSq ||
        pointToSegmentDistSq(dx, dy, ax, ay, bx, by) <= maxDistSq
}

private val REQUIRED_BORDER_ISOS = setOf("CH", "LI", "DE", "FR")

/**
 * Parses simplified country polygons written by `scripts/cameras/build-cameras.py`; returns null
 * when any required country (`CH`, `LI`, `DE`, `FR`) is missing or any record is incomplete.
 */
internal fun parseCameraBorders(text: String): CameraBorders? {
    var padMeters = DEFAULT_BORDER_PAD_METERS
    var curIso: String? = null
    var curBounds: FloatArray? = null
    var curOuter: BoundaryRing? = null
    var curHoles = ArrayList<BoundaryRing>()
    val seenIsos = HashSet<String>(4)
    val noWarning = ArrayList<StrippedBorderPolygon>()
    val dangerZone = ArrayList<StrippedBorderPolygon>()

    fun flush(): Boolean {
        val iso = curIso ?: return true
        val bounds = curBounds ?: return false
        val outer = curOuter ?: return false
        val holes = curHoles
        curIso = null
        curBounds = null
        curOuter = null
        curHoles = ArrayList()
        val stripped = StrippedBorderPolygon(BoundaryPolygon(bounds[0], bounds[1], bounds[2], bounds[3], outer, holes))
        when (iso) {
            "CH", "LI", "DE" -> {
                noWarning += stripped
                seenIsos += iso
            }

            "FR" -> {
                dangerZone += stripped
                seenIsos += iso
            }
        }
        return true
    }

    for (line in text.lineSequence()) {
        if (line.isEmpty()) continue
        if (line.startsWith("#\t")) {
            val secondTab = line.indexOf('\t', 2)
            if (secondTab > 2) {
                line
                    .substring(secondTab + 1)
                    .trim()
                    .toDoubleOrNull()
                    ?.takeIf { it > 0.0 && it.isFinite() }
                    ?.let { padMeters = it }
            }
            continue
        }
        val t1 = line.indexOf('\t')
        if (t1 != 1) return null
        val tag = line[0]
        val rest = line.substring(2)
        when (tag) {
            'B' -> {
                if (!flush()) return null
                val t2 = rest.indexOf('\t')
                if (t2 <= 0) return null
                curIso = rest.substring(0, t2).trim().uppercase()
                curBounds = parseBoundaryBounds(rest.substring(t2 + 1)) ?: return null
            }

            'O' -> {
                if (curIso == null || curOuter != null) return null
                curOuter = parseBoundaryRing(rest) ?: return null
            }

            'H' -> {
                if (curOuter == null) return null
                curHoles += parseBoundaryRing(rest) ?: return null
            }

            else -> {
                return null
            }
        }
    }
    if (!flush()) return null
    if (!seenIsos.containsAll(REQUIRED_BORDER_ISOS)) return null
    return CameraBorders(noWarning, dangerZone, padMeters, hasAllRequiredCountries = true)
}

/** Loads the bundled simplified country borders once, off the main thread. */
object CameraBordersStore {
    private const val ASSET_PATH = "routing/camera-borders.tsv.gz"

    private val loader = BundledAssetLoader(ASSET_PATH, ::parseCameraBorders)

    val version: StateFlow<Int> get() = loader.version
    val isLoaded: Boolean get() = loader.isLoaded

    suspend fun load(io: CoroutineDispatcher = Dispatchers.IO): CameraBorders? {
        loader.ensureLoaded(io)
        return loader.current()
    }

    @TestOnlyReset
    internal fun clearForTest() = loader.clearForTest()
}

private fun routeBorderStretches(
    points: List<GeoPoint>,
    pointAlong: DoubleArray,
    polygons: List<StrippedBorderPolygon>,
    padMeters: Double,
): List<RouteStretch> {
    if (polygons.isEmpty() || points.size < 2) return emptyList()
    val raw = ArrayList<RouteStretch>()
    val padLat = padMeters / METERS_PER_DEGREE_EARTH
    for (s in 0 until points.size - 1) {
        val segLen = pointAlong[s + 1] - pointAlong[s]
        if (segLen < 0.01) continue
        val a = points[s]
        val b = points[s + 1]
        val cosLat = cos(((a.lat + b.lat) * 0.5) * RADIANS_PER_DEGREE).coerceAtLeast(0.05)
        val padLon = padLat / cosLat
        val candidates = polygons.filter { it.mayOverlapSegment(a.lon, a.lat, b.lon, b.lat, padLat, padLon) }
        if (candidates.isEmpty()) continue
        val nearBorder = candidates.any { it.nearBoundary(a.lon, a.lat, b.lon, b.lat, padMeters) }
        if (!nearBorder) {
            if (candidates.any { it.quietContains(a.lon, a.lat, padMeters) }) {
                raw += RouteStretch(pointAlong[s], pointAlong[s + 1])
            }
            continue
        }
        val dLon = wrapDeltaLon(b.lon, a.lon)
        val steps =
            kotlin.math
                .ceil(segLen / BORDER_SAMPLE_STEP_METERS)
                .toInt()
                .coerceIn(1, 2_000)
        var runStart: Double? = null
        var prevInside = candidates.any { it.quietContains(a.lon, a.lat, padMeters) }
        for (k in 1..steps) {
            val t0 = (k - 1).toDouble() / steps
            val t1 = k.toDouble() / steps
            val lat1 = a.lat + t1 * (b.lat - a.lat)
            val lon1 = wrapLon(a.lon + t1 * dLon)
            val curInside = candidates.any { it.quietContains(lon1, lat1, padMeters) }
            if (prevInside || curInside) {
                if (runStart == null) runStart = pointAlong[s] + t0 * segLen
            } else if (runStart != null) {
                raw += RouteStretch(runStart, pointAlong[s] + t0 * segLen)
                runStart = null
            }
            prevInside = curInside
        }
        if (runStart != null) raw += RouteStretch(runStart, pointAlong[s + 1])
    }
    if (raw.isEmpty()) return emptyList()
    raw.sortBy { it.startMeters }
    val merged = ArrayList<RouteStretch>(raw.size)
    var cur = raw[0]
    for (i in 1 until raw.size) {
        val next = raw[i]
        if (next.startMeters <= cur.endMeters + 0.5) {
            cur = RouteStretch(cur.startMeters, maxOf(cur.endMeters, next.endMeters))
        } else {
            merged += cur
            cur = next
        }
    }
    merged += cur
    return merged
}

private fun wrapLon(lon: Double): Double = ((lon + 540.0) % 360.0) - 180.0

private fun wrapLonCell(cell: Int): Int = ((cell + HALF_CIRCLE_CELLS).mod(CELLS_PER_CIRCLE)) - HALF_CIRCLE_CELLS

private class CameraHit(
    var bestDist: Double,
    var matched: Boolean,
    var bestAlong: Double,
    val endSlot: Int,
    var bestEndAlong: Double? = null,
)

private data class ZonedHit(
    val startAlong: Double,
    val endAlong: Double,
    val lat: Double,
    val lon: Double,
    val warnable: Boolean,
)

/**
 * The cameras of [cameras] on [points] in the route's direction: within [CAMERA_ROAD_METERS] for
 * road-snapped enforcement relations (`t:`) or [CAMERA_ROUTE_METERS] for roadside nodes, tightened
 * to [CAMERA_CORNER_METERS] beyond segment ends and on both sides of turns (`>= 20°`), with the
 * nearest route segment deciding which road and bearing a camera belongs to. Along-route distances
 * use [cumulativeMeters] so camera positions match [routeProgress] across any route length and the
 * antimeridian. When [followCountryRules] is true, country rules baked into [cameras] apply
 * (Switzerland and Liechtenstein hidden, France grouped into 4 km danger zones, Germany muted in
 * guidance), and [borders] marks route stretches in `CH`/`LI`/`DE` and `FR` so border crossings
 * enforce each country's rule by the car's own position; when false, all matched cameras are shown.
 */
fun routeCameras(
    points: List<GeoPoint>,
    cameras: FixedCameras,
    followCountryRules: Boolean = true,
    borders: CameraBorders? = null,
): RouteCameras {
    if (points.size < 2 || cameras.size == 0) return RouteCameras(emptyList(), 0)
    val pointAlong = cumulativeMeters(points)
    val turnAlongs = collectTurnAlongs(points, pointAlong)
    val hits = HashMap<Int, CameraHit>()
    val endsToCheck = ArrayList<Int>()
    val endSeen = HashSet<Int>()
    for (s in 0 until points.size - 1) {
        val a = points[s]
        val b = points[s + 1]
        val segMeters = pointAlong[s + 1] - pointAlong[s]
        if (segMeters < 0.01) continue
        val cosLat = cos(a.lat * RADIANS_PER_DEGREE).coerceAtLeast(0.01)
        val dLon = wrapDeltaLon(b.lon, a.lon)
        val dx = dLon * METERS_PER_DEGREE_EARTH * cosLat
        val dy = (b.lat - a.lat) * METERS_PER_DEGREE_EARTH
        val length = sqrt(dx * dx + dy * dy)
        if (length < 0.01) continue
        val bearing = (atan2(dx, dy) * 180 / PI).mod(360.0)
        val padLat = CAMERA_ROUTE_METERS / METERS_PER_DEGREE_EARTH
        val padLon = padLat / cosLat
        val minLonSeg = minOf(a.lon, a.lon + dLon) - padLon
        val maxLonSeg = maxOf(a.lon, a.lon + dLon) + padLon
        for (latCell in FixedCameras.cellOf(minOf(a.lat, b.lat) - padLat)..FixedCameras.cellOf(maxOf(a.lat, b.lat) + padLat)) {
            for (rawLonCell in FixedCameras.cellOf(minLonSeg)..FixedCameras.cellOf(maxLonSeg)) {
                val lonCell = wrapLonCell(rawLonCell)
                val checkCell: (Int) -> Unit = { i ->
                    val camLat = cameras.lat[i]
                    val camLon = cameras.lon[i]
                    if (camLat.isFinite() && camLon.isFinite()) {
                        val camDLon = wrapDeltaLon(camLon, a.lon)
                        val px = camDLon * METERS_PER_DEGREE_EARTH * cosLat
                        val py = (camLat - a.lat) * METERS_PER_DEGREE_EARTH
                        val raw = (px * dx + py * dy) / (length * length)
                        val t = raw.coerceIn(0.0, 1.0)
                        val ex = px - t * dx
                        val ey = py - t * dy
                        val distSq = ex * ex + ey * ey
                        if (distSq <= CAMERA_ROUTE_METERS * CAMERA_ROUTE_METERS) {
                            val dist = sqrt(distSq)
                            val routeAlong = pointAlong[s] + t * segMeters
                            val limit = segmentCorridorLimit(cameras, i, raw, t, routeAlong, turnAlongs)
                            val endSlot = if (cameras.kindAt(i) == CameraKind.AverageSpeed) cameras.endSlot(i) else -1
                            val section = endSlot >= 0
                            val matchesSeg = dist <= limit && (section || facesRoute(cameras, i, bearing))
                            val prev = hits[i]
                            if (prev == null) {
                                hits[i] = CameraHit(dist, matchesSeg, routeAlong, endSlot)
                                if (section && endSeen.add(i)) endsToCheck += i
                            } else if (dist < prev.bestDist - NEAREST_SEGMENT_TIE_METERS) {
                                prev.bestDist = dist
                                prev.matched = matchesSeg
                                prev.bestAlong = routeAlong
                            } else if (dist <= prev.bestDist + NEAREST_SEGMENT_TIE_METERS) {
                                if (dist < prev.bestDist) prev.bestDist = dist
                                if (!prev.matched && matchesSeg) {
                                    prev.matched = true
                                    prev.bestAlong = routeAlong
                                }
                            }
                        }
                    }
                }
                cameras.forEachInCell(latCell, lonCell, checkCell)
                if (lonCell == -HALF_CIRCLE_CELLS) cameras.forEachInCell(latCell, HALF_CIRCLE_CELLS, checkCell)
            }
        }
    }
    val totalRouteMeters = pointAlong.last()
    // An average speed section the route leaves before its end checks nothing on this route.
    if (endsToCheck.isNotEmpty()) {
        val reached = HashSet<Int>()
        for (s in 0 until points.size - 1) {
            val a = points[s]
            val b = points[s + 1]
            val segMeters = pointAlong[s + 1] - pointAlong[s]
            if (segMeters < 0.01) continue
            val cosLat = cos(a.lat * RADIANS_PER_DEGREE).coerceAtLeast(0.01)
            val dx = wrapDeltaLon(b.lon, a.lon) * METERS_PER_DEGREE_EARTH * cosLat
            val dy = (b.lat - a.lat) * METERS_PER_DEGREE_EARTH
            val length = sqrt(dx * dx + dy * dy)
            if (length < 0.01) continue
            for (i in endsToCheck) {
                if (i in reached) continue
                val hit = hits[i] ?: continue
                if (!hit.matched) continue
                val endSlot = hit.endSlot
                val t =
                    alongSegmentT(
                        a = a,
                        dx = dx,
                        dy = dy,
                        length = length,
                        cosLat = cosLat,
                        lat = cameras.endLatAtSlot(endSlot),
                        lon = cameras.endLonAtSlot(endSlot),
                        baseLimit = if (cameras.travelAt(i) >= 0) CAMERA_ROAD_METERS else CAMERA_ROUTE_METERS,
                        alongStart = pointAlong[s],
                        segMeters = segMeters,
                        turnAlongs = turnAlongs,
                    ) ?: continue
                val endAlong = pointAlong[s] + t * segMeters
                if (endAlong > hit.bestAlong) {
                    hit.bestEndAlong = endAlong
                    reached += i
                }
            }
        }
        for (i in endsToCheck) {
            if (i !in reached) hits.remove(i)
        }
    }
    val exact = ArrayList<RouteCamera>()
    val zoned = ArrayList<ZonedHit>()
    for ((i, hit) in hits) {
        if (!hit.matched) continue
        val point = GeoPoint(cameras.lat[i], cameras.lon[i])
        val rule = if (followCountryRules) cameras.ruleAt(i) else CameraCountryRule.Show
        when (rule) {
            CameraCountryRule.Show, CameraCountryRule.NoWarnings -> {
                exact +=
                    RouteCamera(
                        kind = cameras.kindAt(i),
                        point = point,
                        metersAlong = hit.bestAlong,
                        maxSpeed = cameras.maxSpeedAt(i),
                        maxSpeedMph = cameras.isMphAt(i),
                        endMetersAlong = hit.bestEndAlong,
                        warnable = rule == CameraCountryRule.Show,
                    )
            }

            CameraCountryRule.DangerZone -> {
                zoned += ZonedHit(hit.bestAlong, hit.bestEndAlong ?: hit.bestAlong, point.lat, point.lon, warnable = true)
            }

            CameraCountryRule.DangerZoneNoWarnings -> {
                zoned += ZonedHit(hit.bestAlong, hit.bestEndAlong ?: hit.bestAlong, point.lat, point.lon, warnable = false)
            }

            CameraCountryRule.Hide -> {}
        }
    }
    exact.sortBy { it.metersAlong }
    zoned.sortBy { it.startAlong }
    var zones = 0
    var zoneAnchor = Double.NEGATIVE_INFINITY
    for (hit in zoned) {
        if (hit.startAlong > zoneAnchor + DANGER_ZONE_METERS) {
            zones++
            zoneAnchor = hit.startAlong
        }
    }
    val warnableZoned = zoned.filter { it.warnable }
    val dangerRanges = ArrayList<DangerZoneRange>()
    var idx = 0
    while (idx < warnableZoned.size) {
        val first = warnableZoned[idx]
        val groupStart = first.startAlong
        var groupMaxEnd = first.endAlong
        var j = idx + 1
        while (j < warnableZoned.size && warnableZoned[j].startAlong <= groupStart + DANGER_ZONE_METERS) {
            if (warnableZoned[j].endAlong > groupMaxEnd) groupMaxEnd = warnableZoned[j].endAlong
            j++
        }
        // Pad deterministically before the first camera so the warning never pinpoints the exact spot.
        val leadHash = abs((first.lat * 1e5).roundToLong() * 31L + (first.lon * 1e5).roundToLong()) % 1501L
        val leadMeters = 500.0 + leadHash.toDouble()
        val start = (groupStart - leadMeters).coerceAtLeast(0.0)
        val end = maxOf(groupMaxEnd + 500.0, start + DANGER_ZONE_METERS).coerceAtMost(totalRouteMeters)
        val prev = dangerRanges.lastOrNull()
        if (prev != null && start <= prev.endMeters) {
            dangerRanges[dangerRanges.lastIndex] = DangerZoneRange(prev.startMeters, maxOf(prev.endMeters, end))
        } else {
            dangerRanges += DangerZoneRange(start, end)
        }
        idx = j
    }
    val validBorders = borders?.takeIf { it.hasAllRequiredCountries }
    val noWarningStretches =
        if (followCountryRules) {
            if (validBorders != null) {
                routeBorderStretches(points, pointAlong, validBorders.noWarningPolygons, validBorders.borderPadMeters)
            } else {
                listOf(RouteStretch(0.0, totalRouteMeters))
            }
        } else {
            emptyList()
        }
    val dangerZoneOnlyStretches =
        if (followCountryRules && validBorders != null) {
            routeBorderStretches(points, pointAlong, validBorders.dangerZonePolygons, validBorders.borderPadMeters)
        } else {
            emptyList()
        }
    return RouteCameras(exact, zones, dangerRanges, noWarningStretches, dangerZoneOnlyStretches)
}

private fun collectTurnAlongs(
    points: List<GeoPoint>,
    pointAlong: DoubleArray,
): DoubleArray {
    val turns = ArrayList<Double>()
    var prevBearing = Double.NaN
    for (s in 0 until points.size - 1) {
        if (pointAlong[s + 1] - pointAlong[s] < 0.01) continue
        val a = points[s]
        val b = points[s + 1]
        val cosLat = cos(a.lat * RADIANS_PER_DEGREE).coerceAtLeast(0.01)
        val dx = wrapDeltaLon(b.lon, a.lon) * METERS_PER_DEGREE_EARTH * cosLat
        val dy = (b.lat - a.lat) * METERS_PER_DEGREE_EARTH
        val length = sqrt(dx * dx + dy * dy)
        if (length < 0.01) continue
        val bearing = (atan2(dx, dy) * 180 / PI).mod(360.0)
        if (!prevBearing.isNaN() && angleBetween(prevBearing, bearing) >= CAMERA_TURN_DEGREES) {
            turns += pointAlong[s]
        }
        prevBearing = bearing
    }
    return turns.toDoubleArray()
}

private fun isNearTurn(
    turnAlongs: DoubleArray,
    routeAlong: Double,
): Boolean {
    if (turnAlongs.isEmpty()) return false
    val rawIdx = binarySearchIndex(turnAlongs.size) { turnAlongs[it].compareTo(routeAlong) }
    if (rawIdx >= 0) return true
    val insertion = -rawIdx - 1
    if (insertion < turnAlongs.size && abs(turnAlongs[insertion] - routeAlong) < CAMERA_TURN_MARGIN_METERS) return true
    if (insertion > 0 && abs(routeAlong - turnAlongs[insertion - 1]) < CAMERA_TURN_MARGIN_METERS) return true
    return false
}

internal inline fun binarySearchIndex(
    size: Int,
    compareAt: (Int) -> Int,
): Int {
    var lo = 0
    var hi = size - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val cmp = compareAt(mid)
        if (cmp < 0) {
            lo = mid + 1
        } else if (cmp > 0) {
            hi = mid - 1
        } else {
            return mid
        }
    }
    return -(lo + 1)
}

private fun segmentCorridorLimit(
    cameras: FixedCameras,
    i: Int,
    raw: Double,
    t: Double,
    routeAlong: Double,
    turnAlongs: DoubleArray,
): Double {
    val baseLimit = if (cameras.travelAt(i) >= 0) CAMERA_ROAD_METERS else CAMERA_ROUTE_METERS
    return if (raw != t || isNearTurn(turnAlongs, routeAlong)) minOf(baseLimit, CAMERA_CORNER_METERS) else baseLimit
}

private fun alongSegmentT(
    a: GeoPoint,
    dx: Double,
    dy: Double,
    length: Double,
    cosLat: Double,
    lat: Double,
    lon: Double,
    baseLimit: Double,
    alongStart: Double,
    segMeters: Double,
    turnAlongs: DoubleArray,
): Double? {
    if (!lat.isFinite() || !lon.isFinite()) return null
    val px = wrapDeltaLon(lon, a.lon) * METERS_PER_DEGREE_EARTH * cosLat
    val py = (lat - a.lat) * METERS_PER_DEGREE_EARTH
    val raw = (px * dx + py * dy) / (length * length)
    val t = raw.coerceIn(0.0, 1.0)
    val ex = px - t * dx
    val ey = py - t * dy
    val limit = if (raw != t || isNearTurn(turnAlongs, alongStart + t * segMeters)) minOf(baseLimit, CAMERA_CORNER_METERS) else baseLimit
    if (ex * ex + ey * ey > limit * limit) return null
    return t
}

private fun facesRoute(
    cameras: FixedCameras,
    i: Int,
    bearing: Double,
): Boolean {
    val travel = cameras.travelAt(i)
    if (travel >= 0) return angleBetween(travel.toDouble(), bearing) <= CAMERA_BEARING_DEGREES
    val axes = cameras.axes[i]
    if (axes.isEmpty()) return true
    return axes.any { axis ->
        val off = angleBetween(axis.toDouble(), bearing)
        off <= CAMERA_BEARING_DEGREES || off >= 180 - CAMERA_BEARING_DEGREES
    }
}

private fun angleBetween(
    a: Double,
    b: Double,
): Double {
    val d = abs(a - b).mod(360.0)
    return if (d > 180) 360 - d else d
}

/**
 * The route panel's camera line: "3 speed cameras on the way", "5 cameras on the way: 3 speed,
 * 1 red light, 1 average speed", with " · 2 danger zones" for France's ("2 danger zones on the way"
 * alone); null when there is none.
 */
fun routeCameraLine(cameras: RouteCameras?): String? {
    if (cameras == null || cameras.isEmpty) return null
    val parts = ArrayList<String>(2)
    val byKind = cameras.cameras.groupingBy { it.kind }.eachCount()
    val total = cameras.cameras.size
    if (total > 0) {
        val noun = if (total == 1) "camera" else "cameras"
        parts +=
            if (byKind.size == 1) {
                "$total ${byKind.keys.single().word} $noun on the way"
            } else {
                "$total $noun on the way: " +
                    CameraKind.entries.mapNotNull { k -> byKind[k]?.let { "$it ${k.word}" } }.joinToString(", ")
            }
    }
    if (cameras.dangerZones > 0) {
        val zones = "${cameras.dangerZones} danger ${if (cameras.dangerZones == 1) "zone" else "zones"}"
        parts += if (total > 0) zones else "$zones on the way"
    }
    return parts.joinToString(FACT_SEPARATOR)
}

private const val CAMERA_WARNING_SECONDS = 18.0
internal const val MIN_CAMERA_WARNING_METERS = 300.0
internal const val MAX_CAMERA_WARNING_METERS = 700.0
private const val DEFAULT_APPROACH_SPEED_MPS = 14.0

/** Stable key for a [RouteCamera] warning on a route. */
internal fun RouteCamera.warningKey(): String = "cam:${kind.name}:${metersAlong.roundToInt()}"

/** Stable key for a [DangerZoneRange] warning on a route. */
internal fun DangerZoneRange.warningKey(): String = "zone:${startMeters.roundToInt()}"

/**
 * Returns the active enforcement camera or danger-zone warning at [along] metres along [route], or
 * null when [cameraWarningsEnabled] is false or no warnable camera or zone is approaching or active.
 * Passed cameras (`along > metersAlong`, or `along > endMetersAlong` for average-speed zones)
 * return null.
 */
fun activeCameraWarning(
    route: Route,
    cameras: RouteCameras?,
    along: Double,
    cameraWarningsEnabled: Boolean,
    routeTunnels: RouteTunnels = RouteTunnels(),
    pointAlong: DoubleArray? = null,
): CameraWarning? {
    if (!cameraWarningsEnabled || cameras == null || cameras.isEmpty) return null
    if (cameras.isInNoWarningStretch(along)) return null
    val leads = CameraLeadCalculator(route, routeTunnels, pointAlong)

    if (!cameras.isInDangerZoneOnlyStretch(along)) {
        var bestExact: RouteCamera? = null
        var bestAhead = Double.POSITIVE_INFINITY
        for (cam in cameras.cameras) {
            if (!cam.warnable) continue
            val dist = cam.metersAlong - along
            if (dist < 0.0 || dist > MAX_CAMERA_WARNING_METERS) continue
            if (dist <= leads.leadFor(cam.metersAlong) && dist < bestAhead) {
                bestAhead = dist
                bestExact = cam
            }
        }
        if (bestExact != null) {
            return CameraWarning(
                key = bestExact.warningKey(),
                kind = bestExact.kind,
                metersAhead = bestAhead,
                maxSpeed = bestExact.maxSpeed,
                maxSpeedMph = bestExact.maxSpeedMph,
                inZone = false,
            )
        }

        for (cam in cameras.cameras) {
            if (!cam.warnable || cam.kind != CameraKind.AverageSpeed) continue
            val end = cam.endMetersAlong ?: continue
            if (along > cam.metersAlong && along <= end) {
                return CameraWarning(
                    key = cam.warningKey(),
                    kind = CameraKind.AverageSpeed,
                    metersAhead = end - along,
                    maxSpeed = cam.maxSpeed,
                    maxSpeedMph = cam.maxSpeedMph,
                    inZone = true,
                )
            }
        }
    }

    for (range in cameras.dangerZoneRanges) {
        if (along >= range.startMeters && along <= range.endMeters) {
            return CameraWarning(
                key = range.warningKey(),
                kind = null,
                metersAhead = null,
                inZone = true,
            )
        }
        val dist = range.startMeters - along
        if (dist > 0.0 && dist <= MAX_CAMERA_WARNING_METERS && dist <= leads.leadFor(range.startMeters)) {
            return CameraWarning(
                key = range.warningKey(),
                kind = null,
                metersAhead = null,
                inZone = false,
            )
        }
    }
    return null
}

/**
 * Whether [key] (spoken while position was estimated) still lies strictly ahead of its warning
 * window from real [along] metres along [route], so it should be re-armed once real fixes return.
 */
internal fun isCameraWarningAhead(
    key: String,
    route: Route,
    cameras: RouteCameras?,
    along: Double,
    routeTunnels: RouteTunnels = RouteTunnels(),
    pointAlong: DoubleArray? = null,
): Boolean {
    if (cameras == null) return false
    val leads = CameraLeadCalculator(route, routeTunnels, pointAlong)

    for (cam in cameras.cameras) {
        if (cam.warnable && cam.warningKey() == key) {
            return cam.metersAlong - along > leads.leadFor(cam.metersAlong)
        }
    }
    for (range in cameras.dangerZoneRanges) {
        if (range.warningKey() == key) {
            return range.startMeters - along > leads.leadFor(range.startMeters)
        }
    }
    return false
}

private class CameraLeadCalculator(
    private val route: Route,
    private val routeTunnels: RouteTunnels,
    private var pointAlong: DoubleArray? = null,
) {
    fun leadFor(targetAlong: Double): Double {
        val speed =
            routeTunnels.speedAt(targetAlong)
                ?: run {
                    val cum = pointAlong ?: cumulativeMeters(route.points).also { pointAlong = it }
                    stepSpeedAt(route, cum, targetAlong)
                }
                ?: DEFAULT_APPROACH_SPEED_MPS
        return (speed * CAMERA_WARNING_SECONDS).coerceIn(MIN_CAMERA_WARNING_METERS, MAX_CAMERA_WARNING_METERS)
    }
}

private fun stepSpeedAt(
    route: Route,
    pointAlong: DoubleArray,
    targetAlong: Double,
): Double? {
    val steps = route.steps
    if (steps.size < 2 || pointAlong.isEmpty()) return null
    for (i in 0 until steps.lastIndex) {
        val stepEnd = pointAlong[steps[i + 1].shapeIndex.coerceIn(0, pointAlong.lastIndex)]
        if (targetAlong <= stepEnd) {
            val step = steps[i]
            if (step.seconds > 0.0 && step.meters > 0.0) return step.meters / step.seconds
        }
    }
    val last = steps.lastOrNull { it.seconds > 0.0 && it.meters > 0.0 }
    return last?.let { it.meters / it.seconds }
}

/** Quiet single-line guidance warning text for [warning] using [unit]. */
fun cameraWarningText(
    warning: CameraWarning,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String =
    when (warning.kind) {
        null -> {
            if (warning.inZone) "Danger zone" else "Danger zone ahead"
        }

        CameraKind.AverageSpeed -> {
            val dist = unbrokenFact(formatDistance(warning.metersAhead ?: 0.0, unit))
            if (warning.inZone) "Average speed zone$FACT_SEPARATOR$dist left" else "Average speed zone$FACT_SEPARATOR$dist"
        }

        CameraKind.Speed -> {
            "Speed camera$FACT_SEPARATOR${unbrokenFact(formatDistance(warning.metersAhead ?: 0.0, unit))}"
        }

        CameraKind.RedLight -> {
            "Red light camera$FACT_SEPARATOR${unbrokenFact(formatDistance(warning.metersAhead ?: 0.0, unit))}"
        }

        CameraKind.SpeedAndRedLight -> {
            "Speed and red light camera$FACT_SEPARATOR${unbrokenFact(formatDistance(warning.metersAhead ?: 0.0, unit))}"
        }
    }

/** Compact speed-limit pill text for [warning], or null when no speed limit is known. */
fun cameraSpeedLimitText(warning: CameraWarning): String? {
    val speed = warning.maxSpeed ?: return null
    return if (warning.maxSpeedMph) "$speed mph" else "$speed km/h"
}

/** One short spoken US English sentence for [warning]. */
fun spokenCameraWarning(warning: CameraWarning): String {
    val base =
        when (warning.kind) {
            null -> return "Danger zone ahead."
            CameraKind.AverageSpeed -> if (warning.inZone) "Average speed zone" else "Average speed zone ahead"
            CameraKind.Speed -> "Speed camera ahead"
            CameraKind.RedLight -> "Red light camera ahead"
            CameraKind.SpeedAndRedLight -> "Speed and red light camera ahead"
        }
    val speed = warning.maxSpeed ?: return "$base."
    val speedUnit = if (warning.maxSpeedMph) "miles per hour" else "kilometers per hour"
    return "$base, $speed $speedUnit."
}
