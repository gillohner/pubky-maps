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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageBarTitle
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.RadioRow
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import kotlin.math.roundToInt

/** Whether [name] and [description] are valid for creating a collection. */
internal fun canCreateCollection(
    name: String,
    description: String,
): Boolean =
    listName(name) != null &&
        nameLength(name) <= LIST_NAME_MAX &&
        descriptionLength(description) <= LIST_DESCRIPTION_MAX

/**
 * The row that opens the New collection form or page, first among the collections. With [takeFocus]
 * (the form was just closed) it takes the focus as it comes back; [onFocusTaken] then clears that.
 */
@Composable
internal fun NewCollectionRow(
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    onOpen: () -> Unit,
    enabled: Boolean = true,
    summary: String? = null,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(takeFocus) {
        if (takeFocus) {
            focus.requestFocus()
            onFocusTaken()
        }
    }
    val interactions = remember { MutableInteractionSource() }
    val inputModes = LocalInputModeManager.current
    val shown = remember(inputModes) { NoFocusInTouchMode(interactions, inputModes) }
    val actionModifier =
        if (enabled) {
            Modifier
                .focusRequester(focus)
                .focusProperties { canFocus = true }
                .indication(shown, ripple())
                .clickable(interactions, indication = null, role = Role.Button, onClick = onOpen)
        } else {
            Modifier
                .alpha(DISABLED_NEW_COLLECTION_ALPHA)
                .semantics(mergeDescendants = true) { disabled() }
        }
    ListItem(
        headlineContent = { Text("New collection") },
        supportingContent = summary?.let { { Text(it) } },
        leadingContent = {
            // In the checkboxes' column, so the names line up under it.
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                Icon(AppIcons.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        },
        // A clickable takes no focus in touch mode (where Cancel/Close was tapped), so the row says it
        // can: still one focus target, so a keyboard stops on it once. Its ripple draws the focus only
        // for a keyboard: after a tap a grey row would look like a press that stuck.
        modifier = actionModifier,
    )
}

private const val DISABLED_NEW_COLLECTION_ALPHA = 0.38f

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

/**
 * Material 3 reserves 8 dp above an [OutlinedTextField]'s top border, centered on its floating
 * label. At large fonts or narrow widths where the floating label grows or wraps, half of its
 * height reaches above the composable's top bounds and collides with a counter or heading above it.
 * Measuring the label at its notch width adds only the overflow above 8 dp (0 dp at 1x).
 */
@Composable
private fun Modifier.floatingLabelClearance(label: String): Modifier {
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.bodySmall
    return layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val availableWidth = (placeable.width - 32.dp.roundToPx()).coerceAtLeast(1)
        val labelHeight =
            measurer
                .measure(
                    text = label,
                    style = labelStyle,
                    constraints = Constraints(maxWidth = availableWidth),
                ).size.height
        val extraTop = (labelHeight / 2f - 8.dp.toPx()).roundToInt().coerceAtLeast(0)
        layout(placeable.width, constraints.constrainHeight(placeable.height + extraTop)) {
            placeable.placeRelative(0, extraTop)
        }
    }
}

/**
 * Title and optional description fields shared across [CollectionFormFields] ([ListPage],
 * [NewCollectionPage]) and [EditCollectionPage].
 */
@Composable
internal fun CollectionTextFields(
    name: String,
    description: String,
    onNameChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    titleFocusRequester: FocusRequester? = null,
    onFieldFocusChanged: ((FocusState) -> Unit)? = null,
) {
    // Counted and checked as the spec reads the name that is sent: a blank one (also one of only the
    // spec's whitespace, such as U+0085) cannot be created, and an emoji counts once.
    val nameChars = nameLength(name)
    OutlinedTextField(
        value = name,
        onValueChange = onNameChange,
        label = { Text("Title") },
        singleLine = true,
        isError = nameChars > LIST_NAME_MAX,
        supportingText = { Text(countText(nameChars, LIST_NAME_MAX)) },
        modifier =
            Modifier
                .fillMaxWidth()
                .floatingLabelClearance("Title")
                .let { if (titleFocusRequester != null) it.focusRequester(titleFocusRequester) else it }
                .let { if (onFieldFocusChanged != null) it.onFocusChanged(onFieldFocusChanged) else it },
    )
    // Title and Description, as pubky.app's New Collection asks; the description shows under the
    // collection's name on the Bookmarks and You pages and on pubky.app's collection cards.
    val descriptionChars = descriptionLength(description)
    OutlinedTextField(
        value = description,
        onValueChange = onDescriptionChange,
        label = { Text("Description (optional)") },
        minLines = 2,
        maxLines = 4,
        isError = descriptionChars > LIST_DESCRIPTION_MAX,
        supportingText = { Text(countText(descriptionChars, LIST_DESCRIPTION_MAX)) },
        modifier =
            Modifier
                .fillMaxWidth()
                .floatingLabelClearance("Description (optional)")
                .let { if (onFieldFocusChanged != null) it.onFocusChanged(onFieldFocusChanged) else it },
    )
}

/**
 * Title, optional description and storage choices shared between [ListPage]'s inline form and
 * [NewCollectionPage].
 */
@Composable
internal fun CollectionFormFields(
    name: String,
    description: String,
    kept: Kept,
    keptChoices: List<Kept>,
    onNameChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onKeptChange: (Kept) -> Unit,
    titleFocusRequester: FocusRequester? = null,
    onFieldFocusChanged: ((FocusState) -> Unit)? = null,
) {
    CollectionTextFields(
        name = name,
        description = description,
        onNameChange = onNameChange,
        onDescriptionChange = onDescriptionChange,
        titleFocusRequester = titleFocusRequester,
        onFieldFocusChanged = onFieldFocusChanged,
    )
    Column(Modifier.selectableGroup()) {
        keptChoices.forEach { choice ->
            RadioRow(
                selected = choice == kept,
                title = choice.badgeText,
                summary = choice.explanation,
                onSelect = { onKeptChange(choice) },
            )
        }
    }
}

/**
 * Full page to create a new collection (empty or to fill later) from Bookmarks or You, reusing the
 * same title, description and storage choices (with plain sentences) as [ListPage], with room for
 * the keyboard and 200 % fonts.
 */
@Composable
internal fun NewCollectionPage(
    keptChoices: List<Kept>,
    defaultKept: Kept,
    onCreate: (name: String, description: String, kept: Kept) -> Unit,
    onClose: () -> Unit,
    placeCount: Int = 0,
    submitting: Boolean = false,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var chosenKept by rememberSaveable(keptChoices, defaultKept) {
        mutableStateOf(if (defaultKept in keptChoices) defaultKept else keptChoices.firstOrNull() ?: Kept.Phone)
    }
    var focused by rememberSaveable { mutableStateOf(false) }
    val titleFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // Once only, so rotating the phone while typing Description does not pull focus back to Title.
        if (!focused) {
            titleFocus.requestFocus()
            focused = true
        }
    }
    val tooManyPlaces = placeCount > OwnList.MAX_LIST_ITEMS
    SystemBack(onBack = onClose)
    Scaffold(
        topBar = {
            PageBar(
                maxWidth = PageWidth,
                title = { PageBarTitle("New collection", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(AppIcons.Close, contentDescription = "Close")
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
                if (tooManyPlaces) {
                    Text(
                        "A collection can hold at most ${OwnList.MAX_LIST_ITEMS} places ($placeCount selected).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                CollectionFormFields(
                    name = name,
                    description = description,
                    kept = chosenKept,
                    keptChoices = keptChoices,
                    onNameChange = { name = it },
                    onDescriptionChange = { description = it },
                    onKeptChange = { chosenKept = it },
                    titleFocusRequester = titleFocus,
                )
                Button(
                    onClick = { onCreate(name, description, chosenKept) },
                    enabled = !tooManyPlaces && !submitting && canCreateCollection(name, description),
                ) {
                    Text("Create collection")
                }
            }
        }
    }
}
