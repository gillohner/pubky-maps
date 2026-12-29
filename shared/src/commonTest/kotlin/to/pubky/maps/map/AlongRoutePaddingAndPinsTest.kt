package to.pubky.maps.map

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AlongRoutePaddingAndPinsTest {
    @Test
    fun alongRouteFitAndFocusPaddingReservePanelSideInLtrAndRtlAndTopClearanceInPortrait() {
        val tablet = DpSize(1280.dp, 800.dp)
        val ltrFit = alongRouteFitPadding(tablet, LayoutDirection.Ltr)
        val rtlFit = alongRouteFitPadding(tablet, LayoutDirection.Rtl)
        assertTrue(ltrFit.calculateLeftPadding(LayoutDirection.Ltr) > 300.dp)
        assertEquals(48.dp, ltrFit.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(48.dp, rtlFit.calculateLeftPadding(LayoutDirection.Ltr))
        assertTrue(rtlFit.calculateRightPadding(LayoutDirection.Ltr) > 300.dp)

        val phone = DpSize(412.dp, 915.dp)
        val phoneFit = alongRouteFitPadding(phone, LayoutDirection.Ltr)
        assertTrue(phoneFit.calculateTopPadding() >= 150.dp)
        assertTrue(phoneFit.calculateBottomPadding() >= 300.dp)

        val phoneFocus = alongRouteFocusPadding(phone, LayoutDirection.Ltr)
        assertTrue(phoneFocus.calculateTopPadding() >= 130.dp)
        assertTrue(phoneFocus.calculateBottomPadding() >= 250.dp)

        // Small compact viewports keep total padding below 75% so MapLibre never rejects bounds zoom.
        val compact = DpSize(360.dp, 540.dp)
        val compactFit = alongRouteFitPadding(compact, LayoutDirection.Ltr)
        assertTrue(compactFit.calculateTopPadding() + compactFit.calculateBottomPadding() <= compact.height * 0.75f)
        assertTrue(
            compactFit.calculateLeftPadding(LayoutDirection.Ltr) +
                compactFit.calculateRightPadding(LayoutDirection.Ltr) <= compact.width * 0.35f,
        )

        // Short narrow viewports (e.g. split screen or compact height) clamp focus top/bottom padding too.
        val shortNarrow = DpSize(580.dp, 360.dp)
        val shortFocus = alongRouteFocusPadding(shortNarrow, LayoutDirection.Ltr)
        assertTrue(shortFocus.calculateTopPadding() <= shortNarrow.height * 0.24f)
        assertTrue(shortFocus.calculateBottomPadding() <= shortNarrow.height * 0.50f)
        assertTrue(shortFocus.calculateTopPadding() + shortFocus.calculateBottomPadding() <= shortNarrow.height * 0.74f)
    }

    @Test
    fun alongRoutePinClickResultSelectsMatchingStationAndPassesStaleHits() {
        val placed =
            listOf(
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place = PlaceRef("osm:node/10", "Eni", GeoPoint(45.46, 9.19), null, PlaceSource.Map),
                            kind = PlaceKind.Fuel,
                        ),
                    detourMeters = 80.0,
                    alongMeters = 500.0,
                    detourSeconds = 60.0,
                ),
            )
        val matchingFeature =
            Feature(
                geometry = Point(Position(9.19, 45.46)),
                properties = JsonObject(mapOf(tapKeyProperty("osm:node/10"))),
            )
        val staleFeature =
            Feature(
                geometry = Point(Position(9.20, 45.47)),
                properties = JsonObject(mapOf(tapKeyProperty("osm:node/999"))),
            )

        val selected = mutableListOf<String>()
        assertEquals(ClickResult.Consume, alongRoutePinClickResult(listOf(matchingFeature), placed, selected::add))
        assertEquals(listOf("osm:node/10"), selected)

        assertEquals(ClickResult.Pass, alongRoutePinClickResult(listOf(staleFeature), placed, selected::add))
        assertEquals(listOf("osm:node/10"), selected)
    }
}
