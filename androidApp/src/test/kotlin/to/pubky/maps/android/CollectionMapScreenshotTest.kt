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
import to.pubky.maps.map.CollectionMapPlace
import to.pubky.maps.map.CollectionPanel
import to.pubky.maps.map.CollectionSheet
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.ShownCollection
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnList

/**
 * Screenshots of a collection opened on the map (phone 412x915 dp light/dark + lowest + 200 % font,
 * tablet 1280x800 dp light/dark).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class CollectionMapScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private val shown =
        ShownCollection(
            list =
                OwnList(
                    uri = "pubky://me/pub/social/v1/posts/L1",
                    kept = Kept.Public,
                    name = "Reading and coffee",
                    items = listOf("https://www.openstreetmap.org/node/270803095", "https://www.openstreetmap.org/way/4"),
                    description = "Quiet tables to read at",
                    otherItems = 3,
                ),
            places =
                listOf(
                    CollectionMapPlace(
                        place = "https://www.openstreetmap.org/node/270803095",
                        name = "Conditorei Schober",
                        line = "Café · Napfgasse 4, 8001 Zürich",
                        point = GeoPoint(47.3722, 8.5446),
                        number = 1,
                        pointPage = false,
                    ),
                    CollectionMapPlace(
                        place = "https://www.openstreetmap.org/way/4",
                        name = "Lindenhof",
                        line = "Park · Altstadt, Zürich",
                        point = GeoPoint(47.373, 8.541),
                        number = 2,
                        pointPage = false,
                    ),
                ),
            placedCount = 2,
        )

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
            ScreenshotTheme(content = content)
        }
    }

    @Composable
    private fun Screen(stop: SheetStop = SheetStop.Half) {
        PlaceholderMap(
            collection =
                PlacePageSlot(
                    full = stop == SheetStop.Full,
                    sheet = { frame ->
                        CollectionSheet(
                            shown = shown,
                            stop = stop,
                            onStopChange = {},
                            onClosed = {},
                            onSelectPlace = {},
                            frame = frame,
                        )
                    },
                    panel = { modifier ->
                        CollectionPanel(
                            shown = shown,
                            onClose = {},
                            onSelectPlace = {},
                            modifier = modifier,
                        )
                    },
                ),
        )
    }

    @Test
    fun collectionOnMapPhoneLight() = capture("map-collection", Device.Phone, dark = false) { Screen() }

    @Test
    fun collectionOnMapPhoneDark() = capture("map-collection", Device.Phone, dark = true) { Screen() }

    @Test
    fun collectionOnMapPhoneLowestLight() = capture("map-collection-lowest", Device.Phone, dark = false) { Screen(SheetStop.Lowest) }

    @Test
    fun collectionOnMapPhoneLargeFontLight() = capture("map-collection", Device.Phone, dark = false, largeFont = true) { Screen() }

    @Test
    fun collectionOnMapTabletLight() = capture("map-collection", Device.Tablet, dark = false) { Screen() }

    @Test
    fun collectionOnMapTabletDark() = capture("map-collection", Device.Tablet, dark = true) { Screen() }
}
