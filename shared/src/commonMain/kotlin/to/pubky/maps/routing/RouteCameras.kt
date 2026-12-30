package to.pubky.maps.routing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.config.hasBundledAssets
import to.pubky.maps.config.readBundledAssetLines
import to.pubky.maps.links.GeoPoint
import kotlin.concurrent.Volatile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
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
    /** Every camera is shown. */
    Show,

    /** None is shown: Switzerland (SVG Art. 98a) and Liechtenstein (SVG Art. 53a). */
    Hide,

    /** Shown only as danger zones, without the exact spot: France (Code de la route R413-15). */
    DangerZone,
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
            else -> CameraCountryRule.Show
        }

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
        else -> RULE_CODE_HIDE
    }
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
)

/** The fixed cameras on a planned Car route after the country rules: exact ones, and danger zones without a spot. */
data class RouteCameras(
    val cameras: List<RouteCamera>,
    val dangerZones: Int,
) {
    val isEmpty: Boolean get() = cameras.isEmpty() && dangerZones == 0
}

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
private const val METERS_PER_DEGREE = 111_320.0

private class CameraHit(
    var bestDist: Double,
    var matched: Boolean,
    var bestAlong: Double,
    val endSlot: Int,
)

/**
 * The cameras of [cameras] on [points] in the route's direction: within [CAMERA_ROAD_METERS] for
 * road-snapped enforcement relations (`t:`) or [CAMERA_ROUTE_METERS] for roadside nodes, tightened
 * to [CAMERA_CORNER_METERS] beyond segment ends and on both sides of turns (`>= 20°`), with the
 * nearest route segment deciding which road and bearing a camera belongs to. When [followCountryRules]
 * is true, country rules baked into [cameras] apply (Switzerland and Liechtenstein hidden, France
 * grouped into 4 km danger zones); when false, all matched cameras are shown.
 */
fun routeCameras(
    points: List<GeoPoint>,
    cameras: FixedCameras,
    followCountryRules: Boolean = true,
): RouteCameras {
    if (points.size < 2 || cameras.size == 0) return RouteCameras(emptyList(), 0)
    val turnAlongs = collectTurnAlongs(points)
    val hits = HashMap<Int, CameraHit>()
    val endsToCheck = ArrayList<Int>()
    val endSeen = HashSet<Int>()
    var along = 0.0
    for (s in 0 until points.size - 1) {
        val a = points[s]
        val b = points[s + 1]
        if (abs(b.lon - a.lon) > 180.0) continue
        val cosLat = cos((a.lat + b.lat) / 2 * PI / 180).coerceAtLeast(0.01)
        val dx = (b.lon - a.lon) * METERS_PER_DEGREE * cosLat
        val dy = (b.lat - a.lat) * METERS_PER_DEGREE
        val length = sqrt(dx * dx + dy * dy)
        if (length < 0.01) continue
        val bearing = (atan2(dx, dy) * 180 / PI).mod(360.0)
        val padLat = CAMERA_ROUTE_METERS / METERS_PER_DEGREE
        val padLon = padLat / cosLat
        for (latCell in FixedCameras.cellOf(minOf(a.lat, b.lat) - padLat)..FixedCameras.cellOf(maxOf(a.lat, b.lat) + padLat)) {
            for (lonCell in FixedCameras.cellOf(minOf(a.lon, b.lon) - padLon)..FixedCameras.cellOf(maxOf(a.lon, b.lon) + padLon)) {
                cameras.forEachInCell(latCell, lonCell) { i ->
                    val camLat = cameras.lat[i]
                    val camLon = cameras.lon[i]
                    if (!camLat.isFinite() || !camLon.isFinite()) return@forEachInCell
                    val px = (camLon - a.lon) * METERS_PER_DEGREE * cosLat
                    val py = (camLat - a.lat) * METERS_PER_DEGREE
                    val raw = (px * dx + py * dy) / (length * length)
                    val t = raw.coerceIn(0.0, 1.0)
                    val ex = px - t * dx
                    val ey = py - t * dy
                    val distSq = ex * ex + ey * ey
                    if (distSq > CAMERA_ROUTE_METERS * CAMERA_ROUTE_METERS) return@forEachInCell
                    val dist = sqrt(distSq)
                    val routeAlong = along + t * length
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
        along += length
    }
    // An average speed section the route leaves before its end checks nothing on this route.
    if (endsToCheck.isNotEmpty()) {
        val reached = HashSet<Int>()
        along = 0.0
        for (s in 0 until points.size - 1) {
            val a = points[s]
            val b = points[s + 1]
            if (abs(b.lon - a.lon) > 180.0) continue
            val cosLat = cos((a.lat + b.lat) / 2 * PI / 180).coerceAtLeast(0.01)
            val dx = (b.lon - a.lon) * METERS_PER_DEGREE * cosLat
            val dy = (b.lat - a.lat) * METERS_PER_DEGREE
            val length = sqrt(dx * dx + dy * dy)
            if (length < 0.01) continue
            for (i in endsToCheck) {
                if (i in reached) continue
                val hit = hits[i] ?: continue
                if (!hit.matched) continue
                val endSlot = hit.endSlot
                val at =
                    alongSegment(
                        a = a,
                        dx = dx,
                        dy = dy,
                        length = length,
                        cosLat = cosLat,
                        lat = cameras.endLatAtSlot(endSlot),
                        lon = cameras.endLonAtSlot(endSlot),
                        baseLimit = if (cameras.travelAt(i) >= 0) CAMERA_ROAD_METERS else CAMERA_ROUTE_METERS,
                        alongStart = along,
                        turnAlongs = turnAlongs,
                    ) ?: continue
                if (along + at > hit.bestAlong) reached += i
            }
            along += length
        }
        for (i in endsToCheck) {
            if (i !in reached) hits.remove(i)
        }
    }
    val exact = ArrayList<RouteCamera>()
    val zoned = ArrayList<Double>()
    for ((i, hit) in hits) {
        if (!hit.matched) continue
        val point = GeoPoint(cameras.lat[i], cameras.lon[i])
        val rule = if (followCountryRules) cameras.ruleAt(i) else CameraCountryRule.Show
        when (rule) {
            CameraCountryRule.Show -> exact += RouteCamera(cameras.kindAt(i), point, hit.bestAlong)
            CameraCountryRule.DangerZone -> zoned += hit.bestAlong
            CameraCountryRule.Hide -> Unit
        }
    }
    exact.sortBy { it.metersAlong }
    zoned.sort()
    var zones = 0
    var zoneStart = Double.NEGATIVE_INFINITY
    for (meters in zoned) {
        if (meters > zoneStart + DANGER_ZONE_METERS) {
            zones++
            zoneStart = meters
        }
    }
    return RouteCameras(exact, zones)
}

private fun collectTurnAlongs(points: List<GeoPoint>): DoubleArray {
    val turns = ArrayList<Double>()
    var along = 0.0
    var prevBearing = Double.NaN
    for (s in 0 until points.size - 1) {
        val a = points[s]
        val b = points[s + 1]
        if (abs(b.lon - a.lon) > 180.0) {
            prevBearing = Double.NaN
            continue
        }
        val cosLat = cos((a.lat + b.lat) / 2 * PI / 180).coerceAtLeast(0.01)
        val dx = (b.lon - a.lon) * METERS_PER_DEGREE * cosLat
        val dy = (b.lat - a.lat) * METERS_PER_DEGREE
        val length = sqrt(dx * dx + dy * dy)
        if (length < 0.01) continue
        val bearing = (atan2(dx, dy) * 180 / PI).mod(360.0)
        if (!prevBearing.isNaN() && angleBetween(prevBearing, bearing) >= CAMERA_TURN_DEGREES) {
            turns += along
        }
        prevBearing = bearing
        along += length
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

private fun alongSegment(
    a: GeoPoint,
    dx: Double,
    dy: Double,
    length: Double,
    cosLat: Double,
    lat: Double,
    lon: Double,
    baseLimit: Double,
    alongStart: Double,
    turnAlongs: DoubleArray,
): Double? {
    if (!lat.isFinite() || !lon.isFinite()) return null
    val px = (lon - a.lon) * METERS_PER_DEGREE * cosLat
    val py = (lat - a.lat) * METERS_PER_DEGREE
    val raw = (px * dx + py * dy) / (length * length)
    val t = raw.coerceIn(0.0, 1.0)
    val ex = px - t * dx
    val ey = py - t * dy
    val at = t * length
    val limit = if (raw != t || isNearTurn(turnAlongs, alongStart + at)) minOf(baseLimit, CAMERA_CORNER_METERS) else baseLimit
    if (ex * ex + ey * ey > limit * limit) return null
    return at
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
    return parts.joinToString(" · ")
}
