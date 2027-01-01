package to.pubky.maps.routing

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.place.httpLink
import to.pubky.maps.search.SearchBarHeight
import to.pubky.maps.search.formatDistance
import to.pubky.maps.tracks.ShareGpxDialog
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.rememberShareCooldown
import to.pubky.maps.ui.ActionTooltip
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.DragHandleBox
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.KeepFocusClearOfEdgeFade
import to.pubky.maps.ui.LABEL_ICON_SIZE
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.SkeletonBar
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.rememberLongestWordWidthPx
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.ui.reorderAccessibilityActions
import to.pubky.maps.ui.verticalScrollEdgeFade
import kotlin.time.Clock
import kotlin.time.Instant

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
    /** Opens the search to add an intermediate stop; null: Add stop is not offered. */
    val onAddStop: (() -> Unit)? = null,
    /** Opens the search to replace the intermediate stop at this index; null: stop rows are not editable. */
    val onReplaceStop: ((Int) -> Unit)? = null,
    /** Removes the intermediate stop at this index. */
    val onRemoveStop: ((Int) -> Unit)? = null,
    /** Moves an intermediate stop from one index to another. */
    val onMoveStop: ((from: Int, to: Int) -> Unit)? = null,
    /** Reorders 3+ intermediate stops using `/optimized_route`; null when not offered. */
    val onOptimizeStops: (() -> Unit)? = null,
    /** External map apps to open this route in (with stops when supported). */
    val openIn: List<OpenInAction> = emptyList(),
    /** Opens one [OpenInAction] from More. */
    val onOpenIn: (OpenInAction) -> Unit = {},
    /** Clock arrival time for each leg in order (intermediate stops then final destination). */
    val legArrivals: List<String> = emptyList(),
    /** Selects a public transport trip from the list or preview pager. */
    val onSelectTransitTrip: (Int) -> Unit = {},
    /** Opens the detailed trip page for the trip at this index. */
    val onOpenTransitTrip: (Int) -> Unit = {},
    /** Closes the detailed trip page back to the trip list. */
    val onCloseTransitTrip: () -> Unit = {},
    /** Opens the full vehicle run view for [leg]. */
    val onOpenTransitLegRun: (TransitLeg) -> Unit = {},
    /** Closes the full vehicle run view back to the trip page. */
    val onCloseTransitRun: () -> Unit = {},
    /** Moves the map to [stop] from the trip page or full run view. */
    val onFocusTransitStop: (TransitStopPoint) -> Unit = {},
    /** Fits the map to [leg] from the trip page. */
    val onFocusTransitLeg: (TransitLeg) -> Unit = {},
    /** Opens the place page for [stop] (in [mode]). */
    val onOpenTransitStopPlace: (TransitStopPoint, TransitLegMode?) -> Unit = { _, _ -> },
    /** Updates the Depart at / Arrive by choice for Transit. */
    val onTransitTime: (TransitTimeChoice) -> Unit = {},
    /** Loads earlier public transport connections. */
    val onEarlierTransit: () -> Unit = {},
    /** Loads later public transport connections. */
    val onLaterTransit: () -> Unit = {},
    /** Clock time used to format relative Transit dates; defaults to `Clock.System.now()`. */
    val transitNow: Instant? = null,
    /** Whether the found route for [placeName] is already saved on this phone. */
    val isRouteSaved: (placeName: String) -> Boolean = { false },
    /** Saves or removes the found route for [placeName] on this phone; null hides Save. */
    val onSaveRoute: ((placeName: String) -> Unit)? = null,
    /** Switches back to the direct route when an LEZ bypass detour is active. */
    val onUseDirectRoute: (() -> Unit)? = null,
    /** Switches from a blocked direct route to an offered LEZ bypass detour. */
    val onUseEmissionBypass: (() -> Unit)? = null,
    /** Opens Park & Ride search outside the blocked destination emission zone. */
    val onParkAndRide: (() -> Unit)? = null,
)

/** Test tag of a stop row's drag handle in the multi-stop route panel. */
const val STOP_DRAG_HANDLE = "stop-drag-handle"

private val WAYPOINTS_LIST_MAX_HEIGHT = 256.dp
private val WAYPOINTS_LIST_MIN_HEIGHT = 88.dp

/** One stop at a time: the least the list keeps where Route options takes a row of its own. */
private val WAYPOINTS_LIST_MIN_HEIGHT_WITH_OPTIONS = TouchTarget
private val WAYPOINTS_CHROME_RESERVE = 264.dp
private val STOP_BADGE_SIZE = 24.dp

/**
 * The route panel, in the search bar's place while directions are open: Back, the route's two ends on
 * one line ("Your location → Kunsthaus"; a tap on an end opens the search for that end), or a short
 * reorderable list when intermediate stops are added, the button that swaps them, and the tabs Car,
 * Bike, Walk and Transit. Car also has Route options when they are provided. The ends go on two lines
 * when their names do not fit on one (a long name, a large font).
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
            if (directions.stops.isEmpty() || directions.mode == TravelMode.Transit) {
                // Back at the start and Swap / Add stop at the end, as the search bar's own buttons are.
                RouteEndsRow(
                    back = { IconButton(onClick = ui.onClose) { Icon(AppIcons.ArrowBack, contentDescription = "Back") } },
                    from = {
                        RouteEnd(
                            name = ends.from,
                            spoken = "Start: ${ends.from}",
                            tapLabel = chooseEndText(start = true),
                            onClick = if (ends.placeIsTo) ui.onChooseOther else ui.onChoosePlace,
                        )
                    },
                    arrow = { LabelIcon(AppIcons.ArrowForward, Modifier.padding(horizontal = Space.xs)) },
                    to = {
                        RouteEnd(
                            name = ends.to,
                            spoken = "Destination: ${ends.to}",
                            tapLabel = chooseEndText(start = false),
                            onClick = if (ends.placeIsTo) ui.onChoosePlace else ui.onChooseOther,
                        )
                    },
                    actions = {
                        Row {
                            IconButton(onClick = ui.onSwap) {
                                Icon(AppIcons.SwapHoriz, contentDescription = "Swap start and destination")
                            }
                            ui.onAddStop?.let { addStop ->
                                IconButton(onClick = addStop) { Icon(AppIcons.Add, contentDescription = "Add stop") }
                            }
                        }
                    },
                )
            } else {
                StopsRoutePanelContent(directions, ends, ui)
            }
            val hasRouteOptions = directions.mode == TravelMode.Car && LocalRouteOptions.current != null
            ModeTabs(
                selected = directions.mode,
                onMode = ui.onMode,
                bottomPadding = if (hasRouteOptions) 0.dp else Space.sm,
            )
            if (hasRouteOptions) {
                LocalRouteOptions.current?.let { RouteOptionsRow(it) }
            }
        }
    }
}

private data class IndexedStop(
    val key: String,
    val stop: RouteStop,
)

private data class DragStopOrder(
    val from: List<IndexedStop>,
    val order: List<IndexedStop>,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StopsRoutePanelContent(
    directions: Directions,
    ends: RouteEnds,
    ui: DirectionsUi,
) {
    val items =
        remember(directions.stops) {
            val counts = HashMap<String, Int>()
            directions.stops.map { stop ->
                val seen = counts[stop.placeUri] ?: 0
                counts[stop.placeUri] = seen + 1
                IndexedStop("stop:${stop.placeUri}:$seen", stop)
            }
        }
    val stored by rememberUpdatedState(items)
    val moveStop by rememberUpdatedState(ui.onMoveStop)
    var dragged by remember { mutableStateOf<DragStopOrder?>(null) }
    val shown = dragged?.takeIf { it.from == items }?.order ?: items
    LaunchedEffect(items) { if (dragged?.from != items) dragged = null }
    val haptics = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    val reorder =
        rememberReorderableLazyListState(listState) { from, to ->
            val order = dragged?.takeIf { it.from == stored }?.order ?: stored
            val fromIndex = order.indexOfFirst { it.key == from.key }
            val toIndex = order.indexOfFirst { it.key == to.key }
            if (fromIndex >= 0 && toIndex >= 0) {
                dragged = DragStopOrder(stored, order.toMutableList().apply { add(toIndex, removeAt(fromIndex)) })
                haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
            }
        }
    val canDrag = shown.size > 1 && ui.onMoveStop != null
    // The list's edge fade steps aside while a stop is held: the held row, or the list scrolling under
    // it, passes an edge and was drawn see-through there.
    val fadeStrength by animateFloatAsState(if (reorder.isAnyItemDragging) 0f else 1f, Motion.effects(), label = "waypointsEdgeFade")
    val density = LocalDensity.current
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    // Short/landscape screens (e.g. 360 dp tall) shrink the scrollable waypoints list so the route
    // summary and Start stay visible in the side panel below instead of collapsing to a strip.
    val hasRouteOptions = directions.mode == TravelMode.Car && LocalRouteOptions.current != null
    val chromeReserve = if (hasRouteOptions) WAYPOINTS_CHROME_RESERVE + TouchTarget else WAYPOINTS_CHROME_RESERVE
    val minListHeight = if (hasRouteOptions) WAYPOINTS_LIST_MIN_HEIGHT_WITH_OPTIONS else WAYPOINTS_LIST_MIN_HEIGHT
    val maxListHeight = WAYPOINTS_LIST_MAX_HEIGHT * density.fontScale.coerceIn(1f, 1.3f)
    val waypointsMaxHeight =
        if (windowHeightPx > 0) {
            val safeVerticalPx = WindowInsets.safeDrawing.getTop(density) + WindowInsets.safeDrawing.getBottom(density)
            val usableHeightDp = with(density) { (windowHeightPx - safeVerticalPx).coerceAtLeast(0).toDp() }
            (usableHeightDp - chromeReserve).coerceIn(minListHeight, maxListHeight)
        } else {
            maxListHeight
        }
    val leadingSize = stopBadgeSize()
    val bodyLarge = MaterialTheme.typography.bodyLarge
    // The widest word of any row's name: the least room a row needs after its icon.
    val longestWordPx =
        rememberLongestWordWidthPx(
            remember(ends.from, ends.to, directions.stops, bodyLarge) {
                (listOf(ends.from, ends.to) + directions.stops.map { it.name }).map { it to bodyLarge }
            },
        )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Swap goes under the list, at the end, when a word of a row would not fit between Back and Swap
        // (200 % font on a split screen, where "Kunsthaus" was cut to "Kunsth"), as it does without stops.
        // Each part rounded as the row's layout rounds it.
        val rowLeadPx = with(density) { Space.xs.roundToPx() * 2 + leadingSize.roundToPx() + Space.sm.roundToPx() }
        val besideListPx = constraints.maxWidth - with(density) { TouchTarget.roundToPx() * 2 }
        val swapBeside = rowLeadPx + longestWordPx <= besideListPx
        Row(Modifier.fillMaxWidth().padding(top = Space.xs), verticalAlignment = Alignment.Top) {
            IconButton(onClick = ui.onClose) { Icon(AppIcons.ArrowBack, contentDescription = "Back") }
            Column(Modifier.weight(1f)) {
                // Faded at the edge the list is cut at, so stops or a destination below the height cap
                // (a large font, a landscape phone) show that the list scrolls.
                KeepFocusClearOfEdgeFade {
                    LazyColumn(
                        state = listState,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = waypointsMaxHeight)
                                .verticalScrollEdgeFade(listState, strength = { fadeStrength }),
                    ) {
                        item(key = "waypoint-start") {
                            WaypointEndRow(
                                name = ends.from,
                                spoken = "Start: ${ends.from}",
                                tapLabel = chooseEndText(start = true),
                                onClick = if (ends.placeIsTo) ui.onChooseOther else ui.onChoosePlace,
                                leadingSize = leadingSize,
                                leading = { WaypointStartIcon(directions.from == null && !directions.reversed) },
                            )
                        }
                        shown.forEachIndexed { index, indexed ->
                            item(key = indexed.key) {
                                ReorderableItem(reorder, key = indexed.key, enabled = canDrag) { dragging ->
                                    val itemKey = indexed.key
                                    val drop: () -> Unit = {
                                        val order = dragged?.takeIf { it.from == stored }?.order
                                        val fromIdx = stored.indexOfFirst { it.key == itemKey }
                                        val toIdx = order?.indexOfFirst { it.key == itemKey } ?: -1
                                        if (fromIdx >= 0 && toIdx >= 0 && fromIdx != toIdx) {
                                            moveStop?.invoke(fromIdx, toIdx)
                                        } else {
                                            dragged = null
                                        }
                                    }
                                    val lift = { _: Offset -> haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
                                    StopWaypointRow(
                                        position = index + 1,
                                        stop = indexed.stop,
                                        dragging = dragging,
                                        canMoveUp = index > 0 && ui.onMoveStop != null,
                                        canMoveDown = index < shown.lastIndex && ui.onMoveStop != null,
                                        onMoveUp = { ui.onMoveStop?.invoke(index, index - 1) ?: Unit },
                                        onMoveDown = { ui.onMoveStop?.invoke(index, index + 1) ?: Unit },
                                        onClick = ui.onReplaceStop?.let { replace -> { replace(index) } },
                                        onRemove = ui.onRemoveStop?.let { remove -> { remove(index) } },
                                        rowDrag = Modifier.longPressDraggableHandle(canDrag, onDragStarted = lift, onDragStopped = drop),
                                        handle =
                                            if (canDrag) {
                                                Modifier.draggableHandle(onDragStarted = lift, onDragStopped = drop)
                                            } else {
                                                null
                                            },
                                    )
                                }
                            }
                        }
                        item(key = "waypoint-end") {
                            WaypointEndRow(
                                name = ends.to,
                                spoken = "Destination: ${ends.to}",
                                tapLabel = chooseEndText(start = false),
                                onClick = if (ends.placeIsTo) ui.onChoosePlace else ui.onChooseOther,
                                leadingSize = leadingSize,
                                leading = { WaypointEndIcon(directions.from == null && directions.reversed) },
                            )
                        }
                    }
                }
                val addStop = ui.onAddStop?.takeIf { directions.canAddStop }
                val optimizeStops = ui.onOptimizeStops?.takeIf { directions.canOptimizeStops }
                if (addStop != null || optimizeStops != null || !swapBeside) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        FlowRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(Space.sm),
                            verticalArrangement = Arrangement.spacedBy(Space.xs),
                        ) {
                            if (addStop != null) {
                                WaypointActionButton(label = "Add stop", leadingSize = leadingSize, onClick = addStop) {
                                    TextIcon(
                                        AppIcons.Add,
                                        contentDescription = null,
                                        size = STEP_ICON_SIZE,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            if (optimizeStops != null) {
                                WaypointActionButton(
                                    label = "Best order",
                                    leadingSize = leadingSize,
                                    enabled = directions.status != RouteStatus.Finding,
                                    onClick = optimizeStops,
                                ) {
                                    LabelIcon(AppIcons.Route, tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                        if (!swapBeside) StopsSwapButton(ui.onSwap)
                    }
                }
            }
            if (swapBeside) StopsSwapButton(ui.onSwap)
        }
    }
}

/** Swap with stops: an up-down arrow, beside the list or under it at the end. */
@Composable
private fun StopsSwapButton(onSwap: () -> Unit) {
    IconButton(onClick = onSwap) {
        Icon(
            AppIcons.SwapHoriz,
            contentDescription = "Swap start and destination",
            modifier = Modifier.graphicsLayer { rotationZ = 90f },
        )
    }
}

/** Action row below the waypoints list (**Add stop**, **Best order**), sharing the scaled [leadingSize] slot. */
@Composable
private fun WaypointActionButton(
    label: String,
    leadingSize: Dp,
    enabled: Boolean = true,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
) {
    Row(
        Modifier
            .heightIn(min = TouchTarget)
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(leadingSize), contentAlignment = Alignment.Center) { leading() }
        Spacer(Modifier.width(Space.sm))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun WaypointStartIcon(isUserLocation: Boolean) {
    LabelIcon(
        if (isUserLocation) AppIcons.MyLocation else AppIcons.TripOrigin,
        tint = if (isUserLocation) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun WaypointEndIcon(isUserLocation: Boolean) {
    TextIcon(
        if (isUserLocation) AppIcons.MyLocation else AppIcons.Place,
        contentDescription = null,
        size = WAYPOINT_END_ICON_SIZE,
        tint = if (isUserLocation) MaterialTheme.colorScheme.primary else MapColors.Pin,
    )
}

private val WAYPOINT_END_ICON_SIZE = 20.sp

@Composable
private fun stopBadgeSize(): Dp = maxOf(STOP_BADGE_SIZE, STOP_BADGE_SIZE * (LocalDensity.current.fontScale.coerceIn(1f, 1.5f)))

@Composable
internal fun StopNumberBadge(
    number: Int,
    badgeSize: Dp = stopBadgeSize(),
) {
    Box(
        Modifier.size(badgeSize).clip(CircleShape).background(MapColors.Route),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "$number",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
        )
    }
}

@Composable
private fun WaypointEndRow(
    name: String,
    spoken: String,
    tapLabel: String,
    onClick: (() -> Unit)?,
    leadingSize: Dp = stopBadgeSize(),
    leading: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .clip(MaterialTheme.shapes.small)
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClickLabel = tapLabel, onClick = onClick).semantics {
                        contentDescription = spoken
                    }
                } else {
                    Modifier.clearAndSetSemantics { contentDescription = spoken }
                },
            ).padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(leadingSize), contentAlignment = Alignment.Center) { leading() }
        Spacer(Modifier.width(Space.sm))
        Text(
            name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = Space.xs),
        )
    }
}

@Composable
private fun StopWaypointRow(
    position: Int,
    stop: RouteStop,
    dragging: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onClick: (() -> Unit)?,
    onRemove: (() -> Unit)?,
    rowDrag: Modifier,
    handle: Modifier?,
) {
    val lift by animateDpAsState(if (dragging) Elevation.dragged else Elevation.none, Motion.effects())
    val actions =
        reorderAccessibilityActions(
            canMoveUp = canMoveUp,
            canMoveDown = canMoveDown,
            onMoveUp = onMoveUp,
            onMoveDown = onMoveDown,
            onRemove = onRemove,
        )
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
        shadowElevation = lift,
        modifier =
            rowDrag
                .fillMaxWidth()
                .then(
                    if (onClick != null) {
                        Modifier.clickable(role = Role.Button, onClickLabel = "Choose stop", onClick = onClick)
                    } else {
                        Modifier
                    },
                ).semantics(mergeDescendants = true) {
                    contentDescription = "Stop $position: ${stop.name}"
                    customActions = actions
                },
    ) {
        StopRowLayout(
            longestWordPx =
                rememberLongestWordWidthPx(
                    MaterialTheme.typography.bodyLarge.let { style -> remember(stop.name, style) { listOf(stop.name to style) } },
                ),
            badge = { StopNumberBadge(position) },
            name = {
                Text(
                    stop.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = Space.xs),
                )
            },
            buttons = {
                Row {
                    if (onRemove != null) {
                        IconButton(onClick = onRemove) {
                            Icon(AppIcons.Close, contentDescription = "Remove ${stop.name}")
                        }
                    }
                    if (handle != null) {
                        DragHandleBox(handle, STOP_DRAG_HANDLE)
                    }
                }
            },
        )
    }
}

/**
 * A stop row: its [badge], its [name] and its [buttons] (Remove, the drag handle) beside the name
 * where the name's widest word ([longestWordPx]) fits there; else the buttons go under the name, at the end, so the name
 * keeps the row's width and never breaks inside a word ("Centra / l" at 200 % font on a 360 dp phone),
 * as the ends' row without stops puts Swap and Add stop under the names.
 */
@Composable
private fun StopRowLayout(
    longestWordPx: Int,
    badge: @Composable () -> Unit,
    name: @Composable () -> Unit,
    buttons: @Composable () -> Unit,
) {
    Layout(
        listOf(badge, name, buttons),
        Modifier.fillMaxWidth().heightIn(min = TouchTarget).padding(start = Space.xs),
    ) { (badgeM, nameM, buttonsM), constraints ->
        require(constraints.hasBoundedWidth) { "StopRowLayout needs a bounded width" }
        val width = constraints.maxWidth
        val badgePlaced = badgeM.single().measure(Constraints())
        val buttonsPlaced = buttonsM.single().measure(Constraints())
        val nameText = nameM.single()
        val nameX = badgePlaced.width + Space.sm.roundToPx()
        val besideWidth = (width - nameX - buttonsPlaced.width).coerceAtLeast(0)
        val beside = longestWordPx <= besideWidth
        val namePlaced = nameText.measure(Constraints(maxWidth = if (beside) besideWidth else (width - nameX).coerceAtLeast(0)))
        if (beside) {
            val height = maxOf(constraints.minHeight, badgePlaced.height, namePlaced.height, buttonsPlaced.height)

            fun centred(childHeight: Int) = Alignment.CenterVertically.align(childHeight, height)
            layout(width, height) {
                badgePlaced.placeRelative(0, centred(badgePlaced.height))
                namePlaced.placeRelative(nameX, centred(namePlaced.height))
                buttonsPlaced.placeRelative(width - buttonsPlaced.width, centred(buttonsPlaced.height))
            }
        } else {
            // The badge and the name on a line as tall as a tap target, the buttons under it.
            val top = maxOf(TouchTarget.roundToPx(), badgePlaced.height, namePlaced.height)
            val height = maxOf(constraints.minHeight, top + buttonsPlaced.height)
            layout(width, height) {
                badgePlaced.placeRelative(0, Alignment.CenterVertically.align(badgePlaced.height, top))
                namePlaced.placeRelative(nameX, Alignment.CenterVertically.align(namePlaced.height, top))
                buttonsPlaced.placeRelative(width - buttonsPlaced.width, top)
            }
        }
    }
}

/**
 * The panel's first row: [back], the route's start ([from]), an [arrow] and its end ([to]), and the
 * [actions] (Swap, Add stop) at the end.
 *
 * - Both names on one line between Back and the actions where they fit there whole.
 * - Else the start on a first line and the arrow and the end on a second, each name wrapping up to
 *   two lines and cut with an ellipsis only where it does not fit two lines.
 * - When a word of the ends does not fit beside the buttons that way (200 % font on a split screen,
 *   where "Kunsthaus Zürich" broke as "Kun / st…"), the actions go under the ends, at the end, and the
 *   ends take the row's width after Back.
 * - When the end's longest word still does not fit after the arrow (200 % font in a 238 dp window,
 *   "Kunstha / us"), the arrow goes under Back, in its column, and the end takes the whole width after
 *   Back, as Google Maps lines up the ends' icons in a column at the start.
 */
@Composable
private fun RouteEndsRow(
    back: @Composable () -> Unit,
    from: @Composable () -> Unit,
    arrow: @Composable () -> Unit,
    to: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    Layout(
        listOf(back, from, arrow, to, actions),
        Modifier.heightIn(min = SearchBarHeight),
    ) { (backM, fromM, arrowM, toM, actionsM), constraints ->
        require(constraints.hasBoundedWidth) { "RouteEndsRow needs a bounded width" }
        val width = constraints.maxWidth
        val backPlaced = backM.single().measure(Constraints())
        val actionsPlaced = actionsM.single().measure(Constraints())
        val arrowPlaced = arrowM.single().measure(Constraints())
        val fromEnd = fromM.single()
        val toEnd = toM.single()
        // The ends' narrowest width with every word whole: their two-line form.
        val endsMin =
            maxOf(
                fromEnd.minIntrinsicWidth(Constraints.Infinity),
                arrowPlaced.width + toEnd.minIntrinsicWidth(Constraints.Infinity),
            )
        val besideWidth = (width - backPlaced.width - actionsPlaced.width).coerceAtLeast(0)
        val beside = endsMin <= besideWidth
        val endsWidth = if (beside) besideWidth else (width - backPlaced.width).coerceAtLeast(0)
        val arrowUnderBack = !beside && arrowPlaced.width + toEnd.minIntrinsicWidth(Constraints.Infinity) > endsWidth
        val oneLineWidth =
            fromEnd.maxIntrinsicWidth(Constraints.Infinity) + arrowPlaced.width + toEnd.maxIntrinsicWidth(Constraints.Infinity)
        val oneLine = !arrowUnderBack && oneLineWidth <= endsWidth
        val fromPlaced = fromEnd.measure(Constraints(maxWidth = endsWidth))
        val toPlaced =
            toEnd.measure(
                Constraints(maxWidth = (if (arrowUnderBack) endsWidth else endsWidth - arrowPlaced.width).coerceAtLeast(0)),
            )
        val endsX = backPlaced.width
        // The ends as one block: their height, and where the start, arrow and end sit inside it.
        val endsHeight: Int
        val placeEnds: Placeable.PlacementScope.(top: Int) -> Unit
        if (oneLine) {
            endsHeight = maxOf(fromPlaced.height, toPlaced.height, arrowPlaced.height)
            placeEnds = { top ->
                fromPlaced.placeRelative(endsX, top + (endsHeight - fromPlaced.height) / 2)
                arrowPlaced.placeRelative(endsX + fromPlaced.width, top + (endsHeight - arrowPlaced.height) / 2)
                toPlaced.placeRelative(endsX + fromPlaced.width + arrowPlaced.width, top + (endsHeight - toPlaced.height) / 2)
            }
        } else {
            // The second line starts under Back when the arrow goes there, so the arrow never covers it.
            val secondTop = if (arrowUnderBack) maxOf(fromPlaced.height, backPlaced.height) else fromPlaced.height
            val second = maxOf(toPlaced.height, arrowPlaced.height)
            val arrowX = if (arrowUnderBack) (backPlaced.width - arrowPlaced.width) / 2 else endsX
            val toX = if (arrowUnderBack) endsX else endsX + arrowPlaced.width
            endsHeight = secondTop + second
            placeEnds = { top ->
                fromPlaced.placeRelative(endsX, top)
                arrowPlaced.placeRelative(arrowX, top + secondTop + (second - arrowPlaced.height) / 2)
                toPlaced.placeRelative(toX, top + secondTop + (second - toPlaced.height) / 2)
            }
        }
        if (beside) {
            val height = maxOf(constraints.minHeight, backPlaced.height, endsHeight, actionsPlaced.height)

            // Centred as the Row this replaces centred them, rounding the same way.
            fun centred(childHeight: Int) = Alignment.CenterVertically.align(childHeight, height)
            layout(width, height) {
                backPlaced.placeRelative(0, centred(backPlaced.height))
                placeEnds(centred(endsHeight))
                actionsPlaced.placeRelative(width - actionsPlaced.width, centred(actionsPlaced.height))
            }
        } else {
            val top = maxOf(backPlaced.height, endsHeight)
            val height = maxOf(constraints.minHeight, top + actionsPlaced.height)
            layout(width, height) {
                // Back at the top, beside the start's first line, so TalkBack reads it before the start.
                backPlaced.placeRelative(0, 0)
                placeEnds(0)
                actionsPlaced.placeRelative(width - actionsPlaced.width, top)
            }
        }
    }
}

/** One end of the route in the panel: its name on up to two lines, a 48 dp target that opens the search for it. */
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
            // Narrow horizontally so "Your location" and a short name share one line; vertical padding keeps wrapped text off the edge.
            .padding(horizontal = Space.xs, vertical = Space.xs),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** The line under the tab picked, as Material's primary tabs draw it: as wide as the tab's icon and word. */
private val TabIndicatorHeight = 3.dp
private val TabIndicatorMinWidth = 24.dp

/** Planned horizontal placement of one [ModeTab] inside its row of [ModeTabs]. */
internal data class ModeTabSlot(
    val modeIndex: Int,
    val startPx: Int,
    val widthPx: Int,
    val contentWidthPx: Int,
)

/** Layout decision for [ModeTabs]: inline vs stacked icon+label, and one row vs two wrapped rows. */
internal data class ModeTabsPlan(
    val stacked: Boolean,
    val rows: List<List<ModeTabSlot>>,
)

/**
 * Chooses how [ModeTabs] fits into [availableWidthPx]:
 * - Inline single row (when ![preferStacked] and every tab fits alongside [minSlotWidthPx] and
 *   [tabGapPx] breathing room per tab), keeping equal slots when every tab fits with [tabGapPx]
 *   in `availableWidthPx / count` and otherwise giving wider labels the spare room.
 * - Stacked single row (at large fonts, or when inline overflows) when all stacked widths with
 *   [tabGapPx] fit in one row.
 * - Two stacked rows when even stacked tabs exceed [availableWidthPx] (such as a 280 dp split screen at 200 % font).
 */
internal fun planModeTabs(
    availableWidthPx: Int,
    inlineContentWidthsPx: List<Int>,
    stackedContentWidthsPx: List<Int>,
    preferStacked: Boolean,
    minSlotWidthPx: Int = 0,
    tabGapPx: Int = 0,
): ModeTabsPlan {
    val count = inlineContentWidthsPx.size
    if (count == 0) return ModeTabsPlan(stacked = preferStacked, rows = emptyList())
    if (availableWidthPx <= 0) {
        val slots =
            (0 until count).map { index ->
                val content = if (preferStacked) stackedContentWidthsPx[index] else inlineContentWidthsPx[index]
                ModeTabSlot(modeIndex = index, startPx = 0, widthPx = 0, contentWidthPx = content)
            }
        return ModeTabsPlan(stacked = preferStacked, rows = listOf(slots))
    }
    val minRowWidth = minSlotWidthPx.coerceAtLeast(0)
    val minGap = tabGapPx.coerceAtLeast(0)

    fun fitsSingleRow(widths: List<Int>): Boolean = widths.sumOf { maxOf(it + minGap, minRowWidth) } <= availableWidthPx
    if (!preferStacked && fitsSingleRow(inlineContentWidthsPx)) {
        return ModeTabsPlan(
            stacked = false,
            rows =
                listOf(
                    buildModeTabRowSlots(
                        inlineContentWidthsPx.indices.toList(),
                        inlineContentWidthsPx,
                        availableWidthPx,
                        minRowWidth,
                        minGap,
                    ),
                ),
        )
    }
    if (fitsSingleRow(stackedContentWidthsPx)) {
        return ModeTabsPlan(
            stacked = true,
            rows =
                listOf(
                    buildModeTabRowSlots(
                        stackedContentWidthsPx.indices.toList(),
                        stackedContentWidthsPx,
                        availableWidthPx,
                        minRowWidth,
                        minGap,
                    ),
                ),
        )
    }
    val perRow = (count + 1) / 2
    val rows =
        stackedContentWidthsPx.indices.toList().chunked(perRow).map { indices ->
            buildModeTabRowSlots(indices, stackedContentWidthsPx, availableWidthPx, minRowWidth, minGap)
        }
    return ModeTabsPlan(stacked = true, rows = rows)
}

private fun buildModeTabRowSlots(
    indices: List<Int>,
    contentWidths: List<Int>,
    rowWidthPx: Int,
    minSlotWidthPx: Int,
    tabGapPx: Int,
): List<ModeTabSlot> {
    val n = indices.size
    val eq = rowWidthPx / n
    val eqRem = rowWidthPx % n
    val required = indices.map { maxOf(contentWidths[it] + tabGapPx, minSlotWidthPx) }
    val requiredSum = required.sum()
    val contentSum = indices.sumOf { contentWidths[it] }
    val widths =
        when {
            indices.all { contentWidths[it] + tabGapPx <= eq } && (eq >= minSlotWidthPx || n * minSlotWidthPx > rowWidthPx) -> {
                List(n) { pos -> eq + if (pos < eqRem) 1 else 0 }
            }

            requiredSum <= rowWidthPx -> {
                val extra = rowWidthPx - requiredSum
                val perTab = extra / n
                val rem = extra % n
                List(n) { pos -> required[pos] + perTab + if (pos < rem) 1 else 0 }
            }

            contentSum <= rowWidthPx -> {
                val extra = rowWidthPx - contentSum
                val perTab = extra / n
                val rem = extra % n
                List(n) { pos -> contentWidths[indices[pos]] + perTab + if (pos < rem) 1 else 0 }
            }

            else -> {
                val weights = indices.map { contentWidths[it].coerceAtLeast(1) }
                val totalWeight = weights.sum()
                val raw = weights.map { it * rowWidthPx / totalWeight }
                var leftover = rowWidthPx - raw.sum()
                List(n) { pos -> raw[pos] + if (leftover-- > 0) 1 else 0 }
            }
        }
    var start = 0
    return indices.mapIndexed { pos, modeIndex ->
        val width = widths[pos]
        ModeTabSlot(modeIndex = modeIndex, startPx = start, widthPx = width, contentWidthPx = contentWidths[modeIndex]).also {
            start += width
        }
    }
}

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
): Pair<Float, Float> =
    tabLineAt(
        position = position,
        slotStarts = List(contentWidths.size) { it * tabWidth },
        slotWidths = List(contentWidths.size) { tabWidth },
        contentWidths = contentWidths,
        minWidth = minWidth,
    )

/**
 * Slot-aware [tabLine] for a single row of [slots] whose widths may vary by label length.
 */
internal fun tabLine(
    position: Float,
    slots: List<ModeTabSlot>,
    contentWidths: List<Float>,
    minWidth: Float,
): Pair<Float, Float> =
    tabLineAt(
        position = position,
        slotStarts = slots.map { it.startPx.toFloat() },
        slotWidths = slots.map { it.widthPx.toFloat() },
        contentWidths = slots.map { slot -> contentWidths.getOrElse(slot.modeIndex) { slot.contentWidthPx.toFloat() } },
        minWidth = minWidth,
    )

private fun tabLineAt(
    position: Float,
    slotStarts: List<Float>,
    slotWidths: List<Float>,
    contentWidths: List<Float>,
    minWidth: Float,
): Pair<Float, Float> {
    if (slotStarts.isEmpty()) return 0f to 0f
    val last = slotStarts.lastIndex
    val at = position.coerceIn(0f, last.toFloat())
    val from = at.toInt().coerceAtMost(last)
    val to = (from + 1).coerceAtMost(last)
    val fraction = at - from

    fun width(index: Int): Float {
        val slotW = slotWidths[index]
        return contentWidths[index].coerceIn(minWidth.coerceAtMost(slotW), slotW)
    }

    fun center(index: Int): Float = slotStarts[index] + slotWidths[index] / 2f

    val width = width(from) + (width(to) - width(from)) * fraction
    // The centre follows the spring as it is, past the end tab too, as the old line's slide did.
    val centre =
        when {
            position < 0f -> center(0) + position * slotWidths[0]
            position > last.toFloat() -> center(last) + (position - last) * slotWidths[last]
            else -> center(from) + (center(to) - center(from)) * fraction
        }
    return (centre - width / 2f) to width
}

/**
 * Car, Bike, Walk and Transit as tabs: the mode picked in the app's colour over a line that slides
 * to it and takes the picked tab's width, so a larger font's wider word is underlined in full.
 * TalkBack reads each as a tab, selected or not. Fits all four labels without ellipsis across
 * narrow split screens and 200 % fonts by distributing spare row space, stacking icons above words,
 * or wrapping into two rows when a single row cannot hold every label.
 */
@Composable
private fun ModeTabs(
    selected: TravelMode,
    onMode: (TravelMode) -> Unit,
    bottomPadding: Dp = 0.dp,
) {
    val modes = TravelMode.entries
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val titleSmall = MaterialTheme.typography.titleSmall
    val color = MaterialTheme.colorScheme.primary
    val layoutDirection = LocalLayoutDirection.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val preferStacked = density.fontScale >= LARGE_FONT_SCALE
    val iconPx = with(density) { LABEL_ICON_SIZE.roundToPx() }
    val gapPx = with(density) { Space.xs.roundToPx() }
    val minSlotWidthPx = with(density) { TouchTarget.roundToPx() }
    val labelWidths =
        remember(modes, titleSmall, density, layoutDirection, fontFamilyResolver) {
            modes.map { textMeasurer.measure(it.label, style = titleSmall, maxLines = 1).size.width }
        }
    val inlineWidths = remember(labelWidths, iconPx, gapPx) { labelWidths.map { iconPx + gapPx + it } }
    val stackedWidths = remember(labelWidths, iconPx) { labelWidths.map { maxOf(iconPx, it) } }

    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = Space.sm, end = Space.sm, bottom = bottomPadding)) {
        val availableWidthPx =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                val widths = if (preferStacked) stackedWidths else inlineWidths
                widths.sumOf { maxOf(it + gapPx, minSlotWidthPx) }
            }
        val plan =
            remember(availableWidthPx, inlineWidths, stackedWidths, preferStacked, minSlotWidthPx, gapPx) {
                planModeTabs(availableWidthPx, inlineWidths, stackedWidths, preferStacked, minSlotWidthPx, gapPx)
            }
        val contentWidths =
            remember(plan.stacked, inlineWidths, stackedWidths, modes.size) {
                mutableStateListOf(
                    *Array(modes.size) { index ->
                        (if (plan.stacked) stackedWidths[index] else inlineWidths[index]).toFloat()
                    },
                )
            }
        val selectedIndex = modes.indexOf(selected)
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            plan.rows.forEachIndexed { rowIndex, rowSlots ->
                key(plan.rows.size, rowIndex) {
                    ModeTabRow(
                        modes = modes,
                        rowSlots = rowSlots,
                        stacked = plan.stacked,
                        selectedIndex = selectedIndex,
                        contentWidths = contentWidths,
                        indicatorColor = color,
                        onMode = onMode,
                        onContentWidth = { modeIndex, width -> contentWidths[modeIndex] = width.toFloat() },
                    )
                }
            }
        }
    }
}

@Composable
private fun ModeTabRow(
    modes: List<TravelMode>,
    rowSlots: List<ModeTabSlot>,
    stacked: Boolean,
    selectedIndex: Int,
    contentWidths: List<Float>,
    indicatorColor: Color,
    onMode: (TravelMode) -> Unit,
    onContentWidth: (modeIndex: Int, width: Int) -> Unit,
) {
    val localSelected = rowSlots.indexOfFirst { it.modeIndex == selectedIndex }
    val inRow = localSelected >= 0
    val alpha by animateFloatAsState(if (inRow) 1f else 0f, Motion.effects(), label = "indicator alpha")
    val position = remember { Animatable(localSelected.coerceAtLeast(0).toFloat()) }
    var wasInRow by remember { mutableStateOf(inRow) }
    LaunchedEffect(localSelected, rowSlots.size) {
        if (inRow) {
            if (wasInRow) {
                position.animateTo(localSelected.toFloat(), Motion.spatialFast())
            } else {
                position.snapTo(localSelected.toFloat())
            }
        }
        wasInRow = inRow
    }
    Layout(
        content = {
            rowSlots.forEach { slot ->
                val mode = modes[slot.modeIndex]
                ModeTab(
                    mode = mode,
                    selected = slot.modeIndex == selectedIndex,
                    stacked = stacked,
                    onMode = onMode,
                    onContentWidth = { onContentWidth(slot.modeIndex, it) },
                )
            }
        },
        modifier =
            Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (alpha <= 0f) return@drawBehind
                    val indicatorHeight = TabIndicatorHeight.toPx()
                    val (start, width) = tabLine(position.value, rowSlots, contentWidths, TabIndicatorMinWidth.toPx())
                    // Drawing does not mirror as Layout.placeRelative does: right to left, the first tab sits on the right.
                    val left = if (layoutDirection == LayoutDirection.Rtl) size.width - start - width else start
                    drawRoundRect(
                        indicatorColor.copy(alpha = indicatorColor.alpha * alpha),
                        Offset(left, size.height - indicatorHeight),
                        Size(width, indicatorHeight),
                        CornerRadius(indicatorHeight / 2),
                    )
                },
    ) { measurables, constraints ->
        val placeables =
            measurables.mapIndexed { pos, measurable ->
                val slotWidth = rowSlots[pos].widthPx.coerceAtLeast(0)
                measurable.measure(
                    constraints.copy(
                        minWidth = slotWidth,
                        maxWidth = slotWidth,
                        minHeight = 0,
                    ),
                )
            }
        val rowHeight = placeables.maxOfOrNull { it.height } ?: 0
        val rowWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else rowSlots.sumOf { it.widthPx }
        layout(rowWidth, rowHeight) {
            placeables.forEachIndexed { pos, placeable ->
                placeable.placeRelative(rowSlots[pos].startPx, 0)
            }
        }
    }
}

/** One mode's tab: its icon, which grows with its word at a larger font size as every labelled button's, and its word. */
@Composable
private fun ModeTab(
    mode: TravelMode,
    selected: Boolean,
    stacked: Boolean,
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
        val contentTag = Modifier.semantics { testTag = "mode-tab-content-${mode.name}" }
        if (stacked) {
            Column(
                contentTag.onSizeChanged { onContentWidth(it.width) }.padding(vertical = Space.xs),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                LabelIcon(mode.icon)
                Text(mode.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Row(contentTag.onSizeChanged { onContentWidth(it.width) }, verticalAlignment = Alignment.CenterVertically) {
                LabelIcon(mode.icon)
                Spacer(Modifier.width(Space.xs))
                Text(mode.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The new line slides up into place as the old one fades: a route's next turn, the step shown on the map. */
internal fun turnSlide(): ContentTransform =
    (slideInVertically(Motion.spatial()) { it / 2 } + fadeIn(Motion.effects())) togetherWith fadeOut(Motion.effectsFast())

/** What the route sheet's header shows. */
private enum class HeaderPart { Step, Summary, TransitRun, TransitDetail, TransitPager, TransitHeader, Loading, Notice }

/**
 * The top of the route sheet (a phone's lowest stop) and of the route's side panel: a found route's
 * time and length, when it gets there, **Start** (a route from the user's position to the place) and
 * **More** (Share as GPX file, Map data, Report a map error). For public transport, shows the full-run
 * header when a vehicle run is open, the trip summary header when a trip page is open, the
 * swipeable trip preview card at `Lowest` (`stepShown = true`), or the Depart at / Arrive by header
 * above the trip list. While a route is asked for, grey bars stand for its time; without one, one
 * line says what is in the way, with the one action that helps ([routeNotice]).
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
    val transitFound = directions.status as? RouteStatus.TransitFound
    val marked = directions.shownStep?.takeIf { stepShown && directions.markedStep != null }
    val part =
        when {
            marked != null -> HeaderPart.Step
            found != null -> HeaderPart.Summary
            transitFound != null && transitFound.tripRun != null -> HeaderPart.TransitRun
            transitFound != null && transitFound.tripPageOpen -> HeaderPart.TransitDetail
            transitFound != null && stepShown -> HeaderPart.TransitPager
            transitFound != null -> HeaderPart.TransitHeader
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
        val now = shownUi.transitNow ?: Clock.System.now()
        when (shown) {
            HeaderPart.TransitRun -> {
                (shownDirections.status as? RouteStatus.TransitFound)?.tripRun?.let { run ->
                    TransitRunHeader(run, shownUi, Modifier.padding(bottom = Space.xs))
                }
            }

            HeaderPart.TransitDetail -> {
                (shownDirections.status as? RouteStatus.TransitFound)?.let {
                    TransitTripPageHeader(it, shownUi, now, Modifier.padding(bottom = Space.sm))
                }
            }

            HeaderPart.TransitPager -> {
                (shownDirections.status as? RouteStatus.TransitFound)?.let {
                    TransitPreviewPager(it, shownUi, now, Modifier.padding(bottom = Space.sm))
                }
            }

            HeaderPart.TransitHeader -> {
                (shownDirections.status as? RouteStatus.TransitFound)?.let {
                    TransitTimeHeader(it, shownUi, now, Modifier.padding(bottom = Space.xs))
                }
            }

            else -> {
                Box(Modifier.fillMaxWidth().padding(start = Space.lg, end = Space.xs, bottom = Space.md)) {
                    when (shown) {
                        HeaderPart.Step -> {
                            val step = shownDirections.markedStep
                            val index = shownDirections.shownStep
                            if (step != null && index != null) {
                                val route = (shownDirections.status as? RouteStatus.Found)?.route
                                val stopName = route?.let { intermediateStopForStep(shownDirections, it, index) }?.name
                                val shownStep = stopName?.let { step.copy(instruction = "Arrive at $it.") } ?: step
                                StepPreview(
                                    shownStep,
                                    shownDirections.stepIcon(step.turn),
                                    index,
                                    shownDirections.steps.size,
                                    shownUi.onStep,
                                )
                            }
                        }

                        HeaderPart.Summary -> {
                            (shownDirections.status as? RouteStatus.Found)?.let { RouteSummary(shownUi, it.route, placeName) }
                        }

                        HeaderPart.Loading -> {
                            RouteLoading()
                        }

                        HeaderPart.Notice -> {
                            val showTransitTime =
                                shownDirections.mode == TravelMode.Transit &&
                                    (
                                        shownDirections.status == RouteStatus.NoRoute(NoRouteReason.NoTransitTrips) ||
                                            shownDirections.status == RouteStatus.Unreachable
                                    )
                            if (showTransitTime) {
                                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                                    TransitNoticeTimeHeader(shownUi, now)
                                    RouteNoticeLine(shownUi)
                                }
                            } else {
                                RouteNoticeLine(shownUi)
                            }
                        }

                        HeaderPart.TransitRun,
                        HeaderPart.TransitDetail,
                        HeaderPart.TransitPager,
                        HeaderPart.TransitHeader,
                        -> {}
                    }
                }
            }
        }
    }
}

/**
 * A found route's time and length over its arrival time, paired with Start, Keep route and More
 * (under them when they do not fit beside it on one line), with any Car toll, emission zone, camera,
 * avoid-cost or vehicle lines spanning the full width below.
 */
@Composable
private fun RouteSummary(
    ui: DirectionsUi,
    route: Route,
    placeName: String,
) {
    val directions = ui.directions
    val start = ui.onStart?.takeIf { directions.canGuide }
    val save = ui.onSaveRoute?.takeIf { directions.hasGpxLine }
    val gpx = ui.onShareGpx?.takeIf { directions.hasGpxLine }
    val more = gpx != null || ui.openIn.isNotEmpty() || ui.onOpenMapData != null || ui.onReportMapError != null
    var openedZoneWarning by remember { mutableStateOf<RouteEmissionZoneWarning?>(null) }
    var confirmBlockedDestinationStart by rememberSaveable(directions.opening, directions.request) { mutableStateOf(false) }
    val openUrl = rememberSafeLinkOpener()
    val routeOptions = LocalRouteOptions.current
    val isCar = directions.mode == TravelMode.Car
    // RouteOptionsRow in the top panel already displays active avoids only when they match this route's.
    val hasAvoidsButton = isCar && routeOptions?.vehicle?.let { it.hasAvoids && it.sameAvoidsAs(directions.vehicle) } == true
    val tollLine = if (isCar) routeTollLine(directions, route) else null
    val emissionBypass = if (isCar) directions.emissionBypass else null
    val emissionZones = if (isCar) directions.emissionZones else emptyList()
    val hasBlockedDestination = isCar && directions.hasBlockedDestinationZone()
    val cameraLine = if (isCar) routeCameraLine(directions.cameras) else null
    val avoidCostLine = if (isCar) routeAvoidCostLine(directions, route) else null
    val vehicleSummary =
        if (isCar) {
            routeVehicleSummary(
                directions.vehicle,
                currentDistanceUnit,
                includeAvoids = avoidCostLine == null && !hasAvoidsButton,
            )
        } else {
            null
        }
    val limitsNote = VEHICLE_LIMITS_NOTE.takeIf { isCar && directions.vehicle?.hasDimensions == true }
    val hasSecondaryLines =
        tollLine != null ||
            emissionBypass != null ||
            emissionZones.isNotEmpty() ||
            (hasBlockedDestination && ui.onParkAndRide != null) ||
            cameraLine != null ||
            avoidCostLine != null ||
            vehicleSummary != null ||
            limitsNote != null
    Column(Modifier.fillMaxWidth()) {
        NoteWithAction(
            note = {
                Column(Modifier.heightIn(min = TouchTarget).padding(end = Space.sm), verticalArrangement = Arrangement.Center) {
                    // A new route's time is read out; the arrival under it moves on with the clock, unread.
                    Text(
                        routeSummaryText(route, currentDistanceUnit),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    ui.arrival?.let {
                        Text(
                            arrivalLine(it),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            action =
                if (start == null && save == null && !more) {
                    null
                } else {
                    {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (start != null) {
                                Button(
                                    onClick = {
                                        if (hasBlockedDestination) {
                                            confirmBlockedDestinationStart = true
                                        } else {
                                            start()
                                        }
                                    },
                                ) {
                                    LabelIcon(AppIcons.Navigation)
                                    Spacer(Modifier.width(Space.sm))
                                    Text("Start")
                                }
                            }
                            if (save != null) {
                                if (start != null) Spacer(Modifier.width(Space.xs))
                                val saved = ui.isRouteSaved(placeName)
                                val label = if (saved) "Kept in Routes" else "Keep route"
                                ActionTooltip(label) {
                                    if (saved) {
                                        FilledTonalIconButton(onClick = { save(placeName) }) {
                                            Icon(AppIcons.Bookmark, contentDescription = label)
                                        }
                                    } else {
                                        OutlinedIconButton(
                                            onClick = { save(placeName) },
                                            border = ButtonDefaults.outlinedButtonBorder(),
                                        ) {
                                            Icon(AppIcons.BookmarkAdd, contentDescription = label)
                                        }
                                    }
                                }
                            }
                            if (more) RouteMore(ui, gpx, placeName) else Spacer(Modifier.width(Space.md))
                        }
                    }
                },
        )
        if (hasSecondaryLines) {
            Column(Modifier.fillMaxWidth().padding(top = Space.xs, end = Space.md)) {
                tollLine?.let { toll ->
                    Text(
                        toll,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                emissionBypass?.let { bypass ->
                    val actionLabel = if (bypass.taken) "Use the direct route" else "Use detour"
                    val onAction = if (bypass.taken) ui.onUseDirectRoute else ui.onUseEmissionBypass
                    NoteWithAction(
                        note = {
                            Text(
                                emissionBypassSummaryText(bypass),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = Space.sm),
                            )
                        },
                        action =
                            onAction?.let { act ->
                                { TextButton(onClick = act) { Text(actionLabel) } }
                            },
                    )
                }
                for (warning in emissionZones) {
                    val color =
                        if (warning.severity == EmissionZoneSeverity.Blocked) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    Text(
                        warning.line,
                        style = MaterialTheme.typography.bodyMedium,
                        color = color,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = TouchTarget)
                                .clickable(role = Role.Button, onClickLabel = "Details") { openedZoneWarning = warning }
                                .padding(vertical = Space.sm),
                    )
                }
                if (hasBlockedDestination && ui.onParkAndRide != null) {
                    NoteWithAction(
                        note = {
                            Text(
                                "Destination is inside an emission zone",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = Space.sm),
                            )
                        },
                        action = {
                            TextButton(onClick = ui.onParkAndRide) { Text("Park and ride") }
                        },
                    )
                }
                cameraLine?.let { line ->
                    Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                avoidCostLine?.let { cost ->
                    Text(
                        cost,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                vehicleSummary?.let { summary ->
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                limitsNote?.let { note ->
                    Text(
                        note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    openedZoneWarning?.let { warning ->
        EmissionZoneDetailDialog(
            warning = warning,
            onOpenUrl = openUrl,
            onOpenMyVehicle =
                routeOptions?.onOpenMyVehicle?.takeIf { warning.needsEmissionClassAction }?.let { open ->
                    {
                        openedZoneWarning = null
                        open()
                    }
                },
            onDismiss = { openedZoneWarning = null },
        )
    }
    if (confirmBlockedDestinationStart && start != null) {
        DestinationEmissionZoneDialog(
            warnings = emissionZones,
            onParkAndRide =
                ui.onParkAndRide?.let { parkAndRide ->
                    {
                        confirmBlockedDestinationStart = false
                        parkAndRide()
                    }
                },
            onStartAnyway = {
                confirmBlockedDestinationStart = false
                start()
            },
            onDismiss = { confirmBlockedDestinationStart = false },
        )
    }
}

@Composable
internal fun DestinationEmissionZoneDialog(
    warnings: List<RouteEmissionZoneWarning>,
    onParkAndRide: (() -> Unit)?,
    onStartAnyway: () -> Unit,
    onDismiss: () -> Unit,
) {
    val details =
        warnings
            .asSequence()
            .filter { it.severity == EmissionZoneSeverity.Blocked }
            .flatMap { it.details.asSequence() }
            .filter { it.crossing == ZoneCrossing.EndsInZone }
            .distinctBy { it.zone.id }
            .toList()
    val title =
        if (details.size == 1) {
            val name = details.single().shortName
            val zoneWord = if (name.endsWith("zone", ignoreCase = true)) name else "$name zone"
            "Destination in $zoneWord"
        } else {
            "Destination in emission zone"
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Space.md),
            ) {
                for (detail in details) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        if (details.size > 1) {
                            Text(detail.zone.name, style = MaterialTheme.typography.titleSmall)
                        }
                        Text(detail.ruleText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    }
                }
                Text(
                    "Your destination is inside this zone. Warn only — always follow local road signs.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                onParkAndRide?.let { parkAndRide ->
                    OutlinedButton(
                        onClick = parkAndRide,
                        modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                    ) {
                        Text("Park and ride outside zone")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onStartAnyway) { Text("Start anyway") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun EmissionZoneDetailDialog(
    warning: RouteEmissionZoneWarning,
    onOpenUrl: (String) -> Unit,
    onOpenMyVehicle: (() -> Unit)?,
    onDismiss: () -> Unit,
    showCrossing: Boolean = true,
) {
    val first = warning.details.firstOrNull()
    val title = if (warning.details.size == 1 && first != null) first.zone.name else "Low emission zones on route"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Space.md),
            ) {
                for (detail in warning.details) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        if (warning.details.size > 1) {
                            Text(detail.zone.name, style = MaterialTheme.typography.titleSmall)
                        }
                        if (showCrossing) {
                            val crossingText =
                                when (detail.crossing) {
                                    ZoneCrossing.EndsInZone -> "Destination is inside this zone."
                                    ZoneCrossing.StartsInZone -> "Route starts inside this zone."
                                    ZoneCrossing.Crosses -> "Route crosses this zone."
                                }
                            Text(
                                crossingText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            detail.ruleText,
                            style = MaterialTheme.typography.bodyMedium,
                            color =
                                if (detail.severity == EmissionZoneSeverity.Blocked) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                        )
                        detail.hoursText?.let { hours ->
                            val stateNote =
                                if (detail.outOfHours) {
                                    if (showCrossing) " (outside active hours for this drive)" else " (outside active hours now)"
                                } else {
                                    ""
                                }
                            Text(
                                "Active hours: $hours$stateNote",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            factsLine("Source: ${detail.zone.source}", "checked ${detail.zone.checkedDate}"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        httpLink(detail.zone.url)?.let { safeUrl ->
                            TextButton(
                                onClick = { onOpenUrl(safeUrl) },
                                contentPadding = PaddingValues(0.dp),
                                modifier = Modifier.heightIn(min = TouchTarget),
                            ) {
                                Text("Official rules")
                            }
                        }
                    }
                }
                Text(
                    "Warn only — always follow local road signs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton =
            onOpenMyVehicle?.let { open ->
                { TextButton(onClick = open) { Text("My vehicle") } }
            },
    )
}

/** Dispatcher used to build a route's GPX file off the main thread; overridden in tests for deterministic scheduling. */
val LocalRouteGpxDispatcher = compositionLocalOf<CoroutineDispatcher> { Dispatchers.Default }

/**
 * **More** on a found route: Share as GPX file (a route with a line to write), Map data (the routing
 * server's credit) and Report a map error. The file is written off the main thread: a long car route
 * has tens of thousands of points; a second tap while it is written or right after the share starts
 * opens no second share sheet.
 */
@Composable
private fun RouteMore(
    ui: DirectionsUi,
    shareGpx: ((SharedFile) -> Unit)?,
    placeName: String,
) {
    var open by remember { mutableStateOf(false) }
    var askShareGpx by rememberSaveable { mutableStateOf(false) }
    val directions = ui.directions
    val foundRoute = (directions.status as? RouteStatus.Found)?.route
    val shareCooldown = rememberShareCooldown(foundRoute)
    val gpxDispatcher = LocalRouteGpxDispatcher.current
    Box {
        IconButton(onClick = { open = true }) { Icon(AppIcons.MoreVert, contentDescription = "More") }
        AppDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (shareGpx != null) {
                DropdownMenuItem(
                    text = { Text("Share as GPX file") },
                    onClick = {
                        open = false
                        askShareGpx = true
                    },
                )
            }
            for (action in ui.openIn) {
                DropdownMenuItem(
                    text = { Text("Open in ${action.title}") },
                    onClick = {
                        open = false
                        ui.onOpenIn(action)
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
    if (askShareGpx && shareGpx != null) {
        val canTrim = foundRoute?.canTrimEnds == true
        ShareGpxDialog(
            defaultTrimEnds = false,
            canTrimEnds = canTrim,
            onConfirm = { trimEnds ->
                askShareGpx = false
                shareCooldown.launch {
                    val file = withContext(gpxDispatcher) { routeGpxFile(placeName, directions, trimEnds) } ?: return@launch false
                    shareGpx(file)
                    true
                }
            },
            onDismiss = { askShareGpx = false },
        )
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
    val iconSlot = stepIconSize()
    val bodyLarge = MaterialTheme.typography.bodyLarge
    val bodyMedium = MaterialTheme.typography.bodyMedium
    val currentState by rememberUpdatedState(Triple(index, step, icon))
    val currentCount by rememberUpdatedState(count)
    val words =
        remember {
            movableContentOf<Modifier> { modifier ->
                AnimatedContent(
                    targetState = currentState,
                    modifier = modifier,
                    transitionSpec = { turnSlide() },
                    contentKey = { it.first },
                    label = "step",
                ) { (shownIndex, shownStep, shownIcon) ->
                    val positionText = stepPositionText(shownIndex, currentCount, shownStep.meters, currentDistanceUnit)
                    StepIconAndText(
                        measuredTexts = listOf(shownStep.instruction to bodyLarge, positionText to bodyMedium),
                        iconSlot = iconSlot,
                        besideAlignment = Alignment.CenterVertically,
                        modifier = Modifier.heightIn(min = TouchTarget),
                        icon = {
                            TextIcon(
                                shownIcon,
                                contentDescription = null,
                                size = STEP_ICON_SIZE,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        text = {
                            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                                Text(shownStep.instruction, style = bodyLarge)
                                Text(
                                    positionText,
                                    style = bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                    )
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
    val positionText = stepPositionText(index, count, step.meters, currentDistanceUnit)
    val longestWordPx = rememberLongestWordWidthPx(listOf(step.instruction to bodyLarge, positionText to bodyMedium))
    val density = LocalDensity.current
    BoxWithConstraints {
        val fitsBesideButtons =
            !constraints.hasBoundedWidth ||
                with(density) {
                    longestWordPx <=
                        constraints.maxWidth - (TouchTarget * 2).roundToPx() - iconSlot.roundToPx() - Space.lg.roundToPx()
                }
        // From a font size of 130 % (or when a street name does not fit beside the icon and buttons on
        // a narrow split screen) the buttons go under the step, at the end: beside it they would leave
        // a street's name a column so narrow that it breaks inside the name.
        if (density.fontScale >= LARGE_FONT_SCALE || !fitsBesideButtons) {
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
}

/** From this font scale on, a line of words and the buttons beside it are stacked. */
private const val LARGE_FONT_SCALE = 1.3f

/**
 * The steps of the [directions]' route: each with its icon ([Directions.stepIcon]), its sentence and
 * how far the route then goes. When the route has intermediate stops ([Directions.stops]) and
 * multiple legs, shows each stop's arrival and leg summary above the steps grouped by leg. A tap
 * on a step shows it on the map ([onStep]), as in Google Maps' steps; the tapped one
 * ([Directions.shownStep]) is highlighted while the map marks it.
 */
@Composable
fun RouteStepList(
    directions: Directions,
    onStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
    legArrivals: List<String> = emptyList(),
    placeName: String = "",
) {
    val route = (directions.status as? RouteStatus.Found)?.route
    val legs = route?.legs.orEmpty()
    val shown = directions.shownStep
    Column(modifier) {
        if (directions.stops.isNotEmpty() && legs.size > 1) {
            val ends = routeEnds(directions, placeName)
            val stopIconSlot = maxOf(stepIconSize(), stopBadgeSize())
            SectionHeader("Stops", padding = PaddingValues(horizontal = Space.lg, vertical = Space.sm))
            val bodyLarge = MaterialTheme.typography.bodyLarge
            val bodyMedium = MaterialTheme.typography.bodyMedium
            legs.forEachIndexed { legIndex, leg ->
                val isIntermediate = legIndex < directions.stops.size
                val targetName = if (isIntermediate) directions.stops[legIndex].name else ends.to
                val legText = stopArrivalAndLegText(leg, legArrivals.getOrNull(legIndex), currentDistanceUnit)
                val arriveIndex = if (!leg.stepRange.isEmpty()) leg.stepRange.last else null
                val tapped = arriveIndex != null && arriveIndex == shown
                StepIconAndText(
                    measuredTexts = listOf(targetName to bodyLarge, legText to bodyMedium),
                    iconSlot = stopIconSlot,
                    besideAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = TouchTarget)
                            .background(if (tapped) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            .then(
                                if (arriveIndex != null) {
                                    Modifier.clickable(onClickLabel = "Show on map") { onStep(arriveIndex) }
                                } else {
                                    Modifier
                                },
                            ).semantics(mergeDescendants = true) {
                                if (arriveIndex != null) selected = tapped
                            }.padding(horizontal = Space.lg, vertical = Space.sm),
                    icon = {
                        if (isIntermediate) {
                            StopNumberBadge(legIndex + 1, badgeSize = stopIconSlot)
                        } else {
                            WaypointEndIcon(directions.from == null && directions.reversed)
                        }
                    },
                    text = {
                        Column {
                            Text(targetName, style = bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                legText,
                                style = bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
            }
            legs.forEachIndexed { legIndex, leg ->
                val isIntermediate = legIndex < directions.stops.size
                val targetName = if (isIntermediate) directions.stops[legIndex].name else ends.to
                SectionHeader(
                    factsLine("To $targetName", legSummaryText(leg, currentDistanceUnit)),
                    padding = PaddingValues(start = Space.lg, end = Space.lg, top = Space.lg, bottom = Space.xs),
                )
                for (i in leg.stepRange) {
                    val step = directions.steps.getOrNull(i) ?: continue
                    val shownStep =
                        if (isIntermediate && step.turn == Turn.Arrive) {
                            step.copy(instruction = "Arrive at $targetName.")
                        } else {
                            step
                        }
                    RouteStepRow(directions, shownStep, i, tapped = i == shown, onStep = onStep, iconSlot = stopIconSlot)
                }
            }
        } else {
            directions.steps.forEachIndexed { i, step ->
                RouteStepRow(directions, step, i, tapped = i == shown, onStep = onStep)
            }
        }
    }
}

@Composable
private fun RouteStepRow(
    directions: Directions,
    step: RouteStep,
    index: Int,
    tapped: Boolean,
    onStep: (Int) -> Unit,
    iconSlot: Dp = stepIconSize(),
) {
    val bodyLarge = MaterialTheme.typography.bodyLarge
    val bodyMedium = MaterialTheme.typography.bodyMedium
    val detail =
        stepDetailText(
            step,
            directions.mode,
            currentDistanceUnit,
            showToll = isStepTolled(directions, index, step),
        )
    val measuredTexts =
        buildList {
            add(step.instruction to bodyLarge)
            detail?.let { add(it to bodyMedium) }
        }
    StepIconAndText(
        measuredTexts = measuredTexts,
        iconSlot = iconSlot,
        besideAlignment = Alignment.Top,
        modifier =
            Modifier
                .fillMaxWidth()
                .background(if (tapped) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                .clickable(onClickLabel = "Show on map") { onStep(index) }
                .semantics(mergeDescendants = true) { selected = tapped }
                .padding(horizontal = Space.lg, vertical = Space.md),
        icon = {
            TextIcon(
                directions.stepIcon(step.turn),
                contentDescription = null,
                size = STEP_ICON_SIZE,
                tint = if (tapped) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        text = {
            Column {
                Text(step.instruction, style = bodyLarge)
                detail?.let { text ->
                    Text(
                        text,
                        style = bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    )
}

/**
 * Places [icon] (`iconSlot` wide) beside [text] with [Space.lg] between them, or stacks [icon]
 * above [text] (`Space.xs` gap) when the widest whitespace token of [measuredTexts] does not fit
 * in the width left beside the icon (for example on a 280 dp split screen at 200 % font).
 */
@Composable
private fun StepIconAndText(
    measuredTexts: List<Pair<String, TextStyle>>,
    iconSlot: Dp,
    besideAlignment: Alignment.Vertical,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
    text: @Composable () -> Unit,
) {
    val longestWordPx = rememberLongestWordWidthPx(measuredTexts)
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = if (besideAlignment == Alignment.CenterVertically) Alignment.CenterStart else Alignment.TopStart,
    ) {
        val beside =
            !constraints.hasBoundedWidth ||
                with(density) { longestWordPx <= constraints.maxWidth - iconSlot.roundToPx() - Space.lg.roundToPx() }
        if (beside) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = besideAlignment) {
                Box(Modifier.width(iconSlot), contentAlignment = Alignment.Center) { icon() }
                Spacer(Modifier.width(Space.lg))
                Box(Modifier.weight(1f)) { text() }
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.width(iconSlot), contentAlignment = Alignment.Center) { icon() }
                Spacer(Modifier.height(Space.xs))
                text()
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
    val bodyLarge = MaterialTheme.typography.bodyLarge
    // Nothing for TalkBack to read; the tag is for the tests that watch the rows stay and go.
    Column(modifier.clearAndSetSemantics { testTag = ROUTE_STEPS_LOADING }) {
        val circleSize = stepIconSize()
        for (step in rows) {
            StepIconAndText(
                measuredTexts = step?.let { listOf(it.instruction to bodyLarge) }.orEmpty(),
                iconSlot = circleSize,
                besideAlignment = Alignment.Top,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.md),
                icon = {
                    Box(Modifier.size(circleSize).clip(CircleShape).background(MapSurfaces.skeleton))
                },
                text = {
                    Column {
                        Box(contentAlignment = Alignment.CenterStart) {
                            // The step's own sentence, unseen, holds the row's height.
                            Text(step?.instruction ?: " ", style = bodyLarge, modifier = Modifier.alpha(0f))
                            SkeletonBar(Modifier.fillMaxWidth(0.7f))
                        }
                        if (step == null || step.meters >= 5) {
                            Box(contentAlignment = Alignment.CenterStart) {
                                Text(" ", style = MaterialTheme.typography.bodyMedium)
                                SkeletonBar(Modifier.width(48.dp))
                            }
                        }
                    }
                },
            )
        }
    }
}

/** A step's icon in the list, as Material's icons are, in sp so it scales with the step's text. */
private val STEP_ICON_SIZE = 24.sp

@Composable
private fun stepIconSize(): Dp = with(LocalDensity.current) { STEP_ICON_SIZE.toDp() }
