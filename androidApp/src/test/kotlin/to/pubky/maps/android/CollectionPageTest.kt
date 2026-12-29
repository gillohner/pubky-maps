package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.AccountTake
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.write.WriteMessage
import to.pubky.maps.write.explanation

/**
 * A collection on the Bookmarks page opens as its own page, as Google Maps, CoMaps and OsmAnd open a
 * list: its name in the top bar, its places without the bookmarks or other collections; the back arrow and the
 * system back return to the Bookmarks page, and the next system back leaves it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class CollectionPageTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val schober = "https://www.openstreetmap.org/node/270803095"
    private val lindenhof = "https://www.openstreetmap.org/way/4"
    private val coffee =
        OwnList("phone:1", Kept.Phone, "Coffee in Zürich", listOf(schober), description = "Where to sit with a book")
    private val walks = OwnList("phone:2", Kept.Phone, "Sunday walks", emptyList())

    private val museums =
        OwnList(
            "pubky://8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo/pub/pubky.app/posts/L1",
            Kept.Public,
            "Museums",
            listOf(schober),
        )

    private fun state(
        lists: List<OwnList> = listOf(coffee, walks),
        listsKnown: Boolean = true,
        take: AccountTake? = AccountTake(run = 1, number = 1),
    ) = SavedScreenState(
        places = listOf(SavedRow(lindenhof, "Lindenhof", Kept.Private)),
        lists = lists,
        listsKnown = listsKnown,
        take = take,
        names = mapOf(schober to "Conditorei Schober"),
        signedIn = true,
    )

    private fun pressBack() {
        // The page takes back once it has composed with the collection open.
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test
    fun aCollectionOpensAsItsOwnPageAndBackReturnsToTheBookmarks() {
        var backs = 0
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(state(), onOpen = { _, _ -> }, onBack = { backs++ })
            }
        }
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        // Its page: the name once (the top bar, a heading), its place, none of the bookmarks or other collections.
        compose.onAllNodesWithText("Coffee in Zürich").assertCountEquals(1)
        compose.onNode(hasText("Coffee in Zürich") and isHeading()).assertExists()
        compose.onNodeWithText("Where to sit with a book").assertExists()
        compose.onNodeWithText("Conditorei Schober").assertExists()
        compose.onAllNodesWithText("Lindenhof").assertCountEquals(0)
        compose.onAllNodesWithText("Sunday walks").assertCountEquals(0)
        compose.onAllNodesWithText("Your collections").assertCountEquals(0)

        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Bookmarks").assertExists()
        compose.onNodeWithText("Bookmarked places").assertExists()
        assertEquals("the arrow on a collection's page goes back to Bookmarks, not out of it", 0, backs)

        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        pressBack()
        compose.onNodeWithText("Bookmarked places").assertExists()
        assertFalse(compose.activity.isFinishing)

        // On the Bookmarks page, back is no longer the page's: it goes on to the app.
        pressBack()
        assertTrue(compose.activity.isFinishing)
    }

    @Test
    fun aCollectionWithoutPlacesSaysHowToAddOne() {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(state(), onOpen = { _, _ -> }, onBack = {})
            }
        }
        compose.onNodeWithText("Sunday walks").performClick()
        compose.onNodeWithText("0 places").assertExists()
        compose.onNodeWithText("No places in it yet. Tap Add to collection on a place's page.").assertExists()
    }

    @Test
    fun aCollectionHoldingALinkTwiceOpens() {
        val twice = coffee.copy(items = listOf(schober, schober))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(state(listOf(twice)), onOpen = { _, _ -> }, onBack = {})
            }
        }
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        compose.onAllNodesWithText("Conditorei Schober").assertCountEquals(2)
    }

    @Test
    fun aCollectionRemovedWhileItsPageIsOpenLeavesItForTheBookmarks() {
        var lists by mutableStateOf(listOf(coffee, walks))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(state(lists), onOpen = { _, _ -> }, onBack = {})
            }
        }
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        compose.onAllNodesWithText("Lindenhof").assertCountEquals(0)

        // Removed on another device; the next read of the homeserver drops it.
        lists = listOf(walks)
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarks").assertExists()
        compose.onNodeWithText("Bookmarked places").assertExists()
        compose.onAllNodesWithText("Coffee in Zürich").assertCountEquals(0)
        compose.onAllNodesWithText("Conditorei Schober").assertCountEquals(0)
        // The page is forgotten: a later read that has the collection again does not open it by itself.
        lists = listOf(coffee, walks)
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").assertExists()
        compose.onAllNodesWithText("Conditorei Schober").assertCountEquals(0)
    }

    @Test
    fun theOnlyCollectionRemovedWhileItsPageIsOpenDoesNotOpenAgainByItself() {
        var lists by mutableStateOf(listOf(coffee))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(state(lists), onOpen = { _, _ -> }, onBack = {})
            }
        }
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        compose.onNodeWithText("Conditorei Schober").assertExists()

        // Removed on another device (the next read drops it), or signed out with the page in the back stack: none left.
        lists = emptyList()
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").assertExists()
        compose.onNodeWithText("Collections you make show here. Tap Add to collection on a place's page.").assertExists()
        // Made again, or signed in again: the Bookmarks page stays.
        lists = listOf(coffee)
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").assertExists()
        compose.onAllNodesWithText("Conditorei Schober").assertCountEquals(0)
    }

    @Test
    fun signedOutReadOnlyAndEmptyCollectionFollowListsStorageChoice() {
        var listsOnPhone by mutableStateOf(false)
        var shown by mutableStateOf(emptyList<OwnList>())
        val phoneEmpty = OwnList("phone:empty", Kept.Phone, "Empty walk", emptyList())
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    SavedScreenState(
                        places = emptyList(),
                        lists = shown,
                        signedIn = false,
                        keptChoices = listOf(Kept.Phone),
                        listsOnPhone = listsOnPhone,
                    ),
                    onOpen = { _, _ -> },
                    onBack = {},
                )
            }
        }
        compose
            .onNodeWithText(
                "Collections are kept on your homeserver. Choose Phone only in Settings → What is stored online to keep them on this phone.",
            ).assertExists()
        compose.onAllNodesWithText("Tap Add to collection on a place's page", substring = true).assertCountEquals(0)

        compose.runOnUiThread { listsOnPhone = true }
        compose.waitForIdle()
        compose.onNodeWithText("Collections you make show here. Tap Add to collection on a place's page.").assertExists()

        compose.runOnUiThread {
            listsOnPhone = false
            shown = listOf(phoneEmpty)
        }
        compose.waitForIdle()
        compose.onNodeWithText("Empty walk").performClick()
        compose
            .onNodeWithText(
                "No places in it yet. Sign in to add places from a place's page, or choose Phone only in Settings → What is stored online.",
            ).assertExists()
        compose.onAllNodesWithText("Tap Add to collection on a place's page", substring = true).assertCountEquals(0)

        compose.runOnUiThread { listsOnPhone = true }
        compose.waitForIdle()
        compose.onNodeWithText("No places in it yet. Tap Add to collection on a place's page.").assertExists()
    }

    @Test
    fun aRestoredScreenOpensTheAccountsCollectionAgainOnceItIsRead() {
        val restore = StateRestorationTester(compose)
        var shown by mutableStateOf(state(listOf(walks, museums)))
        restore.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(shown, onOpen = { _, _ -> }, onBack = {})
            }
        }
        compose.onNode(hasText("Museums") and hasClickAction()).performClick()
        compose.onNodeWithText("Conditorei Schober").assertExists()

        // The app comes back after Android stopped it (another run, its account still loading): this
        // phone's own collections come first, the account's (stored, then read from the homeserver) after.
        shown = state(listOf(walks), listsKnown = false, take = null)
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Bookmarked places").assertExists()
        shown = state(listOf(walks), listsKnown = false, take = AccountTake(run = 2, number = 1))
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").assertExists()
        shown = state(listOf(walks, museums), take = AccountTake(run = 2, number = 1))
        compose.waitForIdle()
        compose.onNode(hasText("Museums") and isHeading()).assertExists()
        compose.onNodeWithText("Conditorei Schober").assertExists()
    }

    @Test
    fun aSignOutAndInAgainUnderTheAccountPageForgetsTheOpenCollection() {
        var shown by mutableStateOf(state(listOf(walks, museums)))
        var onScreen by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                // As the app's back stack keeps a page that is not on screen: its saved state only.
                val pages = rememberSaveableStateHolder()
                if (onScreen) {
                    pages.SaveableStateProvider("bookmarks") {
                        SavedScreen(shown, onOpen = { _, _ -> }, onBack = {})
                    }
                }
            }
        }
        compose.onNode(hasText("Museums") and hasClickAction()).performClick()
        compose.onNodeWithText("Conditorei Schober").assertExists()

        // The Account page over the Bookmarks page (Pubky Ring came back): the user signs out and in
        // again with the same account, then goes back, before the account's collections are read again.
        onScreen = false
        compose.waitForIdle()
        shown = state(emptyList(), take = AccountTake(run = 1, number = 2))
        compose.waitForIdle()
        shown = state(listOf(walks), listsKnown = false, take = AccountTake(run = 1, number = 3))
        compose.waitForIdle()
        onScreen = true
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").assertExists()
        // The read brings the collection: the Bookmarks page stays, the collection is not opened by itself.
        shown = state(listOf(walks, museums), take = AccountTake(run = 1, number = 3))
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").assertExists()
        compose.onAllNodesWithText("Conditorei Schober").assertCountEquals(0)
    }

    @Test
    fun aSignOutAndInAgainUnderTheAccountPageForgetsTheOpenCollectionAlsoWhenItsReadCameFirst() {
        var shown by mutableStateOf(state(listOf(walks, museums)))
        var onScreen by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val pages = rememberSaveableStateHolder()
                if (onScreen) {
                    pages.SaveableStateProvider("bookmarks") {
                        SavedScreen(shown, onOpen = { _, _ -> }, onBack = {})
                    }
                }
            }
        }
        compose.onNode(hasText("Museums") and hasClickAction()).performClick()
        compose.onNodeWithText("Conditorei Schober").assertExists()

        // Signed out and in again under the Account page; the account's read finished before Back.
        onScreen = false
        compose.waitForIdle()
        shown = state(emptyList(), take = AccountTake(run = 1, number = 2))
        compose.waitForIdle()
        shown = state(listOf(walks, museums), take = AccountTake(run = 1, number = 3))
        compose.waitForIdle()
        onScreen = true
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").assertExists()
        compose.onAllNodesWithText("Conditorei Schober").assertCountEquals(0)

        // The user opens it again: it stays open for this take.
        compose.onNode(hasText("Museums") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Museums") and isHeading()).assertExists()
        compose.onNodeWithText("Conditorei Schober").assertExists()
    }

    @Test
    fun aCollectionOnThisPhoneStaysOpenAcrossASignOutAndInAgain() {
        var shown by mutableStateOf(state(listOf(coffee, museums)))
        var onScreen by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val pages = rememberSaveableStateHolder()
                if (onScreen) {
                    pages.SaveableStateProvider("bookmarks") {
                        SavedScreen(shown, onOpen = { _, _ -> }, onBack = {})
                    }
                }
            }
        }
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        compose.onNodeWithText("Conditorei Schober").assertExists()

        onScreen = false
        compose.waitForIdle()
        shown = state(listOf(coffee), take = AccountTake(run = 1, number = 2))
        compose.waitForIdle()
        shown = state(listOf(coffee, museums), take = AccountTake(run = 1, number = 3))
        compose.waitForIdle()
        onScreen = true
        compose.waitForIdle()
        compose.onNode(hasText("Coffee in Zürich") and isHeading()).assertExists()
        compose.onNodeWithText("Conditorei Schober").assertExists()
    }

    @Test
    fun aPageInTheBackStackKeepsItsCollectionWhenTheAccountIsTheSameTake() {
        var shown by mutableStateOf(state(listOf(walks, museums)))
        var onScreen by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val pages = rememberSaveableStateHolder()
                if (onScreen) {
                    pages.SaveableStateProvider("bookmarks") {
                        SavedScreen(shown, onOpen = { _, _ -> }, onBack = {})
                    }
                }
            }
        }
        compose.onNode(hasText("Museums") and hasClickAction()).performClick()
        compose.onNodeWithText("Conditorei Schober").assertExists()

        // Away and back without a sign-out (the page's own read on return is still running).
        onScreen = false
        compose.waitForIdle()
        shown = state(listOf(walks), listsKnown = false)
        onScreen = true
        compose.waitForIdle()
        shown = state(listOf(walks, museums))
        compose.waitForIdle()
        compose.onNode(hasText("Museums") and isHeading()).assertExists()
    }

    @Test
    fun backFromACollectionFindsTheBookmarksPageWhereItWas() {
        val many = (1..30).map { OwnList("phone:$it", Kept.Phone, "Collection $it", emptyList()) }
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(state(many + coffee), onOpen = { _, _ -> }, onBack = {})
            }
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Coffee in Zürich") and hasClickAction())
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).assertIsDisplayed()
        compose.onAllNodesWithText("Collection 1").assertCountEquals(0)
    }

    @Test
    fun collectionPageExplainsStorageRemoveShowsUndoAndDeleteAsksFirst() {
        var lists by mutableStateOf(listOf(coffee, museums.copy(otherItems = 2)))
        val messages = MutableSharedFlow<WriteMessage>(extraBufferCapacity = 4)
        var deleted: OwnList? = null
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state(lists),
                    onOpen = { _, _ -> },
                    onBack = {},
                    writeMessages = messages,
                    onRemoveFromList = { place, _, list ->
                        lists = lists.map { if (it.uri == list.uri) it.copy(items = it.items - place) else it }
                        messages.tryEmit(
                            WriteMessage("Removed from “${list.name}”.", "Undo") {
                                lists = lists.map { if (it.uri == list.uri) it.copy(items = it.items + place) else it }
                            },
                        )
                    },
                    onDeleteList = { list ->
                        deleted = list
                        lists = lists.filterNot { it.uri == list.uri }
                    },
                )
            }
        }
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        compose.onNodeWithText(Kept.Phone.explanation).assertExists()

        // Remove place and Undo restores it.
        compose.onNodeWithContentDescription("Remove Conditorei Schober from Coffee in Zürich").performClick()
        compose.onAllNodesWithText("Conditorei Schober").assertCountEquals(0)
        compose.onNodeWithText("Removed from “Coffee in Zürich”.").assertExists()
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("Conditorei Schober").assertExists()

        // Cancel delete keeps collection; confirm deletes it and returns to overview.
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNode(hasText("Museums") and hasClickAction()).performClick()
        compose.onNodeWithText(Kept.Public.explanation).assertExists()
        compose.onNodeWithContentDescription("Delete collection").performClick()
        compose.onNodeWithText("Delete “Museums”?").assertExists()
        compose.onNodeWithText("2 other links from other Pubky apps", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Delete “Museums”?").assertDoesNotExist()
        assertEquals(null, deleted)

        compose.onNodeWithContentDescription("Delete collection").performClick()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(museums.uri, deleted?.uri)
        compose.onNodeWithText("Bookmarked places").assertExists()
        compose.onAllNodesWithText("Museums").assertCountEquals(0)
    }

    @Test
    fun newCollectionRowOpensNewCollectionPageAndCreatesCollection() {
        var created: Triple<String, String, Kept>? = null
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state().copy(keptChoices = listOf(Kept.Phone, Kept.Private, Kept.Public), defaultKept = Kept.Private),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onCreateList = { name, desc, kept -> created = Triple(name, desc, kept) },
                )
            }
        }
        compose.onNodeWithText("New collection").performClick()
        compose.onNodeWithText("Create collection").assertIsNotEnabled()
        compose.onNodeWithText(Kept.Public.explanation).assertExists()
        compose.onNodeWithText(Kept.Private.explanation).assertExists()

        compose.onNodeWithText("Title").performTextInput("Bakeries")
        compose.onNodeWithText("Description (optional)").performTextInput("Croissants")
        compose.onNodeWithText("Public").performClick()
        compose.onNodeWithText("Create collection").assertIsEnabled().performClick()

        assertEquals(Triple("Bakeries", "Croissants", Kept.Public), created)
        compose.onNodeWithText("Create collection").assertDoesNotExist()
    }

    @Test
    fun deleteConfirmationClearsWhenCollectionDisappearsSoItNeverReopensUnprompted() {
        var lists by mutableStateOf(listOf(museums))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state(lists),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onDeleteList = {},
                )
            }
        }
        compose.onNode(hasText("Museums") and hasClickAction()).performClick()
        compose.onNodeWithContentDescription("Delete collection").performClick()
        compose.onNodeWithText("Delete “Museums”?").assertExists()

        lists = emptyList()
        compose.waitForIdle()
        compose.onNodeWithText("Delete “Museums”?").assertDoesNotExist()

        lists = listOf(museums)
        compose.waitForIdle()
        compose.onNode(hasText("Museums") and hasClickAction()).performClick()
        compose.onNodeWithText("Delete “Museums”?").assertDoesNotExist()
    }

    @Test
    fun newCollectionPageKeepsDescriptionFocusAcrossRestoreAndCloseReturnsFocusToRow() {
        val restore = StateRestorationTester(compose)
        restore.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state(),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onCreateList = { _, _, _ -> },
                )
            }
        }
        compose.onNodeWithText("New collection").performClick()
        val title = hasText("Title") and hasSetTextAction()
        val description = hasText("Description (optional)") and hasSetTextAction()
        compose.onNode(description).performClick()
        compose.onNode(description).performTextInput("Cafés")
        compose.onNode(description).assertIsFocused()

        restore.emulateSavedInstanceStateRestore()
        compose.onNode(title).assertIsNotFocused()
        compose.onNode(hasText("Cafés") and hasSetTextAction()).assertExists()

        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNode(hasText("New collection") and hasClickAction()).assertIsFocused()
    }

    @Test
    fun routePickerModeHidesCollectionEditsAndBookmarksOverviewKeepsPoint() {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = state().copy(points = mapOf(schober to GeoPoint(47.37, 8.54))),
                    onOpen = { _, _ -> },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("New collection").assertDoesNotExist()
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        compose.onNodeWithContentDescription("Delete collection").assertDoesNotExist()
        compose.onNodeWithContentDescription("Remove Conditorei Schober from Coffee in Zürich").assertDoesNotExist()
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun newPageShot(
        file: String,
        dark: Boolean,
    ) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = dark) {
                SavedScreen(
                    state = state().copy(keptChoices = listOf(Kept.Phone, Kept.Private, Kept.Public), defaultKept = Kept.Private),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onCreateList = { _, _, _ -> },
                )
            }
        }
        compose.onNodeWithText("New collection").performClick()
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/$file.png")
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun deleteDialogShot(
        file: String,
        dark: Boolean,
    ) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = dark) {
                SavedScreen(
                    state = state(listOf(museums.copy(otherItems = 2))),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onDeleteList = {},
                    initialCollection = museums.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Delete collection").performClick()
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/$file.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun newPagePhoneLight() = newPageShot("write-saved-new-collection-phone-light", dark = false)

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun newPagePhoneDark() = newPageShot("write-saved-new-collection-phone-dark", dark = true)

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun newPageTabletLight() = newPageShot("write-saved-new-collection-tablet-light", dark = false)

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun newPageTabletDark() = newPageShot("write-saved-new-collection-tablet-dark", dark = true)

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi", fontScale = 2f)
    fun newPageLargeFontPhoneLight() = newPageShot("write-saved-new-collection-large-font-phone-light", dark = false)

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun deleteDialogPhoneLight() = deleteDialogShot("write-saved-delete-collection-phone-light", dark = false)

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun deleteDialogPhoneDark() = deleteDialogShot("write-saved-delete-collection-phone-dark", dark = true)

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun deleteDialogTabletLight() = deleteDialogShot("write-saved-delete-collection-tablet-light", dark = false)

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun deleteDialogTabletDark() = deleteDialogShot("write-saved-delete-collection-tablet-dark", dark = true)
}
