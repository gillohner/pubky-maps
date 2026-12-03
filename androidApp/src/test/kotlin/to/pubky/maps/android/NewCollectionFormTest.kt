package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.LIST_NAME_MAX
import to.pubky.maps.write.ListChoice
import to.pubky.maps.write.ListPage
import to.pubky.maps.write.ListPageState
import to.pubky.maps.write.OwnList

/**
 * Add to collection lists the collections first, under a "New collection" row that opens the form for
 * a new one (Google Maps' "New list", pubky.app's New Collection card); the form shows at once only
 * when there is no collection to tick. Cancel and the system back close an opened form.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class NewCollectionFormTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val walks = ListChoice(OwnList("phone:1", Kept.Phone, "Sunday walks", emptyList()), holds = false)
    private val coffee = ListChoice(OwnList("phone:2", Kept.Phone, "Coffee", listOf("geo:1,2")), holds = true)

    private val title = hasText("Title") and hasSetTextAction()
    private val create = hasText("Create collection with this place") and hasClickAction()

    private fun show(
        initial: ListPageState,
        onClose: () -> Unit = {},
    ): () -> ListPageState {
        var state by mutableStateOf(initial)
        compose.setContent {
            CompositionLocalProvider(LocalInputModeManager provides TouchMode) {
                PubkyMapsTheme(darkTheme = false) {
                    ListPage(
                        state = state,
                        onToggle = {},
                        onNewOpenChange = { state = state.copy(newOpen = it) },
                        onNewNameChange = { state = state.copy(newName = it) },
                        onNewDescriptionChange = { state = state.copy(newDescription = it) },
                        onNewKeptChange = {},
                        onCreate = {},
                        onClose = onClose,
                    )
                }
            }
        }
        return { state }
    }

    @Test
    fun withCollectionsTheFormWaitsBehindTheNewCollectionRowAboveThem() {
        val state = show(ListPageState(placeName = "Conditorei Schober", lists = listOf(walks, coffee)))
        compose.onAllNodes(title).assertCountEquals(0)
        compose.onAllNodes(create).assertCountEquals(0)
        val row = compose.onNode(hasText("New collection") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val first = compose.onNodeWithText("Sunday walks").fetchSemanticsNode().boundsInRoot
        assertTrue("New collection ($row) is not above the first collection ($first)", row.bottom <= first.top)

        compose.onNode(hasText("New collection") and hasClickAction()).performClick()
        assertTrue(state().newOpen)
        compose.onNode(title).assertIsFocused()
        compose.onNode(create).assertExists()
        // The row gave way to the form; the collections stay under it to tick.
        compose.onAllNodes(hasText("New collection") and hasClickAction()).assertCountEquals(0)
        compose.onNodeWithText("Sunday walks").assertExists()
        compose.onNodeWithText("Coffee").assertExists()
    }

    @Test
    fun aTitleOfOnlyTheSpecsWhitespaceCannotBeCreated() {
        show(ListPageState(placeName = "Conditorei Schober", lists = emptyList()))
        compose.onNode(title).performTextInput("\u0085\u3000")
        compose.onNode(create).assertIsNotEnabled()
        compose.onNodeWithText("0\u00A0/\u00A0$LIST_NAME_MAX").assertExists()
        compose.onNode(title).performTextInput("Coffee")
        compose.onNode(create).assertIsEnabled()
        compose.onNodeWithText("6\u00A0/\u00A0$LIST_NAME_MAX").assertExists()
    }

    @Test
    fun aTitleIsCountedInTheSpecsCharactersSoEmojiCountOnce() {
        show(ListPageState(placeName = "Conditorei Schober", lists = emptyList()))
        compose.onNode(title).performTextInput("🍰".repeat(LIST_NAME_MAX))
        compose.onNodeWithText("$LIST_NAME_MAX\u00A0/\u00A0$LIST_NAME_MAX").assertExists()
        compose.onNode(create).assertIsEnabled()
        compose.onNode(title).performTextInput("🍰")
        compose.onNodeWithText("${LIST_NAME_MAX + 1}\u00A0/\u00A0$LIST_NAME_MAX").assertExists()
        compose.onNode(create).assertIsNotEnabled()
    }

    @Test
    fun cancelClosesTheOpenedForm() {
        val state = show(ListPageState(placeName = "Conditorei Schober", lists = listOf(walks), newOpen = true))
        compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
        assertEquals(false, state().newOpen)
        compose.onAllNodes(title).assertCountEquals(0)
        compose.onNode(hasText("New collection") and hasClickAction()).assertExists()
    }

    @Test
    fun systemBackClosesTheOpenedFormBeforeThePage() {
        var closed = 0
        val state = show(ListPageState(placeName = "Conditorei Schober", lists = listOf(walks), newOpen = true), onClose = { closed++ })
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(false, state().newOpen)
        assertEquals(0, closed)
        assertFalse("the back meant for the form left the page", compose.activity.isFinishing)
    }

    @Test
    fun withNoCollectionTheFormIsOpenAtOnceWithoutCancelOrFocus() {
        show(ListPageState(placeName = "Conditorei Schober", lists = emptyList()))
        compose.onNodeWithText("You have no collections yet.").assertExists()
        compose.onNode(title).assertExists()
        compose.onNode(create).assertExists()
        compose.onAllNodesWithText("Cancel").assertCountEquals(0)
        compose.onAllNodes(hasText("New collection") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodesWithText("Your collections").assertCountEquals(0)
        // The keyboard does not come up over a page the user has not typed on yet.
        compose.onNode(title).assertIsNotFocused()
    }

    @Test
    fun withNoneTheFormStaysWhileTheyAreReadSoThePageDoesNotJump() {
        var state by mutableStateOf(ListPageState(placeName = "Conditorei Schober", lists = emptyList()))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                ListPage(state, {}, {}, {}, {}, {}, {}, {})
            }
        }
        val before = compose.onNode(create).fetchSemanticsNode().boundsInRoot
        // The page's read starts a moment after it opens and finds none.
        state = state.copy(loading = true)
        compose.onNode(title).assertExists()
        compose.onAllNodes(hasText("New collection") and hasClickAction()).assertCountEquals(0)
        // The bar takes the line's place, and its height: the form does not move up and back down.
        compose.onAllNodes(hasText("You have no collections yet.")).assertCountEquals(0)
        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertExists()
        assertEquals(before, compose.onNode(create).fetchSemanticsNode().boundsInRoot)
        state = state.copy(loading = false)
        compose.onNodeWithText("You have no collections yet.").assertExists()
        assertEquals(before, compose.onNode(create).fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun whatIsTypedStaysWhenTheFirstReadFindsCollections() {
        var state by mutableStateOf(ListPageState(placeName = "Conditorei Schober", lists = emptyList(), loading = true))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                ListPage(
                    state = state,
                    onToggle = {},
                    onNewOpenChange = { state = state.copy(newOpen = it, newName = if (it) state.newName else "") },
                    onNewNameChange = { state = state.copy(newName = it) },
                    onNewDescriptionChange = {},
                    onNewKeptChange = {},
                    onCreate = {},
                    onClose = {},
                )
            }
        }
        // The user starts on the form that is there because they have none yet...
        compose.onNode(title).performClick()
        compose.onNode(title).performTextInput("Cake")
        // ...and the read then finds collections made on another device.
        state = state.copy(lists = listOf(walks, coffee), loading = false)
        compose.onNode(title).assertTextContains("Cake")
        compose.onNode(title).assertIsFocused()
        compose.onNode(create).assertExists()
        compose.onAllNodes(hasText("New collection") and hasClickAction()).assertCountEquals(0)
        compose.onNodeWithText("Sunday walks").assertExists()
        // Clearing it to start again keeps the form too.
        compose.onNode(title).performTextClearance()
        compose.onNode(title).assertIsFocused()
        compose.onNode(create).assertExists()
        // It is now a form among collections, so it can be closed like an opened one.
        compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
        compose.onAllNodes(title).assertCountEquals(0)
        compose.onNode(hasText("New collection") and hasClickAction()).assertExists()
    }

    @Test
    fun tappingIntoTheTitleBeforeTypingKeepsTheFormWhenTheFirstReadFindsCollections() {
        var state by mutableStateOf(ListPageState(placeName = "Conditorei Schober", lists = emptyList(), loading = true))
        compose.setContent {
            CompositionLocalProvider(LocalInputModeManager provides TouchMode) {
                PubkyMapsTheme(darkTheme = false) {
                    ListPage(
                        state = state,
                        onToggle = {},
                        onNewOpenChange = { state = state.copy(newOpen = it) },
                        onNewNameChange = {},
                        onNewDescriptionChange = {},
                        onNewKeptChange = {},
                        onCreate = {},
                        onClose = {},
                    )
                }
            }
        }
        // The user taps into the title (the keyboard comes up) and has not typed a letter yet when the
        // read finds collections made on another device: the field and the keyboard stay.
        compose.onNode(title).assertIsNotFocused()
        compose.onNode(title).performClick()
        state = state.copy(lists = listOf(walks, coffee), loading = false)
        compose.onNode(title).assertIsFocused()
        compose.onAllNodes(hasText("New collection") and hasClickAction()).assertCountEquals(0)
        compose.onNodeWithText("Sunday walks").assertExists()
        // A form among collections can be closed like an opened one.
        compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
        compose.onAllNodes(title).assertCountEquals(0)
    }

    @Test
    fun tappingIntoTheDescriptionBeforeTypingKeepsTheFormAndTheCursorThere() {
        var state by mutableStateOf(ListPageState(placeName = "Conditorei Schober", lists = emptyList(), loading = true))
        compose.setContent {
            CompositionLocalProvider(LocalInputModeManager provides TouchMode) {
                PubkyMapsTheme(darkTheme = false) {
                    ListPage(state, {}, { state = state.copy(newOpen = it) }, {}, {}, {}, {}, {})
                }
            }
        }
        val description = hasText("Description (optional)") and hasSetTextAction()
        compose.onNode(description).performClick()
        state = state.copy(lists = listOf(walks), loading = false)
        compose.onNode(description).assertIsFocused()
        compose.onNode(title).assertIsNotFocused()
    }

    @Test
    fun pickingWhereItGoesKeepsTheFormWhenTheFirstReadFindsCollections() {
        var state by mutableStateOf(ListPageState(placeName = "Conditorei Schober", lists = emptyList(), loading = true))
        compose.setContent {
            CompositionLocalProvider(LocalInputModeManager provides TouchMode) {
                PubkyMapsTheme(darkTheme = false) {
                    ListPage(
                        state = state,
                        onToggle = {},
                        onNewOpenChange = { state = state.copy(newOpen = it) },
                        onNewNameChange = {},
                        onNewDescriptionChange = {},
                        onNewKeptChange = { state = state.copy(newKept = it) },
                        onCreate = {},
                        onClose = {},
                    )
                }
            }
        }
        compose.onNode(hasText("Public") and hasClickAction()).performClick()
        // The pick opened the form without bringing the keyboard up over the choices.
        assertTrue(state.newOpen)
        compose.onNode(title).assertIsNotFocused()
        state = state.copy(lists = listOf(walks), loading = false)
        compose.onNode(title).assertExists()
        compose.onNode(hasText("Cancel") and hasClickAction()).assertExists()
        compose.onNode(hasText("Public") and hasClickAction()).assertIsSelected()
    }

    @Test
    fun typingInTheDescriptionFirstLeavesTheCursorThere() {
        val state = show(ListPageState(placeName = "Conditorei Schober", lists = emptyList()))
        val description = hasText("Description (optional)") and hasSetTextAction()
        compose.onNode(description).performClick()
        compose.onNode(description).performTextInput("Worth the walk")
        // Typing opened the form; that does not pull the cursor up into the title.
        assertTrue(state().newOpen)
        compose.onNode(description).assertIsFocused()
        compose.onNode(title).assertIsNotFocused()
    }

    @Test
    fun cancelGivesFocusBackToTheNewCollectionRow() {
        show(ListPageState(placeName = "Conditorei Schober", lists = listOf(walks), newOpen = true))
        compose.onNode(title).assertIsFocused()
        // Cancel tapped with a finger: the phone is in touch mode, where a clickable takes no focus of its own.
        compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
        // TalkBack follows the focus: it stays where the form was, not at the top of the page.
        compose.onNode(hasText("New collection") and hasClickAction()).assertIsFocused()
    }

    @Test
    fun systemBackGivesFocusBackToTheNewCollectionRow() {
        show(ListPageState(placeName = "Conditorei Schober", lists = listOf(walks), newOpen = true))
        compose.onNode(title).assertIsFocused()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(hasText("New collection") and hasClickAction()).assertIsFocused()
    }

    @Test
    fun theRowTakesNoFocusWhenThePageOpens() {
        show(ListPageState(placeName = "Conditorei Schober", lists = listOf(walks)))
        compose.onNode(hasText("New collection") and hasClickAction()).assertIsNotFocused()
    }

    @Test
    fun theTitleTakesFocusOnceSoATurnOfThePhoneLeavesTheCursorWhereItIs() {
        val restore = StateRestorationTester(compose)
        var state by mutableStateOf(ListPageState(placeName = "Conditorei Schober", lists = listOf(walks), newOpen = true))
        restore.setContent {
            PubkyMapsTheme(darkTheme = false) {
                ListPage(state, {}, { state = state.copy(newOpen = it) }, {}, {}, {}, {}, {})
            }
        }
        compose.onNode(title).assertIsFocused()
        val description = hasText("Description (optional)") and hasSetTextAction()
        compose.onNode(description).performClick()
        compose.onNode(description).assertIsFocused()
        restore.emulateSavedInstanceStateRestore()
        compose.onNode(title).assertIsNotFocused()
    }
}
