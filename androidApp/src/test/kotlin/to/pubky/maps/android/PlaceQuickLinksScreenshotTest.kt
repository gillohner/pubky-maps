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
 * Screenshots of a restaurant place page with the full row of quick-action link buttons (Book,
 * Menu, Call, Website, Instagram, Facebook) on phone (412x915 dp), tablet (1280x800 dp) and large
 * font (200 %) in light and dark mode.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class PlaceQuickLinksScreenshotTest {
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
            now = LocalDateTime(2026, 12, 24, 13, 0),
            nowMillis = 1_798_117_200_000L,
            timeZone = TimeZone.of("Europe/Zurich"),
            language = "en",
            distance = "240 m",
        )

    private val uri = "https://www.openstreetmap.org/node/317024417"

    private val page =
        PlacePageState(
            place =
                PlaceRef(
                    uri = uri,
                    name = "Antica Roma",
                    point = GeoPoint(47.3722, 8.5446),
                    osm = OsmId(OsmType.Node, 317024417),
                    source = PlaceSource.Pinakes,
                    address = "Napfgasse 4, 8001 Zürich",
                    category = "Restaurant",
                ),
            card =
                PlaceCardInfo(
                    id = "antica",
                    uri = uri,
                    name = "Antica Roma",
                    type = "Restaurant",
                    category = "amenity/restaurant",
                    address = "Napfgasse 4, 8001 Zürich",
                    lat = 47.3722,
                    lon = 8.5446,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = "© OpenStreetMap contributors (ODbL)",
                    alsoOn = emptyList(),
                    refs = listOf(uri),
                    collections = 0,
                    facts =
                        mapOf(
                            "opening_hours" to "Mo-Sa 11:30-22:30",
                            "website:booking" to "https://book.antica.example",
                            "website:menu" to "https://antica.example/menu",
                            "phone" to "+41 44 280 26 20",
                            "website" to "https://antica.example",
                            "contact:instagram" to "@antica_roma",
                            "contact:facebook" to "anticaroma",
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
                    full = false,
                    sheet = { frame ->
                        PlaceSheet(page, context, actions, SheetStop.Half, {}, frame)
                    },
                    panel = { modifier ->
                        PlacePanel(page, context, actions, modifier)
                    },
                ),
        )
    }

    @Test
    fun placeQuickLinksPhoneLight() = capture("place-quick-links", Device.Phone, dark = false)

    @Test
    fun placeQuickLinksPhoneDark() = capture("place-quick-links", Device.Phone, dark = true)

    @Test
    fun placeQuickLinksTabletLight() = capture("place-quick-links", Device.Tablet, dark = false)

    @Test
    fun placeQuickLinksTabletDark() = capture("place-quick-links", Device.Tablet, dark = true)

    @Test
    fun placeQuickLinksLargeFontPhoneLight() = capture("place-quick-links", Device.Phone, dark = false, largeFont = true)
}
