package to.pubky.maps.osm

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.place.savedText
import to.pubky.maps.settings.SettingsPage
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import kotlin.time.Instant

private const val LARGE_FONT_SCALE = 1.3f
private val NARROW_STACK_WIDTH = 340.dp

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
                            modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm),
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
        ConfirmDeleteWaitingDialog(
            title = "Delete this note?",
            body = "Your note about ${confirmingNote.placeText()} is deleted from this phone and never goes to OpenStreetMap.",
            onConfirm = {
                deleting = null
                onDelete(confirmingNote.id)
            },
            onDismiss = { deleting = null },
        )
    } else if (confirmingEdit != null) {
        val editPlace = confirmingEdit.placeLabel
        ConfirmDeleteWaitingDialog(
            title = "Delete this edit?",
            body = "Your edit for $editPlace is deleted from this phone and never goes to OpenStreetMap.",
            onConfirm = {
                deleting = null
                onDeleteEdit(confirmingEdit.id)
            },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun ConfirmDeleteWaitingDialog(
    title: String,
    body: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(body)
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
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
    WaitingItemRow(
        title = note.placeText(),
        body = note.text,
        statusLine = statusLine,
        statusColor = statusColor,
        sending = sending,
        deleteContentDescription = "Delete the note about ${note.placeText()}",
        onDelete = onDelete,
        rowModifier =
            if (!sending && note.status == WaitingNoteStatus.NeedsSignIn && onOpenAccount != null) {
                Modifier.clickable(onClickLabel = "Open OpenStreetMap account", onClick = onOpenAccount)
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
    WaitingItemRow(
        title = placeLabel,
        body = edit.comment,
        statusLine = statusLine,
        statusColor = statusColor,
        sending = sending,
        deleteContentDescription = "Delete the edit for $placeLabel",
        onDelete = onDelete,
        rowModifier = Modifier.clickable(enabled = !sending, onClickLabel = "Review", onClick = onOpen),
    )
}

/**
 * One waiting note or place edit row. At normal font sizes it uses [ListItem]; at large fonts
 * (`>= 1.3x`) it lifts the 2/4-line ellipsis caps so full notes and comments stay readable, and
 * below [NARROW_STACK_WIDTH] it places the delete action beside the title above full-width body
 * and status text so the action button does not squeeze lines into a narrow column.
 */
@Composable
private fun WaitingItemRow(
    title: String,
    body: String,
    statusLine: String,
    statusColor: Color,
    sending: Boolean,
    deleteContentDescription: String,
    onDelete: () -> Unit,
    rowModifier: Modifier,
) {
    val largeFont = LocalDensity.current.fontScale >= LARGE_FONT_SCALE
    val titleMaxLines = if (largeFont) Int.MAX_VALUE else 2
    val bodyMaxLines = if (largeFont) Int.MAX_VALUE else 4
    val headline: @Composable () -> Unit = {
        Text(title, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis)
    }
    val supporting: @Composable () -> Unit = {
        Column {
            Text(body, maxLines = bodyMaxLines, overflow = TextOverflow.Ellipsis)
            Text(
                statusLine,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor,
                modifier = Modifier.padding(top = Space.xs),
            )
        }
    }
    val trailing: (@Composable () -> Unit)? =
        if (sending) {
            null
        } else {
            {
                IconButton(onClick = onDelete) {
                    Icon(AppIcons.Delete, contentDescription = deleteContentDescription)
                }
            }
        }
    BoxWithConstraints {
        if (largeFont && maxWidth < NARROW_STACK_WIDTH) {
            Column(
                rowModifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.lg, vertical = Space.sm),
            ) {
                Row(
                    Modifier.fillMaxWidth().defaultMinSize(minHeight = TouchTarget),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        ProvideTextStyle(MaterialTheme.typography.bodyLarge) {
                            headline()
                        }
                    }
                    if (trailing != null) {
                        Spacer(Modifier.width(Space.xs))
                        trailing()
                    }
                }
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                        supporting()
                    }
                }
            }
        } else {
            ListItem(
                headlineContent = headline,
                supportingContent = supporting,
                trailingContent = trailing,
                modifier = rowModifier,
            )
        }
    }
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
