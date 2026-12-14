package to.pubky.maps.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.snapFlingBehavior
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.RideFade
import to.pubky.maps.ui.RideFadeSpan
import to.pubky.maps.ui.SheetFlingVelocity
import to.pubky.maps.ui.SheetShape
import to.pubky.maps.ui.rideAlpha
import kotlin.math.abs
import kotlin.math.roundToInt

/** How much of the results list shows: its first row, half the screen, or all of it. */
enum class SheetHeight { Peek, Half, Full }

/** The strip at the top of the sheet that holds the drag handle. */
private val HandleHeight = 24.dp

/** The lowest height until the first row has been measured: the handle and a row at the normal font size. */
private val FallbackPeekHeight = 120.dp

/**
 * The least a lowest height must lie below half the screen to be one of its own: a closer one would
 * look like half, and the handle's tap or TalkBack's resize from it would seem to do nothing.
 */
private val PeekStep = HandleHeight

/**
 * The results over the map on a phone, as in Google Maps and CoMaps: a sheet at the bottom that the
 * handle drags between its first row ([SheetHeight.Peek]), half the screen ([SheetHeight.Half]) and the whole height below the search bar ([SheetHeight.Full]); tapping the handle steps
 * up, and back down from full. The list drags it too: a finger moving up raises the sheet to full
 * before the list scrolls, and one moving down with the list at its top lowers it. Let go, from the
 * handle or the list alike, it settles at the nearest height, or after a flick
 * ([SheetFlingVelocity]) at the next one in the flick's direction. [above] (the
 * credits and my-location button) rides on the sheet's top edge while there is room for it under
 * [topSpace]; at full height, or while the sheet is dragged that far, it is not there at all (not
 * drawn, not touchable, not read by TalkBack), so it never covers the search bar or Settings.
 * [topSpace] is left free for the search bar.
 *
 * The lowest height shows the handle and the whole first row, as Google Maps' collapsed results
 * show one whole result, above the navigation bar ([bottomInset], which the list stays above at
 * every height): [content] scrolls its list by the given state and reports how far its first
 * row reaches from its top (it grows with the font size and a long name or address), and the
 * sheet's lowest height follows it, never above half the screen. When that leaves it not even
 * [PeekStep] below half (a short window at a large font), the sheet has only half and full. At its
 * lowest height the list is put back at its start, so a sheet lowered from a scrolled list, or given
 * new rows above the one it shows, shows the whole first row, not a part of a later one.
 * [sheetModifier] goes on the sheet itself (not on the room it moves in, as [modifier] does).
 *
 * [rest] is the height the list asks for: [SheetHeight.Peek] while it holds only a line on why
 * nothing is listed ("No results for …"; a kind of place's marks are on the map above it), so the
 * sheet does not hide half the map behind an empty list; [SheetHeight.Half] once it holds results;
 * null to stay where it is (a search still running; a slide already on its way ends at the height it
 * was going to). The sheet opens there (at half when it is null
 * or the screen has no lowest height) and follows it until the user moves the sheet (a drag of the
 * handle or the list, a tap on the handle, TalkBack's resize): from then on it stays where they put it.
 */
@Composable
internal fun ResultsSheet(
    height: Dp,
    topSpace: Dp,
    bottomInset: Dp,
    above: @Composable () -> Unit,
    rest: SheetHeight?,
    modifier: Modifier = Modifier,
    sheetModifier: Modifier = Modifier,
    /** Told how far [above] is faded as the sheet nears the search bar ([RideFadeSpan]). */
    ride: RideFade? = null,
    content: @Composable (list: LazyListState, onFirstRowEnd: (Int) -> Unit) -> Unit,
) {
    val density = LocalDensity.current
    var firstRowEnd by remember { mutableIntStateOf(0) }
    val anchors =
        with(density) {
            val total = height.toPx()
            val half = total / 2
            val peek = if (firstRowEnd > 0) HandleHeight.toPx() + firstRowEnd else FallbackPeekHeight.toPx()
            val peekAt = total - (peek + bottomInset.toPx()).coerceAtMost(half)
            DraggableAnchors {
                SheetHeight.Full at topSpace.toPx()
                SheetHeight.Half at half
                if (peekAt - half >= PeekStep.toPx()) SheetHeight.Peek at peekAt
            }
        }
    val state = remember { AnchoredDraggableState(rest?.takeIf(anchors::hasPositionFor) ?: SheetHeight.Half, anchors) }
    // New heights (a measured first row, a turned screen) keep the sheet at the height it is at, or
    // at half when that height is gone.
    SideEffect { state.updateAnchors(anchors, state.targetValue.takeIf(anchors::hasPositionFor) ?: SheetHeight.Half) }
    var movedByUser by remember { mutableStateOf(false) }
    val handleDrags = remember { MutableInteractionSource() }
    LaunchedEffect(handleDrags) { handleDrags.interactions.collect { if (it is DragInteraction.Start) movedByUser = true } }
    // Keyed on each ask, not on `rest`: a null (a search running again, a kind of place's marks read
    // again) leaves the sheet where it is going, so a slide it interrupts still ends at a height, and
    // the height asked for again after it is a new ask. Again when the lowest height comes or goes (the
    // first row measured), so a sheet sent to half for want of it goes down once it is there. By
    // position, not `targetValue`: a slide that was cut short targets the height it stopped nearest
    // to, though it is not there.
    val asks = remember { RestAsks() }
    val asked by rememberUpdatedState(rest)
    LaunchedEffect(asks.see(rest), anchors.hasPositionFor(SheetHeight.Peek)) {
        val wanted = asks.last
        if (wanted == null || movedByUser) return@LaunchedEffect
        // While the list asks for nothing, only a slide cut short goes on: a sheet at a height stays
        // there, also when a lowest height comes (the shorter first row of a running search).
        val nearest = state.anchors.closestAnchor(state.offset)
        if (asked == null && nearest != null && abs(state.offset - state.anchors.positionOf(nearest)) < 1f) return@LaunchedEffect
        val to = wanted.takeIf(state.anchors::hasPositionFor) ?: SheetHeight.Half
        if (abs(state.offset - state.anchors.positionOf(to)) >= 1f) state.animateTo(to)
    }
    val list = rememberLazyListState()
    LaunchedEffect(state, list) { keepListStartAtPeek(state, list) }
    val flingVelocity = with(density) { SheetFlingVelocity.toPx() }
    val listDrag = remember(state, flingVelocity) { ListDragsSheet(state, flingVelocity) { movedByUser = true } }
    val releaseFling = remember(state, flingVelocity) { handleFling(state, flingVelocity) }
    val scope = rememberCoroutineScope()
    val step: () -> Unit = {
        movedByUser = true
        val next =
            when (state.currentValue) {
                SheetHeight.Peek -> SheetHeight.Half
                SheetHeight.Half -> SheetHeight.Full
                SheetHeight.Full -> SheetHeight.Half
            }
        scope.launch { state.animateTo(next) }
    }
    Layout(
        contents =
            listOf(
                { if (state.currentValue != SheetHeight.Full) above() },
                {
                    Surface(
                        modifier = sheetModifier,
                        shape = SheetShape,
                        color = MapSurfaces.sheet,
                        shadowElevation = Elevation.raised,
                    ) {
                        Column {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(HandleHeight)
                                    .anchoredDraggable(
                                        state,
                                        Orientation.Vertical,
                                        interactionSource = handleDrags,
                                        flingBehavior = releaseFling,
                                    ).clickable(onClick = step)
                                    .semantics {
                                        contentDescription = "Results list, ${state.currentValue.name.lowercase()}"
                                        onClick(label = "Resize the results list") {
                                            step()
                                            true
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier
                                        .size(width = 32.dp, height = 4.dp)
                                        .background(
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                            CircleShape,
                                        ),
                                )
                            }
                            // The list ends above the navigation bar, so at the lowest height nothing of the
                            // second row shows behind the bar; the sheet's own colour fills under it.
                            Box(Modifier.padding(bottom = bottomInset).nestedScroll(listDrag)) { content(list) { firstRowEnd = it } }
                        }
                    }
                },
            ),
        modifier = modifier,
    ) { (aboveMeasurables, sheetMeasurables), constraints ->
        val offset = state.offset.takeUnless { it.isNaN() }?.roundToInt() ?: (constraints.maxHeight / 2)
        val sheetHeight = (constraints.maxHeight - offset).coerceAtLeast(0)
        val sheet = sheetMeasurables.first().measure(Constraints.fixed(constraints.maxWidth, sheetHeight))
        val aboveSheet = aboveMeasurables.firstOrNull()?.measure(constraints.copy(minHeight = 0, minWidth = 0))
        val topLimit = topSpace.roundToPx()
        layout(constraints.maxWidth, constraints.maxHeight) {
            // Fading over the last RideFadeSpan before it would reach under the search bar, and left
            // unplaced (so neither drawn nor touchable) from there.
            val alpha = aboveSheet?.let { rideAlpha(offset - it.height, topLimit, RideFadeSpan.roundToPx()) } ?: 0f
            ride?.alpha = alpha
            if (aboveSheet != null && alpha > 0f) aboveSheet.placeWithLayer(0, offset - aboveSheet.height) { this.alpha = alpha }
            sheet.place(0, offset)
        }
    }
}

/**
 * The heights the list asked for, counted: a new one, or the same one again after a null (a search
 * that ran again), is a new ask. Plain fields, not snapshot state, so reading the count while
 * composing writes no state there.
 */
private class RestAsks {
    /** The last height asked for; null until the first. */
    var last: SheetHeight? = null
        private set
    private var count = 0
    private var afterNull = true

    /** Takes in [rest] and returns how many asks there have been. */
    fun see(rest: SheetHeight?): Int {
        if (rest == null) {
            afterNull = true
        } else if (afterNull || rest != last) {
            last = rest
            afterNull = false
            count++
        }
        return count
    }
}

/**
 * Puts [list] back at its start when the sheet comes down to its lowest height with the list scrolled
 * (it was scrolled at a higher one), and when, at the lowest height, new rows came in above the row it
 * showed, which the list keeps in view: there the first row is measured and shown whole. A scroll at
 * that height that shows other rows (TalkBack moving on to the next result) stays.
 */
private suspend fun keepListStartAtPeek(
    state: AnchoredDraggableState<SheetHeight>,
    list: LazyListState,
) {
    var wasAtPeek = false
    var shownIndex = 0
    var shownKey: Any? = null
    // By position, not `settledValue`: a sheet lowered by dragging its list stops at the lowest height
    // without an animation, so it is there without having settled.
    val shown =
        snapshotFlow {
            val peek = state.anchors.positionOf(SheetHeight.Peek)
            // NaN (never near) while there is no lowest height or no offset yet.
            val atPeek = abs(state.offset - peek) < 1f
            val rows = list.layoutInfo.visibleItemsInfo
            Triple(atPeek, list.firstVisibleItemIndex, rows.firstOrNull()?.key)
        }
    shown.collect { (atPeek, index, key) ->
        val scrolled = index != 0 || list.firstVisibleItemScrollOffset != 0
        val pushedDown = key != null && key == shownKey && index > shownIndex
        if (atPeek && scrolled && (!wasAtPeek || pushedDown)) list.requestScrollToItem(0)
        wasAtPeek = atPeek
        shownIndex = index
        shownKey = key
    }
}

/**
 * Passes the list's scrolling to the sheet first while it can move (as Google Maps' and CoMaps'
 * results): up until the sheet is full, then the list scrolls; down once the list is at its top. A
 * release that moved the sheet settles it at a height. [onMoved] hears each drag that moved it.
 */
private class ListDragsSheet(
    private val state: AnchoredDraggableState<SheetHeight>,
    private val flingVelocity: Float,
    private val onMoved: () -> Unit,
) : NestedScrollConnection {
    override fun onPreScroll(
        available: Offset,
        source: NestedScrollSource,
    ): Offset =
        if (available.y < 0 && source == NestedScrollSource.UserInput) {
            Offset(0f, drag(available.y))
        } else {
            Offset.Zero
        }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset =
        if (source == NestedScrollSource.UserInput) {
            Offset(0f, drag(available.y))
        } else {
            Offset.Zero
        }

    private fun drag(delta: Float): Float = state.dispatchRawDelta(delta).also { if (it != 0f) onMoved() }

    override suspend fun onPreFling(available: Velocity): Velocity {
        // An upward flick while the sheet is not yet full raises the sheet, not the list.
        if (available.y < 0 && state.offset > state.anchors.minPosition()) {
            settle(available.y)
            return available
        }
        return Velocity.Zero
    }

    // A sheet resting at a height leaves the rest of the fling to the list (its edge stretch).
    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity,
    ): Velocity = if (settle(available.y)) available else Velocity.Zero

    /**
     * To the next height in the direction of a flick, else to the nearest; a sheet at a height stays.
     * Returns whether the sheet moved.
     */
    private suspend fun settle(velocity: Float): Boolean {
        val offset = state.offset.takeUnless { it.isNaN() } ?: return false
        val target = state.anchors.settleAt(offset, velocity, flingVelocity) ?: return false
        if (state.anchors.positionOf(target) == offset) return false
        state.animateTo(target)
        return true
    }
}

/**
 * The handle's release, by the same rule as the list's ([settleAt]) instead of Compose's default for
 * draggable anchors, so a flick of the handle and one of the list move the sheet alike. It goes
 * straight to the height, as Compose's own sheet fling does, without first coasting.
 */
private fun handleFling(
    state: AnchoredDraggableState<SheetHeight>,
    flingVelocity: Float,
): TargetedFlingBehavior =
    snapFlingBehavior(
        snapLayoutInfoProvider =
            object : SnapLayoutInfoProvider {
                override fun calculateApproachOffset(
                    velocity: Float,
                    decayOffset: Float,
                ): Float = 0f

                override fun calculateSnapOffset(velocity: Float): Float {
                    val offset = state.offset.takeUnless { it.isNaN() } ?: return 0f
                    val target = state.anchors.settleAt(offset, velocity, flingVelocity) ?: return 0f
                    return state.anchors.positionOf(target) - offset
                }
            },
        // Not used: with no approach there is nothing to coast.
        decayAnimationSpec = AnchoredDraggableDefaults.DecayAnimationSpec,
        snapAnimationSpec = AnchoredDraggableDefaults.SnapAnimationSpec,
    )

/**
 * Where a sheet let go at [offset] with [velocity] (px/s; both grow down the screen) settles: after a
 * flick of at least [flingVelocity] at the next height in its direction, else at the nearest.
 */
private fun <T> DraggableAnchors<T>.settleAt(
    offset: Float,
    velocity: Float,
    flingVelocity: Float,
): T? =
    // `searchUpwards` looks at larger offsets: the heights below.
    (if (abs(velocity) >= flingVelocity) closestAnchor(offset, searchUpwards = velocity > 0) else null)
        ?: closestAnchor(offset)
