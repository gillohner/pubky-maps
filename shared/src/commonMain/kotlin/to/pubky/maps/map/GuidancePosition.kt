package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Why the map cannot follow the user while a route guides them: no position comes, or none good enough. */
enum class PositionTrouble {
    /** Only the approximate location is allowed: Android gives a place about 2 km wide, every 10 minutes. */
    Approximate,

    /** Location access was taken away. */
    AccessOff,

    /** The phone's location is off. */
    LocationOff,

    /** Allowed and on, and still no position for [NO_SIGNAL_AFTER]: a tunnel, a garage, or a phone that has not found the satellites yet. */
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
): PositionTrouble? =
    when {
        permission is LocationPermission.NotGranted -> PositionTrouble.AccessOff
        unavailable -> PositionTrouble.LocationOff
        (permission as? LocationPermission.Granted)?.accuracy == LocationAccuracyAuthorization.Approximate -> PositionTrouble.Approximate
        quietFor >= NO_SIGNAL_AFTER -> PositionTrouble.NoSignal
        else -> null
    }

/** What keeps the map from following the user now, for a route that guides them; composed only while one does. */
@Composable
internal fun rememberPositionTrouble(): PositionTrouble? {
    val fixes = rememberLocationState(provider = rememberDefaultLocationProvider(), request = EveryPosition)
    var trouble by remember { mutableStateOf<PositionTrouble?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(fixes, lifecycle) {
        // No position comes while the app is not on the screen: the wait starts again on return.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val since = TimeSource.Monotonic.markNow()
            while (true) {
                val unavailable = fixes.status is LocationTrackingStatus.Unavailable
                val lastFix = fixes.lastLocationMeasurementMark?.elapsedNow() ?: Duration.INFINITE
                trouble =
                    positionTrouble(
                        permission = fixes.permission,
                        unavailable = unavailable,
                        quietFor = minOf(since.elapsedNow(), lastFix),
                    )
                // Unavailable stays until a position comes, also with location on again: asked anew, it says what holds now.
                if (unavailable) fixes.retry()
                delay(1.seconds)
            }
        }
    }
    return trouble
}
