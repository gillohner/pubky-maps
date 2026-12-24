package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapPlacesFallback
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlacePart
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTag
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.OwnPost

private const val PHONE_LIGHT = "w412dp-h915dp-notnight-mdpi"
private const val PHONE_DARK = "w412dp-h915dp-night-mdpi"
private const val TABLET_LIGHT = "w1280dp-h800dp-notnight-mdpi"
private const val TABLET_DARK = "w1280dp-h800dp-night-mdpi"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceFallbackTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "620 m",
        )

    private val ref =
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/42",
            name = "Café Schober",
            point = GeoPoint(47.3724, 8.5442),
            osm = OsmId(OsmType.Node, 42),
            source = PlaceSource.Map,
            category = "Café",
        )

    private val followedPage =
        PlacePageState(
            place = ref,
            social =
                PlaceSocial(
                    tags = listOf(PlaceTag("pastries", 1, listOf("alice"), mine = false)),
                    resourceIds = emptyList(),
                    replyCount = 1,
                    embedCount = 0,
                ),
            people = mapOf("alice" to PlacePerson("alice", "Alice", null, followed = true)),
            posts =
                listOf(
                    PlacePost(
                        "pubky://alice/pub/social/v1/posts/p1",
                        "alice",
                        "note",
                        "Warm croissants",
                        1_795_597_920_000,
                        emptyList(),
                    ),
                ),
            loading = emptySet(),
            failed = setOf(PlacePart.Card, PlacePart.Social, PlacePart.Posts),
            followedFallback = true,
        )

    private val plainActions =
        PlacePageActions(
            onClose = {},
            onShare = {},
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
        )

    @Test
    fun followedFallbackPageShowsNoteAndFollowedCredit() {
        compose.setContent {
            PubkyMapsTheme {
                PlacePanel(followedPage, context, plainActions)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Showing tags and posts from people you follow (no place card).").assertExists()
        compose.onNodeWithText("Tags and posts: Pubky (people you follow)").assertExists()
    }

    @Test
    fun pinakesDownWithNexusUpShowsMissingCardNote() {
        val page =
            PlacePageState(
                place = ref,
                social = followedPage.social,
                people = followedPage.people,
                posts = followedPage.posts,
                loading = emptySet(),
                failed = setOf(PlacePart.Card),
            )
        compose.setContent {
            PubkyMapsTheme {
                PlacePanel(page, context, plainActions)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Showing tags and posts (no place card).").assertExists()
        compose.onNodeWithText("Tags and posts: Pubky (Nexus)").assertExists()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-notnight-mdpi")
    fun offlineNotesRespectLineLimitsAt360dp() {
        val kept = KeptDetails(mapOf("phone" to "+41 44 000 00 00"), fetchedAt = 1_795_510_000_000)
        val savedCopyCases =
            listOf(
                followedPage.copy(keptDetails = kept) to "Place details are from 24 Nov, 08:46.",
                followedPage.copy(failed = setOf(PlacePart.Social, PlacePart.Posts), savedAt = 1_795_597_920_000) to
                    "Some of this is from 25 Nov, 09:12.",
                followedPage.copy(
                    social = PlaceSocial(emptyList(), emptyList(), 0, 0),
                    posts = emptyList(),
                    failed = setOf(PlacePart.Card),
                    followedFallback = false,
                    keptDetails = kept,
                ) to "Offline: showing the copy from 24 Nov, 08:46.",
                followedPage.copy(
                    failed = setOf(PlacePart.Card),
                    followedFallback = false,
                    keptDetails = kept,
                ) to "Place details are from 24 Nov, 08:46.",
            )
        val unsavedCases =
            listOf(
                followedPage to "Showing tags and posts from people you follow (no place card).",
                followedPage.copy(failed = setOf(PlacePart.Social, PlacePart.Posts)) to
                    "Showing tags and posts from people you follow. Those of others could not load.",
                PlacePageState(place = ref, loading = setOf(PlacePart.Social, PlacePart.Posts), failed = setOf(PlacePart.Card)) to
                    "Loading tags and posts (no place card).",
                PlacePageState(
                    place = ref,
                    loading = setOf(PlacePart.Social, PlacePart.Posts),
                    failed = setOf(PlacePart.Social, PlacePart.Posts),
                ) to "Checking people you follow for tags and posts.",
                PlacePageState(
                    place = ref,
                    social = PlaceSocial(emptyList(), emptyList(), 0, 0),
                    loading = emptySet(),
                    failed = setOf(PlacePart.Card),
                ) to "Place card could not load.",
                followedPage.copy(failed = setOf(PlacePart.Card), followedFallback = false) to
                    "Showing tags and posts (no place card).",
                PlacePageState(place = ref, loading = emptySet(), failed = setOf(PlacePart.Social, PlacePart.Posts)) to
                    "Tags and posts could not load.",
            )

        var currentPage by mutableStateOf(savedCopyCases.first().first)
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.width(360.dp)) {
                    PlaceSections(currentPage, context, plainActions)
                }
            }
        }

        fun checkLineCount(
            page: PlacePageState,
            expected: String,
            maxLines: Int,
        ) {
            currentPage = page
            compose.waitForIdle()
            val node = compose.onNodeWithText(expected, useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            assertEquals("Expected one layout result for $expected", 1, layouts.size)
            assertTrue(
                "Expected <= $maxLines line(s) at 360 dp for '$expected', got ${layouts.first().lineCount}",
                layouts.first().lineCount <= maxLines,
            )
        }

        savedCopyCases.forEach { (page, expected) -> checkLineCount(page, expected, maxLines = 1) }
        unsavedCases.forEach { (page, expected) -> checkLineCount(page, expected, maxLines = 2) }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun keptDetailsStayAtSameHeightOnHalfSheetWhenNexusAnswersEmpty() {
        val keptDetails =
            KeptDetails(
                mapOf(
                    "opening_hours" to "Mo-Fr 08:00-18:30; Sa 08:00-17:00",
                    "phone" to "+41 44 000 00 00",
                    "website" to "https://www.example.test",
                ),
                fetchedAt = 1_795_510_000_000,
            )
        val offlineOnMain =
            PlacePageState(
                place = ref,
                loading = emptySet(),
                failed = setOf(PlacePart.Card, PlacePart.Social, PlacePart.Posts),
                locality = "Altstadt, Zürich",
                keptDetails = keptDetails,
            )
        val offlineNexusEmpty =
            offlineOnMain.copy(
                social = PlaceSocial(emptyList(), emptyList(), 0, 0),
                failed = setOf(PlacePart.Card),
            )

        var shownPage by mutableStateOf(offlineOnMain)
        compose.setContent {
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
                    onOpenSettings = {},
                    placePage =
                        PlacePageSlot(
                            full = false,
                            sheet = { frame -> PlaceSheet(shownPage, context, plainActions, SheetStop.Half, {}, frame) },
                            panel = { modifier -> PlacePanel(shownPage, context, plainActions, modifier) },
                        ),
                ) { Placeholder() }
            }
        }
        compose.waitForIdle()
        val mainHoursBounds = compose.onNodeWithText("Today: 08:00–18:30").getBoundsInRoot()
        val mainPhoneBounds = compose.onNodeWithText("+41 44 000 00 00").getBoundsInRoot()

        shownPage = offlineNexusEmpty
        compose.waitForIdle()
        compose.onNodeWithText("Offline: showing the copy from 24 Nov, 08:46.").assertExists()
        assertEquals(mainHoursBounds.top, compose.onNodeWithText("Today: 08:00–18:30").getBoundsInRoot().top)
        assertEquals(mainPhoneBounds.top, compose.onNodeWithText("+41 44 000 00 00").getBoundsInRoot().top)
        assertEquals(mainPhoneBounds.bottom, compose.onNodeWithText("+41 44 000 00 00").getBoundsInRoot().bottom)
    }

    @Test
    fun missingServicesPanelShowsPinakesFallbackDetail() {
        compose.setContent {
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
                    onOpenSettings = {},
                    missing = setOf(ServicePart.Pinakes),
                    pinakesFallback = MapPlacesFallback.Followed,
                    layers = MapLayersUi(MapLayerChoice.atStart()),
                    controls = MapControlsUi(connected = true),
                ) { Placeholder() }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(ServicePart.Pinakes.missingText).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Showing places from people you follow (no cards or other users' places)").assertExists()
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun signedInPostsShowSharePromptFollowedAndOwnInDateOrderAndEndSkeletons() {
        val mixedOwn =
            OwnPlace(
                tags = emptyList(),
                saved = emptyList(),
                lists = emptyList(),
                posts =
                    listOf(
                        OwnPost(ref.uri, "Own newer", 1_795_600_000_000, uri = "pubky://me/pub/social/v1/posts/n1"),
                        OwnPost(ref.uri, "Own older", 1_795_590_000_000, uri = "pubky://me/pub/social/v1/posts/n2"),
                    ),
                photos = emptyList(),
            )
        val emptyOwn =
            OwnPlace(
                tags = emptyList(),
                saved = emptyList(),
                lists = emptyList(),
                posts = emptyList(),
                photos = emptyList(),
            )

        fun writesFor(own: OwnPlace) =
            PlaceWriteActions(
                own = own,
                viewer = "me",
                onToggleSave = {},
                onTag = {},
                onToggleTag = {},
                onPost = {},
                onPhoto = {},
                onAddToList = {},
            )

        var shownPage by mutableStateOf(
            followedPage.copy(
                viewer = "me",
                people =
                    followedPage.people + ("me" to PlacePerson("me", "Me", avatarUrl = null, followed = false)),
            ),
        )
        var shownWrites by mutableStateOf(writesFor(mixedOwn))
        compose.setContent {
            PubkyMapsTheme {
                PlacePanel(shownPage, context, plainActions.copy(writes = shownWrites))
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Posts").assertExists()
        compose.onNodeWithText("Share your experience").assertExists()
        val newerTop = compose.onNodeWithText("Own newer").getBoundsInRoot().top
        val followedTop = compose.onNodeWithText("Warm croissants").getBoundsInRoot().top
        val olderTop = compose.onNodeWithText("Own older").getBoundsInRoot().top
        assertTrue("Own newer ($newerTop) should appear before followed post ($followedTop)", newerTop < followedTop)
        assertTrue("Followed post ($followedTop) should appear before own older ($olderTop)", followedTop < olderTop)

        shownPage =
            PlacePageState(
                place = ref,
                viewer = "me",
                loading = emptySet(),
                failed = setOf(PlacePart.Card, PlacePart.Social, PlacePart.Posts),
                followedFallback = false,
            )
        shownWrites = writesFor(emptyOwn)
        compose.waitForIdle()
        compose.onNodeWithText("Posts").assertExists()
        compose.onNodeWithText("Share your experience").assertExists()
        assertEquals(0, compose.onAllNodesWithContentDescription("Loading").fetchSemanticsNodes().size)
    }

    @Composable
    private fun Placeholder() {
        val dark = isSystemInDarkTheme()
        Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)), contentAlignment = Alignment.Center) {
            Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
        }
    }

    private fun captureFollowedPlace(file: String) {
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = isSystemInDarkTheme())
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenSettings = {},
                    placePage =
                        PlacePageSlot(
                            full = false,
                            sheet = { frame -> PlaceSheet(followedPage, context, plainActions, SheetStop.Half, {}, frame) },
                            panel = { modifier -> PlacePanel(followedPage, context, plainActions, modifier) },
                        ),
                ) { Placeholder() }
            }
        }
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/$file.png")
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun followedFallbackPhoneLight() = captureFollowedPlace("place-followed-fallback-phone-light")

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun followedFallbackPhoneDark() = captureFollowedPlace("place-followed-fallback-phone-dark")

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun followedFallbackTabletLight() = captureFollowedPlace("place-followed-fallback-tablet-light")

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun followedFallbackTabletDark() = captureFollowedPlace("place-followed-fallback-tablet-dark")
}
