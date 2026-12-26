package to.pubky.maps.write

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.DragHandleBox
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageBarTitle
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.reorderAccessibilityActions

/** Test tag of a collection place row's drag handle in [EditCollectionPage]. */
const val COLLECTION_DRAG_HANDLE = "collection-drag-handle"

/** Maximum lines of a per-place note shown on the collection and edit pages. */
internal const val NOTE_PREVIEW_LINES = 3

/** One editable row in [EditCollectionPage], keyed by [id] so duplicate URIs remain safe in LazyColumn. */
internal data class EditCollectionEntry(
    val id: Int,
    val place: String,
    val note: String?,
)

private val EntriesSaver: Saver<List<EditCollectionEntry>, Any> =
    listSaver(
        save = { list ->
            list.flatMap { listOf(it.id, it.place, it.note) }
        },
        restore = { raw ->
            raw.chunked(3).map { chunk ->
                EditCollectionEntry(
                    id = chunk[0] as Int,
                    place = chunk[1] as String,
                    note = chunk[2] as String?,
                )
            }
        },
    )

private val BaselineSaver: Saver<CollectionBaseline, Any> =
    listSaver(
        save = { b ->
            buildList {
                add(b.name)
                add(b.description)
                add(b.items.size)
                addAll(b.items)
                add(b.notes.size)
                b.notes.forEach { (k, v) ->
                    add(k)
                    add(v)
                }
                add(b.names.size)
                b.names.forEach { (k, v) ->
                    add(k)
                    add(v)
                }
            }
        },
        restore = { raw ->
            var i = 0
            val name = raw[i++] as String
            val description = raw[i++] as String?
            val itemCount = raw[i++] as Int
            val items = (0 until itemCount).map { raw[i++] as String }
            val noteCount = raw[i++] as Int
            val notes =
                buildMap {
                    repeat(noteCount) {
                        val k = raw[i++] as String
                        val v = raw[i++] as String
                        put(k, v)
                    }
                }
            val nameCount = raw[i++] as Int
            val names =
                buildMap {
                    repeat(nameCount) {
                        val k = raw[i++] as String
                        val v = raw[i++] as String
                        put(k, v)
                    }
                }
            CollectionBaseline(name, description, items, notes, names)
        },
    )

/** Snapshot of the collection when [EditCollectionPage] opened so background refreshes never fabricate edits. */
internal data class CollectionBaseline(
    val name: String,
    val description: String?,
    val items: List<String>,
    val notes: Map<String, String>,
    val names: Map<String, String> = emptyMap(),
)

/** Builds the minimal [CollectionRevision] between [baseline] and the editor's current state. */
internal fun buildCollectionRevision(
    baseline: CollectionBaseline,
    name: String,
    description: String,
    entries: List<EditCollectionEntry>,
): CollectionRevision {
    val cleanName = listName(name)
    val nameChange = cleanName?.takeIf { it != baseline.name }
    val cleanDescription = listDescription(description)
    val descriptionChanged = cleanDescription != baseline.description
    val order = entries.map { it.place }.takeIf { it != baseline.items }
    val notes = LinkedHashMap<String, String?>()
    for (entry in entries) {
        val cleanNote = listItemNote(entry.note)
        if (cleanNote != baseline.notes[entry.place]) {
            notes[entry.place] = cleanNote
        }
    }
    return CollectionRevision(
        name = nameChange,
        setDescription = descriptionChanged,
        description = if (descriptionChanged) cleanDescription else null,
        order = order,
        notes = notes,
    )
}

/**
 * Full page to edit an existing collection: title, optional description, drag-to-reorder places (and
 * Move up / Move down actions for TalkBack), and per-place notes. Saving writes one revision (at
 * most one new post version on the homeserver).
 */
@Composable
internal fun EditCollectionPage(
    list: OwnList,
    state: SavedScreenState,
    onSave: (CollectionRevision) -> Unit,
    onClose: () -> Unit,
) {
    val baseline =
        rememberSaveable(list.uri, stateSaver = BaselineSaver) {
            mutableStateOf(
                CollectionBaseline(
                    name = listName(list.name) ?: list.name,
                    description = listDescription(list.description),
                    items = list.items,
                    notes = list.notes.mapValues { listItemNote(it.value).orEmpty() }.filterValues { it.isNotEmpty() },
                    names =
                        list.items
                            .mapNotNull { place -> (list.names[place] ?: state.names[place])?.let { place to it } }
                            .toMap(),
                ),
            )
        }.value
    var name by rememberSaveable(list.uri) { mutableStateOf(list.name) }
    var description by rememberSaveable(list.uri) { mutableStateOf(list.description.orEmpty()) }
    var entries by rememberSaveable(list.uri, stateSaver = EntriesSaver) {
        mutableStateOf(
            baseline.items.mapIndexed { index, place ->
                EditCollectionEntry(id = index, place = place, note = list.notes[place])
            },
        )
    }
    var editingNoteId by rememberSaveable(list.uri) { mutableStateOf<Int?>(null) }
    var confirmDiscard by rememberSaveable(list.uri) { mutableStateOf(false) }

    val revision = remember(baseline, name, description, entries) { buildCollectionRevision(baseline, name, description, entries) }
    val valid =
        canCreateCollection(name, description) &&
            entries.all { itemNoteLength(it.note.orEmpty()) <= LIST_ITEM_NOTE_MAX }
    val closeRequested = {
        if (revision.hasChanges) confirmDiscard = true else onClose()
    }
    SystemBack(onBack = closeRequested)

    val entryPlaces = remember(entries) { entries.map { it.place } }
    val names =
        remember(entryPlaces, list.names, state.names, baseline.names) {
            entryPlaces.associateWith { list.names[it] ?: state.names[it] ?: baseline.names[it] }
        }
    val entriesToTellApart =
        remember(entryPlaces, names, state.summaries) {
            rowsToTellApart(entryPlaces.map { RowText(it, names[it], state.summaries[it]) })
        }

    val editingEntry = editingNoteId?.let { id -> entries.firstOrNull { it.id == id } }
    if (editingEntry != null) {
        EditPlaceNotePage(
            entry = editingEntry,
            placeTitle = names[editingEntry.place] ?: placeText(editingEntry.place),
            onDone = { note ->
                val clean = listItemNote(note)
                // Keep duplicate occurrences of the same URI synchronized with the URI-keyed notes map.
                entries = entries.map { if (it.place == editingEntry.place) it.copy(note = clean) else it }
                editingNoteId = null
            },
            onClose = { editingNoteId = null },
        )
        return
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard changes?") },
            text = { Text("Your changes to this collection have not been saved.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    onClose()
                }) { Text("Discard", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") }
            },
        )
    }

    val haptics = LocalHapticFeedback.current
    Scaffold(
        topBar = {
            PageBar(
                maxWidth = PageWidth,
                title = { PageBarTitle("Edit collection", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = closeRequested) {
                        Icon(AppIcons.Close, contentDescription = "Close")
                    }
                },
                actions = {
                    Row(Modifier.padding(end = WriteActionEndPadding), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { onSave(revision) },
                            enabled = valid && revision.hasChanges,
                        ) {
                            Text("Save")
                        }
                    }
                },
            )
        },
    ) { barsPadding ->
        val listState = rememberLazyListState()
        val reorder =
            rememberReorderableLazyListState(listState, scrollThresholdPadding = barsPadding) { from, to ->
                val fromIndex = entries.indexOfFirst { entryKey(it.id) == from.key }
                val toIndex = entries.indexOfFirst { entryKey(it.id) == to.key }
                if (fromIndex >= 0 && toIndex >= 0) {
                    entries = entries.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                }
            }
        val canReorder = entries.size > 1
        val moveEntry = { fromIndex: Int, toIndex: Int ->
            if (fromIndex in entries.indices && toIndex in entries.indices && fromIndex != toIndex) {
                entries = entries.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
            }
        }
        Box(
            modifier = Modifier.fillMaxSize().padding(barsPadding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = Space.lg),
                modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth(),
            ) {
                item(key = "fields") {
                    Column(
                        modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm),
                        verticalArrangement = Arrangement.spacedBy(Space.md),
                    ) {
                        val nameChars = nameLength(name)
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("Title") },
                            singleLine = true,
                            isError = nameChars > LIST_NAME_MAX,
                            supportingText = { Text(countText(nameChars, LIST_NAME_MAX)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val descriptionChars = descriptionLength(description)
                        OutlinedTextField(
                            value = description,
                            onValueChange = { description = it },
                            label = { Text("Description (optional)") },
                            minLines = 2,
                            maxLines = 4,
                            isError = descriptionChars > LIST_DESCRIPTION_MAX,
                            supportingText = { Text(countText(descriptionChars, LIST_DESCRIPTION_MAX)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        KeptLine(list.kept) {
                            Text(
                                list.kept.explanation,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (entries.isNotEmpty()) {
                    item(key = "places-title") { SectionHeader("Places") }
                    item(key = "places-hint") {
                        PageIntro(
                            if (canReorder) {
                                "Drag a handle to reorder. Tap a place to add or edit its note."
                            } else {
                                "Tap a place to add or edit its note."
                            },
                        )
                    }
                    entries.forEachIndexed { index, entry ->
                        item(key = entryKey(entry.id)) {
                            val place = entry.place
                            val placeName = names[place]
                            val summary = state.summaries[place]
                            val where =
                                whereText(place, collectionPoint(place, list, state)).takeIf {
                                    RowText(place, placeName, summary).key() in entriesToTellApart
                                }
                            val line = savedLine(summary, where)
                            val note = listItemNote(entry.note)
                            ReorderableItem(reorder, key = entryKey(entry.id), enabled = canReorder) { dragging ->
                                val liftAnimation by animateDpAsState(
                                    if (dragging) Elevation.dragged else Elevation.none,
                                    Motion.effects(),
                                )
                                val onLift = { _: Offset ->
                                    haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                }
                                val actions =
                                    reorderAccessibilityActions(
                                        canMoveUp = canReorder && index > 0,
                                        canMoveDown = canReorder && index < entries.lastIndex,
                                        onMoveUp = { moveEntry(index, index - 1) },
                                        onMoveDown = { moveEntry(index, index + 1) },
                                    )
                                ListItem(
                                    leadingContent = {
                                        Icon(
                                            AppIcons.Place,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    headlineContent = {
                                        Text(placeName ?: placeText(place), maxLines = ROW_LINES, overflow = TextOverflow.Ellipsis)
                                    },
                                    supportingContent = {
                                        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                                            if (line != null) Text(line, maxLines = SUMMARY_LINES, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                text = note ?: "Add a note",
                                                color =
                                                    if (note != null) {
                                                        MaterialTheme.colorScheme.onSurface
                                                    } else {
                                                        MaterialTheme.colorScheme.primary
                                                    },
                                                maxLines = NOTE_PREVIEW_LINES,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    },
                                    trailingContent =
                                        if (canReorder) {
                                            { DragHandleBox(Modifier.draggableHandle(onDragStarted = onLift), COLLECTION_DRAG_HANDLE) }
                                        } else {
                                            null
                                        },
                                    colors =
                                        if (dragging) {
                                            ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                                        } else {
                                            ListItemDefaults.colors()
                                        },
                                    shadowElevation = liftAnimation,
                                    modifier =
                                        Modifier
                                            .semantics { customActions = actions }
                                            .clickable(
                                                onClickLabel = if (note == null) "Add note" else "Edit note",
                                                onClick = { editingNoteId = entry.id },
                                            ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun entryKey(id: Int): String = "entry:$id"

@Composable
private fun EditPlaceNotePage(
    entry: EditCollectionEntry,
    placeTitle: String,
    onDone: (String) -> Unit,
    onClose: () -> Unit,
) {
    var draft by rememberSaveable(entry.id) { mutableStateOf(entry.note.orEmpty()) }
    val noteChars = itemNoteLength(draft)
    SystemBack(onBack = onClose)
    Scaffold(
        topBar = {
            PageBar(
                maxWidth = PageWidth,
                title = {
                    Column {
                        PageBarTitle("Place note", modifier = Modifier.semantics { heading() })
                        Text(
                            placeTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = WRITE_BAR_PLACE_MAX_LINES,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(AppIcons.Close, contentDescription = "Close")
                    }
                },
                actions = {
                    Row(Modifier.padding(end = WriteActionEndPadding), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { onDone(draft) },
                            enabled = noteChars <= LIST_ITEM_NOTE_MAX,
                        ) {
                            Text("Done")
                        }
                    }
                },
            )
        },
    ) { barsPadding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(barsPadding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier =
                    Modifier
                        .widthIn(max = PageWidth)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Space.lg, vertical = Space.sm),
                verticalArrangement = Arrangement.spacedBy(Space.md),
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("Note (optional)") },
                    minLines = 3,
                    maxLines = 8,
                    isError = noteChars > LIST_ITEM_NOTE_MAX,
                    supportingText = { Text(countText(noteChars, LIST_ITEM_NOTE_MAX)) },
                    trailingIcon =
                        if (draft.isNotEmpty()) {
                            {
                                IconButton(onClick = { draft = "" }) {
                                    Icon(AppIcons.Cancel, contentDescription = "Clear note")
                                }
                            }
                        } else {
                            null
                        },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
