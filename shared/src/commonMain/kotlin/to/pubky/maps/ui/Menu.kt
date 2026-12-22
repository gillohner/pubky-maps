package to.pubky.maps.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/**
 * A dropdown menu styled for both themes: in dark, a shadow does not show over a dark sheet,
 * panel, search page or list, so [MapSurfaces.edge] (1 dp `outlineVariant`) frames the popup as
 * it does the floating controls and side panels. Light keeps Material 3's shadow with no border.
 */
@Composable
fun AppDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        offset = offset,
        border = MapSurfaces.edge,
        content = content,
    )
}
