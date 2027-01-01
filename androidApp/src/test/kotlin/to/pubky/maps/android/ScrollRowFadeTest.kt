package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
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
import kotlin.math.abs

/**
 * A row that scrolls sideways through `horizontalScroll` (the place page's quick links; My Posts'
 * and Bookmarks' filter rows take the same fade) fades out towards a side while more of it follows
 * there: at a large font on a 412 dp phone the quick links' Call button was cut hard by the screen's
 * edge and read as the row's last one. Read from the drawn pixels: a faded column shows what lies
 * under the row, not a button's outline or label.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w1280dp-h915dp-notnight-mdpi")
class ScrollRowFadeTest {
    @get:Rule
    val compose = createComposeRule()

    /** Six links: Book, Menu, Call, Website, Instagram, Facebook. */
    private val facts =
        mapOf(
            "website:booking" to "https://book.antica.example",
            "website:menu" to "https://antica.example/menu",
            "phone" to "+41 44 280 26 20",
            "website" to "https://antica.example",
            "contact:instagram" to "@antica_roma",
            "contact:facebook" to "anticaroma",
        )

    private val uri = "https://www.openstreetmap.org/node/317024417"

    private val page =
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
            card =
                PlaceCardInfo(
                    id = "antica",
                    uri = uri,
                    name = "Antica Roma",
                    type = "Restaurant",
                    category = "amenity/restaurant",
                    address = "Napfgasse 4, 8001 Zürich",
                    lat = 47.3722,
                    lon = 8.5446,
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

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "240 m",
        )

    private val actions =
        PlacePageActions(
            onClose = {},
            onShare = null,
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
        )

    private fun showRow(
        widthDp: Int,
        fontScale: Float = 2f,
        direction: LayoutDirection = LayoutDirection.Ltr,
        inputModes: InputModeManager? = null,
    ) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                    LocalLayoutDirection provides direction,
                    LocalInputModeManager provides (inputModes ?: LocalInputModeManager.current),
                ) {
                    Column(Modifier.width(widthDp.dp).background(Color.White)) {
                        PlaceSections(page, context, actions)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /** The sideways-scrolling row that holds the Book button. */
    private val row =
        SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and hasAnyDescendant(hasText("Book"))

    /** The row's bounds in px (the test runs at 1 px per dp), and whether it scrolls on past its end. */
    private fun rowBounds(): Pair<Rect, Boolean> {
        val node = compose.onNode(row).fetchSemanticsNode()
        val range = node.config[SemanticsProperties.HorizontalScrollAxisRange]
        return node.boundsInRoot to (range.value() < range.maxValue())
    }

    /** A button's unclipped bounds, in px from the root's left edge. */
    private fun button(label: String): Rect =
        compose.onAllNodes(hasText(label)).fetchSemanticsNodes().first().let {
            Rect(it.positionInRoot, it.size.toSize())
        }

    private fun scrollToTheEnd() {
        compose.onNode(row).performSemanticsAction(SemanticsActions.ScrollBy) { it(100_000f, 0f) }
        compose.waitForIdle()
    }

    /**
     * How far the column at [x] strays from what lies under the row, over the row's height: the row's
     * top px holds nothing (the buttons' touch room), so it shows what lies under the row.
     */
    private fun PixelMap.ink(
        x: Float,
        row: Rect,
    ): Float {
        val under = this[x.toInt(), row.top.toInt() + 1]
        return (row.top.toInt() + 1 until row.bottom.toInt() - 1).maxOf { y ->
            val c = this[x.toInt(), y]
            maxOf(abs(c.red - under.red), abs(c.green - under.green), abs(c.blue - under.blue))
        }
    }

    /** The first button that lies under the column at [x]. */
    private fun labelAt(x: Float): String? =
        listOf("Book", "Menu", "Call", "Website", "Instagram", "Facebook").firstOrNull { button(it).let { b -> b.left < x && b.right > x } }

    @Test
    fun atALargeFontTheQuickLinksFadeTowardsTheEdgeWhereMoreFollow() {
        showRow(412)
        val (bounds, goesOn) = rowBounds()
        assertTrue("fixture: more links follow past the edge", goesOn)
        val edge = bounds.right - 1f
        assertTrue("fixture: a button lies under the row's last px", labelAt(edge) != null)
        val image = compose.onRoot().captureToImage().toPixelMap()
        val atEdge = image.ink(edge, bounds)
        assertTrue("${labelAt(edge)} at the edge fades into what lies under the row ($atEdge)", atEdge < 0.06f)
        // Nothing lies before Book: its outline at the start is drawn whole.
        val atStart = image.ink(button("Book").left + 1f, bounds)
        assertTrue("Book at the start is not faded ($atStart)", atStart > 0.1f)
    }

    @Test
    fun scrolledToTheEndTheFadeMovesToTheStart() {
        showRow(412)
        scrollToTheEnd()
        val (bounds, goesOn) = rowBounds()
        assertTrue("fixture: scrolled to the end", !goesOn)
        val start = bounds.left + 1f
        assertTrue("fixture: a button lies under the row's first px", labelAt(start) != null)
        val image = compose.onRoot().captureToImage().toPixelMap()
        val atStart = image.ink(start, bounds)
        assertTrue("${labelAt(start)} at the start fades ($atStart)", atStart < 0.06f)
        val atEnd = image.ink(button("Facebook").right - 2f, bounds)
        assertTrue("Facebook at the end is not faded ($atEnd)", atEnd > 0.1f)
    }

    @Test
    fun aRowThatFitsIsNotFaded() {
        showRow(1280, fontScale = 1f)
        val (bounds, goesOn) = rowBounds()
        assertTrue("fixture: the row fits", !goesOn)
        val image = compose.onRoot().captureToImage().toPixelMap()
        val atBook = image.ink(button("Book").left + 1f, bounds)
        val atFacebook = image.ink(button("Facebook").right - 2f, bounds)
        assertTrue("Book and Facebook are drawn whole ($atBook, $atFacebook)", atBook > 0.1f && atFacebook > 0.1f)
    }

    @Test
    fun rightToLeftTheRowFadesOnTheLeft() {
        showRow(412, direction = LayoutDirection.Rtl)
        val (bounds, goesOn) = rowBounds()
        assertTrue("fixture: more links follow past the left edge", goesOn)
        val left = bounds.left + 1f
        assertTrue("fixture: a button lies under the row's left px", labelAt(left) != null)
        val image = compose.onRoot().captureToImage().toPixelMap()
        val atLeft = image.ink(left, bounds)
        assertTrue("${labelAt(left)} at the left edge fades ($atLeft)", atLeft < 0.06f)
        val atBook = image.ink(button("Book").right - 2f, bounds)
        assertTrue("Book at the right, the row's start, is not faded ($atBook)", atBook > 0.1f)
    }

    @Test
    fun aButtonFocusedAtTheEdgeScrollsInClearOfTheFade() {
        showRow(412, inputModes = KeyboardMode)
        val (bounds, goesOn) = rowBounds()
        assertTrue("fixture: more links follow past the edge", goesOn)
        val label = labelAt(bounds.right - 1f)
        assertTrue("fixture: a button lies under the row's last px", label != null)
        compose.onNode(hasText(label!!)).requestFocus().assertIsFocused()
        compose.waitForIdle()
        val focused = button(label)
        val clear = bounds.right - FADE_PX
        assertTrue("$label ends clear of the fade ($focused, fade from $clear)", focused.right <= clear + 1f)
        val image = compose.onRoot().captureToImage().toPixelMap()
        val atItsEnd = image.ink(focused.right - 2f, bounds)
        assertTrue("$label's end is drawn whole ($atItsEnd)", atItsEnd > 0.1f)
    }
}

/** The sideways rows' fade length, 32 dp, in px at this test's 1 px per dp. */
private const val FADE_PX = 32f

/** Keyboard input: buttons and chips take focus only then, and Robolectric starts in touch mode. */
internal object KeyboardMode : InputModeManager {
    override val inputMode = InputMode.Keyboard

    override fun requestInputMode(inputMode: InputMode): Boolean = inputMode == InputMode.Keyboard
}
