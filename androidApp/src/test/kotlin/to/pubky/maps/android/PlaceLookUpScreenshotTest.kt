package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.AlsoOnLink
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.ui.SheetStop

/**
 * Screenshots of a hotel place page showing the "Look it up on" section (Search on Booking.com,
 * exact Tripadvisor link, Search on Google Maps) on phone (412x915 dp), tablet (1280x800 dp) and
 * large font (200 %) in light and dark mode.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class PlaceLookUpScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
        TallPhone(412, 1300),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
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
            ScreenshotTheme { Screen() }
        }
    }

    private val context =
        PlacePageContext(
            now = LocalDateTime(2026, 12, 26, 12, 0),
            nowMillis = 1_798_286_400_000L,
            timeZone = TimeZone.of("Europe/Zurich"),
            language = "en",
            distance = "240 m",
        )

    private val uri = "https://www.openstreetmap.org/node/501"

    private val page =
        PlacePageState(
            place =
                PlaceRef(
                    uri = uri,
                    name = "Hotel Schweizerhof",
                    point = GeoPoint(47.0544, 8.3106),
                    osm = OsmId(OsmType.Node, 501),
                    source = PlaceSource.Pinakes,
                    address = "Schweizerhofquai 3, 6002 Luzern",
                    category = "Hotel",
                ),
            card =
                PlaceCardInfo(
                    id = "hotel-1",
                    uri = uri,
                    name = "Hotel Schweizerhof",
                    type = "Hotel",
                    category = "tourism/hotel",
                    address = "Schweizerhofquai 3, 6002 Luzern",
                    lat = 47.0544,
                    lon = 8.3106,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = "© OpenStreetMap contributors (ODbL)",
                    alsoOn =
                        listOf(
                            AlsoOnLink("Tripadvisor", "https://www.tripadvisor.com/Hotel_Review-d199180", derived = true),
                            AlsoOnLink("Wikidata", "https://www.wikidata.org/wiki/Q684000", derived = true),
                        ),
                    refs = listOf(uri),
                    collections = 0,
                    facts =
                        mapOf(
                            "phone" to "+41 41 410 04 10",
                            "website" to "https://www.schweizerhof-luzern.ch",
                        ),
                ),
            loading = emptySet(),
        )

    private val actions =
        PlacePageActions(
            onClose = {},
            onDirections = {},
            onShare = {},
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
        )

    @Composable
    private fun Screen() {
        PlaceholderMap(
            placePage =
                PlacePageSlot(
                    full = true,
                    sheet = { frame ->
                        PlaceSheet(page, context, actions, SheetStop.Full, {}, frame)
                    },
                    panel = { modifier ->
                        PlacePanel(page, context, actions, modifier)
                    },
                ),
        )
    }

    @Test
    fun phoneLight() = capture("place-look-up", Device.Phone, dark = false)

    @Test
    fun phoneDark() = capture("place-look-up", Device.Phone, dark = true)

    @Test
    fun tabletLight() = capture("place-look-up", Device.Tablet, dark = false)

    @Test
    fun tabletDark() = capture("place-look-up", Device.Tablet, dark = true)

    @Test
    fun largeFontTallPhoneLight() = capture("place-look-up", Device.TallPhone, dark = false, largeFont = true)
}
