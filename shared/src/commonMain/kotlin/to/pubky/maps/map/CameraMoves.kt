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
 * Every move the app makes with the camera, each with its animation ([Motion]): to a place (eased
 * when it is in view, else a fly), to a fit (results, a route, a track, an area), and the small
 * steps (a zoom button, a cluster, keeping a mark in view, north up). Android's "Remove animations"
 * makes each one a jump (the map scales its camera animations by the system's duration scale).
 *
 * My location's move starts [following]: each new fix of the user's position moves the map along
 * ([follow]) until the user moves the map, or the app moves it anywhere else.
 */
@Stable
class CameraMoves internal constructor(
    private val map: MapState,
) {
    /** The map follows the user's location (My location shows filled). */
    var following by mutableStateOf(false)
        private set

    /** To [center] (at [zoom], or the zoom it has), eased or flown by how far it is ([cameraTrip]). */
    suspend fun toPlace(
        center: Position,
        zoom: Double? = null,
    ) {
        following = false
        val trip = cameraTrip(map.screenLocationFromPosition(center), map.viewport?.size)
        map.animateCamera(CameraUpdate(center = center, zoom = zoom), trip.animation)
    }

    /** [bounds] fitted into the map with [fit]'s padding. */
    suspend fun toFit(
        bounds: BoundingBox,
        fit: CameraFit,
    ) {
        following = false
        map.animateCameraToBounds(bounds, fit, Motion.cameraToFit)
    }

    /** A small step from where the camera is: a cluster opened, a mark kept in view, the end of guidance. */
    suspend fun step(update: CameraUpdate) {
        following = false
        map.animateCamera(update, Motion.cameraToPlace)
    }

    /** The zoom one step in or out, by the zoom buttons: around the middle, so the map still follows the user. */
    suspend fun zoomBy(levels: Double) = map.animateCamera(CameraUpdate(zoom = map.cameraPosition.zoom + levels), Motion.cameraToPlace)

    /** North up and flat, by the compass: around the middle, so the map still follows the user. */
    suspend fun northUp() = map.animateCamera(CameraUpdate(bearing = 0.0, pitch = 0.0), Motion.cameraToPlace)

    /** My location: to the user's [position] at [zoom], then following it. */
    suspend fun toUser(
        position: Position,
        zoom: Double,
    ) {
        toPlace(position, zoom)
        following = true
    }

    /** The user's new [position] while [following]: the map moves along with it. */
    suspend fun follow(position: Position) {
        if (!following) return
        map.animateCamera(CameraUpdate(center = position), Motion.cameraToPlace)
    }

    /** Guidance moves the camera itself, along the route: the map no longer follows for My location. */
    fun stopFollowing() {
        following = false
    }
}

/** The camera moves of [map]; a move of the map by the user's fingers ends [CameraMoves.following]. */
@Composable
fun rememberCameraMoves(map: MapState): CameraMoves {
    val moves = remember(map) { CameraMoves(map) }
    LaunchedEffect(map) {
        snapshotFlow { map.cameraMoveReason }.collect { if (it == CameraMoveReason.Gesture) moves.stopFollowing() }
    }
    return moves
}
