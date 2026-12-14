package to.pubky.maps.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** From this width on, a screen is wide: search, a place and a route show in a [SidePanel] beside the map. */
val SidePanelMinWidth = 600.dp

/** From this width on (a tablet), the panel and the search bar over it are 400 wide; narrower wide screens (a phone in landscape) 360. */
private val TabletMinWidth = 840.dp

/** The width of the side panel, and of the search bar over it, on a screen [screenWidth] wide. */
fun sidePanelWidth(screenWidth: Dp): Dp = if (screenWidth >= TabletMinWidth) 400.dp else 360.dp

/**
 * The one container beside the map on a wide screen (corner 28, as a sheet): [header] stays at its
 * top while [content] scrolls under it. It is as high as its content, at most as high as [modifier]
 * lets it be. TalkBack announces it by [title], as a pane. It floats over the map like the search
 * bar, so it takes the same edge in dark ([MapSurfaces]).
 */
@Composable
fun SidePanel(
    title: String,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.semantics { paneTitle = title },
        shape = MaterialTheme.shapes.extraLarge,
        color = MapSurfaces.sheet,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Column {
            header()
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    // The page's last line keeps the margin a sheet's has over the navigation bar.
                    .padding(bottom = Space.lg),
                content = content,
            )
        }
    }
}
