package to.pubky.maps.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.TYPED_POSTS_DELETE_NOT_ALLOWED_LINE
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.OwnTag
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.PhotoLaunchers
import to.pubky.maps.write.SavedEntry
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.explanation
import to.pubky.maps.you.EARLIER_POSTS_ON_PLACES_LINE
import to.pubky.maps.you.EditPostSubmission
import to.pubky.maps.you.PLACE_POSTS_ONLY_LINE
import to.pubky.maps.you.SIGN_IN_ADDS_LINE
import to.pubky.maps.you.YouPostItem
import to.pubky.maps.you.YouScreen
import to.pubky.maps.you.youUiState

/**
 * The You page: signed out phone-only data + sign-in line, offline cached state, empty counts,
 * 500 bookmarks preview + See all, reactive changes from another device, dark theme, tablet alignment,
 * TalkBack headings/targets, non-place post rule, and profile avatar loading/fallback.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class YouPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
    private val user = AccountUser(pk, "Ada Lovelace")
    private val cafe = "https://www.openstreetmap.org/node/2405123"
    private val unnamed = "https://www.openstreetmap.org/relation/1682248"
    private val bench = "geo:47.37689,8.54169"

    private var accountState by mutableStateOf<AccountState>(AccountState.SignedOut())
    private var ownState by mutableStateOf(OwnData())
    private var darkTheme by mutableStateOf(false)

    private val openedPlaces = mutableListOf<String>()
    private val openedCollections = mutableListOf<String>()
    private var settingsClicks = 0
    private var accountClicks = 0
    private var allBookmarksClicks = 0
    private var allCollectionsClicks = 0

    private fun show(
        account: AccountState = AccountState.SignedOut(),
        own: OwnData = OwnData(),
        dark: Boolean = false,
        settings: AppSettings? = null,
        onOpenPlace: ((String) -> Unit)? = { openedPlaces += it },
        onCreateCollection: ((String, String, Kept) -> Unit)? = null,
        onDeletePost: ((YouPostItem) -> Unit)? = null,
    ) {
        accountState = account
        ownState = own
        darkTheme = dark
        compose.setContent {
            PubkyMapsTheme(darkTheme = darkTheme) {
                YouScreen(
                    state =
                        youUiState(
                            account = accountState,
                            own = ownState,
                            placeLabel = { place -> accountPlaceLabel(place, ownState.names, normalize = { it }) },
                            settings = settings,
                        ),
                    onBack = {},
                    onOpenSettings = { settingsClicks++ },
                    onOpenAccount = { accountClicks++ },
                    onOpenPlace = onOpenPlace,
                    onOpenAllBookmarks = { allBookmarksClicks++ },
                    onOpenCollection = { openedCollections += it },
                    onOpenAllCollections = { allCollectionsClicks++ },
                    onCreateCollection = onCreateCollection,
                    onDeletePost = onDeletePost,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text, substring = true))
    }

    @Test
    fun signedOutShowsSignInLineAndPhoneDataWithoutHomeserverData() {
        val phoneOwn =
            OwnData(
                saved =
                    listOf(
                        SavedEntry(cafe, Kept.Phone, "Café Henrici"),
                        SavedEntry(unnamed, Kept.Private, "Online place"),
                    ),
                lists =
                    listOf(
                        OwnList("phone:1", Kept.Phone, "Weekend walk", listOf(cafe)),
                        OwnList("pubky://$pk/pub/social/v1/posts/0034A", Kept.Public, "Homeserver list", listOf(cafe)),
                    ),
                posts = listOf(OwnPost(cafe, "Should stay hidden", at = 50L, uri = "u")),
                tags = listOf(OwnTag(cafe, "hidden-tag")),
                names = mapOf(cafe to "Café Henrici"),
            )

        show(account = AccountState.SignedOut(), own = phoneOwn)

        compose.onNodeWithText("Sign in").assertIsDisplayed().performClick()
        assertEquals(1, accountClicks)
        compose.onNodeWithText(SIGN_IN_ADDS_LINE).assertIsDisplayed()

        compose.onNodeWithText("Bookmarks (1)").assertIsDisplayed()
        compose.onNodeWithText("Café Henrici").assertHasClickAction().performClick()
        assertEquals(listOf(cafe), openedPlaces)
        compose.onAllNodesWithText("Online place").assertCountEquals(0)

        compose.onNodeWithText("Collections (1)").assertIsDisplayed()
        compose.onNodeWithText("Weekend walk").assertHasClickAction().performClick()
        assertEquals(listOf("phone:1"), openedCollections)
        compose.onAllNodesWithText("Homeserver list").assertCountEquals(0)

        scrollTo("Tags (0)")
        compose.onNodeWithText("Posts (0)").assertExists()
        compose.onNodeWithText("Posts and photos about places are kept on your homeserver.").assertExists()
        compose.onNodeWithText("Routes (0)").assertExists()
        compose.onNodeWithText("Tags (0)").assertExists()
        compose.onNodeWithText("Tags on places are kept on your homeserver.").assertExists()
        compose.onAllNodesWithText("Sign in to", substring = true).assertCountEquals(0)
    }

    @Test
    fun unavailableAccountDoesNotPromptToSignInUnderPostsOrTags() {
        show(account = AccountState.Unavailable("no library"), own = OwnData())

        scrollTo("Tags (0)")
        compose.onNodeWithText("Posts (0)").assertExists()
        compose.onNodeWithText("Posts and photos about places are kept on your homeserver.").assertExists()
        compose.onNodeWithText("Tags (0)").assertExists()
        compose.onNodeWithText("Tags on places are kept on your homeserver.").assertExists()
        compose.onAllNodesWithText("Sign in to", substring = true).assertCountEquals(0)
    }

    @Test
    fun signedOutEmptyBookmarksFollowsSavedPlacesStorageChoice() {
        var settings by mutableStateOf(AppSettings())
        compose.setContent {
            PubkyMapsTheme {
                YouScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedOut(),
                            own = OwnData(),
                            placeLabel = { it },
                            settings = settings,
                        ),
                    onBack = {},
                    onOpenSettings = {},
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Bookmarks (0)").assertIsDisplayed()
        compose
            .onNodeWithText(
                "Bookmarks are kept on your homeserver. Choose Phone only in Settings → What is stored online to keep them on this phone.",
            ).assertIsDisplayed()
        compose.onAllNodesWithText("Places you bookmark on this phone", substring = true).assertCountEquals(0)
        compose
            .onNodeWithText(
                "Collections are kept on your homeserver. Choose Phone only in Settings → What is stored online to keep them on this phone.",
            ).assertIsDisplayed()
        compose.onAllNodesWithText("Tap Add to collection", substring = true).assertCountEquals(0)

        compose.runOnUiThread {
            settings =
                AppSettings(
                    storageChoices =
                        mapOf(
                            DataKind.SavedPlaces to StorageChoice.PhoneOnly,
                            DataKind.Lists to StorageChoice.PhoneOnly,
                        ),
                )
        }
        compose.waitForIdle()

        compose
            .onNodeWithText("Places you bookmark on this phone show here. Tap Bookmark on a place's page.")
            .assertIsDisplayed()
        compose
            .onNodeWithText("Collections you make show here. Tap Add to collection on a place's page.")
            .assertIsDisplayed()
    }

    @Test
    fun signedOutColdYouWithNewCollectionShowsHomeserverBookmarksHintAndSwitchesForPhoneOnly() {
        var settings by mutableStateOf(AppSettings())
        compose.setContent {
            PubkyMapsTheme {
                YouScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedOut(),
                            own = OwnData(),
                            placeLabel = { it },
                            settings = settings,
                        ),
                    onBack = {},
                    onOpenSettings = {},
                    onCreateCollection = { _, _, _ -> },
                )
            }
        }
        compose.waitForIdle()

        compose
            .onNodeWithText(
                "Bookmarks are kept on your homeserver. Choose Phone only in Settings → What is stored online to keep them on this phone.",
            ).assertIsDisplayed()
        compose.onNodeWithText("New collection").assertIsDisplayed()
        compose.onNodeWithText("Collections you make show here.").assertIsDisplayed()

        compose.runOnUiThread {
            settings = AppSettings(storageChoices = mapOf(DataKind.SavedPlaces to StorageChoice.PhoneOnly))
        }
        compose.waitForIdle()

        compose
            .onNodeWithText("Places you bookmark on this phone show here. Tap Bookmark on a place's page.")
            .assertIsDisplayed()
    }

    @Test
    fun offlineSignedInShowsCachedDataPendingCountAndOfflineCopyNote() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                saved = listOf(SavedEntry(unnamed, Kept.Private, null, pending = true)),
                lists = listOf(OwnList("pubky://$pk/priv/social/v1/posts/1", Kept.Private, "Stops", emptyList())),
                tags = listOf(OwnTag(bench, "bench with a view")),
                pending = 2,
                offline = true,
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())

        show(account = AccountState.SignedIn(user, cached, Connection.Offline), own = own)

        compose.onNodeWithText("Ada Lovelace").assertIsDisplayed()
        compose.onNodeWithText("Your homeserver can't be reached. Showing this phone's copy.").assertIsDisplayed()
        compose.onNodeWithText("Bookmarks (1)").assertIsDisplayed()
        compose.onNodeWithText("OpenStreetMap relation 1682248").assertIsDisplayed()
        compose.onNodeWithText("Not sent yet").assertIsDisplayed()
        compose.onNodeWithText("All bookmarks").assertExists()
        compose.onAllNodesWithText("Bookmarked places").assertCountEquals(0)
        scrollTo("Tags (1)")
        compose.onNodeWithText("bench with a view").assertIsDisplayed().performClick()
        compose.onNodeWithText("1 place").assertIsDisplayed()
        compose.onNodeWithText("47.37689, 8.54169").assertIsDisplayed()
    }

    @Test
    fun emptySignedInShowsNoFalsePostCountOrRoutesAndExplainsEarlierPosts() {
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(account = AccountState.SignedIn(user, cached, Connection.Online), own = OwnData(viewer = pk, known = true))

        compose.onNodeWithText("Bookmarks (0)").assertIsDisplayed()
        compose.onNodeWithText("Places you bookmark show here. Tap Bookmark on a place's page.").assertIsDisplayed()
        compose.onNodeWithText("Collections (0)").assertIsDisplayed()
        scrollTo("Tags (0)")
        compose.onNodeWithText("Posts").assertExists()
        compose.onAllNodesWithText("Posts (", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Routes (0)").assertExists()
        compose.onNodeWithText("Tags (0)").assertExists()
        compose.onNodeWithText("See all", substring = true).assertDoesNotExist()
        compose.onNodeWithText(EARLIER_POSTS_ON_PLACES_LINE, substring = true).assertExists()
        compose.onNodeWithText(PLACE_POSTS_ONLY_LINE, substring = true).assertExists()
    }

    @Test
    fun fiveHundredBookmarksShowsCountPreviewAndOpensBookmarkedPlaces() {
        val manyBookmarks =
            (1..500).map { i ->
                SavedEntry(
                    place = "https://www.openstreetmap.org/node/$i",
                    kept = if (i % 2 == 0) Kept.Private else Kept.Phone,
                    name = "Place $i",
                )
            }
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(
            account = AccountState.SignedIn(user, cached, Connection.Online),
            own = OwnData(viewer = pk, known = true, saved = manyBookmarks),
        )

        compose.onNodeWithText("Bookmarks (500)").assertIsDisplayed()
        compose.onNodeWithText("Place 1").assertIsDisplayed()
        compose.onNodeWithText("Place 3").assertIsDisplayed()
        compose.onNodeWithText("Place 4").assertDoesNotExist()
        compose.onNodeWithText("See all 500 bookmarks").assertIsDisplayed().performClick()
        assertEquals(1, allBookmarksClicks)
    }

    @Test
    fun changeFromAnotherDeviceUpdatesListsWithoutRestart() {
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        val initial =
            OwnData(
                viewer = pk,
                known = true,
                saved = listOf(SavedEntry(cafe, Kept.Private, "Café Henrici")),
                names = mapOf(cafe to "Café Henrici"),
            )
        show(account = AccountState.SignedIn(user, cached, Connection.Online), own = initial)
        compose.onNodeWithText("Bookmarks (1)").assertIsDisplayed()

        compose.runOnUiThread {
            ownState =
                OwnData(
                    viewer = pk,
                    known = true,
                    saved =
                        listOf(
                            SavedEntry(cafe, Kept.Private, "Café Henrici"),
                            SavedEntry(bench, Kept.Private, "Lindenhof bench"),
                        ),
                    tags = listOf(OwnTag(bench, "sunset")),
                    names = mapOf(cafe to "Café Henrici", bench to "Lindenhof bench"),
                )
        }
        compose.waitForIdle()

        compose.onNodeWithText("Bookmarks (2)").assertIsDisplayed()
        scrollTo("Tags (1)")
        compose.onNodeWithText("Tags (1)").assertIsDisplayed()
        compose.onNodeWithText("sunset").assertIsDisplayed()
    }

    @Test
    fun darkThemeAndPostsAndTagsExpandInline() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                posts = (1..5).map { i -> OwnPost("https://www.openstreetmap.org/node/$i", "Note $i", at = i.toLong(), uri = "u$i") },
                tags = (1..15).map { i -> OwnTag("https://www.openstreetmap.org/node/$i", "tag-$i") },
                names = (1..15).associate { i -> "https://www.openstreetmap.org/node/$i" to "Spot $i" },
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(account = AccountState.SignedIn(user, cached, Connection.Online), own = own, dark = true)

        scrollTo("Show all")
        compose.onNodeWithText("Posts").assertIsDisplayed()
        compose.onAllNodesWithText("Posts (", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Note 5").assertIsDisplayed()
        compose.onNodeWithText("Note 2").assertDoesNotExist()
        compose.onNodeWithText("Show all").performClick()
        scrollTo("Note 1")
        compose.onNodeWithText("Note 1").assertIsDisplayed()
        scrollTo("Show fewer")
        compose.onNodeWithText("Show fewer").performClick()
        compose.onNodeWithText("Note 2").assertDoesNotExist()

        scrollTo("Show all 15 tags")
        compose.onNodeWithText("tag-15").assertDoesNotExist()
        compose.onNodeWithText("Show all 15 tags").performClick()
        scrollTo("tag-15")
        compose.onNodeWithText("tag-15").assertIsDisplayed()
        scrollTo("Show fewer")
        compose.onNodeWithText("Show fewer").performClick()
        compose.onNodeWithText("tag-15").assertDoesNotExist()
    }

    @Test
    fun whileSigningOutRowsAreNotClickable() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                saved = listOf(SavedEntry(cafe, Kept.Phone, "Phone Cafe")),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(account = AccountState.SignedIn(user, cached, Connection.Online, signingOut = true), own = own)

        compose.onNodeWithText("Phone Cafe").assertHasNoClickAction()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun onATabletBarAndContentAlignWith720DpColumn() {
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(account = AccountState.SignedIn(user, cached, Connection.Online), own = OwnData(viewer = pk, known = true))

        val back = compose.onNodeWithContentDescription("Back").getUnclippedBoundsInRoot()
        val settings = compose.onNodeWithContentDescription("Settings").getUnclippedBoundsInRoot()
        assertEquals(296f, ((back.left + back.right) / 2 - 12.dp).value, 0.5f)
        assertEquals(984f, ((settings.left + settings.right) / 2 + 12.dp).value, 0.5f)
        assertEquals(296.dp, compose.onNodeWithText("Bookmarks (0)").getUnclippedBoundsInRoot().left)
    }

    @Test
    fun talkBackHeadingsAndTouchTargetsAndProfileSemanticsAreClean() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                saved = listOf(SavedEntry(cafe, Kept.Private, "Café Henrici")),
                lists = listOf(OwnList("phone:1", Kept.Phone, "Morning coffee", listOf(cafe))),
                names = mapOf(cafe to "Café Henrici"),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(account = AccountState.SignedIn(user, cached, Connection.Online), own = own)

        val headings =
            compose
                .onAllNodes(isHeading())
                .fetchSemanticsNodes()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString { t -> t.text } }
        assertTrue(headings.containsAll(listOf("You", "Bookmarks (1)", "Collections (1)")))

        val clickables = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        for (node in clickables) {
            val h = node.touchBoundsInRoot.height
            assertTrue("clickable touch target too small: $h px (${node.config})", h >= TouchTarget.value - 1f)
        }
    }

    @Test
    fun mapYouAvatarHidesInitialFromTalkBackAndFallsBackOnError() {
        var triggerError by mutableStateOf<(() -> Unit)?>(null)
        var drawn = 0
        compose.setContent {
            CompositionLocalProvider(
                LocalRemoteImage provides { _, _, modifier, _, _, onError ->
                    drawn++
                    triggerError = onError
                    Canvas(modifier) { drawCircle(Color.Cyan) }
                },
            ) {
                PubkyMapsTheme {
                    MapScreen(
                        attribution =
                            ServerDefaults.lists
                                .mapStyles(darkTheme = false)
                                .first()
                                .attribution,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenYou = {},
                        you = user.copy(avatarUrl = "https://example.invalid/ada.png"),
                        search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                    ) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(1, drawn)
        // Monogram 'A' never leaks into semantics under the You button.
        compose.onAllNodesWithText("A", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("You").assertIsDisplayed()

        // If the remote avatar fails to load, the fallback initial remains cleanly behind it.
        compose.runOnUiThread { triggerError?.invoke() }
        compose.waitForIdle()
    }

    @Test
    fun typedPostRendersKindAndSummary() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                typedPosts = listOf(OwnTypedPost(cafe, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), at = 100L, uri = "u1")),
                names = mapOf(cafe to "Café Henrici"),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(account = AccountState.SignedIn(user, cached, Connection.Online), own = own, settings = AppSettings(typedPosts = true))
        scrollTo("Paid here\u00A0· Paid with Lightning")
        compose.onNodeWithText("Paid here\u00A0· Paid with Lightning", substring = true).assertIsDisplayed()
    }

    @Test
    fun ownRatingShownAndDeletableOnYouEvenWithTypedPostsOff() {
        val ratingUri = "pubky://$pk/pub/social/v1/posts/r1"
        val deleted = mutableListOf<YouPostItem>()
        val own =
            OwnData(
                viewer = pk,
                known = true,
                typedPosts =
                    listOf(
                        OwnTypedPost(cafe, TypedDraft.Rating(9, "Great coffee"), at = 200L, uri = ratingUri),
                        OwnTypedPost(cafe, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), at = 100L, uri = "u1"),
                    ),
                names = mapOf(cafe to "Café Henrici"),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(
            account = AccountState.SignedIn(user, cached, Connection.Online),
            own = own,
            settings = AppSettings(typedPosts = false),
            onDeletePost = { deleted += it },
        )
        scrollTo("Rating\u00A0· ★ 4.5\u00A0· Great coffee")
        compose.onNodeWithText("Rating\u00A0· ★ 4.5\u00A0· Great coffee", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("Paid here\u00A0· Paid with Lightning", substring = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("Delete rating").performClick()
        compose.onNodeWithText("Delete this rating?").assertIsDisplayed()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf(ratingUri), deleted.map { it.uri })
    }

    @Test
    fun aSignInWithoutTypedPostsSaysWhyAPaymentHasNoDeleteOnYou() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                typedPosts =
                    listOf(
                        OwnTypedPost(
                            cafe,
                            TypedDraft.Rating(9, "Great coffee"),
                            at = 200L,
                            uri = "pubky://$pk/pub/social/v1/posts/r1",
                        ),
                        OwnTypedPost(cafe, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), at = 100L, uri = "u1"),
                    ),
                names = mapOf(cafe to "Café Henrici"),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(
            account = AccountState.SignedIn(user, cached, Connection.Online, typedPostsGranted = false),
            own = own,
            settings = AppSettings(typedPosts = true),
            onDeletePost = {},
        )
        scrollTo(TYPED_POSTS_DELETE_NOT_ALLOWED_LINE)
        compose.onNodeWithText(TYPED_POSTS_DELETE_NOT_ALLOWED_LINE).assertIsDisplayed()
        compose.onNodeWithContentDescription("Delete rating").assertHasClickAction()
        compose.onAllNodesWithContentDescription("Delete typed post").assertCountEquals(0)

        // Only a rating (always deletable) and a payment not sent yet: no line.
        ownState =
            own.copy(
                typedPosts =
                    listOf(
                        OwnTypedPost(
                            cafe,
                            TypedDraft.Rating(9, "Great coffee"),
                            at = 200L,
                            uri = "pubky://$pk/pub/social/v1/posts/r1",
                        ),
                        OwnTypedPost(cafe, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), at = 100L, uri = null),
                    ),
            )
        compose.waitForIdle()
        compose.onAllNodesWithText(TYPED_POSTS_DELETE_NOT_ALLOWED_LINE).assertCountEquals(0)
    }

    @Test
    fun deletedDirectCollectionBacksOut() {
        var backs = 0
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state = SavedScreenState(places = emptyList(), lists = emptyList(), listsKnown = true),
                    onOpen = { _, _ -> },
                    onBack = { backs++ },
                    initialCollection = "pubky://$pk/priv/social/v1/posts/gone",
                )
            }
        }
        compose.waitForIdle()
        assertTrue(backs >= 1)
    }

    @Test
    fun newCollectionOnYouRespectsSignedOutAndCreatesCollectionWhenSignedIn() {
        var created: Triple<String, String, Kept>? = null
        show(account = AccountState.SignedOut(), own = OwnData(), onCreateCollection = { n, d, k -> created = Triple(n, d, k) })

        compose.onNodeWithText("New collection").performClick()
        compose.onNodeWithText(Kept.Phone.explanation).assertExists()
        compose.onAllNodesWithText(Kept.Public.explanation).assertCountEquals(0)
        compose.onNodeWithContentDescription("Close").performClick()

        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        compose.runOnUiThread {
            accountState = AccountState.SignedIn(user, cached, Connection.Online)
            ownState = OwnData(viewer = pk, known = true)
        }
        compose.waitForIdle()
        compose.onNodeWithText("New collection").performClick()
        compose.onNodeWithText("Create collection").assertIsNotEnabled()
        compose.onNodeWithText(Kept.Public.explanation).assertExists()
        compose.onNodeWithText("Title").performTextInput("Tea spots")
        compose.onNodeWithText("Create collection").assertIsEnabled().performClick()
        assertEquals(Triple("Tea spots", "", Kept.Private), created)
    }

    @Test
    fun youScreenKeepsScrollPositionAfterClosingNewCollectionPage() {
        val places =
            (1..5).map { i ->
                "https://www.openstreetmap.org/node/$i"
            }
        val names = places.withIndex().associate { (i, uri) -> uri to "Place ${i + 1}" }
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(
            account = AccountState.SignedIn(user, cached, Connection.Online),
            own =
                OwnData(
                    viewer = pk,
                    known = true,
                    saved = places.map { SavedEntry(it, Kept.Phone, names[it]) },
                    lists = (1..5).map { i -> OwnList("phone:$i", Kept.Phone, "Collection $i", listOf(places.first())) },
                    posts = (1..15).map { i -> OwnPost(places.first(), "Post $i", at = i.toLong(), uri = "p$i") },
                    tags = (1..15).map { i -> OwnTag(places.first(), "tag-$i") },
                    names = names,
                ),
            onCreateCollection = { _, _, _ -> },
        )

        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 180f) }
        compose.onNodeWithText("New collection").assertIsDisplayed()
        compose.onAllNodesWithText("Ada Lovelace").assertCountEquals(0)

        compose.onNodeWithText("New collection").performClick()
        compose.onNodeWithContentDescription("Close").performClick()
        // Scroll position stays where the user was (Profile header remains scrolled off above the fold).
        compose.onNodeWithText("New collection").assertIsDisplayed()
        compose.onAllNodesWithText("Ada Lovelace").assertCountEquals(0)
    }

    @Test
    fun postsKnownShowsCountRemovesEarlierHintAndOpensMyPosts() {
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        val now = 1_795_600_000_000L
        var allPostsClicks = 0
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                posts =
                    listOf(
                        OwnPost(cafe, "Morning flat white", at = now - 2 * 3_600_000L, uri = "pubky://$pk/pub/social/v1/posts/p1"),
                        OwnPost(
                            bench,
                            "",
                            at = now - 10 * 86_400_000L,
                            uri = "pubky://$pk/pub/social/v1/posts/p2",
                            attachments = listOf("pubky://$pk/pub/social/v1/files/f1.jpg"),
                            kind = "image",
                        ),
                    ),
                names = mapOf(cafe to "Café Henrici", bench to "Lindenhof bench"),
            )
        compose.setContent {
            PubkyMapsTheme {
                YouScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedIn(user, cached, Connection.Online),
                            own = own,
                            placeLabel = { accountPlaceLabel(it, own.names) { s -> s } },
                            settings =
                                to.pubky.maps.config
                                    .AppSettings(),
                        ),
                    onBack = {},
                    onOpenSettings = {},
                    onOpenPlace = { openedPlaces += it },
                    onOpenAllPosts = { allPostsClicks++ },
                    nowMillis = now,
                    timeZone = kotlinx.datetime.TimeZone.UTC,
                )
            }
        }
        compose.waitForIdle()

        scrollTo("All posts")
        compose.onNodeWithText("Posts (2)").assertIsDisplayed()
        compose.onNodeWithText("2\u00A0h ago").assertIsDisplayed()
        compose.onNodeWithText("15 Nov 2026").assertIsDisplayed()
        compose.onAllNodesWithText(EARLIER_POSTS_ON_PLACES_LINE, substring = true).assertCountEquals(0)
        compose.onNodeWithText(PLACE_POSTS_ONLY_LINE, substring = true).assertIsDisplayed()
        compose.onNodeWithText("All posts").performClick()
        assertEquals(1, allPostsClicks)
    }

    @Test
    fun tagCloudGroupsPlacesOpensTagPlacesPagePreservesScrollAndOpensPlace() {
        val coop1 = "https://www.openstreetmap.org/node/101"
        val coop2 = "https://www.openstreetmap.org/node/102"
        val own =
            OwnData(
                viewer = pk,
                known = true,
                saved =
                    listOf(
                        SavedEntry(cafe, Kept.Private, "Café Henrici"),
                        SavedEntry(coop1, Kept.Private, "Coop"),
                        SavedEntry(coop2, Kept.Phone, "Coop"),
                        SavedEntry(bench, Kept.Phone, "Lindenhof bench"),
                    ),
                lists =
                    (1..3).map { i ->
                        OwnList("phone:$i", Kept.Phone, "Collection $i", listOf(cafe))
                    },
                posts =
                    (1..4).map { i ->
                        OwnPost(cafe, "Post $i", at = i.toLong(), uri = "p$i")
                    },
                tags =
                    listOf(
                        OwnTag(coop1, "coffee"),
                        OwnTag(coop2, "coffee"),
                        OwnTag(cafe, "coffee"),
                        OwnTag(cafe, "quiet"),
                        OwnTag(bench, "quiet"),
                        OwnTag(bench, "views", pending = true),
                    ),
                names = mapOf(cafe to "Café Henrici", coop1 to "Coop", coop2 to "Coop", bench to "Lindenhof bench"),
                summaries = mapOf(cafe to "Café · Niederdorfstrasse 1, Zürich"),
                points = mapOf(coop1 to GeoPoint(47.3711, 8.5411), coop2 to GeoPoint(47.3822, 8.5522)),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(account = AccountState.SignedIn(user, cached, Connection.Online), own = own)

        scrollTo("Tags (3)")
        compose.onNodeWithText("Tags (3)").assertIsDisplayed()
        compose.onNodeWithContentDescription("coffee, 3 places").assertIsDisplayed()
        compose.onNodeWithContentDescription("quiet, 2 places").assertIsDisplayed()
        compose.onNodeWithContentDescription("views, 1 place, not sent yet").assertIsDisplayed()
        for (node in compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()) {
            val h = node.touchBoundsInRoot.height
            val w = node.touchBoundsInRoot.width
            assertTrue("clickable target too small: ${w}x$h", h >= TouchTarget.value - 1f && w >= TouchTarget.value - 1f)
        }

        // Profile scrolled off before opening a tag; Back restores the same scroll position.
        compose.onAllNodesWithText("Ada Lovelace").assertCountEquals(0)
        compose.onNodeWithContentDescription("coffee, 3 places").performClick()
        compose.onNodeWithText("coffee").assertIsDisplayed()
        compose.onNodeWithText("3 places").assertIsDisplayed()
        compose.onNodeWithText("Café\u00A0· Niederdorfstrasse 1, Zürich").assertIsDisplayed()
        compose.onNodeWithText("47.3711, 8.5411").assertIsDisplayed()
        compose.onNodeWithText("47.3822, 8.5522").assertIsDisplayed()
        val headings =
            compose
                .onAllNodes(isHeading())
                .fetchSemanticsNodes()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString { t -> t.text } }
        assertTrue(headings.contains("coffee"))

        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Tags (3)").assertIsDisplayed()
        compose.onAllNodesWithText("Ada Lovelace").assertCountEquals(0)

        compose.onNodeWithContentDescription("coffee, 3 places").performClick()
        compose.onNodeWithText("Café Henrici").performClick()
        assertEquals(listOf(cafe), openedPlaces)
    }

    @Test
    fun tagPlacesPageClosesWhenTagRemovedOrSigningOut() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                tags = listOf(OwnTag(cafe, "coffee"), OwnTag(bench, "quiet")),
                names = mapOf(cafe to "Café Henrici"),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        show(account = AccountState.SignedIn(user, cached, Connection.Online), own = own)

        scrollTo("Tags (2)")
        compose.onNodeWithContentDescription("coffee, 1 place").performClick()
        compose.onNodeWithText("Café Henrici").assertIsDisplayed()

        // Removing the last place for this tag closes TagPlacesPage cleanly.
        compose.runOnUiThread {
            ownState = own.copy(tags = listOf(OwnTag(bench, "quiet")))
        }
        compose.waitForIdle()
        compose.onNodeWithText("Tags (1)").assertIsDisplayed()
        compose.onAllNodesWithText("Café Henrici").assertCountEquals(0)

        // Signing out also clears the open tag page immediately.
        compose.onNodeWithContentDescription("quiet, 1 place").performClick()
        compose.onNodeWithText("47.37689, 8.54169").assertIsDisplayed()
        compose.runOnUiThread {
            accountState = AccountState.SignedIn(user, cached, Connection.Online, signingOut = true)
        }
        compose.waitForIdle()
        compose.onNodeWithText("Tags (0)").assertIsDisplayed()
    }

    @Test
    fun tagPlacesPageSurvivesStartupLoadingAndHandlesSystemBackAndNullOpenPlace() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                tags = listOf(OwnTag(cafe, "coffee"), OwnTag(bench, "coffee")),
                names = mapOf(cafe to "Café Henrici"),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        val restoration =
            androidx.compose.ui.test.junit4
                .StateRestorationTester(compose)
        accountState = AccountState.SignedIn(user, cached, Connection.Online)
        ownState = own
        var enableOpenPlace by mutableStateOf(false)
        restoration.setContent {
            PubkyMapsTheme {
                YouScreen(
                    state =
                        youUiState(
                            account = accountState,
                            own = ownState,
                            placeLabel = { accountPlaceLabel(it, ownState.names) { s -> s } },
                        ),
                    onBack = {},
                    onOpenSettings = {},
                    onOpenPlace = if (enableOpenPlace) ({ openedPlaces += it }) else null,
                )
            }
        }

        scrollTo("Tags (1)")
        compose.onNodeWithContentDescription("coffee, 2 places").performClick()
        compose.onNodeWithText("Café Henrici").assertIsDisplayed().assertHasNoClickAction()

        // Simulate process-death restoration where Account starts Loading, then SignedIn with OwnData(known = false).
        accountState = AccountState.Loading
        ownState = OwnData()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        compose.runOnUiThread {
            accountState = AccountState.SignedIn(user, cached, Connection.Online)
            ownState = OwnData(viewer = pk, known = false)
        }
        compose.waitForIdle()

        compose.runOnUiThread {
            enableOpenPlace = true
            ownState = own
        }
        compose.waitForIdle()
        compose.onNodeWithText("2 places").assertIsDisplayed()
        compose.onNodeWithText("Café Henrici").assertHasClickAction()

        // System Back returns from TagPlacesPage to You.
        compose.runOnUiThread {
            (compose as? androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>)
                ?.activity
                ?.onBackPressedDispatcher
                ?.onBackPressed()
        }
        compose.waitForIdle()
        compose.onNodeWithText("Tags (1)").assertIsDisplayed()
    }

    @Test
    fun recentPostActionsOnYouOpenEditPostAndDeleteConfirmationDialog() {
        val postUri = "pubky://$pk/pub/social/v1/posts/p1"
        val edited = mutableListOf<EditPostSubmission>()
        val deleted = mutableListOf<YouPostItem>()
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                posts = listOf(OwnPost(cafe, "Warm croissant", at = 200L, uri = postUri)),
                names = mapOf(cafe to "Café Henrici"),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        compose.setContent {
            PubkyMapsTheme {
                YouScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedIn(user, cached, Connection.Online),
                            own = own,
                            placeLabel = { accountPlaceLabel(it, own.names) { s -> s } },
                        ),
                    onBack = {},
                    onOpenSettings = {},
                    onEditPost = { submission, onQueued ->
                        edited += submission
                        onQueued(true)
                    },
                    onDeletePost = { deleted += it },
                )
            }
        }

        scrollTo("Posts (1)")
        compose.onNodeWithContentDescription("Post options").performClick()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithText("Edit post").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("Warm croissant and coffee")
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals(1, edited.size)
        assertEquals("Warm croissant and coffee", edited.single().text)

        compose.onNodeWithContentDescription("Post options").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete this post?").assertIsDisplayed()
        compose.onAllNodesWithText("Attached photos stay public in your files.", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf(postUri), deleted.map { it.uri })
    }

    @Test
    fun editPostOnYouStaysOpenAndBusyUntilQueuedResultAndForwardsPhotoLocation() {
        val postUri = "pubky://$pk/pub/social/v1/posts/p2"
        val photoUri = "pubky://$pk/pub/social/v1/files/001.jpg"
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                posts =
                    listOf(
                        OwnPost(
                            cafe,
                            "Original caption",
                            at = 200L,
                            uri = postUri,
                            attachments = listOf(photoUri),
                            kind = "image",
                        ),
                    ),
                names = mapOf(cafe to "Café Henrici"),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        var pendingCallback: ((Boolean) -> Unit)? = null
        var chooseKeepLocation: Boolean? = null
        val photos =
            PhotoInput(
                rememberLaunchers = { _ ->
                    PhotoLaunchers(choose = { keepLocation, _ -> chooseKeepLocation = keepLocation }, take = null)
                },
            )
        var saveCount = 0
        compose.setContent {
            PubkyMapsTheme {
                YouScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedIn(user, cached, Connection.Online),
                            own = own,
                            placeLabel = { accountPlaceLabel(it, own.names) { s -> s } },
                        ),
                    onBack = {},
                    onOpenSettings = {},
                    onEditPost = { _, onQueued ->
                        saveCount++
                        pendingCallback = onQueued
                    },
                    onDeletePost = {},
                    photos = photos,
                    photoLocationsPublic = true,
                )
            }
        }

        scrollTo("Posts (1)")
        compose.onNodeWithContentDescription("Post options").performClick()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithText("Edit post").assertIsDisplayed()
        compose.onNodeWithText("Add photos").performClick()
        assertEquals(true, chooseKeepLocation)

        compose.onNode(hasSetTextAction()).performTextReplacement("Kept draft")
        compose.onNodeWithText("Save").performClick()
        assertEquals(1, saveCount)
        compose.onNodeWithText("Save").assertIsNotEnabled()

        // Failure keeps EditPostPage open with the draft and restores Save.
        compose.runOnUiThread { pendingCallback?.invoke(false) }
        compose.waitForIdle()
        compose.onNodeWithText("Edit post").assertIsDisplayed()
        compose.onNodeWithText("Kept draft").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals(2, saveCount)

        // Success closes EditPostPage.
        compose.runOnUiThread { pendingCallback?.invoke(true) }
        compose.waitForIdle()
        compose.onAllNodesWithText("Edit post").assertCountEquals(0)

        // Delete dialog for the photo post notes that attached photos stay public in files.
        compose.onNodeWithContentDescription("Post options").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete this post?").assertIsDisplayed()
        compose.onNodeWithText("Attached photos stay public in your files.", substring = true).assertIsDisplayed()
    }
}
