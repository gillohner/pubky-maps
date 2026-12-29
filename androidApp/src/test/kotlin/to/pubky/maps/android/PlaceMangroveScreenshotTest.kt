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
import to.pubky.maps.place.MangroveReview
import to.pubky.maps.place.MangroveReviewImage
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.ui.SheetStop

/**
 * Screenshots of a place page showing read-only Mangrove open reviews ("Reviews from Mangrove") on
 * phone (412x915 dp), tablet (1280x800 dp) and large font (200 %) in light and dark mode.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class PlaceMangroveScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
        TallPhone(412, 1700),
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
            distance = "790 m",
        )

    private val page =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/1924110438",
                    name = "Famiglia Tremonte",
                    point = GeoPoint(47.369829, 8.5207027),
                    osm = OsmId(OsmType.Node, 1924110438),
                    source = PlaceSource.Map,
                    address = "Schöneggstrasse 14, 8004 Zürich",
                    category = "Café",
                ),
            mangroveReviews =
                listOf(
                    MangroveReview(
                        signature = "JHn1RdZrcsQe",
                        subject = "geo:47.369829,8.5207027?u=30&q=Famiglia%20Tremonte",
                        author = "mokeol",
                        rating = 80,
                        opinion = "Gute Sandwiches",
                        writtenAtMillis = 1_797_968_920_000L,
                        license = "CC-BY-4.0",
                    ),
                    MangroveReview(
                        signature = "second",
                        subject = "geo:47.369829,8.5207027?u=30&q=Famiglia%20Tremonte",
                        author = "Ada",
                        rating = 100,
                        opinion = "Great espresso and friendly staff.",
                        writtenAtMillis = 1_797_700_000_000L,
                        license = "CC-BY-4.0",
                        images = listOf(MangroveReviewImage("https://photos.example/espresso.jpg", "Espresso")),
                    ),
                ),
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
    fun placeMangrovePhoneLight() = capture("place-mangrove", Device.Phone, dark = false)

    @Test
    fun placeMangrovePhoneDark() = capture("place-mangrove", Device.Phone, dark = true)

    @Test
    fun placeMangroveTabletLight() = capture("place-mangrove", Device.Tablet, dark = false)

    @Test
    fun placeMangroveTabletDark() = capture("place-mangrove", Device.Tablet, dark = true)

    @Test
    fun placeMangroveLargeFontTallPhoneLight() = capture("place-mangrove", Device.TallPhone, dark = false, largeFont = true)
}
