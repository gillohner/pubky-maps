package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.AccountScreen
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.ListChoice
import to.pubky.maps.write.ListPage
import to.pubky.maps.write.ListPageState
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.SavedEntry
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.you.YouScreen
import to.pubky.maps.you.youUiState

/**
 * Bookmarks and collections are named as pubky.app and the Pubky specs name them: a place is
 * bookmarked and added to a collection, never saved or put in a list (Gil, 2026-11-27).
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PubkyWordsTest {
    @get:Rule
    val compose = createComposeRule()

    private val osm = "https://www.openstreetmap.org/node/270803095"
    private val coffee = OwnList("phone:1", Kept.Phone, "Coffee in Zürich", listOf(osm))

    @Test
    fun thePlacePageBookmarksAndAddsToACollection() {
        var own by mutableStateOf(OwnPlace.None.copy(lists = listOf(coffee), allLists = setOf(coffee.uri)))
        compose.setContent { PubkyMapsTheme(darkTheme = false) { PlacePanel(page, context, actions(own)) } }
        compose.onNode(hasContentDescription("Bookmark") and hasClickAction()).assertExists()
        // Collections stay under Bookmark and More -> Add to collection, not as a section on the place page.
        compose.onAllNodesWithText("In 1 collection").assertCountEquals(0)
        compose.onNode(hasContentDescription("More") and hasClickAction()).performClick()
        compose.onNode(hasText("Add to collection") and hasAnyAncestor(isPopup())).assertExists()
        assertNoOldWords()

        own = own.copy(saved = listOf(SavedEntry(osm, Kept.Private, "Conditorei Schober")))
        compose.onNode(hasContentDescription("Bookmarked") and hasClickAction()).assertExists()
        assertNoOldWords()
    }

    @Test
    fun theBookmarksPageNamesBookmarksAndCollections() {
        var bookmarksOnPhone by mutableStateOf(false)
        var listsOnPhone by mutableStateOf(false)
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    SavedScreenState(
                        places = emptyList(),
                        lists = emptyList(),
                        bookmarksOnPhone = bookmarksOnPhone,
                        listsOnPhone = listsOnPhone,
                    ),
                    onOpen = { _, _ -> },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Bookmarks").assertExists()
        compose.onNodeWithText("Sign in to bookmark, or choose Phone only in Settings", substring = true).assertExists()
        compose.onNodeWithText("Your collections").assertExists()
        compose.onNodeWithText("Collections are kept on your homeserver", substring = true).assertExists()
        compose.onNodeWithText("Sign in to see the bookmarks and collections", substring = true).assertExists()
        assertNoOldWords()

        compose.runOnUiThread {
            bookmarksOnPhone = true
            listsOnPhone = true
        }
        compose.waitForIdle()
        compose.onNodeWithText("Tap Bookmark on a place's page", substring = true).assertExists()
        compose.onNodeWithText("Tap Add to collection on a place's page", substring = true).assertExists()
        assertNoOldWords()
    }

    @Test
    fun theCollectionPickerNamesCollections() {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                ListPage(
                    state =
                        ListPageState(
                            placeName = "Conditorei Schober",
                            lists = listOf(ListChoice(coffee, holds = true)),
                            stale = true,
                            newOpen = true,
                            keptChoices = listOf(Kept.Phone, Kept.Public),
                        ),
                    onToggle = {},
                    onNewOpenChange = {},
                    onNewNameChange = {},
                    onNewDescriptionChange = {},
                    onNewKeptChange = {},
                    onCreate = {},
                    onClose = {},
                )
            }
        }
        compose.onNodeWithText("Add to collection").assertExists()
        compose.onNodeWithText("Your collections").assertExists()
        compose.onNodeWithText("New collection").assertExists()
        compose.onNodeWithText("Create collection with this place").assertExists()
        assertNoOldWords()
    }

    @Test
    fun aFilledBookmarksPageWithAnOpenCollectionSaysNoOldWord() {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    SavedScreenState(
                        places = listOf(SavedRow(osm, "Conditorei Schober", Kept.Private, pending = true)),
                        lists = listOf(coffee),
                        names = mapOf(osm to "Conditorei Schober"),
                        signedIn = true,
                    ),
                    onOpen = { _, _ -> },
                    onBack = {},
                )
            }
        }
        assertNoOldWords()
        // The bookmarks' own page.
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.onNodeWithText("Not sent yet").assertExists()
        assertNoOldWords()
        compose.onNodeWithContentDescription("Back").performClick()
        // The collection's own page.
        compose.onNodeWithText("Coffee in Zürich").performClick()
        compose.onNodeWithText("Conditorei Schober").assertExists()
        compose.onAllNodesWithText("Not sent yet", substring = true).assertCountEquals(0)
        assertNoOldWords()
    }

    @Test
    fun theSearchPageOpensBookmarks() {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SearchList(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions(onOpenSaved = {}))
            }
        }
        compose.onNodeWithText("Bookmarks").assertExists()
        assertNoOldWords()
    }

    @Test
    fun theRouteSearchPageKeepsBookmarksRow() {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SearchList(
                    SearchState(),
                    recents = emptyList(),
                    userLocation = null,
                    actions = SearchActions(onOpenSaved = {}),
                    grid = false,
                )
            }
        }
        compose.onNodeWithText("Bookmarks").assertExists()
        compose.onNodeWithText("Your bookmarks and collections").assertExists()
        assertNoOldWords()
    }

    @Test
    fun theYouAndAccountPagesUsePubkyWords() {
        val user = AccountUser("8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo", "Ada Lovelace")
        val cached =
            CachedAccount(
                publicKey = user.publicKey,
                name = user.name,
                refreshedAt = 1,
                tags = emptyList(),
                bookmarks = listOf(CachedBookmark("/priv/social/v1/bookmarks/a.json", osm)),
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                YouScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedIn(user, cached, Connection.Offline),
                            own =
                                to.pubky.maps.write.OwnData(
                                    viewer = user.publicKey,
                                    known = true,
                                    saved = listOf(SavedEntry(osm, Kept.Private, "Conditorei Schober")),
                                    lists = listOf(coffee),
                                    names = mapOf(osm to "Conditorei Schober"),
                                ),
                            placeLabel = { "Conditorei Schober" },
                        ),
                    onBack = {},
                    onOpenSettings = {},
                    onOpenAccount = {},
                    onOpenPlace = {},
                    onOpenAllBookmarks = {},
                )
            }
        }
        compose.onNodeWithText("Bookmarks (1)").assertExists()
        compose.onNodeWithText("All bookmarks").assertExists()
        compose.onNodeWithText("Showing this phone's copy", substring = true).assertExists()
        assertNoOldWords()
    }

    @Test
    fun theColdSignedOutYouPageUsesPubkyWords() {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                YouScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedOut(),
                            own = OwnData(),
                            placeLabel = { it },
                        ),
                    onBack = {},
                    onOpenSettings = {},
                    onCreateCollection = { _, _, _ -> },
                )
            }
        }
        compose
            .onNodeWithText(
                "Bookmarks are kept on your homeserver. Choose Phone only in Settings → What is stored online to keep them on this phone.",
            ).assertExists()
        assertNoOldWords()
    }

    @Test
    fun theSignedInAccountPageUsesPubkyWords() {
        val user = AccountUser("8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo", "Ada Lovelace")
        val cached =
            CachedAccount(publicKey = user.publicKey, name = user.name, refreshedAt = 1, tags = emptyList(), bookmarks = emptyList())
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                AccountScreen(
                    state = AccountState.SignedIn(user, cached, Connection.Offline),
                    ringOnThisPhone = false,
                    onSignIn = {},
                    onOpenRing = {},
                    onCancelSignIn = {},
                    onRefresh = {},
                    onSignOut = {},
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Showing this phone's copy", substring = true).assertExists()
        assertNoOldWords()
    }

    /** No text or TalkBack label on screen says save, saved or list. */
    private fun assertNoOldWords() {
        val texts = mutableListOf<String>()

        fun walk(node: SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.Text)?.forEach { texts += it.text }
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.let { texts += it }
            node.config.getOrNull(SemanticsProperties.StateDescription)?.let { texts += it }
            node.config.getOrNull(SemanticsProperties.EditableText)?.let { texts += it.text }
            node.config
                .getOrNull(SemanticsActions.OnClick)
                ?.label
                ?.let { texts += it }
            node.config.getOrNull(SemanticsActions.CustomActions)?.forEach { texts += it.label }
            node.children.forEach(::walk)
        }
        compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach(::walk)
        assertEquals(emptyList<String>(), texts.filter { OLD_WORDS.containsMatchIn(it) })
    }

    private val page =
        PlacePageState(
            place = PlaceRef(osm, "Conditorei Schober", GeoPoint(47.3722, 8.5446), null, PlaceSource.Map, category = "Café"),
            loading = emptySet(),
        )

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    private fun actions(own: OwnPlace) =
        PlacePageActions(
            onClose = {},
            onShare = {},
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            writes =
                PlaceWriteActions(
                    own = own,
                    viewer = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo",
                    onToggleSave = {},
                    onTag = {},
                    onToggleTag = {},
                    onPost = {},
                    onPhoto = {},
                    onAddToList = {},
                ),
        )

    private companion object {
        val OLD_WORDS = Regex("\\b(save|saved|saving|list|lists)\\b", RegexOption.IGNORE_CASE)
    }
}
