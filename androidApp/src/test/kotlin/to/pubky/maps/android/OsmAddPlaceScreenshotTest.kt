package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.droppedPin
import to.pubky.maps.osm.LocalCreatedOsmPlace
import to.pubky.maps.osm.OsmAddPlaceFormState
import to.pubky.maps.osm.OsmAddPlacePage
import to.pubky.maps.osm.OsmNearbyPlace
import to.pubky.maps.osm.OsmPlaceFormState
import to.pubky.maps.osm.OsmSiteService
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.osmPlaceCategories

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class OsmAddPlaceScreenshotTest {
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
            ScreenshotTheme { content() }
        }
    }

    private val pin = GeoPoint(47.3722, 8.5446)
    private val user = OsmUser(id = 42, displayName = "mapper42")
    private val categories = osmPlaceCategories()
    private val cafeCategory = categories.first { it.tag == OsmTag("amenity", "cafe") }
    private val form =
        OsmAddPlaceFormState(
            category = cafeCategory,
            name = "Café Luna",
            details =
                OsmPlaceFormState(
                    openingHours = "Mo-Fr 08:00-18:00",
                    phone = "+41 44 123 45 67",
                    wheelchair = Wheelchair.Yes,
                    surveyed = true,
                ),
        )

    @Test
    fun addPlacePhoneLight() =
        capture("osm-add-place", Device.Phone, dark = false) {
            OsmAddPlacePage(
                point = pin,
                form = form,
                onFormChange = {},
                categoryQuery = "",
                onCategoryQueryChange = {},
                categories = categories,
                nearbyPlaces = emptyList(),
                fetchingNearby = false,
                nearbyError = null,
                reviewing = false,
                onReview = {},
                onBackToForm = {},
                comment = "",
                onCommentChange = {},
                send = null,
                onSend = {},
                onConfirmNearbyAndSend = {},
                onSwitchToEdit = {},
                onClose = {},
                osmUser = user,
            )
        }

    @Test
    fun addPlacePhoneDark() =
        capture("osm-add-place", Device.Phone, dark = true) {
            OsmAddPlacePage(
                point = pin,
                form = form,
                onFormChange = {},
                categoryQuery = "",
                onCategoryQueryChange = {},
                categories = categories,
                nearbyPlaces = emptyList(),
                fetchingNearby = false,
                nearbyError = null,
                reviewing = false,
                onReview = {},
                onBackToForm = {},
                comment = "",
                onCommentChange = {},
                send = null,
                onSend = {},
                onConfirmNearbyAndSend = {},
                onSwitchToEdit = {},
                onClose = {},
                osmUser = user,
            )
        }

    @Test
    fun addPlaceTabletLight() =
        capture("osm-add-place", Device.Tablet, dark = false) {
            OsmAddPlacePage(
                point = pin,
                form = form,
                onFormChange = {},
                categoryQuery = "",
                onCategoryQueryChange = {},
                categories = categories,
                nearbyPlaces = emptyList(),
                fetchingNearby = false,
                nearbyError = null,
                reviewing = false,
                onReview = {},
                onBackToForm = {},
                comment = "",
                onCommentChange = {},
                send = null,
                onSend = {},
                onConfirmNearbyAndSend = {},
                onSwitchToEdit = {},
                onClose = {},
                osmUser = user,
            )
        }

    @Test
    fun addPlaceTabletDark() =
        capture("osm-add-place", Device.Tablet, dark = true) {
            OsmAddPlacePage(
                point = pin,
                form = form,
                onFormChange = {},
                categoryQuery = "",
                onCategoryQueryChange = {},
                categories = categories,
                nearbyPlaces = emptyList(),
                fetchingNearby = false,
                nearbyError = null,
                reviewing = false,
                onReview = {},
                onBackToForm = {},
                comment = "",
                onCommentChange = {},
                send = null,
                onSend = {},
                onConfirmNearbyAndSend = {},
                onSwitchToEdit = {},
                onClose = {},
                osmUser = user,
            )
        }

    @Test
    fun addPlaceLargeFontPhoneLight() =
        capture("osm-add-place", Device.Phone, dark = false, largeFont = true) {
            OsmAddPlacePage(
                point = pin,
                form = form,
                onFormChange = {},
                categoryQuery = "",
                onCategoryQueryChange = {},
                categories = categories,
                nearbyPlaces = emptyList(),
                fetchingNearby = false,
                nearbyError = null,
                reviewing = false,
                onReview = {},
                onBackToForm = {},
                comment = "",
                onCommentChange = {},
                send = null,
                onSend = {},
                onConfirmNearbyAndSend = {},
                onSwitchToEdit = {},
                onClose = {},
                osmUser = user,
            )
        }

    @Test
    fun addPlaceNearbyMatchPhoneLight() =
        capture("osm-add-place-nearby", Device.Phone, dark = false) {
            val nearby =
                OsmNearbyPlace(
                    osm = OsmId(OsmType.Node, 555),
                    name = "Café Luna",
                    categoryLabel = "Café",
                    primaryKey = "amenity",
                    primaryValue = "cafe",
                    point = pin,
                    distanceMeters = 12.0,
                    tags = mapOf("amenity" to "cafe", "name" to "Café Luna"),
                )
            OsmAddPlacePage(
                point = pin,
                form = form,
                onFormChange = {},
                categoryQuery = "",
                onCategoryQueryChange = {},
                categories = categories,
                nearbyPlaces = listOf(nearby),
                fetchingNearby = false,
                nearbyError = null,
                reviewing = false,
                onReview = {},
                onBackToForm = {},
                comment = "",
                onCommentChange = {},
                send = null,
                onSend = {},
                onConfirmNearbyAndSend = {},
                onSwitchToEdit = {},
                onClose = {},
                osmUser = user,
            )
        }

    @Test
    fun addPlaceNearbyLargeFontPhoneLight() =
        capture("osm-add-place-nearby", Device.Phone, dark = false, largeFont = true) {
            val nearby =
                OsmNearbyPlace(
                    osm = OsmId(OsmType.Node, 555),
                    name = "Bäckerei Konditorei Zum Goldenen Stern",
                    categoryLabel = "Bakery",
                    primaryKey = "shop",
                    primaryValue = "bakery",
                    point = pin,
                    distanceMeters = 18.0,
                    tags = mapOf("shop" to "bakery", "name" to "Bäckerei Konditorei Zum Goldenen Stern"),
                )
            OsmAddPlacePage(
                point = pin,
                form = form,
                onFormChange = {},
                categoryQuery = "",
                onCategoryQueryChange = {},
                categories = categories,
                nearbyPlaces = listOf(nearby),
                fetchingNearby = false,
                nearbyError = null,
                reviewing = false,
                onReview = {},
                onBackToForm = {},
                comment = "",
                onCommentChange = {},
                send = null,
                onSend = {},
                onConfirmNearbyAndSend = {},
                onSwitchToEdit = {},
                onClose = {},
                osmUser = user,
            )
        }

    @Test
    fun addPlaceReviewPhoneLight() =
        capture("osm-add-place-review", Device.Phone, dark = false) {
            OsmAddPlacePage(
                point = pin,
                form = form,
                onFormChange = {},
                categoryQuery = "",
                onCategoryQueryChange = {},
                categories = categories,
                nearbyPlaces = emptyList(),
                fetchingNearby = false,
                nearbyError = null,
                reviewing = true,
                onReview = {},
                onBackToForm = {},
                comment = "Add Café Luna (Café)",
                onCommentChange = {},
                send = null,
                onSend = {},
                onConfirmNearbyAndSend = {},
                onSwitchToEdit = {},
                onClose = {},
                osmUser = user,
            )
        }

    /** A campsite being added, with the services the Overnight filters read half answered (place types searched for "camp"). */
    @Composable
    private fun CampsitePage() {
        val campSite = categories.first { it.tag == OsmTag("tourism", "camp_site") }
        OsmAddPlacePage(
            point = GeoPoint(-33.8915, 151.2767),
            form =
                OsmAddPlaceFormState(
                    category = campSite,
                    name = "Bondi Beach Camp",
                    services =
                        mapOf(
                            OsmSiteService.Motorhomes to true,
                            OsmSiteService.Fee to true,
                            OsmSiteService.Power to true,
                            OsmSiteService.Water to true,
                            OsmSiteService.Showers to false,
                        ),
                ),
            onFormChange = {},
            categoryQuery = "camp",
            onCategoryQueryChange = {},
            categories = categories.filter { it.tag.value in setOf("camp_site", "caravan_site") },
            nearbyPlaces = emptyList(),
            fetchingNearby = false,
            nearbyError = null,
            reviewing = false,
            onReview = {},
            onBackToForm = {},
            comment = "",
            onCommentChange = {},
            send = null,
            onSend = {},
            onConfirmNearbyAndSend = {},
            onSwitchToEdit = {},
            onClose = {},
            osmUser = user,
        )
    }

    @Test
    fun addCampsitePhoneLight() = capture("osm-add-campsite", Device.Phone, dark = false) { CampsitePage() }

    @Test
    fun addCampsitePhoneDark() = capture("osm-add-campsite", Device.Phone, dark = true) { CampsitePage() }

    @Test
    fun addCampsiteTabletLight() = capture("osm-add-campsite", Device.Tablet, dark = false) { CampsitePage() }

    @Test
    fun addCampsiteTabletDark() = capture("osm-add-campsite", Device.Tablet, dark = true) { CampsitePage() }

    @Test
    fun placeWithLocalCreatedOsmPlace() =
        capture("place-added-locally", Device.Phone, dark = false) {
            val created =
                LocalCreatedOsmPlace(
                    id = "c1",
                    point = pin,
                    osm = OsmId(OsmType.Node, 88001),
                    tags =
                        mapOf(
                            "amenity" to "cafe",
                            "name" to "Café Luna",
                            "opening_hours" to "Mo-Fr 08:00-18:00",
                            "wheelchair" to "yes",
                        ),
                    sent = true,
                    createdAt = 1000L,
                )
            val page =
                PlacePageState(
                    place = droppedPin(pin.lat, pin.lon),
                    loading = emptySet(),
                    localCreatedOsmPlace = created,
                )
            val context =
                PlacePageContext(
                    now = LocalDateTime(LocalDate(2026, 12, 26), LocalTime(10, 0)),
                    nowMillis = 1_700_000_000_000L,
                    timeZone = TimeZone.of("Europe/Zurich"),
                    language = "en",
                    distance = "120 m",
                )
            val actions =
                PlacePageActions(
                    onClose = {},
                    onShare = {},
                    openIn = emptyList(),
                    onOpenIn = {},
                    onOpenLink = {},
                    onLoadMorePosts = {},
                    onReportProblem = {},
                    onEditPlace = {},
                )
            PlacePanel(page, context, actions)
        }
}
