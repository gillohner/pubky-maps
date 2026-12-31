package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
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
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.NoRouteReason
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitOccupancy
import to.pubky.maps.routing.TransitPlan
import to.pubky.maps.routing.TransitProgress
import to.pubky.maps.routing.TransitRunState
import to.pubky.maps.routing.TransitStepKind
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TransitTripRun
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
        SplitPhone(280, 640),

        // A split screen as tall as the whole trip page at 200 %, so its timeline is in the picture.
        TallSplitPhone(280, 1500),
        Tablet(1280, 800),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        rtl: Boolean = false,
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
            CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                ScreenshotTheme { content() }
            }
        }
    }

    private val now = Instant.parse("2026-12-25T20:00:00Z")
    private val luzern = GeoPoint(47.0502, 8.3093)
    private val zurich = GeoPoint(47.3769, 8.5417)

    private fun transitUi(
        tripPageOpen: Boolean = false,
        disrupted: Boolean = false,
        fullRun: Boolean = false,
    ): DirectionsUi {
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
        val zug = GeoPoint(47.1744, 8.5155)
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
                        time =
                            if (disrupted) {
                                Instant.parse("2026-12-25T20:58:00Z")
                            } else {
                                Instant.parse("2026-12-25T20:51:00Z")
                            },
                        scheduledTime = Instant.parse("2026-12-25T20:51:00Z"),
                        delayMinutes = if (disrupted) 7 else null,
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 2460,
                distanceMeters = null,
                points = listOf(luzern, zurich),
                intermediateStops =
                    listOf(
                        TransitStopPoint(
                            "Zug",
                            zug,
                            track = "5",
                            time = Instant.parse("2026-12-25T20:30:00Z"),
                            scheduledTime = Instant.parse("2026-12-25T20:29:00Z"),
                            arrivalTime = Instant.parse("2026-12-25T20:28:00Z"),
                            scheduledArrivalTime = Instant.parse("2026-12-25T20:28:00Z"),
                            delayMinutes = 1,
                            timeZoneId = "Europe/Zurich",
                        ),
                    ),
                realTime = true,
                cancelled = false,
                tripId = "trip-ir70",
                tripShortName = "2640",
            )
        val transferWalk =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Zürich HB", zurich, timeZoneId = "Europe/Zurich"),
                to = TransitStopPoint("Zürich, Bahnhofquai/HB", zurich, timeZoneId = "Europe/Zurich"),
                durationSeconds = 180,
                distanceMeters = 190.0,
                points = listOf(zurich, zurich),
                intermediateStops = emptyList(),
                realTime = false,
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
                        "Zürich, Bahnhofquai/HB",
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
                tripId = "trip-tram4",
            )
        val ir75 =
            ir70.copy(
                routeShortName = "IR75",
                intermediateStops = emptyList(),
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
                        delayMinutes = null,
                        time = Instant.parse("2026-12-25T21:25:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T21:25:00Z"),
                    ),
                durationSeconds = 3000,
            )
        val fullLeg =
            ir70.copy(
                intermediateStops =
                    listOf(
                        TransitStopPoint(
                            "Zug",
                            zug,
                            track = "5",
                            time = Instant.parse("2026-12-25T20:30:00Z"),
                            timeZoneId = "Europe/Zurich",
                        ),
                        TransitStopPoint(
                            "Zürich HB",
                            zurich,
                            track = "4",
                            time = Instant.parse("2026-12-25T20:51:00Z"),
                            timeZoneId = "Europe/Zurich",
                        ),
                        TransitStopPoint(
                            "Pfäffikon SZ",
                            zug,
                            track = "3",
                            time = Instant.parse("2026-12-25T21:18:00Z"),
                            timeZoneId = "Europe/Zurich",
                        ),
                    ),
                to =
                    TransitStopPoint(
                        "Sargans",
                        zurich,
                        track = "2",
                        time = Instant.parse("2026-12-25T21:49:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
            )
        val plan =
            TransitPlan(
                itineraries =
                    listOf(
                        TransitItinerary(
                            id = "t1",
                            startTime = Instant.parse("2026-12-25T20:05:00Z"),
                            endTime = Instant.parse("2026-12-25T21:03:00Z"),
                            durationSeconds = 3540,
                            transfers = 1,
                            legs = listOf(walk, ir70, transferWalk, tram4),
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
        val runState =
            if (fullRun) {
                TransitRunState.Found(
                    leg = ir70,
                    tripId = "trip-ir70",
                    run =
                        TransitTripRun(
                            tripId = "trip-ir70",
                            itinerary =
                                TransitItinerary(
                                    id = "run-ir70",
                                    startTime = Instant.parse("2026-12-25T20:09:00Z"),
                                    endTime = Instant.parse("2026-12-25T21:49:00Z"),
                                    durationSeconds = 6000,
                                    transfers = 0,
                                    legs = listOf(fullLeg),
                                ),
                            server = "https://api.transitous.org",
                        ),
                )
            } else {
                null
            }
        return DirectionsUi(
            directions =
                Directions(
                    RouteFixtures.place.uri,
                    RouteFixtures.kunsthaus,
                    TravelMode.Transit,
                    RouteFixtures.hb,
                    RouteStatus.TransitFound(plan, tripPageOpen = tripPageOpen, tripRun = runState),
                ),
            onMode = {},
            onStep = {},
            onClose = {},
            onSwap = {},
            onRetry = {},
            onOpenSettings = {},
            onStart = {},
            onOpenMapData = {},
            onReportMapError = {},
            transitNow = now,
        )
    }

    private fun followUi(
        kind: TransitStepKind = TransitStepKind.Ride,
        following: Boolean = true,
    ): GuidanceUi {
        val base = transitUi(tripPageOpen = true, disrupted = kind == TransitStepKind.Disrupted)
        val found = base.directions.status as RouteStatus.TransitFound
        val trip = found.selectedTrip!!
        val ir70 = trip.transitLegs.first()
        val tram4 = trip.transitLegs.last()
        val zug = ir70.intermediateStops.first()
        val progress =
            when (kind) {
                TransitStepKind.GetOffNextStop -> {
                    TransitProgress(
                        legIndex = 1,
                        kind = TransitStepKind.GetOffNextStop,
                        leg = ir70,
                        nextTransitLeg = tram4,
                        nextStop = ir70.to,
                        stopsRemaining = 1,
                        metersToTarget = 650.0,
                        secondsLeft = 840.0,
                        expectedArrival = trip.endTime,
                        expectedDelayMinutes = 1,
                        missedOrCancelled = false,
                    )
                }

                TransitStepKind.Disrupted -> {
                    TransitProgress(
                        legIndex = 1,
                        kind = TransitStepKind.Disrupted,
                        leg = ir70,
                        nextTransitLeg = tram4,
                        nextStop = ir70.to,
                        stopsRemaining = 1,
                        metersToTarget = null,
                        secondsLeft = 840.0,
                        expectedArrival = trip.endTime,
                        expectedDelayMinutes = 7,
                        missedOrCancelled = true,
                        disruptionReason = "IR70 arrives 21:58, Tram 4 leaves 21:56",
                    )
                }

                else -> {
                    TransitProgress(
                        legIndex = 1,
                        kind = TransitStepKind.Ride,
                        leg = ir70,
                        nextTransitLeg = tram4,
                        nextStop = zug,
                        stopsRemaining = 2,
                        metersToTarget = 5_200.0,
                        secondsLeft = 2_460.0,
                        expectedArrival = trip.endTime,
                        expectedDelayMinutes = 1,
                        missedOrCancelled = false,
                    )
                }
            }
        return GuidanceUi(
            directions = base.directions.copy(guiding = true, transitProgress = progress),
            placeName = "Kunsthaus Zürich",
            arrival = "22:03",
            following = following,
            onRecenter = {},
            onRouteAgain = {},
            onEnd = {},
            voice = true,
            now = now,
        )
    }

    @Composable
    private fun Following(ui: GuidanceUi) {
        PlaceholderMap(guidance = ui)
    }

    @Test
    fun listHalfPhoneLight() = capture("transit-plan", Device.Phone, dark = false) { RouteScreen(transitUi(), SheetStop.Half) }

    @Test
    fun listHalfPhoneDark() = capture("transit-plan", Device.Phone, dark = true) { RouteScreen(transitUi(), SheetStop.Half) }

    @Test
    fun listLargeFontPhoneLight() =
        capture("transit-plan", Device.Phone, dark = false, largeFont = true) { RouteScreen(transitUi(), SheetStop.Half) }

    @Test
    fun listLargeFontRtlPhoneLight() =
        capture("transit-plan-rtl", Device.Phone, dark = false, largeFont = true, rtl = true) {
            RouteScreen(transitUi(), SheetStop.Half)
        }

    @Test
    fun pagerLowestPhoneLight() = capture("transit-pager", Device.Phone, dark = false) { RouteScreen(transitUi(), SheetStop.Lowest) }

    @Test
    fun pagerLowestPhoneDark() = capture("transit-pager", Device.Phone, dark = true) { RouteScreen(transitUi(), SheetStop.Lowest) }

    @Test
    fun pagerLowestLargeFontPhoneLight() =
        capture("transit-pager", Device.Phone, dark = false, largeFont = true) { RouteScreen(transitUi(), SheetStop.Lowest) }

    @Test
    fun tabletLight() = capture("transit-plan", Device.Tablet, dark = false) { RouteScreen(transitUi()) }

    @Test
    fun tabletDark() = capture("transit-plan", Device.Tablet, dark = true) { RouteScreen(transitUi()) }

    @Test
    fun tripDetailPhoneLight() =
        capture("transit-trip", Device.Phone, dark = false) { RouteScreen(transitUi(tripPageOpen = true), SheetStop.Full) }

    @Test
    fun tripDetailPhoneDark() =
        capture("transit-trip", Device.Phone, dark = true) { RouteScreen(transitUi(tripPageOpen = true), SheetStop.Full) }

    @Test
    fun tripDetailLargeFontPhoneLight() =
        capture("transit-trip", Device.Phone, dark = false, largeFont = true) {
            RouteScreen(transitUi(tripPageOpen = true), SheetStop.Full)
        }

    // At 200 % on a 280 dp split screen the times go above the stops and walks.
    @Test
    fun tripDetailLargeFontSplitPhoneLight() =
        capture("transit-trip", Device.TallSplitPhone, dark = false, largeFont = true) {
            RouteScreen(transitUi(tripPageOpen = true), SheetStop.Full)
        }

    @Test
    fun tripDetailLargeFontSplitPhoneDark() =
        capture("transit-trip", Device.TallSplitPhone, dark = true, largeFont = true) {
            RouteScreen(transitUi(tripPageOpen = true), SheetStop.Full)
        }

    @Test
    fun tripDetailRtlPhoneLight() =
        capture("transit-trip-rtl", Device.Phone, dark = false, rtl = true) {
            RouteScreen(transitUi(tripPageOpen = true), SheetStop.Full)
        }

    @Test
    fun tripDisruptedPhoneLight() =
        capture("transit-trip-disrupted", Device.Phone, dark = false) {
            RouteScreen(transitUi(tripPageOpen = true, disrupted = true), SheetStop.Full)
        }

    private fun tightUi(): DirectionsUi {
        val bus =
            TransitLeg(
                mode = TransitLegMode.Bus,
                routeShortName = "1",
                routeLongName = null,
                routeColorHex = "6a1b9a",
                routeTextColorHex = "ffffff",
                headsign = "Luzern",
                agencyName = "vbl",
                from =
                    TransitStopPoint(
                        "Kriens",
                        luzern,
                        track = "C",
                        time = Instant.parse("2026-12-25T20:50:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T20:50:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        time = Instant.parse("2026-12-25T21:02:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T21:02:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T21:02:00Z"),
                        scheduledArrivalTime = Instant.parse("2026-12-25T21:02:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 720,
                distanceMeters = null,
                points = listOf(luzern, luzern),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
                tripId = "trip-bus1",
            )
        val walk =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Luzern", luzern, timeZoneId = "Europe/Zurich"),
                to = TransitStopPoint("Luzern Bahnhof", luzern, timeZoneId = "Europe/Zurich"),
                durationSeconds = 240,
                distanceMeters = 326.0,
                points = listOf(luzern, luzern),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val train =
            TransitLeg(
                mode = TransitLegMode.Rail,
                routeShortName = "S3",
                routeLongName = null,
                routeColorHex = "1565c0",
                routeTextColorHex = "ffffff",
                headsign = "Brunnen",
                agencyName = "SBB",
                from =
                    TransitStopPoint(
                        "Luzern Bahnhof",
                        luzern,
                        track = "11",
                        time = Instant.parse("2026-12-25T21:06:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T21:06:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Merlischachen",
                        zurich,
                        time = Instant.parse("2026-12-25T21:20:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T21:20:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T21:20:00Z"),
                        scheduledArrivalTime = Instant.parse("2026-12-25T21:20:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 840,
                distanceMeters = null,
                points = listOf(luzern, zurich),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
                tripId = "trip-s3",
                occupancy = TransitOccupancy(firstClass = 1, secondClass = 2),
            )
        val tightTrip =
            TransitItinerary(
                id = "tight",
                startTime = Instant.parse("2026-12-25T20:50:00Z"),
                endTime = Instant.parse("2026-12-25T21:20:00Z"),
                durationSeconds = 1800,
                transfers = 1,
                legs = listOf(bus, walk, train),
                occupancy = TransitOccupancy(firstClass = 1, secondClass = 2),
            )
        val saferTrip =
            tightTrip.copy(
                id = "safer",
                startTime = Instant.parse("2026-12-25T21:10:00Z"),
                endTime = Instant.parse("2026-12-25T21:40:00Z"),
                legs =
                    listOf(
                        bus.copy(
                            from =
                                bus.from.copy(
                                    time = Instant.parse("2026-12-25T21:10:00Z"),
                                    scheduledTime = Instant.parse("2026-12-25T21:10:00Z"),
                                ),
                            to =
                                bus.to.copy(
                                    arrivalTime = Instant.parse("2026-12-25T21:20:00Z"),
                                    scheduledArrivalTime = Instant.parse("2026-12-25T21:20:00Z"),
                                ),
                        ),
                        walk,
                        train.copy(
                            from =
                                train.from.copy(
                                    time = Instant.parse("2026-12-25T21:26:00Z"),
                                    scheduledTime = Instant.parse("2026-12-25T21:26:00Z"),
                                ),
                        ),
                    ),
            )
        val plan = TransitPlan(listOf(tightTrip, saferTrip), server = "https://api.transitous.org")
        return transitUi(tripPageOpen = true).let {
            it.copy(
                directions =
                    it.directions.copy(
                        status = RouteStatus.TransitFound(plan, selectedIndex = 0, tripPageOpen = true),
                    ),
            )
        }
    }

    @Test
    fun tripTightPhoneLight() =
        capture("transit-trip-tight", Device.Phone, dark = false) {
            RouteScreen(tightUi(), SheetStop.Full)
        }

    @Test
    fun tripTightPhoneDark() =
        capture("transit-trip-tight", Device.Phone, dark = true) {
            RouteScreen(tightUi(), SheetStop.Full)
        }

    @Test
    fun tripDetailTabletLight() = capture("transit-trip", Device.Tablet, dark = false) { RouteScreen(transitUi(tripPageOpen = true)) }

    @Test
    fun tripDetailTabletDark() = capture("transit-trip", Device.Tablet, dark = true) { RouteScreen(transitUi(tripPageOpen = true)) }

    @Test
    fun tripRunPhoneLight() =
        capture("transit-run", Device.Phone, dark = false) { RouteScreen(transitUi(tripPageOpen = true, fullRun = true), SheetStop.Full) }

    @Test
    fun tripRunPhoneDark() =
        capture("transit-run", Device.Phone, dark = true) { RouteScreen(transitUi(tripPageOpen = true, fullRun = true), SheetStop.Full) }

    @Test
    fun tripRunLargeFontPhoneLight() =
        capture("transit-run", Device.Phone, dark = false, largeFont = true) {
            val base = transitUi(tripPageOpen = true, fullRun = true)
            val found = base.directions.status as RouteStatus.TransitFound
            val runFound = found.tripRun as TransitRunState.Found
            val longHeadsign = "Zürich Flughafen, Bahnhof"
            val longLeg = runFound.leg.copy(headsign = longHeadsign, routeLongName = "Train 2640")
            base
                .copy(
                    directions =
                        base.directions.copy(
                            status =
                                found.copy(
                                    tripRun =
                                        runFound.copy(
                                            leg = longLeg,
                                            run = runFound.run.copy(itinerary = runFound.run.itinerary.copy(legs = listOf(longLeg))),
                                        ),
                                ),
                        ),
                ).let { RouteScreen(it, SheetStop.Full) }
        }

    private fun interRegioRunUi(): DirectionsUi {
        val base = transitUi(tripPageOpen = true, fullRun = true)
        val found = base.directions.status as RouteStatus.TransitFound
        val runFound = found.tripRun as TransitRunState.Found
        val longHeadsign = "Zürich Flughafen, Bahnhof"
        val longLeg = runFound.leg.copy(routeShortName = "IR 70", routeLongName = "InterRegio 70", headsign = longHeadsign)
        return base.copy(
            directions =
                base.directions.copy(
                    status =
                        found.copy(
                            tripRun =
                                runFound.copy(
                                    leg = longLeg,
                                    run = runFound.run.copy(itinerary = runFound.run.itinerary.copy(legs = listOf(longLeg))),
                                ),
                        ),
                ),
        )
    }

    @Test
    fun tripRunLargeFontSplitPhoneLight() =
        capture("transit-run", Device.SplitPhone, dark = false, largeFont = true) { RouteScreen(interRegioRunUi(), SheetStop.Full) }

    // At 200 % on a 280 dp split screen the run's times go above its stops, as on the trip page.
    @Test
    fun tripRunLargeFontTallSplitPhoneLight() =
        capture("transit-run", Device.TallSplitPhone, dark = false, largeFont = true) { RouteScreen(interRegioRunUi(), SheetStop.Full) }

    @Test
    fun tripRunLargeFontTallSplitPhoneDark() =
        capture("transit-run", Device.TallSplitPhone, dark = true, largeFont = true) { RouteScreen(interRegioRunUi(), SheetStop.Full) }

    @Test
    fun tripPlanNarrowSplitPhoneLight() =
        capture("transit-plan", Device.SplitPhone, dark = false) {
            val base = transitUi()
            val found = base.directions.status as RouteStatus.TransitFound
            val baseLeg =
                found.plan.itineraries
                    .first()
                    .transitLegs
                    .first()
            val arrInstant = Instant.parse("2026-12-25T21:34:00Z")
            val delayedLeg =
                baseLeg.copy(
                    from = baseLeg.from.copy(delayMinutes = 12),
                    to = baseLeg.to.copy(time = arrInstant, scheduledTime = arrInstant, delayMinutes = 15),
                )
            val longTrip =
                TransitItinerary(
                    id = "trip-long",
                    startTime = Instant.parse("2026-12-25T20:09:00Z"),
                    endTime = arrInstant,
                    durationSeconds = 5100,
                    transfers = 2,
                    legs = listOf(delayedLeg),
                )
            base
                .copy(
                    directions =
                        base.directions.copy(
                            status = found.copy(plan = found.plan.copy(itineraries = listOf(longTrip))),
                        ),
                ).let { RouteScreen(it, SheetStop.Full) }
        }

    @Test
    fun followRidePhoneLight() = capture("transit-follow", Device.Phone, dark = false) { Following(followUi()) }

    @Test
    fun followRidePhoneDark() = capture("transit-follow", Device.Phone, dark = true) { Following(followUi()) }

    @Test
    fun followRideTabletLight() = capture("transit-follow", Device.Tablet, dark = false) { Following(followUi()) }

    @Test
    fun followRideTabletDark() = capture("transit-follow", Device.Tablet, dark = true) { Following(followUi()) }

    @Test
    fun followRideLargeFontPhoneLight() =
        capture("transit-follow", Device.Phone, dark = false, largeFont = true) { Following(followUi(following = false)) }

    @Test
    fun followRideLargeFontPhoneDark() =
        capture("transit-follow", Device.Phone, dark = true, largeFont = true) { Following(followUi(following = false)) }

    @Test
    fun followGetOffPhoneLight() =
        capture("transit-follow-get-off", Device.Phone, dark = false) { Following(followUi(TransitStepKind.GetOffNextStop)) }

    @Test
    fun followGetOffPhoneDark() =
        capture("transit-follow-get-off", Device.Phone, dark = true) { Following(followUi(TransitStepKind.GetOffNextStop)) }

    @Test
    fun followMissedPhoneLight() =
        capture("transit-follow-missed", Device.Phone, dark = false) { Following(followUi(TransitStepKind.Disrupted)) }

    @Test
    fun followMissedPhoneDark() =
        capture("transit-follow-missed", Device.Phone, dark = true) { Following(followUi(TransitStepKind.Disrupted)) }

    private fun noticeUi(
        status: RouteStatus = RouteStatus.NoRoute(NoRouteReason.NoTransitTrips),
        offlineMode: Boolean = false,
    ): DirectionsUi =
        DirectionsUi(
            directions =
                Directions(
                    RouteFixtures.place.uri,
                    RouteFixtures.kunsthaus,
                    TravelMode.Transit,
                    RouteFixtures.hb,
                    status,
                ),
            onMode = {},
            onStep = {},
            onClose = {},
            onSwap = {},
            onRetry = {},
            onOpenSettings = {},
            onOpenMapData = {},
            onReportMapError = {},
            offlineMode = offlineMode,
            transitNow = now,
        )

    @Test
    fun noticeNoTripsPhoneLight() = capture("transit-notice", Device.Phone, dark = false) { RouteScreen(noticeUi(), SheetStop.Lowest) }

    @Test
    fun noticeNoTripsPhoneDark() = capture("transit-notice", Device.Phone, dark = true) { RouteScreen(noticeUi(), SheetStop.Lowest) }

    @Test
    fun noticeNoTripsLargeFontPhoneLight() =
        capture("transit-notice", Device.Phone, dark = false, largeFont = true) { RouteScreen(noticeUi(), SheetStop.Lowest) }

    @Test
    fun noticeNoTripsTabletLight() = capture("transit-notice", Device.Tablet, dark = false) { RouteScreen(noticeUi()) }

    @Test
    fun noticeNoTripsTabletDark() = capture("transit-notice", Device.Tablet, dark = true) { RouteScreen(noticeUi()) }
}
