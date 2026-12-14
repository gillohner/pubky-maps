package to.pubky.maps.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.offline.regions.text
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.SheetShape
import to.pubky.maps.ui.Space

/** Offline mode and the downloaded regions as the map shows them: plain state, for screenshots. */
data class MapRegionsUi(
    /** Offline mode is on. */
    val offlineMode: Boolean,
    /** What the map says about the region in view; null for nothing. */
    val notice: RegionNotice? = null,
    val onNoticeTap: () -> Unit = {},
    /** The download chip was swiped away (TalkBack: Dismiss). */
    val onDismissNotice: () -> Unit = {},
    val onOfflineModeChange: (Boolean) -> Unit = {},
    val onOpenOfflineMaps: () -> Unit = {},
)

/**
 * Shows what the regions say in a snackbar ([messages]: a download from the map's chip that does
 * not fit on the phone) in the map's [host], as Offline maps does on its own page.
 */
@Composable
fun RegionMessages(
    messages: Flow<String>,
    host: SnackbarHostState,
) {
    // As the map's other messages: in place of the one showing (an update prompt waits without end), long enough to read.
    LaunchedEffect(messages, host) { messages.collect { host.showOnly(it) } }
}

/**
 * The notice of the region in view, in the notices' place under the search bar: a download chip,
 * its progress, "is ready", or "No map of this area on this phone". A download chip goes with a
 * swipe to the side (TalkBack: the action Dismiss); "No map" cannot be dismissed.
 */
@Composable
internal fun RegionNoticeChip(
    notice: RegionNotice,
    onTap: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dismissable = notice is RegionNotice.Download
    if (!dismissable) {
        NoticeSurface(notice, onTap, onDismiss = null, modifier)
        return
    }
    val state = rememberSwipeToDismissBoxState()
    LaunchedEffect(state.currentValue) { if (state.currentValue != SwipeToDismissBoxValue.Settled) onDismiss() }
    SwipeToDismissBox(state, backgroundContent = {}, modifier = modifier) { NoticeSurface(notice, onTap, onDismiss, Modifier) }
}

@Composable
private fun NoticeSurface(
    notice: RegionNotice,
    onTap: () -> Unit,
    onDismiss: (() -> Unit)?,
    modifier: Modifier,
) {
    Surface(
        modifier =
            modifier
                .clickable(onClickLabel = if (notice is RegionNotice.Download) "Download" else "Open offline maps", onClick = onTap)
                .semantics {
                    // A change of state is said; each percent of a download is not.
                    if (notice !is RegionNotice.Downloading) liveRegion = LiveRegionMode.Polite
                    if (onDismiss != null) customActions = listOf(CustomAccessibilityAction("Dismiss") { onDismiss().let { true } })
                },
        shape = MaterialTheme.shapes.large,
        color = MapSurfaces.notice,
        border = MapSurfaces.edge,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = Elevation.raised,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Space.md, vertical = Space.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            when (notice) {
                is RegionNotice.Downloading -> {
                    CircularProgressIndicator(
                        progress = { notice.percent / 100f },
                        modifier = Modifier.size(18.dp).clearAndSetSemantics { },
                        strokeWidth = 2.dp,
                    )
                }

                is RegionNotice.Download -> {
                    LabelIcon(AppIcons.Download)
                }

                is RegionNotice.Ready -> {
                    LabelIcon(AppIcons.Check)
                }

                else -> {
                    LabelIcon(AppIcons.CloudOff)
                }
            }
            Text(notice.text(), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * The sheet the search bar's offline icon opens: what is on ("Offline mode is on" or "No
 * connection: showing your regions"), the Offline mode switch and the way to Offline maps. A
 * [MapPanel], as Layers and Map data.
 */
@Composable
internal fun OfflinePanel(
    visible: Boolean,
    ui: MapRegionsUi,
    onClose: () -> Unit,
    snackbars: @Composable () -> Unit = {},
) {
    MapPanel(
        visible = visible,
        title = if (ui.offlineMode) "Offline mode is on" else "No connection: showing your regions",
        onClose = onClose,
        snackbars = snackbars,
    ) {
        OfflineModeRow(ui.offlineMode, ui.onOfflineModeChange)
        TextButton(onClick = ui.onOpenOfflineMaps, modifier = Modifier.padding(start = Space.lg)) { Text("Offline maps") }
    }
}

/** The Offline mode switch as a row: the map's Layers sheet and its offline sheet. TalkBack reads it as one switch. */
@Composable
internal fun OfflineModeRow(
    on: Boolean,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        leadingContent = {
            Box(
                Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    AppIcons.CloudOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }
        },
        headlineContent = { Text("Offline mode") },
        supportingContent = { Text(OFFLINE_MODE_SUMMARY) },
        trailingContent = { Switch(checked = on, onCheckedChange = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.padding(horizontal = Space.sm).toggleable(value = on, role = Role.Switch, onValueChange = onChange),
    )
}

/** What Offline mode does, in the switch's line wherever it is. */
const val OFFLINE_MODE_SUMMARY = "Use only what is on this phone: the map, search and place details of your regions."
