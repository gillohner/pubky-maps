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
import kotlinx.datetime.toInstant
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.GuidanceSearchUi
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.OvernightFilters
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchResult

/**
 * Screenshots of the picked confirmation card (`AlongRoutePickedCard`) for an overnight stop along
 * a guided route across phone and tablet (light and dark) and 200 % font.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class OvernightPickedScreenshotTest {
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
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = if (largeFont) "-large-font" else ""
        val deviceName = if (device == Device.Phone) "phone" else "tablet"
        captureRoboImage(
            filePath = "screenshots/guidance-along-route-overnight-picked$variant-$deviceName-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme { content() }
        }
    }

    private val pickedOvernightItem =
        AlongRoutePlace(
            result =
                SearchResult(
                    place =
                        PlaceRef(
                            uri = "osm:node/501",
                            name = "Stellplatz Donaubad",
                            point = GeoPoint(47.3720, 8.5450),
                            osm = OsmId(OsmType.Node, 501),
                            source = PlaceSource.Map,
                            category = "Caravan site",
                            facts =
                                mapOf(
                                    "tourism" to "caravan_site",
                                    "fee" to "no",
                                    "power_supply" to "yes",
                                    "water_point" to "yes",
                                    "sanitary_dump_station" to "yes",
                                ),
                        ),
                    osmDetails =
                        OsmDetails.from(
                            mapOf(
                                "tourism" to "caravan_site",
                                "fee" to "no",
                                "power_supply" to "yes",
                                "water_point" to "yes",
                                "sanitary_dump_station" to "yes",
                            ),
                        ),
                    kind = PlaceKind.CaravanSite,
                ),
            detourMeters = 180.0,
            alongMeters = 2_400.0,
            detourSeconds = 120.0,
        )

    private val pickedUi =
        GuidanceFixtures.ui(
            alongRouteSearch =
                GuidanceSearchUi(
                    state =
                        AlongRouteState(
                            open = true,
                            query = "Overnight",
                            activeTile = AlongRouteTile.Overnight,
                            overnightFilters = OvernightFilters(free = true, noCampsites = true),
                            offersOvernightFilter = true,
                            offersNoCampsitesFilter = true,
                            results = listOf(pickedOvernightItem),
                            selectedUri = pickedOvernightItem.result.place.uri,
                        ),
                    onClose = {},
                    onBackToTiles = {},
                    onPickTile = {},
                    onSubmitQuery = {},
                    onPickPlace = {},
                    now = PlaceClock(LocalDateTime(2026, 12, 27, 12, 0).toInstant(TimeZone.UTC), TimeZone.UTC),
                ),
        )

    @Composable
    private fun Guiding() {
        PlaceholderMap(guidance = pickedUi)
    }

    @Test
    fun overnightPickedPhoneLight() = capture(Device.Phone, dark = false) { Guiding() }

    @Test
    fun overnightPickedPhoneDark() = capture(Device.Phone, dark = true) { Guiding() }

    @Test
    fun overnightPickedTabletLight() = capture(Device.Tablet, dark = false) { Guiding() }

    @Test
    fun overnightPickedTabletDark() = capture(Device.Tablet, dark = true) { Guiding() }

    @Test
    fun overnightPickedLargeFontPhoneLight() = capture(Device.Phone, dark = false, largeFont = true) { Guiding() }
}
