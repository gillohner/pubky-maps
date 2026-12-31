package to.pubky.maps.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.ScrollableDialogBody
import to.pubky.maps.ui.ScrollableDialogText
import to.pubky.maps.ui.Space

/**
 * The card at the top of Settings while an update is ready: its version, size and the installed
 * version, and Install, which starts the same download and checks as the "Update available" dialog.
 * Install waits while that download runs ([downloading]); the dialog shows its progress.
 */
@Composable
fun UpdateReadyCard(
    update: AvailableUpdate,
    installedVersionName: String,
    downloading: Boolean,
    onInstall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Column(Modifier.padding(start = Space.lg, end = Space.lg, top = Space.lg, bottom = Space.sm)) {
            Row {
                Icon(AppIcons.SystemUpdate, contentDescription = null)
                Spacer(Modifier.width(Space.lg))
                // One TalkBack stop for the words, then Install.
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Text(
                        "Pubky Maps ${update.versionName} is ready",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "${formatMegabytes(update.sizeBytes)}. You have $installedVersionName.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Button(
                onClick = onInstall,
                enabled = !downloading,
                modifier = Modifier.align(Alignment.End).padding(top = Space.sm),
            ) { Text("Install") }
        }
    }
}

/** "Check for updates" and "Check automatically", the update rows in Settings > About. */
@Composable
fun UpdateSettingsRows(
    state: UpdatesUiState,
    onCheckNow: () -> Unit,
    onAutoCheckChange: (Boolean) -> Unit,
) {
    val checking = state.status == UpdateStatus.Checking
    val busy = checking || state.dialog is UpdateDialog.Downloading
    // An action, not a page: the row ends in nothing, or in the ring while it checks.
    ListRow(
        title = "Check for updates",
        summary = statusText(state),
        end = RowEnd.None,
        icon = AppIcons.SystemUpdate,
        onClick = if (busy) null else onCheckNow,
        onClickLabel = "Check now",
        trailing =
            if (checking) {
                { CircularProgressIndicator(modifier = Modifier.size(Space.xl), strokeWidth = ProgressStroke) }
            } else {
                null
            },
    )
    ListRow(
        title = "Check automatically",
        summary = "Once a day, when the app starts",
        end = RowEnd.Toggle(state.autoCheck),
        icon = AppIcons.Update,
        onCheckedChange = onAutoCheckChange,
    )
}

/** The stroke of the ring while Settings checks for an update, as Material's small ring. */
private val ProgressStroke = 2.dp

private fun statusText(state: UpdatesUiState): String =
    when (val status = state.status) {
        UpdateStatus.NotChecked -> "${state.channel.label} channel"
        UpdateStatus.Checking -> "Checking…"
        is UpdateStatus.UpToDate -> "Up to date (${state.channel.label.lowercase()} channel)"
        is UpdateStatus.Available -> "Version ${status.update.versionName} is available"
        is UpdateStatus.Failed -> status.message
    }

/** The update dialog for [dialog], over whatever screen is open. */
@Composable
fun UpdateDialogHost(
    dialog: UpdateDialog,
    onInstall: () -> Unit,
    onOpenSettings: () -> Unit,
    onCancelDownload: () -> Unit,
    onDismiss: () -> Unit,
    onCheckForUpdates: () -> Unit,
) {
    when (dialog) {
        is UpdateDialog.Offer -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Update available") },
                text = {
                    ScrollableDialogText(
                        "Pubky Maps ${dialog.update.versionName} is ready to install " +
                            "(${formatMegabytes(dialog.update.sizeBytes)}). " +
                            "You have ${dialog.installedVersionName}.",
                    )
                },
                confirmButton = { TextButton(onClick = onInstall) { Text("Install") } },
                dismissButton = { TextButton(onClick = onDismiss) { Text("Later") } },
            )
        }

        is UpdateDialog.Downloading -> {
            AlertDialog(
                onDismissRequest = {},
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                title = { Text("Downloading update") },
                text = { DownloadProgress(dialog) },
                confirmButton = {},
                dismissButton = { TextButton(onClick = onCancelDownload) { Text("Cancel") } },
            )
        }

        is UpdateDialog.NeedsPermission -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Allow updates") },
                text = {
                    ScrollableDialogText(
                        "Android asks once before Pubky Maps may install its updates. In the settings " +
                            "that open, turn on \"Allow from this source\" and come back.",
                    )
                },
                confirmButton = { TextButton(onClick = onOpenSettings) { Text("Open settings") } },
                dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
            )
        }

        is UpdateDialog.NotInstalled -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Update not installed") },
                text = { ScrollableDialogText(dialog.message) },
                confirmButton = {
                    when (dialog.next) {
                        // As Google Play's "Try again" after a failed download: one tap downloads it anew.
                        UpdateDialog.NotInstalled.Next.TryAgain -> {
                            TextButton(onClick = onInstall) { Text("Try again") }
                        }

                        // The check runs from here, instead of Settings > About > Check for updates.
                        UpdateDialog.NotInstalled.Next.CheckForUpdates -> {
                            TextButton(
                                onClick = onCheckForUpdates,
                            ) { Text("Check for updates") }
                        }

                        // A failed network step reads "Try again" (as Google Play's), here for the check.
                        UpdateDialog.NotInstalled.Next.CheckAgain -> {
                            TextButton(onClick = onCheckForUpdates) { Text("Try again") }
                        }

                        UpdateDialog.NotInstalled.Next.Close -> {
                            TextButton(onClick = onDismiss) { Text("OK") }
                        }
                    }
                },
                dismissButton =
                    if (dialog.next != UpdateDialog.NotInstalled.Next.Close) {
                        { TextButton(onClick = onDismiss) { Text("Not now") } }
                    } else {
                        null
                    },
            )
        }

        UpdateDialog.Checking -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Checking for updates") },
                text = { ScrollableDialogBody { LinearProgressIndicator(Modifier.fillMaxWidth()) } },
                confirmButton = {},
                dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
            )
        }
    }
}

@Composable
private fun DownloadProgress(dialog: UpdateDialog.Downloading) {
    val total = dialog.update.sizeBytes
    ScrollableDialogBody(verticalArrangement = Arrangement.spacedBy(Space.md)) {
        Text("Pubky Maps ${dialog.update.versionName}")
        LinearProgressIndicator(
            progress = { (dialog.downloadedBytes.toFloat() / total).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "${formatMegabytes(dialog.downloadedBytes)} of ${formatMegabytes(total)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
