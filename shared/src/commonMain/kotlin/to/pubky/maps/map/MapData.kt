package to.pubky.maps.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.pillShape
import to.pubky.maps.ui.rememberSafeLinkOpener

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
 * badges ([wheelchair]) and offline bitcoin badges ([openStreetMap]) draw OpenStreetMap data without a
 * server entry that credits it, so they bring OpenStreetMap's credit, also over a style that does not
 * carry it.
 */
internal fun mapCreditsOf(
    style: List<AttributionLink>,
    layers: List<AttributionLink>,
    wheelchair: Boolean = false,
    openStreetMap: Boolean = false,
): List<AttributionLink> =
    (style + layers + listOfNotNull(ServerDefaults.openStreetMap.takeIf { wheelchair || openStreetMap })).distinctBy { it.url }

/**
 * The words on the map's credits chip: the copyright credits of the map style ("© OpenMapTiles
 * © OpenStreetMap" on the default style, "contributors" left for the Map data panel), or every
 * credit when none is a copyright line (a style the user added with a plain credit).
 */
internal fun creditsChipText(map: List<AttributionLink>): String {
    val copyrights = map.filter { it.label.startsWith("©") }.ifEmpty { map }
    return copyrights.joinToString(" ") { it.lineLabel.removeSuffix(" contributors") }
}

/**
 * The map's credits on the map: one chip at the bottom start, a 48 dp touch target, that opens the
 * Map data panel. TalkBack reads it as the button "Map data" with the credits it shows.
 */
@Composable
internal fun CreditsChip(
    map: List<AttributionLink>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val text = creditsChipText(map)
    // A clickable Surface is a 48 dp touch target around its smaller chip (minimumInteractiveComponentSize).
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { contentDescription = "Map data: $text" },
        shape = pillShape(TouchTarget),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
        contentColor = MaterialTheme.colorScheme.onSurface,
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
