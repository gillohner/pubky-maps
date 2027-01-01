package to.pubky.maps.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.RouteDragEditOutcome
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteThroughPoint
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.distanceToSegmentMeters
import to.pubky.maps.routing.wrapLongitude
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.LABEL_ICON_SIZE
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.pillShape
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Half-width of the touch corridor along the chosen route line and around each shaping dot. */
internal const val ROUTE_DRAG_HIT_RADIUS_DP = 24f

/** Maximum `through` shaping points allowed on one route, matching [to.pubky.maps.routing.MAX_ROUTE_THROUGH_POINTS]. */
internal const val ROUTE_DRAG_LIMIT_MESSAGE = "You can add up to 5 route points"

/** Target hit on the chosen route when a touch begins. */
sealed interface RouteDragHit {
    data class ThroughDot(
        val index: Int,
        val point: GeoPoint,
    ) : RouteDragHit

    data class Line(
        val point: GeoPoint,
    ) : RouteDragHit
}

/** Active finger-drag state while moving a new or existing `through` point across the map. */
data class RouteDragActive(
    val screenOffset: Offset,
    val editingIndex: Int?,
)

/** Distance in dp from [point] to segment `[a, b]` in screen space. */
internal fun distanceToScreenSegmentDp(
    point: DpOffset,
    a: DpOffset,
    b: DpOffset,
): Float {
    val px = point.x.value
    val py = point.y.value
    val ax = a.x.value
    val ay = a.y.value
    val bx = b.x.value
    val by = b.y.value
    val dx = bx - ax
    val dy = by - ay
    val len2 = dx * dx + dy * dy
    val t = if (len2 <= 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
    return hypot(px - (ax + t * dx), py - (ay + t * dy))
}

/**
 * Checks whether [tapDp] lies within [hitRadiusDp] of an existing `through` dot (checked first) or
 * the chosen [routePoints] polyline. [geoPrefilter] optionally narrows long polylines before calling
 * [project].
 */
internal fun hitTestRouteForDrag(
    tapDp: DpOffset,
    routePoints: List<GeoPoint>,
    throughPoints: List<RouteThroughPoint>,
    project: (GeoPoint) -> DpOffset?,
    hitRadiusDp: Float = ROUTE_DRAG_HIT_RADIUS_DP,
    geoPrefilter: ((GeoPoint, GeoPoint) -> Boolean)? = null,
): RouteDragHit? {
    var bestDotIdx = -1
    var bestDotDist = hitRadiusDp
    for (i in throughPoints.indices) {
        val pt = throughPoints[i].point
        val screen = project(pt) ?: continue
        val dist = hypot(tapDp.x.value - screen.x.value, tapDp.y.value - screen.y.value)
        if (dist <= bestDotDist) {
            bestDotDist = dist
            bestDotIdx = i
        }
    }
    if (bestDotIdx >= 0) return RouteDragHit.ThroughDot(bestDotIdx, throughPoints[bestDotIdx].point)
    if (routePoints.size < 2) return null

    var bestLineDist = hitRadiusDp
    var bestPoint: GeoPoint? = null
    for (i in 0 until routePoints.size - 1) {
        val a = routePoints[i]
        val b = routePoints[i + 1]
        if (geoPrefilter != null && !geoPrefilter(a, b)) continue
        val sa = project(a) ?: continue
        val sb = project(b) ?: continue
        val dist = distanceToScreenSegmentDp(tapDp, sa, sb)
        if (dist <= bestLineDist) {
            bestLineDist = dist
            val dx = sb.x.value - sa.x.value
            val dy = sb.y.value - sa.y.value
            val len2 = dx * dx + dy * dy
            val t =
                if (len2 <=
                    0f
                ) {
                    0f
                } else {
                    (((tapDp.x.value - sa.x.value) * dx + (tapDp.y.value - sa.y.value) * dy) / len2).coerceIn(0f, 1f)
                }
            bestPoint =
                to.pubky.maps.routing
                    .interpolateGeoPoint(a, b, t.toDouble())
        }
    }
    return bestPoint?.let { RouteDragHit.Line(it) }
}

/** Hit-tests the chosen route in [MapState] at [tapDp] using a fast geo prefilter for long lines. */
internal fun MapState.hitTestRouteAtDp(
    tapDp: DpOffset,
    routePoints: List<GeoPoint>,
    throughPoints: List<RouteThroughPoint>,
): RouteDragHit? {
    val vp = viewport ?: return null
    val tapGeo =
        runCatching { positionFromScreenLocation(tapDp) }
            .getOrNull()
            ?.let { pos ->
                if (pos.latitude.isFinite() && pos.longitude.isFinite() && pos.latitude in -90.0..90.0) {
                    GeoPoint(pos.latitude, wrapLongitude(pos.longitude))
                } else {
                    null
                }
            }
    val maxGeoMeters =
        tapGeo?.let {
            val mPerDp = vp.metersPerDpAtCenter.takeIf { it.isFinite() && it > 0.0 } ?: 100.0
            maxOf(500.0, ROUTE_DRAG_HIT_RADIUS_DP * mPerDp * 8.0)
        }
    val prefilter: ((GeoPoint, GeoPoint) -> Boolean)? =
        if (routePoints.size > 512 && tapGeo != null && maxGeoMeters != null) {
            { a, b -> distanceToSegmentMeters(tapGeo, a, b).first <= maxGeoMeters }
        } else {
            null
        }
    return hitTestRouteForDrag(
        tapDp = tapDp,
        routePoints = routePoints,
        throughPoints = throughPoints,
        project = { pt -> runCatching { screenLocationFromPosition(Position(longitude = pt.lon, latitude = pt.lat)) }.getOrNull() },
        geoPrefilter = prefilter,
    )
}

/** Hit-tests the chosen route in [MapState] at [screenOffsetPx] using a fast geo prefilter for long lines. */
internal fun MapState.hitTestRouteAt(
    screenOffsetPx: Offset,
    density: Density,
    routePoints: List<GeoPoint>,
    throughPoints: List<RouteThroughPoint>,
): RouteDragHit? =
    hitTestRouteAtDp(
        tapDp = with(density) { DpOffset(screenOffsetPx.x.toDp(), screenOffsetPx.y.toDp()) },
        routePoints = routePoints,
        throughPoints = throughPoints,
    )

/** Converts a screen pixel [offset] in [MapState] to a valid wrapped [GeoPoint], or null when unprojected. */
internal fun MapState.geoPointAtScreen(
    offset: Offset,
    density: Density,
): GeoPoint? {
    if (viewport == null) return null
    val dp = with(density) { DpOffset(offset.x.toDp(), offset.y.toDp()) }
    val pos = runCatching { positionFromScreenLocation(dp) }.getOrNull() ?: return null
    if (!pos.latitude.isFinite() || !pos.longitude.isFinite() || pos.latitude !in -90.0..90.0) return null
    return GeoPoint(pos.latitude, wrapLongitude(pos.longitude))
}

/**
 * Intercepts press-and-hold gestures within 24 dp of the chosen road route line (or an existing
 * `through` dot) in [PointerEventPass.Initial] without disturbing normal map pans, two-finger
 * pinches, or long-presses beside the line.
 */
@Composable
internal fun Modifier.routeDragGesture(
    enabled: Boolean,
    mapState: MapState,
    routePoints: List<GeoPoint>?,
    throughPoints: List<RouteThroughPoint>,
    canAddMore: Boolean,
    onActiveChange: (RouteDragActive?) -> Unit,
    onTapThroughDot: (Int) -> Unit,
    onDismissRemove: () -> Unit,
    onLimitReached: () -> Unit,
    onCommit: (editingIndex: Int?, dropPoint: GeoPoint, grabbed: GeoPoint) -> Unit,
): Modifier {
    val density = LocalDensity.current
    val currentPoints by rememberUpdatedState(routePoints)
    val currentThrough by rememberUpdatedState(throughPoints)
    return routeDragGesture(
        enabled = enabled,
        key = mapState to density,
        hitTest = { offset ->
            val pts = currentPoints ?: return@routeDragGesture null
            if (pts.size < 2) return@routeDragGesture null
            mapState.hitTestRouteAt(offset, density, pts, currentThrough)
        },
        screenToGeo = { offset -> mapState.geoPointAtScreen(offset, density) },
        canAddMore = canAddMore,
        onActiveChange = onActiveChange,
        onTapThroughDot = onTapThroughDot,
        onDismissRemove = onDismissRemove,
        onLimitReached = onLimitReached,
        onCommit = onCommit,
    )
}

@Composable
fun Modifier.routeDragGesture(
    enabled: Boolean,
    key: Any?,
    hitTest: (Offset) -> RouteDragHit?,
    screenToGeo: (Offset) -> GeoPoint?,
    canAddMore: Boolean,
    onActiveChange: (RouteDragActive?) -> Unit,
    onTapThroughDot: (Int) -> Unit,
    onDismissRemove: () -> Unit,
    onLimitReached: () -> Unit,
    onCommit: (editingIndex: Int?, dropPoint: GeoPoint, grabbed: GeoPoint) -> Unit,
): Modifier {
    val currentEnabled by rememberUpdatedState(enabled)
    val currentHitTest by rememberUpdatedState(hitTest)
    val currentScreenToGeo by rememberUpdatedState(screenToGeo)
    val currentCanAddMore by rememberUpdatedState(canAddMore)
    val currentOnActiveChange by rememberUpdatedState(onActiveChange)
    val currentOnTapDot by rememberUpdatedState(onTapThroughDot)
    val currentOnDismissRemove by rememberUpdatedState(onDismissRemove)
    val currentOnLimit by rememberUpdatedState(onLimitReached)
    val currentOnCommit by rememberUpdatedState(onCommit)
    val haptics = LocalHapticFeedback.current
    return this.pointerInput(key) {
        val touchSlop = viewConfiguration.touchSlop
        val holdMs = (viewConfiguration.longPressTimeoutMillis * 3L / 4L).coerceIn(220L, 350L)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!currentEnabled) {
                currentOnDismissRemove()
                return@awaitEachGesture
            }
            val hit = currentHitTest(down.position)
            if (hit == null) {
                currentOnDismissRemove()
                return@awaitEachGesture
            }
            var aborted = false
            var liftedEarly = false
            var lastPos = down.position
            var maxDist = 0f
            val holdExpired =
                withTimeoutOrNull(holdMs) {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } > 1) {
                            aborted = true
                            break
                        }
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed) {
                            if (change != null && hit is RouteDragHit.ThroughDot && maxDist <= touchSlop) {
                                change.consume()
                            }
                            liftedEarly = true
                            break
                        }
                        lastPos = change.position
                        val dist = hypot(lastPos.x - down.position.x, lastPos.y - down.position.y)
                        if (dist > maxDist) maxDist = dist
                        if (dist > touchSlop) {
                            aborted = true
                            break
                        }
                    }
                    true
                }
            if (!currentEnabled) {
                currentOnDismissRemove()
                return@awaitEachGesture
            }
            if (aborted) {
                currentOnDismissRemove()
                return@awaitEachGesture
            }
            if (liftedEarly && holdExpired != null) {
                if (hit is RouteDragHit.ThroughDot && maxDist <= touchSlop) {
                    currentOnTapDot(hit.index)
                } else {
                    currentOnDismissRemove()
                }
                return@awaitEachGesture
            }
            if (hit is RouteDragHit.Line && !currentCanAddMore) {
                currentOnDismissRemove()
                currentOnLimit()
                consumeUntilAllUp(down)
                return@awaitEachGesture
            }
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            currentOnDismissRemove()
            val editingIndex = (hit as? RouteDragHit.ThroughDot)?.index
            val grabbed =
                when (hit) {
                    is RouteDragHit.ThroughDot -> hit.point
                    is RouteDragHit.Line -> hit.point
                }
            var cancelled = false
            var finalPos = lastPos
            // The dot goes however the gesture ends: released, cancelled, or the drag switched off.
            try {
                currentOnActiveChange(RouteDragActive(screenOffset = lastPos, editingIndex = editingIndex))
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    // A second finger, or the drag switched off, hands the gesture back to the map
                    // unconsumed, so pinch-to-zoom goes on.
                    if (!currentEnabled || event.changes.count { it.pressed } > 1) {
                        cancelled = true
                        break
                    }
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null) {
                        cancelled = true
                        break
                    }
                    change.consume()
                    finalPos = change.position
                    if (!change.pressed) break
                    currentOnActiveChange(RouteDragActive(screenOffset = finalPos, editingIndex = editingIndex))
                }
            } finally {
                currentOnActiveChange(null)
            }
            if (cancelled) return@awaitEachGesture
            val dropPoint = currentScreenToGeo(finalPos)
            if (dropPoint != null) {
                currentOnCommit(editingIndex, dropPoint, grabbed)
            }
        }
    }
}

private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.consumeUntilAllUp(
    @Suppress("UNUSED_PARAMETER") down: PointerInputChange,
) {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        event.changes.forEach { it.consume() }
        if (event.changes.none { it.pressed }) break
    }
}

/** Draws the dragging dot under the user's finger at screen refresh rate. */
@Composable
fun RouteDragFingerDot(drag: RouteDragActive) {
    Canvas(Modifier.fillMaxSize()) {
        val radius = 11.dp.toPx()
        val stroke = 3.dp.toPx()
        val halo = 15.dp.toPx()
        drawCircle(color = MapColors.RouteThroughDragHalo, radius = halo, center = drag.screenOffset)
        drawCircle(color = Color.White, radius = radius, center = drag.screenOffset)
        drawCircle(color = MapColors.RouteCasing, radius = radius, center = drag.screenOffset, style = Stroke(width = stroke))
    }
}

/** Floating `"Remove"` pill anchored beside a tapped `through` dot, clamped inside [safeBounds] and scaling cleanly to 200 % font. */
@Composable
fun RouteThroughRemovePill(
    anchorDp: DpOffset,
    safeBounds: DpRect?,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val padPx = with(density) { Space.md.roundToPx() }
    val belowGapPx = with(density) { Space.lg.roundToPx() }
    val touchTargetPx = with(density) { TouchTarget.roundToPx() }
    val rowOverheadPx =
        with(density) {
            Space.md.roundToPx() * 2 + Space.xs.roundToPx() + LABEL_ICON_SIZE.toDp().roundToPx()
        }
    val anchorXPx = with(density) { anchorDp.x.roundToPx() }
    val anchorYPx = with(density) { anchorDp.y.roundToPx() }
    val safeLeftPx = safeBounds?.let { with(density) { it.left.roundToPx() } }
    val safeTopPx = safeBounds?.let { with(density) { it.top.roundToPx() } }
    val safeRightPx = safeBounds?.let { with(density) { it.right.roundToPx() } }
    val safeBottomPx = safeBounds?.let { with(density) { it.bottom.roundToPx() } }
    val labelText = "Remove"
    val labelStyle = MaterialTheme.typography.labelLarge
    val textMeasurer = rememberTextMeasurer()

    Layout(
        modifier = modifier.fillMaxSize(),
        content = {
            Surface(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = TouchTarget, minHeight = TouchTarget)
                        .clickable(role = Role.Button, onClick = onRemove)
                        .semantics { contentDescription = "Remove route point" },
                shape = pillShape(TouchTarget),
                color = MapSurfaces.control,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = MapSurfaces.edge,
                shadowElevation = Elevation.raised,
            ) {
                Row(
                    Modifier.padding(horizontal = Space.md, vertical = Space.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LabelIcon(AppIcons.Close)
                    Spacer(Modifier.width(Space.xs))
                    Text(
                        labelText,
                        style = labelStyle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val boundMaxX = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE
        val boundMaxY = if (constraints.hasBoundedHeight) constraints.maxHeight else Int.MAX_VALUE
        val clampedLeft = (safeLeftPx ?: 0).coerceIn(0, boundMaxX)
        val clampedTop = (safeTopPx ?: 0).coerceIn(0, boundMaxY)
        val clampedRight =
            when {
                safeRightPx != null && constraints.hasBoundedWidth -> safeRightPx.coerceIn(clampedLeft, constraints.maxWidth)
                safeRightPx != null -> safeRightPx.coerceAtLeast(clampedLeft)
                constraints.hasBoundedWidth -> constraints.maxWidth
                else -> null
            }
        val clampedBottom =
            when {
                safeBottomPx != null && constraints.hasBoundedHeight -> safeBottomPx.coerceIn(clampedTop, constraints.maxHeight)
                safeBottomPx != null -> safeBottomPx.coerceAtLeast(clampedTop)
                constraints.hasBoundedHeight -> constraints.maxHeight
                else -> null
            }
        val minX = clampedLeft + padPx
        val maxX = clampedRight?.let { (it - padPx).coerceAtLeast(minX) }
        val minY = clampedTop + padPx
        val maxY = clampedBottom?.let { (it - padPx).coerceAtLeast(minY) }
        val containerMaxW = if (constraints.hasBoundedWidth) constraints.maxWidth else Constraints.Infinity
        val containerMaxH = if (constraints.hasBoundedHeight) constraints.maxHeight else Constraints.Infinity
        val safeInnerW = maxX?.let { it - minX }
        val textAvailW = safeInnerW?.let { (it - rowOverheadPx).coerceAtLeast(0) } ?: 0
        // Wrap inside safeBounds only when the 2-line label fits without ellipsizing; tighter slivers
        // measure against the container so the pill stays >= TouchTarget and readable.
        val textFitsInSafe =
            safeInnerW != null &&
                safeInnerW >= touchTargetPx &&
                textAvailW > 0 &&
                !textMeasurer
                    .measure(
                        text = labelText,
                        style = labelStyle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        constraints = Constraints(maxWidth = textAvailW),
                    ).hasVisualOverflow
        val availW = if (textFitsInSafe) safeInnerW.coerceAtMost(containerMaxW) else containerMaxW
        val placeable =
            measurables.single().measure(
                Constraints(minWidth = 0, maxWidth = availW, minHeight = 0, maxHeight = containerMaxH),
            )
        val pillW = placeable.width
        val pillH = placeable.height
        val rawTargetX =
            if (maxX != null) {
                (anchorXPx - pillW / 2).coerceIn(minX, (maxX - pillW).coerceAtLeast(minX))
            } else {
                (anchorXPx - pillW / 2).coerceAtLeast(minX)
            }
        val aboveY = anchorYPx - pillH - padPx
        val belowY = anchorYPx + belowGapPx
        val rawTargetY =
            if (maxY != null) {
                if (aboveY >= minY) {
                    aboveY.coerceAtMost((maxY - pillH).coerceAtLeast(minY))
                } else {
                    belowY.coerceIn(minY, (maxY - pillH).coerceAtLeast(minY))
                }
            } else {
                if (aboveY >= minY) aboveY else belowY.coerceAtLeast(minY)
            }
        val containerW = constraints.constrainWidth((clampedRight ?: (rawTargetX + pillW + padPx)).coerceAtLeast(pillW))
        val containerH = constraints.constrainHeight((clampedBottom ?: (rawTargetY + pillH + padPx)).coerceAtLeast(pillH))
        val targetX = rawTargetX.coerceIn(0, (containerW - pillW).coerceAtLeast(0))
        val targetY = rawTargetY.coerceIn(0, (containerH - pillH).coerceAtLeast(0))
        layout(containerW, containerH) {
            // anchorDp and safeBounds are physical root coordinates, so place() avoids RTL double-mirroring.
            placeable.place(targetX, targetY)
        }
    }
}

/** Returns the `through` points to draw as small dots on the map, hiding any dot currently being dragged. */
internal fun visibleThroughPoints(
    directions: Directions?,
    editingIndex: Int?,
): List<GeoPoint> {
    if (directions == null || directions.mode == TravelMode.Transit || directions.status !is RouteStatus.Found) {
        return emptyList()
    }
    val source = if (directions.guiding) directions.throughPointsAhead else directions.throughPoints
    return source.mapIndexedNotNull { i, tp -> if (i == editingIndex) null else tp.point }
}

/** Shows the Undo snackbar or error notice after adding, moving, or removing a `through` point. */
fun handleRouteDragOutcome(
    outcome: RouteDragEditOutcome,
    actionMessage: String,
    directions: DirectionsController,
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope,
) {
    scope.launch {
        snackbarHostState.currentSnackbarData?.dismiss()
        when (outcome) {
            is RouteDragEditOutcome.Applied -> {
                val result =
                    snackbarHostState.showSnackbar(
                        message = actionMessage,
                        actionLabel = "Undo",
                        duration = SnackbarDuration.Short,
                    )
                if (result == SnackbarResult.ActionPerformed) {
                    directions.restoreThroughEdit(outcome.snapshot)
                }
            }

            is RouteDragEditOutcome.KeptPrevious -> {
                snackbarHostState.showSnackbar(
                    message = outcome.message,
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }
}

/** Renders [MaplibreMap] with press-and-hold route dragging, the live finger dot, and the `"Remove"` pill. */
@Composable
internal fun RouteMapWithDragOverlay(
    ui: MapRouteUiState,
    mapState: MapState,
    directions: DirectionsController?,
    directionsState: Directions?,
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope,
    interactions: MapInteractions,
) {
    val foundRoute = (directionsState?.status as? RouteStatus.Found)?.route
    val dragEnabled =
        directions != null &&
            directionsState != null &&
            !directionsState.guiding &&
            directionsState.mode != TravelMode.Transit &&
            foundRoute != null &&
            !ui.mapTapsBlocked &&
            !ui.alongRouteOpenState.value &&
            ui.onMapRoutePickState.value == null
    val throughPoints = if (dragEnabled) directionsState.throughPoints else emptyList()
    val removeIdx = ui.routeThroughRemoveIndexState.value
    LaunchedEffect(dragEnabled, throughPoints.size, mapState.isCameraMoving) {
        if (!dragEnabled || mapState.isCameraMoving || removeIdx == null || removeIdx !in throughPoints.indices) {
            ui.routeThroughRemoveIndexState.value = null
        }
        // Switched off mid-drag (a sheet opened, guidance started): no dot is left under a finger.
        if (!dragEnabled) ui.routeDragActiveState.value = null
    }
    Box(Modifier.fillMaxSize()) {
        MaplibreMap(
            modifier =
                Modifier.fillMaxSize().routeDragGesture(
                    enabled = dragEnabled,
                    mapState = mapState,
                    routePoints = foundRoute?.points,
                    throughPoints = throughPoints,
                    canAddMore = directionsState?.canAddThroughPoint == true,
                    onActiveChange = { active -> ui.routeDragActiveState.value = active },
                    onTapThroughDot = { idx ->
                        ui.routeThroughRemoveIndexState.value =
                            if (ui.routeThroughRemoveIndexState.value == idx) null else idx
                    },
                    onDismissRemove = { ui.routeThroughRemoveIndexState.value = null },
                    onLimitReached = {
                        scope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(ROUTE_DRAG_LIMIT_MESSAGE, duration = SnackbarDuration.Short)
                        }
                    },
                    onCommit = { editingIndex, dropPoint, grabbed ->
                        val dir = directions ?: return@routeDragGesture
                        if (editingIndex != null) {
                            dir.moveThroughPoint(editingIndex, dropPoint) { outcome ->
                                handleRouteDragOutcome(outcome, "Route updated", dir, snackbarHostState, scope)
                            }
                        } else {
                            dir.addThroughPoint(dropPoint, grabbed) { outcome ->
                                handleRouteDragOutcome(outcome, "Route updated", dir, snackbarHostState, scope)
                            }
                        }
                    },
                ),
            state = mapState,
            interactions = interactions,
        ) {
            // No overlay of the library's own: its default draws MapLibre's logo and an attribution line,
            // where the app shows its credits chip; the scale bar and the compass are in MapScreen.
        }
        ui.routeDragActiveState.value?.let { active -> RouteDragFingerDot(active) }
        val activeRemoveIdx = ui.routeThroughRemoveIndexState.value
        val removePoint = activeRemoveIdx?.let { throughPoints.getOrNull(it)?.point }
        val anchorDp =
            if (dragEnabled && removePoint != null && !mapState.isCameraMoving) {
                runCatching {
                    mapState.screenLocationFromPosition(Position(longitude = removePoint.lon, latitude = removePoint.lat))
                }.getOrNull()
            } else {
                null
            }
        val safeBounds =
            ui.uncoveredMapState.value
                ?.takeIf { it.first == directionsState?.placeUri }
                ?.second
        if (activeRemoveIdx != null && anchorDp != null && directions != null) {
            RouteThroughRemovePill(
                anchorDp = anchorDp,
                safeBounds = safeBounds,
                onRemove = {
                    ui.routeThroughRemoveIndexState.value = null
                    directions.removeThroughPoint(activeRemoveIdx) { outcome ->
                        handleRouteDragOutcome(outcome, "Removed route point", directions, snackbarHostState, scope)
                    }
                },
            )
        }
    }
}
