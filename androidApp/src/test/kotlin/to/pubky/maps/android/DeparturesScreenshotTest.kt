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
import to.pubky.maps.place.Departure
import to.pubky.maps.place.DeparturesState
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.SheetStop
import to.pubky.maps.place.StopBoard
import to.pubky.maps.place.TransitStop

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
                Departure("S2", "Ziegelbrücke", now + 60, platform = "32"),
                Departure("S7", "Winterthur", now + 180, delay = 3, platform = "41/42"),
                Departure("S14", "Affoltern am Albis", now + 180, platform = "31"),
                Departure("IR 36", "Zürich Flughafen", now + 420, delay = 0, platform = "33"),
                Departure("IR 35", "Bern", now + 480, platform = "16"),
                Departure("S5", "Pfäffikon SZ", now + 540, platform = "43/44"),
            ),
        )

    private val tramPoint = GeoPoint(47.37717, 8.53951)
    private val tram = stopPage("Bahnhofplatz/HB", "Tram stop", tramPoint)
    private val tramBoard =
        StopBoard(
            "Zürich, Bahnhofplatz/HB",
            listOf(
                Departure("Tram 3", "Zürich, Klusplatz", now + 30),
                Departure("Bus 31", "Zürich, Kienastenwies", now + 240),
                Departure("Tram 14", "Zürich, Triemli", now + 300, delay = 1),
                Departure("Tram 6", "Zürich, Zoo", now + 360),
                Departure("Tram 3", "Zürich, Albisrieden", now + 480),
                Departure("Bus 31", "Zürich, Hermetschloo", now + 540),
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
}
