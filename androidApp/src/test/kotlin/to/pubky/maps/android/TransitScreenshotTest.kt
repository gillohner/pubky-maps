package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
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
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitOccupancy
import to.pubky.maps.routing.TransitPlan
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.ui.SheetStop
import kotlin.time.Instant

/**
 * Screenshots of public transport directions (phone 412x915 dp, tablet 1280x800 dp, light/dark,
 * and 200 % font): the SBB-style trip list at Half, the swipeable preview card at Lowest, and the
 * side panel on tablet.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class TransitScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/$name$variant-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme { content() }
        }
    }

    private val now = Instant.parse("2026-12-25T20:00:00Z")
    private val luzern = GeoPoint(47.0502, 8.3093)
    private val zurich = GeoPoint(47.3769, 8.5417)

    private fun transitUi(): DirectionsUi {
        val walk =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Start", luzern, timeZoneId = "Europe/Zurich"),
                to = TransitStopPoint("Luzern", luzern, timeZoneId = "Europe/Zurich"),
                durationSeconds = 300,
                distanceMeters = 350.0,
                points = listOf(luzern, luzern),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val ir70 =
            TransitLeg(
                mode = TransitLegMode.RegionalRail,
                routeShortName = "IR70",
                routeLongName = null,
                routeColorHex = "1f6fb2",
                routeTextColorHex = "ffffff",
                headsign = "Sargans",
                agencyName = "SBB",
                from =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        track = "3",
                        time = Instant.parse("2026-12-25T20:10:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T20:09:00Z"),
                        delayMinutes = 1,
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Zürich HB",
                        zurich,
                        track = "4",
                        time = Instant.parse("2026-12-25T20:51:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T20:51:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 2460,
                distanceMeters = null,
                points = listOf(luzern, zurich),
                intermediateStops = emptyList(),
                realTime = true,
                cancelled = false,
            )
        val tram4 =
            TransitLeg(
                mode = TransitLegMode.Tram,
                routeShortName = "Tram 4",
                routeLongName = null,
                routeColorHex = "c62828",
                routeTextColorHex = "ffffff",
                headsign = "Bahnhof Tiefenbrunnen",
                agencyName = "VBZ",
                from =
                    TransitStopPoint(
                        "Zürich HB",
                        zurich,
                        track = "Bahnhofquai",
                        time = Instant.parse("2026-12-25T20:56:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T20:56:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Kunsthaus",
                        RouteFixtures.kunsthaus,
                        time = Instant.parse("2026-12-25T21:03:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T21:03:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 420,
                distanceMeters = null,
                points = listOf(zurich, RouteFixtures.kunsthaus),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val ir75 =
            ir70.copy(
                routeShortName = "IR75",
                from =
                    ir70.from.copy(
                        track = "5",
                        delayMinutes = null,
                        time = Instant.parse("2026-12-25T20:35:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T20:35:00Z"),
                    ),
                to =
                    ir70.to.copy(
                        track = "7",
                        time = Instant.parse("2026-12-25T21:25:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T21:25:00Z"),
                    ),
                durationSeconds = 3000,
            )
        val plan =
            TransitPlan(
                itineraries =
                    listOf(
                        TransitItinerary(
                            id = "t1",
                            startTime = Instant.parse("2026-12-25T20:04:00Z"),
                            endTime = Instant.parse("2026-12-25T21:03:00Z"),
                            durationSeconds = 3540,
                            transfers = 1,
                            legs = listOf(walk, ir70, tram4),
                            occupancy = TransitOccupancy(firstClass = 1, secondClass = 2),
                        ),
                        TransitItinerary(
                            id = "t2",
                            startTime = Instant.parse("2026-12-25T20:35:00Z"),
                            endTime = Instant.parse("2026-12-25T21:25:00Z"),
                            durationSeconds = 3000,
                            transfers = 0,
                            legs = listOf(ir75),
                            occupancy = TransitOccupancy(firstClass = 2, secondClass = 3),
                        ),
                    ),
                previousCursor = "EARLIER|1",
                nextCursor = "LATER|1",
                server = "https://api.transitous.org",
                enrichedBySwiss = true,
            )
        return DirectionsUi(
            directions =
                Directions(
                    RouteFixtures.place.uri,
                    RouteFixtures.kunsthaus,
                    TravelMode.Transit,
                    RouteFixtures.hb,
                    RouteStatus.TransitFound(plan),
                ),
            onMode = {},
            onStep = {},
            onClose = {},
            onSwap = {},
            onRetry = {},
            onOpenSettings = {},
            onOpenMapData = {},
            onReportMapError = {},
            transitNow = now,
        )
    }

    @Test
    fun listHalfPhoneLight() = capture("transit-plan", Device.Phone, dark = false) { RouteScreen(transitUi(), SheetStop.Half) }

    @Test
    fun listHalfPhoneDark() = capture("transit-plan", Device.Phone, dark = true) { RouteScreen(transitUi(), SheetStop.Half) }

    @Test
    fun listLargeFontPhoneLight() =
        capture("transit-plan", Device.Phone, dark = false, largeFont = true) { RouteScreen(transitUi(), SheetStop.Half) }

    @Test
    fun pagerLowestPhoneLight() = capture("transit-pager", Device.Phone, dark = false) { RouteScreen(transitUi(), SheetStop.Lowest) }

    @Test
    fun pagerLowestPhoneDark() = capture("transit-pager", Device.Phone, dark = true) { RouteScreen(transitUi(), SheetStop.Lowest) }

    @Test
    fun tabletLight() = capture("transit-plan", Device.Tablet, dark = false) { RouteScreen(transitUi()) }

    @Test
    fun tabletDark() = capture("transit-plan", Device.Tablet, dark = true) { RouteScreen(transitUi()) }
}
