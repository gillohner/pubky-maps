package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.AreaPickerUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import kotlin.math.ceil

/**
 * The map's credits chip ([to.pubky.maps.map.CreditsChip]) hugs its longest wrapped line when its
 * text wraps onto two or more lines (at 200 % font, with extra layers, or in RTL), instead of
 * stretching to the whole available width; where a credit is wider than the chip can grow (200 %
 * font on a 280 dp split screen) its text shrinks just enough to keep each word (a © with its name) whole.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class CreditsChipTest {
    @get:Rule
    val compose = createComposeRule()

    private val defaultCredits =
        ServerDefaults.lists
            .mapStyles(darkTheme = false)
            .first()
            .attribution

    private fun showMap(
        attribution: List<AttributionLink> = defaultCredits,
        fontScale: Float = 2f,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        areaPicker: AreaPickerUi? = null,
        guidance: GuidanceUi? = null,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides layoutDirection,
            ) {
                PubkyMapsTheme {
                    MapScreen(
                        attribution = attribution,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenYou = {},
                        search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                        layers = MapLayersUi(MapLayerChoice.atStart()),
                        areaPicker = areaPicker,
                        guidance = guidance,
                    ) { Box(Modifier.fillMaxSize().background(Color.Gray)) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun sampleGuidance(): GuidanceUi {
        val hb = GeoPoint(47.3779, 8.5403)
        val kunsthaus = GeoPoint(47.3702, 8.5486)
        val route =
            Route(
                listOf(hb, kunsthaus),
                seconds = 289.0,
                meters = 1401.0,
                steps =
                    listOf(
                        RouteStep("Drive north.", Turn.Depart, 35.0, hb, 0),
                        RouteStep("Arrive.", Turn.Arrive, 0.0, kunsthaus, 1),
                    ),
            )
        return GuidanceUi(
            directions =
                Directions(
                    "osm:relation/3768127",
                    kunsthaus,
                    TravelMode.Car,
                    hb,
                    RouteStatus.Found(route, "https://valhalla1.openstreetmap.de"),
                    guiding = true,
                    progress = RouteProgress(0, 100.0, 0.0, false, false, 1, 150.0, 870.0, 180.0, 180.0),
                ),
            placeName = "Kunsthaus Zürich",
            arrival = "12:03",
            following = true,
            onRecenter = {},
            onRouteAgain = {},
            onEnd = {},
            voice = true,
        )
    }

    private fun chipTextLayout(): TextLayoutResult {
        val node =
            compose
                .onNode(
                    hasAnyAncestor(hasContentDescription("Map data", substring = true)) and
                        SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
                    useUnmergedTree = true,
                ).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    private fun assertChipHugsLongestLine(expectedLines: Int) {
        val chip = compose.onNodeWithContentDescription("Map data", substring = true)
        chip.assertIsDisplayed()
        val chipBounds = chip.getUnclippedBoundsInRoot()
        val layout = chipTextLayout()
        assertEquals("expected $expectedLines wrapped lines", expectedLines, layout.lineCount)
        val longestLinePx =
            (0 until layout.lineCount).maxOf { ceil(layout.getLineRight(it) - layout.getLineLeft(it)) }
        val chipWidthPx = with(compose.density) { (chipBounds.right - chipBounds.left).toPx() }
        val expectedWidthPx = longestLinePx + with(compose.density) { (Space.sm * 2).toPx() }
        assertTrue(
            "credits chip ($chipWidthPx px) should hug its longest line ($expectedWidthPx px)",
            chipWidthPx in (expectedWidthPx - 4f)..(expectedWidthPx + 4f),
        )
        val touch = chip.fetchSemanticsNode().touchBoundsInRoot
        val minTouchPx = with(compose.density) { TouchTarget.toPx() }
        assertTrue("touch target ${touch.width} x ${touch.height} px", touch.width >= minTouchPx && touch.height >= minTouchPx)
    }

    @Test
    fun atNormalFontCreditsChipStaysOnOneLine() {
        showMap(fontScale = 1f)
        assertChipHugsLongestLine(expectedLines = 1)
    }

    @Test
    fun emptyAttributionKeepsTheMinimumTouchTarget() {
        showMap(attribution = emptyList(), fontScale = 2f)
        val chip = compose.onNodeWithContentDescription("Map data: ")
        chip.assertIsDisplayed()
        val touch = chip.fetchSemanticsNode().touchBoundsInRoot
        val minTouchPx = with(compose.density) { TouchTarget.toPx() }
        assertTrue("touch target ${touch.width} x ${touch.height} px", touch.width >= minTouchPx && touch.height >= minTouchPx)
    }

    @Test
    fun plainCreditsWithoutCopyrightSignHugTheirLongestLine() {
        val plain =
            listOf(
                AttributionLink("City vector tiles", "https://example.org/tiles"),
                AttributionLink("Transit network overlay", "https://example.org/transit"),
            )
        showMap(attribution = plain, fontScale = 2f)
        assertChipHugsLongestLine(expectedLines = 2)
    }

    @Test
    fun wideMapAtLargestFontKeepsDefaultCreditsOnOneLine() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Box(Modifier.width(900.dp)) {
                            MapScreen(
                                attribution = defaultCredits,
                                mapUnavailable = false,
                                onRetryMap = {},
                                onMyLocation = {},
                                onOpenYou = {},
                                search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                                layers = MapLayersUi(MapLayerChoice.atStart()),
                            ) { Box(Modifier.fillMaxSize().background(Color.Gray)) }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertChipHugsLongestLine(expectedLines = 1)
    }

    @Test
    fun atLargestFontCreditsChipHugsItsWrappedLines() {
        showMap(fontScale = 2f)
        assertChipHugsLongestLine(expectedLines = 2)
    }

    @Test
    fun inRtlAtLargestFontCreditsChipHugsItsWrappedLinesWithoutExtraBreaks() {
        showMap(fontScale = 2f, layoutDirection = LayoutDirection.Rtl)
        assertChipHugsLongestLine(expectedLines = 2)
    }

    @Test
    fun inAreaPickerAtLargestFontCreditsChipHugsItsWrappedLines() {
        showMap(
            fontScale = 2f,
            areaPicker =
                AreaPickerUi(
                    fits = true,
                    freeBytes = 12_300_000_000L,
                    onFrame = {},
                    onDownload = {},
                    onCancel = {},
                ),
        )
        assertChipHugsLongestLine(expectedLines = 2)
    }

    @Test
    fun extraLayersCreditsWrappingToThreeLinesHugTheLongestLine() {
        val threeCredits =
            defaultCredits +
                AttributionLink("© Waymarked Trails", "https://hiking.waymarkedtrails.org/")
        showMap(attribution = threeCredits, fontScale = 2f)
        assertChipHugsLongestLine(expectedLines = 3)
    }

    @Test
    fun duringGuidanceAtLargestFontCreditsChipHugsItsWrappedLines() {
        showMap(fontScale = 2f, guidance = sampleGuidance())
        assertChipHugsLongestLine(expectedLines = 2)
    }

    @Test
    @Config(qualifiers = "w600dp-h400dp-land-notnight-mdpi")
    fun duringGuidanceOnWideScreenWithExtraCreditsHugsItsWrappedLines() {
        val manyCredits =
            defaultCredits +
                listOf(
                    AttributionLink("© OpenRailwayMap", "https://www.openrailwaymap.org/"),
                    AttributionLink("© Waymarked Trails", "https://hiking.waymarkedtrails.org/"),
                )
        showMap(attribution = manyCredits, fontScale = 2f, guidance = sampleGuidance())
        assertChipHugsLongestLine(expectedLines = 2)
    }

    private val satelliteSwisstopoCredits =
        defaultCredits +
            AttributionLink("© swisstopo", "https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices") +
            AttributionLink(
                "Sentinel-2 cloudless 2016 by EOX (modified Copernicus Sentinel data 2016 & 2017)",
                "https://s2maps.eu",
                chipLabel = "Sentinel-2 by EOX",
            )

    @Test
    fun satelliteCreditsWithSentinel2AndSwisstopoHugAtNormalFont() {
        showMap(attribution = satelliteSwisstopoCredits, fontScale = 1f)
        assertChipHugsLongestLine(expectedLines = 2)
    }

    @Test
    fun satelliteCreditsWithSentinel2AndSwisstopoHugAtLargestFont() {
        showMap(attribution = satelliteSwisstopoCredits, fontScale = 2f)
        assertChipHugsLongestLine(expectedLines = 4)
    }

    /** The chip's lines break only at spaces (a credit's copyright sign is held to its name by a no-break space). */
    private fun assertCreditsWhole(): TextLayoutResult {
        val layout = chipTextLayout()
        val text = layout.layoutInput.text.text
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            val atSpace = text[end - 1] == ' ' || (end < text.length && text[end] == ' ')
            assertTrue("\"$text\" broke mid-word after \"${text.substring(0, end)}\"", atSpace)
        }
        for (line in 0 until layout.lineCount) assertFalse("line $line is cut", layout.isLineEllipsized(line))
        return layout
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun onASplitScreenAtLargestFontEachCreditStaysWhole() {
        showMap(fontScale = 2f)
        compose.onRoot().captureRoboImage("screenshots/map-credits-large-font-splitphone-light.png")
        val layout = assertCreditsWhole()
        assertEquals("one credit per line", 2, layout.lineCount)
        val size = layout.layoutInput.style.fontSize
        // labelSmall is 11 sp, drawn twice as large at 200 %: smaller than that, only as small as the
        // widest credit needs, and still above 130 % of the normal size.
        assertTrue("credits at $size between 130 % and 200 % of the normal size", size.value > 11f * 1.3f / 2 && size.value < 11f)
        assertChipHugsLongestLine(expectedLines = 2)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-night-mdpi")
    fun onASplitScreenAtLargestFontInTheDarkEachCreditStaysWhole() {
        showMap(fontScale = 2f)
        compose.onRoot().captureRoboImage("screenshots/map-credits-large-font-splitphone-dark.png")
        assertCreditsWhole()
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun onASplitScreenInRtlAtLargestFontEachCreditStaysWhole() {
        showMap(fontScale = 2f, layoutDirection = LayoutDirection.Rtl)
        assertCreditsWhole()
        assertChipHugsLongestLine(expectedLines = 2)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun onASplitScreenAtNormalFontTheCreditsKeepTheirSize() {
        showMap(fontScale = 1f)
        assertEquals(11.sp, chipTextLayout().layoutInput.style.fontSize)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun onAPhoneAtLargestFontWholeCreditsKeepTheFullSize() {
        showMap(fontScale = 2f)
        assertEquals("labelSmall stays 11 sp, scaled by the font", 11.sp, assertCreditsWhole().layoutInput.style.fontSize)
    }

    @Test
    @Config(qualifiers = "w160dp-h915dp-notnight-mdpi")
    fun neverSmallerThanAtNormalFont() {
        showMap(fontScale = 2f)
        assertEquals(5.5.sp, chipTextLayout().layoutInput.style.fontSize)
    }

    private val satelliteUsgsCredits =
        defaultCredits +
            AttributionLink(
                "USGS The National Map",
                "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer",
                chipLabel = "USGS",
            ) +
            AttributionLink(
                "Sentinel-2 cloudless 2016 by EOX (modified Copernicus Sentinel data 2016 & 2017)",
                "https://s2maps.eu",
                chipLabel = "Sentinel-2 by EOX",
            )

    private fun lineTexts(layout: TextLayoutResult): List<String> {
        val raw = layout.layoutInput.text.text
        return (0 until layout.lineCount).map { line ->
            raw.substring(layout.getLineStart(line), layout.getLineEnd(line)).trim().replace('\u00A0', ' ')
        }
    }

    private fun assertEachCreditOnOneLine(
        credits: List<AttributionLink>,
        layout: TextLayoutResult,
    ) {
        val shown = credits.filter { it.label.startsWith("©") || it.chipLabel != null }.ifEmpty { credits }
        val lines = lineTexts(layout)
        for (credit in shown) {
            val expected = (credit.chipLabel ?: credit.label).removeSuffix(" contributors")
            assertTrue(
                "expected \"$expected\" intact on a single line, got $lines",
                lines.any { expected in it },
            )
        }
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun onASplitScreenAtLargestFontMultiWordCreditsStayOnOneLineEach() {
        showMap(attribution = satelliteUsgsCredits, fontScale = 2f)
        compose.onRoot().captureRoboImage("screenshots/map-credits-satellite-large-font-splitphone-light.png")
        val layout = assertCreditsWhole()
        assertEachCreditOnOneLine(satelliteUsgsCredits, layout)
        assertChipHugsLongestLine(expectedLines = 4)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-night-mdpi")
    fun onASplitScreenAtLargestFontInTheDarkMultiWordCreditsStayOnOneLineEach() {
        showMap(attribution = satelliteUsgsCredits, fontScale = 2f)
        compose.onRoot().captureRoboImage("screenshots/map-credits-satellite-large-font-splitphone-dark.png")
        val layout = assertCreditsWhole()
        assertEachCreditOnOneLine(satelliteUsgsCredits, layout)
        assertChipHugsLongestLine(expectedLines = 4)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun onASplitScreenAtLargestFontWaymarkedTrailsStaysOnOneLine() {
        val nswHiking =
            defaultCredits +
                AttributionLink("© NSW Spatial Services (CC BY 4.0)", "https://www.spatial.nsw.gov.au", chipLabel = "© NSW") +
                AttributionLink("Waymarked Trails", "https://waymarkedtrails.org", chipLabel = "Waymarked Trails")
        showMap(attribution = nswHiking, fontScale = 2f)
        val layout = assertCreditsWhole()
        assertEachCreditOnOneLine(nswHiking, layout)
        assertChipHugsLongestLine(expectedLines = 4)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun onASplitScreenAtLargestFontALongCustomCreditWrapsAtSpacesAboveNormalFloor() {
        val longCustom =
            listOf(AttributionLink("Department of Geodesy and Spatial Mapping Data", "https://example.org"))
        showMap(attribution = longCustom, fontScale = 2f)
        val layout = assertCreditsWhole()
        assertTrue("expected long custom credit to wrap across lines", layout.lineCount > 1)
        assertTrue("never smaller than 100 % normal font", layout.layoutInput.style.fontSize >= 5.5.sp)
        assertChipHugsLongestLine(expectedLines = layout.lineCount)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun onASplitScreenAtLargestFontShortMultiWordCreditsStayIntactBesideALongCopyrightCredit() {
        val mixed =
            listOf(
                AttributionLink("© NSW Spatial Services (CC BY 4.0)", "https://www.spatial.nsw.gov.au", chipLabel = "© NSW"),
                AttributionLink("Sentinel-2", "https://s2maps.eu", chipLabel = "Sentinel-2 by EOX"),
                AttributionLink("© Department of Geodesy and Spatial Mapping Data", "https://example.org"),
            )
        showMap(attribution = mixed, fontScale = 2f)
        val layout = assertCreditsWhole()
        val lines = lineTexts(layout)
        assertTrue("short multi-word credit stays on one line: $lines", lines.any { "Sentinel-2 by EOX" in it })
        assertTrue("long credit wraps at spaces instead of shrinking below 100 %: $lines", layout.lineCount >= 4)
        assertTrue("never smaller than 100 % normal font", layout.layoutInput.style.fontSize >= 5.5.sp)
        assertChipHugsLongestLine(expectedLines = layout.lineCount)
    }
}
