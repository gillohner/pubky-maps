package to.pubky.maps.routing

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.search.formatDistance
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.currentDistanceUnit
import kotlin.time.Clock
import kotlin.time.Instant

/** A route guiding the user ([Directions.guiding]), and what they can do while it does. */
data class GuidanceUi(
    val directions: Directions,
    /** The place the route goes to, as its page calls it. */
    val placeName: String,
    /**
     * When the user gets there at this pace ("14:32"), or once they arrived the minute they did;
     * null while it is not known.
     */
    val arrival: String?,
    /** The map follows the user; false once they moved it themselves. */
    val following: Boolean,
    /** The map follows the user again. */
    val onRecenter: () -> Unit,
    /** Asks for a new route from the user's position at once: off the route, also after a new route was not found. */
    val onRouteAgain: () -> Unit,
    val onEnd: () -> Unit,
    /** Whether guidance speaks ([VoicePrompts]); null where the phone cannot speak, which shows no voice button. */
    val voice: Boolean? = null,
    /** Switches the voice on or off. */
    val onVoiceChange: (Boolean) -> Unit = {},
    /** Current wall clock for formatting transit step dates; defaults to `Clock.System.now()`. */
    val now: Instant? = null,
)

/**
 * What the guidance banner says: [title] large, [detail] under it, [icon] beside them; [routeAgain]
 * when it offers a new route. TalkBack reads the [title] when it changes, or the [detail] when the
 * title is the distance to the next step ([titleIsDistance]), which changes with every few metres.
 */
data class GuidanceText(
    val title: String,
    val detail: String?,
    val icon: GuidanceIcon,
    val routeAgain: Boolean = false,
    val titleIsDistance: Boolean = false,
    val actionLabel: String = "Find a new route",
    val alert: Boolean = false,
)

/** The banner's icon: the next step's turn, a public transport vehicle/walk mode, the place's pin on arrival, or the arrow for anything else. */
sealed interface GuidanceIcon {
    data class Step(
        val turn: Turn,
    ) : GuidanceIcon

    data class Transit(
        val mode: TransitLegMode,
    ) : GuidanceIcon

    data object Arrived : GuidanceIcon

    /** Off the route, whatever is done about it. */
    data object OffRoute : GuidanceIcon

    /** Nothing to turn at: the user's place on the route is not known yet. */
    data object Other : GuidanceIcon
}

/**
 * What the banner says while [directions] guide the user to [placeName]: for road routes, the next
 * turn or off-route notice; for public transport, the current walk, board, ride, "Get off at the
 * next stop" notice, transfer, missed connection ("Re-plan") or arrival.
 */
fun guidanceText(
    directions: Directions,
    placeName: String,
    now: Instant = Clock.System.now(),
    unit: DistanceUnit = DistanceUnit.Kilometres,
): GuidanceText {
    if (directions.status is RouteStatus.TransitFound) {
        return transitGuidanceText(directions, placeName, now, unit)
    }
    val found = directions.status as? RouteStatus.Found
    val progress = directions.progress
    if (found == null || progress == null) return GuidanceText("Finding your location…", null, GuidanceIcon.Other)
    val noNewRoute = directions.noNewRoute
    return when {
        progress.offRoute && directions.rerouting -> {
            GuidanceText(
                "Finding a new route…",
                "You're about ${formatDistance(progress.offBy, unit)} off the route",
                GuidanceIcon.OffRoute,
            )
        }

        progress.offRoute && noNewRoute != null -> {
            GuidanceText("No new route", routeNotice(directions.copy(status = noNewRoute))?.text, GuidanceIcon.OffRoute, routeAgain = true)
        }

        progress.offRoute -> {
            GuidanceText(
                "You're off the route",
                "About ${formatDistance(progress.offBy, unit)} from it",
                GuidanceIcon.OffRoute,
                routeAgain = true,
            )
        }

        progress.arrived -> {
            GuidanceText("You have arrived", placeName, GuidanceIcon.Arrived)
        }

        else -> {
            val stepIndex = progress.nextStep
            val step = stepIndex?.let { found.route.steps.getOrNull(it) }
            if (stepIndex == null || step == null) {
                GuidanceText(formatDistance(progress.metersLeft, unit), "To $placeName", GuidanceIcon.Arrived, titleIsDistance = true)
            } else {
                val intermediateStop = intermediateStopForStep(directions, found.route, stepIndex)
                if (intermediateStop != null && progress.toNextStep < ARRIVED_METERS) {
                    GuidanceText("You have arrived at ${intermediateStop.name}.", null, GuidanceIcon.Arrived)
                } else {
                    val instruction = intermediateStop?.let { "Arrive at ${it.name}." } ?: step.instruction
                    val distance = if (progress.toNextStep < 10) "Now" else formatDistance(progress.toNextStep, unit)
                    GuidanceText(distance, instruction, GuidanceIcon.Step(step.turn), titleIsDistance = true)
                }
            }
        }
    }
}

private fun transitGuidanceText(
    directions: Directions,
    placeName: String,
    now: Instant,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): GuidanceText {
    val found = directions.status as? RouteStatus.TransitFound
    val trip = found?.selectedTrip
    val progress = directions.transitProgress
    val noNewRoute = directions.noNewRoute
    return when {
        directions.rerouting -> {
            GuidanceText(
                title = "Finding a new trip…",
                detail = progress?.disruptionReason ?: "Checking connections",
                icon = GuidanceIcon.OffRoute,
                alert = true,
            )
        }

        noNewRoute != null -> {
            GuidanceText(
                title = "No new trip",
                detail = routeNotice(directions.copy(status = noNewRoute))?.text ?: "No later trip available",
                icon = GuidanceIcon.OffRoute,
                routeAgain = true,
                actionLabel = "Re-plan",
                alert = true,
            )
        }

        progress == null -> {
            GuidanceText("Starting trip…", null, GuidanceIcon.Other)
        }

        progress.kind == TransitStepKind.Disrupted -> {
            val title =
                when {
                    trip?.hasCancelledLeg == true -> "Trip cancelled"
                    trip?.hasMissedConnection == true -> "Missed connection"
                    else -> "Missed departure"
                }
            GuidanceText(
                title = title,
                detail = progress.disruptionReason,
                icon = GuidanceIcon.OffRoute,
                routeAgain = true,
                actionLabel = "Re-plan",
                alert = true,
            )
        }

        progress.kind == TransitStepKind.Arrived -> {
            GuidanceText("You have arrived", placeName, GuidanceIcon.Arrived)
        }

        progress.kind == TransitStepKind.GetOffNextStop -> {
            val leg = progress.leg
            val detail = leg?.let { transitAlightDetail(it, progress.nextTransitLeg, now) }
            GuidanceText(
                title = "Get off at the next stop",
                detail = detail,
                icon = GuidanceIcon.Transit(leg?.mode ?: TransitLegMode.Rail),
            )
        }

        progress.kind == TransitStepKind.GetOffNow -> {
            val leg = progress.leg
            val stopName = leg?.to?.name ?: "this stop"
            val nextDetail =
                progress.nextTransitLeg?.let { "Change to ${transitBoardHint(it, now)}" }
                    ?: "Walk to $placeName"
            GuidanceText(
                title = "Get off at $stopName",
                detail = nextDetail,
                icon = GuidanceIcon.Transit(leg?.mode ?: TransitLegMode.Rail),
            )
        }

        progress.kind == TransitStepKind.Board -> {
            val leg = progress.leg
            GuidanceText(
                title = "Board ${leg?.badgeLabel ?: "transit"}",
                detail = leg?.let { transitBoardDetail(it, now) },
                icon = GuidanceIcon.Transit(leg?.mode ?: TransitLegMode.Rail),
            )
        }

        progress.kind == TransitStepKind.Transfer -> {
            val leg = progress.leg
            GuidanceText(
                title = "Change to ${leg?.badgeLabel ?: "transit"}",
                detail = leg?.let { transitBoardDetail(it, now) },
                icon = GuidanceIcon.Transit(leg?.mode ?: TransitLegMode.Rail),
            )
        }

        progress.kind == TransitStepKind.Ride -> {
            val leg = progress.leg
            val nextName = progress.nextStop?.name
            val title =
                if (nextName != null) {
                    "Next stop: $nextName"
                } else {
                    "${leg?.badgeLabel ?: "Transit"} → ${leg?.headsign ?: leg?.to?.name ?: placeName}"
                }
            val detail = leg?.let { transitRideDetail(it, progress.stopsRemaining, now) }
            GuidanceText(
                title = title,
                detail = detail,
                icon = GuidanceIcon.Transit(leg?.mode ?: TransitLegMode.Rail),
            )
        }

        else -> {
            val leg = progress.leg
            val dist = progress.metersToTarget
            val targetName =
                leg
                    ?.to
                    ?.name
                    ?.takeIf { it.isNotBlank() && it != "END" }
                    ?: placeName
            val nextHint =
                progress.nextTransitLeg
                    ?.let { " · ${it.badgeLabel} at ${transitDepartureClock(it, now)}" }
                    .orEmpty()
            val title =
                if (dist != null) {
                    formatDistance(dist, unit)
                } else {
                    durationText((leg?.durationSeconds ?: 0L).toDouble())
                }
            GuidanceText(
                title = title,
                detail = "Walk to $targetName$nextHint",
                icon = GuidanceIcon.Transit(TransitLegMode.Walk),
                titleIsDistance = dist != null,
            )
        }
    }
}

private fun transitDepartureClock(
    leg: TransitLeg,
    now: Instant,
): String {
    val zone = resolveTransitZone(leg.from.timeZoneId ?: leg.to.timeZoneId)
    val planned = leg.from.plannedTime ?: return ""
    val clock = formatTransitClock(planned, zone, now)
    val delay =
        leg.from.computedDelayMinutes
            ?.takeIf { it > 0 }
            ?.let { " (+$it)" }
            .orEmpty()
    return "$clock$delay"
}

private fun transitBoardHint(
    leg: TransitLeg,
    now: Instant,
): String {
    val clock = transitDepartureClock(leg, now)
    val plat =
        leg.from.shownTrack
            ?.let { " · Pl.\u00A0$it" }
            .orEmpty()
    return if (clock.isNotEmpty()) "${leg.badgeLabel} at $clock$plat" else "${leg.badgeLabel}$plat"
}

private fun transitBoardDetail(
    leg: TransitLeg,
    now: Instant,
): String {
    val clock = transitDepartureClock(leg, now)
    val plat = leg.from.shownTrack?.let { "Pl.\u00A0$it" }
    val dir = leg.headsign?.let { "→ $it" }
    return listOfNotNull(
        leg.from.name.takeIf { it.isNotBlank() },
        clock.takeIf { it.isNotEmpty() },
        plat,
        dir,
    ).joinToString(" · ")
}

private fun transitAlightDetail(
    leg: TransitLeg,
    nextTransitLeg: TransitLeg?,
    now: Instant,
): String {
    val zone = resolveTransitZone(leg.to.timeZoneId ?: leg.from.timeZoneId)
    val arr =
        leg.to.plannedArrivalTime?.let {
            val clock = formatTransitClock(it, zone, now)
            val delay =
                leg.to.computedDelayMinutes
                    ?.takeIf { d -> d > 0 }
                    ?.let { d -> " (+$d)" }
                    .orEmpty()
            "$clock$delay"
        }
    val plat = leg.to.shownTrack?.let { "Pl.\u00A0$it" }
    val thenNext = nextTransitLeg?.let { "Then ${it.badgeLabel}" }
    return listOfNotNull(leg.to.name, arr, plat, thenNext).joinToString(" · ")
}

private fun transitRideDetail(
    leg: TransitLeg,
    stopsRemaining: Int,
    now: Instant,
): String {
    val zone = resolveTransitZone(leg.to.timeZoneId ?: leg.from.timeZoneId)
    val arr =
        leg.to.plannedArrivalTime?.let {
            val clock = formatTransitClock(it, zone, now)
            val delay =
                leg.to.computedDelayMinutes
                    ?.takeIf { d -> d > 0 }
                    ?.let { d -> " (+$d)" }
                    .orEmpty()
            "$clock$delay"
        }
    val count = if (stopsRemaining > 1) "$stopsRemaining stops" else null
    val alight = listOfNotNull("Get off at ${leg.to.name}", arr).joinToString(" · ")
    return listOfNotNull(count, alight).joinToString(" · ")
}

/** "12 min · 3.4 km": the time and the way left; null before the user's place on the route is known. */
fun guidanceLeftText(
    directions: Directions,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String? {
    val progress = directions.progress ?: return null
    if (directions.status !is RouteStatus.Found) return null
    return "${durationText(progress.secondsLeft)} · ${formatDistance(progress.metersLeft, unit)}"
}

/**
 * The guidance bar's lines: the time and the way left ([guidanceLeftText]) over when the user gets
 * there ("Arrive at 14:32"); once they arrived, only when they did ("Arrived at 14:31"), as a minute
 * and metres left would contradict the banner; the way of travel ("By car") before their place on
 * the route is known.
 */
fun guidanceBarText(
    directions: Directions,
    arrival: String?,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): Pair<String, String?> {
    if (directions.status is RouteStatus.TransitFound) {
        val tProg = directions.transitProgress
        if (tProg?.kind == TransitStepKind.Arrived) {
            return (arrival?.let(::arrivedLine) ?: "Transit") to null
        }
        if (tProg != null) {
            val left = "${durationText(tProg.secondsLeft)} left"
            val delay =
                tProg.expectedDelayMinutes
                    ?.takeIf { it > 0 }
                    ?.let { " (+$it min)" }
                    .orEmpty()
            return left to arrival?.let { "${arrivalLine(it)}$delay" }
        }
        return "Transit" to arrival?.let(::arrivalLine)
    }
    val mode = directions.mode.phrase.replaceFirstChar { it.uppercase() }
    if (directions.progress?.arrived == true && directions.status is RouteStatus.Found) {
        return (arrival?.let(::arrivedLine) ?: mode) to null
    }
    val left = guidanceLeftText(directions, unit) ?: return mode to null
    return left to arrival?.let(::arrivalLine)
}

/**
 * The banner on top of the map while a route guides the user, as Google Maps' and CoMaps' next-turn
 * banner: the turn's icon, how far it is, the server's sentence for it. A new turn slides up into
 * place as the old one fades; the distance to the same turn changes in place. What it says is read
 * out when the step or the state changes, not each time a distance does ([GuidanceText.titleIsDistance]).
 * The turn's icon grows with the distance beside it at a larger font size ([grownLike]), so it stays
 * as easy to make out at a glance as the words. Off the route, **Find a new route** (or **Re-plan**
 * for transit) opens under them.
 */
@Composable
fun GuidanceBanner(
    ui: GuidanceUi,
    modifier: Modifier = Modifier,
) {
    val text = guidanceText(ui.directions, ui.placeName, ui.now ?: Clock.System.now(), currentDistanceUnit)
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = if (text.alert) colors.errorContainer else colors.primary,
        contentColor = if (text.alert) colors.onErrorContainer else colors.onPrimary,
        shadowElevation = Elevation.raised,
    ) {
        Column(Modifier.padding(Space.lg)) {
            val titleStyle = MaterialTheme.typography.headlineSmall
            AnimatedContent(
                targetState = text,
                transitionSpec = { turnSlide() },
                // The same turn, nearer: its distance changes in place.
                contentKey = { Triple(it.icon, it.detail, it.title.takeUnless { _ -> it.titleIsDistance }) },
                label = "turn",
            ) { shown ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        shown.icon.vector(ui.directions),
                        contentDescription = null,
                        modifier = Modifier.size(TURN_ICON_SIZE.grownLike(titleStyle.fontSize)),
                    )
                    Spacer(Modifier.width(Space.lg))
                    Column(Modifier.weight(1f)) {
                        Text(
                            shown.title,
                            style = titleStyle,
                            modifier =
                                Modifier.semantics {
                                    heading()
                                    if (!shown.titleIsDistance) liveRegion = LiveRegionMode.Polite
                                },
                        )
                        if (shown.detail != null) {
                            Text(
                                shown.detail,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.semantics { if (shown.titleIsDistance) liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = text.routeAgain,
                enter = expandVertically(Motion.spatialFast()) + fadeIn(Motion.effects()),
                exit = shrinkVertically(Motion.spatialFast()) + fadeOut(Motion.effectsFast()),
            ) {
                Button(
                    onClick = ui.onRouteAgain,
                    modifier = Modifier.padding(top = Space.md),
                    colors =
                        if (text.alert) {
                            ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
                        } else {
                            ButtonDefaults.buttonColors(containerColor = colors.onPrimary, contentColor = colors.primary)
                        },
                ) { Text(text.actionLabel) }
            }
        }
    }
}

/**
 * The bar under the map while a route guides the user: the time and the way left, when they get
 * there ([guidanceBarText]; once they arrived, when they did), and **End**. The place's name is in
 * the banner when they arrive; the routing server's credits and Report a map error are in the map's
 * Map data panel. At a large font End goes under the two lines when it does not fit beside them.
 */
@Composable
fun GuidanceBar(
    ui: GuidanceUi,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        NoteWithAction(
            note = {
                Column(Modifier.padding(end = Space.md)) {
                    val (title, detail) = guidanceBarText(ui.directions, ui.arrival, currentDistanceUnit)
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    if (detail != null) {
                        Text(
                            detail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            // Tonal: an outlined button's line hardly shows on the bar in dark.
            action = { FilledTonalButton(onClick = ui.onEnd) { Text("End") } },
            modifier = Modifier.padding(start = Space.lg, end = Space.md, top = Space.md, bottom = Space.md),
        )
    }
}

/**
 * Guidance's voice on or off, a round button as the map's own: TalkBack reads it as the switch
 * "Voice guidance", on or off. The speaker is in the app's colour while it speaks.
 */
@Composable
internal fun VoiceSwitch(
    on: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Surface(
        checked = on,
        onCheckedChange = onChange,
        modifier =
            Modifier.size(VOICE_SWITCH_SIZE).semantics {
                contentDescription = "Voice guidance"
                role = Role.Switch
            },
        shape = CircleShape,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        contentColor = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        shadowElevation = Elevation.raised,
    ) {
        Box(contentAlignment = Alignment.Center) {
            // The speaker changes in place: the new one fades and grows in from 0.8.
            AnimatedContent(
                on,
                transitionSpec = {
                    (scaleIn(Motion.spatialFast(), initialScale = 0.8f) + fadeIn(Motion.spatialFast())) togetherWith
                        fadeOut(Motion.spatialFast())
                },
                label = "voice",
            ) { speaking -> Icon(if (speaking) AppIcons.VolumeUp else AppIcons.VolumeOff, contentDescription = null) }
        }
    }
}

/** As the map's own round buttons beside it. */
private val VOICE_SWITCH_SIZE = 48.dp

/** The banner's turn icon at the normal font size. */
private val TURN_ICON_SIZE = 40.dp

/**
 * This size grown in the ratio the user's font size grows text of [fontSize], an sp size (Android's
 * font scale is non-linear: at 200 % 24 sp is drawn 36 dp tall, so a 40 dp icon beside it becomes 60 dp).
 */
@Composable
private fun Dp.grownLike(fontSize: TextUnit): Dp = this * (with(LocalDensity.current) { fontSize.toDp() } / fontSize.value.dp)

private fun GuidanceIcon.vector(directions: Directions): ImageVector =
    when (this) {
        is GuidanceIcon.Step -> directions.stepIcon(turn)
        is GuidanceIcon.Transit -> mode.icon
        GuidanceIcon.Arrived -> AppIcons.Place
        GuidanceIcon.OffRoute -> AppIcons.WrongLocation
        GuidanceIcon.Other -> AppIcons.Navigation
    }
