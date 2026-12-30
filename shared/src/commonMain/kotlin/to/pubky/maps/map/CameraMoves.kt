package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraMoveReason
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.map.MapState
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.wrapLongitude
import to.pubky.maps.ui.Motion
import kotlin.math.abs
import kotlin.math.max

/** How far the camera goes to a place, from where the place is on the screen now. */
internal enum class CameraTrip {
    /** The place is in view: the camera eases there. */
    InView,

    /** Within three screens of the view's middle: it flies (zooms out, moves, zooms in) in 600 ms. */
    Near,

    /** Further: it flies in 1200 ms. */
    Far,
}

/** Within this many screens (of the view's width and height) of its middle a place is [CameraTrip.Near]. */
private const val NEAR_SCREENS = 3f

/**
 * The trip to a place at [target] on the screen (in dp from the map's top start; null when the
 * map cannot say yet) of a map of [view] size.
 */
internal fun cameraTrip(
    target: DpOffset?,
    view: DpSize?,
): CameraTrip {
    if (target == null || view == null || view.width.value <= 0f || view.height.value <= 0f) return CameraTrip.Near
    val x = target.x.value
    val y = target.y.value
    val width = view.width.value
    val height = view.height.value
    if (x in 0f..width && y in 0f..height) return CameraTrip.InView
    val screens = max(abs(x - width / 2) / width, abs(y - height / 2) / height)
    return if (screens <= NEAR_SCREENS) CameraTrip.Near else CameraTrip.Far
}

internal val CameraTrip.animation: CameraAnimation
    get() =
        when (this) {
            CameraTrip.InView -> Motion.cameraToPlace
            CameraTrip.Near -> Motion.cameraFly(far = false)
            CameraTrip.Far -> Motion.cameraFly(far = true)
        }

/**
 * The camera of the live map as [CameraMoves] moves it: a seam, so the rules of following can be
 * tested without MapLibre. [MapState] is the one the app uses ([asCameraMap]).
 */
internal interface CameraMap {
    /** Where [position] is on the screen, in dp from the map's top start; null while the map cannot say. */
    fun screenPoint(position: Position): DpOffset?

    val viewSize: DpSize?
    val zoom: Double

    /** Whether the user's fingers moved the camera last (the move now or the one before). */
    val movedByGesture: Boolean

    suspend fun animate(
        update: CameraUpdate,
        animation: CameraAnimation,
    )

    suspend fun animateToBounds(
        bounds: BoundingBox,
        fit: CameraFit,
        animation: CameraAnimation,
    )
}

internal fun MapState.asCameraMap(): CameraMap =
    object : CameraMap {
        override fun screenPoint(position: Position): DpOffset? = screenLocationFromPosition(position)

        override val viewSize: DpSize? get() = viewport?.size
        override val zoom: Double get() = cameraPosition.zoom
        override val movedByGesture: Boolean get() = cameraMoveReason == CameraMoveReason.Gesture

        override suspend fun animate(
            update: CameraUpdate,
            animation: CameraAnimation,
        ) = animateCamera(update, animation)

        override suspend fun animateToBounds(
            bounds: BoundingBox,
            fit: CameraFit,
            animation: CameraAnimation,
        ) = animateCameraToBounds(bounds, fit, animation)
    }

/**
 * Every move the app makes with the camera, each with its animation ([Motion]): to a place (eased
 * when it is in view, else a fly), to a fit (results, a route, a track, an area), and the small
 * steps (a zoom button, a cluster, keeping a mark in view, north up). Android's "Remove animations"
 * makes each one a jump (the map scales its camera animations by the system's duration scale).
 *
 * My location's move starts [following]: each new fix of the user's position moves the map along
 * ([follow]) until the user moves the map ([onGesture]), or the app moves it anywhere else. A move
 * that a gesture or a newer move cut short ends as if it had arrived (maplibre-compose resumes the
 * move's caller when the camera stops, with no word on why), so My location's move starts following
 * only when nothing else took the camera during it.
 */
@Stable
class CameraMoves internal constructor(
    private val map: CameraMap,
) {
    /** The map follows the user's location (My location shows filled). */
    var following by mutableStateOf(false)
        private set

    /**
     * How many moves took the camera away from where My location's move goes: gestures, and the
     * app's moves to a place, a fit or a step, and guidance taking it. Not the zoom buttons, the
     * compass or a follow move, which keep the map on the user.
     */
    private var takeovers = 0

    /** To [center] (at [zoom], or the zoom it has), eased or flown by how far it is ([cameraTrip]). */
    suspend fun toPlace(
        center: Position,
        zoom: Double? = null,
    ) {
        following = false
        takeovers++
        moveTo(center, zoom)
    }

    private suspend fun moveTo(
        center: Position,
        zoom: Double?,
    ) {
        val trip = cameraTrip(map.screenPoint(center), map.viewSize)
        map.animate(CameraUpdate(center = center, zoom = zoom), trip.animation)
    }

    /** [bounds] fitted into the map with [fit]'s padding. */
    suspend fun toFit(
        bounds: BoundingBox,
        fit: CameraFit,
    ) {
        following = false
        takeovers++
        map.animateToBounds(bounds, fit, Motion.cameraToFit)
    }

    /** A small step from where the camera is: a cluster opened, a mark kept in view, the end of guidance. */
    suspend fun step(update: CameraUpdate) {
        following = false
        takeovers++
        map.animate(update, Motion.cameraToPlace)
    }

    /** The zoom one step in or out, by the zoom buttons: around the middle, so the map still follows the user. */
    suspend fun zoomBy(levels: Double) = map.animate(CameraUpdate(zoom = map.zoom + levels), Motion.cameraToPlace)

    /** North up and flat, by the compass: around the middle, so the map still follows the user. */
    suspend fun northUp() = map.animate(CameraUpdate(bearing = 0.0, pitch = 0.0), Motion.cameraToPlace)

    /** My location: to the user's [position] at [zoom], then following it, unless a gesture or another move took the camera meanwhile. */
    suspend fun toUser(
        position: Position,
        zoom: Double,
    ) {
        following = false
        val mine = ++takeovers
        moveTo(position, zoom)
        if (takeovers == mine && !map.movedByGesture) following = true
    }

    /** The user's new [position] while [following]: the map moves along with it. */
    suspend fun follow(position: Position) {
        if (!following) return
        map.animate(CameraUpdate(center = position), Motion.cameraToPlace)
    }

    /** The user's fingers moved the map: it no longer follows. */
    fun onGesture() {
        takeovers++
        following = false
    }

    /** Guidance moves the camera itself, along the route: the map no longer follows for My location. */
    fun stopFollowing() {
        takeovers++
        following = false
    }
}

/** The camera moves of [map]; a move of the map by the user's fingers ends [CameraMoves.following]. */
@Composable
fun rememberCameraMoves(map: MapState): CameraMoves {
    val moves = remember(map) { CameraMoves(map.asCameraMap()) }
    LaunchedEffect(map) {
        snapshotFlow { map.cameraMoveReason }.collect { if (it == CameraMoveReason.Gesture) moves.onGesture() }
    }
    return moves
}

/**
 * The [BoundingBox] framing [points] along their shortest longitude arc (cutting the largest gap
 * around the globe so points across the antimeridian use an `east` past `180°` instead of spanning
 * the whole world). Returns null when [points] has no finite points.
 *
 * Adds [marginDegrees] on every side, or pads symmetrically up to [minSpanDegrees] when narrower,
 * and clamps both `south` and `north` to `[-maxLatDegrees, maxLatDegrees]`.
 */
internal fun fitBoundingBox(
    points: List<GeoPoint>,
    marginDegrees: Double = 0.0,
    minSpanDegrees: Double = 0.0,
    maxLatDegrees: Double = 90.0,
): BoundingBox? {
    val valid = points.filter { it.lat.isFinite() && it.lon.isFinite() }
    if (valid.isEmpty()) return null

    val rawSouth = valid.minOf { it.lat }
    val rawNorth = valid.maxOf { it.lat }
    val padLat = max(marginDegrees, ((minSpanDegrees - (rawNorth - rawSouth)) / 2).coerceAtLeast(0.0))
    val south = (rawSouth - padLat).coerceIn(-maxLatDegrees, maxLatDegrees)
    val north = (rawNorth + padLat).coerceIn(-maxLatDegrees, maxLatDegrees)

    val (west, east) = shortestLongitudeArc(valid)
    val rawSpan = (east - west).coerceIn(0.0, FULL_TURN_DEGREES)
    val padLon = max(marginDegrees, ((minSpanDegrees - rawSpan) / 2).coerceAtLeast(0.0))
    val finalWest: Double
    val finalEast: Double
    if (rawSpan + 2 * padLon >= FULL_TURN_DEGREES) {
        finalWest = -180.0
        finalEast = 180.0
    } else {
        finalWest = normalizeLongitude(west - padLon)
        finalEast = finalWest + rawSpan + 2 * padLon
    }
    return BoundingBox(west = finalWest, south = south, east = finalEast, north = north)
}

/**
 * Returns `(west, east)` along the shortest longitude arc enclosing [points], with `west` in
 * `[-180.0, 180.0)` and `east` possibly past `180.0` when the arc crosses the antimeridian.
 */
internal fun shortestLongitudeArc(points: List<GeoPoint>): Pair<Double, Double> {
    val lons = points.map { normalizeLongitude(it.lon) }.sorted()
    var west = lons.first()
    var east = lons.last()
    // Start with the gap across the antimeridian so equal gaps keep [-180, 180) without wrapping.
    var bestGap = (west + FULL_TURN_DEGREES) - east
    for (i in 0 until lons.lastIndex) {
        val gap = lons[i + 1] - lons[i]
        if (gap > bestGap + ANTIPODAL_TIE_EPS) {
            bestGap = gap
            west = lons[i + 1]
            east = lons[i] + FULL_TURN_DEGREES
        }
    }
    return west to east
}

/** Projects [lon] onto `[west, west + 360.0)` along the same antimeridian-aware arc. */
internal fun longitudeAlongArc(
    lon: Double,
    west: Double,
): Double {
    val normalized = normalizeLongitude(lon)
    return if (normalized < west) normalized + FULL_TURN_DEGREES else normalized
}

private fun normalizeLongitude(lon: Double): Double = if (lon >= -180.0 && lon < 180.0) lon else wrapLongitude(lon)

private const val FULL_TURN_DEGREES = 360.0
private const val ANTIPODAL_TIE_EPS = 1e-12
