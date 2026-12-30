package to.pubky.maps.write

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.SystemBack

/** The spec's limit for a list's name. */
const val LIST_NAME_MAX = 100

/** The spec's limit for a list's description (`collection_description_max_length`). */
const val LIST_DESCRIPTION_MAX = 500

/** The spec's limit for a per-place note inside a collection (`collection_item_note_max_length`). */
const val LIST_ITEM_NOTE_MAX = 1000

/**
 * A description's length as the spec counts it: characters (code points, so an emoji is one) of the
 * text that is sent, trimmed.
 */
internal fun descriptionLength(description: String): Int = codePointCount(listDescription(description).orEmpty())

/** A place note's length as the spec counts it: code points of the text that is sent, trimmed. */
internal fun itemNoteLength(note: String): Int = codePointCount(listItemNote(note).orEmpty())

/** A name's length as the spec counts it: characters (code points) of the name that is sent, trimmed. */
internal fun nameLength(name: String): Int = codePointCount(listName(name).orEmpty())

/**
 * The New collection form in the route: open or not, and what is typed. Closing it (Cancel, back, or
 * Create, after which the new collection shows ticked among the others) drops what was typed, as
 * pubky.app's Cancel does.
 */
data class NewCollectionDraft(
    val open: Boolean = false,
    val name: String = "",
    val description: String = "",
) {
    fun withOpen(open: Boolean): NewCollectionDraft = if (open) copy(open = true) else NewCollectionDraft()

    /** After Create: closed and empty. */
    fun created(): NewCollectionDraft = NewCollectionDraft()

    companion object {
        val Saver: Saver<NewCollectionDraft, Any> =
            listSaver<NewCollectionDraft, Any?>(
                save = { listOf(it.open, it.name, it.description) },
                restore = {
                    if (it.size != 3) return@listSaver null
                    val open = it[0] as? Boolean ?: return@listSaver null
                    val name = it[1] as? String ?: return@listSaver null
                    val description = it[2] as? String ?: return@listSaver null
                    NewCollectionDraft(open, name, description)
                },
            )
    }
}

/** One of the user's lists on the list page. */
data class ListChoice(
    val list: OwnList,
    /** It holds the place. */
    val holds: Boolean,
)

/** What the list page shows. */
data class ListPageState(
    val placeName: String?,
    val lists: List<ListChoice>,
    /** The lists are being read from the homeserver. */
    val loading: Boolean = false,
    /** They could not be read now: the ones shown are as last read. */
    val stale: Boolean = false,
    /**
     * The New collection form is open: the user opened it, or started on the one shown because they had
     * none (tapped into a field, typed, picked where it goes), until Cancel, back or Create. With no
     * collections it shows anyway (there is nothing to tick), see [newFormShown].
     */
    val newOpen: Boolean = false,
    /** The new list's name as typed. */
    val newName: String = "",
    /** The new list's description as typed; blank for none. */
    val newDescription: String = "",
    /** Where a new list goes: the user's Lists choice until they pick another for it. */
    val newKept: Kept = Kept.Private,
    /** Where a new list may go (signed out: this phone only). */
    val keptChoices: List<Kept> = Kept.entries.toList(),
) {
    /**
     * The New collection form is on the page: opened, or the user has no collections to tick. Also
     * while they are read: the read starts a moment after the page opens, and a form that left and came
     * back with it would make the page jump on every open for a user with none.
     */
    val newFormShown: Boolean get() = newOpen || lists.isEmpty()

    /** The form can be closed back to the collections (with none, the page's Close is the way out). */
    val newFormClosable: Boolean get() = newOpen && lists.isNotEmpty()
}

/**
 * Add a place to one of the user's lists, or take it out (each tick is sent at once), or make a new
 * list with the place in it. Where each list is kept is shown beside it; a full list says so.
 *
 * The collections come first, under a "New collection" row that opens the form for a new one, as
 * Google Maps' Save sheet has "New list" above the lists and pubky.app opens New Collection as its own
 * card: always open, the form (title, description, where it goes, about 450 dp) would take half a
 * phone screen beside the collections. With no collections the form is open from the start, since
 * there is nothing else to do on the page.
 */
@Composable
fun ListPage(
    state: ListPageState,
    onToggle: (ListChoice) -> Unit,
    onNewOpenChange: (Boolean) -> Unit,
    onNewNameChange: (String) -> Unit,
    onNewDescriptionChange: (String) -> Unit,
    onNewKeptChange: (Kept) -> Unit,
    onCreate: () -> Unit,
    onClose: () -> Unit,
    snackbarHostState: SnackbarHostState? = null,
) {
    // Cancel and back put the focus on the New collection row that takes the form's place, so TalkBack
    // stays where the user was instead of starting again at the top of the page.
    var focusNewRow by remember { mutableStateOf(false) }
    val closeForm = {
        focusNewRow = true
        onNewOpenChange(false)
    }
    // Back closes an opened form before it closes the page.
    SystemBack(enabled = state.newFormClosable, onBack = closeForm)
    // Each tick is sent at once, so there is nothing to confirm: Close (the X) only, and Undo in a snackbar.
    WritePage(title = "Add to collection", place = state.placeName, onClose = onClose, snackbarHostState = snackbarHostState) {
        // With none, the bar stands in the "no collections" line's place at its height while they are
        // read, so the form under it does not move up and back down as the read starts and ends.
        if (state.loading && state.lists.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.stale) {
            Text(
                "Your collections could not be read now; these are as they were last time.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.lists.isEmpty()) NoCollectionsLine(state.loading)
        if (state.newFormShown) {
            // Starting on the form opens it: tapping into a field (before a letter is typed), typing or
            // picking where it goes. One shown because the user had none then stays, Cancel and all, when
            // the read finds collections (made on another device), so the field, what they typed and the
            // keyboard do not vanish under their fingers, also when they clear the text to start again.
            val started = { if (!state.newOpen) onNewOpenChange(true) }
            NewCollectionForm(
                state,
                onStarted = started,
                onNewNameChange = {
                    started()
                    onNewNameChange(it)
                },
                onNewDescriptionChange = {
                    started()
                    onNewDescriptionChange(it)
                },
                onNewKeptChange = {
                    started()
                    onNewKeptChange(it)
                },
                onCreate = onCreate,
                onCancel = closeForm,
            )
        }
        if (state.lists.isNotEmpty()) {
            WriteSection("Your collections") {
                Column {
                    if (!state.newFormShown) {
                        NewCollectionRow(
                            takeFocus = focusNewRow,
                            onFocusTaken = { focusNewRow = false },
                            onOpen = { onNewOpenChange(true) },
                        )
                    }
                    state.lists.forEach { choice -> ListRow(choice, onToggle) }
                }
            }
        }
        Text(
            "A collection holds up to ${OwnList.MAX_LIST_ITEMS} items. Each tick is sent at once.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** "You have no collections yet.", or the bar in its place (and at its height) while they are read. */
@Composable
private fun NoCollectionsLine(loading: Boolean) {
    Box(contentAlignment = Alignment.CenterStart) {
        Text(
            "You have no collections yet.",
            style = MaterialTheme.typography.bodyMedium,
            // Kept for its height only while they are read: not seen, not read out.
            modifier = if (loading) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier,
        )
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewCollectionForm(
    state: ListPageState,
    /** A field took the focus: the user started on the form. */
    onStarted: () -> Unit,
    onNewNameChange: (String) -> Unit,
    onNewDescriptionChange: (String) -> Unit,
    onNewKeptChange: (Kept) -> Unit,
    onCreate: () -> Unit,
    onCancel: () -> Unit,
) {
    val title = remember { FocusRequester() }
    // Opened by the user: the title is what they type first. Not when the form is simply there because
    // there are no collections, so the keyboard does not cover the page as it opens; not when it opens
    // because they started on it (a field took the focus, they typed, they picked where it goes); and
    // once only, so a turn of the phone does not pull the cursor back from the description.
    var focused by rememberSaveable { mutableStateOf(false) }
    // Any focus counts, also a keyboard's Tab passing through the fields on its way down the page: the
    // form then stays among collections the read finds, closed with Cancel, which costs less than a
    // field vanishing under a finger.
    val fieldFocused = { focus: FocusState ->
        if (focus.isFocused) {
            // Set first: the form this opens then does not pull the cursor into the title.
            focused = true
            onStarted()
        }
    }
    val keptPicked = { kept: Kept ->
        // As for a field: a pick that opens the form does not bring the keyboard up over the choices.
        focused = true
        onNewKeptChange(kept)
    }
    LaunchedEffect(state.newOpen) {
        if (state.newOpen && !focused) {
            title.requestFocus()
            focused = true
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        NoteWithAction(
            note = { WriteSectionTitle("New collection") },
            action =
                if (state.newFormClosable) {
                    { TextButton(onClick = onCancel) { Text("Cancel") } }
                } else {
                    null
                },
            modifier = Modifier.fillMaxWidth(),
        )
        CollectionFormFields(
            name = state.newName,
            description = state.newDescription,
            kept = state.newKept,
            keptChoices = state.keptChoices,
            onNameChange = onNewNameChange,
            onDescriptionChange = onNewDescriptionChange,
            onKeptChange = keptPicked,
            titleFocusRequester = title,
            onFieldFocusChanged = fieldFocused,
        )
        // Where the list goes, once more beside the button that sends it (under it when large text
        // leaves no room beside it).
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onCreate,
                enabled = canCreateCollection(state.newName, state.newDescription),
            ) { Text("Create collection with this place") }
            KeptBadge(state.newKept)
        }
    }
}

@Composable
private fun ListRow(
    choice: ListChoice,
    onToggle: (ListChoice) -> Unit,
) {
    val list = choice.list
    // A full list can still lose the place. Changes to a list not sent yet are sent after it.
    val enabled = choice.holds || !list.full
    val detail =
        when {
            list.full && !choice.holds && list.otherItems > 0 -> "Full: ${list.placesText} and ${list.otherItemsText}"
            list.full && !choice.holds -> "Full: ${list.items.size} of ${OwnList.MAX_LIST_ITEMS} places"
            else -> list.placesText
        }
    ListItem(
        headlineContent = { Text(list.name) },
        supportingContent = {
            KeptLine(list.kept) { Text(detail + if (list.pending) " · not sent yet" else "") }
        },
        leadingContent = { Checkbox(checked = choice.holds, onCheckedChange = null, enabled = enabled) },
        modifier =
            Modifier.toggleable(
                value = choice.holds,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onToggle(choice) },
            ),
    )
}
