package to.pubky.maps.android

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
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
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPlace

/**
 * A place page section's title keeps its action (Add to collection, Write a post) on its line while
 * it fits there on one line; at 200 % font a title too long for that ("In 1 collection" beside "Add to
 * collection") stays whole and the action goes under it, its icon in line with the title's start.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class SectionTitleLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val page =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/270803095",
                    name = "Conditorei Schober",
                    point = GeoPoint(47.3722, 8.5446),
                    osm = OsmId(OsmType.Node, 270803095),
                    source = PlaceSource.Map,
                ),
            social = PlaceSocial(emptyList(), emptyList(), 0, 0),
            // A post and a collection, so both sections show with their add buttons beside their titles.
            posts =
                listOf(
                    PlacePost("pubky://anna/pub/social/v1/posts/1", "anna", "short", "Best hot chocolate.", 1_795_000_000_000, emptyList()),
                ),
            loading = emptySet(),
        )

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    private val actions =
        PlacePageActions(
            onClose = {},
            onShare = {},
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            writes =
                PlaceWriteActions(
                    own =
                        OwnPlace.None.copy(
                            lists =
                                listOf(
                                    OwnList(
                                        "phone:1",
                                        Kept.Phone,
                                        "Coffee in Zürich",
                                        listOf("https://www.openstreetmap.org/node/270803095"),
                                    ),
                                ),
                            allLists = setOf("phone:1"),
                        ),
                    viewer = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo",
                    onToggleSave = {},
                    onTag = {},
                    onToggleTag = {},
                    onPost = {},
                    onPhoto = {},
                    onAddToList = {},
                ),
        )

    private fun show(fontScale: Float) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PubkyMapsTheme { PlacePanel(page, context, actions, Modifier.fillMaxSize()) }
            }
        }
    }

    private fun lines(text: String): Int {
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        return layouts.single().lineCount
    }

    // The last one: the place's action row names Add to collection too.
    private fun bounds(text: String): DpRect = compose.onAllNodesWithText(text, useUnmergedTree = true).onLast().getUnclippedBoundsInRoot()

    @Test
    fun atLargeFontTheActionGoesUnderAWholeTitle() {
        show(fontScale = 2f)
        assertEquals("the title is on one line, no word broken", 1, lines("In 1 collection"))
        val title = bounds("In 1 collection")
        val action = bounds("Add to collection")
        assertTrue("the action is under the title (title ${title.bottom}, action ${action.top})", action.top >= title.bottom)
        // The button's icon (18 sp, drawn 30 dp at 200 %, then 8 dp) starts where the title's text does.
        assertEquals("the icon starts in line with the title", title.left.value, (action.left - 38.dp).value, 1f)
    }

    @Test
    fun atNormalFontTheActionStaysBesideTheTitle() {
        show(fontScale = 1f)
        assertEquals(1, lines("In 1 collection"))
        val title = bounds("In 1 collection")
        val action = bounds("Add to collection")
        assertTrue("the action is on the title's line", action.top < title.bottom && action.bottom > title.top)
        assertTrue("the action is after the title", action.left > title.right)
    }

    @Test
    fun atLargeFontAShortTitleKeepsItsActionBesideIt() {
        show(fontScale = 2f)
        val title = bounds("Posts")
        val action = bounds("Write a post")
        assertTrue("Write a post is on the line of Posts", action.top < title.bottom && action.bottom > title.top)
    }
}
