package to.pubky.maps.tracks

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.elevationValueAndUnit
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.isAppDark

/**
 * How high a track is along its length: its [profile] as a filled line from its start (left) to its
 * end (right), between its lowest height (the bottom edge) and its highest (the top edge), both
 * named at the right. TalkBack reads it as one line ([profileDescription]), and a marked point after it.
 *
 * With [onMark], a touch or a drag along it marks a point ([mark]: how far along its width, 0 to 1):
 * a line across the chart, a dot where it meets the profile, and how far along the track [length]
 * metres long the point is and how high, at the top on the side away from the mark. TalkBack hears it
 * as a slider: a swipe up or down moves the mark by a twentieth of the track ([NO_MARK_SPOKEN] before
 * the first).
 */
@Composable
internal fun ElevationChart(
    profile: ElevationProfile,
    modifier: Modifier = Modifier,
    length: Double = 0.0,
    mark: Double? = null,
    onMark: ((Double) -> Unit)? = null,
) {
    val line = if (isAppDark) MapColors.TrackProfileDark else MapColors.Track
    val edge = MaterialTheme.colorScheme.outlineVariant
    val sheet = MapSurfaces.sheet
    val unit = currentDistanceUnit
    val spoken = profileDescription(profile, unit)
    val markAt = mark?.coerceIn(0.0, 1.0)
    val markHeight = markAt?.let { heightAt(profile.heights, it) }
    // Read at each move: a new action from the caller (each mark recomposes it) does not restart a drag.
    val marking by rememberUpdatedState(onMark)
    Row(
        // As tall as the two heights' labels at a large font, 48 dp at least.
        modifier.height(IntrinsicSize.Min).clearAndSetSemantics {
            contentDescription = spoken
            // TalkBack reads the marked point after the chart's heights: "At 1.2 km, 523 m".
            if (markAt != null && markHeight != null) {
                stateDescription = markSpoken(markAt * length, markHeight, unit)
            } else if (onMark != null) {
                // Not the "0 percent" Compose would give a slider at its start.
                stateDescription = NO_MARK_SPOKEN
            }
            if (onMark != null) {
                // A slider over the track's length: TalkBack's swipe up or down moves the mark by a
                // twentieth of it, the step Compose gives a slider without steps.
                progressBarRangeInfo = ProgressBarRangeInfo((markAt ?: 0.0).toFloat(), 0f..1f)
                setProgress { fraction ->
                    // A service may send any float; NaN would reach the mark's height.
                    if (fraction.isNaN()) return@setProgress false
                    marking?.invoke(fraction.toDouble().coerceIn(0.0, 1.0))
                    true
                }
            }
        },
    ) {
        Box(
            Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .fillMaxHeight()
                .then(if (onMark != null) Modifier.pointerInput(Unit) { markOnTouch { marking?.invoke(it) } } else Modifier),
        ) {
            Canvas(Modifier.matchParentSize()) {
                val stroke = 2.dp.toPx()
                val top = stroke / 2
                val bottom = size.height - stroke / 2
                val span = profile.highest - profile.lowest
                val heights = profile.heights

                fun yOf(height: Double): Float =
                    if (span <= 0.0) bottom else bottom - ((height - profile.lowest) / span).toFloat() * (bottom - top)

                fun xOf(index: Int): Float = (size.width * profileStepAt(index, heights.size)).toFloat()
                // Thin lines at the lowest and highest heights, which the labels name.
                drawLine(edge, Offset(0f, top), Offset(size.width, top), strokeWidth = 1.dp.toPx())
                drawLine(edge, Offset(0f, bottom), Offset(size.width, bottom), strokeWidth = 1.dp.toPx())
                // Each step at the middle of its part of the track, where the mark reads it (heightAt);
                // level from the edges to the first and the last.
                val outline =
                    Path().apply {
                        moveTo(0f, yOf(heights.first()))
                        heights.forEachIndexed { index, height -> lineTo(xOf(index), yOf(height)) }
                        lineTo(size.width, yOf(heights.last()))
                    }
                val area =
                    Path().apply {
                        addPath(outline)
                        lineTo(size.width, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                drawPath(area, line.copy(alpha = 0.25f))
                drawPath(outline, line, style = Stroke(width = stroke, join = StrokeJoin.Round))
                if (markAt != null && markHeight != null) {
                    val x = (size.width * markAt).toFloat()
                    val y = yOf(markHeight)
                    drawLine(line, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
                    // The map's mark in small: white with the track's purple around it.
                    drawCircle(line, radius = 5.dp.toPx(), center = Offset(x, y))
                    drawCircle(Color.White, radius = 3.dp.toPx(), center = Offset(x, y))
                }
            }
            if (markAt != null && markHeight != null) {
                Text(
                    markLabel(markAt * length, markHeight, unit),
                    style = MaterialTheme.typography.labelMedium,
                    // On the sheet's colour, so the line under it does not cross the words.
                    modifier =
                        Modifier
                            .align(if (markAt < 0.5) Alignment.TopEnd else Alignment.TopStart)
                            .padding(horizontal = Space.xs, vertical = 2.dp)
                            .background(sheet.copy(alpha = 0.85f), MaterialTheme.shapes.extraSmall)
                            .padding(horizontal = Space.xs),
                )
            }
        }
        Column(
            modifier = Modifier.fillMaxHeight().padding(start = Space.sm),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                elevationText(profile.highest, unit),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                elevationText(profile.lowest, unit),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Hands [onMark] how far along the chart's width a finger is, from the moment it touches until it
 * lifts, wherever it moves: a tap marks one point, a drag runs the mark along the track. The touch is
 * the chart's, so a drag across it does not reach what is under the sheet.
 */
private suspend fun PointerInputScope.markOnTouch(onMark: (Double) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        onMark(widthFraction(down.position.x, size.width))
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            change.consume()
            onMark(widthFraction(change.position.x, size.width))
        }
    }
}

/** How far [x] is along a chart [width] pixels wide, 0 to 1 (a finger past an edge marks that edge). */
private fun widthFraction(
    x: Float,
    width: Int,
): Double = if (width <= 0) 0.0 else (x / width).toDouble().coerceIn(0.0, 1.0)

/** What TalkBack says of a chart that can mark a point before one is marked. */
internal const val NO_MARK_SPOKEN = "No point marked"

/** "869 m" or "2851 ft", with a no-break space so the unit stays with its number. */
private fun elevationText(
    height: Double,
    unit: DistanceUnit,
): String {
    val (value, symbol) = elevationValueAndUnit(height, unit)
    return "$value\u00A0$symbol"
}

/** What TalkBack reads for the chart: "Elevation profile, lowest 408 m, highest 869 m". */
internal fun profileDescription(
    profile: ElevationProfile,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String {
    val (low, lowUnit) = elevationValueAndUnit(profile.lowest, unit)
    val (high, highUnit) = elevationValueAndUnit(profile.highest, unit)
    return "Elevation profile, lowest $low $lowUnit, highest $high $highUnit"
}
