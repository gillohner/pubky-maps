package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import org.maplibre.compose.camera.CameraPosition
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.metersBetween
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.time.Duration.Companion.seconds

/** A finger that moves the map's middle less than this only touched it (a phone in a holder). */
private const val TOUCH_SLACK_DP = 48.0
private const val TOUCH_SLACK_ZOOM = 0.4
private const val TOUCH_SLACK_DEGREES = 15.0

/** Not moved for this long, the map goes back to a user who moves on. */
internal val RETURN_AFTER = 10.seconds

/** Moved on: this far from where they were when the map was last touched, more than a standing phone's position jumps. */
internal const val MOVED_ON_METERS = 25.0

/** A light touch that rests on the map keeps the positions off it for this long. */
private val HELD_AT_MOST = 3.seconds

/** Metres per dp at the equator at zoom 0 (MapLibre's 512 dp world). */
private const val WORLD_METERS_PER_DP = 78_271.517

/** What the map says of its camera: where it is, whether a gesture moved it last, and whether it moves now. */
data class GuidedCamera(
    val center: GeoPoint,
    val zoom: Double,
    val bearing: Double,
    val byGesture: Boolean,
    val moving: Boolean,
) {
    constructor(
        position: CameraPosition,
        byGesture: Boolean,
        moving: Boolean,
    ) : this(
        center = GeoPoint(position.center.latitude, position.center.longitude),
        zoom = position.zoom,
        bearing = position.bearing,
        byGesture = byGesture,
        moving = moving,
    )
}

/**
 * Whether the map follows the user while a route guides them ([following]). A touch that hardly moves
 * the map only pauses it ([held]); a pan, a pinch or a turn ends it, until **Re-centre** or, once
 * the user has not moved the map for [RETURN_AFTER] and has moved on themselves, by itself ([returnToUser]).
 */
@Stable
internal class GuidanceFollow {
    var following by mutableStateOf(true)
        private set

    /** A gesture moves the map now: no position moves it meanwhile, which would take it out of the user's fingers. */
    var held by mutableStateOf(false)
        private set

    private var touches by mutableIntStateOf(0)

    /**
     * The camera as the app's last move left it. Null until the app moves it after Start or Re-centre: a pan
     * from before, whose momentum may still run, does not count.
     */
    private var untouched: GuidedCamera? = null

    /** Follows the user from now on: a route starts guiding, or Re-centre. */
    fun recentre() {
        untouched = null
        held = false
        following = true
    }

    fun onCamera(camera: GuidedCamera) {
        if (!camera.byGesture) {
            untouched = camera
            held = false
            return
        }
        val from = untouched ?: return
        touches++
        held = camera.moving
        if (movedAway(from, camera)) following = false
    }

    /** A light touch that only rests on the map no longer pauses it; a finger that moved it away keeps it. */
    fun letGo() {
        if (following) held = false
    }

    /** Waits for [RETURN_AFTER] after the last gesture and for the user to move on, and then follows them again. */
    suspend fun returnToUser(positions: Flow<GeoPoint>) {
        snapshotFlow { touches to held }.collectLatest { (_, held) ->
            if (held) return@collectLatest
            val touchedAt = positions.first()
            delay(RETURN_AFTER)
            positions.first { metersBetween(touchedAt, it) >= MOVED_ON_METERS }
            recentre()
        }
    }
}

private fun movedAway(
    from: GuidedCamera,
    to: GuidedCamera,
): Boolean {
    val turned = abs(to.bearing - from.bearing) % 360.0
    val metersPerDp = WORLD_METERS_PER_DP * cos(from.center.lat * PI / 180) / 2.0.pow(from.zoom)
    val moved = metersBetween(from.center, to.center)
    return moved >= TOUCH_SLACK_DP * metersPerDp ||
        abs(to.zoom - from.zoom) >= TOUCH_SLACK_ZOOM ||
        minOf(turned, 360.0 - turned) >= TOUCH_SLACK_DEGREES
}

/**
 * The [GuidanceFollow] of the live map while [guiding]: reads camera updates via [readCamera]
 * (restarted when [guiding] or [cameraKey] changes), and takes the map back to the user's
 * [positions] by itself, but not while [busy] (a panel or a place's card is open).
 */
@Composable
internal fun rememberGuidanceFollow(
    guiding: Boolean,
    cameraKey: Any?,
    readCamera: () -> GuidedCamera,
    positions: Flow<GeoPoint>,
    busy: Boolean,
): GuidanceFollow {
    val follow = remember { GuidanceFollow() }
    val currentReadCamera by rememberUpdatedState(readCamera)
    LaunchedEffect(guiding, cameraKey) {
        if (!guiding) return@LaunchedEffect
        follow.recentre()
        snapshotFlow { currentReadCamera() }.collectLatest {
            follow.onCamera(it)
            if (follow.held) {
                delay(HELD_AT_MOST)
                follow.letGo()
            }
        }
    }
    LaunchedEffect(guiding, follow.following, busy) {
        if (guiding && !follow.following && !busy) follow.returnToUser(positions)
    }
    return follow
}
