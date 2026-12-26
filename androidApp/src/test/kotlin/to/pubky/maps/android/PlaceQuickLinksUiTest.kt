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
import androidx.compose.ui.test.junit4.createComposeRule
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
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.ui.PubkyMapsTheme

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
}
