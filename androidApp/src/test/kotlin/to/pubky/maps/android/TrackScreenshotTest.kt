package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.datetime.TimeZone
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.tracks.Climb
import to.pubky.maps.tracks.ElevationProfile
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.Waypoint
import to.pubky.maps.ui.SheetStop
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Screenshots of the map with a track opened from a GPX file (phone 412x915 dp, tablet 1280x800 dp,
 * light and dark). The map is a flat placeholder: MapLibre cannot draw the track's line on the JVM.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class TrackScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private fun capture(
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        track: OpenTrack = uetliberg,
        name: String = "",
        mark: Double? = null,
        stop: SheetStop = SheetStop.Half,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = name + if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/map-track$variant-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme { Shown(track, mark, stop) }
        }
    }

    /**
     * A track's sheet (at [stop]) has Share and Directions to start; a file of waypoints only has no start
     * to route to. [mark]: a point marked on its elevation profile.
     */
    @Composable
    private fun Shown(
        track: OpenTrack,
        mark: Double? = null,
        stop: SheetStop = SheetStop.Half,
    ) = PlaceholderMap(track = trackSlot(track, stop = stop, mark = mark))

    /**
     * The climb from the station (408 m) along the Sihl, then steeply up through the forest to Uto
     * Kulm (869 m), with a dip at Ringlikon.
     */
    private val uetlibergProfile =
        ElevationProfile(
            heights =
                List(100) { i ->
                    when {
                        i < 20 -> 408.0 + i * 0.5
                        i < 55 -> 418.0 + (i - 20) * 9.0
                        i < 62 -> 733.0 - (i - 55) * 1.0
                        else -> 726.0 + (i - 62) * (143.0 / 37)
                    }
                },
            lowest = 408.0,
            highest = 869.0,
        )

    /** Zürich HB up to Uto Kulm, about 4 km, in two parts (a break in the recording), with its heights and times. */
    private val uetliberg =
        OpenTrack(
            track =
                Track(
                    name = "Uetliberg & Felsenegg",
                    lines =
                        listOf(
                            listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3700, 8.5200), GeoPoint(47.3600, 8.5000)),
                            listOf(GeoPoint(47.3550, 8.4950), GeoPoint(47.3497, 8.4914)),
                        ),
                    // From the station's 408 m up to Uto Kulm's 869 m.
                    climb = Climb(up = 468.0, down = 7.0),
                    profile = uetlibergProfile,
                    // As recorded, the break not counted.
                    duration = 1.hours + 35.minutes,
                    // A Sunday morning's start, 09:12 in Zürich.
                    started = Instant.parse("2026-11-29T08:12:00Z"),
                ),
            title = "Uetliberg & Felsenegg",
            openedAt = 1,
        )

    /** A file of waypoints only, as a friend sends the places of a trip; it has no name of its own. */
    private val viewpoints =
        OpenTrack(
            track =
                Track(
                    name = null,
                    lines = emptyList(),
                    waypoints =
                        listOf(
                            Waypoint("Uto Kulm", GeoPoint(47.3497, 8.4914)),
                            Waypoint("Felsenegg", GeoPoint(47.3121, 8.5020)),
                            Waypoint("Waid", GeoPoint(47.3946, 8.5195)),
                            Waypoint(null, GeoPoint(47.3700, 8.5500)),
                        ),
                ),
            title = "Aussichtspunkte",
            openedAt = 1,
        )

    @Test
    fun waypointsPhoneLight() = capture(Device.Phone, dark = false, track = viewpoints, name = "-waypoints")

    @Test
    fun waypointsPhoneDark() = capture(Device.Phone, dark = true, track = viewpoints, name = "-waypoints")

    @Test
    fun waypointsTabletLight() = capture(Device.Tablet, dark = false, track = viewpoints, name = "-waypoints")

    @Test
    fun waypointsTabletDark() = capture(Device.Tablet, dark = true, track = viewpoints, name = "-waypoints")

    @Test
    fun trackPhoneLight() = capture(Device.Phone, dark = false)

    @Test
    fun trackPhoneDark() = capture(Device.Phone, dark = true)

    @Test
    fun trackTabletLight() = capture(Device.Tablet, dark = false)

    @Test
    fun trackTabletDark() = capture(Device.Tablet, dark = true)

    @Test
    fun trackLargeFontPhoneLight() = capture(Device.Phone, dark = false, largeFont = true)

    // At the sheet's lowest stop: the name and the facts.
    @Test
    fun lowestPhoneLight() = capture(Device.Phone, dark = false, name = "-lowest", stop = SheetStop.Lowest)

    @Test
    fun lowestPhoneDark() = capture(Device.Phone, dark = true, name = "-lowest", stop = SheetStop.Lowest)

    /** The top of the forest climb marked on the profile, before the dip at Ringlikon. */
    @Test
    fun markedPhoneLight() = capture(Device.Phone, dark = false, name = "-marked", mark = 0.55)

    @Test
    fun markedPhoneDark() = capture(Device.Phone, dark = true, name = "-marked", mark = 0.55)

    @Test
    fun markedTabletLight() = capture(Device.Tablet, dark = false, name = "-marked", mark = 0.55)

    @Test
    fun markedTabletDark() = capture(Device.Tablet, dark = true, name = "-marked", mark = 0.55)
}
