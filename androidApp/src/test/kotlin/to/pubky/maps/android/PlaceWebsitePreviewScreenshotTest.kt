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
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.WebsitePreview
import to.pubky.maps.ui.SheetStop

/**
 * Screenshots of a place page showing a website preview card under Details and the website's photo
 * filling the photo strip when no other photo exists, on phone, tablet and 200 % font in light and dark mode.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class PlaceWebsitePreviewScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        TallPhone(412, 1700),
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
            now = LocalDateTime(2026, 12, 25, 13, 0),
            nowMillis = 1_798_203_600_000L,
            timeZone = TimeZone.of("Europe/Zurich"),
            language = "en",
            distance = "350 m",
        )

    private val page =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/312845921",
                    name = "Hotel Schweizerhof Luzern",
                    point = GeoPoint(47.0539, 8.3124),
                    osm = OsmId(OsmType.Node, 312845921),
                    source = PlaceSource.Map,
                    address = "Schweizerhofquai 3, 6002 Luzern",
                    category = "Hotel",
                ),
            keptDetails =
                KeptDetails(
                    mapOf(
                        "website" to "https://www.schweizerhof-luzern.ch/",
                        "phone" to "+41 41 410 04 10",
                    ),
                    fetchedAt = 1_798_200_000_000L,
                ),
            websitePreview =
                WebsitePreview(
                    url = "https://www.schweizerhof-luzern.ch/",
                    siteName = "Hotel Schweizerhof Luzern",
                    text =
                        "Five-star luxury hotel directly on Lake Lucerne, family-run since 1845 with rooms, restaurants and spa.",
                    imageUrl = "https://www.schweizerhof-luzern.ch/hero.jpg",
                ),
            websitePreviewAskedFor = "https://www.schweizerhof-luzern.ch/",
            loading = emptySet(),
        )

    private val actions =
        PlacePageActions(
            onClose = {},
            onShare = {},
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            onDirections = {},
            onReportProblem = {},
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
    fun placeWebsitePreviewPhoneLight() = capture("place-website-preview", Device.Phone, dark = false)

    @Test
    fun placeWebsitePreviewPhoneDark() = capture("place-website-preview", Device.Phone, dark = true)

    @Test
    fun placeWebsitePreviewTabletLight() = capture("place-website-preview", Device.Tablet, dark = false)

    @Test
    fun placeWebsitePreviewTabletDark() = capture("place-website-preview", Device.Tablet, dark = true)

    @Test
    fun placeWebsitePreviewLargeFontPhoneLight() = capture("place-website-preview", Device.TallPhone, dark = false, largeFont = true)
}
