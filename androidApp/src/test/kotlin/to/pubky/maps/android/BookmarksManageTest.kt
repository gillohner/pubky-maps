package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.BookmarkActionTarget
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.write.WriteTarget

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BookmarksManageTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val schober = "https://www.openstreetmap.org/node/270803095"
    private val lindenhof = "https://maps.app.goo.gl/x1"
    private val coop = "https://www.openstreetmap.org/node/1"

    private val places =
        listOf(
            SavedRow(
                schober,
                "Conditorei Schober",
                Kept.Private,
                point = GeoPoint(47.37159, 8.54531),
                summary = "Café · Napfgasse 4, 8001 Zürich",
                savedAt = 200L,
            ),
            SavedRow(
                lindenhof,
                "Lindenhof",
                Kept.Private,
                point = GeoPoint(47.3729, 8.5408),
                summary = "Park · Altstadt, Zürich",
                savedAt = 100L,
            ),
            SavedRow(
                coop,
                "Coop",
                Kept.Phone,
                point = GeoPoint(47.37586, 8.54253),
                summary = "Supermarket · Bahnhofbrücke 1, 8001 Zürich",
                savedAt = 300L,
            ),
        )

    private val lists =
        listOf(
            OwnList("phone:1", Kept.Phone, "Coffee in Zürich", listOf(schober), description = "Quiet cafés."),
            OwnList("phone:2", Kept.Phone, "Sunday walks", emptyList()),
        )

    private fun openBookmarks(
        referencePoint: GeoPoint? = GeoPoint(47.3728, 8.5410),
        onRemoveMany: ((List<BookmarkActionTarget>, (Boolean) -> Unit) -> Unit)? = { _, onDone -> onDone(true) },
        onAddManyToList: ((List<WriteTarget>, OwnList, (Boolean) -> Unit) -> Unit)? = { _, _, onDone -> onDone(true) },
        onCreateListWithPlaces: (
            (
                List<WriteTarget>,
                String,
                String,
                Kept,
                (Boolean) -> Unit,
            ) -> Unit
        )? = { _, _, _, _, onDone -> onDone(true) },
        dark: Boolean = false,
        largeFont: Boolean = false,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides if (largeFont) Density(density.density, 2f) else density,
            ) {
                PubkyMapsTheme(darkTheme = dark) {
                    SavedScreen(
                        state =
                            SavedScreenState(
                                places = places,
                                lists = lists,
                                signedIn = true,
                                referencePoint = referencePoint,
                            ),
                        onOpen = { _, _ -> },
                        onBack = {},
                        onShareFile = {},
                        onRemoveMany = onRemoveMany,
                        onAddManyToList = onAddManyToList,
                        onCreateListWithPlaces = onCreateListWithPlaces,
                    )
                }
            }
        }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
    }

    @Test
    fun textAndKindFiltersNarrowAndClearBookmarks() {
        openBookmarks()
        compose.onNodeWithText("Filter bookmarks").performTextInput("cafe")
        compose.waitForIdle()
        compose.onNodeWithText("Conditorei Schober").assertIsDisplayed()
        compose.onAllNodesWithText("Lindenhof").assertCountEquals(0)

        compose.onNodeWithContentDescription("Clear filter").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Lindenhof").assertIsDisplayed()

        // Kind filter chip
        compose.onNodeWithText("Park").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Lindenhof").assertIsDisplayed()
        compose.onAllNodesWithText("Conditorei Schober").assertCountEquals(0)

        // Combined with non-matching text shows empty filter message + Clear filters
        compose.onNodeWithText("Filter bookmarks").performTextInput("nonexistent")
        compose.waitForIdle()
        compose.onNodeWithText("No bookmarks match your filter.").assertIsDisplayed()
        compose.onNodeWithText("Clear filters").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Conditorei Schober").assertIsDisplayed()
        compose.onNodeWithText("Lindenhof").assertIsDisplayed()
    }

    @Test
    fun sortMenuSwitchesOrderAndDisablesNearestWithoutLocation() {
        var referencePoint by mutableStateOf<GeoPoint?>(null)
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state =
                        SavedScreenState(
                            places = places,
                            lists = lists,
                            signedIn = true,
                            referencePoint = referencePoint,
                        ),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onShareFile = {},
                    onRemoveMany = { _, onDone -> onDone(true) },
                    onAddManyToList = { _, _, onDone -> onDone(true) },
                    onCreateListWithPlaces = { _, _, _, _, onDone -> onDone(true) },
                )
            }
        }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Sort: Newest").performClick()
        compose.onNodeWithText("Nearest (no location yet)").assertIsNotEnabled()
        compose.onNodeWithText("Name").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Sort: Name").assertIsDisplayed()

        referencePoint = GeoPoint(47.3728, 8.5410)
        compose.waitForIdle()
        compose.onNodeWithText("Sort: Name").performClick()
        compose.onNodeWithText("Nearest").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Sort: Nearest").assertIsDisplayed()
        // Lindenhof is ~18 m from (47.3728, 8.5410), so its row shows a metre distance.
        compose.onNodeWithText(" m\u00A0· Park\u00A0· Altstadt, Zürich", substring = true).assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun multiSelectAddsToCollectionRemovesAndSupportsSelectAllAndBack() {
        val removed = mutableListOf<BookmarkActionTarget>()
        val addedTargets = mutableListOf<WriteTarget>()
        var addedToList: OwnList? = null
        val created = mutableListOf<Triple<String, String, List<String>>>()
        var shownPlaces by mutableStateOf(places)

        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state =
                        SavedScreenState(
                            places = shownPlaces,
                            lists = lists,
                            signedIn = true,
                        ),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onRemoveMany = { items, onDone ->
                        removed += items
                        val keys = items.map { item -> item.target.uri to item.kept }.toSet()
                        shownPlaces = shownPlaces.filterNot { row -> (row.place to row.kept) in keys }
                        onDone(true)
                    },
                    onAddManyToList = { targets, list, onDone ->
                        addedTargets += targets
                        addedToList = list
                        onDone(true)
                    },
                    onCreateListWithPlaces = { targets, name, desc, _, onDone ->
                        created += Triple(name, desc, targets.map { it.uri })
                        onDone(true)
                    },
                )
            }
        }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()

        // Enter selection mode via TalkBack custom action on Lindenhof.
        compose.onNodeWithText("Lindenhof").performCustomAccessibilityActionWithLabel("Select")
        compose.waitForIdle()
        compose.onNodeWithText("1 selected").assertIsDisplayed()

        // Select all -> Clear -> re-select two via row taps -> Add to collection -> Sunday walks.
        compose.onNodeWithText("Select all").performClick()
        compose.onNodeWithText("3 selected").assertIsDisplayed()
        compose.onNodeWithText("Clear").performClick()
        compose.onNodeWithText("Select bookmarks").assertIsDisplayed()

        compose.onNodeWithText("Conditorei Schober").performClick()
        compose.onNodeWithText("Coop").performClick()
        compose.onNodeWithText("2 selected").assertIsDisplayed()

        compose.onNodeWithText("Add to collection").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add 2 places to collection").assertIsDisplayed()
        compose.onNodeWithText("Sunday walks").performClick()
        compose.waitForIdle()

        assertEquals("Sunday walks", addedToList?.name)
        assertEquals(setOf(schober, coop), addedTargets.map { it.uri }.toSet())

        // Long-press Coop -> Cancel via Back -> long-press again -> New collection -> Create.
        compose.onNodeWithText("Coop").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("1 selected").assertIsDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").assertIsDisplayed()

        compose.onNodeWithText("Select").performClick()
        compose.onNodeWithText("Lindenhof").performClick()
        compose.onNodeWithText("Add to collection").performClick()
        compose.onNodeWithText("New collection").performClick()
        compose.onNodeWithText("Title").performTextInput("Parks")
        compose.onNodeWithText("Create collection").performClick()
        compose.waitForIdle()
        assertEquals(listOf(Triple("Parks", "", listOf(lindenhof))), created)

        // Stale kindFilter clears when kinds drop below 2, and pointPage is preserved for Add to collection.
        compose.onNodeWithText("Café").performClick()
        compose.waitForIdle()
        shownPlaces =
            listOf(
                SavedRow(
                    "geo:47.37,8.54",
                    "Dropped",
                    Kept.Phone,
                    point = GeoPoint(47.37, 8.54),
                    summary = "Park · Altstadt",
                    pointPage = true,
                ),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Dropped").assertIsDisplayed()
        addedTargets.clear()
        compose.onNodeWithText("Select").performClick()
        compose.onNodeWithText("Dropped").performClick()
        compose.onNodeWithText("Add to collection").performClick()
        compose.onNodeWithText("Sunday walks").performClick()
        compose.waitForIdle()
        assertTrue(addedTargets.single().pointPage)

        // Remove selected places.
        shownPlaces = places
        compose.waitForIdle()
        compose.onNodeWithText("Select").performClick()
        compose.onNodeWithText("Conditorei Schober").performClick()
        compose.onNodeWithText("Coop").performClick()
        compose.onNodeWithText("Remove").performClick()
        compose.waitForIdle()
        assertEquals(setOf(schober, coop), removed.map { it.target.uri }.toSet())
        assertTrue(shownPlaces.map { it.place } == listOf(lindenhof))
    }

    private fun enterSelectionShot(
        file: String,
        dark: Boolean = false,
        largeFont: Boolean = false,
    ) {
        openBookmarks(dark = dark, largeFont = largeFont)
        compose.onNodeWithText("Select").performClick()
        compose.onNodeWithText("Conditorei Schober").performClick()
        compose.onNodeWithText("Coop").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/$file.png")
    }

    @Test
    fun selectPhoneLight() = enterSelectionShot("write-saved-bookmarks-select-phone-light")

    @Test
    @Config(qualifiers = "w412dp-h915dp-night")
    fun selectPhoneDark() = enterSelectionShot("write-saved-bookmarks-select-phone-dark", dark = true)

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun selectTabletLight() = enterSelectionShot("write-saved-bookmarks-select-tablet-light")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night")
    fun selectTabletDark() = enterSelectionShot("write-saved-bookmarks-select-tablet-dark", dark = true)

    @Test
    fun selectLargeFontPhoneLight() = enterSelectionShot("write-saved-bookmarks-select-large-font-phone-light", largeFont = true)

    @Test
    fun pickCollectionPhoneLight() {
        openBookmarks()
        compose.onNodeWithText("Select").performClick()
        compose.onNodeWithText("Conditorei Schober").performClick()
        compose.onNodeWithText("Coop").performClick()
        compose.onNodeWithText("Add to collection").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/write-saved-bookmarks-pick-collection-phone-light.png")
    }

    @Test
    fun collectionPickerDisablesFullOrSmallCollectionsGuardsOver100AndKeepsSelectionOnRefusal() {
        val fullList =
            OwnList(
                "phone:full",
                Kept.Phone,
                "Full list",
                (1..100).map { "https://www.openstreetmap.org/node/$it" },
            )
        val nearlyFull =
            OwnList(
                "phone:99",
                Kept.Phone,
                "Nearly full",
                (1..99).map { "https://www.openstreetmap.org/node/$it" },
            )
        val roomy = OwnList("phone:room", Kept.Phone, "Roomy", listOf(schober))
        var acceptWrites by mutableStateOf(false)
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state =
                        SavedScreenState(
                            places = places,
                            lists = listOf(fullList, nearlyFull, roomy),
                            signedIn = true,
                        ),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onRemoveMany = { _, onDone -> onDone(acceptWrites) },
                    onAddManyToList = { _, _, onDone -> onDone(acceptWrites) },
                    onCreateListWithPlaces = { _, _, _, _, onDone -> onDone(acceptWrites) },
                )
            }
        }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onNodeWithText("Select").performClick()
        compose.onNodeWithText("Conditorei Schober").performClick()
        compose.onNodeWithText("Coop").performClick()
        compose.onNodeWithText("Lindenhof").performClick()
        compose.onNodeWithText("Add to collection").performClick()
        compose.waitForIdle()

        // Full (100/100) and Nearly full (room for 1, 3 selected) are disabled and show room.
        compose.onNodeWithText("Full list").assertIsNotEnabled()
        compose.onNodeWithText("Full: 100 of 100 places").assertIsDisplayed()
        compose.onNodeWithText("Nearly full").assertIsNotEnabled()
        compose.onNodeWithText("99 places\u00A0· only room for 1 more").assertIsDisplayed()
        compose.onNodeWithText("1 place\u00A0· room for 99 more").assertIsDisplayed()

        // Refused collection pick keeps the picker and selection open.
        compose.onNodeWithText("Roomy").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add 3 places to collection").assertIsDisplayed()

        // Refused New collection keeps typed title, description and selection.
        compose.onNodeWithText("New collection").performClick()
        compose.onNodeWithText("Title").performTextInput("My draft")
        compose.onNodeWithText("Description (optional)").performTextInput("Keep this text")
        compose.onNodeWithText("Create collection").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("My draft").assertIsDisplayed()
        compose.onNodeWithText("Keep this text").assertIsDisplayed()

        // Accepted write clears the selection and returns to Bookmarked places.
        acceptWrites = true
        compose.onNodeWithText("Create collection").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").assertIsDisplayed()
    }

    @Test
    fun moreThan100SelectedDisablesNewCollection() {
        val many =
            (1..101).map {
                SavedRow("https://www.openstreetmap.org/node/$it", "Place $it", Kept.Phone, savedAt = it.toLong())
            }
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state = SavedScreenState(places = many, lists = emptyList(), signedIn = true),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onRemoveMany = { _, onDone -> onDone(true) },
                    onAddManyToList = { _, _, onDone -> onDone(true) },
                    onCreateListWithPlaces = { _, _, _, _, onDone -> onDone(true) },
                )
            }
        }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onNodeWithText("Select").performClick()
        compose.onNodeWithText("Select all").performClick()
        compose.onNodeWithText("101 selected").assertIsDisplayed()
        compose.onNodeWithText("Add to collection").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("New collection").assertIsNotEnabled()
        compose.onNodeWithText("A collection holds at most 100 places (101 selected).").assertIsDisplayed()
    }
}
