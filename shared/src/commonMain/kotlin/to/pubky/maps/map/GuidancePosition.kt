package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.maplibre.compose.location.LocationAccuracyAuthorization
import org.maplibre.compose.location.LocationPermission
import org.maplibre.compose.location.LocationRequest
import org.maplibre.compose.location.LocationTrackingStatus
import org.maplibre.compose.location.rememberDefaultLocationProvider
import org.maplibre.compose.location.rememberLocationState
import org.maplibre.spatialk.units.extensions.meters
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.TravelMode
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Why the map cannot follow the user while a route guides them: no position comes, or none good enough. */
enum class PositionTrouble {
    /** Only the approximate location is allowed: Android gives a place about 2 km wide, every 10 minutes. */
    Approximate,

    /** Location access was taken away. */
    AccessOff,

    /** The phone's location is off. */
    LocationOff,

    /** In a tunnel without GPS: position, progress, and turns are dead-reckoned along the route. */
    TunnelEstimated,

    /** Allowed and on, and still no position for [NO_SIGNAL_AFTER]: a tunnel exit wait, a garage, or a phone searching for satellites. */
    NoSignal,
}

/** Without a position for this long, guidance says so. The phone gives one every second, also to a user who stands still. */
internal val NO_SIGNAL_AFTER = 15.seconds

/** Every position, also of a user who stands still: the map's own request leaves out those within a metre. */
private val EveryPosition = LocationRequest { minimumDistance = 0.meters }

/** What is wrong with the user's position, [quietFor] after the last one came; null while nothing is. */
internal fun positionTrouble(
    permission: LocationPermission,
    unavailable: Boolean,
    quietFor: Duration,
    tunnelEstimated: Boolean = false,
    waitingAtTunnelEnd: Boolean = false,
    estimatingOutside: Boolean = false,
): PositionTrouble? =
    when {
        permission is LocationPermission.NotGranted -> PositionTrouble.AccessOff
        unavailable -> PositionTrouble.LocationOff
        (permission as? LocationPermission.Granted)?.accuracy == LocationAccuracyAuthorization.Approximate -> PositionTrouble.Approximate
        tunnelEstimated -> PositionTrouble.TunnelEstimated
        estimatingOutside -> null
        waitingAtTunnelEnd -> if (quietFor >= NO_SIGNAL_AFTER) PositionTrouble.NoSignal else null
        quietFor >= NO_SIGNAL_AFTER -> PositionTrouble.NoSignal
        else -> null
    }

/**
 * Position trouble for active guidance [open]: a trip by public transport goes by the timetable,
 * who has arrived needs no position, and tunnel/gap estimates are forwarded to [rememberPositionTrouble].
 */
@Composable
internal fun rememberGuidancePositionTrouble(open: Directions): PositionTrouble? =
    if (open.mode == TravelMode.Transit || open.progress?.arrived == true) {
        null
    } else {
        rememberPositionTrouble(
            tunnelEstimated = open.tunnelEstimated,
            waitingAtTunnelEnd = open.waitingAtTunnelEnd,
            estimatingOutside = open.estimatingOutside,
            signalQuietFor = open.signalQuietFor,
        )
    }

/** What keeps the map from following the user now, for a route that guides them; composed only while one does. */
@Composable
internal fun rememberPositionTrouble(
    tunnelEstimated: Boolean = false,
    waitingAtTunnelEnd: Boolean = false,
    estimatingOutside: Boolean = false,
    signalQuietFor: Duration = Duration.ZERO,
): PositionTrouble? {
    val fixes = rememberLocationState(provider = rememberDefaultLocationProvider(), request = EveryPosition)
    var trouble by remember { mutableStateOf<PositionTrouble?>(null) }
    val currentTunnel by rememberUpdatedState(tunnelEstimated)
    val currentWaiting by rememberUpdatedState(waitingAtTunnelEnd)
    val currentOutside by rememberUpdatedState(estimatingOutside)
    val currentQuiet by rememberUpdatedState(signalQuietFor)
    var sinceMark by remember { mutableStateOf<TimeMark?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    fun currentTrouble(): PositionTrouble? {
        val unavailable = fixes.status is LocationTrackingStatus.Unavailable
        val lastFix = fixes.lastLocationMeasurementMark?.elapsedNow() ?: Duration.INFINITE
        val sinceElapsed = sinceMark?.elapsedNow() ?: Duration.ZERO
        val boundedLastFix = minOf(sinceElapsed, lastFix)
        val quiet =
            if (currentTunnel || currentWaiting || currentOutside) {
                maxOf(boundedLastFix, currentQuiet)
            } else {
                boundedLastFix
            }
        return positionTrouble(
            permission = fixes.permission,
            unavailable = unavailable,
            quietFor = quiet,
            tunnelEstimated = currentTunnel,
            waitingAtTunnelEnd = currentWaiting,
            estimatingOutside = currentOutside,
        )
    }

    LaunchedEffect(tunnelEstimated, waitingAtTunnelEnd, estimatingOutside, signalQuietFor) {
        trouble = currentTrouble()
    }

    LaunchedEffect(fixes, lifecycle) {
        // No position comes while the app is not on the screen: the wait starts again on return.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            sinceMark = TimeSource.Monotonic.markNow()
            while (true) {
                val unavailable = fixes.status is LocationTrackingStatus.Unavailable
                trouble = currentTrouble()
                // Unavailable stays until a position comes, also with location on again: asked anew, it says what holds now.
                if (unavailable) fixes.retry()
                delay(1.seconds)
            }
        }
    }
    return trouble
}
