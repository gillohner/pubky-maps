package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import com.github.takahirom.roborazzi.captureRoboImage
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
import to.pubky.maps.tracks.Gpx
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.AccountTake
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState

/**
 * The bookmarks are one row of the Bookmarks page, above the collections, as pubky.app's collections
 * page has its Bookmarks card first and Google Maps, CoMaps and OsmAnd keep starred places, bookmarks
 * and favourites as a list among the lists; the row opens them as their own page, and back returns.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BookmarkedPlacesPageTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val schober = "https://www.openstreetmap.org/node/270803095"
    private val coffee =
        OwnList(
            "phone:1",
            Kept.Phone,
            "Coffee in Zürich",
            listOf(schober),
            names = mapOf(schober to "Conditorei Schober"),
            description = "Quiet cafés with a seat by the window.",
        )
    private val walks = OwnList("phone:2", Kept.Phone, "Sunday walks", emptyList())

    private val places =
        listOf(
            SavedRow(schober, "Conditorei Schober", Kept.Private, summary = "Café · Napfgasse 4, 8001 Zürich"),
            SavedRow("https://maps.app.goo.gl/x1", "Lindenhof", Kept.Private, pending = true, summary = "Park · Altstadt, Zürich"),
            SavedRow("geo:47.36667,8.55", null, Kept.Phone),
            SavedRow(
                "https://www.openstreetmap.org/node/1",
                "Coop",
                Kept.Private,
                point = GeoPoint(47.37586, 8.54253),
                summary = "Supermarket · Bahnhofbrücke 1, 8001 Zürich",
            ),
            SavedRow("https://www.openstreetmap.org/node/2", "Coop", Kept.Phone, point = GeoPoint(47.36722, 8.54493)),
        )

    private fun show(
        places: List<SavedRow> = this.places,
        onBack: () -> Unit = {},
        onShareFile: ((SharedFile) -> Unit)? = {},
        lists: List<OwnList> = listOf(coffee, walks),
        points: Map<String, GeoPoint> = emptyMap(),
    ) {
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    SavedScreenState(places = places, lists = lists, signedIn = true, points = points),
                    onOpen = { _, _ -> },
                    onBack = onBack,
                    onShareFile = onShareFile,
                    // The page's Show on map button in the shots, as on the phone.
                    onShowBookmarksOnMap = {},
                )
            }
        }
    }

    private fun pressBack() {
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test
    fun manyBookmarksLeaveTheCollectionsOnScreen() {
        show(places = (1..30).map { SavedRow("https://www.openstreetmap.org/node/$it", "Place $it", Kept.Private) })
        compose.onNode(hasText("Bookmarked places") and hasClickAction()).assertIsDisplayed()
        compose.onNodeWithText("30 places").assertIsDisplayed()
        // Without scrolling: the bookmarks no longer stand between the top and the collections.
        compose.onNodeWithText("Coffee in Zürich").assertIsDisplayed()
        compose.onNodeWithText("Sunday walks").assertIsDisplayed()
        compose.onAllNodesWithText("Place 1").assertCountEquals(0)
    }

    @Test
    fun theRowOpensTheBookmarksAsTheirOwnPageAndBackReturns() {
        var backs = 0
        show(onBack = { backs++ })
        compose.onNodeWithText("5 places\u00A0· 1 not sent yet").assertExists()
        compose.onAllNodesWithText("Conditorei Schober").assertCountEquals(0)

        compose.onNodeWithText("Bookmarked places").performClick()
        // Its page: the title once (the top bar, a heading), every bookmark as before, no collection.
        compose.onAllNodesWithText("Bookmarked places").assertCountEquals(1)
        compose.onNode(hasText("Bookmarked places") and isHeading()).assertExists()
        compose.onNodeWithText("Conditorei Schober").assertExists()
        compose.onNodeWithText("47.36667, 8.55").assertExists()
        compose.onNodeWithText("Not sent yet").assertExists()
        compose.onNodeWithText("47.36722, 8.54493").assertExists()
        compose.onAllNodesWithText("Coffee in Zürich").assertCountEquals(0)
        compose.onAllNodesWithText("Your collections").assertCountEquals(0)

        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Coffee in Zürich").assertExists()
        assertEquals("the arrow on the bookmarks' page goes back to Bookmarks, not out of it", 0, backs)

        compose.onNodeWithText("Bookmarked places").performClick()
        pressBack()
        compose.onNodeWithText("Coffee in Zürich").assertExists()
        assertFalse(compose.activity.isFinishing)
        pressBack()
        assertTrue(compose.activity.isFinishing)
    }

    @Test
    fun bookmarksRemovedWhileTheirPageIsOpenLeaveItSayingHowToAddOne() {
        var shown by mutableStateOf(places)
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(SavedScreenState(places = shown, lists = listOf(coffee), signedIn = true), onOpen = { _, _ -> }, onBack = {})
            }
        }
        compose.onNodeWithText("Bookmarked places").performClick()
        // Removed on another device; the next read of the homeserver drops them.
        shown = emptyList()
        compose.waitForIdle()
        compose.onNode(hasText("Bookmarked places") and isHeading()).assertExists()
        compose.onNodeWithText("Places you bookmark show here. Tap Bookmark on a place's page.").assertExists()
        compose.onAllNodesWithText("Conditorei Schober").assertCountEquals(0)
    }

    @Test
    fun withoutBookmarksTheRowSaysHowToMakeOneAndOpensNothing() {
        show(places = emptyList())
        compose.onNodeWithText("None yet. Tap Bookmark on a place's page.").assertExists()
        // One TalkBack stop, the row's name and its hint together, that opens nothing.
        compose.onNode(hasText("Bookmarked places") and hasText("None yet.", substring = true)).assertHasNoClickAction()
        compose.onAllNodesWithText("0 places").assertCountEquals(1) // Sunday walks', not the bookmarks'
    }

    @Test
    fun signedOutEmptyBookmarksRowExplainsSignInOrPhoneOnlySetting() {
        var bookmarksOnPhone by mutableStateOf(false)
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    SavedScreenState(
                        places = emptyList(),
                        lists = emptyList(),
                        signedIn = false,
                        keptChoices = listOf(Kept.Phone),
                        bookmarksOnPhone = bookmarksOnPhone,
                    ),
                    onOpen = { _, _ -> },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("None yet. Sign in to bookmark, or choose Phone only in Settings.").assertExists()
        compose.onAllNodesWithText("None yet. Tap Bookmark on a place's page.").assertCountEquals(0)
        compose.onNode(hasText("Bookmarked places") and hasText("None yet.", substring = true)).assertHasNoClickAction()

        compose.runOnUiThread { bookmarksOnPhone = true }
        compose.waitForIdle()
        compose.onNodeWithText("None yet. Tap Bookmark on a place's page.").assertExists()
        compose.onAllNodesWithText("None yet. Sign in to bookmark, or choose Phone only in Settings.").assertCountEquals(0)
    }

    @Test
    fun signedOutEmptyBookmarkedPlacesPageExplainsHomeserverOrPhoneOnlySetting() {
        var shown by mutableStateOf(places.filter { it.kept == Kept.Phone })
        var bookmarksOnPhone by mutableStateOf(false)
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    SavedScreenState(
                        places = shown,
                        lists = emptyList(),
                        signedIn = false,
                        keptChoices = listOf(Kept.Phone),
                        bookmarksOnPhone = bookmarksOnPhone,
                    ),
                    onOpen = { _, _ -> },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Bookmarked places").performClick()
        shown = emptyList()
        compose.waitForIdle()
        compose
            .onNodeWithText(
                "Bookmarks are kept on your homeserver. Sign in, or choose Phone only in Settings → What is stored online to keep them on this phone.",
            ).assertExists()
        compose.onAllNodesWithText("Places you bookmark show here. Tap Bookmark on a place's page.").assertCountEquals(0)

        compose.runOnUiThread { bookmarksOnPhone = true }
        compose.waitForIdle()
        compose.onNodeWithText("Places you bookmark show here. Tap Bookmark on a place's page.").assertExists()
    }

    @Test
    fun theBookmarkedPlacesPageSharesThePlacesWithAPointAsAGpxFileAndSaysHowManyAreLeftOut() {
        val shared = mutableListOf<SharedFile>()
        show(onShareFile = { shared += it })
        // Not on the overview: it lists collections too, and the file is the bookmarks'.
        compose.onAllNodesWithContentDescription(SHARE).assertCountEquals(0)
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onNodeWithContentDescription(SHARE).performClick()
        compose.waitForIdle()

        val file = shared.single()
        assertEquals("Bookmarked places.gpx", file.name)
        assertEquals("application/gpx+xml", file.mimeType)
        // The two Coops have points; Schober, Lindenhof and the geo: row (no point given here) have none.
        assertEquals(listOf("Coop", "Coop"), Gpx.read(file.text)?.waypoints?.map { it.name })
        compose.onNodeWithText("3 Bookmarked places are not in the file: this phone does not know where they are.").assertIsDisplayed()
        // It waits for the user, who may come back from the other app after a while.
        compose.mainClock.advanceTimeBy(60_000)
        compose.onNodeWithText("3 Bookmarked places are not in the file: this phone does not know where they are.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Dismiss").performClick()
        compose.onAllNodesWithText("not in the file", substring = true).assertCountEquals(0)
    }

    @Test
    fun everyPlaceInTheFileSaysNothingAfterTheShare() {
        val shared = mutableListOf<SharedFile>()
        show(places = places.filter { it.point != null }, onShareFile = { shared += it })
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onNodeWithContentDescription(SHARE).performClick()
        compose.waitForIdle()
        assertEquals(1, shared.size)
        compose.onAllNodesWithText("not in the file", substring = true).assertCountEquals(0)
    }

    @Test
    fun noShareIconWhereItWouldShareNothing() {
        // No bookmark with a point: the file would be empty.
        show(places = places.filter { it.point == null })
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onAllNodesWithContentDescription(SHARE).assertCountEquals(0)
    }

    @Test
    fun noShareIconOnACollectionsPageWithoutAPoint() {
        // Schober's point is not known on this phone (its bookmark row has none either).
        show()
        compose.onNodeWithText("Coffee in Zürich").performClick()
        compose.onAllNodesWithContentDescription(SHARE).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(SHARE_COLLECTION).assertCountEquals(0)
    }

    @Test
    fun aCollectionsPageSharesItsPlacesWithAPointAsAGpxFileAndSaysHowManyAreLeftOut() {
        val shared = mutableListOf<SharedFile>()
        val lindenhof = "https://maps.app.goo.gl/x1"
        show(
            onShareFile = { shared += it },
            lists = listOf(coffee.copy(items = listOf(schober, lindenhof, "geo:47.36667,8.55")), walks),
            points = mapOf(schober to GeoPoint(47.37171, 8.54513)),
        )
        compose.onNodeWithText("Coffee in Zürich").performClick()
        compose.onAllNodesWithContentDescription(SHARE).assertCountEquals(0)
        compose.onNodeWithContentDescription(SHARE_COLLECTION).performClick()
        compose.waitForIdle()

        val file = shared.single()
        assertEquals("Coffee in Zürich.gpx", file.name)
        assertEquals("application/gpx+xml", file.mimeType)
        val read = Gpx.read(file.text)
        assertEquals("Coffee in Zürich", read?.name)
        // Schober by the account's point, the dropped pin by its link; the Lindenhof's point is not known.
        assertEquals(listOf("Conditorei Schober", "47.36667, 8.55"), read?.waypoints?.map { it.name })
        compose.onNodeWithText("1 place in this collection is not in the file: this phone does not know where it is.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Dismiss").performClick()
        compose.onAllNodesWithText("not in the file", substring = true).assertCountEquals(0)

        // Back on the Bookmarks page, the icon is gone: the overview lists collections too.
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onAllNodesWithContentDescription(SHARE_COLLECTION).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(SHARE).assertCountEquals(0)
    }

    @Test
    fun aMessageAboutOnePagesFileGoesWithThePage() {
        show(
            lists = listOf(coffee.copy(items = listOf(schober, "https://maps.app.goo.gl/x1")), walks),
            points = mapOf(schober to GeoPoint(47.37171, 8.54513)),
        )
        compose.onNodeWithText("Coffee in Zürich").performClick()
        compose.onNodeWithContentDescription(SHARE_COLLECTION).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 place in this collection is not in the file: this phone does not know where it is.").assertIsDisplayed()

        // Not dismissed: it leaves with the collection's page, not to sit under the Bookmarked places.
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("not in the file", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("not in the file", substring = true).assertCountEquals(0)
    }

    @Test
    fun theOverviewHasNoShareIcon() {
        show(points = mapOf(schober to GeoPoint(47.37171, 8.54513)))
        compose.onAllNodesWithContentDescription(SHARE_COLLECTION).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(SHARE).assertCountEquals(0)
    }

    @Test
    fun noCollectionShareIconWhereTheAppCannotShareFiles() {
        show(onShareFile = null, points = mapOf(schober to GeoPoint(47.37171, 8.54513)))
        compose.onNodeWithText("Coffee in Zürich").performClick()
        compose.onAllNodesWithContentDescription(SHARE_COLLECTION).assertCountEquals(0)
    }

    @Test
    fun noShareIconWhereTheAppCannotShareFiles() {
        show(onShareFile = null)
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onAllNodesWithContentDescription(SHARE).assertCountEquals(0)
    }

    @Test
    fun aQuickDoubleTapOnShareOpensOneShareSheetAndWorksAgainAfterASecond() {
        val shared = mutableListOf<SharedFile>()
        show(onShareFile = { shared += it }, points = mapOf(schober to GeoPoint(47.37171, 8.54513)))
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onNodeWithContentDescription(SHARE).performClick()
        compose.onNodeWithContentDescription(SHARE).performClick()
        compose.waitForIdle()
        assertEquals(1, shared.size)

        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription(SHARE).performClick()
        compose.waitForIdle()
        assertEquals(2, shared.size)

        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Coffee in Zürich").performClick()
        compose.onNodeWithContentDescription(SHARE_COLLECTION).performClick()
        compose.onNodeWithContentDescription(SHARE_COLLECTION).performClick()
        compose.waitForIdle()
        assertEquals(3, shared.size)

        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription(SHARE_COLLECTION).performClick()
        compose.waitForIdle()
        assertEquals(4, shared.size)
    }

    @Test
    fun openingBookmarkedPlacesDropsARestoredOpenCollection() {
        val restore = StateRestorationTester(compose)
        val accountList =
            OwnList(
                "pubky://alice/priv/social/v1/posts/coffee",
                Kept.Private,
                "Coffee in Zürich",
                listOf("https://www.openstreetmap.org/node/999"),
                names = mapOf("https://www.openstreetmap.org/node/999" to "Only in Coffee"),
            )
        var shown by mutableStateOf(
            SavedScreenState(
                places = places,
                lists = listOf(accountList),
                signedIn = true,
                take = AccountTake(run = 1, number = 1),
            ),
        )
        restore.setContent {
            PubkyMapsTheme {
                SavedScreen(shown, onOpen = { _, _ -> }, onBack = {})
            }
        }

        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        compose.onNodeWithText("Only in Coffee").assertExists()

        // Restored while the homeserver lists are not loaded yet: opening Bookmarked places must drop
        // the restored open collection so it does not hijack the screen when lists finish loading.
        shown = SavedScreenState(places = places, lists = emptyList(), listsKnown = false, signedIn = true, take = null)
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onNode(hasText("Bookmarked places") and isHeading()).assertExists()

        shown =
            SavedScreenState(
                places = places,
                lists = listOf(accountList),
                listsKnown = true,
                signedIn = true,
                take = AccountTake(run = 2, number = 1),
            )
        compose.waitForIdle()
        compose.onNode(hasText("Bookmarked places") and isHeading()).assertExists()
        compose.onAllNodesWithText("Only in Coffee").assertCountEquals(0)
    }

    @Test
    fun openingBookmarkedPlacesClearsRestoredCollectionEditAndDeleteDialogs() {
        val restore = StateRestorationTester(compose)
        var shown by mutableStateOf(SavedScreenState(places = places, lists = listOf(coffee), signedIn = true))
        restore.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    shown,
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { _, _ -> },
                    onDeleteList = {},
                )
            }
        }

        // Open Coffee -> open Edit collection -> save state.
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNode(hasText("Edit collection") and isHeading()).assertExists()

        // Restore before lists finish loading (listsKnown = false): user visits Bookmarked places,
        // returns to overview, lists arrive (still listsKnown = false), and reopens Coffee.
        shown = SavedScreenState(places = places, lists = emptyList(), listsKnown = false, signedIn = true)
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        shown = SavedScreenState(places = places, lists = listOf(coffee), listsKnown = false, signedIn = true)
        compose.waitForIdle()
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        compose.onNode(hasText("Coffee in Zürich") and isHeading()).assertExists()
        compose.onAllNodesWithText("Edit collection").assertCountEquals(0)

        // Repeat for Delete collection confirmation dialog.
        compose.onNodeWithContentDescription("Delete collection").performClick()
        compose.onNodeWithText("Delete “Coffee in Zürich”?").assertExists()
        shown = SavedScreenState(places = places, lists = emptyList(), listsKnown = false, signedIn = true)
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        shown = SavedScreenState(places = places, lists = listOf(coffee), listsKnown = false, signedIn = true)
        compose.waitForIdle()
        compose.onNode(hasText("Coffee in Zürich") and hasClickAction()).performClick()
        compose.onNode(hasText("Coffee in Zürich") and isHeading()).assertExists()
        compose.onAllNodesWithText("Delete “Coffee in Zürich”?").assertCountEquals(0)
    }

    @Test
    fun bookmarkedPlacesOpensAtItsTopEachTime() {
        show(places = (1..30).map { SavedRow("https://www.openstreetmap.org/node/$it", "Place $it", Kept.Private) })
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onNodeWithText("Place 1").assertIsDisplayed()

        // 2 header items (controls + kept note) precede the 30 bookmark items, so Place 30 is at index 31.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(31)
        compose.waitForIdle()
        compose.onNodeWithText("Place 30").assertIsDisplayed()
        compose.onAllNodesWithText("Place 1").assertCountEquals(0)

        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Coffee in Zürich").assertExists()

        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onNodeWithText("Place 1").assertIsDisplayed()
    }

    private fun captureOpen(file: String) {
        show()
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/$file.png")
    }

    @Test
    fun openPhoneLight() = captureOpen("write-saved-bookmarks-open-phone-light")

    @Test
    @Config(qualifiers = "+night")
    fun openPhoneDark() = captureOpen("write-saved-bookmarks-open-phone-dark")

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun openTabletLight() = captureOpen("write-saved-bookmarks-open-tablet-light")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night")
    fun openTabletDark() = captureOpen("write-saved-bookmarks-open-tablet-dark")

    private companion object {
        const val SHARE = "Share bookmarks as GPX file"
        const val SHARE_COLLECTION = "Share collection as GPX file"
    }
}
