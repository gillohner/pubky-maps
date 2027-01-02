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
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.Departure
import to.pubky.maps.place.DepartureRunState
import to.pubky.maps.place.DepartureRunUi
import to.pubky.maps.place.DepartureTapKey
import to.pubky.maps.place.DeparturesState
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.StopBoard
import to.pubky.maps.place.TransitStop
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.ui.SheetStop
import kotlin.time.Instant

/**
 * Screenshots of a public transport stop's page with its next departures (the page's clock is
 * 12:00 UTC, as [PlaceScreenshotTest]'s): Zürich HB tapped on the map, S-Bahn and IR trains with their
 * platforms, one late, on a phone at the sheet's half stop and at a 200 % font, on a tablet, light and
 * dark; the tram stop Bahnhofplatz/HB, which the timetable names with its town, and the same page
 * while its departures are asked.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class DeparturesScreenshotTest {
    private val pages = PlaceScreenshotTest()

    /** 2026-11-25 12:00 UTC, the screenshot pages' clock. */
    private val now = 1_795_608_000L

    private fun stopPage(
        name: String,
        category: String,
        point: GeoPoint,
    ) = PlacePageState(
        place =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/3",
                name = name,
                point = point,
                osm = null,
                source = PlaceSource.Map,
                category = category,
                locality = "Altstadt, Zürich",
            ),
        loading = emptySet(),
    )

    private val hbPoint = GeoPoint(47.37818, 8.54021)
    private val hb = stopPage("Zürich HB", "Station", hbPoint)
    private val hbBoard =
        StopBoard(
            "Zürich HB",
            listOf(
                Departure("S2", "Ziegelbrücke", now + 60, platform = "32", mode = TransitLegMode.Rail),
                Departure("S7", "Winterthur", now + 180, delay = 3, platform = "41/42", mode = TransitLegMode.Rail),
                Departure("S14", "Affoltern am Albis", now + 180, platform = "31", mode = TransitLegMode.Rail),
                Departure("IR 36", "Zürich Flughafen", now + 420, delay = 0, platform = "33", mode = TransitLegMode.Rail),
                Departure("IR 35", "Bern", now + 480, platform = "16", mode = TransitLegMode.Rail),
                Departure("S5", "Pfäffikon SZ", now + 540, platform = "43/44", mode = TransitLegMode.Rail),
            ),
        )

    private val tramPoint = GeoPoint(47.37717, 8.53951)
    private val tram = stopPage("Bahnhofplatz/HB", "Tram stop", tramPoint)
    private val tramBoard =
        StopBoard(
            "Zürich, Bahnhofplatz/HB",
            listOf(
                Departure("Tram 3", "Zürich, Klusplatz", now + 30, mode = TransitLegMode.Tram),
                Departure("Bus 31", "Zürich, Kienastenwies", now + 240, mode = TransitLegMode.Bus),
                Departure("Tram 14", "Zürich, Triemli", now + 300, delay = 1, mode = TransitLegMode.Tram),
                Departure("Tram 6", "Zürich, Zoo", now + 360, mode = TransitLegMode.Tram),
                Departure("Tram 3", "Zürich, Albisrieden", now + 480, mode = TransitLegMode.Tram),
                Departure("Bus 31", "Zürich, Hermetschloo", now + 540, mode = TransitLegMode.Bus),
            ),
        )

    private fun actions(departures: DeparturesState) =
        PlacePageActions(
            onClose = {},
            onShare = {},
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            onDirections = {},
            onReportProblem = {},
            departures = departures,
        )

    private val hbActions = actions(DeparturesState(TransitStop("Zürich HB", hbPoint), hbBoard, loading = false))

    private fun capture(
        name: String,
        widthDp: Int,
        heightDp: Int,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        captureRoboImage(
            filePath = "screenshots/$name-${if (dark) "dark" else "light"}.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = widthDp, heightDp = heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme { content() }
        }
    }

    @Test
    fun phoneLight() = capture("place-departures-phone", 412, 915, dark = false) { pages.Page(hb, SheetStop.Half, hbActions) }

    @Test
    fun phoneDark() = capture("place-departures-phone", 412, 915, dark = true) { pages.Page(hb, SheetStop.Half, hbActions) }

    @Test
    fun tabletLight() = capture("place-departures-tablet", 1280, 800, dark = false) { pages.Page(hb, SheetStop.Full, hbActions) }

    @Test
    fun tabletDark() = capture("place-departures-tablet", 1280, 800, dark = true) { pages.Page(hb, SheetStop.Full, hbActions) }

    @Test
    fun largeFontPhoneLight() =
        capture("place-departures-large-font-phone", 412, 915, dark = false, largeFont = true) { pages.Page(hb, SheetStop.Full, hbActions) }

    @Test
    fun largeFontSplitPhoneLight() =
        capture("place-departures-large-font-splitphone", 280, 640, dark = false, largeFont = true) {
            pages.Page(hb, SheetStop.Full, hbActions)
        }

    @Test
    fun largeFontSplitPhoneDark() =
        capture("place-departures-large-font-splitphone", 280, 640, dark = true, largeFont = true) {
            pages.Page(hb, SheetStop.Full, hbActions)
        }

    @Test
    fun tramStopPhoneLight() =
        capture("place-departures-tram-stop-phone", 412, 915, dark = false) {
            pages.Page(
                tram,
                SheetStop.Full,
                actions(DeparturesState(TransitStop("Bahnhofplatz/HB", tramPoint), tramBoard, loading = false)),
            )
        }

    @Test
    fun tramStopAskedPhoneDark() =
        capture("place-departures-asked-phone", 412, 915, dark = true) {
            pages.Page(tram, SheetStop.Half, actions(DeparturesState(TransitStop("Bahnhofplatz/HB", tramPoint))))
        }

    private val berlinPoint = GeoPoint(52.5255, 13.3695)
    private val berlin =
        stopPage("Berlin Hauptbahnhof", "Station", berlinPoint).let {
            it.copy(place = it.place.copy(locality = "Moabit, Berlin"))
        }
    private val berlinBoard =
        StopBoard(
            stop = "Berlin Hbf",
            departures =
                listOf(
                    Departure("M10", "U Turmstr.", now + 60, delay = 2, platform = "Pos. 4", live = true, mode = TransitLegMode.Tram),
                    Departure(
                        "U5",
                        "U Tierpark (Berlin)",
                        now + 180,
                        delay = 0,
                        platform = "2 (U5)",
                        live = true,
                        mode = TransitLegMode.Subway,
                    ),
                    Departure(
                        "RE9 (4842)",
                        "Angermünde, Bahnhof",
                        now + 240,
                        platform = "7",
                        live = true,
                        mode = TransitLegMode.RegionalRail,
                    ),
                    Departure("M8", "Moabit, Lüneburger Str.", now + 300, live = false, mode = TransitLegMode.Tram),
                    Departure(
                        "S5",
                        "S Westkreuz (Berlin)",
                        now + 420,
                        delay = 0,
                        platform = "16",
                        live = true,
                        mode = TransitLegMode.RegionalRail,
                    ),
                ),
            timeZoneId = "Europe/Berlin",
            credit = ServerDefaults.transitous,
        )
    private val berlinActions = actions(DeparturesState(TransitStop("Berlin Hauptbahnhof", berlinPoint), berlinBoard, loading = false))

    @Test
    fun internationalPhoneLight() =
        capture("place-departures-berlin-phone", 412, 915, dark = false) {
            pages.Page(berlin, SheetStop.Full, berlinActions)
        }

    @Test
    fun internationalPhoneDark() =
        capture("place-departures-berlin-phone", 412, 915, dark = true) {
            pages.Page(berlin, SheetStop.Full, berlinActions)
        }

    @Test
    fun internationalTabletLight() =
        capture("place-departures-berlin-tablet", 1280, 800, dark = false) {
            pages.Page(berlin, SheetStop.Full, berlinActions)
        }

    @Test
    fun internationalTabletDark() =
        capture("place-departures-berlin-tablet", 1280, 800, dark = true) {
            pages.Page(berlin, SheetStop.Full, berlinActions)
        }

    @Test
    fun internationalLargeFontPhoneLight() =
        capture("place-departures-berlin-large-font-phone", 412, 915, dark = false, largeFont = true) {
            pages.Page(berlin, SheetStop.Full, berlinActions)
        }

    @Test
    fun internationalLargeFontPhoneDark() =
        capture("place-departures-berlin-large-font-phone", 412, 915, dark = true, largeFont = true) {
            pages.Page(berlin, SheetStop.Full, berlinActions)
        }

    private fun departureRunActions(cancelled: Boolean = false): PlacePageActions {
        val stops =
            listOf(
                TransitStopPoint(
                    "Osdorp",
                    GeoPoint(52.356, 4.789),
                    time = Instant.fromEpochSeconds(now - 600),
                    scheduledTime =
                        Instant.fromEpochSeconds(now - 600),
                ),
                TransitStopPoint(
                    "Amsterdam, Dam",
                    GeoPoint(52.3731, 4.8926),
                    time = Instant.fromEpochSeconds(now + 60),
                    scheduledTime =
                        Instant.fromEpochSeconds(now + 60),
                    track = "A",
                ),
                TransitStopPoint(
                    "Nieuwezijds Kolk",
                    GeoPoint(52.376, 4.894),
                    time = Instant.fromEpochSeconds(now + 180),
                    scheduledTime =
                        Instant.fromEpochSeconds(now + 180),
                ),
                TransitStopPoint(
                    "Centraal Station",
                    GeoPoint(52.3791, 4.9003),
                    arrivalTime = Instant.fromEpochSeconds(now + 420),
                    scheduledArrivalTime =
                        Instant.fromEpochSeconds(now + 420),
                    cancelled = cancelled,
                ),
            )
        val dep = Departure("17", "Centraal Station", now + 60, mode = TransitLegMode.Tram, tripId = "nl-17")
        val leg =
            TransitLeg(
                mode = TransitLegMode.Tram,
                routeShortName = "17",
                routeLongName = "Tram 17",
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = "Centraal Station",
                agencyName = "GVB",
                from = stops.first(),
                to = stops.last(),
                durationSeconds = 1020L,
                distanceMeters = null,
                points = stops.mapNotNull { it.point },
                intermediateStops = stops.subList(1, stops.lastIndex),
                realTime = true,
                cancelled = cancelled,
                tripId = "nl-17",
            )
        val board = StopBoard("Amsterdam, Dam", listOf(dep), timeZoneId = "Europe/Amsterdam", credit = ServerDefaults.transitous)
        val runState =
            DepartureRunState(
                hostStop = TransitStop("Dam", GeoPoint(52.3731, 4.8926)),
                hostBoard = board,
                departure = dep,
                key = DepartureTapKey.of(dep),
                itinerary =
                    TransitItinerary(
                        "nl-17",
                        stops.first().plannedTime!!,
                        stops.last().plannedArrivalTime!!,
                        1020L,
                        0,
                        listOf(leg),
                    ),
                leg = leg,
                boardStopIndex = 1,
                hasShape = true,
                tripId = "nl-17",
                server = "https://api.transitous.org",
            )
        return actions(DeparturesState(runState.hostStop, board, loading = false)).copy(
            departureRun = DepartureRunUi(run = runState, onBack = {}, onFocusStop = {}, onOpenStopPlace = { _, _ -> }, onOpenLink = {}),
        )
    }

    private val damPlace =
        stopPage("Dam", "Tram stop", GeoPoint(52.3731, 4.8926)).let {
            it.copy(place = it.place.copy(locality = "Centrum, Amsterdam"))
        }

    @Test
    fun departureRunPhoneLight() =
        capture("place-departure-run-phone", 412, 915, dark = false) {
            pages.Page(damPlace, SheetStop.Half, departureRunActions())
        }

    @Test
    fun departureRunPhoneDark() =
        capture("place-departure-run-phone", 412, 915, dark = true) {
            pages.Page(damPlace, SheetStop.Half, departureRunActions())
        }

    @Test
    fun departureRunTabletLight() =
        capture("place-departure-run-tablet", 1280, 800, dark = false) {
            pages.Page(damPlace, SheetStop.Full, departureRunActions())
        }

    @Test
    fun departureRunTabletDark() =
        capture("place-departure-run-tablet", 1280, 800, dark = true) {
            pages.Page(damPlace, SheetStop.Full, departureRunActions())
        }

    @Test
    fun departureRunLargeFontPhoneLight() =
        capture("place-departure-run-large-font-phone", 412, 915, dark = false, largeFont = true) {
            pages.Page(damPlace, SheetStop.Full, departureRunActions())
        }

    @Test
    fun departureRunLargeFontSplitPhoneLight() =
        capture("place-departure-run-large-font-splitphone", 280, 640, dark = false, largeFont = true) {
            pages.Page(damPlace, SheetStop.Full, departureRunActions())
        }

    @Test
    fun departureRunLargeFontSplitPhoneDark() =
        capture("place-departure-run-large-font-splitphone", 280, 640, dark = true, largeFont = true) {
            pages.Page(damPlace, SheetStop.Full, departureRunActions())
        }

    @Test
    fun departureRunCancelledPhoneLight() =
        capture("place-departure-run-cancelled-phone", 412, 915, dark = false) {
            pages.Page(damPlace, SheetStop.Half, departureRunActions(cancelled = true))
        }
}
