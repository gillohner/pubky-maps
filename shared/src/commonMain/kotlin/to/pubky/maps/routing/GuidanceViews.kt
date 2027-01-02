package to.pubky.maps.routing

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.PositionTrouble
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.geoUri
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.OvernightFilter
import to.pubky.maps.search.formatDistance
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.floatingLabelClearance
import to.pubky.maps.write.HazardKind
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.TypedLimits
import to.pubky.maps.write.codePointCount
import to.pubky.maps.write.frozenTrim
import to.pubky.maps.write.hasNoDisallowedControl
import to.pubky.maps.write.hazardLifetimeText
import to.pubky.maps.write.summary
import kotlin.time.Clock
import kotlin.time.Instant

internal const val GUIDANCE_BANNER_TAG = "guidance-banner"
internal const val GUIDANCE_BAR_TAG = "guidance-bar"
internal const val GUIDED_PLACE_CARD_TAG = "guided-place-card"
internal const val CAMERA_WARNING_STRIP_TAG = "camera-warning-strip"

/** Quick card shown over the guidance bar when the user taps a place on the map while navigating. */
data class GuidedPlaceCardUi(
    val name: String,
    val detail: String?,
    val canAddStop: Boolean,
    val onAddStop: () -> Unit,
    val onClose: () -> Unit,
)

/** State and actions for searching along the rest of the route during guidance. */
data class GuidanceSearchUi(
    val state: AlongRouteState,
    val onClose: () -> Unit,
    val onBackToTiles: () -> Unit,
    val onPickTile: (AlongRouteTile) -> Unit,
    val onSubmitQuery: (String) -> Unit,
    val onPickPlace: (AlongRoutePlace) -> Unit,
    val onSelectPlace: (String?) -> Unit = {},
    val onVoiceSearch: (() -> Unit)? = null,
    val onToggleCheapestFuel: () -> Unit = {},
    val onFuelGradeChange: (FuelGrade) -> Unit = {},
    val onToggleOvernightFilter: (OvernightFilter) -> Unit = {},
    val onToggleNearEvening: () -> Unit = {},
    val now: PlaceClock? = null,
    val hasTileSheet: Boolean = true,
)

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
    /** Opens the along-route stop search overlay; null hides the Search button. */
    val onSearchAlongRoute: (() -> Unit)? = null,
    /** Skips the next upcoming stop ahead and rebuilds the route. */
    val onSkipNextStop: (() -> Unit)? = null,
    /** Removes the upcoming stop at index `aheadIndex` in [Directions.stopsAhead]. */
    val onRemoveStop: ((Int) -> Unit)? = null,
    /** Quick card for a place tapped on the map while navigating. */
    val guidedPlace: GuidedPlaceCardUi? = null,
    /** Open along-route search overlay state and callbacks. */
    val alongRouteSearch: GuidanceSearchUi? = null,
    /** Why the map cannot follow the user now; null while it can. */
    val positionTrouble: PositionTrouble? = null,
    /** Opens the setting that helps with [positionTrouble]; null when none does or the phone cannot open it. */
    val onFixPosition: (() -> Unit)? = null,
    /**
     * Opens the hazard report card (behind Settings → Experimental, signed in with the permission);
     * null hides **Report hazard** in the column of map buttons, as while the card is open.
     */
    val onReportHazard: (() -> Unit)? = null,
    /** The open hazard report card (why it can't be sent, the picker or the public step); null when closed. */
    val reportHazard: GuidanceHazardReportUi? = null,
)

/**
 * The in-drive hazard report card: why no report can be sent now ([unavailable]), picking a
 * hazard kind ([picked] null) or confirming the public post before sending ([picked] non-null).
 */
data class GuidanceHazardReportUi(
    /** The measured spot the report would publish; null with [unavailable]. */
    val point: GeoPoint?,
    /** Why no report can be sent now (no fresh, precise, measured position); null when one can. */
    val unavailable: String? = null,
    val heading: Int? = null,
    val allowedKinds: List<HazardKind>,
    val picked: HazardKind? = null,
    val selectingOther: Boolean = false,
    val note: String = "",
    val canPost: Boolean = false,
    val posting: Boolean = false,
    val postError: String? = null,
    val onPickKind: (HazardKind) -> Unit,
    val onNoteChange: (String) -> Unit,
    val onConfirmOther: () -> Unit,
    val onBackToPicker: () -> Unit,
    val onPost: () -> Unit,
    val onDismiss: () -> Unit,
)

/** The banner's button that asks for a new route. */
const val FIND_A_NEW_ROUTE = "Find a new route"

/** The banner's button that takes a saved route up again from the user's place, off the route. */
const val CONTINUE_FROM_HERE = "Continue from here"

/** What TalkBack says for [CONTINUE_FROM_HERE]: the words alone do not say what goes on. */
const val CONTINUE_FROM_HERE_SPOKEN = "Continue the saved route from where you are"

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
    val actionLabel: String = FIND_A_NEW_ROUTE,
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
    if (directions.status is RouteStatus.NoLocation) {
        val text = routeNotice(directions)?.text ?: "Location needed"
        return GuidanceText(text, null, GuidanceIcon.Other)
    }
    if (found == null || progress == null) return GuidanceText("Finding your location…", null, GuidanceIcon.Other)
    val noNewRoute = directions.noNewRoute
    val saved = directions.savedRoute
    val lineOnly = saved?.lineOnly == true
    // On a saved route once reached, the button takes it up from where the user is (no new route by itself).
    val continues = saved?.reachedLine == true
    val offButton = continues || !lineOnly || saved.leadsBackByItself
    val offAction = if (continues) CONTINUE_FROM_HERE else FIND_A_NEW_ROUTE
    return when {
        progress.offRoute && directions.rerouting -> {
            GuidanceText(
                "Finding a new route…",
                "You're about ${formatDistance(progress.offBy, unit)} off the route",
                GuidanceIcon.OffRoute,
            )
        }

        progress.offRoute && noNewRoute != null -> {
            GuidanceText(
                "No new route",
                routeNotice(directions.copy(status = noNewRoute))?.text,
                GuidanceIcon.OffRoute,
                routeAgain = offButton,
                actionLabel = offAction,
            )
        }

        progress.offRoute -> {
            GuidanceText(
                "You're off the route",
                "About ${formatDistance(progress.offBy, unit)} from it",
                GuidanceIcon.OffRoute,
                routeAgain = offButton,
                actionLabel = offAction,
            )
        }

        progress.arrived -> {
            GuidanceText("You have arrived", placeName, GuidanceIcon.Arrived)
        }

        else -> {
            val stepIndex = progress.nextStep
            val step = stepIndex?.let { found.route.steps.getOrNull(it) }
            if (stepIndex == null || step == null) {
                if (lineOnly) {
                    GuidanceText(
                        formatDistance(progress.metersLeft, unit),
                        directions.savedRoute.lineOnlyNote ?: "Following the line without turns",
                        GuidanceIcon.Other,
                        titleIsDistance = true,
                    )
                } else {
                    GuidanceText(formatDistance(progress.metersLeft, unit), "To $placeName", GuidanceIcon.Arrived, titleIsDistance = true)
                }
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
                    ?.let { "$FACT_SEPARATOR${it.badgeLabel} at ${transitDepartureClock(it, now)}" }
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
            ?.let { "$FACT_SEPARATOR${formatPlatformLabel(it, leg.mode)}" }
            .orEmpty()
    return if (clock.isNotEmpty()) "${leg.badgeLabel} at $clock$plat" else "${leg.badgeLabel}$plat"
}

private fun transitBoardDetail(
    leg: TransitLeg,
    now: Instant,
): String {
    val clock = transitDepartureClock(leg, now)
    val plat = leg.from.shownTrack?.let { formatPlatformLabel(it, leg.mode) }
    val dir = leg.headsign?.let { "→ $it" }
    return factsLine(
        leg.from.name.takeIf { it.isNotBlank() },
        clock.takeIf { it.isNotEmpty() },
        plat,
        dir,
    )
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
    val plat = leg.to.shownTrack?.let { formatPlatformLabel(it, leg.mode) }
    val thenNext = nextTransitLeg?.let { "Then ${it.badgeLabel}" }
    return factsLine(leg.to.name, arr, plat, thenNext)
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
    return factsLine(count, "Get off at ${leg.to.name}", arr)
}

/** "12 min · 3.4 km": the time and the way left; null before the user's place on the route is known. */
fun guidanceLeftText(
    directions: Directions,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String? {
    val progress = directions.progress ?: return null
    if (directions.status !is RouteStatus.Found) return null
    return factsLine(durationFact(progress.secondsLeft), lengthFact(progress.metersLeft, unit))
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
            val left = "${durationFact(tProg.secondsLeft)} left"
            val delay =
                tProg.expectedDelayMinutes
                    ?.takeIf { it > 0 }
                    ?.let { " (+$it\u00A0min)" }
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
        modifier = modifier.fillMaxWidth().testTag(GUIDANCE_BANNER_TAG),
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
                    modifier =
                        Modifier.padding(top = Space.md).semantics {
                            if (text.actionLabel == CONTINUE_FROM_HERE) contentDescription = CONTINUE_FROM_HERE_SPOKEN
                        },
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
 * there ([guidanceBarText]; once they arrived, when they did), **End**, and, when intermediate
 * stops lie ahead, the next-stop row expanding into the **Stops ahead** list (scrolling within
 * the bar's bounded height so **Add stop** and **End** stay visible). The place's name is
 * in the banner when they arrive; the routing server's credits and Report a map error are in the
 * map's Map data panel. At a large font **End** and **Skip stop** / remove actions drop below their
 * lines when they do not fit beside them, and stop and destination names wrap up to two lines.
 */
@Composable
fun GuidanceBar(
    ui: GuidanceUi,
    modifier: Modifier = Modifier,
    showStops: Boolean = true,
    stopsExpanded: Boolean? = null,
    onStopsExpandedChange: ((Boolean) -> Unit)? = null,
    renderStops: Boolean = true,
) {
    val stopsAhead = if (ui.directions.mode == TravelMode.Transit) emptyList() else ui.directions.stopsAhead
    val firstStopNumber = ui.directions.reachedStops + 1
    var localStopsExpanded by rememberSaveable { mutableStateOf(false) }
    val expanded = stopsExpanded ?: localStopsExpanded
    val setExpanded: (Boolean) -> Unit = { value ->
        if (onStopsExpandedChange != null) onStopsExpandedChange(value) else localStopsExpanded = value
    }
    LaunchedEffect(stopsAhead.isEmpty(), showStops) {
        if (stopsAhead.isEmpty() || !showStops) setExpanded(false)
    }
    if (showStops && expanded && stopsAhead.isNotEmpty()) {
        SystemBack { setExpanded(false) }
    }
    Surface(
        modifier = modifier.fillMaxWidth().testTag(GUIDANCE_BAR_TAG),
        shape = MaterialTheme.shapes.large,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (renderStops && showStops && expanded && stopsAhead.isNotEmpty()) {
                GuidanceStopsContent(
                    ui = ui,
                    stopsAhead = stopsAhead,
                    firstStopNumber = firstStopNumber,
                    onClose = { setExpanded(false) },
                    includeBottomDivider = true,
                )
            }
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
            if (renderStops && showStops && !expanded && stopsAhead.isNotEmpty()) {
                HorizontalDivider()
                GuidanceNextStopRow(
                    ui = ui,
                    stopsAhead = stopsAhead,
                    firstStopNumber = firstStopNumber,
                    onExpand = { setExpanded(true) },
                )
            }
        }
    }
}

/**
 * Standalone stops card used beside the turn banner on short wide screens so the next-stop row,
 * expanded **Stops ahead** list, **Add stop**, and **End** all stay visible without clipping or
 * covering the banner.
 */
@Composable
internal fun GuidanceStopsCard(
    ui: GuidanceUi,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val stopsAhead = if (ui.directions.mode == TravelMode.Transit) emptyList() else ui.directions.stopsAhead
    if (stopsAhead.isEmpty()) return
    val firstStopNumber = ui.directions.reachedStops + 1
    Surface(
        modifier = modifier.fillMaxWidth().testTag("guidance-stops-card"),
        shape = MaterialTheme.shapes.large,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (expanded) {
                GuidanceStopsContent(
                    ui = ui,
                    stopsAhead = stopsAhead,
                    firstStopNumber = firstStopNumber,
                    onClose = { onExpandedChange(false) },
                    includeBottomDivider = false,
                    expandsDownward = true,
                )
            } else {
                GuidanceNextStopRow(
                    ui = ui,
                    stopsAhead = stopsAhead,
                    firstStopNumber = firstStopNumber,
                    onExpand = { onExpandedChange(true) },
                    expandsDownward = true,
                )
            }
        }
    }
}

internal fun guidanceStopsChevron(
    expandsDownward: Boolean,
    expanded: Boolean,
): ImageVector = if (expandsDownward == expanded) AppIcons.ExpandLess else AppIcons.ExpandMore

@Composable
private fun GuidanceNextStopRow(
    ui: GuidanceUi,
    stopsAhead: List<RouteStop>,
    firstStopNumber: Int,
    onExpand: () -> Unit,
    expandsDownward: Boolean = false,
) {
    val more = if (stopsAhead.size > 1) " (+${stopsAhead.size - 1})" else ""
    NoteWithAction(
        note = {
            Row(Modifier.padding(end = Space.sm), verticalAlignment = Alignment.CenterVertically) {
                StopNumberBadge(firstStopNumber)
                Spacer(Modifier.width(Space.sm))
                Text(
                    "Next: ${stopsAhead.first().name}$more",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        action = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ui.onSkipNextStop?.let { skip ->
                    TextButton(onClick = skip, enabled = !ui.directions.rerouting) { Text("Skip stop") }
                }
                IconButton(onClick = onExpand) {
                    Icon(guidanceStopsChevron(expandsDownward, expanded = false), contentDescription = "Stops")
                }
            }
        },
        modifier = Modifier.padding(start = Space.lg, end = Space.xs, top = Space.xs, bottom = Space.xs),
    )
}

@Composable
private fun ColumnScope.GuidanceStopsContent(
    ui: GuidanceUi,
    stopsAhead: List<RouteStop>,
    firstStopNumber: Int,
    onClose: () -> Unit,
    includeBottomDivider: Boolean,
    expandsDownward: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = Space.lg, end = Space.xs, top = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Stops ahead",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        IconButton(onClick = onClose) {
            Icon(guidanceStopsChevron(expandsDownward, expanded = true), contentDescription = "Hide stops")
        }
    }
    val stopsMaxHeight = 220.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
    Column(
        Modifier
            .weight(1f, fill = false)
            .fillMaxWidth()
            .heightIn(max = stopsMaxHeight)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.lg),
    ) {
        stopsAhead.forEachIndexed { index, stop ->
            val hasSkip = index == 0 && ui.onSkipNextStop != null
            val hasRemove = ui.onRemoveStop != null
            NoteWithAction(
                note = {
                    Row(
                        Modifier.padding(end = if (hasSkip || hasRemove) Space.sm else 0.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StopNumberBadge(firstStopNumber + index)
                        Spacer(Modifier.width(Space.sm))
                        Text(
                            stop.name,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                action =
                    if (hasSkip || hasRemove) {
                        {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (index == 0) {
                                    ui.onSkipNextStop?.let { skip ->
                                        TextButton(onClick = skip, enabled = !ui.directions.rerouting) {
                                            Text("Skip stop")
                                        }
                                    }
                                }
                                ui.onRemoveStop?.let { remove ->
                                    IconButton(onClick = { remove(index) }, enabled = !ui.directions.rerouting) {
                                        Icon(AppIcons.Close, contentDescription = "Remove ${stop.name}")
                                    }
                                }
                            }
                        }
                    } else {
                        null
                    },
                modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget).padding(vertical = Space.xs),
            )
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = TouchTarget).padding(vertical = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                AppIcons.Place,
                contentDescription = null,
                tint = MapColors.Pin,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(Space.sm))
            Text(
                ui.placeName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
    if (ui.directions.canAddGuidedStop && ui.onSearchAlongRoute != null) {
        TextButton(
            onClick = {
                onClose()
                ui.onSearchAlongRoute.invoke()
            },
            modifier = Modifier.padding(horizontal = Space.md),
        ) {
            Icon(AppIcons.Add, contentDescription = null)
            Spacer(Modifier.width(Space.xs))
            Text("Add stop")
        }
    }
    if (includeBottomDivider) {
        HorizontalDivider()
    }
}

/** Compact card over the guidance bar offering **Add stop** for a place tapped on the map while navigating. */
@Composable
fun GuidedPlaceCard(
    place: GuidedPlaceCardUi,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().testTag(GUIDED_PLACE_CARD_TAG),
        shape = MaterialTheme.shapes.large,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        GuidedPlaceCardLayout(
            note = {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(end = Space.sm)) {
                    Text(
                        place.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!place.detail.isNullOrBlank()) {
                        Text(
                            place.detail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            action =
                if (place.canAddStop) {
                    { FilledTonalButton(onClick = place.onAddStop) { Text("Add stop") } }
                } else {
                    null
                },
            close = {
                IconButton(onClick = place.onClose, modifier = Modifier.size(TouchTarget)) {
                    Icon(AppIcons.Close, contentDescription = "Close")
                }
            },
            modifier = Modifier.fillMaxWidth().padding(start = Space.lg, end = Space.xs, top = Space.sm, bottom = Space.sm),
        )
    }
}

/**
 * Places [note], optional [action] (**Add stop**) and [close] centred on one row when the unwrapped
 * text fits beside them, else keeps [close] at top-end beside the full-width [note] and moves
 * [action] below at the end, bounding [note] to the remaining height so [close] and [action] never
 * clip.
 */
@Composable
private fun GuidedPlaceCardLayout(
    note: @Composable () -> Unit,
    action: (@Composable () -> Unit)?,
    close: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        contents = listOf(note, action ?: {}, close),
        modifier = modifier,
    ) { (noteParts, actionParts, closeParts), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val closePlaceable = closeParts.single().measure(loose)
        val actionPlaceable = actionParts.firstOrNull()?.measure(loose)
        val actionWidth = actionPlaceable?.width ?: 0
        val actionGap = if (actionPlaceable != null) Space.sm.roundToPx() else 0
        val notePart = noteParts.single()
        val oneLine = notePart.maxIntrinsicWidth(Constraints.Infinity) + actionWidth + actionGap + closePlaceable.width
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.constrainWidth(oneLine)
        val beside = actionPlaceable == null || oneLine <= room
        if (beside) {
            val noteMaxHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else Constraints.Infinity
            val notePlaceable =
                notePart.measure(
                    Constraints(
                        maxWidth = (room - actionWidth - actionGap - closePlaceable.width).coerceAtLeast(0),
                        maxHeight = noteMaxHeight,
                    ),
                )
            val height = constraints.constrainHeight(maxOf(notePlaceable.height, actionPlaceable?.height ?: 0, closePlaceable.height))
            val closeY =
                if (actionPlaceable != null || notePlaceable.height <= closePlaceable.height) {
                    (height - closePlaceable.height) / 2
                } else {
                    0
                }
            layout(room, height) {
                notePlaceable.placeRelative(0, (height - notePlaceable.height) / 2)
                actionPlaceable?.placeRelative(
                    (room - closePlaceable.width - actionGap - actionWidth).coerceAtLeast(0),
                    (height - actionPlaceable.height) / 2,
                )
                closePlaceable.placeRelative((room - closePlaceable.width).coerceAtLeast(0), closeY)
            }
        } else {
            val actionTopGap = Space.xs.roundToPx()
            val actionEndPad = Space.sm.roundToPx()
            val wrappedAction = checkNotNull(actionPlaceable)
            val noteMaxHeight =
                if (constraints.hasBoundedHeight) {
                    (constraints.maxHeight - wrappedAction.height - actionTopGap).coerceAtLeast(0)
                } else {
                    Constraints.Infinity
                }
            val notePlaceable =
                notePart.measure(
                    Constraints(
                        maxWidth = (room - closePlaceable.width).coerceAtLeast(0),
                        maxHeight = noteMaxHeight,
                    ),
                )
            val topHeight = maxOf(notePlaceable.height, closePlaceable.height).coerceAtMost(noteMaxHeight)
            val height = constraints.constrainHeight(topHeight + actionTopGap + wrappedAction.height)
            layout(room, height) {
                notePlaceable.placeRelative(0, ((topHeight - notePlaceable.height) / 2).coerceAtLeast(0))
                closePlaceable.placeRelative((room - closePlaceable.width).coerceAtLeast(0), 0)
                wrappedAction.placeRelative((room - actionEndPad - wrappedAction.width).coerceAtLeast(0), topHeight + actionTopGap)
            }
        }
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

/** The speed limit at a camera ("50 km/h") as a round pill. */
@Composable
private fun CameraSpeedLimitPill(limit: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            text = limit,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = Space.sm, vertical = 2.dp),
        )
    }
}

/**
 * One quiet strip under [GuidanceBanner] when a Car route approaches or drives through an
 * enforcement camera, average-speed zone, or danger zone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CameraWarningStrip(
    warning: CameraWarning?,
    modifier: Modifier = Modifier,
) {
    var kept by remember { mutableStateOf(warning) }
    if (warning != null) kept = warning
    AnimatedVisibility(
        visible = warning != null,
        modifier = modifier,
        enter = expandVertically(Motion.spatialFast()) + fadeIn(Motion.effects()),
        exit = shrinkVertically(Motion.spatialFast()) + fadeOut(Motion.effectsFast()),
    ) {
        val shown = kept ?: return@AnimatedVisibility
        val limit = cameraSpeedLimitText(shown)
        Surface(
            modifier =
                Modifier
                    .padding(top = Space.xs)
                    .fillMaxWidth()
                    .testTag(CAMERA_WARNING_STRIP_TAG)
                    .semantics(mergeDescendants = true) {},
            shape = MaterialTheme.shapes.medium,
            color = MapSurfaces.control,
            border = MapSurfaces.edge,
            shadowElevation = Elevation.raised,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.md, vertical = Space.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                LabelIcon(AppIcons.Camera, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                // The limit sits at the row's end while the words fit beside it, and goes under them
                // when they do not: at a large font on a split screen, "50 km/h" beside the words took
                // most of the row and left the warning a few letters a line ("camera / · 350 / m").
                FlowRow(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(Space.xs),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = cameraWarningText(shown, currentDistanceUnit),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(end = Space.sm),
                    )
                    if (limit != null) CameraSpeedLimitPill(limit)
                }
            }
        }
    }
}

/** Test tag of the in-drive hazard report card. */
const val GUIDANCE_HAZARD_CARD_TAG = "guidance-hazard-card"

/**
 * The in-drive hazard report card, in the bar's place at the bottom of guidance, so the next turn's
 * banner and the voice's switch stay in view: first a hazard kind (never posting by itself), then
 * **Post this hazard publicly?** with the exact point, heading and lifetime. System Back goes one
 * step back, from the public step to the kinds, from the kinds out of the card. Without a fresh,
 * precise position it only says why nothing can be reported now ([GuidanceHazardReportUi.unavailable]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GuidanceHazardCard(
    ui: GuidanceHazardReportUi,
    modifier: Modifier = Modifier,
) {
    val picked = ui.picked
    // Taken also while posting, doing nothing then: Back never falls through to what lies under the card.
    SystemBack {
        when {
            ui.posting -> {}

            picked != null -> {
                ui.onBackToPicker()
            }

            else -> {
                ui.onDismiss()
            }
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth().testTag(GUIDANCE_HAZARD_CARD_TAG),
        shape = MaterialTheme.shapes.large,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = Space.lg, end = Space.sm, top = Space.sm, bottom = Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (picked == null || ui.unavailable != null) "Report hazard" else "Post this hazard publicly?",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                IconButton(onClick = ui.onDismiss, enabled = !ui.posting) {
                    Icon(AppIcons.Close, contentDescription = "Close")
                }
            }
            Column(Modifier.padding(end = Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                when {
                    ui.unavailable != null -> HazardUnavailable(ui.unavailable, ui.onDismiss)
                    picked == null -> HazardPicker(ui)
                    else -> HazardConfirm(ui, picked)
                }
            }
        }
    }
}

@Composable
private fun HazardUnavailable(
    reason: String,
    onClose: () -> Unit,
) {
    Text(reason, style = MaterialTheme.typography.bodyLarge)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        FilledTonalButton(onClick = onClose) { Text("OK") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HazardPicker(ui: GuidanceHazardReportUi) {
    val trimmedNote = frozenTrim(ui.note)
    val noteCount = codePointCount(trimmedNote)
    val hasBadControl = !hasNoDisallowedControl(trimmedNote)
    val canProceedOther = trimmedNote.isNotEmpty() && noteCount <= TypedLimits.NOTE && !hasBadControl
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        for (kind in ui.allowedKinds) {
            FilterChip(
                selected = kind == HazardKind.Other && ui.selectingOther,
                onClick = { ui.onPickKind(kind) },
                label = { Text(kind.title) },
            )
        }
    }
    if (ui.selectingOther) {
        OutlinedTextField(
            value = ui.note,
            onValueChange = ui.onNoteChange,
            label = { Text("Describe the hazard") },
            supportingText = {
                Text(
                    if (hasBadControl) {
                        "Control characters are not allowed"
                    } else {
                        "$noteCount / ${TypedLimits.NOTE}"
                    },
                )
            },
            isError = noteCount > TypedLimits.NOTE || hasBadControl,
            modifier = Modifier.fillMaxWidth().floatingLabelClearance("Describe the hazard"),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(onClick = ui.onConfirmOther, enabled = canProceedOther) { Text("Next") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HazardConfirm(
    ui: GuidanceHazardReportUi,
    picked: HazardKind,
) {
    val note = frozenTrim(ui.note).ifEmpty { null }
    Text(TypedDraft.Hazard(picked, ui.heading, note).summary(), style = MaterialTheme.typography.titleMedium)
    ui.point?.let { point ->
        Text(
            "At ${geoUri(point)}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(
        "Anyone can see this post on your homeserver, that you were here and when. " +
            "Active for ${hazardLifetimeText(picked)}.",
        style = MaterialTheme.typography.bodyMedium,
    )
    if (!ui.canPost) {
        Text(
            "Sign in and allow typed posts in Settings → Experimental to post hazards.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (ui.postError != null) {
        Text(
            ui.postError,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Space.sm, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        TextButton(onClick = ui.onBackToPicker, enabled = !ui.posting) { Text("Back") }
        if (ui.canPost) {
            Button(onClick = ui.onPost, enabled = !ui.posting) { Text("Post") }
        }
    }
}
