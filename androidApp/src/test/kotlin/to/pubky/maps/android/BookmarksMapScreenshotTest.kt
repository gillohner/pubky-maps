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
import to.pubky.maps.map.BookmarksMapRequest
import to.pubky.maps.map.BookmarksPanel
import to.pubky.maps.map.BookmarksSheet
import to.pubky.maps.map.CollectionMapPlace
import to.pubky.maps.map.NO_COLLECTION_LOCATION_TEXT
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.ShownBookmarks
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.BookmarkSort

/**
 * Screenshots of Bookmarked places opened on the map (phone 412x915 dp light/dark + lowest +
 * 200 % font, tablet 1280x800 dp light/dark).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class BookmarksMapScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private val shown =
        ShownBookmarks(
            request = BookmarksMapRequest(sort = BookmarkSort.Nearest, kindFilter = "Café"),
            places =
                listOf(
                    CollectionMapPlace(
                        place = "https://www.openstreetmap.org/node/270803095",
                        name = "Conditorei Schober",
                        line = "120 m · Café · Napfgasse 4, 8001 Zürich",
                        point = GeoPoint(47.3722, 8.5446),
                        number = null,
                        pointPage = false,
                    ),
                    CollectionMapPlace(
                        place = "https://www.openstreetmap.org/way/4",
                        name = "Lindenhof Café",
                        line = "340 m · Café · Altstadt, Zürich",
                        point = GeoPoint(47.373, 8.541),
                        number = null,
                        pointPage = false,
                    ),
                    CollectionMapPlace(
                        place = "https://www.openstreetmap.org/node/999",
                        name = "Hidden Café",
                        line = NO_COLLECTION_LOCATION_TEXT,
                        point = null,
                        number = null,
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
                        BookmarksSheet(
                            shown = shown,
                            stop = stop,
                            onStopChange = {},
                            onClosed = {},
                            onSelectPlace = {},
                            frame = frame,
                        )
                    },
                    panel = { modifier ->
                        BookmarksPanel(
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
    fun bookmarksOnMapPhoneLight() = capture("map-bookmarks", Device.Phone, dark = false) { Screen() }

    @Test
    fun bookmarksOnMapPhoneDark() = capture("map-bookmarks", Device.Phone, dark = true) { Screen() }

    @Test
    fun bookmarksOnMapPhoneLowestLight() = capture("map-bookmarks-lowest", Device.Phone, dark = false) { Screen(SheetStop.Lowest) }

    @Test
    fun bookmarksOnMapLargeFontPhoneLight() = capture("map-bookmarks", Device.Phone, dark = false, largeFont = true) { Screen() }

    @Test
    fun bookmarksOnMapTabletLight() = capture("map-bookmarks", Device.Tablet, dark = false) { Screen() }

    @Test
    fun bookmarksOnMapTabletDark() = capture("map-bookmarks", Device.Tablet, dark = true) { Screen() }
}
