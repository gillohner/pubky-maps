package to.pubky.maps.routing

import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.TimeZone
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.map.arrivalText
import to.pubky.maps.map.destinationPoint
import to.pubky.maps.map.guidanceArrival
import to.pubky.maps.map.routeArrivalZone
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.factsLine
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Platform background guidance runner (on Android, a foreground location service with an ongoing
 * notification and background speech engine). Null on platforms or tests that guide only while on
 * screen.
 */
interface GuidanceBackground {
    /** Whether the background service is actively collecting location updates for guidance. */
    val locationActive: StateFlow<Boolean>

    /** Whether the background service currently owns speech output for this guidance session. */
    val speechOwned: StateFlow<Boolean>

    /**
     * Whether the background speech engine can speak English (`true`), cannot (`false`), or is
     * starting (`null`); null while no background speaker owns speech output.
     */
    val speakerAvailable: StateFlow<Boolean?>

    /**
     * Runs any foreground preparation needed before starting guidance (for example, requesting
     * notification permission on the first Start), then invokes [onReady] whether granted or not.
     */
    fun prepareStart(onReady: () -> Unit)
}

/**
 * What the ongoing guidance notification shows while navigating: [title] with the next turn and
 * its distance (or alert/status), and [body] with the arrival time and remaining distance/time.
 */
data class GuidanceNotificationContent(
    val title: String,
    val body: String,
)

/** Whether this guidance has reached its destination ([RouteProgress.arrived] or [TransitStepKind.Arrived]). */
val Directions.hasArrived: Boolean
    get() =
        when (status) {
            is RouteStatus.Found -> progress?.arrived == true
            is RouteStatus.TransitFound -> transitProgress?.kind == TransitStepKind.Arrived
            else -> false
        }

/** Name of the guided target for notifications and spoken fallback when no UI page is mounted. */
fun Directions.resolvedPlaceName(): String =
    placeName?.takeIf { it.isNotBlank() } ?: if (reversed) (from?.name ?: "your location") else "the place"

/** Formats the arrival clock string (`"14:32"`) for a followed public transport trip, or null if unknown. */
internal fun transitGuidanceArrivalText(directions: Directions): String? {
    val found = directions.status as? RouteStatus.TransitFound ?: return null
    val trip = found.selectedTrip
    val zone =
        resolveTransitZone(
            trip
                ?.legs
                ?.lastOrNull()
                ?.to
                ?.timeZoneId ?: trip?.timeZoneId,
        )
    val at =
        if (directions.transitProgress?.kind == TransitStepKind.Arrived) {
            directions.arrivedAt ?: directions.transitProgress.expectedArrival
        } else {
            directions.transitProgress?.expectedArrival ?: trip?.endTime
        }
    return at?.let { arrivalText(it, zone) }
}

/**
 * Builds the quiet ongoing notification text for active [directions], or null when not guiding.
 * Reuses [guidanceText] and [guidanceBarText] so notification copy stays aligned with the on-screen
 * banner, arrival time, and distance unit.
 */
fun guidanceNotificationContent(
    directions: Directions,
    placeName: String = directions.resolvedPlaceName(),
    now: Instant = Clock.System.now(),
    unit: DistanceUnit = DistanceUnit.Kilometres,
    phoneZone: TimeZone = TimeZone.currentSystemDefault(),
): GuidanceNotificationContent? {
    if (!directions.guiding) return null
    val gt = guidanceText(directions, placeName, now, unit)
    val arrival =
        if (directions.status is RouteStatus.TransitFound) {
            transitGuidanceArrivalText(directions)
        } else {
            guidanceArrival(directions, now)?.let { arrivalText(it, routeArrivalZone(directions.destinationPoint(), phoneZone)) }
        }
    val (barPrimary, barSecondary) = guidanceBarText(directions, arrival, unit)
    val title =
        if (gt.titleIsDistance && gt.detail != null) {
            factsLine(gt.title, gt.detail)
        } else {
            gt.title
        }
    val bodyParts =
        if (gt.titleIsDistance && gt.detail != null) {
            listOfNotNull(barSecondary, barPrimary)
        } else {
            listOfNotNull(gt.detail, barSecondary, barPrimary)
        }.distinct()
    val body = bodyParts.joinToString(FACT_SEPARATOR).ifEmpty { placeName }
    return GuidanceNotificationContent(title = title, body = body)
}
