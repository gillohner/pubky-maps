package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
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
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedPlaceUi
import to.pubky.maps.typed.TypedPostView
import to.pubky.maps.typed.typedPlaceUi
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.OwnPlace

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h800dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceQuickLinksUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "240 m",
        )

    private val openedLinks = mutableListOf<String>()

    private fun show(
        facts: Map<String, String>,
        fontScale: Float = 1f,
        withPoint: Boolean = true,
        writes: PlaceWriteActions? = null,
        typed: TypedPlaceUi? = null,
    ) {
        openedLinks.clear()
        val uri = "https://www.openstreetmap.org/node/317024417"
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = uri,
                        name = "Antica Roma",
                        point = if (withPoint) GeoPoint(47.3722, 8.5446) else null,
                        osm = OsmId(OsmType.Node, 317024417),
                        source = PlaceSource.Pinakes,
                        address = "Napfgasse 4, 8001 Zürich",
                        category = "Restaurant",
                    ),
                card =
                    PlaceCardInfo(
                        id = "antica",
                        uri = uri,
                        name = "Antica Roma",
                        type = "Restaurant",
                        category = "amenity/restaurant",
                        address = "Napfgasse 4, 8001 Zürich",
                        lat = if (withPoint) 47.3722 else null,
                        lon = if (withPoint) 8.5446 else null,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = "© OpenStreetMap contributors (ODbL)",
                        alsoOn = emptyList(),
                        refs = listOf(uri),
                        collections = 0,
                        facts = facts,
                    ),
                loading = emptySet(),
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = { openedLinks += it },
                onLoadMorePosts = {},
                writes = writes,
                typed = typed,
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PubkyMapsTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PlaceSections(page, context, actions)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun quickLinkButtonsAppearInOrderHaveTouchTargetsTalkBackLabelsAndOpenLinks() {
        show(
            mapOf(
                "website:booking" to "https://book.antica.example",
                "website:menu" to "https://antica.example/menu",
                "phone" to "+41 44 280 26 20",
                "website" to "https://antica.example",
                "contact:instagram" to "@antica_roma",
                "contact:facebook" to "anticaroma",
            ),
        )
        val expected =
            listOf(
                Triple("Book", "Book online", "https://book.antica.example"),
                Triple("Menu", "Open the menu", "https://antica.example/menu"),
                Triple("Call", "Call", "tel:+41442802620"),
                Triple("Website", "Open the website", "https://antica.example"),
                Triple("Instagram", "Open Instagram", "https://www.instagram.com/antica_roma/"),
                Triple("Facebook", "Open Facebook", "https://www.facebook.com/anticaroma"),
            )
        val initialBounds =
            expected.map { (label, _, _) ->
                compose.onNodeWithText(label).getUnclippedBoundsInRoot()
            }
        assertEquals(1, initialBounds.map { it.top }.distinct().size)
        assertTrue(initialBounds.map { it.left }.zipWithNext().all { (a, b) -> a < b })

        expected.forEach { (label, talkBackLabel, expectedUrl) ->
            val node = compose.onNodeWithText(label)
            node.performScrollTo()
            node.assertExists()
            node.assertHeightIsAtLeast(48.dp)
            assertEquals(talkBackLabel, node.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
            node.performClick()
            assertEquals(expectedUrl, openedLinks.last())
        }
    }

    @Test
    fun reservationWebsiteShowsReserveButtonWithTalkBackLabel() {
        show(mapOf("reservation:website" to "https://reserve.antica.example"))
        val reserve = compose.onNodeWithText("Reserve")
        reserve.assertExists()
        assertEquals("Reserve online", reserve.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        reserve.performClick()
        assertEquals(listOf("https://reserve.antica.example"), openedLinks)
    }

    @Test
    fun absentLinksShowNoQuickActionButtons() {
        show(mapOf("wheelchair" to "yes"))
        for (label in listOf("Book", "Reserve", "Menu", "Call", "Website", "Instagram", "Facebook")) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().let { assertTrue(label, it.isEmpty()) }
        }
    }

    @Test
    fun quickLinksOnlyPlaceWithoutCoordinatesShowsNoEmptyDetailsHeading() {
        show(mapOf("website:menu" to "https://antica.example/menu"), withPoint = false)
        compose.onNodeWithText("Menu").assertExists()
        compose.onAllNodesWithText("Details").fetchSemanticsNodes().let { assertTrue("Details should be hidden", it.isEmpty()) }
    }

    @Test
    fun largeFontOnNarrowPhoneKeepsLabelsOnOneLineWithoutTruncation() {
        show(
            mapOf(
                "website:booking" to "https://book.antica.example",
                "website:menu" to "https://antica.example/menu",
                "phone" to "+41 44 280 26 20",
                "website" to "https://antica.example",
                "contact:instagram" to "@antica_roma",
                "contact:facebook" to "anticaroma",
            ),
            fontScale = 2f,
        )
        for (label in listOf("Book", "Menu", "Call", "Website", "Instagram", "Facebook")) {
            compose.onNodeWithText(label).performScrollTo()
            val textNode = compose.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes().single()
            val results = mutableListOf<TextLayoutResult>()
            textNode.config
                .getOrNull(SemanticsActions.GetTextLayoutResult)
                ?.action
                ?.invoke(results)
            val layout = results.single()
            assertEquals("$label should stay on one line", 1, layout.lineCount)
            assertFalse(
                "$label cut off: heightOverflow=${layout.didOverflowHeight} ellipsized=${layout.isLineEllipsized(0)}",
                layout.didOverflowHeight || layout.isLineEllipsized(0),
            )
            assertTrue(
                "$label text wider than layout (${layout.getLineRight(0)} vs ${layout.size.width})",
                layout.getLineRight(0) - layout.getLineLeft(0) <= layout.size.width + 1f,
            )
        }
    }

    @Test
    fun addALinkRowAndTypedFactLinksShowOnlyWhenEnabledAndOpenValidatedUrls() {
        var addLinkClicks = 0
        val uri = "https://www.openstreetmap.org/node/317024417"
        val typedValue =
            typedPlaceUi(
                links = setOf(uri),
                normalize = { it },
                index =
                    listOf(
                        TypedPostView(
                            uri = "pubky://8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo/pub/maps/v1/posts/1",
                            author = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo",
                            createdAt = 1_795_600_000_000L,
                            parent = uri,
                            content =
                                TypedContent.Facts(
                                    tags =
                                        mapOf(
                                            "website:menu" to "https://antica.example/menu_2026",
                                            "contact:instagram" to "@antica_roma",
                                            "website" to "javascript:alert(1)",
                                        ),
                                    note = null,
                                ),
                        ),
                    ),
                own = emptyList(),
                deleted = emptySet(),
                nexus = null,
                viewer = null,
                now = 1_795_608_000_000L,
                onDelete = {},
            )
        val writesValue =
            PlaceWriteActions(
                own = OwnPlace.None,
                viewer = null,
                onToggleSave = {},
                onTag = {},
                onToggleTag = {},
                onPost = {},
                onPhoto = {},
                onAddToList = {},
                onTypedPost = {},
                onAddLink = { addLinkClicks++ },
            )
        val writesState = androidx.compose.runtime.mutableStateOf<PlaceWriteActions?>(null)
        val typedState = androidx.compose.runtime.mutableStateOf<TypedPlaceUi?>(null)
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = uri,
                        name = "Antica Roma",
                        point = GeoPoint(47.3722, 8.5446),
                        osm = OsmId(OsmType.Node, 317024417),
                        source = PlaceSource.Pinakes,
                        address = "Napfgasse 4, 8001 Zürich",
                        category = "Restaurant",
                    ),
                card = null,
                loading = emptySet(),
            )
        openedLinks.clear()
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        page = page,
                        context = context,
                        actions =
                            PlacePageActions(
                                onClose = {},
                                onShare = null,
                                openIn = emptyList(),
                                onOpenIn = {},
                                onOpenLink = { openedLinks += it },
                                onLoadMorePosts = {},
                                writes = writesState.value,
                                typed = typedState.value,
                            ),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Add a link").fetchSemanticsNodes().isEmpty())

        compose.runOnIdle {
            writesState.value = writesValue
            typedState.value = typedValue
        }
        compose.waitForIdle()

        // A stranger's link must not become a quick-action button when viewer is signed out.
        assertTrue(compose.onAllNodesWithText("Menu").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Instagram").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithText("Add a link").performScrollTo().performClick()
        assertEquals(1, addLinkClicks)

        compose.onNodeWithText("Menu: antica.example/menu_2026").performScrollTo().performClick()
        assertEquals("https://antica.example/menu_2026", openedLinks.last())
        assertEquals(2, compose.onAllNodesWithText("Posted by 8pin…5ewo").fetchSemanticsNodes().size)

        compose.onNodeWithText("Instagram: www.instagram.com/antica_roma").performScrollTo().performClick()
        assertEquals("https://www.instagram.com/antica_roma/", openedLinks.last())

        assertTrue(
            "unsafe link must not render",
            compose.onAllNodesWithText("Website: javascript:alert(1)").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun strangerBookingLinkStaysInFactsWithAuthorWhileOwnLinkFillsQuickButtonAndLookUp() {
        val uri = "https://www.openstreetmap.org/node/317024417"
        val me = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"
        val anna = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"
        val strangerUrl = "https://www.booking.com/hotel/ch/stranger.html"
        val ownUrl = "https://www.booking.com/hotel/ch/hotel-limmat.html"
        val strangerPost =
            TypedPostView(
                uri = "pubky://$anna/pub/maps/v1/posts/1",
                author = anna,
                createdAt = 1_795_600_000_000L,
                parent = uri,
                content = TypedContent.Facts(mapOf("website:booking" to strangerUrl), null),
            )
        val ownPost =
            TypedPostView(
                uri = "pubky://$me/pub/maps/v1/posts/2",
                author = me,
                createdAt = 1_795_590_000_000L,
                parent = uri,
                content = TypedContent.Facts(mapOf("website:booking" to ownUrl), null),
            )
        val typedState =
            androidx.compose.runtime.mutableStateOf(
                typedPlaceUi(
                    links = setOf(uri),
                    normalize = { it },
                    index = listOf(strangerPost),
                    own = emptyList(),
                    deleted = emptySet(),
                    nexus = null,
                    viewer = me,
                    now = 1_795_608_000_000L,
                    onDelete = {},
                ),
            )
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = uri,
                        name = "Hotel Limmat",
                        point = GeoPoint(47.3722, 8.5446),
                        osm = OsmId(OsmType.Node, 317024417),
                        source = PlaceSource.Pinakes,
                        address = "Limmatquai 1, 8001 Zürich",
                        category = "Hotel",
                    ),
                card =
                    PlaceCardInfo(
                        id = "limmat",
                        uri = uri,
                        name = "Hotel Limmat",
                        type = "Hotel",
                        category = "tourism/hotel",
                        address = "Limmatquai 1, 8001 Zürich",
                        lat = 47.3722,
                        lon = 8.5446,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = "© OpenStreetMap contributors (ODbL)",
                        alsoOn = emptyList(),
                        refs = listOf(uri),
                        collections = 0,
                        facts = emptyMap(),
                    ),
                people = mapOf(anna to PlacePerson(anna, "Anna", null, followed = true)),
                loading = emptySet(),
            )
        openedLinks.clear()
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        page = page,
                        context = context,
                        actions =
                            PlacePageActions(
                                onClose = {},
                                onShare = null,
                                openIn = emptyList(),
                                onOpenIn = {},
                                onOpenLink = { openedLinks += it },
                                onLoadMorePosts = {},
                                typed = typedState.value,
                            ),
                    )
                }
            }
        }
        compose.waitForIdle()

        assertTrue(compose.onAllNodesWithText("Book").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Booking.com").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Search on Booking.com").performScrollTo().assertExists()
        compose.onNodeWithText("Booking: www.booking.com/hotel/ch/stranger.html").performScrollTo().performClick()
        assertEquals(listOf(strangerUrl), openedLinks)
        compose.onNodeWithText("Posted by Anna").assertExists()

        // Same link in the viewer's own facts post fills the quick button and Look it up on exact match.
        compose.runOnIdle {
            typedState.value =
                typedPlaceUi(
                    links = setOf(uri),
                    normalize = { it },
                    index = listOf(ownPost),
                    own = emptyList(),
                    deleted = emptySet(),
                    nexus = null,
                    viewer = me,
                    now = 1_795_608_000_000L,
                    onDelete = {},
                )
        }
        compose.waitForIdle()

        compose.onNodeWithText("Book").performScrollTo().performClick()
        assertEquals(ownUrl, openedLinks.last())
        compose.onNodeWithText("Booking.com").performScrollTo().performClick()
        assertEquals(ownUrl, openedLinks.last())
        assertTrue(compose.onAllNodesWithText("Search on Booking.com").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Posted by you").performScrollTo().assertExists()
    }
}
