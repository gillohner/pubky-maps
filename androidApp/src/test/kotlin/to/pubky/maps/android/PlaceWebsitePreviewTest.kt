package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.LocalRemoteImageSizeObserver
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePhoto
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.WebsitePreview
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class PlaceWebsitePreviewTest {
    @get:Rule
    val compose = createComposeRule()

    private val ref =
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/12345",
            name = "Hotel Schweizerhof Luzern",
            point = GeoPoint(47.0539, 8.3124),
            osm = OsmId(OsmType.Node, 12345),
            source = PlaceSource.Map,
            address = "Schweizerhofquai 3, 6002 Luzern",
            category = "Hotel",
        )

    private val context =
        PlacePageContext(
            now = LocalDateTime(2026, 12, 25, 13, 0),
            nowMillis = 1_798_203_600_000L,
            timeZone = TimeZone.of("Europe/Zurich"),
            language = "en",
            distance = "350 m",
        )

    private val websiteUrl = "https://www.schweizerhof-luzern.ch/"

    private val preview =
        WebsitePreview(
            url = websiteUrl,
            siteName = "Hotel Schweizerhof Luzern",
            text = "Five-star luxury hotel directly on Lake Lucerne.",
            imageUrl = "https://www.schweizerhof-luzern.ch/hero.jpg",
        )

    private val pageWithWebsite =
        PlacePageState(
            place = ref,
            keptDetails = KeptDetails(mapOf("website" to websiteUrl), fetchedAt = 1_000L),
            loading = emptySet(),
        )

    @Test
    fun websitePreviewLoadsOnlyOnceScrolledIntoView() {
        val visibleCalls = mutableListOf<String>()
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalRemoteImage provides { _, _, modifier, _, _, _ -> Box(modifier) }) {
                    Column(Modifier.width(412.dp).verticalScroll(rememberScrollState())) {
                        // Push Details below the 915 dp viewport.
                        Spacer(Modifier.fillMaxWidth().height(1100.dp))
                        PlaceSections(
                            pageWithWebsite,
                            context,
                            PlacePageActions(
                                onClose = {},
                                onShare = null,
                                openIn = emptyList(),
                                onOpenIn = {},
                                onOpenLink = {},
                                onLoadMorePosts = {},
                                onWebsitePreviewVisible = { visibleCalls += it },
                            ),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), visibleCalls)

        compose.onNodeWithText("www.schweizerhof-luzern.ch").performScrollTo()
        compose.waitForIdle()
        assertEquals(listOf(websiteUrl), visibleCalls)
    }

    @Test
    fun previewCardOpensWebsiteAndFillsPhotoStripOnlyWhenNoOtherPhotoExists() {
        val opened = mutableListOf<String>()
        var page by mutableStateOf(pageWithWebsite.copy(websitePreview = preview))
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalRemoteImage provides { _, _, modifier, _, _, _ -> Box(modifier) }) {
                    Column(Modifier.width(412.dp).verticalScroll(rememberScrollState())) {
                        PlaceSections(
                            page,
                            context,
                            PlacePageActions(
                                onClose = {},
                                onShare = null,
                                openIn = emptyList(),
                                onOpenIn = {},
                                onOpenLink = { opened += it },
                                onLoadMorePosts = {},
                            ),
                        )
                    }
                }
            }
        }
        // Photo strip credit and preview card both appear when no other photo exists.
        compose.onNodeWithText("Photo: Hotel Schweizerhof Luzern").assertIsDisplayed().performClick()
        compose
            .onNodeWithText("Five-star luxury hotel directly on Lake Lucerne.")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(listOf(websiteUrl, websiteUrl), opened)

        // When a card photo or Pubky photo exists, the website's photo does not fill the photo strip.
        page =
            page.copy(
                card =
                    PlaceCardInfo(
                        id = "c1",
                        uri = ref.uri,
                        name = ref.name,
                        type = "Hotel",
                        category = null,
                        address = null,
                        lat = null,
                        lon = null,
                        description = null,
                        image = "https://example.invalid/place.jpg",
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = emptyList(),
                        collections = 0,
                        facts = mapOf("website" to websiteUrl),
                    ),
                photos = listOf(PlacePhoto("author", "https://example.invalid/1.jpg", "https://example.invalid/1-feed.jpg")),
            )
        compose.waitForIdle()
        compose.onAllNodesWithText("Photo: Hotel Schweizerhof Luzern").assertCountEquals(0)
    }

    @Test
    fun genericDecodedImageSizeDropsImageFromBothStripAndEmptyCard() {
        val textFreePreview = preview.copy(text = null, imageUrl = "https://www.schweizerhof-luzern.ch/tracker.png")
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(
                    LocalRemoteImage provides { url, _, modifier, _, _, _ ->
                        val sizeObserver = LocalRemoteImageSizeObserver.current
                        SideEffect { sizeObserver?.invoke(url, 1f, 1f) }
                        Box(modifier)
                    },
                ) {
                    Column(Modifier.width(412.dp).verticalScroll(rememberScrollState())) {
                        PlaceSections(
                            pageWithWebsite.copy(websitePreview = textFreePreview),
                            context,
                            PlacePageActions(
                                onClose = {},
                                onShare = null,
                                openIn = emptyList(),
                                onOpenIn = {},
                                onOpenLink = {},
                                onLoadMorePosts = {},
                            ),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("Photo: Hotel Schweizerhof Luzern").assertCountEquals(0)
        // With no text and the generic image dropped, the preview card disappears too (only the URL row remains).
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Text, emptyList())).assertCountEquals(0)
        compose.onAllNodesWithText("Hotel Schweizerhof Luzern").assertCountEquals(0)
    }

    @Test
    fun stalePreviewForDifferentTargetIsHiddenAndOvertureWithOtherDetailsShowsWebsiteTarget() {
        val visibleCalls = mutableListOf<String>()
        val overturePage =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://baeckerei.example.ch/",
                        name = "Bäckerei",
                        point = GeoPoint(47.37, 8.54),
                        osm = null,
                        source = PlaceSource.Overture,
                        overtureId = "ov-2",
                        hasPubkyUri = true,
                    ),
                keptDetails = KeptDetails(mapOf("phone" to "+41 44 111 22 33"), fetchedAt = 1_000L),
                websitePreview = preview, // URL belongs to schweizerhof-luzern.ch, not baeckerei.example.ch
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalRemoteImage provides { _, _, modifier, _, _, _ -> Box(modifier) }) {
                    Column(Modifier.width(412.dp).verticalScroll(rememberScrollState())) {
                        PlaceSections(
                            overturePage,
                            context,
                            PlacePageActions(
                                onClose = {},
                                onShare = null,
                                openIn = emptyList(),
                                onOpenIn = {},
                                onOpenLink = {},
                                onLoadMorePosts = {},
                                onWebsitePreviewVisible = { visibleCalls += it },
                            ),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("baeckerei.example.ch").assertIsDisplayed()
        assertEquals(listOf("https://baeckerei.example.ch/"), visibleCalls)
        // Stale websitePreview for another URL does not render in PhotoStrip or Details.
        compose.onAllNodesWithText("Photo: Hotel Schweizerhof Luzern").assertCountEquals(0)
        compose.onAllNodesWithText("Five-star luxury hotel directly on Lake Lucerne.").assertCountEquals(0)
    }

    @Test
    fun sizeObserverAppliesOnlyToWebsitePreviewImage() {
        val observedUrls = mutableMapOf<String, Boolean>()
        val authorAvatar = "https://example.invalid/avatar.jpg"
        val cardImage = "https://example.invalid/place.jpg"
        val pubkyPhoto = "https://example.invalid/1-thumb.jpg"
        val postPhoto = "https://example.invalid/post-thumb.jpg"
        val page =
            pageWithWebsite.copy(
                card =
                    PlaceCardInfo(
                        id = "c1",
                        uri = ref.uri,
                        name = ref.name,
                        type = "Hotel",
                        category = null,
                        address = null,
                        lat = null,
                        lon = null,
                        description = null,
                        image = cardImage,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = emptyList(),
                        collections = 0,
                        facts = mapOf("website" to websiteUrl),
                    ),
                photos = listOf(PlacePhoto("author", "https://example.invalid/1.jpg", pubkyPhoto)),
                people = mapOf("author" to PlacePerson("author", "Alice", authorAvatar, followed = false)),
                posts =
                    listOf(
                        PlacePost(
                            uri = "pubky://author/pub/pubky.app/posts/1",
                            author = "author",
                            kind = "post",
                            content = "Nice lobby.",
                            indexedAt = 1_798_200_000_000L,
                            images = listOf(PlacePhoto("author", "https://example.invalid/post.jpg", postPhoto)),
                        ),
                    ),
                websitePreview = preview,
            )
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(
                    LocalRemoteImage provides { url, _, modifier, _, _, _ ->
                        observedUrls[url] = LocalRemoteImageSizeObserver.current != null
                        Box(modifier)
                    },
                ) {
                    Column(Modifier.width(412.dp).verticalScroll(rememberScrollState())) {
                        PlaceSections(
                            page,
                            context,
                            PlacePageActions(
                                onClose = {},
                                onShare = null,
                                openIn = emptyList(),
                                onOpenIn = {},
                                onOpenLink = {},
                                onLoadMorePosts = {},
                            ),
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("www.schweizerhof-luzern.ch").performScrollTo()
        compose.onNodeWithText("Nice lobby.").performScrollTo()
        compose.waitForIdle()

        assertEquals(false, observedUrls[cardImage])
        assertEquals(false, observedUrls[pubkyPhoto])
        assertEquals(false, observedUrls[authorAvatar])
        assertEquals(false, observedUrls[postPhoto])
        assertEquals(true, observedUrls[preview.imageUrl])
    }
}
