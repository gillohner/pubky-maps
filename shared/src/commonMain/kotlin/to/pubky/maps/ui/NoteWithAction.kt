package to.pubky.maps.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp

/**
 * [note] and, when there is one, [action] on one line if the note fits there on a single line (its
 * widest, unwrapped width), else the note on the whole width and the action under it at the end
 * separated by [verticalGap]. [horizontalGap] stands between them only when they share the line, so
 * the note under its action keeps the whole width.
 * Both are centred on the line they share. Squeezed beside a wrapped note, the note would get a
 * narrow column (at 200 % font lines of two words, at the normal phone font one word alone on its
 * last line); under the note at the end is where Material's banners and snackbars put an action that
 * does not fit beside long text. With [hug], both on one line take only the width they need (a
 * chip); otherwise, and always with the action under the note, the whole width.
 */
@Composable
internal fun NoteWithAction(
    note: @Composable () -> Unit,
    action: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
    hug: Boolean = false,
    verticalGap: Dp = 0.dp,
    horizontalGap: Dp = 0.dp,
) {
    Layout(
        contents = listOf(note, action ?: {}),
        modifier = modifier,
    ) { (noteParts, actionParts), constraints ->
        val actionPlaceable = actionParts.firstOrNull()?.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val actionWidth = actionPlaceable?.let { it.width + horizontalGap.roundToPx() } ?: 0
        val notePart = noteParts.single()
        val oneLine = notePart.maxIntrinsicWidth(Constraints.Infinity) + actionWidth
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.constrainWidth(oneLine)
        val beside = actionPlaceable == null || oneLine <= room
        val width = if (hug && beside) constraints.constrainWidth(oneLine) else room
        val notePlaceable = notePart.measure(Constraints(maxWidth = (if (beside) width - actionWidth else width).coerceAtLeast(0)))
        val actionHeight = actionPlaceable?.height ?: 0
        val gap = if (beside) 0 else verticalGap.roundToPx()
        val contentHeight = if (beside) maxOf(notePlaceable.height, actionHeight) else notePlaceable.height + gap + actionHeight
        val height = constraints.constrainHeight(contentHeight)
        layout(width, height) {
            if (beside) {
                notePlaceable.placeRelative(0, (height - notePlaceable.height) / 2)
                actionPlaceable?.placeRelative(width - actionPlaceable.width, (height - actionHeight) / 2)
            } else {
                notePlaceable.placeRelative(0, 0)
                actionPlaceable.placeRelative(width - actionPlaceable.width, notePlaceable.height + gap)
            }
        }
    }
}
