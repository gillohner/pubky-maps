package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.account.shortPubkyId
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceCredit
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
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
import to.pubky.maps.write.OwnPlace

/**
 * What TalkBack says on the place page's taps: the opening hours row says whether the week is shown
 * and what a tap does, the contact rows say what they open, the tag pills, `+ Tag`, "Add photo" and
 * the photos that open are buttons, and a credit line says whether it opens the licence or the source.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class PlaceTalkBackTest {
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

    private val me = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"
    private val anna = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"

    private val ref =
        PlaceRef(
            uri = "https://www.openstreetmap.org/relation/3768127",
            name = "Kunsthaus",
            point = GeoPoint(47.3702241, 8.5479797),
            osm = OsmId(OsmType.Relation, 3768127),
            source = PlaceSource.Pinakes,
        )

    private val page =
        PlacePageState(
            place = ref,
            card =
                PlaceCardInfo(
                    id = "49d6eb1c6a69946a41fe45ccd44c4a72",
                    uri = ref.uri,
                    name = "Kunsthaus",
                    type = "Museum",
                    category = "tourism/museum",
                    address = null,
                    lat = 47.3702241,
                    lon = 8.5479797,
                    description = "Art museum in Zürich",
                    image = "https://example.invalid/kunsthaus.jpg",
                    credits =
                        listOf(
                            PlaceCredit(
                                "image",
                                "Roland zh",
                                "CC-BY-SA-3.0",
                                "https://creativecommons.org/licenses/by-sa/3.0/",
                                "https://example.invalid/file",
                                "wikimedia_commons",
                            ),
                            PlaceCredit("description", null, "CC0-1.0", null, "https://www.wikidata.org/wiki/Q685038", "wikidata"),
                        ),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = listOf(ref.uri),
                    collections = 0,
                    facts =
                        mapOf(
                            "opening_hours" to "Tu-Su 10:00-18:00",
                            "website" to "https://www.kunsthaus.ch/",
                            "phone" to "+41 44 253 84 84",
                            "email" to "info@kunsthaus.ch",
                        ),
                ),
            social =
                PlaceSocial(
                    tags = listOf(PlaceTag("art", 12, listOf(anna), mine = false), PlaceTag("rainyday", 3, listOf(me), mine = true)),
                    resourceIds = emptyList(),
                    replyCount = 0,
                    embedCount = 0,
                ),
            posts =
                listOf(
                    PlacePost("pubky://$anna/pub/social/v1/posts/A", anna, "note", "Worth the visit.", 1_795_545_000_000, emptyList()),
                ),
            morePosts = true,
            photos =
                listOf(
                    PlacePhoto(anna, "https://example.invalid/1.jpg", "https://example.invalid/1-feed.jpg"),
                    // Taken on this phone and not sent yet: a tap has nothing to open.
                    PlacePhoto(me, "file:///data/photo.jpg", "file:///data/photo.jpg"),
                ),
            viewer = me,
            loading = emptySet(),
        )

    private val actions =
        PlacePageActions(
            onClose = {},
            onShare = null,
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            writes =
                PlaceWriteActions(
                    own = OwnPlace.None,
                    viewer = me,
                    onToggleSave = {},
                    onTag = {},
                    onToggleTag = {},
                    onPost = {},
                    onPhoto = {},
                    onAddToList = {},
                ),
        )

    /** Draws every remote image at once, as a box named like the image, so the photos stay on the page. */
    private val images: RemoteImageContent = { _, description, modifier, _, _, _ ->
        Box(modifier.semantics { description?.let { contentDescription = it } })
    }

    @Before
    fun showPage() {
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalRemoteImage provides images) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PlaceHeader(page, context, actions)
                        PlaceSections(page, context, actions)
                    }
                }
            }
        }
    }

    private fun SemanticsNodeInteraction.node(): SemanticsNode = fetchSemanticsNode()

    private val SemanticsNode.clickLabel: String?
        get() = config.getOrNull(SemanticsActions.OnClick)?.label

    private val SemanticsNode.role: Role?
        get() = config.getOrNull(SemanticsProperties.Role)

    private val SemanticsNode.state: String?
        get() = config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun theOpeningHoursRowSaysWhetherTheWeekIsShownAndWhatATapDoes() {
        val row = compose.onNodeWithText("Today: 10:00–18:00", substring = true)
        assertEquals("Collapsed", row.node().state)
        assertEquals("Show the week", row.node().clickLabel)
        // The chevron is drawn only: its words were read a second time after the row's.
        assertEquals(0, compose.onAllNodesWithContentDescription("Show the week").fetchSemanticsNodes().size)

        row.performClick()

        assertEquals("Expanded", row.node().state)
        assertEquals("Hide the week", row.node().clickLabel)
        assertEquals(0, compose.onAllNodesWithContentDescription("Hide the week").fetchSemanticsNodes().size)
    }

    @Test
    fun theContactRowsSayWhatTheyOpen() {
        assertEquals("Call", compose.onNodeWithText("+41 44 253 84 84").node().clickLabel)
        assertEquals("Open the website", compose.onNodeWithText("www.kunsthaus.ch").node().clickLabel)
        assertEquals("Write an email", compose.onNodeWithText("info@kunsthaus.ch").node().clickLabel)
    }

    @Test
    fun tagPillsAddTagSharePromptAndPhotosAreButtons() {
        val art = compose.onNodeWithText("art", substring = false).node()
        assertEquals(Role.Button, art.role)
        assertEquals("Tag it art too", art.clickLabel)
        assertEquals("See who tagged", art.config.getOrNull(SemanticsActions.OnLongClick)?.label)
        assertEquals(
            listOf("See who tagged"),
            art.config.getOrNull(SemanticsActions.CustomActions)?.map { it.label },
        )
        val mine = compose.onNodeWithText("rainyday").node()
        assertEquals(Role.Button, mine.role)
        assertEquals("Remove your tag", mine.clickLabel)
        assertEquals("See who tagged", mine.config.getOrNull(SemanticsActions.OnLongClick)?.label)
        val addTag = compose.onNodeWithContentDescription("Add tag").node()
        assertEquals(Role.Button, addTag.role)
        assertNull(addTag.clickLabel)
        assertNull(addTag.config.getOrNull(SemanticsProperties.Text))
        assertEquals(Role.Button, compose.onNodeWithText("Share your experience").node().role)
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).performScrollToIndex(2)
        val (sent, notSent) = compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes()
        assertEquals(Role.Button, sent.role)
        assertEquals("Open the photo", sent.clickLabel)
        assertNull("a photo not sent yet opens nothing", notSent.config.getOrNull(SemanticsActions.OnClick))
        assertNull(notSent.role)
        assertEquals(Role.Button, compose.onNodeWithText("More posts").node().role)
    }

    @Test
    fun aCreditLineSaysWhetherItOpensTheLicenceOrTheSource() {
        assertEquals("Open the licence", compose.onNodeWithText("Photo: Roland zh", substring = true).node().clickLabel)
        assertEquals("Open the source", compose.onNodeWithText("Text: Wikidata", substring = true).node().clickLabel)
    }

    @Test
    fun inlineTagFieldAndSuggestionsHaveTalkBackSemantics() {
        compose.onNodeWithContentDescription("Add tag").performClick()
        compose.waitForIdle()

        // Placeholder clears semantics so only the field itself carries "Add tag".
        compose.onAllNodesWithContentDescription("Add tag").assertCountEquals(1)
        val close = compose.onNodeWithContentDescription("Close tag input").node()
        assertEquals(Role.Button, close.role)

        val suggestion = compose.onNodeWithText("museum").node()
        assertEquals(Role.Button, suggestion.role)
        assertEquals("Tag it museum", suggestion.clickLabel)

        compose.onNodeWithContentDescription("Add tag").performTextInput(":,")
        assertEquals(Role.Button, compose.onNodeWithContentDescription("Clear tag").node().role)
        val error = compose.onNodeWithText("Type a word for the tag.").node()
        assertEquals(LiveRegionMode.Polite, error.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test
    fun longPressingATagChipOpensWhoTaggedItWithoutLeavingThePage() {
        compose.onNodeWithText("art", substring = false).performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNode(hasText(shortPubkyId(anna)) and hasAnyAncestor(isPopup())).assertExists()
        compose.onNode(hasText("and 11 others") and hasAnyAncestor(isPopup())).assertExists()
    }
}
