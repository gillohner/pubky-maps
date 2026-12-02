package to.pubky.maps.write

import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.SystemBack

/** The spec's limit for a list's name. */
const val LIST_NAME_MAX = 100

/** The spec's limit for a list's description (`collection_description_max_length`). */
const val LIST_DESCRIPTION_MAX = 500

/**
 * A description's length as the spec counts it: characters (code points, so an emoji is one) of the
 * text that is sent, trimmed.
 */
internal fun descriptionLength(description: String): Int = codePointCount(listDescription(description).orEmpty())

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
            listSaver(
                save = { listOf(it.open, it.name, it.description) },
                restore = { NewCollectionDraft(it[0] as Boolean, it[1] as String, it[2] as String) },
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

/**
 * The row that opens the New collection form, first among the collections. With [takeFocus] (the form
 * was just closed) it takes the focus as it comes back; [onFocusTaken] then clears that.
 */
@Composable
private fun NewCollectionRow(
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    onOpen: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (takeFocus) {
            focus.requestFocus()
            onFocusTaken()
        }
    }
    val interactions = remember { MutableInteractionSource() }
    val inputModes = LocalInputModeManager.current
    val shown = remember(inputModes) { NoFocusInTouchMode(interactions, inputModes) }
    ListItem(
        headlineContent = { Text("New collection") },
        leadingContent = {
            // In the checkboxes' column, so the names line up under it.
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                Icon(AppIcons.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        },
        // A clickable takes no focus in touch mode (where Cancel was tapped), so the row says it can:
        // still one focus target, so a keyboard stops on it once. Its ripple draws the focus only for a
        // keyboard: after a tap a grey row would look like a press that stuck.
        modifier =
            Modifier
                .focusRequester(focus)
                .focusProperties { canFocus = true }
                .indication(shown, ripple())
                .clickable(interactions, indication = null, role = Role.Button, onClick = onOpen),
    )
}

/**
 * [source]'s interactions without focus while the phone is in touch mode, for an indication: the
 * focus is still there for TalkBack, it is only not drawn. Like Android's own focus highlight, it shows
 * when a key turns the phone to keyboard mode and goes when a touch turns it back.
 */
private class NoFocusInTouchMode(
    private val source: InteractionSource,
    private val inputModes: InputModeManager,
) : InteractionSource {
    override val interactions: Flow<Interaction> =
        channelFlow {
            // Both coroutines run in the collector's (the ripple's, main-thread) scope, one at a time.
            var focused: FocusInteraction.Focus? = null
            var drawn: FocusInteraction.Focus? = null

            suspend fun draw() {
                val wanted = focused.takeIf { inputModes.inputMode != InputMode.Touch }
                if (wanted == drawn) return
                val before = drawn
                // Set before the sends, which may suspend: the other coroutine then sees what is drawn.
                drawn = wanted
                before?.let { send(FocusInteraction.Unfocus(it)) }
                wanted?.let { send(it) }
            }
            launch { snapshotFlow { inputModes.inputMode }.collect { draw() } }
            source.interactions.collect { interaction ->
                when (interaction) {
                    is FocusInteraction.Focus -> focused = interaction
                    is FocusInteraction.Unfocus -> if (interaction.focus == focused) focused = null
                    else -> send(interaction)
                }
                draw()
            }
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "New collection",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (state.newFormClosable) TextButton(onClick = onCancel) { Text("Cancel") }
        }
        // Counted and checked as the spec reads the name that is sent: a blank one (also one of only the
        // spec's whitespace, such as U+0085) cannot be created, and an emoji counts once.
        val nameChars = nameLength(state.newName)
        OutlinedTextField(
            value = state.newName,
            onValueChange = onNewNameChange,
            label = { Text("Title") },
            singleLine = true,
            isError = nameChars > LIST_NAME_MAX,
            supportingText = { Text(countText(nameChars, LIST_NAME_MAX)) },
            modifier = Modifier.fillMaxWidth().focusRequester(title).onFocusChanged(fieldFocused),
        )
        // Title and Description, as pubky.app's New Collection asks; the description shows under the
        // collection's name on the Bookmarks page and on pubky.app's collection cards.
        val descriptionChars = descriptionLength(state.newDescription)
        OutlinedTextField(
            value = state.newDescription,
            onValueChange = onNewDescriptionChange,
            label = { Text("Description (optional)") },
            minLines = 2,
            maxLines = 4,
            isError = descriptionChars > LIST_DESCRIPTION_MAX,
            supportingText = { Text(countText(descriptionChars, LIST_DESCRIPTION_MAX)) },
            modifier = Modifier.fillMaxWidth().onFocusChanged(fieldFocused),
        )
        Column(Modifier.selectableGroup()) {
            state.keptChoices.forEach { kept ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = kept == state.newKept, onClick = { keptPicked(kept) }, role = Role.RadioButton)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = kept == state.newKept, onClick = null)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(kept.badgeText, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            kept.explanation,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        // Where the list goes, once more beside the button that sends it (under it when large text
        // leaves no room beside it).
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onCreate,
                enabled =
                    listName(state.newName) != null &&
                        nameChars <= LIST_NAME_MAX &&
                        descriptionChars <= LIST_DESCRIPTION_MAX,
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
    val count = list.items.size
    val detail =
        when {
            list.full && !choice.holds && list.otherItems > 0 -> "Full: $count places and ${list.otherItemsText}"
            list.full && !choice.holds -> "Full: $count of ${OwnList.MAX_LIST_ITEMS} places"
            count == 1 -> "1 place"
            else -> "$count places"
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
