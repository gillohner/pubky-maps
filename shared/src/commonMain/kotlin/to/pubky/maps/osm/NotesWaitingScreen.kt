package to.pubky.maps.osm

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
fun notesWaitingSummary(waiting: NotesWaiting?): String? =
    when (val count = waiting?.notes?.size ?: 0) {
        0 -> null
        1 -> "1 note waits for a connection"
        else -> "$count notes wait for a connection"
    }

/** Summary line for Settings → Notes waiting when both notes and OSM place edits may be queued. */
fun notesAndEditsWaitingSummary(
    notes: NotesWaiting?,
    edits: OsmEditsWaiting?,
): String? {
    val noteCount = notes?.notes?.size ?: 0
    val editCount = edits?.edits?.size ?: 0
    if (editCount == 0) return notesWaitingSummary(notes)
    if (noteCount == 0) {
        return if (editCount == 1) "1 place edit waits for a connection" else "$editCount place edits wait for a connection"
    }
    val noteWord = if (noteCount == 1) "1 note" else "$noteCount notes"
    val editWord = if (editCount == 1) "1 place edit" else "$editCount place edits"
    return "$noteWord, $editWord wait for a connection"
}

/** Where a waiting note is about, in words: the place's name, else its point. */
private fun WaitingNote.placeText(): String = target.placeText()

/**
 * Notes waiting: the notes to OpenStreetMap that no server could be reached for, oldest first, each
 * with its place, its text and when it was written. [onTryNow] sends them now; a note can be deleted
 * ([onDelete], after asking) until it is on its way. [zone] gives the times; [waiting] is null until
 * the phone's outbox was read.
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
) {
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingIsEdit by rememberSaveable { mutableStateOf(false) }
    val edits = waitingEdits?.edits.orEmpty()
    val hasEdits = edits.isNotEmpty()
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
                        if (hasEdits) {
                            "No OpenStreetMap server could be reached when you sent these notes and edits. They wait on this phone " +
                                "and go by themselves once one can be, also when the app is closed."
                        } else {
                            "No OpenStreetMap server could be reached when you sent these notes. They wait on this phone and go " +
                                "by themselves once one can be, also when the app is closed."
                        },
                    )
                }
                item {
                    OutlinedButton(
                        onClick = onTryNow,
                        enabled = !sendingNow,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    ) { Text(if (!sendingNow) "Try now" else "Sending…") }
                }
                for (note in notes.orEmpty()) {
                    item(key = "note:${note.id}") {
                        WaitingNoteRow(
                            note,
                            sending = note.id == waiting?.sending,
                            zone = zone,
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
        val editPlace = confirmingEdit.target.name ?: confirmingEdit.target.osm.routeText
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
    onDelete: () -> Unit,
) {
    val written = savedText(Instant.fromEpochMilliseconds(note.writtenAt).toLocalDateTime(zone))
    ListItem(
        headlineContent = { Text(note.placeText(), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(note.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
                val suffix =
                    buildString {
                        if (note.signedIn) append("under your OpenStreetMap account · ")
                        append("waits for a connection")
                    }
                Text(
                    if (sending) "Sending…" else "Written $written · $suffix",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    )
}

@Composable
private fun WaitingOsmEditRow(
    edit: WaitingOsmEdit,
    sending: Boolean,
    zone: TimeZone,
    onDelete: () -> Unit,
) {
    val written = savedText(Instant.fromEpochMilliseconds(edit.writtenAt).toLocalDateTime(zone))
    val placeLabel = edit.target.name ?: edit.target.osm.routeText
    ListItem(
        headlineContent = { Text(placeLabel, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(edit.comment, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Text(
                    if (sending) "Sending…" else "Written $written · under your OpenStreetMap account · waits for a connection",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    )
}

/** The Notes waiting page on the live [notes] and optional [osmEdits]. */
@Composable
fun NotesWaitingRoute(
    notes: NoteController,
    onBack: () -> Unit,
    osmEdits: OsmEditController? = null,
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
    )
}
