package to.pubky.maps.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.snapTo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** The handle strip at the top of a sheet: a 48 dp touch target with a 32 x 4 pill in its middle. */
val SheetHandleHeight = TouchTarget

/** A stop less than this under the next one is left out ([sheetStops]). */
internal val SheetMinStep = 24.dp

/** A sheet's content fades in over its first 64 dp. */
internal val SheetContentFadeSpan = 64.dp

/** Bottom sheets that are panels (Layers, Map data) stop at Material's 640 dp, centred. */
val PanelSheetMaxWidth = 640.dp

/** A list's share of the lowest stop until its first row is measured: a row of two lines at the normal font. */
private val ListRowFallback = 72.dp

/** The scrim under a sheet of one height (Map data, the list of missing parts). */
private const val SCRIM_ALPHA = 0.32f

/** Which stops a sheet has above its lowest. */
enum class SheetHeights {
    /** One height, its content's (Layers, Map data): it opens, and closes by a drag down. */
    One,

    /** The lowest, and half the screen or its content's height if shorter (or Full when taller at large font). */
    LowestAndHalf,

    /** The lowest, half the screen, and as high as the page goes (a place). */
    Three,

    /**
     * Half the screen, or its content's height if shorter, and as high as its content goes above that
     * (Layers): the map above stays in sight and in reach while the sheet is open, and the rest of the
     * content shows by a drag up or a scroll.
     */
    HalfAndFull,
}

/** What TalkBack's actions on a sheet's handle are called. */
internal const val EXPAND = "Expand"
internal const val COLLAPSE = "Collapse"
internal const val CLOSE = "Close"

/** What TalkBack calls a sheet's handle; it says the sheet's state after it ([sheetStateText]). */
const val SHEET_HANDLE = "Drag handle"

/**
 * One bottom sheet for everything over the map on a phone (a place, a track, the results, Layers, Map data): its
 * stops are anchors of an [AnchoredDraggableState] ([SheetStops]): [SheetStop.Hidden], the lowest
 * (the handle and [header], measured), half the screen, and as high as [header] and [body] go, at
 * most under [topSpace]. [heights] says which it has.
 *
 * - It opens from [SheetStop.Hidden] to [stop] with [Motion.sheet], and goes to each new [stop] the
 *   same way; a stop whose height changes (a page that grows) is animated to, never jumped to.
 * - The handle, the header and [body] drag it. Let go, it settles by [SheetStops.settle] (a flick of
 *   [SheetFlingVelocity] goes to the next stop, never past it), with the sheet spring started at the
 *   finger's speed, and tells [onStopChange] when the sheet has more than one open stop, is closing
 *   ([SheetStop.Hidden]), or closes: with one open stop an already-open cancelled close drag leaves
 *   the owner's stop as it is. A tap on the handle steps lowest → half → full → half.
 *   [body] drags it before it scrolls: up until the sheet is at its top, down once it is at its start.
 *   Only a finger, trackpad or mouse wheel does: a field scrolled into view over the keyboard leaves
 *   the sheet to its stops.
 * - With [onClosed], a drag down from the lowest stop closes it: [onStopChange] hears
 *   [SheetStop.Hidden], and [onClosed] once it is off the screen. A [stop] of [SheetStop.Hidden]
 *   (Back) slides it out the same way.
 * - TalkBack: the sheet is a pane titled [paneTitle]; the handle says its state ("Collapsed", "Half
 *   open", "Open") and has the actions Expand, Collapse and Close.
 * - [above] (the credits and the round buttons) rides on its top edge, fades over the
 *   [RideFadeSpan] before it would reach into [topSpace] ([ride] is told how far), and when [ride]
 *   is given settles to fully shown or hidden when the sheet rests inside that span. [snackbars] show
 *   over [above], else at the bottom over the sheet, [snackbarSpace] over the edge.
 * - [onMapBottom] is told where the map left in view ends when the sheet rests (the top of [above],
 *   else of the sheet, at the stop it is going to): not on each frame of a drag.
 * - [onRestStop] hears the stop the sheet rests at or goes to, once a finger has let go of it;
 *   [onSettledStop] the stop it has arrived at, once its move there has ended.
 * - While [lengthUnknown] (a page still loading) the top stop is the whole room, so half does not
 *   move when the page comes.
 * - With [scrim] (a sheet of one height over the map) a shade under it fades with it, and a tap on it closes it.
 * - With [listBody] (the results), [body] is a list that scrolls itself: it shows at every stop, the
 *   lowest stop is the handle, [header] and the list's first [lowestBody] px (at most half the room),
 *   and the top stop is the whole room. The list ends over the navigation bar.
 * - With [opensAtOnce] (a sheet that takes another's place, its content cross-fading) it shows at
 *   [stop] as soon as it is measured, without rising from the bottom edge.
 * - [onPageHidden] hears whether [body] is out of sight and of TalkBack's reach under [header] (at the
 *   lowest stop), so the header can say what the page would have said ("Loading…").
 */
@Composable
fun MapSheet(
    stop: SheetStop,
    onStopChange: (SheetStop) -> Unit,
    paneTitle: String,
    topSpace: Dp,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
    heights: SheetHeights = SheetHeights.Three,
    onClosed: (() -> Unit)? = null,
    lengthUnknown: Boolean = false,
    scrim: Boolean = false,
    maxSheetWidth: Dp = Dp.Unspecified,
    sheetModifier: Modifier = Modifier,
    above: (@Composable () -> Unit)? = null,
    ride: RideFade? = null,
    snackbars: (@Composable () -> Unit)? = null,
    snackbarSpace: Dp = 0.dp,
    /**
     * When true, places [snackbars] just above the sheet's top edge while that stays below [topSpace],
     * falling back to [snackbarSpace] from the bottom when the sheet is tall enough to reach the top.
     */
    snackbarsAboveSheet: Boolean = false,
    /** Scroll state for the sheet body when [bodyColumn] is true. */
    scrollState: ScrollState = rememberScrollState(),
    onMapBottom: (Dp) -> Unit = {},
    onDragStart: () -> Unit = {},
    onRestStop: (SheetStop) -> Unit = {},
    onSettledStop: (SheetStop) -> Unit = {},
    listBody: Boolean = false,
    lowestBody: Int = 0,
    opensAtOnce: Boolean = false,
    onPageHidden: (Boolean) -> Unit = {},
    header: @Composable () -> Unit,
    body: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val room = constraints.maxHeight.toFloat()
        val handlePx = with(density) { SheetHandleHeight.toPx() }
        val insetPx = with(density) { bottomInset.toPx() }
        val topPx = with(density) { topSpace.toPx() }
        val maxSheet = (room - topPx).coerceAtLeast(handlePx)
        var headerPx by remember { mutableIntStateOf(0) }
        var bodyPx by remember { mutableIntStateOf(0) }
        // A list is measured before the sheet opens (below), so the sheet rises straight to the stop its
        // first row gives; a list with no row to measure opens after a few frames all the same.
        var listWaited by remember { mutableStateOf(false) }
        if (listBody) {
            LaunchedEffect(Unit) {
                repeat(LIST_WAIT_FRAMES) { withFrameNanos {} }
                listWaited = true
            }
        }
        val measured = headerPx > 0 || (listBody && (lowestBody > 0 || listWaited))
        val imeBottomPx = WindowInsets.ime.getBottom(density).toFloat()
        val imeExtraPx = (imeBottomPx - insetPx).coerceAtLeast(0f)
        // A header taller than half the visible room above the keyboard (a large font in split screen,
        // or a small screen with the keyboard open) scrolls with the page: kept in place it would leave
        // the page a strip, or no room at all.
        val visibleSheet = (maxSheet - imeBottomPx).coerceAtLeast(handlePx)
        val headerScrolls =
            (heights == SheetHeights.Three || heights == SheetHeights.LowestAndHalf) &&
                !listBody &&
                measured &&
                handlePx + headerPx > visibleSheet * 0.5f
        // The page's column is measured with its bottom padding (the navigation bar and a margin); a sheet
        // of a header alone adds the bar itself.
        val bodyColumn = !listBody && (body != null || headerScrolls)
        // A sheet whose page has gone (a route that lost its steps) has none to measure: the height
        // last measured is not its.
        if (!bodyColumn && bodyPx != 0) SideEffect { bodyPx = 0 }
        val whole = handlePx + headerPx + (if (bodyColumn) bodyPx.toFloat() else insetPx)
        val lowestWanted =
            when {
                heights == SheetHeights.One -> {
                    (whole + imeExtraPx).coerceAtMost(maxSheet)
                }

                // Never under the handle and the title: half a short window (split screen, a large font)
                // could be less, and the title would be cut at the bottom edge.
                heights == SheetHeights.HalfAndFull -> {
                    (whole + imeExtraPx).coerceAtMost(maxSheet * 0.5f).coerceAtLeast((handlePx + headerPx).coerceAtMost(maxSheet))
                }

                // Until the list's first row is measured, the handle and a row at the normal font size.
                listBody -> {
                    val row = if (lowestBody > 0) lowestBody.toFloat() else with(density) { ListRowFallback.toPx() }
                    (handlePx + headerPx + row + insetPx).coerceAtMost(maxSheet * 0.5f)
                }

                else -> {
                    (handlePx + headerPx + insetPx).coerceAtMost(maxSheet)
                }
            }
        val halfWanted =
            when (heights) {
                SheetHeights.One, SheetHeights.HalfAndFull -> null
                SheetHeights.LowestAndHalf -> (maxSheet * 0.5f).coerceAtMost(whole)
                SheetHeights.Three -> maxSheet * 0.5f
            }
        val fullWanted =
            when {
                heights == SheetHeights.One -> null
                heights == SheetHeights.HalfAndFull -> (whole + imeExtraPx).coerceAtMost(maxSheet)
                heights == SheetHeights.LowestAndHalf -> if (whole > maxSheet * 0.5f) (whole + imeExtraPx).coerceAtMost(maxSheet) else null
                lengthUnknown || listBody || (body != null && bodyPx == 0) -> maxSheet
                else -> (whole + imeExtraPx).coerceAtMost(maxSheet)
            }
        val state = remember { AnchoredDraggableState(SheetStop.Hidden) }
        // Once open, a stop whose height changes moves there with the spatial spring.
        val opened = state.settledValue != SheetStop.Hidden || state.targetValue != SheetStop.Hidden
        val lowest = animatedHeight(lowestWanted, opened)
        val half = halfWanted?.let { animatedHeight(it, opened) }
        val full = fullWanted?.let { animatedHeight(it, opened) }
        val minStep = with(density) { SheetMinStep.toPx() }
        val stops = sheetStops(lowest, half, full, closable = onClosed != null, minStep = minStep)
        val anchors =
            DraggableAnchors {
                SheetStop.Hidden at room
                stops.stops.forEach { it at room - stops.height(it) }
            }
        var dragging by remember { mutableStateOf(false) }
        // Not under a finger: new anchors would snap the sheet to a stop. A release takes them in.
        SideEffect { if (!dragging) state.updateAnchors(anchors, stops.resolve(state.targetValue)) }

        val scope = rememberCoroutineScope()
        val flingPx = with(density) { SheetFlingVelocity.toPx() }
        val currentStops by rememberUpdatedState(stops)
        val currentOnStopChange by rememberUpdatedState(onStopChange)
        val currentOnClosed by rememberUpdatedState(onClosed)
        val currentOnDragStart by rememberUpdatedState(onDragStart)
        val wanted by rememberUpdatedState(stop)
        // The stop the sheet goes to by the user's own move, so the same stop coming back as [stop] does
        // not start the move again (and lose the finger's speed).
        var userTarget by remember { mutableStateOf<SheetStop?>(null) }
        // A sheet that takes another's place is put at its stop the first time, not slid there.
        var shownOnce by remember { mutableStateOf(false) }
        val currentOnRestStop by rememberUpdatedState(onRestStop)

        // The handle and the header move with the sheet, so the drag is measured from where the finger
        // is on the screen: Compose skips a move that leaves the finger where it was on the node, which
        // is every second one when the sheet follows a finger that moves by equal steps a frame apart
        // (an emulator's swipe), and the sheet would follow it only half the way.
        val finger = remember { FingerOnScreen() }
        // Compose scrolls a focused field into view (the keyboard came) with the same source as a finger's
        // scroll, and nothing lets go after it: only a finger, trackpad pan or mouse wheel on the page
        // drags the sheet.
        val bodyTouch = remember { BodyTouch() }

        fun cancelWheelSettle() {
            bodyTouch.wheel = false
            bodyTouch.wheelSettle?.cancel()
            bodyTouch.wheelSettle = null
        }

        fun endWheelDrag() {
            cancelWheelSettle()
            dragging = false
        }

        // The stop asked for as the sheet has it now: one left out (the page got shorter) is the next
        // one up, and the sheet goes back to it when it comes back.
        val wantedStop = stops.resolve(stop)
        // A sheet that was open when its screen was left and comes back with it (Back from a page opened
        // over the map, a turned phone) stands at its stop at once: only a sheet that opens rises.
        var wasOpen by rememberSaveable { mutableStateOf(false) }
        var restoring by remember { mutableStateOf(wasOpen) }
        var snapRestFade by remember { mutableStateOf(false) }
        LaunchedEffect(wantedStop, measured) {
            if (!measured && stop != SheetStop.Hidden) return@LaunchedEffect
            if (wantedStop == userTarget) return@LaunchedEffect
            endWheelDrag()
            userTarget = null
            val restored = restoring && wantedStop != SheetStop.Hidden
            restoring = false
            wasOpen = wantedStop != SheetStop.Hidden
            // As is a sheet that takes another's place: put at its stop the first time, not slid there.
            val atOnce = opensAtOnce && !shownOnce && wantedStop != SheetStop.Hidden
            shownOnce = true
            if (restored || atOnce) {
                snapRestFade = true
                try {
                    state.snapTo(wantedStop)
                    repeat(2) { withFrameNanos {} }
                } finally {
                    snapRestFade = false
                }
            } else {
                state.animateTo(wantedStop, Motion.sheet())
            }
        }
        // Where the sheet rests or goes: told when it changes, not while a finger moves the sheet.
        LaunchedEffect(state) {
            snapshotFlow { if (dragging) null else state.targetValue }.collect { it?.let(currentOnRestStop) }
        }
        // Where the sheet has arrived: told when a move has ended, not when it starts.
        val currentOnSettledStop by rememberUpdatedState(onSettledStop)
        LaunchedEffect(state) {
            snapshotFlow { state.settledValue }.collect { currentOnSettledStop(it) }
        }
        // A stop the sheet rests at or goes to that the page has since left out (it got shorter): to the
        // stop that stands for it now.
        // Only for the target it was keyed on: another move may have started meanwhile (a new place in the
        // sheet of a link being read), and a stale stop of the old stops must not undo it.
        val shownTarget = state.targetValue
        val resolvedTarget = stops.resolve(shownTarget)
        LaunchedEffect(resolvedTarget, shownTarget) {
            if (resolvedTarget != shownTarget && state.targetValue == shownTarget && !dragging) {
                state.animateTo(resolvedTarget, Motion.sheet())
            }
        }
        // Off the screen after a close: the owner takes the sheet away.
        LaunchedEffect(state) {
            snapshotFlow { wanted == SheetStop.Hidden && state.settledValue == SheetStop.Hidden && !state.isAnimationRunning }
                .collect { if (it) currentOnClosed?.invoke() }
        }

        fun height(): Float = room - (state.offset.takeUnless { it.isNaN() } ?: room)

        /** Moves the sheet by [delta] px (down is positive), within its stops; returns what it took. */
        fun dragBy(delta: Float): Float {
            if (!dragging) {
                dragging = true
                currentOnDragStart()
                // A finger catches a sheet that is still moving: its spring stops where it is.
                scope.launch(start = CoroutineStart.UNDISPATCHED) { state.anchoredDrag(MutatePriority.UserInput) {} }
            }
            val offset = state.offset.takeUnless { it.isNaN() } ?: return 0f
            val stopsNow = currentStops
            val highest = room - stopsNow.height(stopsNow.stops.last())
            val lowestAllowed = if (stopsNow.closable) room else room - stopsNow.height(stopsNow.stops.first())
            val next = (offset + delta).coerceIn(highest, lowestAllowed)
            return state.dispatchRawDelta(next - offset)
        }

        /** Lets go of the sheet with [velocityDown] px/s and settles it at the stop the rule picks. */
        fun release(velocityDown: Float) {
            if (!dragging) return
            dragging = false
            val next = currentStops.settle(height(), -velocityDown, flingPx)
            // With a single open stop there is no other height to pick: only a close drag or a
            // release while closing changes the owner's stop, so a cancelled close from open does
            // not save Full (which would jump open if more stops appear later), while catching a
            // closing sheet back open still lets Back close it again.
            if (next == SheetStop.Hidden || wanted == SheetStop.Hidden || currentStops.stops.size > 1) {
                userTarget = next
                currentOnStopChange(next)
            }
            // Holding the sheet before the anchors that changed under the finger come in, so they move
            // the settle's end instead of snapping the sheet; the stop it goes to is its target meanwhile.
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                state.anchoredDrag(next) { latest, target ->
                    val from = state.offset
                    val to = latest.positionOf(target)
                    if (!to.isNaN() && abs(to - from) >= 0.5f) {
                        animate(from, to, velocityDown, Motion.sheet()) { value, speed -> dragTo(value, speed) }
                    }
                }
            }
        }

        fun moveTo(next: SheetStop) {
            endWheelDrag()
            userTarget = next
            currentOnStopChange(next)
            scope.launch { state.animateTo(next, Motion.sheet()) }
        }

        val currentRelease by rememberUpdatedState { velocity: Float -> release(velocity) }

        fun scheduleWheelSettle() {
            bodyTouch.wheel = true
            bodyTouch.wheelSettle?.cancel()
            bodyTouch.wheelSettle =
                scope.launch {
                    delay(WHEEL_SETTLE_MS)
                    while (finger.down) snapshotFlow { !finger.down }.first { it }
                    bodyTouch.wheel = false
                    bodyTouch.wheelSettle = null
                    if (!finger.down && !bodyTouch.down && !bodyTouch.panning && dragging) currentRelease(0f)
                }
        }

        fun dragByFinger(delta: Float) {
            cancelWheelSettle()
            val at = finger.y
            // The first move is the gesture's own, after its touch slop.
            val moved = if (!dragging || at.isNaN() || finger.followedTo.isNaN()) delta else at - finger.followedTo
            finger.followedTo = at
            dragBy(moved)
        }
        val dragState = rememberDraggableState { delta -> dragByFinger(delta) }
        val dragsSheet =
            Modifier
                .onGloballyPositioned { finger.node = it }
                .pointerInput(finger) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            finger.down = event.changes.any { it.pressed }
                            val change = event.changes.firstOrNull() ?: continue
                            finger.node?.takeIf { it.isAttached }?.let { finger.y = it.localToRoot(change.position).y }
                        }
                    }
                }.draggable(
                    state = dragState,
                    orientation = Orientation.Vertical,
                    onDragStopped = { velocity ->
                        // What the finger moved since the last move the sheet was given.
                        if (dragging && !finger.y.isNaN() && !finger.followedTo.isNaN()) dragBy(finger.y - finger.followedTo)
                        finger.followedTo = Float.NaN
                        release(velocity)
                    },
                )
        val currentRoom by rememberUpdatedState(room)
        val currentWheelStepPx by rememberUpdatedState(with(density) { MouseWheelStep.toPx() })
        val currentDragBy by rememberUpdatedState { delta: Float -> dragBy(delta) }
        val bodyTouched =
            Modifier.pointerInput(bodyTouch) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val down = event.changes.any { it.pressed }
                        val panning =
                            when (event.type) {
                                PointerEventType.PanStart, PointerEventType.PanMove -> true
                                PointerEventType.PanEnd, PointerEventType.Exit -> false
                                else -> bodyTouch.panning && !down
                            }
                        val wasActive = bodyTouch.down || bodyTouch.panning
                        bodyTouch.down = down
                        bodyTouch.panning = panning
                        val nowActive = down || panning
                        if (nowActive) {
                            cancelWheelSettle()
                        } else if (event.type == PointerEventType.Scroll) {
                            scheduleWheelSettle()
                            val finalEvent = awaitPointerEvent(PointerEventPass.Final)
                            if (finalEvent.type == PointerEventType.Scroll) {
                                var deltaY = 0f
                                finalEvent.changes.forEach { change ->
                                    if (!change.isConsumed && change.scrollDelta.y != 0f) {
                                        deltaY -= change.scrollDelta.y * currentWheelStepPx
                                        change.consume()
                                    }
                                }
                                if (deltaY != 0f) {
                                    val stopsNow = currentStops
                                    val highest = currentRoom - stopsNow.height(stopsNow.stops.last())
                                    val lowestAllowed =
                                        if (stopsNow.closable) currentRoom else currentRoom - stopsNow.height(stopsNow.stops.first())
                                    val offset = state.offset
                                    if (!offset.isNaN() &&
                                        ((deltaY < 0f && offset > highest + 0.5f) || (deltaY > 0f && offset < lowestAllowed - 0.5f))
                                    ) {
                                        currentDragBy(deltaY)
                                        scheduleWheelSettle()
                                    }
                                }
                            }
                        }
                        // The page's fling lets go of the sheet at the finger's or trackpad's speed.
                        // Without one (a finger that moved the cursor to a hidden line, or a trackpad
                        // pan ending without a fling) the sheet is let go here.
                        if (wasActive && !nowActive && dragging) {
                            scope.launch {
                                repeat(FLING_WAIT_FRAMES) { withFrameNanos {} }
                                if (!bodyTouch.active) currentRelease(0f)
                            }
                        }
                    }
                }
            }
        val bodyDrags =
            remember {
                object : NestedScrollConnection {
                    override fun onPreScroll(
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset {
                        if (!bodyTouch.active) return Offset.Zero
                        if (bodyTouch.wheel && !bodyTouch.down && !bodyTouch.panning && source == NestedScrollSource.UserInput &&
                            available.y != 0f
                        ) {
                            scheduleWheelSettle()
                        }
                        // Finger, trackpad or wheel up: the sheet rises to its top before the page scrolls.
                        val top = currentRoom - currentStops.height(currentStops.stops.last())
                        if (available.y < 0 && source == NestedScrollSource.UserInput && state.offset > top + 0.5f) {
                            return Offset(0f, currentDragBy(available.y))
                        }
                        return Offset.Zero
                    }

                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset {
                        if (!bodyTouch.active) return Offset.Zero
                        // Finger, trackpad or wheel down with the page at its start: the sheet lowers.
                        if (available.y > 0 && source == NestedScrollSource.UserInput) return Offset(0f, currentDragBy(available.y))
                        return Offset.Zero
                    }

                    override suspend fun onPreFling(available: Velocity): Velocity {
                        cancelWheelSettle()
                        if (!dragging) return Velocity.Zero
                        currentRelease(available.y)
                        return available
                    }
                }
            }

        val restStop = state.targetValue
        var reportedTop by remember { mutableFloatStateOf(Float.NaN) }
        val pageScroll = scrollState
        // Below its top a page whose header scrolls with it is back at its start, so the lowest stop shows the header.
        LaunchedEffect(stop, headerScrolls) {
            if (headerScrolls && stop != SheetStop.Full) pageScroll.animateScrollTo(0)
        }
        val scrimShown = scrim && onClosed != null
        // A page under its header, on a sheet with a stop above its lowest (not a sheet of one stop, whose
        // page shows whole there, nor a list, which is what the lowest stop shows, nor a sheet whose lowest
        // stop shows half the screen of its page): at the lowest stop it lies in the room kept for the
        // navigation bar.
        val pageUnderHeader =
            body != null && bodyColumn && (heights == SheetHeights.LowestAndHalf || heights == SheetHeights.Three) && stops.stops.size > 1
        // Under a header that stays in place the page fades; one whose header scrolls with it is cut off
        // at the header's end instead, as the header is in the same column and must stay.
        val pageFades = pageUnderHeader && !headerScrolls
        val pageCut = pageUnderHeader && headerScrolls
        val lowestNow by rememberUpdatedState(stops.height(stops.stops.first()))
        val fadeSpanPx = with(density) { SheetContentFadeSpan.toPx() }

        fun pageAlpha(): Float = ((height() - lowestNow) / fadeSpanPx).coerceIn(0f, 1f)
        val pageHidden by remember(pageUnderHeader, room) { derivedStateOf { pageUnderHeader && pageAlpha() <= 0f } }
        val currentOnPageHidden by rememberUpdatedState(onPageHidden)
        LaunchedEffect(pageHidden) { currentOnPageHidden(pageHidden) }
        var abovePx by remember { mutableIntStateOf(0) }
        if (above == null && abovePx != 0) SideEffect { abovePx = 0 }
        val rideSpanPx = with(density) { RideFadeSpan.roundToPx() }
        val topLimitPx = with(density) { topSpace.roundToPx() }
        // A sheet whose resting top lands with the riding controls inside the fade zone would leave
        // them partly faded in the gap under the bar: settle them cleanly to hidden (< 0.5, where
        // they take no tap) or fully shown (>= 0.5) once they enter that zone for such a stop.
        val restAlphaTarget by remember(ride, rideSpanPx, topLimitPx) {
            derivedStateOf {
                val target = state.targetValue
                if (dragging || ride == null || abovePx <= 0 || target == SheetStop.Hidden) return@derivedStateOf null
                val targetTop = state.anchors.positionOf(target)
                if (targetTop.isNaN()) return@derivedStateOf null
                val atTarget = rideAlpha(targetTop.roundToInt() - abovePx, topLimitPx, rideSpanPx)
                if (atTarget <= 0f || atTarget >= 1f) return@derivedStateOf null
                val current = state.offset
                if (current.isNaN()) return@derivedStateOf null
                val atCurrent = rideAlpha(current.roundToInt() - abovePx, topLimitPx, rideSpanPx)
                if (atCurrent < 1f && (atCurrent > 0f || atTarget < 0.5f)) {
                    if (atTarget >= 0.5f) 1f else 0f
                } else {
                    null
                }
            }
        }
        val restMix = remember { Animatable(0f) }
        val restTargetAnim = remember { Animatable(0f) }
        LaunchedEffect(restAlphaTarget) {
            val target = restAlphaTarget
            if (target == null) {
                snapRestFade = false
                restMix.animateTo(0f, Motion.effects())
            } else if (snapRestFade) {
                snapRestFade = false
                restTargetAnim.snapTo(target)
                restMix.snapTo(1f)
            } else {
                if (restMix.value <= 0f) restTargetAnim.snapTo(target)
                launch { restTargetAnim.animateTo(target, Motion.effects()) }
                restMix.animateTo(1f, Motion.effects())
            }
        }
        Layout(
            contents =
                listOf(
                    {
                        if (scrimShown) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = (height() / stops.height(stops.stops.first())).coerceIn(0f, 1f) }
                                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = SCRIM_ALPHA))
                                    .pointerInput(Unit) { detectTapGestures { moveTo(SheetStop.Hidden) } }
                                    .clearAndSetSemantics {},
                            )
                        }
                    },
                    // Composed at every stop: a short page's top stop can be low, and what rides on it fades
                    // by where the sheet's top is, not by the stop's name.
                    { above?.let { Box(Modifier.onSizeChanged { abovePx = it.height }) { it() } } },
                    {
                        val edgeCache = remember { SheetEdgeCache() }
                        Surface(
                            modifier =
                                sheetModifier
                                    .semantics { this.paneTitle = paneTitle }
                                    .sheetEdge(MapSurfaces.edge, LocalWindowInfo.current.containerSize.width, edgeCache),
                            shape = SheetShape,
                            color = MapSurfaces.sheet,
                            shadowElevation = Elevation.raised,
                        ) {
                            Column(
                                Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = (height() / SheetContentFadeSpan.toPx()).coerceIn(0f, 1f) },
                            ) {
                                Column(dragsSheet.wrapContentHeight(Alignment.Top, unbounded = true)) {
                                    SheetHandle(
                                        stops = stops,
                                        stop = restStop,
                                        onTap = { moveTo(stops.afterTap(restStop)) },
                                        onMove = ::moveTo,
                                    )
                                    if (!headerScrolls) Box(Modifier.onSizeChanged { headerPx = it.height }) { header() }
                                }
                                if (listBody && body != null) {
                                    // The list scrolls itself and drags the sheet first; it ends over the
                                    // navigation bar, so at the lowest stop no second row shows behind it.
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .weight(1f)
                                            .padding(bottom = bottomInset)
                                            .clipToBounds()
                                            // Not yet open, the sheet has no height: the list is laid out as
                                            // high as the lowest stop can get, so its first row is measured.
                                            .then(if (opened) Modifier else Modifier.measuredAtLeast((maxSheet * 0.5f).roundToInt()))
                                            .then(bodyTouched)
                                            .nestedScroll(bodyDrags),
                                    ) { body() }
                                } else if (bodyColumn) {
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .weight(1f)
                                            .imePadding()
                                            // At the lowest stop the page is under the header, in the room
                                            // kept for the navigation bar: it fades in over the sheet's first
                                            // 64 dp above that stop, and TalkBack reaches it only from there.
                                            // Hidden, it is not placed either, so a touch in that room (the
                                            // start of a home swipe) reaches nothing of the page.
                                            .graphicsLayer { if (pageFades) alpha = pageAlpha() }
                                            .then(if (pageHidden && pageFades) Modifier.clearAndSetSemantics {} else Modifier)
                                            // The page under a header that scrolls with it: nothing of it is
                                            // drawn in the navigation bar's room at the lowest stop; the room
                                            // opens over the same 64 dp the fade takes.
                                            .drawWithContent {
                                                if (pageCut) {
                                                    val cut = insetPx * (1f - pageAlpha())
                                                    clipRect(bottom = size.height - cut) { this@drawWithContent.drawContent() }
                                                } else {
                                                    drawContent()
                                                }
                                            }.layout { measurable, constraints ->
                                                val page = measurable.measure(constraints)
                                                // The header is in this column when it scrolls with the page: that column stays.
                                                layout(page.width, page.height) { if (!(pageHidden && pageFades)) page.place(0, 0) }
                                            }.then(bodyTouched)
                                            .nestedScroll(bodyDrags)
                                            .verticalScroll(pageScroll),
                                    ) {
                                        Column(
                                            Modifier
                                                // The scroll viewport's minimum height is not the page's: measure the page itself.
                                                .wrapContentHeight(Alignment.Top)
                                                .onSizeChanged { bodyPx = if (headerScrolls) it.height - headerPx else it.height }
                                                // The page's end keeps a margin over the navigation bar.
                                                .padding(bottom = bottomInset + Space.lg),
                                        ) {
                                            if (headerScrolls) Box(Modifier.onSizeChanged { headerPx = it.height }) { header() }
                                            // One place for the page, whatever its header does, so it keeps
                                            // its state when the header starts or stops scrolling with it.
                                            // Cut off under such a header, it is not placed either: TalkBack
                                            // and a touch in the navigation bar's room reach nothing of it.
                                            val cutOff = pageHidden && pageCut
                                            Box(
                                                Modifier
                                                    .then(if (cutOff) Modifier.clearAndSetSemantics {} else Modifier)
                                                    .layout { measurable, constraints ->
                                                        val page = measurable.measure(constraints)
                                                        layout(page.width, page.height) { if (!cutOff) page.place(0, 0) }
                                                    },
                                            ) { body?.invoke() }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    { snackbars?.invoke() },
                ),
        ) { (scrimMeasurables, aboveMeasurables, sheetMeasurables, snackbarMeasurables), constraints ->
            val width = constraints.maxWidth
            val offset = state.offset.takeUnless { it.isNaN() }?.roundToInt() ?: constraints.maxHeight
            val sheetHeight = (constraints.maxHeight - offset).coerceAtLeast(0)
            val sheetWidth = if (maxSheetWidth == Dp.Unspecified) width else minOf(width, maxSheetWidth.roundToPx())
            val sheet = sheetMeasurables.first().measure(Constraints.fixed(sheetWidth, sheetHeight))
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val scrimPlaced = scrimMeasurables.firstOrNull()?.measure(Constraints.fixed(width, constraints.maxHeight))
            val abovePlaced = aboveMeasurables.firstOrNull()?.measure(loose)
            val snackbar = snackbarMeasurables.firstOrNull()?.measure(loose)
            val top = topSpace.roundToPx()
            layout(width, constraints.maxHeight) {
                scrimPlaced?.place(0, 0)
                sheet.place((width - sheetWidth) / 2, offset)
                // Fading over the last RideFadeSpan before it would reach under the search bar, and left
                // unplaced (so neither drawn nor touchable) from there.
                val rawAlpha = abovePlaced?.let { rideAlpha(offset - it.height, top, rideSpanPx) } ?: 0f
                val alpha =
                    when {
                        abovePlaced == null -> 0f
                        snapRestFade -> restAlphaTarget ?: rawAlpha
                        else -> (rawAlpha + (restTargetAnim.value - rawAlpha) * restMix.value).coerceIn(0f, 1f)
                    }
                ride?.alpha = alpha
                val shownAbove = abovePlaced?.takeIf { alpha > 0f }
                shownAbove?.placeWithLayer(0, offset - shownAbove.height) { this.alpha = alpha }
                // The map's room from where the sheet rests, kept while a finger moves it.
                // Not before it opens: a room measured off a sheet still at the bottom edge is no room it leaves.
                val restTop =
                    if (dragging || restStop == SheetStop.Hidden) {
                        reportedTop
                    } else {
                        state.anchors.positionOf(restStop).takeUnless { it.isNaN() } ?: Float.NaN
                    }
                if (!restTop.isNaN()) {
                    reportedTop = restTop
                    val aboveAtRest =
                        abovePlaced?.takeIf {
                            val atRest = rideAlpha(restTop.roundToInt() - it.height, top, rideSpanPx)
                            if (ride != null) atRest >= 0.5f else atRest > 0f
                        }
                    onMapBottom((restTop - (aboveAtRest?.height ?: 0)).toDp())
                }
                if (snackbar != null) {
                    val aboveBottom = constraints.maxHeight - snackbarSpace.roundToPx() - snackbar.height
                    // Keep the snackbar above the sheet while controls ride on it instead of dropping onto the header on small phones at 200 % font.
                    val overAbove = shownAbove?.let { (offset - it.height - snackbar.height).coerceAtLeast(Space.xs.roundToPx()) }
                    val overSheet =
                        if (snackbarsAboveSheet) {
                            (offset - snackbar.height).takeIf { it >= top }
                        } else {
                            null
                        }
                    val y = overSheet ?: if (overAbove != null) minOf(overAbove, aboveBottom) else aboveBottom
                    snackbar.place((width - snackbar.width) / 2, y)
                }
            }
        }
    }
}

/** Where the finger that drags a sheet is on the screen (root px), and up to where the sheet has followed it. */
private class FingerOnScreen {
    var node: LayoutCoordinates? = null
    var y = Float.NaN
    var followedTo = Float.NaN
    var down by mutableStateOf(false)
}

/** Whether a pointer input (finger, trackpad pan, or wheel scroll) is moving a sheet's body. */
private class BodyTouch {
    var down = false
    var panning = false
    var wheel = false
    var wheelSettle: Job? = null

    val active: Boolean
        get() = down || panning || wheel
}

/** How many frames after the finger lifted the page's fling has to let go of the sheet. */
private const val FLING_WAIT_FRAMES = 2

/** How long after the last wheel scroll delta before settling the sheet to its nearest stop. */
private const val WHEEL_SETTLE_MS = 160L

/** Fallback wheel scroll distance per tick when the child list is at an edge and ignores the scroll. */
private val MouseWheelStep = 64.dp

private class SheetEdgeCache {
    val path = Path()
    var width = Float.NaN
    var radius = Float.NaN
    var strokeWidth = Float.NaN
    var stroke = Stroke(0f)
}

/**
 * The sheet's [edge] (dark only, null in light): along its rounded top, and down its sides only where
 * it is narrower than the window ([windowWidth], px), as a centred sheet on a wide screen. Dark, the
 * sheet's fill is within 1.2:1 of both default dark styles' land, so the edge is what shows where the
 * sheet starts, as on the side panel; a line down the screen's own edges and along the navigation bar
 * would frame nothing.
 */
private fun Modifier.sheetEdge(
    edge: BorderStroke?,
    windowWidth: Int,
    cache: SheetEdgeCache,
): Modifier =
    if (edge == null) {
        this
    } else {
        drawWithContent {
            drawContent()
            if (size.width <= 0f || size.height <= 0f) return@drawWithContent
            val stroke = edge.width.toPx()
            if (stroke <= 0f) return@drawWithContent
            val half = stroke / 2f
            val corner = minOf(SheetCorner.toPx(), size.height, size.width / 2f)
            val radius = (corner - half).coerceAtLeast(0f)
            val left = half
            val right = size.width - half
            val topArcBottom = half + radius
            if (cache.width != size.width || cache.radius != radius || cache.strokeWidth != stroke) {
                cache.width = size.width
                cache.radius = radius
                cache.strokeWidth = stroke
                cache.stroke = Stroke(width = stroke)
                cache.path.apply {
                    rewind()
                    if (radius > 0f) {
                        moveTo(left, topArcBottom)
                        arcTo(Rect(left, half, left + 2 * radius, half + 2 * radius), 180f, 90f, false)
                        lineTo(right - radius, half)
                        arcTo(Rect(right - 2 * radius, half, right, half + 2 * radius), 270f, 90f, false)
                    } else {
                        moveTo(minOf(left, right), half)
                        lineTo(maxOf(left, right), half)
                    }
                }
            }
            clipRect {
                drawPath(cache.path, edge.brush, style = cache.stroke)
                if (size.width < windowWidth && size.height > topArcBottom) {
                    drawLine(edge.brush, Offset(left, size.height), Offset(left, topArcBottom), strokeWidth = stroke)
                    drawLine(edge.brush, Offset(right, topArcBottom), Offset(right, size.height), strokeWidth = stroke)
                }
            }
        }
    }

/** Measured at least [min] px high though its room is lower, and drawn from its top: what does not fit is cut off by its parent. */
private fun Modifier.measuredAtLeast(min: Int): Modifier =
    layout { measurable, constraints ->
        val height = maxOf(constraints.maxHeight, min)
        val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
        layout(placeable.width, constraints.maxHeight) { placeable.place(0, 0) }
    }

/** How many frames a sheet waits for its list's first row before it opens without one. */
private const val LIST_WAIT_FRAMES = 3

/** [target] as the sheet's stop height: at once until the sheet has [opened], then with the spatial spring. */
@Composable
private fun animatedHeight(
    target: Float,
    opened: Boolean,
): Float {
    val height = remember { Animatable(target) }
    LaunchedEffect(target, opened) {
        if (opened) height.animateTo(target, Motion.spatial()) else height.snapTo(target)
    }
    // Not yet open, the height is the one measured now: a frame late, the sheet would open to a stop
    // the measure has since left out.
    return if (opened) height.value else target
}

/**
 * The handle: a 48 dp strip with a 32 x 4 pill. A tap steps the sheet ([SheetStops.afterTap]);
 * TalkBack hears the sheet's state and gets Expand, Collapse and Close.
 */
@Composable
private fun SheetHandle(
    stops: SheetStops,
    stop: SheetStop,
    onTap: () -> Unit,
    onMove: (SheetStop) -> Unit,
) {
    val state = sheetStateText(stops, stop)
    val expand = stops.expanded(stop)
    val collapse = stops.collapsed(stop)
    // A sheet of one height has nothing for a tap to do: only TalkBack's Close.
    val steps = stops.stops.size > 1
    Box(
        Modifier
            .fillMaxWidth()
            .height(SheetHandleHeight)
            .then(if (steps) Modifier.clickable(onClick = onTap) else Modifier)
            .semantics {
                contentDescription = SHEET_HANDLE
                state?.let { stateDescription = it }
                if (steps) {
                    onClick(label = if (expand != null) EXPAND else COLLAPSE) {
                        onTap()
                        true
                    }
                }
                customActions =
                    listOfNotNull(
                        expand?.let { to ->
                            CustomAccessibilityAction(EXPAND) {
                                onMove(to)
                                true
                            }
                        },
                        collapse?.let { to ->
                            CustomAccessibilityAction(COLLAPSE) {
                                onMove(to)
                                true
                            }
                        },
                        CustomAccessibilityAction(CLOSE) {
                            onMove(SheetStop.Hidden)
                            true
                        }.takeIf { stops.closable },
                    )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = 32.dp, height = 4.dp)
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), CircleShape),
        )
    }
}

/** How far the controls riding on a sheet are faded, by a [RideFadeSpan] over the search bar: 1 is shown, 0 gone. */
@Stable
class RideFade {
    var alpha by mutableFloatStateOf(1f)
}

/** Over this span before their top would reach under the search bar, the controls riding on a sheet fade out. */
val RideFadeSpan = 64.dp

/** The alpha of controls whose top is at [controlsTop], [span] or more under [limit] wholly shown, at it gone (pixels). */
fun rideAlpha(
    controlsTop: Int,
    limit: Int,
    span: Int,
): Float = if (span <= 0) (if (controlsTop >= limit) 1f else 0f) else ((controlsTop - limit).toFloat() / span).coerceIn(0f, 1f)

/**
 * Where a phone's sheet sits on the map screen, as [MapSheet] takes it: [topSpace] free for the search
 * bar, [bottomInset] of the navigation bar under it, [above] riding on its top edge ([ride] told how
 * far it fades), [snackbars] over it, [snackbarSpace] over the bottom edge when nothing rides, and
 * [onMapBottom] told where the map left in view ends. [sheetModifier] goes on the sheet itself.
 */
class SheetFrame(
    val topSpace: Dp,
    val bottomInset: Dp,
    val sheetModifier: Modifier = Modifier,
    val above: (@Composable () -> Unit)? = null,
    val ride: RideFade? = null,
    val snackbars: (@Composable () -> Unit)? = null,
    val snackbarSpace: Dp = 0.dp,
    val onMapBottom: (Dp) -> Unit = {},
    /** The sheet takes the place of another one: it shows at its stop at once ([MapSheet]'s `opensAtOnce`). */
    val opensAtOnce: Boolean = false,
)
