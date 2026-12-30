package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.AlsoOnLink
import to.pubky.maps.place.MangroveReview
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.place.RouteStartChoice
import to.pubky.maps.place.WikipediaSummary
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.OwnPlace
import kotlin.math.abs

/**
 * Verifies the calm place page layout: no duplicate `Tag` in `More`, plain text buttons for
 * Wikipedia/Wikivoyage/Mangrove aligned with `More`, and full-width borderless rows for
 * `Also on`, `Look it up on`, `Correct this place`, `Report a map problem`, and `Not here?`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class PlaceCalmUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-12-26"), LocalTime(12, 0)),
            nowMillis = 1_798_286_400_000L,
            timeZone = TimeZone.of("Europe/Zurich"),
            language = "en",
            distance = "240 m",
        )

    private val hotelUri = "https://www.openstreetmap.org/node/501"

    private val hotelPage =
        PlacePageState(
            place =
                PlaceRef(
                    uri = hotelUri,
                    name = "Hotel Schweizerhof",
                    point = GeoPoint(47.0544, 8.3106),
                    osm = OsmId(OsmType.Node, 501),
                    source = PlaceSource.Pinakes,
                    address = "Schweizerhofquai 3, 6002 Luzern",
                    category = "Hotel",
                ),
            card =
                PlaceCardInfo(
                    id = "hotel-1",
                    uri = hotelUri,
                    name = "Hotel Schweizerhof",
                    type = "Hotel",
                    category = "tourism/hotel",
                    address = "Schweizerhofquai 3, 6002 Luzern",
                    lat = 47.0544,
                    lon = 8.3106,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = "© OpenStreetMap contributors (ODbL)",
                    alsoOn =
                        listOf(
                            AlsoOnLink("Tripadvisor", "https://www.tripadvisor.com/Hotel_Review-d42", derived = true),
                            AlsoOnLink("Wikidata", "https://www.wikidata.org/wiki/Q42", derived = true),
                        ),
                    refs = listOf(hotelUri),
                    collections = 0,
                    facts = mapOf("phone" to "+41 41 410 04 10"),
                ),
            wikipedia =
                WikipediaSummary(
                    extract =
                        "Hotel Schweizerhof Luzern is a historic luxury hotel on the lakeside promenade in Lucerne. " +
                            "Opened in 1845, it has hosted royalty, writers, and musicians for more than a century " +
                            "and remains one of the best-known landmarks along the Schweizerhofquai, facing Lake " +
                            "Lucerne and the central Alps with five-star hospitality, classic dining rooms, " +
                            "historic lakeside event halls, a wellness terrace, and panoramic views welcoming guests " +
                            "from around the world throughout every season of the year.",
                    url = "https://en.wikipedia.org/wiki/Hotel_Schweizerhof_Luzern",
                    lang = "en",
                    title = "Hotel Schweizerhof Luzern",
                ),
            wikivoyage =
                WikipediaSummary(
                    extract = "Lucerne is the gateway to central Switzerland at the foot of Mount Pilatus.",
                    url = "https://en.wikivoyage.org/wiki/Lucerne",
                    lang = "en",
                    title = "Lucerne",
                ),
            mangroveReviews =
                listOf(
                    MangroveReview(
                        signature = "sig1",
                        subject = hotelUri,
                        writtenAtMillis = 1_798_200_000_000L,
                        rating = 100,
                        opinion = "Classic lakeside hotel.",
                        author = "Ada",
                        license = "CC-BY-4.0",
                        generated = false,
                        affiliated = false,
                        images = emptyList(),
                    ),
                ),
            loading = emptySet(),
        )

    @Test
    fun moreMenuOmitsTagWhileInlinePlusTagStaysAvailable() {
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                writes =
                    PlaceWriteActions(
                        own = OwnPlace.None,
                        viewer = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo",
                        onToggleSave = {},
                        onTag = {},
                        onToggleTag = {},
                        onPost = {},
                        onPhoto = {},
                        onAddToList = {},
                    ),
                onDirections = {},
                routeStart = RouteStartChoice(chosen = false, onToggle = {}),
            )
        compose.setContent {
            PubkyMapsTheme {
                PlaceholderMap(
                    placePage =
                        PlacePageSlot(
                            full = false,
                            sheet = { frame -> PlaceSheet(hotelPage, context, actions, SheetStop.Half, {}, frame) },
                            panel = { modifier -> PlacePanel(hotelPage, context, actions, modifier) },
                        ),
                    showMapLabel = false,
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Add tag").assertIsDisplayed()
        compose.onNode(hasContentDescription("More") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Start here") and hasAnyAncestor(isPopup())).assertIsDisplayed()
        compose.onNode(hasText("Post") and hasAnyAncestor(isPopup())).assertIsDisplayed()
        compose.onNode(hasText("Add to collection") and hasAnyAncestor(isPopup())).assertIsDisplayed()
        compose.onNode(hasText("Tag") and hasAnyAncestor(isPopup())).assertDoesNotExist()
    }

    @Test
    fun wikiAndMangroveLinksAreTextButtonsAlignedWithMoreAndFullWidthActionRowsReplacePills() {
        val opened = mutableListOf<String>()
        var edited = 0
        var reported = 0
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = { opened += it },
                onLoadMorePosts = {},
                onEditPlace = { edited++ },
                onReportProblem = { reported++ },
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceHeader(hotelPage, context, actions)
                    PlaceSections(hotelPage, context, actions)
                }
            }
        }
        compose.waitForIdle()

        val moreTextBounds = compose.onNodeWithText("More", useUnmergedTree = true).performScrollTo().getUnclippedBoundsInRoot()
        for (label in listOf("Read on Wikipedia", "Read on Wikivoyage", "Read on Mangrove")) {
            val buttonNode = compose.onNodeWithText(label).performScrollTo()
            val buttonBounds = buttonNode.getUnclippedBoundsInRoot()
            assertTrue("$label height ${buttonBounds.bottom - buttonBounds.top} >= 48 dp", buttonBounds.bottom - buttonBounds.top >= 48.dp)
            assertEquals(Role.Button, buttonNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
            val textBounds = compose.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(
                "$label text left (${textBounds.left}) aligns with More (${moreTextBounds.left})",
                abs((textBounds.left - moreTextBounds.left).value) <= 2f,
            )
        }

        val fullWidth = 412.dp
        val rows =
            listOf(
                "Wikidata" to "Open Wikidata",
                "Search on Booking.com" to "Search on Booking.com",
                "Tripadvisor" to "Open on Tripadvisor",
                "Search on Google Maps" to "Search on Google Maps",
                "Correct this place" to null,
                "Report a map problem" to null,
            )
        rows.forEach { (label, clickLabel) ->
            val node = compose.onNodeWithText(label).performScrollTo()
            val bounds = node.getUnclippedBoundsInRoot()
            val width = bounds.right - bounds.left
            val height = bounds.bottom - bounds.top
            assertTrue("$label should be a full-width row (was $width on $fullWidth)", width >= fullWidth - 1.dp)
            assertTrue("$label touch height >= 48 dp (was $height)", height >= 48.dp)
            val sem = node.fetchSemanticsNode()
            assertEquals(Role.Button, sem.config.getOrNull(SemanticsProperties.Role))
            if (clickLabel != null) {
                assertEquals(clickLabel, sem.config.getOrNull(SemanticsActions.OnClick)?.label)
            }
            node.performClick()
        }
        assertEquals(
            listOf(
                "https://www.wikidata.org/wiki/Q42",
                "https://www.booking.com/searchresults.html?ss=Hotel+Schweizerhof+Luzern",
                "https://www.tripadvisor.com/Hotel_Review-d42",
                "https://www.google.com/maps/search/?api=1&query=Hotel+Schweizerhof+Luzern",
            ),
            opened,
        )
        assertEquals(1, edited)
        assertEquals(1, reported)
    }

    @Test
    @Config(qualifiers = "w360dp-h1600dp-notnight-mdpi")
    fun largeFontExternalButtonsAndActionRowsStayWithinSmallPhoneWidth() {
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                onEditPlace = {},
                onReportProblem = {},
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PlaceHeader(hotelPage, context, actions)
                        PlaceSections(hotelPage, context, actions)
                    }
                }
            }
        }
        compose.waitForIdle()
        for (label in listOf(
            "Read on Wikipedia",
            "Read on Wikivoyage",
            "Read on Mangrove",
            "Wikidata",
            "Search on Booking.com",
            "Correct this place",
            "Report a map problem",
        )) {
            val bounds = compose.onNodeWithText(label).performScrollTo().getUnclippedBoundsInRoot()
            assertTrue("$label fits inside 360 dp (right=${bounds.right})", bounds.right <= 360.dp)
            assertTrue("$label height >= 48 dp", bounds.bottom - bounds.top >= 48.dp)
            if (!label.startsWith("Read on ")) {
                assertTrue("$label spans 360 dp width", bounds.right - bounds.left >= 359.dp)
            }
        }
    }

    @Test
    fun overtureNotHereIsFullWidthRow() {
        var hidden = 0
        val overturePage =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.baeckerei-muster.ch/",
                        name = "Bäckerei Muster",
                        point = GeoPoint(47.3722, 8.5446),
                        osm = null,
                        source = PlaceSource.Overture,
                        address = "Marktgasse 12, 8001 Zürich",
                        category = "Bakery",
                        overtureId = "ov-1",
                        hasPubkyUri = true,
                    ),
                loading = emptySet(),
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                onNotHere = { hidden++ },
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceHeader(overturePage, context, actions)
                    PlaceSections(overturePage, context, actions)
                }
            }
        }
        compose.waitForIdle()
        val node = compose.onNodeWithText("Not here?").performScrollTo()
        val bounds = node.getUnclippedBoundsInRoot()
        assertTrue("Not here? width >= 411 dp (was ${bounds.right - bounds.left})", bounds.right - bounds.left >= 411.dp)
        assertTrue("Not here? height >= 48 dp", bounds.bottom - bounds.top >= 48.dp)
        assertEquals(Role.Button, node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        node.performClick()
        assertEquals(1, hidden)
    }
}
