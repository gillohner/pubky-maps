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
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.CardEvent
import to.pubky.maps.place.EventOrganizer
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * An event's organiser in the Details section: named with "Organised by …", opens its web link
 * with a TalkBack label when present, stays plain text without a link, and wraps whole at 200 %
 * font with a >= 48 dp tap target.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceEventOrganizerTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    private val openedLinks = mutableListOf<String>()

    private fun eventPage(organizer: EventOrganizer?): PlacePageState {
        val uri = "https://www.meetup.com/bitcoin-meetup-switzerland/events/frxnbvykccbjb/"
        val ref = PlaceRef(uri, "Bitcoin Meetup Zürich", GeoPoint(47.376877, 8.538444), null, PlaceSource.Pinakes)
        return PlacePageState(
            place = ref,
            card =
                PlaceCardInfo(
                    id = "ed0577fad5518cecaca99c1a9c211b26",
                    uri = uri,
                    name = "Bitcoin Meetup Zürich",
                    type = "Event",
                    category = null,
                    address = null,
                    lat = 47.376877,
                    lon = 8.538444,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = listOf(uri),
                    collections = 0,
                    facts = emptyMap(),
                    typePath = listOf("Thing", "Event"),
                    event =
                        CardEvent(
                            startMillis = 1_795_629_600_000,
                            endMillis = 1_795_640_400_000,
                            zone = "Europe/Zurich",
                            venue = "Löwenstrasse 64",
                            organizer = organizer,
                        ),
                ),
            loading = emptySet(),
        )
    }

    private fun show(
        organizer: EventOrganizer?,
        fontScale: Float = 1f,
    ) {
        openedLinks.clear()
        val page = eventPage(organizer)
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
    fun organiserWithLinkOpensItsPageAndHasTalkBackLabel() {
        show(EventOrganizer("Bitcoin Switzerland", "https://www.meetup.com/bitcoin-meetup-switzerland/"))
        val row = compose.onNodeWithText("Organised by Bitcoin Switzerland")
        row.assertExists()
        row.assertHeightIsAtLeast(48.dp)
        assertEquals("Open the organiser's page", row.fetchSemanticsNode().config[SemanticsActions.OnClick].label)

        row.performClick()
        assertEquals(listOf("https://www.meetup.com/bitcoin-meetup-switzerland/"), openedLinks)
    }

    @Test
    fun organiserWithoutLinkIsNotClickable() {
        show(EventOrganizer("Bitcoin Switzerland", null))
        val row = compose.onNodeWithText("Organised by Bitcoin Switzerland")
        row.assertExists()
        assertNull(row.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick))

        row.performClick()
        assertTrue(openedLinks.isEmpty())
    }

    @Test
    fun organiserWithLinkOnlyShowsWebAddress() {
        show(EventOrganizer(null, "https://luma.com/gdgzrh/"))
        val row = compose.onNodeWithText("Organised by luma.com/gdgzrh")
        row.assertExists()

        row.performClick()
        assertEquals(listOf("https://luma.com/gdgzrh/"), openedLinks)
    }

    @Test
    fun longOrganiserNameWrapsWholeAtLargestFont() {
        val name = "Zürich Agentic Coding and Architectures Meetup Group"
        show(EventOrganizer(name, "https://www.meetup.com/zurich-agentic/"), fontScale = 2f)
        val node = compose.onAllNodesWithText("Organised by $name", useUnmergedTree = true).fetchSemanticsNodes().single()
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        val layout = results.single()
        assertFalse("organiser text is cut", layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized))
        assertTrue("expected wrap at 200 % font", layout.lineCount > 1)
        compose.onNodeWithText("Organised by $name").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun organiserWithNonWebLinkDoesNotOpenAnotherScheme() {
        show(EventOrganizer("Bitcoin Switzerland", "javascript:alert(1)"))
        val row = compose.onNodeWithText("Organised by Bitcoin Switzerland")
        row.assertExists()
        assertNull(row.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick))
        row.performClick()
        assertTrue(openedLinks.isEmpty())
    }

    @Test
    fun organiserWithHostlessLinkIsHidden() {
        show(EventOrganizer(null, "https:///"))
        assertTrue(compose.onAllNodesWithText("Organised by", substring = true).fetchSemanticsNodes().isEmpty())
    }
}
