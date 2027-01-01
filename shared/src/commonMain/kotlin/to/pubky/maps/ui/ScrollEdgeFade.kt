package to.pubky.maps.ui

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** How far in from a side of a sideways row its content fades out while more of it follows there. */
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
): Modifier =
    drawWithContent {
        val (before, after) = state.layoutInfo.hiddenBeyondEdges(length.roundToPx())
        if (before == 0 && after == 0) {
            drawContent()
            return@drawWithContent
        }
        // A row's start is its right side in a right-to-left layout.
        val rtl = layoutDirection == LayoutDirection.Rtl
        val left = (if (rtl) after else before).toFloat()
        val right = (if (rtl) before else after).toFloat()
        val room = shadowRoom.toPx()
        drawIntoCanvas { canvas ->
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
            canvas.restore()
        }
    }
