package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.COLLECTION_DRAG_HANDLE
import to.pubky.maps.write.CollectionRevision
import to.pubky.maps.write.Kept
import to.pubky.maps.write.LIST_DESCRIPTION_MAX
import to.pubky.maps.write.LIST_ITEM_NOTE_MAX
import to.pubky.maps.write.LIST_NAME_MAX
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditCollectionPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val schober = "https://www.openstreetmap.org/node/270803095"
    private val kunsthaus = "https://www.openstreetmap.org/way/123456"
    private val lindenhof = "https://www.openstreetmap.org/node/270803099"

    private val coffee =
        OwnList(
            uri = "pubky://me/pub/social/v1/posts/1",
            kept = Kept.Public,
            name = "Coffee in Zürich",
            items = listOf(schober, kunsthaus, lindenhof),
            description = "Morning spots in the old town",
            notes = mapOf(schober to "Best cortado in Kreis 1"),
        )

    private fun state(
        lists: List<OwnList> = listOf(coffee),
        signedIn: Boolean = true,
    ) = SavedScreenState(
        places = emptyList(),
        lists = lists,
        names =
            mapOf(
                schober to "Conditorei Schober",
                kunsthaus to "Kunsthaus Café",
                lindenhof to "Lindenhof",
            ),
        summaries =
            mapOf(
                schober to "Café · Napfgasse 4, 8001 Zürich",
                kunsthaus to "Café · Heimplatz 1, 8001 Zürich",
                lindenhof to "Park · Altstadt, Zürich",
            ),
        points = mapOf(schober to GeoPoint(47.37171, 8.54513)),
        signedIn = signedIn,
    )

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun editButtonOpensEditPageAndSavesTitleDescriptionReorderAndNotes() {
        var lists by mutableStateOf(listOf(coffee))
        var savedRevision: CollectionRevision? = null
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state(lists),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { list, revision ->
                        savedRevision = revision
                        lists = lists.map { if (it.uri == list.uri) it.withRevision(revision) else it }
                    },
                    initialCollection = coffee.uri,
                )
            }
        }
        compose.onNodeWithText("Best cortado in Kreis 1").assertExists()
        compose.onNodeWithContentDescription("Edit collection").performClick()

        // Save starts disabled until something changes.
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Best cortado in Kreis 1"))
        compose.onNodeWithText("Best cortado in Kreis 1").assertExists()

        // Edit title and description.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Title"))
        val titleField = hasText("Title") and hasSetTextAction()
        compose.onNode(titleField).performTextClearance()
        compose.onNode(titleField).performTextInput("Old town cafés")
        val descField = hasText("Description (optional)") and hasSetTextAction()
        compose.onNode(descField).performTextClearance()
        compose.onNode(descField).performTextInput("Quiet courtyards")

        // Move Kunsthaus Café up via TalkBack custom action.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Kunsthaus Café"))
        val kunsthausNode = compose.onNode(hasText("Kunsthaus Café") and hasClickAction()).fetchSemanticsNode()
        compose.runOnIdle {
            kunsthausNode.config[SemanticsActions.CustomActions].single { it.label == "Move up" }.action()
        }
        compose.waitForIdle()

        // Add a note to Lindenhof via dialog (also check >1000 note guard).
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Lindenhof"))
        compose.onNode(hasText("Lindenhof") and hasClickAction()).performClick()
        val noteField = hasText("Note (optional)") and hasSetTextAction()
        compose.onNode(noteField).performTextInput("a".repeat(LIST_ITEM_NOTE_MAX + 1))
        compose.onNodeWithText("Done").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Clear note").performClick()
        compose.onNode(noteField).performTextInput("Bench under the linden trees")
        compose.onNodeWithText("Done").assertIsEnabled().performClick()

        compose.onNodeWithText("Save").assertIsEnabled().performClick()

        assertNotNull(savedRevision)
        val rev = savedRevision!!
        assertEquals("Old town cafés", rev.name)
        assertEquals(true, rev.setDescription)
        assertEquals("Quiet courtyards", rev.description)
        assertEquals(listOf(kunsthaus, schober, lindenhof), rev.order)
        assertEquals(mapOf(lindenhof to "Bench under the linden trees"), rev.notes)

        // Returns to CollectionPage showing the updated title, description and notes.
        compose.onNodeWithText("Old town cafés").assertExists()
        compose.onNodeWithText("Quiet courtyards").assertExists()
        compose.onNodeWithText("Bench under the linden trees").assertExists()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun dragHandleReordersItemsInEditCollectionPageAndSinglePlaceHasNoHandle() {
        var lists by mutableStateOf(listOf(coffee))
        var savedRevision: CollectionRevision? = null
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state(lists),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { _, revision -> savedRevision = revision },
                    initialCollection = coffee.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Lindenhof"))
        val handles = compose.onAllNodesWithTag(COLLECTION_DRAG_HANDLE, useUnmergedTree = true)
        assertEquals(3, handles.fetchSemanticsNodes().size)
        val h0 = handles[0].getUnclippedBoundsInRoot()
        val h1 = handles[1].getUnclippedBoundsInRoot()
        val dy = with(compose.density) { (h1.bottom - h0.top).toPx() }
        handles[0].performTouchInput { swipe(center, Offset(centerX, centerY + dy), durationMillis = 300) }
        compose.waitForIdle()
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals(listOf(kunsthaus, schober, lindenhof), savedRevision?.order)

        // Single-place collection shows no drag handle.
        lists = listOf(coffee.copy(items = listOf(schober)))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onAllNodesWithTag(COLLECTION_DRAG_HANDLE, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun discardConfirmationProtectsChangesAndDraftSurvivesRestore() {
        val restore = StateRestorationTester(compose)
        restore.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state(),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { _, _ -> },
                    initialCollection = coffee.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        val titleField = hasText("Title") and hasSetTextAction()
        compose.onNode(titleField).performTextClearance()
        compose.onNode(titleField).performTextInput("Edited draft")

        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Edited draft").assertExists()

        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard changes?").assertExists()
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithText("Edit collection").assertExists()

        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithText("Edit collection").assertDoesNotExist()
        compose.onNodeWithText("Coffee in Zürich").assertExists()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun editButtonHiddenWhenSignedOutForHomeserverListOrInRoutePickerMode() {
        var signedIn by mutableStateOf(false)
        var allowEdits by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state(signedIn = signedIn),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = if (allowEdits) { _, _ -> } else null,
                    initialCollection = coffee.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").assertDoesNotExist()

        signedIn = true
        allowEdits = false
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Edit collection").assertDoesNotExist()
        compose.onAllNodesWithText("Best cortado in Kreis 1").assertCountEquals(1)
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun captureEdit(file: String) {
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state = state(),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { _, _ -> },
                    initialCollection = coffee.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/$file.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun editPhoneLight() = captureEdit("write-saved-edit-collection-phone-light")

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun editPhoneDark() = captureEdit("write-saved-edit-collection-phone-dark")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun editTabletLight() = captureEdit("write-saved-edit-collection-tablet-light")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun editTabletDark() = captureEdit("write-saved-edit-collection-tablet-dark")

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi", fontScale = 2f)
    fun editLargeFontPhoneLight() = captureEdit("write-saved-edit-collection-large-font-phone-light")

    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun collectionNotesPhoneLight() {
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state = state(),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onShareFile = {},
                    onRemoveFromList = { _, _, _ -> },
                    onDeleteList = {},
                    onUpdateList = { _, _ -> },
                    initialCollection = coffee.uri,
                )
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/write-saved-collection-notes-phone-light.png")
    }

    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun notePagePhoneLight() {
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state = state(),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { _, _ -> },
                    initialCollection = coffee.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Conditorei Schober"))
        compose.onNode(hasText("Conditorei Schober") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/write-saved-collection-note-phone-light.png")
    }

    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi", fontScale = 2f)
    fun notePageLargeFontPhoneLight() {
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state = state(),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { _, _ -> },
                    initialCollection = coffee.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Conditorei Schober"))
        compose.onNode(hasText("Conditorei Schober") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/write-saved-collection-note-large-font-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun backgroundRefreshDoesNotTriggerFakeEditsOrDiscardDialog() {
        var lists by mutableStateOf(listOf(coffee))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state(lists),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { _, _ -> },
                    initialCollection = coffee.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNodeWithText("Save").assertIsNotEnabled()

        // Simulate a background refresh adding a place from another device.
        lists = listOf(coffee.copy(items = coffee.items + "https://www.openstreetmap.org/node/999"))
        compose.waitForIdle()

        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard changes?").assertDoesNotExist()
        compose.onNodeWithText("Coffee in Zürich").assertExists()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun titleOver100OrDescriptionOver500DisablesSaveAndSystemBackLeavesNotePage() {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state(),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { _, _ -> },
                    initialCollection = coffee.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        val titleField = hasText("Title") and hasSetTextAction()
        compose.onNode(titleField).performTextClearance()
        compose.onNode(titleField).performTextInput("a".repeat(LIST_NAME_MAX + 1))
        compose.onNodeWithText("Save").assertIsNotEnabled()

        compose.onNode(titleField).performTextClearance()
        compose.onNode(titleField).performTextInput("Valid title")
        compose.onNodeWithText("Save").assertIsEnabled()

        val descField = hasText("Description (optional)") and hasSetTextAction()
        compose.onNode(descField).performTextClearance()
        compose.onNode(descField).performTextInput("b".repeat(LIST_DESCRIPTION_MAX + 1))
        compose.onNodeWithText("Save").assertIsNotEnabled()

        // System Back from EditPlaceNotePage returns to EditCollectionPage with draft kept.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Conditorei Schober"))
        compose.onNode(hasText("Conditorei Schober") and hasClickAction()).performClick()
        compose.onNodeWithText("Place note").assertExists()
        Espresso.pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("Edit collection").assertExists()
        compose.onNodeWithText("Valid title").assertExists()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun duplicatePlaceUrisSyncNotesAcrossBothRows() {
        val dup = coffee.copy(items = listOf(schober, kunsthaus, schober), notes = emptyMap())
        var savedRevision: CollectionRevision? = null
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state(listOf(dup)),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { _, revision -> savedRevision = revision },
                    initialCollection = dup.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Conditorei Schober"))
        compose.onAllNodes(hasText("Conditorei Schober") and hasClickAction())[0].performClick()
        compose.onNode(hasText("Note (optional)") and hasSetTextAction()).performTextInput("Synced note")
        compose.onNodeWithText("Done").performClick()

        compose.onAllNodesWithText("Synced note").assertCountEquals(2)
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals(mapOf(schober to "Synced note"), savedRevision?.notes)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun placeRemovedOnAnotherDeviceKeepsItsNameAndTrailingWhitespaceKeepsSaveDisabled() {
        val phoneList =
            OwnList(
                uri = "phone:edit-names",
                kept = Kept.Phone,
                name = "Coffee in Zürich ",
                items = listOf(schober, kunsthaus),
                names = mapOf(schober to "Conditorei Schober", kunsthaus to "Kunsthaus Café"),
                description = "Morning spots ",
                notes = mapOf(schober to "Cortado "),
            )
        var lists by mutableStateOf(listOf(phoneList))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state =
                        SavedScreenState(
                            places = emptyList(),
                            lists = lists,
                            signedIn = false,
                        ),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { _, _ -> },
                    initialCollection = phoneList.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()

        // Trailing spaces in title/description/notes do not enable Save before any edit.
        compose.onNodeWithText("Save").assertIsNotEnabled()

        // Removing Kunsthaus Café on another device keeps its name visible in the editor.
        lists =
            listOf(
                phoneList.copy(
                    items = listOf(schober),
                    names = mapOf(schober to "Conditorei Schober"),
                ),
            )
        compose.waitForIdle()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Kunsthaus Café"))
        compose.onNodeWithText("Kunsthaus Café").assertExists()

        // Close leaves cleanly without a Discard dialog.
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard changes?").assertDoesNotExist()
    }
}
