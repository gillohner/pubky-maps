package to.pubky.maps.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.ui.AppIcons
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
    // As the map's other messages: in place of the one showing, long enough to read.
    LaunchedEffect(messages, host) { messages.collect { host.showOnly(it) } }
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
