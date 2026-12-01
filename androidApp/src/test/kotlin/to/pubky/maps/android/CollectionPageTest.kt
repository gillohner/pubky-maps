package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.AccountTake
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState

/**
 * A collection on the Bookmarks page opens as its own page, as Google Maps, CoMaps and OsmAnd open a
 * list: its name in the top bar, its places without the bookmarks or other collections; the back arrow and the
 * system back return to the Bookmarks page, and the next system back leaves it.
 */
@RunWith(RobolectricTestRunner::class)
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
}
