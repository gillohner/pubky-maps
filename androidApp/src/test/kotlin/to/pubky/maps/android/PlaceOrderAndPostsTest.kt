package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePhoto
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTag
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.place.RemoteImageContent
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.OwnTag

/**
 * Verifies the unified place page order (name, actions, Tags, photo strip, description, details,
 * then one Posts list with Share your experience at its top and each post card holding author,
 * date/clock, text, and photos), no collections section on the place page, no extra waiting-writes
 * line, and clean layout at 200 % font on a 360 dp small phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h2400dp")
class PlaceOrderAndPostsTest {
    @get:Rule
    val compose = createComposeRule()

    private val me = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"
    private val anna = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"
    private val osm = "https://www.openstreetmap.org/node/270803095"

    private val ref =
        PlaceRef(
            uri = osm,
            name = "Conditorei Schober",
            point = GeoPoint(47.3722, 8.5446),
            osm = OsmId(OsmType.Node, 270803095),
            source = PlaceSource.Map,
            address = "Napfgasse 4, 8001 Zürich",
            category = "Café",
        )

    private val card =
        PlaceCardInfo(
            id = "schober",
            uri = osm,
            name = "Conditorei Schober",
            type = "Café",
            category = "amenity/cafe",
            address = "Napfgasse 4, 8001 Zürich",
            lat = 47.3722,
            lon = 8.5446,
            description = "Historic café in Zürich's old town.",
            image = "https://example.invalid/schober-card.jpg",
            credits = emptyList(),
            attribution = "© OpenStreetMap contributors (ODbL)",
            alsoOn = emptyList(),
            refs = listOf(osm),
            collections = 2,
            facts = mapOf("phone" to "+41 44 251 00 00"),
        )

    private val page =
        PlacePageState(
            place = ref,
            card = card,
            social =
                PlaceSocial(
                    tags = listOf(PlaceTag("hot-chocolate", 5, listOf(anna), mine = false)),
                    resourceIds = emptyList(),
                    replyCount = 1,
                    embedCount = 1,
                ),
            people =
                mapOf(
                    me to PlacePerson(me, "Gil", null, followed = false),
                    anna to PlacePerson(anna, "Anna", null, followed = true),
                ),
            posts =
                listOf(
                    PlacePost(
                        uri = "pubky://$anna/pub/social/v1/posts/A",
                        author = anna,
                        kind = "image",
                        content = "Best hot chocolate in Zürich.",
                        indexedAt = 1_795_545_000_000,
                        images = listOf(PlacePhoto(anna, "https://example.invalid/p1.jpg", "https://example.invalid/p1-feed.jpg")),
                    ),
                ),
            photos = listOf(PlacePhoto(anna, "https://example.invalid/p1.jpg", "https://example.invalid/p1-feed.jpg")),
            viewer = me,
            loading = emptySet(),
        )

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "850 m",
        )

    private var postClicks = 0

    private val ownPlace =
        OwnPlace(
            tags = listOf(OwnTag(osm, "cake", pending = true)),
            saved = emptyList(),
            lists = listOf(OwnList("phone:1", Kept.Phone, "Cafés", listOf(osm))),
            posts = emptyList(),
            photos = listOf(OwnPost(osm, "", 1_795_600_000_000, uri = null, photoFiles = listOf("/tmp/photo.jpg"))),
            allLists = setOf("phone:1"),
        )

    private fun actions(waiting: Boolean = true) =
        PlacePageActions(
            onClose = {},
            onShare = {},
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            writes =
                PlaceWriteActions(
                    own = ownPlace,
                    viewer = me,
                    onToggleSave = {},
                    onTag = {},
                    onToggleTag = {},
                    onPost = { postClicks++ },
                    onPhoto = { postClicks++ },
                    onAddToList = {},
                    waiting = waiting,
                ),
        )

    private val images: RemoteImageContent = { _, description, modifier, _, _, _ ->
        Box(
            modifier
                .background(Brush.verticalGradient(listOf(Color(0xFF8DB6D9), Color(0xFFC9DCEB), Color(0xFF7A6A5A))))
                .semantics { description?.let { contentDescription = it } },
        )
    }

    private fun show(
        fontScale: Float = 1f,
        waiting: Boolean = true,
    ) {
        postClicks = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalRemoteImage provides images,
            ) {
                PubkyMapsTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        PlaceHeader(page, context, actions(waiting))
                        PlaceSections(page, context, actions(waiting))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun placePageFollowsOrderAndKeepsCollectionsUnderBookmark() {
        show()
        val nameTop = compose.onNodeWithText("Conditorei Schober").getUnclippedBoundsInRoot().top
        val bookmarkTop = compose.onNode(hasContentDescription("Bookmark") and hasClickAction()).getUnclippedBoundsInRoot().top
        val tagTop = compose.onNodeWithText("cake").getUnclippedBoundsInRoot().top
        val stripPhotoTop = compose.onNodeWithContentDescription("Photo of the place").getUnclippedBoundsInRoot().top
        val aboutTop = compose.onNodeWithText("About").getUnclippedBoundsInRoot().top
        val detailsTop = compose.onNodeWithText("Details").getUnclippedBoundsInRoot().top
        val postsTop = compose.onNodeWithText("Posts").getUnclippedBoundsInRoot().top
        val promptTop = compose.onNodeWithText("Share your experience").getUnclippedBoundsInRoot().top
        val ownCardTop = compose.onNodeWithText("Gil").getUnclippedBoundsInRoot().top
        val annaCardTop = compose.onNodeWithText("Anna").getUnclippedBoundsInRoot().top

        assertTrue(nameTop < bookmarkTop)
        assertTrue(bookmarkTop < tagTop)
        assertTrue(tagTop < stripPhotoTop)
        assertTrue(stripPhotoTop < aboutTop)
        assertTrue(aboutTop < detailsTop)
        assertTrue(detailsTop < postsTop)
        assertTrue(postsTop < promptTop)
        assertTrue(promptTop < ownCardTop)
        assertTrue(ownCardTop < annaCardTop)

        // Photo-only own pending post still renders in Posts with a pending clock, and no extra waiting line exists.
        compose.onAllNodesWithText("Waiting for a connection").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Waiting for a connection").assertCountEquals(2)
        // Collections stay under Bookmark: no collections section or Add row on the place page.
        compose.onAllNodesWithText("In 1 collection").assertCountEquals(0)
        compose.onAllNodesWithText("Cafés").assertCountEquals(0)
        compose.onAllNodesWithText("Add").assertCountEquals(0)
        compose.onAllNodesWithText("Photos").assertCountEquals(0)

        compose.onNodeWithText("Share your experience").performClick()
        assertEquals(1, postClicks)
    }

    @Test
    @Config(qualifiers = "w360dp-h1600dp")
    fun shareYourExperienceAndPostCardsFitAtLargeFontOnSmallPhone() {
        show(fontScale = 2f)
        val prompt = compose.onNodeWithText("Share your experience").performScrollTo()
        val promptBounds = prompt.getUnclippedBoundsInRoot()
        assertTrue("touch height >= 48 dp (${promptBounds.bottom - promptBounds.top})", promptBounds.bottom - promptBounds.top >= 48.dp)
        assertTrue("fits inside 360 dp (${promptBounds.right})", promptBounds.right <= 360.dp)

        val postText = compose.onNodeWithText("Best hot chocolate in Zürich.").performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("post card text fits inside 360 dp (${postText.right})", postText.right <= 360.dp)
        val postCardPhotos =
            compose
                .onAllNodesWithContentDescription("Photo")
                .fetchSemanticsNodes()
                .filter { node ->
                    node.config.getOrNull(SemanticsActions.OnClick)?.label == "Open the photo" &&
                        node.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Photo") &&
                        with(compose.density) { node.positionInRoot.y.toDp() } >= postText.bottom
                }
        assertTrue("post card photo exists inside Anna's post card", postCardPhotos.isNotEmpty())
    }

    @Test
    fun duplicateImageUrlsInOnePostCardDoNotCrash() {
        val dup = PlacePhoto(anna, "https://example.invalid/dup.jpg", "https://example.invalid/dup-feed.jpg")
        val dupPage =
            page.copy(
                posts =
                    listOf(
                        PlacePost(
                            uri = "pubky://$anna/pub/social/v1/posts/DUP",
                            author = anna,
                            kind = "image",
                            content = "Same file attached twice.",
                            indexedAt = 1_795_545_000_000,
                            images = listOf(dup, dup),
                        ),
                    ),
                photos = emptyList(),
            )
        val noOwn =
            actions(waiting = false).let { act ->
                act.copy(writes = act.writes?.copy(own = OwnPlace.None))
            }
        compose.setContent {
            CompositionLocalProvider(LocalRemoteImage provides images) {
                PubkyMapsTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        PlaceSections(dupPage, context, noOwn)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Same file attached twice.").assertExists()
        compose.onAllNodesWithContentDescription("Photo").assertCountEquals(1)
    }

    @Test
    fun postsSortOwnTextOwnPhotoAndOthersPostsNewestFirst() {
        val mixedOwn =
            OwnPlace(
                tags = emptyList(),
                saved = emptyList(),
                lists = emptyList(),
                posts = listOf(OwnPost(osm, "Older own text", 1_795_540_000_000, uri = "pubky://$me/pub/social/v1/posts/T1")),
                photos =
                    listOf(
                        OwnPost(
                            osm,
                            "Newer own photo",
                            1_795_550_000_000,
                            uri = null,
                            photoFiles = listOf("/tmp/photo.jpg"),
                        ),
                    ),
                allLists = emptySet(),
            )
        val mixedPage =
            page.copy(
                posts =
                    listOf(
                        PlacePost(
                            uri = "pubky://$anna/pub/social/v1/posts/A2",
                            author = anna,
                            kind = "note",
                            content = "Even newer from Anna",
                            indexedAt = 1_795_560_000_000,
                            images = emptyList(),
                        ),
                    ),
                photos = emptyList(),
            )
        val mixedActions =
            actions(waiting = true).let { act ->
                act.copy(writes = act.writes?.copy(own = mixedOwn))
            }
        compose.setContent {
            CompositionLocalProvider(LocalRemoteImage provides images) {
                PubkyMapsTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        PlaceSections(mixedPage, context, mixedActions)
                    }
                }
            }
        }
        compose.waitForIdle()
        val annaTop = compose.onNodeWithText("Even newer from Anna").getUnclippedBoundsInRoot().top
        val ownPhotoTop = compose.onNodeWithText("Newer own photo").getUnclippedBoundsInRoot().top
        val ownTextTop = compose.onNodeWithText("Older own text").getUnclippedBoundsInRoot().top
        assertTrue("Anna ($annaTop) above newer own photo ($ownPhotoTop)", annaTop < ownPhotoTop)
        assertTrue("Newer own photo ($ownPhotoTop) above older own text ($ownTextTop)", ownPhotoTop < ownTextTop)
    }

    @Test
    fun ownCachedPhotoFallsBackAcrossNexusServersOnPlacePage() {
        val requestedUrls = mutableListOf<String>()
        val openedLinks = mutableListOf<String>()
        val cachedOwn =
            OwnPlace(
                tags = emptyList(),
                saved = emptyList(),
                lists = emptyList(),
                posts = emptyList(),
                photos =
                    listOf(
                        OwnPost(
                            osm,
                            "Cached photo caption",
                            1_795_560_000_000,
                            uri = "pubky://$me/pub/social/v1/posts/C1",
                            attachments = listOf("pubky://$me/pub/social/v1/files/0035B1.jpg"),
                            kind = "image",
                        ),
                    ),
                allLists = emptySet(),
            )
        val noRemotePage = page.copy(card = card.copy(image = null), posts = emptyList(), photos = emptyList())
        val fallbackActions =
            actions(waiting = false).let { act ->
                act.copy(
                    onOpenLink = { openedLinks += it },
                    writes = act.writes?.copy(own = cachedOwn),
                    nexusServers = listOf("https://nexus-1.example.org", "https://nexus-2.example.org"),
                )
            }
        val fallbackImages: RemoteImageContent = { url, description, modifier, _, _, onError ->
            requestedUrls += url
            LaunchedEffect(url) {
                if (url.startsWith("https://nexus-1.example.org")) onError()
            }
            Box(modifier.semantics { description?.let { contentDescription = it } })
        }
        compose.setContent {
            CompositionLocalProvider(LocalRemoteImage provides fallbackImages) {
                PubkyMapsTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        PlaceSections(noRemotePage, context, fallbackActions)
                    }
                }
            }
        }
        compose.waitForIdle()
        assertTrue(requestedUrls.any { it.startsWith("https://nexus-2.example.org/v1/static/files/$me/0035B1.jpg") })
        compose.onAllNodesWithContentDescription("Photo")[0].performClick()
        assertEquals(listOf("https://nexus-2.example.org/v1/static/files/$me/0035B1.jpg/main"), openedLinks)
    }

    @Test
    fun deletedAndPendingEditedOwnPostsSupersedeStaleNexusPostsOnPlacePage() {
        val deletedUri = "pubky://$me/pub/social/v1/posts/D1"
        val editedUri = "pubky://$me/pub/social/v1/posts/E1"
        val staleDeleted = PlacePost(deletedUri, me, "note", "Should disappear", 1_795_560_000_000, emptyList())
        val staleEdited = PlacePost(editedUri, me, "note", "Old server text", 1_795_560_100_000, emptyList())
        val editedOwn =
            OwnPlace(
                tags = emptyList(),
                saved = emptyList(),
                lists = emptyList(),
                posts =
                    listOf(
                        OwnPost(
                            osm,
                            "Freshly edited note",
                            1_795_560_200_000,
                            uri = editedUri,
                            pending = true,
                            edited = true,
                        ),
                    ),
                photos = emptyList(),
                allLists = emptySet(),
            )
        val noHeroPage =
            page.copy(
                card = card.copy(image = null),
                posts = listOf(staleDeleted, staleEdited),
                photos = emptyList(),
            )
        val ownActions =
            actions(waiting = true).let { act ->
                act.copy(writes = act.writes?.copy(own = editedOwn, ownPostsDeleted = setOf(deletedUri)))
            }
        compose.setContent {
            CompositionLocalProvider(LocalRemoteImage provides images) {
                PubkyMapsTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        PlaceSections(noHeroPage, context, ownActions)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("Should disappear").assertCountEquals(0)
        compose.onAllNodesWithText("Old server text").assertCountEquals(0)
        compose.onNodeWithText("Freshly edited note").assertExists()
    }
}
