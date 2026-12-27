package to.pubky.maps.write

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.DragHandleBox
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.LabelIcon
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

internal val EntriesSaver: Saver<List<EditCollectionEntry>, Any> =
    listSaver<List<EditCollectionEntry>, Any?>(
        save = { list ->
            list.flatMap { listOf(it.id, it.place, it.note) }
        },
        restore = { raw ->
            if (raw.size % 3 != 0) return@listSaver null
            val seenIds = HashSet<Int>(raw.size / 3)
            buildList(raw.size / 3) {
                var i = 0
                while (i < raw.size) {
                    val id = raw[i++] as? Int ?: return@listSaver null
                    if (!seenIds.add(id)) return@listSaver null
                    val place = (raw[i++] as? String)?.takeIf { it.isNotBlank() } ?: return@listSaver null
                    val note =
                        when (val rawNote = raw[i++]) {
                            null -> null
                            is String -> rawNote
                            else -> return@listSaver null
                        }
                    add(EditCollectionEntry(id = id, place = place, note = note))
                }
            }
        },
    )

private inline fun readBaselineStringMap(
    raw: List<Any?>,
    startIndex: Int,
    trailingSlots: Int,
    onInvalid: () -> Nothing,
): Pair<Map<String, String>, Int> {
    var i = startIndex
    val count = (raw[i++] as? Int)?.takeIf { it in 0..((raw.size - i - trailingSlots) / 2) } ?: onInvalid()
    val map =
        buildMap(count) {
            repeat(count) {
                val k = raw[i++] as? String ?: onInvalid()
                val v = raw[i++] as? String ?: onInvalid()
                put(k, v)
            }
        }
    return map to i
}

internal val BaselineSaver: Saver<CollectionBaseline, Any> =
    listSaver<CollectionBaseline, Any?>(
        save = { b ->
            buildList {
                add(b.name)
                add(b.description)
                add(b.coverImage)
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
            if (raw.size < 6) return@listSaver null
            var i = 0
            val name = raw[i++] as? String ?: return@listSaver null
            val description: String? =
                when (val rawDesc = raw[i++]) {
                    null -> null
                    is String -> rawDesc
                    else -> return@listSaver null
                }
            val coverImage: String? =
                when (val rawCover = raw[i++]) {
                    null -> null
                    is String -> rawCover
                    else -> return@listSaver null
                }
            val itemCount = (raw[i++] as? Int)?.takeIf { it in 0..(raw.size - i - 2) } ?: return@listSaver null
            val items = List(itemCount) { raw[i++] as? String ?: return@listSaver null }
            val (notes, afterNotes) = readBaselineStringMap(raw, i, trailingSlots = 1) { return@listSaver null }
            val (names, afterNames) = readBaselineStringMap(raw, afterNotes, trailingSlots = 0) { return@listSaver null }
            if (afterNames != raw.size) return@listSaver null
            CollectionBaseline(name, description, items, notes, names, coverImage)
        },
    )

/** Snapshot of the collection when [EditCollectionPage] opened so background refreshes never fabricate edits. */
internal data class CollectionBaseline(
    val name: String,
    val description: String?,
    val items: List<String>,
    val notes: Map<String, String>,
    val names: Map<String, String> = emptyMap(),
    val coverImage: String? = null,
)

/** Builds the minimal [CollectionRevision] between [baseline] and the editor's current state. */
internal fun buildCollectionRevision(
    baseline: CollectionBaseline,
    name: String,
    description: String,
    entries: List<EditCollectionEntry>,
    removeCover: Boolean = false,
): CollectionRevision {
    val cleanName = listName(name)
    val nameChange = cleanName?.takeIf { it != baseline.name }
    val cleanDescription = listDescription(description)
    val descriptionChanged = cleanDescription != baseline.description
    val clearCover = removeCover && baseline.coverImage != null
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
        setCoverImage = clearCover,
        coverImage = null,
        order = order,
        notes = notes,
    )
}

/**
 * Full page to edit an existing collection: title, optional description, cover photo, drag-to-reorder
 * places (and Move up / Move down actions for TalkBack), and per-place notes. Saving writes one
 * revision (at most one new post version on the homeserver).
 */
@Composable
internal fun EditCollectionPage(
    list: OwnList,
    state: SavedScreenState,
    onSave: (CollectionRevision) -> Unit = {},
    onClose: () -> Unit,
    photos: PhotoInput? = null,
    onSaveWithCover: ((CollectionRevision, PreparedPhoto?) -> Unit)? = null,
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
                    coverImage = list.coverImage,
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
    var pickedCover by remember(list.uri) { mutableStateOf<PreparedPhoto?>(null) }
    var removeCover by rememberSaveable(list.uri) { mutableStateOf(false) }
    var preparingCover by remember { mutableStateOf(false) }
    var coverError by rememberSaveable(list.uri) { mutableStateOf<String?>(null) }
    var editingNoteId by rememberSaveable(list.uri) { mutableStateOf<Int?>(null) }
    var confirmDiscard by rememberSaveable(list.uri) { mutableStateOf(false) }

    val launchers =
        photos?.rememberLaunchers { result ->
            when (result) {
                PhotoResult.Preparing -> {
                    preparingCover = true
                    coverError = null
                }

                is PhotoResult.Ready -> {
                    preparingCover = false
                    val photo = result.photos.firstOrNull()
                    if (photo != null) {
                        pickedCover = photo
                        removeCover = false
                        coverError = null
                    }
                }

                is PhotoResult.Failed -> {
                    preparingCover = false
                    coverError = result.reason
                }

                PhotoResult.Cancelled -> {
                    preparingCover = false
                }
            }
        }

    val revision =
        remember(baseline, name, description, entries, removeCover, pickedCover) {
            buildCollectionRevision(
                baseline = baseline,
                name = name,
                description = description,
                entries = entries,
                removeCover = removeCover && pickedCover == null,
            )
        }
    val hasChanges = revision.hasChanges || pickedCover != null
    val valid =
        canCreateCollection(name, description) &&
            entries.all { itemNoteLength(it.note.orEmpty()) <= LIST_ITEM_NOTE_MAX }
    val submitSave = {
        val submit = onSaveWithCover ?: { rev, _ -> onSave(rev) }
        submit(revision, pickedCover)
    }
    val closeRequested = {
        if (hasChanges) confirmDiscard = true else onClose()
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
                            onClick = submitSave,
                            enabled = valid && hasChanges && !preparingCover,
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
                        val shownExistingCover = baseline.coverImage.takeUnless { removeCover }
                        if (pickedCover != null || shownExistingCover != null || preparingCover || coverError != null ||
                            launchers != null
                        ) {
                            CollectionCoverField(
                                kept = list.kept,
                                pickedCover = pickedCover,
                                existingCover = shownExistingCover,
                                coverFiles = state.coverFiles,
                                nexusServers = state.nexusServers,
                                preparing = preparingCover,
                                error = coverError,
                                onChoose = launchers?.let { l -> { l.choose(false, 1) } },
                                onTake = launchers?.take?.let { take -> { take(false) } },
                                onRemove = {
                                    pickedCover = null
                                    removeCover = baseline.coverImage != null
                                    coverError = null
                                },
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollectionCoverField(
    kept: Kept,
    pickedCover: PreparedPhoto?,
    existingCover: String?,
    coverFiles: Map<String, String>,
    nexusServers: List<String>,
    preparing: Boolean,
    error: String?,
    onChoose: (() -> Unit)?,
    onTake: (() -> Unit)?,
    onRemove: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        if (pickedCover != null) {
            var previewFailed by remember(pickedCover) { mutableStateOf(false) }
            if (!previewFailed) {
                LocalBytesImage.current(
                    pickedCover.bytes,
                    "Selected cover photo",
                    Modifier.collectionCoverBannerFrame(),
                    ContentScale.Crop,
                ) { previewFailed = true }
            }
        } else if (existingCover != null) {
            CollectionCoverBanner(
                coverImage = existingCover,
                coverFiles = coverFiles,
                nexusServers = nexusServers,
                contentDescription = "Cover photo",
            )
        }
        if (preparing) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        val hasCover = pickedCover != null || existingCover != null
        if (onChoose != null || hasCover) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Space.sm),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                if (onChoose != null) {
                    CoverPickButton(
                        label = if (hasCover) "Change photo" else "Add cover photo",
                        enabled = !preparing,
                        onChoose = onChoose,
                        onTake = onTake,
                    )
                }
                if (hasCover) {
                    OutlinedButton(
                        onClick = onRemove,
                        enabled = !preparing,
                        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                    ) {
                        LabelIcon(AppIcons.Delete)
                        Spacer(Modifier.width(Space.sm))
                        Text("Remove cover")
                    }
                }
            }
            if (kept == Kept.Public && hasCover) {
                Text(
                    "Stays on your homeserver when removed",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun CoverPickButton(
    label: String,
    enabled: Boolean,
    onChoose: () -> Unit,
    onTake: (() -> Unit)?,
) {
    var menuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) menuOpen = false }
    Box {
        OutlinedButton(
            onClick = { if (onTake != null) menuOpen = true else onChoose() },
            enabled = enabled,
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            LabelIcon(AppIcons.AddPhoto)
            Spacer(Modifier.width(Space.sm))
            Text(label)
        }
        if (onTake != null) {
            AppDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Choose photo") },
                    leadingIcon = { Icon(AppIcons.Gallery, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onChoose()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Take a photo") },
                    leadingIcon = { Icon(AppIcons.Camera, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onTake()
                    },
                )
            }
        }
    }
}
