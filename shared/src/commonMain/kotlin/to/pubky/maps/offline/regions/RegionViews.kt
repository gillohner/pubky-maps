package to.pubky.maps.offline.regions

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.ScrollableDialogText
import to.pubky.maps.ui.TouchTarget

/** What Offline maps shows of the regions: the list, what is on the phone, and what a download has to ask first. */
data class RegionsUi(
    val catalog: CatalogState = CatalogState(),
    val phone: RegionsState = RegionsState(),
    val network: NetworkKind = NetworkKind.Unmetered,
    /** "Download on Wi-Fi only". */
    val wifiOnly: Boolean = true,
    /** Whether new regions go to the removable storage; null on a phone that has none. */
    val onRemovable: Boolean? = null,
    /** Offline mode, the page's first row. */
    val offlineMode: Boolean = false,
) {
    /** A download started now would wait for Wi-Fi: the app asks whether to wait or to download now. */
    val asksFirst: Boolean get() = wifiOnly && network == NetworkKind.Metered
}

/** What the regions' rows and pages can do. */
@Stable
class RegionActions(
    val onDownload: (id: String, anyNetwork: Boolean) -> Unit = { _, _ -> },
    val onDownloadAll: (id: String, anyNetwork: Boolean) -> Unit = { _, _ -> },
    val onUpdate: (id: String, anyNetwork: Boolean) -> Unit = { _, _ -> },
    val onUpdateAll: (anyNetwork: Boolean) -> Unit = {},
    val onPause: (id: String) -> Unit = {},
    val onResume: (id: String) -> Unit = {},
    val onDownloadNow: (id: String) -> Unit = {},
    val onCancel: (id: String) -> Unit = {},
    val onDelete: (id: String) -> Unit = {},
    /** Goes back to the map and frames the region. */
    val onShow: (id: String) -> Unit = {},
    /** Opens the page of a continent's or a country's parts. */
    val onOpen: (id: String) -> Unit = {},
    val onWifiOnlyChange: (Boolean) -> Unit = {},
    val onOfflineModeChange: (Boolean) -> Unit = {},
    val onRemovableChange: (Boolean) -> Unit = {},
    /** Asks the servers for the list of regions again. */
    val onRetryList: () -> Unit = {},
)

/** A download that waits for the answer to "Wi-Fi or now?". */
internal sealed interface MeteredAsk {
    val what: String
    val bytes: Long

    data class Download(
        val id: String,
        override val what: String,
        override val bytes: Long,
    ) : MeteredAsk

    data class DownloadAll(
        val id: String,
        override val what: String,
        override val bytes: Long,
    ) : MeteredAsk

    data class Update(
        val id: String,
        override val what: String,
        override val bytes: Long,
    ) : MeteredAsk

    data class UpdateAll(
        override val bytes: Long,
    ) : MeteredAsk {
        override val what: String get() = "The updates"
    }
}

/**
 * The questions a page of regions asks before it acts: "wait for Wi-Fi or download now" for a
 * download started on mobile data while "Download on Wi-Fi only" is on, and "delete?" before a
 * region goes. A page makes one ([rememberRegionQuestions]), hands it to its rows and draws its
 * dialogs ([RegionQuestionDialogs]).
 */
@Stable
internal class RegionQuestions(
    private val asksFirst: () -> Boolean,
    private val actions: RegionActions,
) {
    var asking by mutableStateOf<MeteredAsk?>(null)
    var deleting by mutableStateOf<RegionRow?>(null)

    fun download(row: RegionRow) {
        val bytes = (row.state as? RegionRowState.NotOnPhone)?.bytes ?: 0
        if (asksFirst()) asking = MeteredAsk.Download(row.id, row.name, bytes) else actions.onDownload(row.id, false)
    }

    fun downloadAll(
        id: String,
        name: String,
        bytes: Long,
    ) {
        if (asksFirst()) asking = MeteredAsk.DownloadAll(id, name, bytes) else actions.onDownloadAll(id, false)
    }

    fun update(row: RegionRow) {
        val bytes = (row.state as? RegionRowState.UpdateWaits)?.bytes ?: 0
        if (asksFirst()) asking = MeteredAsk.Update(row.id, row.name, bytes) else actions.onUpdate(row.id, false)
    }

    fun updateAll(bytes: Long) {
        if (asksFirst()) asking = MeteredAsk.UpdateAll(bytes) else actions.onUpdateAll(false)
    }

    fun answer(anyNetwork: Boolean) {
        when (val ask = asking) {
            is MeteredAsk.Download -> actions.onDownload(ask.id, anyNetwork)
            is MeteredAsk.DownloadAll -> actions.onDownloadAll(ask.id, anyNetwork)
            is MeteredAsk.Update -> actions.onUpdate(ask.id, anyNetwork)
            is MeteredAsk.UpdateAll -> actions.onUpdateAll(anyNetwork)
            null -> Unit
        }
        asking = null
    }
}

@Composable
internal fun rememberRegionQuestions(
    ui: RegionsUi,
    actions: RegionActions,
): RegionQuestions {
    val asksFirst by androidx.compose.runtime.rememberUpdatedState(ui.asksFirst)
    return remember(actions) { RegionQuestions({ asksFirst }, actions) }
}

@Composable
internal fun RegionQuestionDialogs(
    questions: RegionQuestions,
    actions: RegionActions,
) {
    questions.asking?.let { ask ->
        AlertDialog(
            onDismissRequest = { questions.asking = null },
            title = { Text("Download on mobile data?") },
            text = {
                ScrollableDialogText(
                    "${ask.what} ${if (ask is MeteredAsk.UpdateAll) "are" else "is"} ${formatRegionSize(ask.bytes)}. " +
                        "Wait for Wi-Fi, or download now on mobile data.",
                )
            },
            confirmButton = { TextButton(onClick = { questions.answer(anyNetwork = false) }) { Text("Wait for Wi-Fi") } },
            dismissButton = { TextButton(onClick = { questions.answer(anyNetwork = true) }) { Text("Download now") } },
        )
    }
    questions.deleting?.let { row ->
        AlertDialog(
            onDismissRequest = { questions.deleting = null },
            title = { Text("Delete ${row.name}?") },
            text = { ScrollableDialogText("${row.name} is deleted from this phone and no longer shows without a connection.") },
            confirmButton = {
                TextButton(onClick = {
                    questions.deleting = null
                    actions.onDelete(row.id)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { questions.deleting = null }) { Text("Cancel") } },
        )
    }
}

/**
 * A region's row: its name, one line that says its state and sizes, and one control at its end (a
 * download button, a progress ring that pauses and resumes, a cancel or try-again button, a menu, or
 * a chevron). A tap on the row does what the table in the design says: opens a heading's page,
 * downloads, shows a region on the map, or opens the menu of a download that is not done.
 */
@Composable
internal fun RegionRowItem(
    row: RegionRow,
    questions: RegionQuestions,
    actions: RegionActions,
) {
    var menu by rememberSaveable(row.id) { mutableStateOf(false) }
    val state = row.state
    val tap: Pair<String, () -> Unit>? =
        when (state) {
            is RegionRowState.Heading -> {
                "Open" to { actions.onOpen(row.id) }
            }

            is RegionRowState.NotOnPhone -> {
                "Download" to { questions.download(row) }
            }

            is RegionRowState.OnPhone, is RegionRowState.UpdateWaits, is RegionRowState.UpdateFailed -> {
                "Show on map" to { actions.onShow(row.id) }
            }

            RegionRowState.Checking -> {
                null
            }

            else -> {
                "Options" to { menu = true }
            }
        }
    ListItem(
        headlineContent = { Text(row.name) },
        supportingContent = {
            Text(
                row.supportingLine,
                color =
                    if (state is RegionRowState.Failed || state is RegionRowState.UpdateFailed) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
        },
        trailingContent = {
            Box {
                RowEnd(row, questions, actions, onMenu = { menu = true })
                RowMenu(row, menu, onDismiss = { menu = false }, questions, actions)
            }
        },
        modifier =
            Modifier
                .heightIn(min = 72.dp)
                .semantics { stateWord(state)?.let { stateDescription = it } }
                .then(if (tap != null) Modifier.clickable(onClickLabel = tap.first, onClick = tap.second) else Modifier),
    )
}

/** The state in a word or two for TalkBack, where the row's line does not say it. */
internal fun stateWord(state: RegionRowState): String? =
    when (state) {
        is RegionRowState.NotOnPhone -> "Not on this phone"
        is RegionRowState.Downloading -> "Downloading"
        is RegionRowState.OnPhone -> "On this phone"
        is RegionRowState.UpdateWaits -> "On this phone"
        is RegionRowState.UpdateFailed -> "On this phone"
        else -> null
    }

@Composable
private fun RowEnd(
    row: RegionRow,
    questions: RegionQuestions,
    actions: RegionActions,
    onMenu: () -> Unit,
) {
    when (row.state) {
        is RegionRowState.Heading -> {
            // The row's own tap opens the page; the chevron only shows that it does.
            Icon(AppIcons.ChevronRight, contentDescription = null, modifier = Modifier.clearAndSetSemantics { })
        }

        is RegionRowState.NotOnPhone -> {
            EndButton(AppIcons.Download, "Download ${row.name}") { questions.download(row) }
        }

        is RegionRowState.Waiting -> {
            EndButton(AppIcons.Close, "Cancel the download of ${row.name}") { actions.onCancel(row.id) }
        }

        is RegionRowState.Downloading -> {
            ProgressRing(row.progress, AppIcons.Pause, "Pause the download of ${row.name}", paused = false) { actions.onPause(row.id) }
        }

        is RegionRowState.Paused -> {
            ProgressRing(row.progress, AppIcons.Resume, "Resume the download of ${row.name}", paused = true) { actions.onResume(row.id) }
        }

        RegionRowState.Checking -> {
            Box(Modifier.size(TouchTarget), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(RING), strokeWidth = RING_STROKE)
            }
        }

        is RegionRowState.OnPhone, is RegionRowState.UpdateWaits, is RegionRowState.UpdateFailed -> {
            EndButton(AppIcons.MoreVert, "More for ${row.name}", onMenu)
        }

        is RegionRowState.Failed -> {
            EndButton(AppIcons.Refresh, "Try again to download ${row.name}") { actions.onResume(row.id) }
        }
    }
}

@Composable
internal fun EndButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = label) }
}

/**
 * The download's share as a ring around its pause or resume button; a paused ring is grey. The ring
 * follows a new share with the effects spring, so it moves on instead of stepping (ending at once
 * with animations removed). Also a custom area's row (`OfflineMapsScreen.kt`). TalkBack gets the
 * share with the row, as a range, only while it is known ([progress] not null: a paused update's
 * ring is empty and tells none) and only where the row does not say it itself ([tellsShare]: a
 * custom area's row says it in its state).
 */
@Composable
internal fun ProgressRing(
    progress: Float?,
    icon: ImageVector,
    label: String,
    paused: Boolean,
    tellsShare: Boolean = true,
    onClick: () -> Unit,
) {
    val shown by animateFloatAsState(progress ?: 0f, Motion.effects(), label = "downloadProgress")
    val known = tellsShare && progress != null
    Box(Modifier.size(TouchTarget), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            progress = { shown },
            // The share for TalkBack, read with the row; the ring itself is not a stop of its own.
            modifier =
                Modifier.size(RING).clearAndSetSemantics {
                    if (known) progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
                },
            color = if (paused) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
            strokeWidth = RING_STROKE,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            strokeCap = StrokeCap.Round,
        )
        IconButton(onClick = onClick) { Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp)) }
    }
}

private val RING = 40.dp
private val RING_STROKE = 3.dp

@Composable
private fun RowMenu(
    row: RegionRow,
    expanded: Boolean,
    onDismiss: () -> Unit,
    questions: RegionQuestions,
    actions: RegionActions,
) {
    val items: List<Pair<String, () -> Unit>> =
        when (val state = row.state) {
            is RegionRowState.Waiting -> {
                listOfNotNull(
                    // Only what waits for Wi-Fi with a connection can start now.
                    ("Download now" to { actions.onDownloadNow(row.id) }).takeIf { state.reason == WaitReason.WiFi },
                    "Cancel download" to { actions.onCancel(row.id) },
                )
            }

            is RegionRowState.Downloading -> {
                listOf("Pause" to { actions.onPause(row.id) }, "Cancel download" to { actions.onCancel(row.id) })
            }

            is RegionRowState.Paused -> {
                listOf("Resume" to { actions.onResume(row.id) }, "Cancel download" to { actions.onCancel(row.id) })
            }

            is RegionRowState.OnPhone -> {
                listOf("Show on map" to { actions.onShow(row.id) }, "Delete" to { questions.deleting = row })
            }

            is RegionRowState.UpdateWaits -> {
                listOf(
                    "Update" to { questions.update(row) },
                    "Show on map" to { actions.onShow(row.id) },
                    "Delete" to { questions.deleting = row },
                )
            }

            is RegionRowState.Failed -> {
                listOf("Try again" to { actions.onResume(row.id) }, "Cancel download" to { actions.onCancel(row.id) })
            }

            is RegionRowState.UpdateFailed -> {
                listOf(
                    "Try the update again" to { actions.onResume(row.id) },
                    "Show on map" to { actions.onShow(row.id) },
                    "Delete" to { questions.deleting = row },
                )
            }

            else -> {
                emptyList()
            }
        }
    AppDropdownMenu(expanded = expanded && items.isNotEmpty(), onDismissRequest = onDismiss) {
        for ((label, action) in items) {
            DropdownMenuItem(
                text = { Text(label) },
                onClick = {
                    onDismiss()
                    action()
                },
            )
        }
    }
}
