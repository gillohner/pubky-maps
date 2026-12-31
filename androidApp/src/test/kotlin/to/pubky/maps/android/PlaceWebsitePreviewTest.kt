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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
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
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.LocalRemoteImageSizeObserver
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceCredit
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
import to.pubky.maps.place.link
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

    private val commonsCredit =
        PlaceCredit(
            "image",
            "Ilya Hirschberg (Kreecher)",
            "CC-BY-SA-4.0",
            "https://creativecommons.org/licenses/by-sa/4.0/",
            "https://commons.wikimedia.org/wiki/File:Example.jpg",
            "wikimedia_commons",
        )

    private val commonsCreditText = "Photo: Ilya Hirschberg (Kreecher)\u00A0· CC BY-SA 4.0\u00A0· Wikimedia Commons"

    /** A card photo beside a Pubky photo, so the card photo sits in the 140 dp strip. */
    private val stripPage =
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
                    image = "https://example.invalid/place.jpg",
                    credits = listOf(commonsCredit),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = emptyMap(),
                ),
            photos = listOf(PlacePhoto("author", "https://example.invalid/1.jpg", "https://example.invalid/1-thumb.jpg")),
            people = mapOf("author" to PlacePerson("author", "Alice", null, followed = false)),
        )

    private fun showStrip(
        fontScale: Float,
        openedLinks: MutableList<String> = mutableListOf(),
        page: PlacePageState = stripPage,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalRemoteImage provides { _, description, modifier, _, _, _ ->
                    Box(modifier.semantics { description?.let { contentDescription = it } })
                },
            ) {
                PubkyMapsTheme {
                    // 360 dp wide matches the tablet side panel and narrow phone sheets where the 140 dp strip runs.
                    Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                        PlaceSections(
                            page,
                            context,
                            PlacePageActions(
                                onClose = {},
                                onShare = null,
                                openIn = emptyList(),
                                onOpenIn = {},
                                onOpenLink = { openedLinks += it },
                                onLoadMorePosts = {},
                            ),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun textLayout(text: String): TextLayoutResult {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    @Test
    fun photoStripCreditStaysOneLineOverThePhotoAtNormalFont() {
        showStrip(fontScale = 1f)
        val photo = compose.onAllNodesWithContentDescription("Photo of the place")[0].fetchSemanticsNode().boundsInRoot
        val credit = compose.onNodeWithText(commonsCreditText, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(1, textLayout(commonsCreditText).lineCount)
        assertTrue("credit $credit should lie over the photo $photo", credit.top >= photo.top && credit.bottom <= photo.bottom)
    }

    @Test
    fun photoStripCreditSitsWholeBelowThePhotoAtLargeFont() {
        val opened = mutableListOf<String>()
        showStrip(fontScale = 2f, openedLinks = opened)
        val photo = compose.onAllNodesWithContentDescription("Photo of the place")[0].fetchSemanticsNode().boundsInRoot
        val creditNode = compose.onNodeWithText(commonsCreditText, useUnmergedTree = true)
        val credit = creditNode.fetchSemanticsNode().boundsInRoot
        val layout = textLayout(commonsCreditText)
        assertFalse("credit should not be ellipsized", (0 until layout.lineCount).any(layout::isLineEllipsized))
        assertFalse("credit should not be cut", layout.didOverflowHeight)
        assertTrue("credit should wrap in the strip's width", layout.lineCount >= 3)
        assertTrue("credit $credit should start below the photo $photo", credit.top >= photo.bottom)
        assertTrue("credit $credit should stay within the photo's width $photo", credit.left >= photo.left && credit.right <= photo.right)
        assertEquals("the strip photo keeps its 140 dp height", with(compose.density) { 140.dp.toPx() }, photo.height, 1f)
        // The tap target is the credit's clickable parent: at least 48 dp tall, and it opens the photo's page.
        val tapTarget = compose.onNode(hasClickAction() and hasText(commonsCreditText))
        tapTarget.assertHeightIsAtLeast(48.dp)
        tapTarget.performClick()
        assertEquals(listOf(commonsCredit.link), opened)
    }

    @Test
    fun aShortCreditBelowThePhotoKeepsA48DpTapHeight() {
        val shortCredit = commonsCredit.copy(author = null, license = null, provider = "A")
        val card = checkNotNull(stripPage.card)
        showStrip(fontScale = 1.3f, page = stripPage.copy(card = card.copy(credits = listOf(shortCredit))))
        val text = "Photo: A"
        val photo = compose.onAllNodesWithContentDescription("Photo of the place")[0].fetchSemanticsNode().boundsInRoot
        val tapTarget = compose.onNode(hasClickAction() and hasText(text))
        assertTrue("credit should start below the photo", tapTarget.fetchSemanticsNode().boundsInRoot.top >= photo.bottom)
        assertEquals(1, textLayout(text).lineCount)
        tapTarget.assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun websitePreviewCapsAVeryLongSiteNameAtLargeFont() {
        val hugeName = List(40) { "Lakeside" }.joinToString(" ")
        val hugeText = List(80) { "spa" }.joinToString(" ")
        val page = pageWithWebsite.copy(websitePreview = preview.copy(siteName = hugeName, text = hugeText))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, 2f),
                LocalRemoteImage provides { _, _, modifier, _, _, _ -> Box(modifier) },
            ) {
                PubkyMapsTheme {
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
        compose.onNodeWithText(hugeName, useUnmergedTree = true).performScrollTo()
        val layout = textLayout(hugeName)
        assertEquals(4, layout.lineCount)
        assertTrue("the fourth line ends in an ellipsis", layout.isLineEllipsized(3))
        val textLayout = textLayout(hugeText)
        assertEquals(6, textLayout.lineCount)
        assertTrue("the sixth line ends in an ellipsis", textLayout.isLineEllipsized(5))
    }

    @Test
    fun websitePreviewTextAndPhotoCreditShowWholeAtLargeFont() {
        val longPreview =
            preview.copy(
                siteName = "Hotel Schweizerhof Luzern — Historic Five-Star Lakeside Hotel",
                text = "Five-star luxury hotel directly on Lake Lucerne, family-run since 1845 with rooms, restaurants and spa.",
            )
        val page = pageWithWebsite.copy(websitePreview = longPreview)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, 2f),
                LocalRemoteImage provides { _, _, modifier, _, _, _ -> Box(modifier) },
            ) {
                PubkyMapsTheme {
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
        compose.waitForIdle()

        fun assertWholeWrapped(
            text: String,
            minLines: Int = 2,
        ) {
            compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo()
            val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            assertFalse("$text should not overflow", layout.didOverflowHeight)
            assertFalse("$text should not be ellipsized", (0 until layout.lineCount).any(layout::isLineEllipsized))
            assertTrue("$text expected >= $minLines lines at 200 % font", layout.lineCount >= minLines)
        }

        assertWholeWrapped("Photo: ${longPreview.siteName}", minLines = 3)
        assertWholeWrapped(longPreview.siteName)
        assertWholeWrapped(longPreview.text.orEmpty(), minLines = 3)
    }

    @Test
    fun websitePreviewKeepsTwoLineCapAtNormalFontAndExpandsAtThreshold() {
        val longPreview =
            preview.copy(
                text = "Five-star luxury hotel directly on Lake Lucerne, family-run since 1845 with rooms, restaurants and spa.",
            )
        val page = pageWithWebsite.copy(websitePreview = longPreview)
        var fontScale by mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalRemoteImage provides { _, _, modifier, _, _, _ -> Box(modifier) },
            ) {
                PubkyMapsTheme {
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
        compose.onNodeWithText(longPreview.text.orEmpty(), useUnmergedTree = true).performScrollTo()
        val normalNode = compose.onNodeWithText(longPreview.text.orEmpty(), useUnmergedTree = true).fetchSemanticsNode()
        val normalLayouts = mutableListOf<TextLayoutResult>()
        normalNode.config[SemanticsActions.GetTextLayoutResult].action?.invoke(normalLayouts)
        assertEquals(2, normalLayouts.single().lineCount)

        fontScale = 1.3f
        compose.waitForIdle()
        val thresholdNode = compose.onNodeWithText(longPreview.text.orEmpty(), useUnmergedTree = true).fetchSemanticsNode()
        val thresholdLayouts = mutableListOf<TextLayoutResult>()
        thresholdNode.config[SemanticsActions.GetTextLayoutResult].action?.invoke(thresholdLayouts)
        assertTrue(thresholdLayouts.single().lineCount > 2)
        assertFalse((0 until thresholdLayouts.single().lineCount).any(thresholdLayouts.single()::isLineEllipsized))
    }
}
