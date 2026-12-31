package to.pubky.maps.routing

import kotlinx.coroutines.flow.Flow
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.spokenDistanceIn

/**
 * What a route guiding the user says aloud, and when, as Google Maps', CoMaps' and OsmAnd's voice:
 * at the start the first step ("Drive north."); before each step a warning with its distance ("In 500
 * meters, turn right onto Museumstrasse.") and the step itself just before it ("Turn right onto
 * Museumstrasse. Then Bear right onto Bahnhofquai."); after a step followed by a long stretch, how
 * long it is ("Continue for 2 kilometers."); once on arrival; once each time the user goes off the
 * route. The sentences are the routing server's ([SpokenStep]). Each is said once per route: a new
 * route (found again from where the user is) starts over; a step the server wrote no spoken sentence
 * for is said with its written one. [next] is given every new state of the guidance and answers what
 * to say now, or null; sentences due one after the other are said in turn (the start and a first
 * turn's warning).
 */
class VoicePrompts {
    private var route: Route? = null
    private val said = HashSet<Pair<Int, Prompt>>()
    private val estimatedSaid = HashSet<Pair<Int, Prompt>>()
    private val warnedCameras = HashSet<String>()
    private val estimatedWarnedCameras = HashSet<String>()
    private var lastNext: Int? = null
    private var started = false
    private var off = false
    private var arrived = false
    private var lastAnnouncementId: Int? = null

    private var transitItineraryId: String? = null
    private val saidTransit = HashSet<String>()

    private enum class Prompt { Warning, Before }

    fun next(
        directions: Directions,
        unit: DistanceUnit = DistanceUnit.Kilometres,
    ): String? {
        if (!directions.guiding) {
            reset(null)
            return null
        }
        if (directions.status is RouteStatus.TransitFound) {
            return nextTransit(directions.status, directions.transitProgress)
        }
        val notice = directions.announcement
        if (notice != null && notice.id != lastAnnouncementId) {
            lastAnnouncementId = notice.id
            val foundRoute = (directions.status as? RouteStatus.Found)?.route
            if (foundRoute != null && foundRoute !== route) reset(foundRoute)
            return notice.text
        }
        val found = directions.status as? RouteStatus.Found ?: return null
        val progress = directions.progress ?: return null
        if (found.route !== route) reset(found.route)
        val steps = found.route.steps
        if (progress.offRoute) {
            if (off) return null
            off = true
            return "You're off the route."
        }
        // Back on it only well inside the line's limit: a position wobbling around it is not said again and again.
        if (progress.offBy <= BACK_ON_ROUTE_METERS) off = false
        if (!directions.positionEstimated && estimatedSaid.isNotEmpty()) {
            val curN = progress.nextStep ?: steps.size
            val curDist = progress.toNextStep
            val (curWarnAt, curSayAt) =
                steps.getOrNull(curN)?.let { promptDistances(directions.mode, steps.getOrNull(curN - 1)) } ?: (0.0 to 0.0)
            val it = estimatedSaid.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                val (k, kind) = entry
                val isAheadAgain =
                    when {
                        k > curN -> true
                        k < curN -> false
                        kind == Prompt.Warning -> curDist > curWarnAt
                        else -> curDist > curSayAt
                    }
                if (isAheadAgain) said.remove(entry)
                it.remove()
            }
        }
        if (!directions.positionEstimated && estimatedWarnedCameras.isNotEmpty()) {
            val activeKey = directions.cameraWarning?.key
            val it = estimatedWarnedCameras.iterator()
            while (it.hasNext()) {
                val camKey = it.next()
                if (camKey != activeKey &&
                    isCameraWarningAhead(camKey, found.route, directions.cameras, progress.along, directions.routeTunnels)
                ) {
                    warnedCameras.remove(camKey)
                }
                it.remove()
            }
        }
        if (progress.arrived) {
            if (directions.positionEstimated || arrived) return null
            arrived = true
            val arrive = steps.lastOrNull()?.takeIf { it.turn == Turn.Arrive }
            val saidBefore = (steps.size - 1 to Prompt.Before) in said
            return if (saidBefore) null else arrive?.spoken?.before ?: arrive?.instruction ?: "You have arrived."
        }
        nextStepPrompt(directions, found, progress, unit)?.let { return it }
        val cameraWarning = directions.cameraWarning
        if (cameraWarning != null &&
            !isTurnPromptDueSoon(directions, found, progress) &&
            warnedCameras.add(cameraWarning.key)
        ) {
            if (directions.positionEstimated) estimatedWarnedCameras += cameraWarning.key
            return spokenCameraWarning(cameraWarning)
        }
        return null
    }

    private fun isTurnPromptDueSoon(
        directions: Directions,
        found: RouteStatus.Found,
        progress: RouteProgress,
    ): Boolean {
        val steps = found.route.steps
        val n = progress.nextStep ?: return false
        val step = steps.getOrNull(n) ?: return false
        val intermediateStop = intermediateStopForStep(directions, found.route, n)
        val leading = steps.getOrNull(n - 1)
        val leadingSpeed = leading?.takeIf { it.seconds > 0.0 && it.meters > 0.0 }?.let { it.meters / it.seconds } ?: 0.0
        val distance = progress.toNextStep
        if (!(directions.positionEstimated && (step.turn == Turn.Arrive || intermediateStop != null))) {
            val (warnAt, sayAt) = promptDistances(directions.mode, leading)
            val holdMeters = maxOf(leadingSpeed, MIN_CAMERA_HOLD_SPEED_MPS) * CAMERA_TURN_HOLD_SECONDS
            if ((n to Prompt.Before) !in said && distance - sayAt <= holdMeters) return true
            if ((n to Prompt.Warning) !in said &&
                warnAt > sayAt * WARNING_ROOM &&
                distance > sayAt * WARNING_ROOM &&
                distance - warnAt <= holdMeters
            ) {
                return true
            }
        }
        if ((n to Prompt.Before) in said && n + 1 < steps.size) {
            val nextStep = steps[n + 1]
            val nextIntermediateStop = intermediateStopForStep(directions, found.route, n + 1)
            if (!(directions.positionEstimated && (nextStep.turn == Turn.Arrive || nextIntermediateStop != null))) {
                val (nextWarnAt, nextSayAt) = promptDistances(directions.mode, step)
                val stepSpeed = step.takeIf { it.seconds > 0.0 && it.meters > 0.0 }?.let { it.meters / it.seconds } ?: 0.0
                val holdMeters = maxOf(leadingSpeed, stepSpeed, MIN_CAMERA_HOLD_SPEED_MPS) * CAMERA_TURN_HOLD_SECONDS
                if (((n + 1) to Prompt.Before) !in said &&
                    distance + maxOf(0.0, step.meters - nextSayAt) <= holdMeters
                ) {
                    return true
                }
                if (((n + 1) to Prompt.Warning) !in said &&
                    nextWarnAt > nextSayAt * WARNING_ROOM &&
                    step.meters > nextSayAt * WARNING_ROOM &&
                    distance + maxOf(0.0, step.meters - nextWarnAt) <= holdMeters
                ) {
                    return true
                }
            }
        }
        return false
    }

    private fun nextStepPrompt(
        directions: Directions,
        found: RouteStatus.Found,
        progress: RouteProgress,
        unit: DistanceUnit,
    ): String? {
        val steps = found.route.steps
        val n = progress.nextStep ?: return null
        val step = steps.getOrNull(n) ?: return null
        val intermediateStop = intermediateStopForStep(directions, found.route, n)
        val distance = progress.toNextStep
        val (warnAt, sayAt) = promptDistances(directions.mode, steps.getOrNull(n - 1))
        val passed = lastNext?.takeIf { it < n }
        lastNext = n
        if (!started) {
            started = true
            // A step that comes at once is said instead of the way to start.
            val depart = steps.getOrNull(n - 1)?.takeIf { it.turn == Turn.Depart }
            if (distance > sayAt && depart != null) return depart.spoken?.before ?: depart.instruction
        }
        val suppressArriveWhileEstimated = directions.positionEstimated && (step.turn == Turn.Arrive || intermediateStop != null)
        if (distance <= sayAt) {
            if (suppressArriveWhileEstimated) return null
            if ((n to Prompt.Before) in said) return null
            if (said.add(n to Prompt.Before) && directions.positionEstimated) {
                estimatedSaid += n to Prompt.Before
            }
            if (said.add(n to Prompt.Warning) && directions.positionEstimated) {
                estimatedSaid += n to Prompt.Warning
            }
            return intermediateStop?.let { stop ->
                if (distance < ARRIVED_METERS) "You have arrived at ${stop.name}." else "Arrive at ${stop.name}."
            }
                ?: step.spoken?.before
                ?: step.spoken?.alert
                ?: step.instruction
        }
        if (passed != null && distance > warnAt) return steps[n - 1].spoken?.after
        // Not just before the step's own sentence, which would follow it at once.
        if (distance <= warnAt && distance > sayAt * WARNING_ROOM && (n to Prompt.Warning) !in said) {
            if (suppressArriveWhileEstimated) return null
            if (said.add(n to Prompt.Warning) && directions.positionEstimated) {
                estimatedSaid += n to Prompt.Warning
            }
            val alert = intermediateStop?.let { "Arrive at ${it.name}." } ?: step.spoken?.alert ?: step.instruction
            return "In ${spokenDistance(distance, unit)}, ${alert.replaceFirstChar { it.lowercase() }}"
        }
        return null
    }

    /** Guidance ended: the next one starts over. */
    fun forget() = reset(null)

    private fun nextTransit(
        found: RouteStatus.TransitFound,
        progress: TransitProgress?,
    ): String? {
        val trip = found.selectedTrip ?: return null
        if (trip.id != transitItineraryId) {
            transitItineraryId = trip.id
            saidTransit.clear()
        }
        val prog = progress ?: return null
        val leg = prog.leg
        val (key, sentence) =
            when (prog.kind) {
                TransitStepKind.GetOffNextStop -> {
                    val stopName = leg?.to?.name ?: return null
                    "getOffNext:${prog.legIndex}" to "Get off at the next stop, $stopName."
                }

                TransitStepKind.GetOffNow -> {
                    val stopName = leg?.to?.name ?: return null
                    "getOffNow:${prog.legIndex}" to "Get off at $stopName."
                }

                TransitStepKind.Board -> {
                    if (leg == null) return null
                    "board:${prog.legIndex}" to "Board ${leg.badgeLabel} at ${leg.from.name}."
                }

                TransitStepKind.Transfer -> {
                    if (leg == null) return null
                    "transfer:${prog.legIndex}" to "Change to ${leg.badgeLabel} at ${leg.from.name}."
                }

                TransitStepKind.Disrupted -> {
                    val msg =
                        when {
                            trip.hasCancelledLeg -> "Trip cancelled."
                            trip.hasMissedConnection -> "Missed connection."
                            else -> "Missed departure."
                        }
                    "disrupted:${prog.legIndex}" to msg
                }

                TransitStepKind.Arrived -> {
                    "arrived" to "You have arrived."
                }

                TransitStepKind.Walk, TransitStepKind.Ride -> {
                    return null
                }
            }
        if (!saidTransit.add(key)) return null
        return sentence
    }

    private fun reset(route: Route?) {
        this.route = route
        said.clear()
        estimatedSaid.clear()
        warnedCameras.clear()
        estimatedWarnedCameras.clear()
        lastNext = null
        started = false
        off = false
        arrived = false
        transitItineraryId = null
        saidTransit.clear()
    }
}

/**
 * Applies one [directions] snapshot to [prompts], speaking through [speaker] when [voice] is on
 * and resetting [prompts] once guidance ends.
 */
fun processGuidancePrompt(
    directions: Directions?,
    prompts: VoicePrompts,
    speaker: Speaker?,
    voice: Boolean,
    distanceUnit: DistanceUnit = DistanceUnit.Kilometres,
) {
    if (directions == null || !directions.guiding) {
        prompts.forget()
        return
    }
    if (speaker == null) return
    val text = prompts.next(directions, distanceUnit) ?: return
    if (voice) speaker.say(text)
}

/**
 * Says the prompts ([prompts]) of each state of [directions] through the speaker of the moment
 * ([speaker]; null while the speech engine starts, where the states wait for it so the start is not
 * lost, and where the phone cannot speak) while [voice] is on. With the voice off the prompts are
 * worked out and dropped, so switching it on again goes on from where the user is ("In 300
 * meters..."), not from where they were when it went off. Guidance ending forgets them.
 */
suspend fun speakGuidance(
    directions: Flow<Directions?>,
    prompts: VoicePrompts,
    speaker: () -> Speaker?,
    voice: () -> Boolean,
    distanceUnit: () -> DistanceUnit = { DistanceUnit.Kilometres },
) {
    directions.collect { d ->
        processGuidancePrompt(d, prompts, speaker(), voice(), distanceUnit())
    }
}

/** Off the route ends this close to the line ([OFF_ROUTE_METERS] less a GPS fix's usual wobble). */
private const val BACK_ON_ROUTE_METERS = 35.0

/**
 * How far before a step its warning and its own sentence are said, by [mode] and at the pace of the
 * stretch to it ([leading], the step before; its time and length): the sentence about 7 seconds
 * before (a turn's own sentence takes 2 seconds to say), the warning about 30 seconds before, and
 * never closer than a few seconds' walk, ride or drive in town, so a fast road (a motorway at 33 m/s)
 * gets them early enough and a slow stretch not too late.
 */
internal fun promptDistances(
    mode: TravelMode,
    leading: RouteStep?,
): Pair<Double, Double> {
    val speed = leading?.takeIf { it.seconds > 0 }?.let { it.meters / it.seconds } ?: 0.0
    val (warnAtLeast, sayAtLeast) =
        when (mode) {
            TravelMode.Car -> 500.0 to 120.0
            TravelMode.Bike -> 250.0 to 50.0
            TravelMode.Walk, TravelMode.Transit -> 100.0 to 25.0
        }
    return maxOf(warnAtLeast, minOf(speed * 30, MAX_WARNING_METERS)) to maxOf(sayAtLeast, speed * 7)
}

/** The warning comes this much farther from the step than its own sentence at least. */
private const val WARNING_ROOM = 1.5

/** A warning further ahead than this is forgotten before the step. */
private const val MAX_WARNING_METERS = 2_000.0

/** Hold camera speech back while a turn instruction is due within this many seconds. */
private const val CAMERA_TURN_HOLD_SECONDS = 5.0

/** Minimum assumed car speed (m/s, ~50 km/h) when measuring how soon a turn prompt is due. */
private const val MIN_CAMERA_HOLD_SPEED_MPS = 14.0

/**
 * A distance as said aloud ("meters", "kilometers", "feet", "yards", "miles") in [unit].
 */
internal fun spokenDistance(
    meters: Double,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String = spokenDistanceIn(meters, unit)
