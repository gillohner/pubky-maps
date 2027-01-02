package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.geoUri
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.MeasuredFix
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.write.WriteTarget
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

/** Where an in-drive hazard report is published, or why it cannot be published now. */
internal sealed interface HazardSpot {
    /** At the measured [point]; [heading] only while the user drives along the route. */
    data class At(
        val point: GeoPoint,
        val heading: Int?,
    ) : HazardSpot

    /** No fresh, precise, measured position: [reason] says why, in the report card. */
    data class Unavailable(
        val reason: String,
    ) : HazardSpot
}

/** A fix older than this is not where the user is: the phone gives one every second while driving. */
internal val HAZARD_FIX_MAX_AGE = 10.seconds

/** A fix wider than this could put the hazard on the wrong road, about a street's width and a GPS fix's error. */
internal const val HAZARD_FIX_MAX_ACCURACY_METERS = 50.0

internal const val HAZARD_NO_LOCATION = "Location is off, so the app can't tell where the hazard is."
internal const val HAZARD_APPROXIMATE = "Only your approximate location is allowed. A hazard report needs your precise location."
internal const val HAZARD_ESTIMATED = "Your position is estimated right now. Report the hazard once GPS finds you again."
internal const val HAZARD_NO_FRESH_FIX = "No fresh GPS position yet. Try again once GPS finds you."
internal const val HAZARD_IMPRECISE = "Your GPS position isn't precise enough yet. Try again in a moment."

/**
 * Where a hazard reported now in guidance [open] goes: the last [fix] the phone measured, only
 * while it is fresh and precise and the position is not estimated (a tunnel, a short gap, waiting
 * at a tunnel's end) or in [trouble]. A wrong public spot is worse than none. The heading is the
 * route's way ahead, sent only while the user is on the route: off it, that is the route left behind.
 */
internal fun hazardSpot(
    open: Directions,
    trouble: PositionTrouble?,
    fix: MeasuredFix?,
): HazardSpot {
    val estimated = open.positionEstimated || open.tunnelEstimated || open.estimatingOutside || trouble == PositionTrouble.TunnelEstimated
    val accuracy = fix?.accuracyMeters
    return when {
        trouble == PositionTrouble.AccessOff || trouble == PositionTrouble.LocationOff -> {
            HazardSpot.Unavailable(HAZARD_NO_LOCATION)
        }

        trouble == PositionTrouble.Approximate -> {
            HazardSpot.Unavailable(HAZARD_APPROXIMATE)
        }

        estimated -> {
            HazardSpot.Unavailable(HAZARD_ESTIMATED)
        }

        open.waitingAtTunnelEnd || trouble == PositionTrouble.NoSignal || fix == null || fix.age > HAZARD_FIX_MAX_AGE -> {
            HazardSpot.Unavailable(HAZARD_NO_FRESH_FIX)
        }

        accuracy == null || !(accuracy.isFinite() && accuracy <= HAZARD_FIX_MAX_ACCURACY_METERS) -> {
            HazardSpot.Unavailable(HAZARD_IMPRECISE)
        }

        else -> {
            val heading =
                open.progress
                    ?.takeIf { !it.offRoute && !open.rerouting && open.position == fix.point }
                    ?.ahead
                    ?.takeIf { it.isFinite() }
                    ?.let { ((it.roundToInt() % 360) + 360) % 360 }
            HazardSpot.At(fix.point, heading)
        }
    }
}

/** Whether a hazard report can be posted now: signed in ([viewer]) and the sign-in allows typed posts. */
internal fun canPostHazard(
    viewer: String?,
    grant: TypedPostsGrant,
): Boolean = viewer != null && grant != TypedPostsGrant.NotAllowed

/**
 * Whether guidance offers **Report hazard**: typed posts on, a road route not yet arrived, and only
 * where a post can go out ([canPost], [canPostHazard]); a button that can only say no is not shown.
 */
internal fun offersHazardReport(
    typedPosts: Boolean,
    transit: Boolean,
    arrived: Boolean,
    canPost: Boolean,
): Boolean = typedPosts && !transit && !arrived && canPost

/** What a hazard report at [point] is about: a point page, named by the app, never by its raw `geo:` link. */
internal fun hazardReportTarget(point: GeoPoint): WriteTarget = WriteTarget(geoUri(point), null, point, pointPage = true)
