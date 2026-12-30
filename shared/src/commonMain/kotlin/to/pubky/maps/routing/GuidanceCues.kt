package to.pubky.maps.routing

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.Flow

/** A moment of guidance the phone marks with a short vibration. */
enum class GuidanceCue {
    /** At a turn itself: a few seconds before the point where the user turns, keeps, merges or gets off. */
    Turn,

    /** At a stop of the route and at the end of it. */
    Arrival,
}

/** Gives the [GuidanceCue]s as short vibrations, as the phone's own vibration setting allows. */
interface GuidanceVibrator {
    fun vibrate(cue: GuidanceCue)
}

/**
 * The phone's vibrator while this is composed; null on a phone that has none, and where the platform
 * gives guidance no vibration.
 */
@Composable
internal expect fun rememberGuidanceVibrator(): GuidanceVibrator?

/**
 * When guidance vibrates, voice or no voice: once at each turn ([GuidanceCue.Turn]: within
 * [turnCueDistance] of a step that changes the way, not a straight one), once at a stop of the route
 * and once on arrival ([GuidanceCue.Arrival]); on a transit trip as the user should get off and on
 * arrival. Each is felt once per route: a new route (found again from where the user is) starts over,
 * and a turn the user is already past when it is first seen is not felt late. Off the route there is
 * none. [next] is given every new state of the guidance and answers the cue of now, or null.
 */
class GuidanceCues {
    private var route: Route? = null
    private val felt = HashSet<Int>()
    private val estimatedFelt = HashSet<Int>()
    private var arrived = false
    private var transitTripId: String? = null
    private val feltTransit = HashSet<String>()

    fun next(directions: Directions): GuidanceCue? {
        if (!directions.guiding) {
            reset(null)
            return null
        }
        val status = directions.status
        if (status is RouteStatus.TransitFound) return nextTransit(status, directions.transitProgress)
        val found = status as? RouteStatus.Found ?: return null
        val progress = directions.progress ?: return null
        if (found.route !== route) reset(found.route)
        if (progress.offRoute) return null
        val steps = found.route.steps
        if (!directions.positionEstimated && estimatedFelt.isNotEmpty()) {
            val curN = progress.nextStep ?: steps.size
            val curDist = progress.toNextStep
            val curCueDist = turnCueDistance(directions.mode, steps.getOrNull(curN - 1))
            val it = estimatedFelt.iterator()
            while (it.hasNext()) {
                val k = it.next()
                if (k > curN || (k == curN && curDist > curCueDist)) {
                    felt.remove(k)
                }
                it.remove()
            }
        }
        if (progress.arrived) {
            if (directions.positionEstimated || arrived) return null
            arrived = true
            return GuidanceCue.Arrival
        }
        val n = progress.nextStep ?: return null
        val step = steps.getOrNull(n) ?: return null
        if (progress.toNextStep > turnCueDistance(directions.mode, steps.getOrNull(n - 1))) return null
        val intermediateStop = intermediateStopForStep(directions, found.route, n)
        if (directions.positionEstimated && (step.turn == Turn.Arrive || intermediateStop != null)) return null
        if (!felt.add(n)) return null
        if (directions.positionEstimated) estimatedFelt += n
        return when {
            intermediateStop != null -> GuidanceCue.Arrival

            // The end has its own cue on arrival; a straight step is no turn.
            step.turn in QUIET_STEPS -> null

            else -> GuidanceCue.Turn
        }
    }

    /** Guidance ended: the next one starts over. */
    fun forget() = reset(null)

    private fun nextTransit(
        found: RouteStatus.TransitFound,
        progress: TransitProgress?,
    ): GuidanceCue? {
        val trip = found.selectedTrip ?: return null
        if (trip.id != transitTripId) {
            transitTripId = trip.id
            feltTransit.clear()
        }
        val prog = progress ?: return null
        val (key, cue) =
            when (prog.kind) {
                TransitStepKind.GetOffNow -> "getOffNow:${prog.legIndex}" to GuidanceCue.Turn
                TransitStepKind.Arrived -> "arrived" to GuidanceCue.Arrival
                else -> return null
            }
        return cue.takeIf { feltTransit.add(key) }
    }

    private fun reset(route: Route?) {
        this.route = route
        felt.clear()
        estimatedFelt.clear()
        arrived = false
        transitTripId = null
        feltTransit.clear()
    }
}

private val QUIET_STEPS = setOf(Turn.Depart, Turn.Straight, Turn.Arrive)

/**
 * Gives the cues ([cues]) of each state of [directions] to the vibrator of the moment ([vibrator]; null
 * on a phone without one, where the cues are still worked out so a later one is not felt late).
 * Guidance ending forgets them.
 */
suspend fun vibrateGuidance(
    directions: Flow<Directions?>,
    cues: GuidanceCues,
    vibrator: () -> GuidanceVibrator?,
) {
    directions.collect { d ->
        if (d == null || !d.guiding) {
            cues.forget()
            return@collect
        }
        val cue = cues.next(d) ?: return@collect
        vibrator()?.vibrate(cue)
    }
}

/**
 * How close to a step its vibration comes, by [mode] and at the pace of the stretch to it ([leading],
 * the step before): about 2 seconds before it, so the user feels it at the turn, not one street
 * early, and at least a few metres, as a position fix comes about once a second: by car at 50 km/h
 * fixes are 14 m apart, so 30 m always holds one.
 */
internal fun turnCueDistance(
    mode: TravelMode,
    leading: RouteStep?,
): Double {
    val speed = leading?.takeIf { it.seconds > 0 }?.let { it.meters / it.seconds } ?: 0.0
    val atLeast =
        when (mode) {
            TravelMode.Car -> 30.0
            TravelMode.Bike -> 15.0
            TravelMode.Walk, TravelMode.Transit -> 10.0
        }
    return maxOf(atLeast, speed * 2)
}
