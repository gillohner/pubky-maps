package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
import to.pubky.maps.account.AccountScreen
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routes.SavedRoute
import to.pubky.maps.routes.SavedRouteKind
import to.pubky.maps.routes.savedRouteFactsText
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.keepFactSeparators
import to.pubky.maps.write.Kept
import to.pubky.maps.write.ListChoice
import to.pubky.maps.write.ListPage
import to.pubky.maps.write.ListPageState
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.OwnTag
import to.pubky.maps.write.SavedEntry
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.you.YouScreen
import to.pubky.maps.you.youUiState

private const val RELATION = "https://www.openstreetmap.org/relation/1682248"
private const val RELATION_TEXT = "OpenStreetMap relation 1682248"
private const val COOP = "https://www.openstreetmap.org/node/1"
private const val COOP_LINE = "Supermarket · Bahnhofbrücke 1, 8001 Zürich"
private const val LONG_COLLECTION = "Coffee in the Altstadt and Niederdorf"

/**
 * At Android's largest font (200 %) on a phone, a row of the Account page, the Bookmarks page, its
 * Bookmarked places page and a collection's page shows a place's or collection's name and its
 * what-and-where line whole, on two lines, instead of cutting them at one line: a place the phone
 * knows no name for is told from another only by the number at the end of its name.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceRowsLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                PubkyMapsTheme { content() }
            }
        }
        compose.waitForIdle()
    }

    /** The text layout of every [text] on the screen. */
    private fun layoutsOf(text: String): List<TextLayoutResult> =
        compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().map { node ->
            val results = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            results.single()
        }

    /**
     * Each of the [times] rows showing [text] draws it whole, no line of it ending in "…", on more
     * than one line (on one, it would fit at 200 % and this would check nothing).
     */
    private fun assertWholeOnMoreLines(
        text: String,
        times: Int = 1,
    ) {
        val layouts = layoutsOf(text)
        assertEquals("rows showing $text", times, layouts.size)
        for (layout in layouts) {
            assertFalse("$text is cut", layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized))
            assertTrue("$text fits one line at 200 %, so this checks nothing", layout.lineCount > 1)
        }
    }

    private val user = AccountUser("8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo", "Ada Lovelace")

    @Composable
    private fun You() {
        val names = mapOf("https://www.openstreetmap.org/node/2405123" to "Café Henrici")
        val own =
            OwnData(
                viewer = user.publicKey,
                known = true,
                tags = listOf(OwnTag(RELATION, "quiet")),
                saved =
                    listOf(
                        SavedEntry("https://www.openstreetmap.org/node/2405123", Kept.Private, "Café Henrici"),
                        SavedEntry(RELATION, Kept.Private, null),
                    ),
                names = names,
            )
        YouScreen(
            state =
                youUiState(
                    account =
                        AccountState.SignedIn(
                            user,
                            CachedAccount(
                                publicKey = user.publicKey,
                                name = user.name,
                                refreshedAt = 1,
                                tags = listOf(CachedTag("/pub/social/v1/tags/1.json", RELATION, "quiet", 1)),
                                bookmarks =
                                    listOf(
                                        CachedBookmark("/priv/social/v1/bookmarks/a.json", "https://www.openstreetmap.org/node/2405123"),
                                        CachedBookmark("/priv/social/v1/bookmarks/b.json", RELATION),
                                    ),
                            ),
                            Connection.Online,
                        ),
                    own = own,
                    placeLabel = { place -> accountPlaceLabel(place, names, normalize = { it }) },
                ),
            onBack = {},
            onOpenSettings = {},
            onOpenAccount = {},
            onOpenPlace = {},
        )
    }

    @Composable
    private fun Account() {
        AccountScreen(
            state =
                AccountState.SignedIn(
                    user,
                    CachedAccount(
                        publicKey = user.publicKey,
                        name = user.name,
                        refreshedAt = 1,
                        tags = emptyList(),
                        bookmarks = emptyList(),
                    ),
                    Connection.Online,
                ),
            ringOnThisPhone = false,
            onSignIn = {},
            onOpenRing = {},
            onCancelSignIn = {},
            onRefresh = {},
            onSignOut = {},
            onBack = {},
        )
    }

    private val collection =
        OwnList("phone:1", Kept.Phone, LONG_COLLECTION, listOf(RELATION, COOP), names = mapOf(COOP to "Coop"))

    @Composable
    private fun Bookmarks() {
        SavedScreen(
            SavedScreenState(
                places =
                    listOf(
                        SavedRow(RELATION, null, Kept.Private),
                        SavedRow(COOP, "Coop", Kept.Private, point = GeoPoint(47.37586, 8.54253), summary = COOP_LINE),
                    ),
                lists = listOf(collection),
                summaries = mapOf(COOP to COOP_LINE),
                signedIn = true,
            ),
            onOpen = { _, _ -> },
            onBack = {},
            // The page's GPX icon and Show on map button in the shots, as on the phone.
            onShareFile = {},
            onShowBookmarksOnMap = {},
        )
    }

    @Test
    fun theYouPageShowsAPlaceWithoutANameWhole() {
        show { You() }
        // In Bookmarks first.
        assertWholeOnMoreLines(RELATION_TEXT, times = 1)
        // Then scroll to Tags, open the tag's places page, and verify RELATION_TEXT draws whole there.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("quiet"))
        compose.onNodeWithText("quiet").performClick()
        compose.waitForIdle()
        val layouts = layoutsOf(RELATION_TEXT)
        assertTrue("expected TagPlacesPage showing $RELATION_TEXT", layouts.isNotEmpty())
        for (layout in layouts) {
            assertFalse("$RELATION_TEXT is cut", layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized))
            assertTrue("$RELATION_TEXT fits one line at 200 %, so this checks nothing", layout.lineCount > 1)
        }
    }

    @Test
    fun theBookmarksPageShowsACollectionsLongNameWhole() {
        show { Bookmarks() }
        assertWholeOnMoreLines(LONG_COLLECTION)
    }

    @Test
    fun theBookmarksPageShowsBookmarkedPlacesWholeWhenNarrow() {
        show {
            Box(Modifier.width(360.dp)) {
                Bookmarks()
            }
        }
        assertWholeOnMoreLines("Bookmarked places")
    }

    @Test
    fun theNewCollectionHeaderStacksCancelBelowWhenNarrowAtLargeFont() {
        val state =
            ListPageState(
                placeName = "Conditorei Schober",
                lists = listOf(ListChoice(collection, holds = true)),
                newOpen = true,
            )
        show {
            Box(Modifier.width(280.dp)) {
                ListPage(state, {}, {}, {}, {}, {}, {}, {})
            }
        }
        val titleLayout = layoutsOf("New collection").single()
        assertFalse(
            "New collection is cut",
            titleLayout.didOverflowHeight || (0 until titleLayout.lineCount).any(titleLayout::isLineEllipsized),
        )
        assertEquals("New collection should get full width on 280 dp at 200 %", 1, titleLayout.lineCount)
        val titleBounds = compose.onNodeWithText("New collection").fetchSemanticsNode().boundsInRoot
        val cancelBounds = compose.onNode(hasText("Cancel") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val rootBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("Cancel ($cancelBounds) should sit below New collection ($titleBounds)", cancelBounds.top >= titleBounds.bottom)
        assertTrue("Cancel ($cancelBounds) should stay inside root ($rootBounds)", cancelBounds.right <= rootBounds.right + 0.5f)
    }

    @Test
    fun theNewCollectionHeaderStacksCancelAtEndInNarrowRtlAtLargeFont() {
        val state =
            ListPageState(
                placeName = "Conditorei Schober",
                lists = listOf(ListChoice(collection, holds = true)),
                newOpen = true,
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    Box(Modifier.width(220.dp)) {
                        ListPage(state, {}, {}, {}, {}, {}, {}, {})
                    }
                }
            }
        }
        compose.waitForIdle()
        val titleLayout = layoutsOf("New collection").single()
        assertFalse(
            "New collection is cut in RTL",
            titleLayout.didOverflowHeight || (0 until titleLayout.lineCount).any(titleLayout::isLineEllipsized),
        )
        val titleBounds = compose.onNodeWithText("New collection").fetchSemanticsNode().boundsInRoot
        val cancelBounds = compose.onNode(hasText("Cancel") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val rootBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("Cancel ($cancelBounds) should sit below New collection ($titleBounds) in RTL", cancelBounds.top >= titleBounds.bottom)
        assertTrue("Cancel ($cancelBounds) should stay inside root ($rootBounds) in RTL", cancelBounds.left >= rootBounds.left - 0.5f)
        assertTrue(
            "Cancel ($cancelBounds) should align to the visual end (left) in RTL ($rootBounds)",
            cancelBounds.left - rootBounds.left < rootBounds.right - cancelBounds.right && cancelBounds.right < titleBounds.right - 0.5f,
        )
    }

    @Test
    fun theNewCollectionHeaderKeepsCancelBesideAtNormalFont() {
        val state =
            ListPageState(
                placeName = "Conditorei Schober",
                lists = listOf(ListChoice(collection, holds = true)),
                newOpen = true,
            )
        compose.setContent {
            PubkyMapsTheme {
                ListPage(state, {}, {}, {}, {}, {}, {}, {})
            }
        }
        compose.waitForIdle()
        val titleLayout = layoutsOf("New collection").single()
        assertEquals(1, titleLayout.lineCount)
        val titleBounds = compose.onNodeWithText("New collection").fetchSemanticsNode().boundsInRoot
        val cancelBounds = compose.onNode(hasText("Cancel") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        assertTrue("Cancel ($cancelBounds) should sit beside New collection ($titleBounds)", cancelBounds.top < titleBounds.bottom)
        assertTrue("New collection ($titleBounds) should end before Cancel ($cancelBounds)", titleBounds.right <= cancelBounds.left + 0.5f)
    }

    @Test
    fun theBookmarkedPlacesPageShowsANameAndItsLineWhole() {
        show { Bookmarks() }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        assertWholeOnMoreLines(RELATION_TEXT)
        assertWholeOnMoreLines(keepFactSeparators(COOP_LINE))
    }

    @Test
    fun aCollectionsPageShowsANameAndItsLineWhole() {
        show { Bookmarks() }
        compose.onNodeWithText(LONG_COLLECTION).performClick()
        compose.waitForIdle()
        assertWholeOnMoreLines(RELATION_TEXT)
        assertWholeOnMoreLines(keepFactSeparators(COOP_LINE))
    }

    @Test
    fun bookmarkedPlacesLargeFontPhoneLight() {
        show { Bookmarks() }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/write-saved-bookmarks-open-large-font-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun bookmarkedPlacesLargeFontPhoneDark() {
        show { Bookmarks() }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/write-saved-bookmarks-open-large-font-phone-dark.png")
    }

    @Test
    fun signedInLargeFontPhoneLight() {
        show { Account() }
        compose.onRoot().captureRoboImage("screenshots/signed-in-large-font-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun signedInLargeFontPhoneDark() {
        show { Account() }
        compose.onRoot().captureRoboImage("screenshots/signed-in-large-font-phone-dark.png")
    }

    @Test
    fun theAccountPageShowsALongProfileNameWhole() {
        val longName = "Maximilian Mustermann-Zürich"
        val longUser = user.copy(name = longName)
        show {
            AccountScreen(
                state =
                    AccountState.SignedIn(
                        longUser,
                        CachedAccount(
                            publicKey = longUser.publicKey,
                            name = longUser.name,
                            refreshedAt = 1,
                            tags = emptyList(),
                            bookmarks = emptyList(),
                        ),
                        Connection.Online,
                    ),
                ringOnThisPhone = false,
                onSignIn = {},
                onOpenRing = {},
                onCancelSignIn = {},
                onRefresh = {},
                onSignOut = {},
                onBack = {},
            )
        }
        assertWholeOnMoreLines(longName)
    }

    @Test
    fun theYouPageShowsRouteFactsAndSeeAllRowsWhole() {
        val r1 =
            SavedRoute(
                id = "r1",
                name = "Uetliberg & Felsenegg",
                kind = SavedRouteKind.Track,
                meters = 123_400.0,
                seconds = 38_100.0,
                climbUpMeters = 1468.0,
                climbDownMeters = 1230.0,
                savedAt = 400L,
            )
        val manyRoutes =
            listOf(r1) +
                (2..120).map { i ->
                    SavedRoute(
                        id = "r$i",
                        name = "Route $i",
                        kind = SavedRouteKind.Track,
                        meters = 1800.0,
                        savedAt = (400 - i).toLong(),
                    )
                }
        val manyBookmarks =
            (1..120).map { i ->
                SavedEntry("https://www.openstreetmap.org/node/$i", Kept.Private, "Place $i")
            }
        val manyCollections =
            (1..120).map { i ->
                OwnList("phone:$i", Kept.Phone, "Collection $i", listOf(COOP))
            }
        val manyPosts =
            (1..120).map { i ->
                OwnPost(
                    place = COOP,
                    text = "Note $i",
                    at = (1_795_600_000_000L - i * 1_000L),
                    uri = "pubky://${user.publicKey}/pub/social/v1/posts/p$i",
                )
            }
        val own =
            OwnData(
                viewer = user.publicKey,
                known = true,
                postsKnown = true,
                saved = manyBookmarks,
                lists = manyCollections,
                posts = manyPosts,
                names = mapOf(COOP to "Coop"),
            )
        val routeFacts = savedRouteFactsText(r1)
        show {
            Box(Modifier.width(360.dp)) {
                YouScreen(
                    state =
                        youUiState(
                            account =
                                AccountState.SignedIn(
                                    user,
                                    CachedAccount(
                                        publicKey = user.publicKey,
                                        name = user.name,
                                        refreshedAt = 1,
                                        tags = emptyList(),
                                        bookmarks = emptyList(),
                                    ),
                                    Connection.Online,
                                ),
                            own = own,
                            placeLabel = { place -> accountPlaceLabel(place, own.names, normalize = { it }) },
                            savedRoutes = manyRoutes,
                        ),
                    onBack = {},
                    onOpenSettings = {},
                    onOpenAllBookmarks = {},
                    onOpenAllCollections = {},
                    onOpenAllPosts = {},
                    onOpenRoute = {},
                    onOpenAllRoutes = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("See all 120 bookmarks"))
        assertWholeOnMoreLines("See all 120 bookmarks")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("See all 120 collections"))
        assertWholeOnMoreLines("See all 120 collections")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(routeFacts))
        assertWholeOnMoreLines(routeFacts)
    }

    @Test
    fun youRoutesLargeFontPhoneLight() {
        val r1 =
            SavedRoute(
                id = "r1",
                name = "Uetliberg & Felsenegg",
                kind = SavedRouteKind.Track,
                meters = 123_400.0,
                seconds = 38_100.0,
                climbUpMeters = 1468.0,
                climbDownMeters = 1230.0,
                savedAt = 400L,
            )
        val routes =
            listOf(
                r1,
                SavedRoute(
                    id = "r2",
                    name = "To Kunsthaus Zürich by bike",
                    kind = SavedRouteKind.Planned,
                    mode = TravelMode.Bike,
                    meters = 2400.0,
                    seconds = 540.0,
                    savedAt = 300L,
                ),
                SavedRoute(id = "r3", name = "Lindenhof loop", kind = SavedRouteKind.Track, meters = 1800.0, savedAt = 200L),
                SavedRoute(id = "r4", name = "Lakefront walk", kind = SavedRouteKind.Track, meters = 3200.0, savedAt = 100L),
            )
        show {
            YouScreen(
                state =
                    youUiState(
                        account = AccountState.SignedOut(),
                        own = OwnData(),
                        placeLabel = { it },
                        savedRoutes = routes,
                    ),
                onBack = {},
                onOpenSettings = {},
                onOpenRoute = {},
                onOpenAllRoutes = {},
            )
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("See all 4 routes"))
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/you-routes-large-font-phone-light.png")
    }

    @Test
    fun theYouPageShowsPostDateWholeWhenNarrow() {
        val now = 1_795_600_000_000L
        val manyPosts =
            (1..10).map { i ->
                OwnPost(
                    place = COOP,
                    text = "Good coffee $i",
                    at = now - 10 * 86_400_000L,
                    uri = "pubky://${user.publicKey}/pub/social/v1/posts/p$i",
                )
            }
        val manyRoutes =
            (1..10).map { i ->
                SavedRoute(
                    id = "r$i",
                    name = "Route $i",
                    kind = SavedRouteKind.Track,
                    meters = 1800.0,
                    savedAt = (100 - i).toLong(),
                )
            }
        val own =
            OwnData(
                viewer = user.publicKey,
                known = true,
                postsKnown = true,
                posts = manyPosts,
                names = mapOf(COOP to "Coop"),
            )
        show {
            Box(Modifier.width(210.dp)) {
                YouScreen(
                    state =
                        youUiState(
                            account =
                                AccountState.SignedIn(
                                    user,
                                    CachedAccount(
                                        publicKey = user.publicKey,
                                        name = user.name,
                                        refreshedAt = 1,
                                        tags = emptyList(),
                                        bookmarks = emptyList(),
                                    ),
                                    Connection.Online,
                                ),
                            own = own,
                            placeLabel = { place -> accountPlaceLabel(place, own.names, normalize = { it }) },
                            savedRoutes = manyRoutes,
                        ),
                    onBack = {},
                    onOpenSettings = {},
                    onOpenAllPosts = {},
                    onOpenAllRoutes = {},
                    onEditPost = { _, _ -> },
                    onDeletePost = {},
                    nowMillis = now,
                    timeZone = kotlinx.datetime.TimeZone.UTC,
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("15 Nov 2026"))
        assertWholeOnMoreLines("15 Nov 2026", times = 3)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("See all 10 posts"))
        assertWholeOnMoreLines("See all 10 posts")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("See all 10 routes"))
        assertWholeOnMoreLines("See all 10 routes")
    }
}
