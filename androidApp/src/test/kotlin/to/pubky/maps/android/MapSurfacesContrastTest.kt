package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.AreaPickerUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchState
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SHEET_HANDLE
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop

/**
 * In dark mode every control, notice and card over the map, the area picker's bar and card, and the
 * search and place panels of a wide screen, and the top of a phone's bottom sheet, has an edge that
 * stands out from the land of each default dark style: a shadow does not show on a dark map, and
 * those lands range from nearly black to dark grey, so the edge must carry the boundary. From a point in each container's padding, where no icon
 * or text is, the pixels are read outward across its edge, and the most distinct one that is not the
 * container's fill must reach 1.5:1 against the land (without an edge: 1.36:1 on OpenFreeMap Dark,
 * 1.04:1 on VersaTiles Colorful Dark for the search bar and buttons; 1.0:1 and 1.09:1 for the panels;
 * 1.0:1 and 1.01:1 for the sheet).
 * Runs once per default dark style.
 * Native graphics, so the pixels are the ones a phone draws.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapSurfacesContrastTest(
    private val style: String,
    private val landArgb: Int,
) {
    @get:Rule
    val compose = createComposeRule()

    private val land = Color(landArgb)
    private val note = "The map could not load"
    private var mapUnavailable by mutableStateOf(true)
    private lateinit var density: Density

    private val recent = "kunsthaus"

    private val place =
        PlaceRef(
            uri = "https://maps.app.goo.gl/AbCdEf123",
            name = "Zürich Hauptbahnhof",
            point = GeoPoint(47.37786, 8.54032),
            osm = null,
            source = PlaceSource.LinkText,
        )

    private fun showDark(
        areaPicker: AreaPickerUi? = null,
        search: SearchState = SearchState(),
        placePage: PlacePageSlot? = null,
    ) {
        compose.setContent {
            density = LocalDensity.current
            PubkyMapsTheme(darkTheme = true) {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = true)
                            .first()
                            .attribution,
                    mapUnavailable = mapUnavailable,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    missing = setOf(ServicePart.Homeserver),
                    areaPicker = areaPicker,
                    search = MapSearch(search, recents = listOf(RecentSearch(recent)), userLocation = null, actions = SearchActions()),
                    placePage = placePage,
                ) { Box(Modifier.fillMaxSize().background(land)) }
            }
        }
        compose.waitForIdle()
    }

    private fun PixelMap.at(
        x: Dp,
        y: Dp,
    ): Color = with(density) { this@at[x.roundToPx(), y.roundToPx()] }

    /**
     * The colour most distinct from the land among the pixels from ([x], [y]) [span] outward, one pixel
     * a step ([dx], [dy]): across the container's padding, its edge and the map just outside. Pixels
     * of the container's own fill (as at the start) do not count, so a fill that stands out by itself
     * does not pass for an edge; with nothing past the fill but the map, the land itself.
     */
    private fun PixelMap.edgeFrom(
        x: Dp,
        y: Dp,
        dx: Int,
        dy: Int,
        span: Dp,
    ): Color =
        with(density) {
            val x0 = x.roundToPx()
            val y0 = y.roundToPx()
            val fill = this@edgeFrom[x0, y0]
            (0..span.roundToPx())
                .map { i -> Pair(x0 + i * dx, y0 + i * dy) }
                .filter { (px, py) -> px in 0 until width && py in 0 until height }
                .map { (px, py) -> this@edgeFrom[px, py] }
                .filter { contrast(it, fill) >= 1.1f }
                .maxByOrNull { contrast(it, land) } ?: land
        }

    private fun contrast(
        a: Color,
        b: Color,
    ): Float {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun DpRect.middleY() = (top + bottom) / 2

    @Test
    @Config(qualifiers = "w412dp-h915dp-night")
    fun everyControlAndNoticeOverTheDarkMapHasAnEdgeThatStandsOutFromItsLand() {
        showDark()
        val screen = compose.onRoot().captureToImage().toPixelMap()
        val location = compose.onNodeWithContentDescription("Show my location").getUnclippedBoundsInRoot()
        val hint = compose.onNodeWithText("Search", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val notice = compose.onNodeWithText(note, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val map = screen.at(8.dp, compose.onRoot().getUnclippedBoundsInRoot().middleY())
        assertTrue("the sample of the map is its land ($map)", contrast(map, land) < 1.01f)
        // The map that cannot load is the one chip; the missing part waits for it, then shows in its place.
        compose.runOnUiThread { mapUnavailable = false }
        compose.waitForIdle()
        val chips = compose.onRoot().captureToImage().toPixelMap()
        val banner = compose.onNodeWithText(ServicePart.Homeserver.missingText, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val edges =
            mapOf(
                // The round button from 4 dp inside its left edge, on the icon's line (the icon is
                // 24 dp in the middle), leftward to 4 dp outside.
                "My location button" to screen.edgeFrom(location.left + 4.dp, location.middleY(), -1, 0, 8.dp),
                // The search bar past its hint, up across its top edge (the bar is 56 dp, the hint in its
                // middle) to the screen's top.
                "search bar" to screen.edgeFrom(hint.right + 16.dp, hint.middleY(), 0, -1, 40.dp),
                // Each chip from 4 dp before its icon (18 dp, 8 dp before the text), leftward across its
                // 12 dp start padding and its edge to 4 dp outside it.
                "'could not load' chip" to screen.edgeFrom(notice.left - chipIconStart + 4.dp, notice.middleY(), -1, 0, 12.dp),
                "missing-service chip" to chips.edgeFrom(banner.left - chipIconStart + 4.dp, banner.middleY(), -1, 0, 12.dp),
            )
        edges.forEach { (what, colour) -> assertStandsOut(what, colour) }
        // As in light, a notice is a step apart from the controls above it, here lighter.
        val control = screen.at(hint.right + 16.dp, hint.middleY())
        val fill = chips.at(banner.left - chipIconStart - 4.dp, banner.middleY())
        assertTrue("the missing-service chip ($fill) is lighter than the controls ($control)", fill.luminance() > control.luminance())
    }

    /** From a chip's text back to the start of its icon: the 8 dp gap and the 18 dp icon (sp, at the normal font). */
    private val chipIconStart = 26.dp

    @Test
    @Config(qualifiers = "w412dp-h915dp-night")
    fun theAreaPickersBarAndCardOverTheDarkMapHaveAnEdgeThatStandsOutFromItsLand() {
        showDark(areaPicker = AreaPickerUi(fits = true))
        val screen = compose.onRoot().captureToImage().toPixelMap()
        val cancel = compose.onNodeWithContentDescription("Cancel").getUnclippedBoundsInRoot()
        val title = compose.onNodeWithText("Download this area", useUnmergedTree = true).getUnclippedBoundsInRoot()
        // The map around them is shaded, darker than its land, so the land is the stricter measure.
        // The bar from 4 dp inside its Cancel button (the icon is 24 dp in its middle), leftward
        // across the bar's start edge.
        assertStandsOut("area picker's bar", screen.edgeFrom(cancel.left + 4.dp, cancel.middleY(), -1, 0, 8.dp))
        // The card from its 16 dp start padding, on the title's line, leftward across its edge.
        assertStandsOut("area picker's card", screen.edgeFrom(title.left - 8.dp, title.middleY(), -1, 0, 16.dp))
    }

    /**
     * The start edge of the panel beside the wide screen's map, on the line of [text]: from 4 dp inside
     * the panel leftward across its edge to 4 dp outside it. The panel's content starts 16 dp in, so
     * the path holds only its fill, its edge and the map. The panel starts at the map's 16 dp margin
     * (the test screen has no side insets and is left to right).
     */
    private fun panelEdgeOnLineOf(text: String): Color {
        val screen = compose.onRoot().captureToImage().toPixelMap()
        val line = compose.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()
        return screen.edgeFrom(16.dp + 4.dp, line.middleY(), -1, 0, 8.dp)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night")
    fun theSearchPanelOfAWideScreenOverTheDarkMapHasAnEdgeThatStandsOutFromItsLand() {
        showDark(search = SearchState(mode = SearchMode.Editing))
        assertStandsOut("search panel", panelEdgeOnLineOf(recent))
    }

    private val placeContext =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    private val placeActions =
        PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night")
    fun thePlacePanelOfAWideScreenOverTheDarkMapHasAnEdgeThatStandsOutFromItsLand() {
        val page = PlacePageState(place.copy(name = "Kunsthaus", osm = null), loading = emptySet())
        showDark(
            placePage =
                PlacePageSlot(
                    full = false,
                    sheet = { _ -> },
                    panel = { modifier -> PlacePanel(page, placeContext, placeActions, modifier) },
                ),
        )
        assertStandsOut("place panel", panelEdgeOnLineOf("Kunsthaus"))
    }

    /**
     * A phone's bottom sheet (every sheet is one `MapSheet`, here a place's at half height) has the
     * same edge: its fill is within 1.2:1 of both lands, so without one only the handle marks where
     * it starts. From 4 dp below the sheet's top, on the right of the handle where neither the credits
     * nor My location ride above it, upward across the top edge into the map.
     */
    @Test
    @Config(qualifiers = "w412dp-h915dp-night")
    fun aPhonesBottomSheetOverTheDarkMapHasAnEdgeThatStandsOutFromItsLand() {
        val page = PlacePageState(place.copy(name = "Kunsthaus", osm = null), loading = emptySet())
        showDark(
            placePage =
                PlacePageSlot(
                    full = false,
                    sheet = { frame -> PlaceSheet(page, placeContext, placeActions, SheetStop.Half, {}, frame) },
                    panel = { _ -> },
                ),
        )
        val screen = compose.onRoot().captureToImage().toPixelMap()
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot()
        assertStandsOut("place sheet", screen.edgeFrom(300.dp, handle.top + 4.dp, 0, -1, 12.dp))
        // Only its top: no line down the screen's own edges, where the sheet meets them.
        val inside = screen.at(200.dp, handle.top + 120.dp)
        val sideY = handle.top + 120.dp
        for ((what, colour) in listOf("left" to screen.at(0.dp, sideY), "right" to screen.at(411.dp, sideY))) {
            assertTrue("on $style, the sheet's $what side ($colour) is its fill ($inside), no edge", contrast(colour, inside) < 1.05f)
        }
    }

    /**
     * While a dark `MapSheet` opens, closes or is dragged below its 28 dp corner height,
     * `sheetEdge` clamps its corners to the sheet's height and half width, clips to the sheet's
     * own shape, draws no side lines when no height remains below the corners, and draws nothing
     * at zero height.
     */
    @Test
    @Config(qualifiers = "w412dp-h915dp-night")
    fun aDarkSheetTenDpHighDrawsNothingOutsideItsOwnShape() {
        var stop by mutableStateOf(SheetStop.Hidden)
        compose.setContent {
            density = LocalDensity.current
            PubkyMapsTheme(darkTheme = true) {
                Box(Modifier.fillMaxSize().background(land)) {
                    // Keep 100 dp of land visible below the sheet's bottom (y = 815 dp) and make
                    // the sheet narrower than the 412 dp window (`sides` true) so any unclipped
                    // stroke below the sheet or folded side lines show immediately on `land`.
                    Box(Modifier.fillMaxSize().padding(bottom = 100.dp)) {
                        MapSheet(
                            stop = stop,
                            onStopChange = { stop = it },
                            paneTitle = "Sheet",
                            topSpace = 0.dp,
                            bottomInset = 0.dp,
                            heights = SheetHeights.LowestAndHalf,
                            onClosed = {},
                            maxSheetWidth = 300.dp,
                            header = { Box(Modifier.fillMaxWidth().height(52.dp)) },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        // At zero height (`SheetStop.Hidden`, sitting at y = 815 dp), nothing is drawn below or at it.
        val zeroDp = compose.onRoot().captureToImage().toPixelMap()
        for ((x, y) in listOf(56.5.dp to 815.5.dp, 200.dp to 815.5.dp, 56.5.dp to 830.dp, 355.5.dp to 830.dp)) {
            val pixel = zeroDp.at(x, y)
            assertTrue("on $style, 0 dp sheet drew $pixel at ($x, $y)", contrast(pixel, land) < 1.01f)
        }

        // Open to Lowest (100 dp tall, y = 715..815 dp), then drag down and hold at 10 dp high (y = 805..815 dp).
        compose.runOnUiThread { stop = SheetStop.Lowest }
        compose.waitForIdle()
        val sheetBottom = 815.dp
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE)
        handle.performTouchInput {
            down(center)
            moveBy(Offset(0f, viewConfiguration.touchSlop + 1f))
        }
        val afterSlopTop = handle.getUnclippedBoundsInRoot().top
        val toTenDpPx = with(density) { (sheetBottom - 10.dp - afterSlopTop).toPx() }
        handle.performTouchInput { moveBy(Offset(0f, toTenDpPx)) }
        compose.waitForIdle()

        val tenTop = handle.getUnclippedBoundsInRoot().top
        assertTrue("expected sheet at ~10 dp height, top was $tenTop", tenTop in 804.dp..806.dp)
        val tenDp = compose.onRoot().captureToImage().toPixelMap()
        // Nothing outside the 10 dp shape: edge pixels (`luminance > land`) must not appear above,
        // below, or outside the clamped 10 dp corners (allowing only Surface's faint darker shadow
        // right next to the box, and pure land past it).
        for ((label, x, y) in listOf(
            Triple("above top", 200.dp, tenTop - 2.dp),
            Triple("below bottom middle", 200.dp, sheetBottom + 2.dp),
            Triple("below left arc/side", 56.5.dp, sheetBottom + 4.dp),
            Triple("below right arc/side", 355.5.dp, sheetBottom + 4.dp),
            Triple("below left arc far", 56.5.dp, sheetBottom + 10.dp),
            Triple("below right arc far", 355.5.dp, sheetBottom + 10.dp),
            Triple("outside left corner", 57.dp, tenTop + 1.dp),
            Triple("outside right corner", 355.dp, tenTop + 1.dp),
        )) {
            val pixel = tenDp.at(x, y)
            assertTrue(
                "on $style, 10 dp sheet $label ($x, $y) drew $pixel outside its shape (land $land)",
                pixel.luminance() <= land.luminance() && contrast(pixel, land) < 1.3f,
            )
        }
        for ((x, y) in listOf(200.dp to sheetBottom + 10.dp, 56.5.dp to sheetBottom + 16.dp, 355.5.dp to sheetBottom + 16.dp)) {
            val pixel = tenDp.at(x, y)
            assertTrue("on $style, 10 dp sheet drew $pixel below shadow at ($x, $y)", contrast(pixel, land) < 1.01f)
        }
        // Inside the sheet (away from the 10 dp clamped corners), only the sheet fill shows, no 28 dp arc across it.
        val fill = tenDp.at(200.dp, tenTop + 5.dp)
        for ((label, x, y) in listOf(
            Triple("inside left interior", 68.dp, tenTop + 5.dp),
            Triple("inside right interior", 344.dp, tenTop + 5.dp),
        )) {
            val pixel = tenDp.at(x, y)
            assertTrue("on $style, 10 dp sheet $label ($x, $y) drew $pixel instead of fill $fill", contrast(pixel, fill) < 1.05f)
        }
        // Top edge still stands out from the land.
        assertStandsOut("10 dp sheet top", tenDp.edgeFrom(200.dp, tenTop + 5.dp, 0, -1, 10.dp))

        // Drag down to 0.5 dp height (below the 1 dp stroke): clipped cleanly at y = 815 dp.
        val toHalfDpPx = with(density) { (sheetBottom - 0.5.dp - tenTop).toPx() }
        handle.performTouchInput { moveBy(Offset(0f, toHalfDpPx)) }
        compose.waitForIdle()
        val halfDp = compose.onRoot().captureToImage().toPixelMap()
        assertTrue("on $style, 0.5 dp sheet drew below its end", contrast(halfDp.at(200.dp, sheetBottom + 1.dp), land) < 1.01f)
        handle.performTouchInput { up() }
    }

    /**
     * When a dark sheet is narrower than twice the 28 dp corner radius (here 40 dp wide),
     * `sheetEdge` clamps the corner radius to half the width (20 dp) so the arcs meet cleanly at
     * the top middle without reversing or drawing across the sheet.
     */
    @Test
    @Config(qualifiers = "w412dp-h915dp-night")
    fun aNarrowDarkSheetClampsCornersToHalfWidth() {
        compose.setContent {
            density = LocalDensity.current
            PubkyMapsTheme(darkTheme = true) {
                Box(Modifier.fillMaxSize().background(land)) {
                    MapSheet(
                        stop = SheetStop.Lowest,
                        onStopChange = {},
                        paneTitle = "Sheet",
                        topSpace = 0.dp,
                        bottomInset = 0.dp,
                        heights = SheetHeights.LowestAndHalf,
                        onClosed = {},
                        maxSheetWidth = 40.dp,
                        header = { Box(Modifier.fillMaxWidth().height(52.dp)) },
                    )
                }
            }
        }
        compose.waitForIdle()
        val screen = compose.onRoot().captureToImage().toPixelMap()
        val top = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot().top
        // Centered 40 dp sheet spans x = 186..226 dp; corner radius clamps to 20 dp.
        // Without the half-width clamp, the 28 dp path draws at (195, top+1) outside the 20 dp
        // corners and cuts across the interior at (193, top+10) and (219, top+10).
        for ((label, x, y) in listOf(
            Triple("outside left 20 dp corner", 189.dp, top + 3.dp),
            Triple("outside right 20 dp corner", 223.dp, top + 3.dp),
            Triple("outside left top rim", 195.dp, top + 1.dp),
            Triple("outside right top rim", 217.dp, top + 1.dp),
        )) {
            val pixel = screen.at(x, y)
            assertTrue(
                "on $style, narrow sheet $label ($x, $y) drew $pixel outside its shape (land $land)",
                pixel.luminance() <= land.luminance() && contrast(pixel, land) < 1.3f,
            )
        }
        val fill = screen.at(206.dp, top + 60.dp)
        for ((label, x, y) in listOf(
            Triple("top middle interior", 206.dp, top + 10.dp),
            Triple("left interior", 193.dp, top + 10.dp),
            Triple("right interior", 219.dp, top + 10.dp),
        )) {
            assertTrue(
                "on $style, narrow sheet $label drew ${screen.at(x, y)} instead of fill $fill",
                contrast(screen.at(x, y), fill) < 1.05f,
            )
        }
        assertStandsOut("narrow sheet top", screen.edgeFrom(206.dp, top + 10.dp, 0, -1, 14.dp))
    }

    private fun assertStandsOut(
        what: String,
        colour: Color,
    ) {
        val ratio = contrast(colour, land)
        assertTrue("on $style, the $what's edge ($colour) stands out from the land: $ratio:1, needs 1.5:1", ratio >= 1.5f)
    }

    companion object {
        /**
         * The land (background layer) of each default dark style, from its style.json. The names must
         * be the default list's, so a new default dark style needs its land here.
         */
        private val lands =
            mapOf(
                "OpenFreeMap Dark" to Color(0xFF0C0C0C),
                "VersaTiles Colorful Dark" to Color(0xFF282725),
            )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> {
            val defaults = ServerDefaults.lists.mapStyles(darkTheme = true).map { it.name }
            check(defaults == lands.keys.toList()) { "the default dark styles $defaults need their land in this test" }
            return lands.map { (name, colour) -> arrayOf(name, colour.toArgb()) }
        }
    }
}
