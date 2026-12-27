package to.pubky.maps.android

import android.content.res.Configuration
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.CorridorTransitRoute
import to.pubky.maps.map.TappedTransitRoute
import to.pubky.maps.map.TransitVectorRouteDetails
import to.pubky.maps.map.TransitVectorStop
import to.pubky.maps.map.transitVectorRouteSlot
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.ui.SheetStop

/**
 * Screenshots of a tapped public transport route sheet (phone 412x915 dp, tablet 1280x800 dp,
 * light/dark, 200 % font): Zürich S-Bahn S2 with corridor switcher and stops timeline.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class TransitVectorRouteScreenshotTest {
    private val sampleRoute =
        TappedTransitRoute(
            relId = 101L,
            modeRaw = "train",
            mode = TransitLegMode.Rail,
            ref = "S2",
            refs = listOf("S2", "S7", "IR 36"),
            colourHex = "#0066CC",
            name = "S-Bahn S2",
            from = "Zürich HB",
            to = "Ziegelbrücke",
            operatorName = "SBB CFF FFS",
            corridorRoutes =
                listOf(
                    CorridorTransitRoute(101L, "S2", "Zürich HB", "Ziegelbrücke", "#0066CC"),
                    CorridorTransitRoute(202L, "S7", "Winterthur", "Rapperswil", "#1E88E5"),
                    CorridorTransitRoute(303L, "IR 36", "Basel SBB", "Zürich Flughafen", "#D32F2F"),
                ),
        )

    private val details =
        TransitVectorRouteDetails(
            segments =
                listOf(
                    listOf(
                        GeoPoint(47.37818, 8.54021),
                        GeoPoint(47.36380, 8.53130),
                        GeoPoint(47.29120, 8.56510),
                        GeoPoint(47.25640, 8.60010),
                    ),
                ),
            stops =
                listOf(
                    TransitVectorStop(
                        OsmId(OsmType.Node, 10L),
                        "Zürich HB",
                        "train",
                        TransitLegMode.Rail,
                        GeoPoint(47.37818, 8.54021),
                        1,
                        null,
                        setOf(101L),
                    ),
                    TransitVectorStop(
                        OsmId(OsmType.Node, 11L),
                        "Zürich Enge",
                        "train",
                        TransitLegMode.Rail,
                        GeoPoint(47.36380, 8.53130),
                        1,
                        null,
                        setOf(101L),
                    ),
                    TransitVectorStop(
                        OsmId(OsmType.Node, 12L),
                        "Thalwil",
                        "train",
                        TransitLegMode.Rail,
                        GeoPoint(47.29120, 8.56510),
                        1,
                        null,
                        setOf(101L),
                    ),
                    TransitVectorStop(
                        OsmId(OsmType.Node, 13L),
                        "Horgen",
                        "train",
                        TransitLegMode.Rail,
                        GeoPoint(47.25640, 8.60010),
                        2,
                        null,
                        setOf(101L),
                    ),
                ),
        )

    private fun capture(
        name: String,
        widthDp: Int,
        heightDp: Int,
        dark: Boolean,
        largeFont: Boolean = false,
    ) {
        captureRoboImage(
            filePath = "screenshots/$name.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = widthDp, heightDp = heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme {
                PlaceholderMap(
                    transitRoute =
                        transitVectorRouteSlot(
                            route = sampleRoute,
                            details = details,
                            focusedStop = GeoPoint(47.29120, 8.56510),
                            onSelectCorridorRoute = {},
                            onFocusStop = {},
                            onOpenStop = {},
                            onOpenOsmRelation = {},
                            onClose = {},
                            stop = SheetStop.Half,
                            onStopChange = {},
                        ),
                )
            }
        }
    }

    @Test
    fun routeSheetPhoneLight() = capture("transit-vector-route-phone-light", 412, 915, dark = false)

    @Test
    fun routeSheetPhoneDark() = capture("transit-vector-route-phone-dark", 412, 915, dark = true)

    @Test
    fun routeSheetLargeFontPhoneLight() = capture("transit-vector-route-large-font-phone-light", 412, 915, dark = false, largeFont = true)

    @Test
    fun routeSheetTabletLight() = capture("transit-vector-route-tablet-light", 1280, 800, dark = false)

    @Test
    fun routeSheetTabletDark() = capture("transit-vector-route-tablet-dark", 1280, 800, dark = true)
}
