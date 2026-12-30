package to.pubky.maps.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Material 3 reserves 8 dp above an outlined text field's top border, centred on its floating
 * label. At large fonts or narrow widths where the floating label grows or wraps, half of its
 * height reaches above the composable's top bounds and collides with a section heading or the
 * previous field's supporting text. Measuring [label] at its notch width reserves only the
 * overflow above 8 dp (0 dp at 1x font).
 */
@Composable
fun Modifier.floatingLabelClearance(label: String): Modifier {
    if (label.isEmpty()) return this
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.bodySmall
    val notchPadding = 32.dp
    val reservedTop = 8.dp
    return layout { measurable, constraints ->
        val notchPaddingPx = notchPadding.roundToPx()
        val reservedTopPx = reservedTop.toPx()

        fun extraTopForWidth(width: Int): Int {
            val availableWidth = (width - notchPaddingPx).coerceAtLeast(1)
            val labelHeight =
                measurer
                    .measure(
                        text = label,
                        style = labelStyle,
                        constraints = Constraints(maxWidth = availableWidth),
                    ).size.height
            return (labelHeight / 2f - reservedTopPx).roundToInt().coerceAtLeast(0)
        }

        if (constraints.hasBoundedHeight) {
            val probeWidth =
                if (constraints.hasFixedWidth) {
                    constraints.maxWidth
                } else {
                    constraints.constrainWidth(measurable.maxIntrinsicWidth(constraints.maxHeight))
                }
            val extraTop = extraTopForWidth(probeWidth)
            val maxH = (constraints.maxHeight - extraTop).coerceAtLeast(0)
            val placeable =
                measurable.measure(
                    constraints.copy(
                        minHeight = constraints.minHeight.coerceAtMost(maxH),
                        maxHeight = maxH,
                    ),
                )
            layout(placeable.width, constraints.constrainHeight(placeable.height + extraTop)) {
                placeable.placeRelative(0, extraTop)
            }
        } else {
            val placeable = measurable.measure(constraints)
            val extraTop = extraTopForWidth(placeable.width)
            layout(placeable.width, constraints.constrainHeight(placeable.height + extraTop)) {
                placeable.placeRelative(0, extraTop)
            }
        }
    }
}
