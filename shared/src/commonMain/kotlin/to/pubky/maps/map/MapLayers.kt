package to.pubky.maps.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.PanelSheetMaxWidth
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetShape
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.Space

/** The layers the map can draw over its base map, as the user switched them: plain state, for screenshots. */
data class MapLayersUi(
    /** Where Panoramax has street-level photos. */
    val streetPhotos: Boolean,
    /** The street-level photo layer is on, but no Panoramax server of the list answered. */
    val streetPhotosUnreachable: Boolean = false,
    val onStreetPhotosChange: (Boolean) -> Unit,
    /** Asks the Panoramax servers again after none answered. */
    val onRetryStreetPhotos: () -> Unit = {},
    /** Offline mode's switch, first in the sheet; null where there is none. */
    val offlineMode: Boolean? = null,
    val onOfflineModeChange: (Boolean) -> Unit = {},
)

/**
 * The map's layers, as Google Maps' Layers sheet: a panel at the bottom over a shaded map (a tap on
 * the shade, Back or TalkBack's Close on its handle closes it), one switch per layer. See [MapPanel].
 */
@Composable
internal fun MapLayersPanel(
    visible: Boolean,
    ui: MapLayersUi,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** The map's snackbars, drawn above the panel while it is open so they stay in sight and in TalkBack's reach. */
    snackbars: @Composable () -> Unit = {},
) {
    MapPanel(visible = visible, title = "Map layers", onClose = onClose, modifier = modifier, snackbars = snackbars) {
        ui.offlineMode?.let { OfflineModeRow(it, ui.onOfflineModeChange) }
        StreetPhotosLayerRow(ui)
    }
}

/**
 * A sheet of one height at the bottom of the map over a shaded map, with [title]: the Layers and the
 * Map data panels, on [MapSheet]. It slides up from the bottom edge with the sheet spring while the
 * shade fades in, as [visible] says, and back down; a drag down, a tap on the shade or Back closes it,
 * and TalkBack's Close on its handle. Its width stops at Material's 640 dp for a bottom sheet, so on a
 * tablet it stays a panel in the middle and the map shows on both sides. It reaches at most under the
 * status bar; its rows scroll under the title when they do not fit (a phone in landscape, the largest
 * font). TalkBack announces it by its title, as a pane. [snackbars] ride on its top edge while it is
 * open, in sight and in TalkBack's reach.
 */
@Composable
internal fun MapPanel(
    visible: Boolean,
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    snackbars: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    // Composed while open, and while it slides out after.
    var composed by remember { mutableStateOf(false) }
    if (visible) SideEffect { composed = true }
    if (!visible && !composed) return
    val currentOnClose by rememberUpdatedState(onClose)
    MapSheet(
        stop = if (visible) SheetStop.Lowest else SheetStop.Hidden,
        onStopChange = { if (it == SheetStop.Hidden) currentOnClose() },
        onClosed = { composed = false },
        paneTitle = title,
        topSpace = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + MapControlMargin,
        bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        modifier = modifier,
        heights = SheetHeights.One,
        scrim = true,
        maxSheetWidth = PanelSheetMaxWidth,
        above = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { snackbars() } },
        header = {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = Space.xl, end = Space.xl, bottom = Space.sm).semantics { heading() },
            )
        },
        body = { Column(content = content) },
    )
}

/** The street-level photo layer's switch: TalkBack reads it as the switch "Street-level photos", on or off. */
@Composable
private fun StreetPhotosLayerRow(ui: MapLayersUi) {
    val unreachable = ui.streetPhotos && ui.streetPhotosUnreachable
    ListItem(
        leadingContent = {
            Box(
                Modifier.size(40.dp).background(MapColors.StreetPhoto, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.Camera, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
        },
        headlineContent = { Text("Street-level photos") },
        supportingContent = {
            Text(if (unreachable) "Can't reach Panoramax" else "Where Panoramax has photos of the streets")
        },
        trailingContent = { Switch(checked = ui.streetPhotos, onCheckedChange = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier =
            Modifier
                .padding(horizontal = Space.sm)
                .toggleable(value = ui.streetPhotos, role = Role.Switch, onValueChange = ui.onStreetPhotosChange),
    )
    if (unreachable) {
        TextButton(onClick = ui.onRetryStreetPhotos, modifier = Modifier.padding(start = 76.dp)) { Text("Try again") }
    }
}
