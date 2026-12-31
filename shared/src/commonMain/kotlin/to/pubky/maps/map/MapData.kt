package to.pubky.maps.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.pillShape
import to.pubky.maps.ui.rememberSafeLinkOpener
import kotlin.math.ceil

/**
 * The credits of what the map shows now: the map style's (its server-list entry's), search's while
 * results are on the map, and routing's while a route is.
 */
data class MapDataUi(
    val map: List<AttributionLink>,
    val search: List<AttributionLink> = emptyList(),
    val routing: List<AttributionLink> = emptyList(),
) {
    /** Every credit once, map first, and last the link to report a map error. */
    val links: List<AttributionLink>
        get() = (map + search + routing + ServerDefaults.fixTheMap).distinctBy { it.url }
}

/**
 * The credits of the map as drawn: the map style's ([style]) and those of the layers over it ([layers]),
 * each once, as most layers draw OpenStreetMap data and credit it as the style does. The wheelchair
 * badges ([wheelchair]) and offline bitcoin, vegan, trail conditions and foraging forest layers
 * ([openStreetMap]) draw OpenStreetMap data without a server entry that credits it, so they bring
 * OpenStreetMap's credit, also over a style that does not carry it.
 */
internal fun mapCreditsOf(
    style: List<AttributionLink>,
    layers: List<AttributionLink>,
    wheelchair: Boolean = false,
    openStreetMap: Boolean = false,
): List<AttributionLink> =
    (style + layers + listOfNotNull(ServerDefaults.openStreetMap.takeIf { wheelchair || openStreetMap })).distinctBy { it.url }

/**
 * The words on the map's credits chip: the copyright credits and named chip credits of what is drawn
 * ("© OpenMapTiles © OpenStreetMap" on the default style, with "contributors" left for Map data, plus
 * Satellite imagery credits such as "© swisstopo", "USGS" and "Sentinel-2 by EOX"), or every credit
 * when none matches (a style the user added with a plain credit).
 */
internal fun creditsChipText(map: List<AttributionLink>): String {
    val shown = map.filter { it.label.startsWith("©") || it.chipLabel != null }.ifEmpty { map }
    return shown.joinToString(" ") { it.chipText }
}

/**
 * [style] made just small enough that the widest word of [text] (a credit such as
 * "©\u00A0OpenStreetMap", whose copyright sign is held to its name) fits in [maxWidth] px, so the
 * chip's lines break only between credits and words; never smaller than [style] at 100 % font
 * ([fontScale] taken out). [style] itself when its words already fit.
 */
internal fun creditsWordsFitStyle(
    text: String,
    style: TextStyle,
    maxWidth: Int,
    fontScale: Float,
    measurer: TextMeasurer,
): TextStyle {
    if (text.isBlank() || maxWidth <= 0 || !style.fontSize.isSp) return style
    val words = text.split(' ').filter { it.isNotEmpty() }

    fun widest(of: TextStyle) = words.maxOf { measurer.measure(it, of, softWrap = false, maxLines = 1).size.width }

    val size = style.fontSize.value
    val widest = widest(style)
    if (widest <= maxWidth) return style
    val floor = size / fontScale.coerceAtLeast(1f)

    fun scaled(to: Float): TextStyle {
        val ratio = to / size

        fun TextUnit.scaled() = if (isSp) (value * ratio).sp else this
        return style.copy(fontSize = to.sp, lineHeight = style.lineHeight.scaled(), letterSpacing = style.letterSpacing.scaled())
    }
    // Text widths grow about linearly with the size: start there, then step down by half points
    // for the font's rounding, to the 100 % size at most.
    var to = (size * maxWidth / widest).coerceIn(floor, size)
    var fitted = scaled(to)
    while (to > floor && widest(fitted) > maxWidth) {
        to = (to - 0.5f).coerceAtLeast(floor)
        fitted = scaled(to)
    }
    return fitted
}

/**
 * The map's credits on the map: one chip at the bottom start, a 48 dp touch target, that opens the
 * Map data panel. TalkBack reads it as the button "Map data" with the credits it shows. Where a
 * credit is wider than the chip can grow (200 % font on a split screen), its text gets just small
 * enough to keep each word whole, a © with its name ([creditsWordsFitStyle]); Map data shows them at full size.
 */
@Composable
internal fun CreditsChip(
    map: List<AttributionLink>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val text = creditsChipText(map)
    val fullStyle = LocalTextStyle.current.merge(MaterialTheme.typography.labelSmall)
    val measurer = rememberTextMeasurer()
    // A clickable Surface is a 48 dp touch target around its smaller chip (minimumInteractiveComponentSize).
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { contentDescription = "Map data: $text" },
        shape = pillShape(TouchTarget),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        BoxWithConstraints {
            val density = LocalDensity.current
            val textRoom = if (constraints.hasBoundedWidth) constraints.maxWidth - with(density) { (Space.sm * 2).roundToPx() } else 0
            val style =
                remember(text, fullStyle, textRoom, density.fontScale, measurer) {
                    creditsWordsFitStyle(text, fullStyle, textRoom, density.fontScale, measurer)
                }
            // When wrapped onto two or more lines, Compose's Text takes the full available width instead
            // of its longest line, so narrow the chip to that line on the first frame.
            Layout(
                content = { Text(text = text, style = style) },
                modifier = Modifier.padding(horizontal = Space.sm, vertical = Space.xs),
            ) { measurables, constraints ->
                val maxTextWidth =
                    if (constraints.hasBoundedWidth && text.isNotEmpty()) {
                        val measured = measurer.measure(text, style, constraints = Constraints(maxWidth = constraints.maxWidth))
                        if (measured.lineCount > 1) {
                            val longest =
                                (0 until measured.lineCount)
                                    .maxOf { ceil(measured.getLineRight(it) - measured.getLineLeft(it)).toInt() }
                                    .coerceIn(constraints.minWidth, constraints.maxWidth)
                            val rechecked = measurer.measure(text, style, constraints = Constraints(maxWidth = longest))
                            when {
                                rechecked.lineCount <= measured.lineCount -> longest

                                longest < constraints.maxWidth &&
                                    measurer
                                        .measure(text, style, constraints = Constraints(maxWidth = longest + 1))
                                        .lineCount <= measured.lineCount -> longest + 1

                                else -> constraints.maxWidth
                            }
                        } else {
                            constraints.maxWidth
                        }
                    } else {
                        constraints.maxWidth
                    }
                val placeable = measurables.single().measure(constraints.copy(maxWidth = maxTextWidth))
                layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
            }
        }
    }
}

/**
 * Quiet single-line pill shown above [CreditsChip] past zoom 14 where only Sentinel-2 exists
 * ("No sharper imagery here"), matching the credits chip's translucent pill surface without taking taps.
 */
@Composable
internal fun ImageryNotePill(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = pillShape(TouchTarget),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = Space.sm, vertical = Space.xs),
        )
    }
}

/**
 * **Map data**: every credit of what is on screen in full, each a link (the map's provider, search,
 * routing), and Report a map error. Opened from the credits chip; a panel as the Layers one.
 */
@Composable
internal fun MapDataPanel(
    visible: Boolean,
    ui: MapDataUi,
    onClose: () -> Unit,
    snackbars: @Composable () -> Unit = {},
) {
    val openLink = rememberSafeLinkOpener()
    MapPanel(visible = visible, title = "Map data", onClose = onClose, snackbars = snackbars) {
        for (link in ui.links) {
            ListItem(
                headlineContent = { Text(link.label) },
                supportingContent = { Text(link.url.removePrefix("https://").substringBefore('/')) },
                trailingContent = { Icon(AppIcons.OpenInNew, contentDescription = null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier =
                    Modifier
                        .padding(horizontal = Space.sm)
                        .clickable(role = Role.Button, onClickLabel = "Open") { openLink(link.url) },
            )
        }
    }
}
