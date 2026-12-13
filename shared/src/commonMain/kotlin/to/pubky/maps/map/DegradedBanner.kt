package to.pubky.maps.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Space

/**
 * The line over the map naming what is missing; the map stays usable around it. It wraps instead of
 * cutting: at 200 % font "Can't reach your homeserver" alone, and at the normal font two or three
 * missing parts, do not fit on a phone's width, and the part cut off is the one the user is not told
 * about. The icon stays on the first line, centred on it.
 */
@Composable
internal fun DegradedBanner(
    missing: Set<ServicePart>,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MapSurfaces.notice,
        border = MapSurfaces.edge,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = Elevation.raised,
    ) {
        val style = MaterialTheme.typography.bodyMedium
        // One line's height of this text at the user's font size, measured as the text is (the
        // font-scale curve is non-linear, so it is not the style's line height times the scale).
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val lineHeight =
            remember(style, density) {
                with(density) {
                    measurer
                        .measure("A", style)
                        .size.height
                        .toDp()
                }
            }
        Row(
            modifier = Modifier.padding(horizontal = Space.md, vertical = Space.sm),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Box(Modifier.heightIn(min = lineHeight), contentAlignment = Alignment.Center) { LabelIcon(AppIcons.CloudOff) }
            Text(text = missingLine(missing), style = style)
        }
    }
}

/**
 * The missing parts in a fixed order, joined by " · ". The space before each dot does not break, so
 * a wrapped line ends with the dot and the next part starts the next line.
 */
fun missingLine(missing: Set<ServicePart>): String = missing.sortedBy { it.ordinal }.joinToString("\u00A0· ") { it.missingText }
