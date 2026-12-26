package to.pubky.maps.osm

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.place.savedText
import to.pubky.maps.settings.SettingsPage
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.PageIntro
import kotlin.time.Instant

/** The Settings row of the notes waiting on the phone; null when none waits, so the row is not shown. */
fun notesWaitingSummary(waiting: NotesWaiting?): String? {
    val allNotes = waiting?.notes.orEmpty()
    val noteCount = allNotes.size
    if (noteCount == 0) return null
    val attentionCount = allNotes.count { !it.status.autoRetry }
    val waitingCount = noteCount - attentionCount
    return when {
        attentionCount > 0 && waitingCount == 0 -> {
            if (attentionCount == 1) "1 note needs attention" else "$attentionCount notes need attention"
        }

        attentionCount > 0 -> {
            "$waitingCount waiting, $attentionCount need attention"
        }

        else -> {
            if (waitingCount == 1) "1 note waits for a connection" else "$waitingCount notes wait for a connection"
        }
    }
}

/** Summary line for Settings → Notes waiting when both notes and OSM place edits may be queued. */
fun notesAndEditsWaitingSummary(
    notes: NotesWaiting?,
    edits: OsmEditsWaiting?,
): String? {
    val allNotes = notes?.notes.orEmpty()
    val noteCount = allNotes.size
    val allEdits = edits?.edits.orEmpty()
    val editCount = allEdits.size
    if (editCount == 0) return notesWaitingSummary(notes)
    val attentionNotes = allNotes.count { !it.status.autoRetry }
    val attentionCount = allEdits.count { !it.status.autoRetry }
    val waitingEditCount = editCount - attentionCount
    val editPart =
        when {
            attentionCount > 0 && waitingEditCount == 0 -> {
                if (attentionCount == 1) "1 place edit needs attention" else "$attentionCount place edits need attention"
            }

            attentionCount > 0 -> {
                "$waitingEditCount waiting, $attentionCount need attention"
            }

            else -> {
                if (waitingEditCount == 1) "1 place edit waits for a connection" else "$waitingEditCount place edits wait for a connection"
            }
        }
    if (noteCount == 0) return editPart
    val noteWord = if (noteCount == 1) "1 note" else "$noteCount notes"
    return when {
        attentionNotes == 0 && attentionCount == 0 -> {
            val editWord = if (waitingEditCount == 1) "1 place edit" else "$waitingEditCount place edits"
            "$noteWord, $editWord wait for a connection"
        }

        attentionNotes == 0 -> {
            "$noteWord · $editPart"
        }

        else -> {
            "${notesWaitingSummary(notes)} · $editPart"
        }
    }
}

/** Where a waiting note is about, in words: the place's name, else its point. */
private fun WaitingNote.placeText(): String = target.placeText()

/**
 * Notes waiting: the notes to OpenStreetMap that wait on the phone (for a connection or sign-in),
 * oldest first, each with its place, its text and when it was written. [onTryNow] sends waiting
 * items now; an item can be deleted ([onDelete], after asking) until it is on its way. [zone]
 * gives the times; [waiting] is null until the phone's outbox was read.
 */
@Composable
fun NotesWaitingScreen(
    waiting: NotesWaiting?,
    onTryNow: () -> Unit,
    onDelete: (String) -> Unit,
    onBack: () -> Unit,
    zone: TimeZone = TimeZone.currentSystemDefault(),
    waitingEdits: OsmEditsWaiting? = null,
    onDeleteEdit: (String) -> Unit = {},
    onOpenEdit: (WaitingOsmEdit) -> Unit = {},
    onOpenAccount: (() -> Unit)? = null,
) {
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingIsEdit by rememberSaveable { mutableStateOf(false) }
    val edits = waitingEdits?.edits.orEmpty()
    val hasNotes = !waiting?.notes.isNullOrEmpty()
    val hasEdits = edits.isNotEmpty()
    val hasAutoRetryable = waiting?.notes.orEmpty().any { it.status.autoRetry } || edits.any { it.status.autoRetry }
    val sendingNow = waiting?.sending != null || waitingEdits?.sending?.isNotEmpty() == true
    SettingsPage(title = if (hasEdits) "Notes & edits waiting" else "Notes waiting", onBack = onBack) {
        val notes = waiting?.notes
        when {
            notes == null && waitingEdits == null -> {
                item { PageIntro("Reading the notes on this phone…") }
            }

            notes.orEmpty().isEmpty() && edits.isEmpty() -> {
                item { PageIntro("No notes wait on this phone. Those that went are on the map for OpenStreetMap's mappers.") }
            }

            else -> {
                item {
                    PageIntro(
                        when {
                            hasEdits && hasNotes && !hasAutoRetryable -> {
                                "These OpenStreetMap notes and edits need your attention before they can be sent, or can be deleted from this phone."
                            }

                            hasEdits && !hasAutoRetryable -> {
                                "These OpenStreetMap place edits need your review before they can be sent, or can be deleted from this phone."
                            }

                            hasNotes && !hasAutoRetryable -> {
                                "These OpenStreetMap notes need your OpenStreetMap sign-in before they can be sent, or can be deleted from this phone."
                            }

                            hasEdits -> {
                                "No OpenStreetMap server could be reached when you sent these notes and edits. They wait on this phone " +
                                    "and go by themselves once one can be, also when the app is closed."
                            }

                            else -> {
                                "No OpenStreetMap server could be reached when you sent these notes. They wait on this phone and go " +
                                    "by themselves once one can be, also when the app is closed."
                            }
                        },
                    )
                }
                if (hasAutoRetryable) {
                    item {
                        OutlinedButton(
                            onClick = onTryNow,
                            enabled = !sendingNow,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        ) { Text(if (!sendingNow) "Try now" else "Sending…") }
                    }
                }
                for (note in notes.orEmpty()) {
                    item(key = "note:${note.id}") {
                        WaitingNoteRow(
                            note,
                            sending = note.id == waiting?.sending,
                            zone = zone,
                            onOpenAccount = onOpenAccount,
                            onDelete = {
                                deleting = note.id
                                deletingIsEdit = false
                            },
                        )
                    }
                }
                for (edit in edits) {
                    item(key = "edit:${edit.id}") {
                        WaitingOsmEditRow(
                            edit,
                            sending = edit.id in waitingEdits?.sending.orEmpty(),
                            zone = zone,
                            onOpen = { onOpenEdit(edit) },
                            onDelete = {
                                deleting = edit.id
                                deletingIsEdit = true
                            },
                        )
                    }
                }
            }
        }
    }
    val confirmingNote =
        if (!deletingIsEdit) waiting?.notes?.firstOrNull { it.id == deleting && it.id != waiting.sending } else null
    val confirmingEdit =
        if (deletingIsEdit) edits.firstOrNull { it.id == deleting && it.id !in waitingEdits?.sending.orEmpty() } else null
    LaunchedEffect(confirmingNote == null && confirmingEdit == null) {
        if (confirmingNote == null && confirmingEdit == null) deleting = null
    }
    if (confirmingNote != null) {
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this note?") },
            text = { Text("Your note about ${confirmingNote.placeText()} is deleted from this phone and never goes to OpenStreetMap.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    onDelete(confirmingNote.id)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    } else if (confirmingEdit != null) {
        val editPlace = confirmingEdit.placeLabel
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this edit?") },
            text = { Text("Your edit for $editPlace is deleted from this phone and never goes to OpenStreetMap.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    onDeleteEdit(confirmingEdit.id)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun WaitingNoteRow(
    note: WaitingNote,
    sending: Boolean,
    zone: TimeZone,
    onOpenAccount: (() -> Unit)? = null,
    onDelete: () -> Unit,
) {
    val written = savedText(Instant.fromEpochMilliseconds(note.writtenAt).toLocalDateTime(zone))
    val statusLine =
        when {
            sending -> {
                "Sending…"
            }

            note.status == WaitingNoteStatus.NeedsSignIn -> {
                note.errorReason?.takeIf { it.isNotBlank() } ?: OSM_SIGN_IN_ENDED_REASON
            }

            else -> {
                val suffix =
                    buildString {
                        if (note.signedIn) append("under your OpenStreetMap account · ")
                        append("waits for a connection")
                    }
                "Written $written · $suffix"
            }
        }
    val statusColor =
        if (!sending && !note.status.autoRetry) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    ListItem(
        headlineContent = { Text(note.placeText(), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(note.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Text(
                    statusLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = statusColor,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
        // A note on its way may reach a server: it can no longer be called back.
        trailingContent =
            if (sending) {
                null
            } else {
                {
                    IconButton(onClick = onDelete) {
                        Icon(AppIcons.Delete, contentDescription = "Delete the note about ${note.placeText()}")
                    }
                }
            },
        modifier =
            if (!sending && note.status == WaitingNoteStatus.NeedsSignIn && onOpenAccount != null) {
                Modifier.clickable(onClick = onOpenAccount)
            } else {
                Modifier
            },
    )
}

@Composable
private fun WaitingOsmEditRow(
    edit: WaitingOsmEdit,
    sending: Boolean,
    zone: TimeZone,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val written = savedText(Instant.fromEpochMilliseconds(edit.writtenAt).toLocalDateTime(zone))
    val placeLabel = edit.placeLabel
    val statusLine =
        when {
            sending -> {
                "Sending…"
            }

            edit.status == WaitingOsmEditStatus.Waiting -> {
                if (edit.checkNearbyFirst) {
                    "Written $written · waiting to check OpenStreetMap before retrying"
                } else {
                    "Written $written · under your OpenStreetMap account · waits for a connection"
                }
            }

            edit.status == WaitingOsmEditStatus.NeedsSignIn -> {
                "Your OpenStreetMap sign-in ended. Sign in again to send."
            }

            edit.status == WaitingOsmEditStatus.Conflict -> {
                "Conflict: someone updated this place on OpenStreetMap. Tap to review."
            }

            edit.status == WaitingOsmEditStatus.DuplicateNearby -> {
                "Possible match found on OpenStreetMap nearby. Tap to review."
            }

            edit.status == WaitingOsmEditStatus.MaybeSent -> {
                OSM_CREATE_MAYBE_SENT_REASON
            }

            edit.status == WaitingOsmEditStatus.Refused -> {
                val reason = edit.errorReason?.trim()?.trimEnd('.')
                if (!reason.isNullOrEmpty()) "Refused: $reason. Tap to review." else "OpenStreetMap did not take the edit. Tap to review."
            }

            edit.status == WaitingOsmEditStatus.Deleted -> {
                "This place was deleted on OpenStreetMap."
            }

            else -> {
                "Written $written"
            }
        }
    val statusColor =
        if (!sending && !edit.status.autoRetry) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    ListItem(
        headlineContent = { Text(placeLabel, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(edit.comment, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Text(
                    statusLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = statusColor,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
        trailingContent =
            if (sending) {
                null
            } else {
                {
                    IconButton(onClick = onDelete) {
                        Icon(AppIcons.Delete, contentDescription = "Delete the edit for $placeLabel")
                    }
                }
            },
        modifier = Modifier.clickable(enabled = !sending, onClick = onOpen),
    )
}

/** The Notes waiting page on the live [notes] and optional [osmEdits]. */
@Composable
fun NotesWaitingRoute(
    notes: NoteController,
    onBack: () -> Unit,
    osmEdits: OsmEditController? = null,
    onOpenEdit: (WaitingOsmEdit) -> Unit = {},
    onOpenAccount: (() -> Unit)? = null,
) {
    val waiting by notes.notesWaiting.collectAsStateWithLifecycle()
    val waitingEdits by osmEdits?.editsWaiting?.collectAsStateWithLifecycle()
        ?: androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(null) }
    NotesWaitingScreen(
        waiting = waiting,
        onTryNow = {
            notes.flush()
            osmEdits?.flush()
        },
        onDelete = notes::withdraw,
        onBack = onBack,
        waitingEdits = waitingEdits,
        onDeleteEdit = { id -> osmEdits?.withdraw(id) },
        onOpenEdit = onOpenEdit,
        onOpenAccount = onOpenAccount,
    )
}
