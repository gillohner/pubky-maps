package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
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
import org.robolectric.RuntimeEnvironment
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
import to.pubky.maps.ui.MapSurfaces
import kotlin.math.abs

/**
 * Expanded opening hours ([to.pubky.maps.place.PlaceSections]) keep day names and time ranges
 * unbroken at 200 % font and on narrow widths while preserving the 112 dp day column at 1x font.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class PlaceHoursLargeFontTest {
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

    private val actions =
        PlacePageActions(
            onClose = {},
            onShare = null,
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
        )

    private fun pageWithHours(openingHours: String): PlacePageState {
        val uri = "https://www.openstreetmap.org/node/1"
        val ref =
            PlaceRef(
                uri = uri,
                name = "Kunsthaus",
                point = GeoPoint(47.3701, 8.5481),
                osm = OsmId(OsmType.Node, 1),
                source = PlaceSource.Map,
                category = "Museum",
            )
        return PlacePageState(
            place = ref,
            card =
                PlaceCardInfo(
                    id = "1",
                    uri = uri,
                    name = "Kunsthaus",
                    type = "Museum",
                    category = "tourism/museum",
                    address = "Heimplatz 1, 8001 Zürich",
                    lat = 47.3701,
                    lon = 8.5481,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = listOf(uri),
                    collections = 0,
                    facts = mapOf("opening_hours" to openingHours),
                ),
            loading = emptySet(),
        )
    }

    private fun showExpandedHours(
        openingHours: String = "Tu-Su 10:00-18:00; Th 10:00-20:00; PH 10:00-18:00",
        fontScale: Float = 2f,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) {
        RuntimeEnvironment.setFontScale(fontScale)
        val page = pageWithHours(openingHours)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                ScreenshotTheme {
                    Surface(color = MapSurfaces.sheet) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            PlaceSections(page, context, actions)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Today:", substring = true).performClick()
        compose.waitForIdle()
    }

    private fun textLayout(
        text: String,
        first: Boolean = false,
    ): TextLayoutResult {
        val node =
            if (first) {
                compose.onAllNodesWithText(text, useUnmergedTree = true).onFirst().fetchSemanticsNode()
            } else {
                compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            }
        val results = mutableListOf<TextLayoutResult>()
        node.config
            .getOrNull(SemanticsActions.GetTextLayoutResult)
            ?.action
            ?.invoke(results)
        return results.single()
    }

    @Test
    fun largeFontPhoneKeepsWeekDaysAndHoursOnOneLineAlignedInTwoColumns() {
        showExpandedHours(fontScale = 2f)
        val wedBounds = compose.onNodeWithText("Wednesday", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val thuBounds = compose.onNodeWithText("Thursday", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val wedHours = compose.onAllNodesWithText("10:00–18:00", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        val thuHours = compose.onNodeWithText("10:00–20:00", useUnmergedTree = true).getUnclippedBoundsInRoot()

        assertEquals("Wednesday should stay on 1 line at 200 % font", 1, textLayout("Wednesday").lineCount)
        assertEquals("Thursday should stay on 1 line at 200 % font", 1, textLayout("Thursday").lineCount)
        assertEquals("10:00–18:00 should stay on 1 line at 200 % font", 1, textLayout("10:00–18:00", first = true).lineCount)
        assertEquals("10:00–20:00 should stay on 1 line at 200 % font", 1, textLayout("10:00–20:00").lineCount)

        assertTrue("Hours should sit beside Wednesday (${wedHours.left} >= ${wedBounds.right})", wedHours.left >= wedBounds.right)
        assertTrue("Hours should sit on the same row as Wednesday", abs(wedHours.top.value - wedBounds.top.value) < 4f)
        assertTrue("Hours column should align across rows", abs(wedHours.left.value - thuHours.left.value) < 1f)
        assertTrue("Thursday should stay left of hours", thuBounds.right <= thuHours.left)
        captureScreenRoboImage("screenshots/place-hours-expanded-large-font-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun largeFontPhoneDarkShowsExpandedWeek() {
        showExpandedHours(fontScale = 2f)
        assertEquals("Wednesday should stay on 1 line at 200 % font", 1, textLayout("Wednesday").lineCount)
        assertEquals("10:00–18:00 should stay on 1 line at 200 % font", 1, textLayout("10:00–18:00", first = true).lineCount)
        captureScreenRoboImage("screenshots/place-hours-expanded-large-font-phone-dark.png")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-notnight-mdpi")
    fun largeFontNarrowPhoneDoesNotSplitDayNamesOrTimeRanges() {
        showExpandedHours(fontScale = 2f)
        assertEquals("Wednesday should stay on 1 line on 360 dp at 200 % font", 1, textLayout("Wednesday").lineCount)
        assertEquals("10:00–18:00 should stay on 1 line on 360 dp at 200 % font", 1, textLayout("10:00–18:00", first = true).lineCount)
        val wedBounds = compose.onNodeWithText("Wednesday", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val wedHours = compose.onAllNodesWithText("10:00–18:00", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        assertTrue("Wednesday must fit inside 360 dp (${wedBounds.right})", wedBounds.right <= 360.dp)
        assertTrue("Hours must fit inside 360 dp (${wedHours.right})", wedHours.right <= 360.dp)
    }

    @Test
    @Config(qualifiers = "w280dp-h780dp-notnight-mdpi")
    fun largeFontSplitPhoneStacksHoursCleanlyWithoutMidWordOrTimeBreaks() {
        showExpandedHours(fontScale = 2f)
        assertEquals("Wednesday should stay on 1 line on 280 dp split phone", 1, textLayout("Wednesday").lineCount)
        assertEquals("10:00–18:00 should stay on 1 line on 280 dp split phone", 1, textLayout("10:00–18:00", first = true).lineCount)
        val wedBounds = compose.onNodeWithText("Wednesday", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val wedHours = compose.onAllNodesWithText("10:00–18:00", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        assertTrue("Hours should stack below Wednesday on 280 dp", wedHours.top >= wedBounds.bottom)
        assertTrue("Hours must fit inside 280 dp (${wedHours.right})", wedHours.right <= 280.dp)
        captureScreenRoboImage("screenshots/place-hours-expanded-large-font-split-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w280dp-h780dp-notnight-mdpi")
    fun largeFontSplitPhoneRtlStacksHoursWithMatchingRightAlignment() {
        showExpandedHours(fontScale = 2f, layoutDirection = LayoutDirection.Rtl)
        assertEquals("Wednesday should stay on 1 line in RTL", 1, textLayout("Wednesday").lineCount)
        assertEquals("10:00–18:00 should stay on 1 line in RTL", 1, textLayout("10:00–18:00", first = true).lineCount)
        val wedBounds = compose.onNodeWithText("Wednesday", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val wedHours = compose.onAllNodesWithText("10:00–18:00", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        assertTrue("Hours should stack below Wednesday in RTL", wedHours.top >= wedBounds.bottom)
        assertEquals("Stacked RTL hours should share right start edge with day", wedBounds.right.value, wedHours.right.value, 1f)
        assertTrue(
            "Hours must stay inside 280 dp in RTL (${wedHours.left}..${wedHours.right})",
            wedHours.left >= 0.dp && wedHours.right <= 280.dp,
        )
    }

    @Test
    fun largeFontMultiSpanHoursNeverBreakATimeRangeAcrossLines() {
        showExpandedHours(openingHours = "Mo-Su 09:00-12:00, 13:30-18:00", fontScale = 2f)
        assertEquals("Wednesday should stay on 1 line", 1, textLayout("Wednesday").lineCount)
        val hoursResult = textLayout("09:00–12:00, 13:30–18:00", first = true)
        for (line in 0 until hoursResult.lineCount) {
            val lineText =
                hoursResult.layoutInput.text.text
                    .substring(hoursResult.getLineStart(line), hoursResult.getLineEnd(line))
                    .trim()
            assertTrue(
                "Line '$lineText' should not break a time range mid-span",
                lineText == "09:00–12:00," || lineText == "09:00–12:00, 13:30–18:00" || lineText == "13:30–18:00",
            )
        }
    }

    @Test
    fun normalFontPhoneKeeps112DpDayColumnSideBySide() {
        showExpandedHours(fontScale = 1f)
        val wedBounds = compose.onNodeWithText("Wednesday", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val wedHours = compose.onAllNodesWithText("10:00–18:00", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        assertEquals("112 dp day column at 1x font must stay unchanged", 112f, wedHours.left.value - wedBounds.left.value, 1f)
        assertTrue("Hours should sit on the same row at 1x font", abs(wedHours.top.value - wedBounds.top.value) < 4f)
    }
}
