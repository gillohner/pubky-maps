package to.pubky.maps.android

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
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
import to.pubky.maps.place.ADD_TAG_WORD
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.OwnTag

/**
 * The place page's inline tags size their pill icons as every labelled button's and chip's
 * (`LabelIcon`, 18 sp): `+ Tag`'s plus and a waiting tag's clock are Material's 18 dp at the normal
 * font and 30 dp at 200 %, 8 dp in from the pill's start with an 8 dp gap to the words, as
 * Material's chips with a leading icon.
 */
@RunWith(RobolectricTestRunner::class)
// Real text layout, as the other large-font tests measure it.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class TagPillIconsLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val osm = "https://www.openstreetmap.org/node/270803095"

    private val page =
        PlacePageState(
            place =
                PlaceRef(
                    uri = osm,
                    name = "Conditorei Schober",
                    point = GeoPoint(47.3722, 8.5446),
                    osm = OsmId(OsmType.Node, 270803095),
                    source = PlaceSource.Map,
                ),
            social = PlaceSocial(emptyList(), emptyList(), 0, 0),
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

    /** The page with the user's tag "cake" not sent yet, so its pill has the clock. */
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
                    own = OwnPlace.None.copy(tags = listOf(OwnTag(osm, "cake", pending = true))),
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
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme { PlacePanel(page, context, actions, Modifier.fillMaxSize()) }
            }
        }
    }

    /** The clock on the waiting tag's pill: the one icon there with words of its own. */
    private fun clock(): Dp =
        compose
            .onNodeWithContentDescription("Sending…", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
            .let { it.right - it.left }

    /**
     * `+ Tag`'s plus has no node of its own: it is the room before the words, less the pill's
     * 8 dp start and the 8 dp gap.
     */
    private fun addTagIcon(): Dp {
        val pill = compose.onNodeWithContentDescription("Add tag").getUnclippedBoundsInRoot()
        val words = compose.onNodeWithTag(ADD_TAG_WORD, useUnmergedTree = true).getUnclippedBoundsInRoot()
        return words.left - pill.left - 8.dp - 8.dp
    }

    @Test
    fun theClockSitsAsAChipsLeadingIcon() {
        show(1f)
        val pill = compose.onNodeWithText("cake").getUnclippedBoundsInRoot()
        val words = compose.onNodeWithText("cake", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val clock = compose.onNodeWithContentDescription("Sending…", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals("8 dp from the pill's start", 8f, (clock.left - pill.left).value, 0.5f)
        assertEquals("8 dp to the words", 8f, (words.left - clock.right).value, 0.5f)
    }

    @Test
    fun atTheNormalFontSizeTheIconsKeepMaterialsSize() {
        show(1f)
        assertEquals(18f, clock().value, 0.5f)
        assertEquals(18f, addTagIcon().value, 0.5f)
    }

    @Test
    fun atTwiceTheFontSizeTheIconsGrowAsEveryLabelIconDoes() {
        show(2f)
        // 18 sp is drawn 30 dp tall at 200 %, as on the route sheet's Start and the Tag page's chips.
        assertEquals(30f, clock().value, 1f)
        assertEquals(30f, addTagIcon().value, 1f)
    }
}
