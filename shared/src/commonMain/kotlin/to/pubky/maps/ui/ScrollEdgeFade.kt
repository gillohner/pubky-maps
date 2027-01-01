package to.pubky.maps.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** How far in from a side of a scrolling row or list its content fades out while more of it follows there. */
internal val ScrollEdgeFadeLength = 32.dp

/**
 * How many px of a list's content lie past its start and past its end (content padding included),
 * each capped at [capPx] (only amounts up to the fade's length matter). Items past the laid-out ones
 * count as the whole cap.
 */
internal fun LazyListLayoutInfo.hiddenBeyondEdges(capPx: Int): Pair<Int, Int> {
    val visible = visibleItemsInfo
    if (visible.isEmpty()) return 0 to 0
    val first = visible.first()
    val last = visible.last()
    // Items start at offset 0 when the list is not scrolled; the start padding lies before it.
    val before = if (first.index > 0) capPx else (viewportStartOffset + beforeContentPadding - first.offset).coerceIn(0, capPx)
    val after =
        if (last.index < totalItemsCount - 1) {
            capPx
        } else {
            (last.offset + last.size + afterContentPadding - viewportEndOffset).coerceIn(0, capPx)
        }
    return before to after
}

/**
 * How many px of a scrolling row's content lie past its start and past its end (padding inside the
 * scroll included), each capped at [capPx]. A scroll of 0 is the row's start in either layout direction.
 */
internal fun ScrollState.hiddenBeyondEdges(capPx: Int): Pair<Int, Int> = value.coerceIn(0, capPx) to (maxValue - value).coerceIn(0, capPx)

/**
 * Fades a sideways list's content out towards a side while more of it lies past that side, so a row
 * whose last item in view happens to end just inside the screen still shows that it goes on. The fade
 * is as long as what is left to scroll there, up to [length]: it opens and closes with the scroll
 * instead of popping, and a list that fits, or one scrolled to its end, is not faded on that side.
 * While it fades the content is drawn in a layer of its own, so the fade takes the content and not what
 * lies under the row; the layer reaches [shadowRoom] above and below the row, where its items' shadows
 * fall. A row that fits draws as before.
 */
internal fun Modifier.scrollEdgeFade(
    state: LazyListState,
    length: Dp = ScrollEdgeFadeLength,
    shadowRoom: Dp = Space.sm,
): Modifier = edgeFade(length, shadowRoom) { cap -> state.layoutInfo.hiddenBeyondEdges(cap) }

/**
 * [scrollEdgeFade] for a row that scrolls through `horizontalScroll(state)`: put it before the
 * `horizontalScroll`, so it fades the row's frame and not its scrolled content.
 */
internal fun Modifier.scrollEdgeFade(
    state: ScrollState,
    length: Dp = ScrollEdgeFadeLength,
    shadowRoom: Dp = Space.sm,
): Modifier = edgeFade(length, shadowRoom) { cap -> state.hiddenBeyondEdges(cap) }

/**
 * [scrollEdgeFade] for a list that scrolls up and down: its content fades out towards the top while
 * more of it lies above, and towards the bottom while more lies below, so a list cut off at its
 * height cap (the directions' waypoints at a large font, or one row tall on a landscape phone)
 * shows that it goes on. The fade is at most a quarter of the list's height, so a list one row tall
 * keeps that row readable. The layer reaches [shadowRoom] past the list's left and right sides, where
 * a lifted row's shadow falls. [strength] (read while drawing, 0 to 1) shortens both fades by that
 * share: 0 draws the list unfaded, so a row held and dragged past an edge is never see-through.
 */
internal fun Modifier.verticalScrollEdgeFade(
    state: LazyListState,
    length: Dp = ScrollEdgeFadeLength,
    shadowRoom: Dp = Space.sm,
    strength: () -> Float = { 1f },
): Modifier = edgeFade(length, shadowRoom, vertical = true, strength) { cap -> state.layoutInfo.hiddenBeyondEdges(cap) }

/**
 * Draws the fade; [hidden] gives the px hidden past the start and past the end, capped at its argument.
 * [vertical] fades the top and bottom instead of the sides. The fade is never longer than a quarter of
 * the scrolling side, which only a short list reaches. [strength] scales both fades, 0 to 1.
 */
private fun Modifier.edgeFade(
    length: Dp,
    shadowRoom: Dp,
    vertical: Boolean = false,
    strength: () -> Float = { 1f },
    hidden: (capPx: Int) -> Pair<Int, Int>,
): Modifier =
    drawWithContent {
        val side = if (vertical) size.height else size.width
        val share = strength().coerceIn(0f, 1f)
        val (before, after) =
            hidden(minOf(length.roundToPx(), (side / 4f).toInt())).let { (start, end) ->
                (start * share).toInt() to (end * share).toInt()
            }
        if (before == 0 && after == 0) {
            drawContent()
            return@drawWithContent
        }
        val room = shadowRoom.toPx()
        drawIntoCanvas { canvas ->
            if (vertical) {
                canvas.saveLayer(Rect(-room, 0f, size.width + room, size.height), Paint())
                drawContent()
                val top = before.toFloat()
                val bottom = after.toFloat()
                if (top > 0f) {
                    drawRect(
                        brush = Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, startY = 0f, endY = top),
                        topLeft = Offset(-room, 0f),
                        size = Size(size.width + 2 * room, top),
                        blendMode = BlendMode.DstIn,
                    )
                }
                if (bottom > 0f) {
                    val from = size.height - bottom
                    drawRect(
                        brush = Brush.verticalGradient(0f to Color.Black, 1f to Color.Transparent, startY = from, endY = size.height),
                        topLeft = Offset(-room, from),
                        size = Size(size.width + 2 * room, bottom),
                        blendMode = BlendMode.DstIn,
                    )
                }
            } else {
                // A row's start is its right side in a right-to-left layout.
                val rtl = layoutDirection == LayoutDirection.Rtl
                val left = (if (rtl) after else before).toFloat()
                val right = (if (rtl) before else after).toFloat()
                canvas.saveLayer(Rect(0f, -room, size.width, size.height + room), Paint())
                drawContent()
                if (left > 0f) {
                    drawRect(
                        brush = Brush.horizontalGradient(0f to Color.Transparent, 1f to Color.Black, startX = 0f, endX = left),
                        topLeft = Offset(0f, -room),
                        size = Size(left, size.height + 2 * room),
                        blendMode = BlendMode.DstIn,
                    )
                }
                if (right > 0f) {
                    val from = size.width - right
                    drawRect(
                        brush = Brush.horizontalGradient(0f to Color.Black, 1f to Color.Transparent, startX = from, endX = size.width),
                        topLeft = Offset(from, -room),
                        size = Size(right, size.height + 2 * room),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
            canvas.restore()
        }
    }

/**
 * Keeps an item that keyboard focus moves to [length] clear of a side of the row [content]
 * holds, where [scrollEdgeFade] would fade it: without it a focused chip that was partly past the
 * edge scrolled in only until it touched the edge, and its last 32 dp stayed faded. Scrolling stops
 * at the row's end as before, where no fade is left; an item too wide for the room gets what is left.
 * Scrolling containers inside [content] (a chip's menu) take the same room, which only keeps a
 * focused menu item that far from the menu's edge. The spec cannot see the scroll's bounds, so a
 * focused first or last item within [length] of the row's start or end never counts as wholly in
 * view: focusing it asks for a scroll that stops at once, and a row that narrows does not pull it
 * back into view.
 */
@OptIn(ExperimentalFoundationApi::class) // LocalBringIntoViewSpec: the only way to give a LazyRow or horizontalScroll its spec.
@Composable
internal fun KeepFocusClearOfEdgeFade(
    length: Dp = ScrollEdgeFadeLength,
    content: @Composable () -> Unit,
) {
    val parent = LocalBringIntoViewSpec.current
    val clearPx = with(LocalDensity.current) { length.toPx() }
    val spec = remember(parent, clearPx) { ClearOfEdgesBringIntoViewSpec(parent, clearPx) }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/**
 * [parent]'s scroll for an item, with the container shrunk by [clearPx] at each side (less when the
 * item would not fit between them), so the item comes to rest that far inside the edge.
 */
internal class ClearOfEdgesBringIntoViewSpec(
    private val parent: BringIntoViewSpec,
    private val clearPx: Float,
) : BringIntoViewSpec {
    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float,
    ): Float {
        val room = minOf(clearPx, (containerSize - size) / 2f).coerceAtLeast(0f)
        return parent.calculateScrollDistance(offset - room, size, containerSize - 2 * room)
    }
}
