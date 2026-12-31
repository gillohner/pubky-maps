package to.pubky.maps.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Space
import kotlin.math.ceil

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

/**
 * The Offline mode switch as a row on the map's offline sheet. TalkBack reads it as one switch.
 * When the column beside the 40 dp icon and switch is narrower than the headline or any word of
 * the summary (200 % font on a split screen), the switch moves under the text at the end.
 */
@Composable
internal fun OfflineModeRow(
    on: Boolean,
    onChange: (Boolean) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Space.sm)) {
        val under = constraints.hasBoundedWidth && !offlineModeSwitchFitsBeside(constraints.maxWidth)
        ListItem(
            leadingContent = {
                Box(
                    Modifier.size(LEADING_ICON_SIZE).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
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
            headlineContent = { Text(OFFLINE_MODE_TITLE) },
            supportingContent = {
                if (under) {
                    Column {
                        Text(OFFLINE_MODE_SUMMARY)
                        Box(Modifier.fillMaxWidth().padding(top = Space.xs), contentAlignment = Alignment.CenterEnd) {
                            Switch(checked = on, onCheckedChange = null)
                        }
                    }
                } else {
                    Text(OFFLINE_MODE_SUMMARY)
                }
            },
            trailingContent =
                if (under) {
                    null
                } else {
                    { Switch(checked = on, onCheckedChange = null) }
                },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.toggleable(value = on, role = Role.Switch, onValueChange = onChange),
        )
    }
}

@Composable
private fun offlineModeSwitchFitsBeside(widthPx: Int): Boolean {
    val density = LocalDensity.current
    // Measure against the row's typography without holding entries across recompositions.
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val titleStyle = MaterialTheme.typography.bodyLarge
    val summaryStyle = MaterialTheme.typography.bodyMedium
    val neededWidth =
        remember(titleStyle, summaryStyle, measurer) {
            fun measureWidth(
                text: String,
                style: TextStyle,
                singleLine: Boolean,
            ): Float {
                val intrinsics = measurer.measure(text, style).multiParagraph.intrinsics
                return if (singleLine) intrinsics.maxIntrinsicWidth else intrinsics.minIntrinsicWidth
            }
            maxOf(
                measureWidth(OFFLINE_MODE_TITLE, titleStyle, singleLine = true),
                measureWidth(OFFLINE_MODE_SUMMARY, summaryStyle, singleLine = false),
            )
        }
    return with(density) {
        val reserved = LIST_ITEM_PADDING.roundToPx() * 4 + LEADING_ICON_SIZE.roundToPx() + SWITCH_WIDTH.roundToPx()
        ceil(neededWidth) <= widthPx - reserved
    }
}

private const val OFFLINE_MODE_TITLE = "Offline mode"
private val LEADING_ICON_SIZE = 40.dp
private val LIST_ITEM_PADDING = 16.dp
private val SWITCH_WIDTH = 52.dp

/** What Offline mode does, in the switch's line wherever it is. */
const val OFFLINE_MODE_SUMMARY = "Use only what is on this phone: the map, search and place details of your regions."
