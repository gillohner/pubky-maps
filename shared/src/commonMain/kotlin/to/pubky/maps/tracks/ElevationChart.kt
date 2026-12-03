package to.pubky.maps.tracks

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import to.pubky.maps.ui.isAppDark
import kotlin.math.roundToInt

/** The profile's line: the track's purple on a light card, a light purple that reads on a dark one. */
private val ProfileLight = Color(0xFF8E24AA)
private val ProfileDark = Color(0xFFCE93D8)

/**
 * How high a track is along its length: its [profile] as a filled line from its start (left) to its
 * end (right), between its lowest height (the bottom edge) and its highest (the top edge), both
 * named at the right. TalkBack reads it as one line ([profileDescription]).
 */
@Composable
internal fun ElevationChart(
    profile: ElevationProfile,
    modifier: Modifier = Modifier,
) {
    val line = if (isAppDark) ProfileDark else ProfileLight
    val edge = MaterialTheme.colorScheme.outlineVariant
    val spoken = profileDescription(profile)
    Row(
        // As tall as the two heights' labels at a large font, 48 dp at least.
        modifier.height(IntrinsicSize.Min).clearAndSetSemantics { contentDescription = spoken },
    ) {
        Canvas(Modifier.weight(1f).heightIn(min = 48.dp).fillMaxHeight()) {
            val stroke = 2.dp.toPx()
            val top = stroke / 2
            val bottom = size.height - stroke / 2
            val span = profile.highest - profile.lowest
            val heights = profile.heights

            fun yOf(height: Double): Float =
                if (span <= 0.0) bottom else bottom - ((height - profile.lowest) / span).toFloat() * (bottom - top)

            fun xOf(index: Int): Float = if (heights.size < 2) 0f else size.width * index / heights.lastIndex
            // Thin lines at the lowest and highest heights, which the labels name.
            drawLine(edge, Offset(0f, top), Offset(size.width, top), strokeWidth = 1.dp.toPx())
            drawLine(edge, Offset(0f, bottom), Offset(size.width, bottom), strokeWidth = 1.dp.toPx())
            val outline =
                Path().apply {
                    heights.forEachIndexed { index, height ->
                        if (index == 0) moveTo(xOf(index), yOf(height)) else lineTo(xOf(index), yOf(height))
                    }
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
        }
        Column(
            modifier = Modifier.fillMaxHeight().padding(start = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                metres(profile.highest),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                metres(profile.lowest),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "869 m", with a no-break space so the unit stays with its number. */
private fun metres(height: Double): String = "${height.roundToInt()} m"

/** What TalkBack reads for the chart: "Elevation profile, lowest 408 m, highest 869 m". */
internal fun profileDescription(profile: ElevationProfile): String =
    "Elevation profile, lowest ${profile.lowest.roundToInt()} m, highest ${profile.highest.roundToInt()} m"

/**
 * The profile the card draws: the track's, when its card names a climb (a track that neither goes
 * up nor down by a metre has a flat line to show).
 */
internal fun shownProfile(track: Track): ElevationProfile? = track.profile?.takeIf { showsClimb(track) }

/** Whether the card names the track's climb: it has one and goes up or down by a metre or more. */
internal fun showsClimb(track: Track): Boolean =
    track.lines.isNotEmpty() &&
        track.climb.let { it != null && (it.up.roundToInt() != 0 || it.down.roundToInt() != 0) }
