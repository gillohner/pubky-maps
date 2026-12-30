package to.pubky.maps.routing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import to.pubky.maps.config.readBundledAssetText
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

/**
 * The bundled fixed enforcement cameras (OpenStreetMap, built by `scripts/cameras/build-cameras.py`)
 * in a grid of [CELL_DEGREES] cells, so a route checks only the cells it passes.
 */
class FixedCameras internal constructor(
    internal val lat: DoubleArray,
    internal val lon: DoubleArray,
    internal val kind: Array<CameraKind>,
    /** Travel bearing of the enforced carriageway in degrees, or -1. */
    internal val travel: IntArray,
    /** Up to two compass bearings from the camera's `direction` tag, used as an axis (either way), or empty. */
    internal val axes: Array<IntArray>,
    internal val endLat: DoubleArray,
    internal val endLon: DoubleArray,
) {
    val size: Int get() = lat.size

    private val cells: Map<Long, IntArray> =
        HashMap<Long, MutableList<Int>>().let { grid ->
            for (i in lat.indices) grid.getOrPut(cellKey(lat[i], lon[i])) { ArrayList(2) } += i
            grid.mapValues { it.value.toIntArray() }
        }

    internal fun inCell(
        latCell: Int,
        lonCell: Int,
    ): IntArray? = cells[cellKey(latCell, lonCell)]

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

/** Parses the TSV written by `scripts/cameras/build-cameras.py`; malformed lines are skipped. */
internal fun parseFixedCameras(text: String): FixedCameras {
    val lat = ArrayList<Double>(100_000)
    val lon = ArrayList<Double>(100_000)
    val kind = ArrayList<CameraKind>(100_000)
    val travel = ArrayList<Int>(100_000)
    val axes = ArrayList<IntArray>(100_000)
    val endLat = ArrayList<Double>(100_000)
    val endLon = ArrayList<Double>(100_000)
    val kinds = CameraKind.entries.associateBy { it.key }
    for (line in text.lineSequence()) {
        if (!line.startsWith("C\t")) continue
        val f = line.split('\t')
        if (f.size < 7) continue
        val la = f[2].toDoubleOrNull() ?: continue
        val lo = f[3].toDoubleOrNull() ?: continue
        if (la !in -90.0..90.0 || lo !in -180.0..180.0) continue
        val k = kinds[f[4]] ?: continue
        val dir = f[6]
        lat += la
        lon += lo
        kind += k
        travel += if (dir.startsWith("t:")) dir.substring(2).toIntOrNull()?.mod(360) ?: -1 else -1
        axes +=
            if (dir.startsWith("n:")) {
                dir
                    .substring(2)
                    .split(',')
                    .mapNotNull { it.toIntOrNull()?.mod(360) }
                    .take(2)
                    .toIntArray()
            } else {
                IntArray(0)
            }
        endLat += f.getOrNull(7)?.toDoubleOrNull() ?: Double.NaN
        endLon += f.getOrNull(8)?.toDoubleOrNull() ?: Double.NaN
    }
    return FixedCameras(
        lat = lat.toDoubleArray(),
        lon = lon.toDoubleArray(),
        kind = kind.toTypedArray(),
        travel = travel.toIntArray(),
        axes = axes.toTypedArray(),
        endLat = endLat.toDoubleArray(),
        endLon = endLon.toDoubleArray(),
    )
}

/** Loads the bundled cameras once, off the main thread, as [EmissionZoneStore] does for its zones. */
object FixedCameraStore {
    private const val ASSET_PATH = "routing/cameras.tsv.gz"

    private val loadMutex = Mutex()

    @Volatile
    private var loaded: FixedCameras? = null

    suspend fun load(io: CoroutineDispatcher = Dispatchers.IO): FixedCameras? {
        loaded?.let { return it }
        return loadMutex.withLock {
            loaded ?: withContext(io) { readBundledAssetText(ASSET_PATH)?.let(::parseFixedCameras) }?.also { loaded = it }
        }
    }
}

/** How "Camera rules by country" treats the cameras in one country. */
enum class CameraCountryRule {
    /** Every camera is shown. */
    Show,

    /** None is shown: Switzerland (SVG Art. 98a bans showing where checks are). */
    Hide,

    /** Shown only as danger zones, without the exact spot: France (Code de la route R413-15). */
    DangerZone,
}

private val HIDE_ZONES = setOf("Europe/Zurich")

// Mainland France and its overseas departments, where the Code de la route applies.
private val DANGER_ZONE_ZONES =
    setOf("Europe/Paris", "America/Cayenne", "America/Guadeloupe", "America/Martinique", "Indian/Reunion", "Indian/Mayotte")

/**
 * The rule for a camera in the time zone [zoneId] (each country with a rule has its own zone in the
 * bundled time zone boundaries, so the zone names the country without another file). Germany's
 * rule (StVO §23 1c) bans warnings while driving, not seeing cameras on a planned route.
 */
fun cameraCountryRule(zoneId: String?): CameraCountryRule =
    when (zoneId) {
        in HIDE_ZONES -> CameraCountryRule.Hide
        in DANGER_ZONE_ZONES -> CameraCountryRule.DangerZone
        else -> CameraCountryRule.Show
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

/** A camera this far from the route's line is on another road. */
internal const val CAMERA_ROUTE_METERS = 25.0

/** A camera beyond a segment's end, as at a corner, this far from the end is still on the route. */
internal const val CAMERA_CORNER_METERS = 10.0

/** A camera whose direction is further off the route's than this checks other traffic. */
internal const val CAMERA_BEARING_DEGREES = 45

/** Cameras in France closer than this along the route make one danger zone. */
internal const val DANGER_ZONE_METERS = 4_000.0

private const val METERS_PER_DEGREE = 111_320.0

/**
 * The cameras of [cameras] on [points] in the route's direction: within [CAMERA_ROUTE_METERS] of its
 * line and, when the camera names a direction, within [CAMERA_BEARING_DEGREES] of the route's
 * (a travel bearing one way, a `direction` tag either way, since OpenStreetMap uses it for both where
 * the camera looks and where the traffic goes). A camera with no direction counts both ways. An
 * average speed section with a mapped end counts when the route reaches that end after its start. [zoneAt] gives the time zone
 * of a camera for [cameraCountryRule]. A segment over the date line is skipped.
 */
fun routeCameras(
    points: List<GeoPoint>,
    cameras: FixedCameras,
    zoneAt: (GeoPoint) -> String?,
): RouteCameras {
    val hits = HashMap<Int, Double>()
    var along = 0.0
    val endsToCheck = ArrayList<Int>()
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
                for (i in cameras.inCell(latCell, lonCell) ?: continue) {
                    if (i in hits) continue
                    val at = alongSegment(a, dx, dy, length, cosLat, cameras.lat[i], cameras.lon[i]) ?: continue
                    // A section with a mapped end is checked by the route reaching that end after it; its
                    // stored bearing is start to end, which a winding road leaves at its entry.
                    val section = cameras.kind[i] == CameraKind.AverageSpeed && !cameras.endLat[i].isNaN()
                    if (!section && !facesRoute(cameras, i, bearing)) continue
                    hits[i] = along + at
                    if (section) endsToCheck += i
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
                val at = alongSegment(a, dx, dy, length, cosLat, cameras.endLat[i], cameras.endLon[i]) ?: continue
                if (along + at > hits.getValue(i)) reached += i
            }
            along += length
        }
        for (i in endsToCheck) if (i !in reached) hits.remove(i)
    }
    val exact = ArrayList<RouteCamera>()
    val zoned = ArrayList<Double>()
    for ((i, meters) in hits) {
        val point = GeoPoint(cameras.lat[i], cameras.lon[i])
        when (cameraCountryRule(zoneAt(point))) {
            CameraCountryRule.Show -> exact += RouteCamera(cameras.kind[i], point, meters)
            CameraCountryRule.DangerZone -> zoned += meters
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

/**
 * Metres along the segment from [a] where the point is nearest, when within [CAMERA_ROUTE_METERS] of
 * it; beyond the segment's ends only within [CAMERA_CORNER_METERS], so a camera just past a turn on
 * the road straight on is not taken for one on the route.
 */
private fun alongSegment(
    a: GeoPoint,
    dx: Double,
    dy: Double,
    length: Double,
    cosLat: Double,
    lat: Double,
    lon: Double,
): Double? {
    val px = (lon - a.lon) * METERS_PER_DEGREE * cosLat
    val py = (lat - a.lat) * METERS_PER_DEGREE
    val raw = (px * dx + py * dy) / (length * length)
    val t = raw.coerceIn(0.0, 1.0)
    val ex = px - t * dx
    val ey = py - t * dy
    val limit = if (raw == t) CAMERA_ROUTE_METERS else CAMERA_CORNER_METERS
    if (ex * ex + ey * ey > limit * limit) return null
    return t * length
}

private fun facesRoute(
    cameras: FixedCameras,
    i: Int,
    bearing: Double,
): Boolean {
    val travel = cameras.travel[i]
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
