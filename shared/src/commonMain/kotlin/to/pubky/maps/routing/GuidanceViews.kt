package to.pubky.maps.routing

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.search.formatDistance
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Space

/** A route guiding the user ([Directions.guiding]), and what they can do while it does. */
data class GuidanceUi(
    val directions: Directions,
    /** The place the route goes to, as its page calls it. */
    val placeName: String,
    /** When the user gets there at this pace ("14:32"); null while it is not known. */
    val arrival: String?,
    /** The map follows the user; false once they moved it themselves. */
    val following: Boolean,
    /** The map follows the user again. */
    val onRecenter: () -> Unit,
    /** Asks for a new route from the user's position at once: off the route, also after a new route was not found. */
    val onRouteAgain: () -> Unit,
    val onEnd: () -> Unit,
    /**
     * The routing server's credits and the link to report a map error, as under the route on its card;
     * all shown by [GuidanceBar]. Over the map, the guidance overlay hands it only those the map's
     * credit line under it lacks ([creditsBesideMap]).
     */
    val credits: List<AttributionLink>,
    /** Whether guidance speaks ([VoicePrompts]); null where the phone cannot speak, which shows no voice button. */
    val voice: Boolean? = null,
    /** Switches the voice on or off. */
    val onVoiceChange: (Boolean) -> Unit = {},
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
)

/** The banner's icon: the next step's turn, the place's pin on arrival, or the arrow for anything else. */
sealed interface GuidanceIcon {
    data class Step(
        val turn: Turn,
    ) : GuidanceIcon

    data object Arrived : GuidanceIcon

    /** Off the route, whatever is done about it. */
    data object OffRoute : GuidanceIcon

    /** Nothing to turn at: the user's place on the route is not known yet. */
    data object Other : GuidanceIcon
}

/**
 * What the banner says while [directions] guide the user to [placeName]: the next step ("150 m",
 * "Turn right onto Museumstrasse."), "Now" for it under 10 m, that they arrived, or that they are off
 * the route: a new route asked for, why none came (with a new route to ask for again), or, before
 * one is asked, a new route to ask for. Before their place on the route is known, that it is looked for.
 */
fun guidanceText(
    directions: Directions,
    placeName: String,
): GuidanceText {
    val found = directions.status as? RouteStatus.Found
    val progress = directions.progress
    if (found == null || progress == null) return GuidanceText("Finding your location…", null, GuidanceIcon.Other)
    val noNewRoute = directions.noNewRoute
    return when {
        progress.offRoute && directions.rerouting -> {
            GuidanceText("Finding a new route…", "You're about ${formatDistance(progress.offBy)} off the route", GuidanceIcon.OffRoute)
        }

        progress.offRoute && noNewRoute != null -> {
            GuidanceText("No new route", routeStatusText(directions.copy(status = noNewRoute)), GuidanceIcon.OffRoute, routeAgain = true)
        }

        progress.offRoute -> {
            GuidanceText(
                "You're off the route",
                "About ${formatDistance(progress.offBy)} from it",
                GuidanceIcon.OffRoute,
                routeAgain = true,
            )
        }

        progress.arrived -> {
            GuidanceText("You have arrived", placeName, GuidanceIcon.Arrived)
        }

        else -> {
            val step = progress.nextStep?.let { found.route.steps.getOrNull(it) }
            if (step == null) {
                GuidanceText(formatDistance(progress.metersLeft), "To $placeName", GuidanceIcon.Arrived, titleIsDistance = true)
            } else {
                val distance = if (progress.toNextStep < 10) "Now" else formatDistance(progress.toNextStep)
                GuidanceText(distance, step.instruction, GuidanceIcon.Step(step.turn), titleIsDistance = true)
            }
        }
    }
}

/** "12 min · 3.4 km": the time and the way left; null before the user's place on the route is known. */
fun guidanceLeftText(directions: Directions): String? {
    val progress = directions.progress ?: return null
    if (directions.status !is RouteStatus.Found) return null
    return "${durationText(progress.secondsLeft)} · ${formatDistance(progress.metersLeft)}"
}

/**
 * The banner on top of the map while a route guides the user, as Google Maps' and CoMaps' next-turn
 * banner: the turn's icon, how far it is, the server's sentence for it. What it says is read out when
 * the step or the state changes, not each time a distance does ([GuidanceText.titleIsDistance]).
 * The turn's icon grows with the distance beside it at a larger font size ([grownLike]), so it stays
 * as easy to make out at a glance as the words.
 */
@Composable
fun GuidanceBanner(
    ui: GuidanceUi,
    modifier: Modifier = Modifier,
) {
    val text = guidanceText(ui.directions, ui.placeName)
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.primary,
        contentColor = colors.onPrimary,
        shadowElevation = Elevation.raised,
    ) {
        Column(Modifier.padding(Space.lg)) {
            val titleStyle = MaterialTheme.typography.headlineSmall
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    text.icon.vector(ui.directions),
                    contentDescription = null,
                    modifier = Modifier.size(TURN_ICON_SIZE.grownLike(titleStyle.fontSize)),
                )
                Spacer(Modifier.width(Space.lg))
                Column(Modifier.weight(1f)) {
                    Text(
                        text.title,
                        style = titleStyle,
                        fontWeight = FontWeight.Medium,
                        modifier =
                            Modifier.semantics {
                                heading()
                                if (!text.titleIsDistance) liveRegion = LiveRegionMode.Polite
                            },
                    )
                    if (text.detail != null) {
                        Text(
                            text.detail,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { if (text.titleIsDistance) liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
            if (text.routeAgain) {
                Button(
                    onClick = ui.onRouteAgain,
                    modifier = Modifier.padding(top = Space.md),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.onPrimary, contentColor = colors.primary),
                ) { Text("Find a new route") }
            }
        }
    }
}

/**
 * The bar under the map while a route guides the user: the time and the way left and when they get
 * there, End, the routing server's credits under them while its route is on the map; over it at the
 * end, Re-centre once they moved the map away from where they are, and the voice's switch where the
 * phone can speak (a round button with a speaker, as Google Maps' sound button beside the map).
 * Re-centre's and End's icons grow with their words ([LabelIcon]), as every labelled button's do, so
 * End's cross does not shrink to a dot beside a large "End"; the voice's switch stays the size of the
 * map's other round buttons.
 */
@Composable
fun GuidanceBar(
    ui: GuidanceUi,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        if (!ui.following || ui.voice != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
                if (!ui.following) {
                    Button(onClick = ui.onRecenter) {
                        LabelIcon(AppIcons.Navigation)
                        Spacer(Modifier.width(Space.sm))
                        Text("Re-centre")
                    }
                }
                if (ui.voice != null) VoiceSwitch(ui.voice, ui.onVoiceChange)
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MapSurfaces.control,
            border = MapSurfaces.edge,
            shadowElevation = Elevation.raised,
        ) {
            Column(Modifier.padding(start = Space.lg, end = Space.md, top = Space.md, bottom = Space.md)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        val left = guidanceLeftText(ui.directions)
                        Text(
                            left ?: ui.directions.mode.phrase
                                .replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        val arrival = ui.arrival?.takeIf { left != null }
                        Text(
                            if (arrival != null) "Arrive at $arrival · ${ui.placeName}" else ui.placeName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(Space.md))
                    OutlinedButton(onClick = ui.onEnd) {
                        LabelIcon(AppIcons.Close)
                        Spacer(Modifier.width(Space.sm))
                        Text("End")
                    }
                }
                if (ui.directions.status is RouteStatus.Found) RouteCredits(ui.credits)
            }
        }
    }
}

/**
 * The route's [credits] that the map's own credit line ([mapCredits]) does not show already (the
 * same name and address). Guidance draws that line right under its bar, so OpenStreetMap's credit, which both
 * name, shows once and the bar keeps the routing server and Report a map error (FOSSGIS' terms ask
 * for the OSM credit and that link on screen, not for the credit twice). Google Maps' and CoMaps'
 * navigation show no credits on their bars; the route card keeps them all, as a place sheet at its
 * top stop covers the map's line.
 */
fun creditsBesideMap(
    credits: List<AttributionLink>,
    mapCredits: List<AttributionLink>,
): List<AttributionLink> = credits.filterNot { it in mapCredits }

/** Guidance's voice on or off: TalkBack reads it as the switch "Voice guidance", on or off. */
@Composable
private fun VoiceSwitch(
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
            Icon(if (on) AppIcons.VolumeUp else AppIcons.VolumeOff, contentDescription = null)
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
        GuidanceIcon.Arrived -> AppIcons.Place
        GuidanceIcon.OffRoute -> AppIcons.WrongLocation
        GuidanceIcon.Other -> AppIcons.Navigation
    }
