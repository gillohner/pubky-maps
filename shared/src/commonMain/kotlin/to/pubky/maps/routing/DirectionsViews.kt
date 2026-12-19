package to.pubky.maps.routing

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.search.SearchBarHeight
import to.pubky.maps.search.formatDistance
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.SkeletonBar
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget

/** Route planning: the directions between a place and the user (or a chosen start), and what the user can do with them. */
data class DirectionsUi(
    val directions: Directions,
    val onMode: (TravelMode) -> Unit,
    /** Shows the step at this index of the list on the map. */
    val onStep: (Int) -> Unit,
    /** Leaves route planning for the place's page: Back in the route panel. */
    val onClose: () -> Unit,
    /** Swaps the route's start and destination ([Directions.reversed]). */
    val onSwap: () -> Unit,
    /** Asks again: for the route after a failure, for the position when it was missing. */
    val onRetry: () -> Unit,
    /** Opens the app's system settings, where location access is turned on; null where they cannot be opened. */
    val onOpenSettings: (() -> Unit)?,
    /** Opens the phone's location setting, where location is turned on; null where it cannot be opened. */
    val onTurnOnLocation: (() -> Unit)? = null,
    /** The found route guides the user ([DirectionsController.startGuidance]); null: the sheet has no Start. */
    val onStart: (() -> Unit)? = null,
    /**
     * Opens the search for the route's other end than the place (its start, or its end once the
     * directions are swapped); null: that end cannot be changed.
     */
    val onChooseOther: (() -> Unit)? = null,
    /** Opens the search for another place in this place's stead; null: that end cannot be changed. */
    val onChoosePlace: (() -> Unit)? = null,
    /** Hands the found route as a GPX file ([routeGpxFile]) to another app; null: More has no Share as GPX file. */
    val onShareGpx: ((SharedFile) -> Unit)? = null,
    /** When the found route gets there if the user leaves now ("14:32"); null while it is not known. */
    val arrival: String? = null,
    /** Offline mode is on: a route no server was asked for says routes need a connection. */
    val offlineMode: Boolean = false,
    val onTurnOffOfflineMode: () -> Unit = {},
    /** Opens the map's Map data panel, which names the routing server; null: More has no Map data. */
    val onOpenMapData: (() -> Unit)? = null,
    /** Opens OpenStreetMap's page for reporting a wrong road; null: More has no Report a map error. */
    val onReportMapError: (() -> Unit)? = null,
)

/**
 * The route panel, in the search bar's place while directions are open: Back, the route's two ends on
 * one line ("Your location → Kunsthaus"; a tap on an end opens the search for that end), the button
 * that swaps them, and the tabs Car, Bike and Walk. The ends go on two lines when their names do not
 * fit on one (a long name, a large font).
 */
@Composable
fun RoutePanel(
    ui: DirectionsUi,
    placeName: String,
    modifier: Modifier = Modifier,
) {
    val directions = ui.directions
    val ends = routeEnds(directions, placeName)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Column {
            // Back and the swap at the panel's edges, as the search bar's own buttons are.
            Row(Modifier.heightIn(min = SearchBarHeight), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ui.onClose) { Icon(AppIcons.ArrowBack, contentDescription = "Back") }
                RouteEndsLine(Modifier.weight(1f)) {
                    RouteEnd(
                        name = ends.from,
                        spoken = "Start: ${ends.from}",
                        tapLabel = chooseEndText(start = true),
                        onClick = if (ends.placeIsTo) ui.onChooseOther else ui.onChoosePlace,
                    )
                    LabelIcon(AppIcons.ArrowForward, Modifier.padding(horizontal = Space.xs))
                    RouteEnd(
                        name = ends.to,
                        spoken = "Destination: ${ends.to}",
                        tapLabel = chooseEndText(start = false),
                        onClick = if (ends.placeIsTo) ui.onChoosePlace else ui.onChooseOther,
                    )
                }
                IconButton(onClick = ui.onSwap) { Icon(AppIcons.SwapHoriz, contentDescription = "Swap start and destination") }
            }
            ModeTabs(directions.mode, ui.onMode)
        }
    }
}

/**
 * The route's start, an arrow and its end ([content], in that order): on one line where both names fit
 * on it whole, else the start on a first line and the arrow and the end on a second, each name cut with
 * an ellipsis only where it does not fit a line of its own.
 */
@Composable
private fun RouteEndsLine(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier) { (from, arrow, to), constraints ->
        // In the panel's row, which shares out a bounded width.
        require(constraints.hasBoundedWidth) { "RouteEndsLine needs a bounded width" }
        val width = constraints.maxWidth
        val arrowPlaced = arrow.measure(Constraints())
        val oneLine = from.maxIntrinsicWidth(Constraints.Infinity) + arrowPlaced.width + to.maxIntrinsicWidth(Constraints.Infinity) <= width
        val fromPlaced = from.measure(Constraints(maxWidth = width))
        val toPlaced = to.measure(Constraints(maxWidth = (width - arrowPlaced.width).coerceAtLeast(0)))
        if (oneLine) {
            val height = maxOf(fromPlaced.height, toPlaced.height, arrowPlaced.height)
            layout(width, height) {
                fromPlaced.placeRelative(0, (height - fromPlaced.height) / 2)
                arrowPlaced.placeRelative(fromPlaced.width, (height - arrowPlaced.height) / 2)
                toPlaced.placeRelative(fromPlaced.width + arrowPlaced.width, (height - toPlaced.height) / 2)
            }
        } else {
            val second = maxOf(toPlaced.height, arrowPlaced.height)
            layout(width, fromPlaced.height + second) {
                fromPlaced.placeRelative(0, 0)
                arrowPlaced.placeRelative(0, fromPlaced.height + (second - arrowPlaced.height) / 2)
                toPlaced.placeRelative(arrowPlaced.width, fromPlaced.height + (second - toPlaced.height) / 2)
            }
        }
    }
}

/** One end of the route in the panel: its name on one line, a 48 dp target that opens the search for it. */
@Composable
private fun RouteEnd(
    name: String,
    spoken: String,
    tapLabel: String,
    onClick: (() -> Unit)?,
) {
    Box(
        Modifier
            .sizeIn(minWidth = TouchTarget, minHeight = TouchTarget)
            .clip(MaterialTheme.shapes.small)
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClickLabel = tapLabel, onClick = onClick).semantics {
                        contentDescription =
                            spoken
                    }
                } else {
                    // Without a search for it the end is only named: one thing for TalkBack to read.
                    Modifier.clearAndSetSemantics { contentDescription = spoken }
                },
            )
            // Narrow, so "Your location" and a name of two words share a phone's one line.
            .padding(horizontal = Space.xs),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The line under the tab picked, as Material's primary tabs draw it: as wide as the tab's icon and word. */
private val TabIndicatorHeight = 3.dp
private val TabIndicatorMinWidth = 24.dp

/**
 * Where the line under the tabs is drawn, in pixels from the first tab's side: its start and its width. [position] is the index
 * of the tab picked, a fraction on the way from one tab to the next; [contentWidths] is each tab's
 * icon and word as measured. The line is centred under the tab and as wide as its content (at least
 * [minWidth], at most the tab), and on the way between two tabs its width goes from one's to the
 * other's.
 */
internal fun tabLine(
    position: Float,
    contentWidths: List<Float>,
    tabWidth: Float,
    minWidth: Float,
): Pair<Float, Float> {
    val last = contentWidths.lastIndex
    val at = position.coerceIn(0f, last.toFloat())
    val from = at.toInt().coerceAtMost(last)
    val to = (from + 1).coerceAtMost(last)
    val fraction = at - from

    fun width(index: Int) = contentWidths[index].coerceIn(minWidth.coerceAtMost(tabWidth), tabWidth)
    val width = width(from) + (width(to) - width(from)) * fraction
    // The centre follows the spring as it is, past the end tab too, as the old line's slide did.
    val centre = tabWidth * (position + 0.5f)
    return (centre - width / 2) to width
}

/**
 * Car, Bike and Walk as tabs: the mode picked in the app's colour over a line that slides to it and
 * takes the picked tab's width, so a larger font's wider word is underlined in full. TalkBack reads
 * each as a tab, selected or not. The line is drawn from the tabs' measured widths and the slide's
 * value in the draw phase, so a change of mode composes nothing again on each frame and the first
 * frame already draws the line at its width.
 */
@Composable
private fun ModeTabs(
    selected: TravelMode,
    onMode: (TravelMode) -> Unit,
) {
    val modes = TravelMode.entries
    val contentWidths = remember { mutableStateListOf(*Array(modes.size) { 0f }) }
    val position = animateFloatAsState(modes.indexOf(selected).toFloat(), Motion.spatialFast(), label = "indicator")
    val color = MaterialTheme.colorScheme.primary
    Box(Modifier.fillMaxWidth().padding(horizontal = Space.sm)) {
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            modes.forEachIndexed { index, mode ->
                ModeTab(
                    mode,
                    selected = mode == selected,
                    onMode = onMode,
                    onContentWidth = { contentWidths[index] = it.toFloat() },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .height(TabIndicatorHeight)
                .drawBehind {
                    val (start, width) = tabLine(position.value, contentWidths, size.width / modes.size, TabIndicatorMinWidth.toPx())
                    // Drawing does not mirror as the Row does: right to left, Car is the right-hand tab.
                    val left = if (layoutDirection == LayoutDirection.Rtl) size.width - start - width else start
                    drawRoundRect(color, Offset(left, 0f), Size(width, size.height), CornerRadius(size.height / 2))
                },
        )
    }
}

/** One mode's tab: its icon, which grows with its word at a larger font size as every labelled button's, and its word. */
@Composable
private fun ModeTab(
    mode: TravelMode,
    selected: Boolean,
    onMode: (TravelMode) -> Unit,
    onContentWidth: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val color =
        animateColorAsState(
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            Motion.effects(),
            label = "tab",
        )
    Row(
        modifier
            .heightIn(min = TouchTarget)
            .clip(MaterialTheme.shapes.small)
            .selectable(selected = selected, role = Role.Tab, onClick = { onMode(mode) })
            .padding(bottom = TabIndicatorHeight)
            // The icon and the word are drawn in one colour, which the layer tints on the way to the other.
            .graphicsLayer { colorFilter = ColorFilter.tint(color.value) },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The icon and the word as one, so the line under the tab can take their width.
        Row(Modifier.onSizeChanged { onContentWidth(it.width) }, verticalAlignment = Alignment.CenterVertically) {
            LabelIcon(mode.icon)
            Spacer(Modifier.width(Space.sm))
            Text(mode.label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
        }
    }
}

/** The new line slides up into place as the old one fades: a route's next turn, the step shown on the map. */
internal fun turnSlide(): ContentTransform =
    (slideInVertically(Motion.spatial()) { it / 2 } + fadeIn(Motion.effects())) togetherWith fadeOut(Motion.effectsFast())

/** What the route sheet's header shows. */
private enum class HeaderPart { Step, Summary, Loading, Notice }

/**
 * The top of the route sheet (a phone's lowest stop) and of the route's side panel: a found route's
 * time and length, when it gets there, **Start** (a route from the user's position to the place) and
 * **More** (Share as GPX file, Map data, Report a map error). While a route is asked for, grey bars
 * stand for its time; without one, one line says what is in the way, with the one action that helps
 * ([routeNotice]). With [stepShown] (the phone sheet at its lowest stop after a tap on a step) the
 * step the map marks takes the time's place, with the way to the previous and the next one. The
 * parts cross-fade; a new route's time is read out.
 */
@Composable
fun RouteHeader(
    ui: DirectionsUi,
    placeName: String,
    modifier: Modifier = Modifier,
    stepShown: Boolean = false,
) {
    val directions = ui.directions
    val found = directions.status as? RouteStatus.Found
    val marked = directions.shownStep?.takeIf { stepShown && directions.markedStep != null }
    val part =
        when {
            marked != null -> HeaderPart.Step
            found != null -> HeaderPart.Summary
            directions.status == RouteStatus.Finding -> HeaderPart.Loading
            else -> HeaderPart.Notice
        }
    AnimatedContent(
        // Each part carries the directions it shows, so the one that leaves fades out as it was.
        targetState = part to ui,
        modifier = modifier.fillMaxWidth(),
        // The sheet moves to the header's new height itself.
        transitionSpec = { (fadeIn(Motion.effects()) togetherWith fadeOut(Motion.effectsFast())).using(null) },
        // The same part with other directions (another step, a new arrival time) changes in place.
        contentKey = { it.first },
        label = "route header",
    ) { (shown, shownUi) ->
        val shownDirections = shownUi.directions
        Box(Modifier.fillMaxWidth().padding(start = Space.lg, end = Space.xs, bottom = Space.md)) {
            when (shown) {
                HeaderPart.Step -> {
                    val step = shownDirections.markedStep
                    val index = shownDirections.shownStep
                    if (step != null && index != null) {
                        StepPreview(step, shownDirections.stepIcon(step.turn), index, shownDirections.steps.size, shownUi.onStep)
                    }
                }

                HeaderPart.Summary -> {
                    (shownDirections.status as? RouteStatus.Found)?.let { RouteSummary(shownUi, it.route, placeName) }
                }

                HeaderPart.Loading -> {
                    RouteLoading()
                }

                HeaderPart.Notice -> {
                    RouteNoticeLine(shownUi)
                }
            }
        }
    }
}

/** A found route's time and length over its arrival time, beside Start and More: under them when they do not fit beside it on one line. */
@Composable
private fun RouteSummary(
    ui: DirectionsUi,
    route: Route,
    placeName: String,
) {
    val directions = ui.directions
    val start = ui.onStart?.takeIf { directions.canGuide }
    val gpx = ui.onShareGpx?.takeIf { directions.hasGpxLine }
    val more = gpx != null || ui.onOpenMapData != null || ui.onReportMapError != null
    NoteWithAction(
        note = {
            Column(Modifier.heightIn(min = TouchTarget).padding(end = Space.sm), verticalArrangement = Arrangement.Center) {
                // A new route's time is read out; the arrival under it moves on with the clock, unread.
                Text(
                    routeSummaryText(route),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                ui.arrival?.let {
                    Text(arrivalLine(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        action =
            if (start == null && !more) {
                null
            } else {
                {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (start != null) {
                            Button(onClick = start) {
                                LabelIcon(AppIcons.Navigation)
                                Spacer(Modifier.width(Space.sm))
                                Text("Start")
                            }
                        }
                        if (more) RouteMore(ui, gpx, placeName) else Spacer(Modifier.width(Space.md))
                    }
                }
            },
    )
}

/**
 * **More** on a found route: Share as GPX file (a route with a line to write), Map data (the routing
 * server's credit) and Report a map error. The file is written off the main thread: a long car route
 * has tens of thousands of points; a second tap while it is written opens no second share sheet.
 */
@Composable
private fun RouteMore(
    ui: DirectionsUi,
    shareGpx: ((SharedFile) -> Unit)?,
    placeName: String,
) {
    var open by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var writing by remember { mutableStateOf<Job?>(null) }
    val directions = ui.directions
    Box {
        IconButton(onClick = { open = true }) { Icon(AppIcons.MoreVert, contentDescription = "More") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (shareGpx != null) {
                DropdownMenuItem(
                    text = { Text("Share as GPX file") },
                    onClick = {
                        open = false
                        if (writing?.isActive != true) {
                            writing =
                                scope.launch {
                                    withContext(Dispatchers.Default) { routeGpxFile(placeName, directions) }?.let(shareGpx)
                                }
                        }
                    },
                )
            }
            ui.onOpenMapData?.let { openMapData ->
                DropdownMenuItem(
                    text = { Text("Map data") },
                    onClick = {
                        open = false
                        openMapData()
                    },
                )
            }
            ui.onReportMapError?.let { report ->
                DropdownMenuItem(
                    text = { Text("Report a map error") },
                    onClick = {
                        open = false
                        report()
                    },
                )
            }
        }
    }
}

/**
 * Grey bars in the shape of a route's time and arrival, each in a line of that text's own height, so
 * the sheet's lowest stop does not move when the route comes. TalkBack hears "Loading…" once.
 */
@Composable
private fun RouteLoading() {
    Column(
        Modifier.heightIn(min = TouchTarget).clearAndSetSemantics { contentDescription = LOADING },
        verticalArrangement = Arrangement.Center,
    ) {
        Box(contentAlignment = Alignment.CenterStart) {
            Text(" ", style = MaterialTheme.typography.titleLarge)
            SkeletonBar(Modifier.width(144.dp), height = 20.dp)
        }
        Box(contentAlignment = Alignment.CenterStart) {
            Text(" ", style = MaterialTheme.typography.bodyMedium)
            SkeletonBar(Modifier.width(96.dp))
        }
    }
}

/** What is in the way of a route, on one line, with the one action that helps beside it (under it when they do not fit). */
@Composable
private fun RouteNoticeLine(ui: DirectionsUi) {
    val notice =
        routeNotice(
            ui.directions,
            offlineMode = ui.offlineMode,
            canOpenSettings = ui.onOpenSettings != null,
            canTurnOnLocation = ui.onTurnOnLocation != null,
        ) ?: return
    val onAction: (() -> Unit)? =
        when (notice.action) {
            RouteAction.OpenLocationAccess -> ui.onOpenSettings
            RouteAction.AskLocationAccess, RouteAction.TryAgain -> ui.onRetry
            RouteAction.TurnOnLocation -> ui.onTurnOnLocation
            RouteAction.TurnOffOfflineMode -> ui.onTurnOffOfflineMode
            null -> null
        }
    NoteWithAction(
        note = {
            Box(Modifier.heightIn(min = TouchTarget).padding(end = Space.md), contentAlignment = Alignment.CenterStart) {
                Text(
                    notice.text,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        },
        action =
            notice.action?.takeIf { onAction != null }?.let { action ->
                { TextButton(onClick = { onAction?.invoke() }, modifier = Modifier.padding(end = Space.sm)) { Text(action.label) } }
            },
    )
}

/**
 * The step the map marks ([Directions.markedStep], at [index] of [count], with its [icon]), with
 * buttons to the previous and the next one, as Google Maps' step preview: at a phone sheet's lowest
 * stop the user goes through the steps on the map without raising the sheet to the list. A new step
 * slides in and is read out.
 */
@Composable
private fun StepPreview(
    step: RouteStep,
    icon: ImageVector,
    index: Int,
    count: Int,
    onStep: (Int) -> Unit,
) {
    val words: @Composable (Modifier) -> Unit = { modifier ->
        AnimatedContent(
            targetState = Triple(index, step, icon),
            modifier = modifier,
            transitionSpec = { turnSlide() },
            contentKey = { it.first },
            label = "step",
        ) { (shownIndex, shownStep, shownIcon) ->
            Row(Modifier.heightIn(min = TouchTarget), verticalAlignment = Alignment.CenterVertically) {
                Icon(shownIcon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(Space.lg))
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                    Text(shownStep.instruction, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stepPositionText(shownIndex, count, shownStep.meters),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    val buttons: @Composable () -> Unit = {
        IconButton(onClick = { onStep(index - 1) }, enabled = index > 0) {
            Icon(AppIcons.ChevronLeft, contentDescription = "Previous step")
        }
        IconButton(onClick = { onStep(index + 1) }, enabled = index < count - 1) {
            Icon(AppIcons.ChevronRight, contentDescription = "Next step")
        }
    }
    // From a font size of 130 % the buttons go under the step, at the end: beside it they would leave a
    // street's name a column so narrow that it breaks inside the name.
    if (LocalDensity.current.fontScale >= LARGE_FONT_SCALE) {
        Column {
            words(Modifier.fillMaxWidth())
            Row(Modifier.align(Alignment.End)) { buttons() }
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            words(Modifier.weight(1f))
            buttons()
        }
    }
}

/** From this font scale on, a line of words and the buttons beside it are stacked. */
private const val LARGE_FONT_SCALE = 1.3f

/**
 * The steps of the [directions]' route: each with its icon ([Directions.stepIcon]), its sentence and
 * how far the route then goes. A tap on a step shows it on the map ([onStep]), as in Google Maps'
 * steps; the tapped one ([Directions.shownStep]) is highlighted while the map marks it.
 */
@Composable
fun RouteStepList(
    directions: Directions,
    onStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        val shown = directions.shownStep
        directions.steps.forEachIndexed { i, step ->
            val tapped = i == shown
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (tapped) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .clickable(onClickLabel = "Show on map") { onStep(i) }
                    .semantics(mergeDescendants = true) { selected = tapped }
                    .padding(horizontal = Space.lg, vertical = Space.md),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    directions.stepIcon(step.turn),
                    contentDescription = null,
                    tint = if (tapped) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(Space.lg))
                Column(Modifier.weight(1f)) {
                    Text(step.instruction, style = MaterialTheme.typography.bodyLarge)
                    // Below 5 m the distance would read "0 m".
                    if (step.meters >= 5) {
                        Text(
                            formatDistance(step.meters),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** The test tag of [RouteStepsLoading]'s rows. */
const val ROUTE_STEPS_LOADING = "route-steps-loading"

/** How many grey rows stand for a route's steps while no earlier route says how many there were. */
private const val LOADING_STEPS = 6

/**
 * Grey rows in the place of a route's steps while another route is asked for (another mode, the swap,
 * another start): one row for each of the [previous] route's steps, as high as that step's row was,
 * so the sheet or the panel keeps its height and its stops until the new steps come. The route's
 * header says "Loading…" for both; these rows are silent.
 */
@Composable
fun RouteStepsLoading(
    previous: List<RouteStep>,
    modifier: Modifier = Modifier,
) {
    val rows: List<RouteStep?> = previous.ifEmpty { List(LOADING_STEPS) { null } }
    // Nothing for TalkBack to read; the tag is for the tests that watch the rows stay and go.
    Column(modifier.clearAndSetSemantics { testTag = ROUTE_STEPS_LOADING }) {
        for (step in rows) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.md), verticalAlignment = Alignment.Top) {
                Box(Modifier.size(STEP_ICON_SIZE).clip(CircleShape).background(MapSurfaces.skeleton))
                Spacer(Modifier.width(Space.lg))
                Column(Modifier.weight(1f)) {
                    Box(contentAlignment = Alignment.CenterStart) {
                        // The step's own sentence, unseen, holds the row's height.
                        Text(step?.instruction ?: " ", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.alpha(0f))
                        SkeletonBar(Modifier.fillMaxWidth(0.7f))
                    }
                    if (step == null || step.meters >= 5) {
                        Box(contentAlignment = Alignment.CenterStart) {
                            Text(" ", style = MaterialTheme.typography.bodyMedium)
                            SkeletonBar(Modifier.width(48.dp))
                        }
                    }
                }
            }
        }
    }
}

/** A step's icon in the list, as Material's icons are. */
private val STEP_ICON_SIZE = 24.dp
