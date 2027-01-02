package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.datetime.LocalDate
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.AddSpotUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.OVERNIGHT_QUERY
import to.pubky.maps.search.OvernightFilters
import to.pubky.maps.search.OvernightSpotExtras
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.STAY_SPOT_NAME
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.search.StaySummary
import to.pubky.maps.search.overnightExtras
import to.pubky.maps.search.staySpotCountLabel
import to.pubky.maps.write.SleptLevel
import to.pubky.maps.write.SleptQuiet
import to.pubky.maps.write.SleptSurroundings

/**
 * Screenshots of the dedicated Overnight map view (phone 412x915 dp, tablet 1280x800 dp, light
 * and dark, plus 200% font on phone) showing single-row filter icons and the swipeable bottom card.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class OvernightViewScreenshotTest {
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
        staySpot: Boolean = false,
        firstName: String? = null,
        photo: Boolean = true,
        pickingSpot: Boolean = false,
        emptyArea: Boolean = false,
        pinakesDown: Boolean = false,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant =
            (if (pickingSpot) "-add-spot" else "") +
                (if (emptyArea) "-empty-area" else "") +
                (if (pinakesDown) "-pinakes-down" else "") +
                (if (staySpot) "-stay-spot" else "") +
                (if (largeFont) "-large-font" else "") +
                (if (firstName != null) "-long-name" else "") +
                (if (photo) "" else "-no-photo")
        captureRoboImage(
            filePath = "screenshots/overnight-view$variant-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme {
                CompositionLocalProvider(LocalRemoteImage provides StandInImage) {
                    if (pickingSpot) {
                        OvernightViewSampleScreen(sampleState, ulm, pickingSpot = true)
                    } else if (emptyArea) {
                        OvernightViewSampleScreen(
                            if (pinakesDown) emptyAreaState.copy(pinakes = SourceState.Unreachable) else emptyAreaState,
                            ulm,
                        )
                    } else if (staySpot) {
                        OvernightViewSampleScreen(staySpotState, katoomba)
                    } else {
                        OvernightViewSampleScreen(
                            if (firstName == null) sampleState else renamedFirst(firstName),
                            ulm,
                            if (photo) sampleExtras else sampleExtras.mapValues { (_, extras) -> extras.copy(photoUrl = null) },
                        )
                    }
                }
            }
        }
    }

    private val ulm = GeoPoint(48.401, 9.987)

    private val donaubadOsm = OsmId(OsmType.Node, 501L)
    private val donauhalleOsm = OsmId(OsmType.Node, 503L)

    private val sampleSpots =
        listOf(
            SearchResult(
                place =
                    PlaceRef(
                        uri = donaubadOsm.url,
                        name = "Wohnmobilstellplatz Donaubad",
                        point = ulm,
                        osm = donaubadOsm,
                        source = PlaceSource.Map,
                        address = "Wiblinger Allee 57, 89231 Neu-Ulm",
                        category = "Caravan site",
                        facts =
                            mapOf(
                                "tourism" to "caravan_site",
                                "power_supply" to "yes",
                                "water_point" to "yes",
                                "sanitary_dump_station" to "yes",
                                "maxlength" to "8.5",
                                "maxheight" to "3.8",
                                "fee" to "yes",
                                "charge" to "15 EUR",
                            ),
                    ),
                osmDetails =
                    OsmDetails.from(
                        mapOf(
                            "tourism" to "caravan_site",
                            "power_supply" to "yes",
                            "water_point" to "yes",
                            "sanitary_dump_station" to "yes",
                            "maxlength" to "8.5",
                            "maxheight" to "3.8",
                            "fee" to "yes",
                            "charge" to "15 EUR",
                        ),
                    ),
                kind = PlaceKind.CaravanSite,
                pinakesRank = 0,
            ),
            SearchResult(
                place =
                    PlaceRef(
                        uri = donauhalleOsm.url,
                        name = "Parkplatz Donauhalle",
                        point = GeoPoint(48.41, 9.99),
                        osm = donauhalleOsm,
                        source = PlaceSource.Map,
                        address = "Böfinger Str. 50, 89073 Ulm",
                        category = "Parking",
                        facts =
                            mapOf(
                                "amenity" to "parking",
                                "motorhome" to "designated",
                                "water_point" to "yes",
                                "fee" to "no",
                            ),
                    ),
                osmDetails =
                    OsmDetails.from(
                        mapOf(
                            "amenity" to "parking",
                            "motorhome" to "designated",
                            "water_point" to "yes",
                            "fee" to "no",
                        ),
                    ),
                kind = PlaceKind.Parking,
            ),
        )

    private val sampleState =
        SearchState(
            mode = SearchMode.Results,
            query = OVERNIGHT_QUERY,
            resultsQuery = OVERNIGHT_QUERY,
            overnightView = true,
            listsStaySpots = true,
            focusedOvernightUri = donaubadOsm.url,
            results = sampleSpots,
            filters = SearchFilters(overnight = OvernightFilters(power = true)),
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
        )

    private val emptyAreaState =
        SearchState(
            mode = SearchMode.Results,
            query = OVERNIGHT_QUERY,
            resultsQuery = OVERNIGHT_QUERY,
            overnightView = true,
            resultsViewKnown = true,
            searchedThisArea = true,
            results = emptyList(),
            nearestOvernightElsewhere = sampleSpots.last(),
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
            overpass = SourceState.Answered,
        )

    private val sampleExtras =
        mapOf(
            donaubadOsm.url to OvernightSpotExtras(photoUrl = "https://example.org/donaubad.jpg", stars = 4.6, reviewCount = 12),
        )

    private val blueMountains = GeoPoint(-33.711, 150.312)
    private val katoomba = GeoPoint(-33.715, 150.311)
    private val staySpotUri = "geo:-33.711,150.312"
    private val caravanParkOsm = OsmId(OsmType.Way, 702L)

    /** Two stays, rated 4 and 4.5 stars, the newest with a photo. */
    private val staySummary =
        StaySummary(
            count = 2,
            stars = 4.25,
            rated = 2,
            lastNight = LocalDate(2026, 12, 30),
            photoUrl = "https://nexus.example/static/files/author1/0034/feed",
            quiet = SleptQuiet.Quiet,
            level = SleptLevel.Level,
            surroundings = SleptSurroundings.InNature,
        )

    /** A spot in the Blue Mountains people logged stays on (from Pubky), focused, beside a caravan park. */
    private val staySpotState =
        SearchState(
            mode = SearchMode.Results,
            query = OVERNIGHT_QUERY,
            resultsQuery = OVERNIGHT_QUERY,
            overnightView = true,
            listsStaySpots = true,
            focusedOvernightUri = staySpotUri,
            results =
                listOf(
                    SearchResult(
                        place =
                            PlaceRef(
                                uri = staySpotUri,
                                name = STAY_SPOT_NAME,
                                point = blueMountains,
                                osm = null,
                                source = PlaceSource.Pinakes,
                                category = staySpotCountLabel(2),
                            ),
                        kind = PlaceKind.StaySpot,
                        pinakesRank = 10_000,
                        stay = staySummary,
                    ),
                    SearchResult(
                        place =
                            PlaceRef(
                                uri = caravanParkOsm.url,
                                name = "Blackheath Caravan Park",
                                point = GeoPoint(-33.633, 150.285),
                                osm = caravanParkOsm,
                                source = PlaceSource.Map,
                                category = "Caravan site",
                                facts = mapOf("tourism" to "caravan_site", "power_supply" to "yes"),
                            ),
                        osmDetails = OsmDetails.from(mapOf("tourism" to "caravan_site", "power_supply" to "yes")),
                        kind = PlaceKind.CaravanSite,
                    ),
                ),
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
        )

    private fun renamedFirst(name: String) =
        sampleState.copy(
            results = sampleState.results.mapIndexed { i, r -> if (i == 0) r.copy(place = r.place.copy(name = name)) else r },
        )

    @Composable
    private fun OvernightViewSampleScreen(
        state: SearchState,
        userLocation: GeoPoint,
        extras: Map<String, OvernightSpotExtras> = sampleExtras,
        pickingSpot: Boolean = false,
    ) {
        val dark = isSystemInDarkTheme()
        MapScreen(
            attribution =
                ServerDefaults.lists
                    .mapStyles(darkTheme = dark)
                    .first()
                    .attribution,
            mapUnavailable = false,
            onRetryMap = {},
            onMyLocation = {},
            onOpenYou = {},
            search =
                MapSearch(
                    state = state,
                    recents = emptyList(),
                    userLocation = userLocation,
                    actions = SearchActions(onShowNearestOvernight = {}),
                    overnightExtras = extras + (staySpotUri to checkNotNull(staySummary.overnightExtras())),
                ),
            addSpot = AddSpotUi(picking = pickingSpot, onStart = {}, onBack = {}, onPick = {}),
        ) {
            Box(
                modifier = Modifier.fillMaxSize().background(placeholderMapColor(dark)),
                contentAlignment = Alignment.Center,
            ) {
                Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
            }
        }
    }

    @Test
    fun overnightViewPhoneLight() = capture(Device.Phone, dark = false)

    @Test
    fun overnightViewPhoneDark() = capture(Device.Phone, dark = true)

    @Test
    fun overnightViewPhoneLargeFontLight() = capture(Device.Phone, dark = false, largeFont = true)

    /**
     * The photo has not come yet (or failed): the kind's icon holds the photo's place and the long
     * name is already above it, so the card does not jump when the photo comes.
     */
    @Test
    fun overnightViewPhoneLargeFontNoPhotoLight() = capture(Device.Phone, dark = false, largeFont = true, photo = false)

    @Test
    fun overnightViewPhoneNoPhotoDark() = capture(Device.Phone, dark = true, photo = false)

    /** Every word fits beside the photo, the whole name does not: it goes above the photo, whole. */
    @Test
    fun overnightViewPhoneLargeFontLongNameDark() =
        capture(Device.Phone, dark = true, largeFont = true, firstName = "Aire de camping-car du Lac de Madine Nonsard Heudicourt")

    @Test
    fun overnightViewTabletLight() = capture(Device.Tablet, dark = false)

    @Test
    fun overnightViewTabletDark() = capture(Device.Tablet, dark = true)

    @Test
    fun overnightStaySpotPhoneLight() = capture(Device.Phone, dark = false, staySpot = true)

    @Test
    fun overnightStaySpotPhoneDark() = capture(Device.Phone, dark = true, staySpot = true)

    @Test
    fun overnightStaySpotPhoneLargeFontLight() = capture(Device.Phone, dark = false, largeFont = true, staySpot = true)

    @Test
    fun overnightStaySpotTabletLight() = capture(Device.Tablet, dark = false, staySpot = true)

    @Test
    fun overnightStaySpotTabletDark() = capture(Device.Tablet, dark = true, staySpot = true)

    /** Add a spot: the pin in the middle of the map, its bar in the search bar's place, Pick this spot in the card's. */
    @Test
    fun overnightAddSpotPhoneLight() = capture(Device.Phone, dark = false, pickingSpot = true)

    @Test
    fun overnightAddSpotPhoneDark() = capture(Device.Phone, dark = true, pickingSpot = true)

    @Test
    fun overnightAddSpotPhoneLargeFontLight() = capture(Device.Phone, dark = false, largeFont = true, pickingSpot = true)

    @Test
    fun overnightAddSpotTabletLight() = capture(Device.Tablet, dark = false, pickingSpot = true)

    @Test
    fun overnightAddSpotTabletDark() = capture(Device.Tablet, dark = true, pickingSpot = true)

    @Test
    fun overnightEmptyAreaPhoneLight() = capture(Device.Phone, dark = false, emptyArea = true)

    @Test
    fun overnightEmptyAreaPhoneDark() = capture(Device.Phone, dark = true, emptyArea = true)

    @Test
    fun overnightEmptyAreaPhoneLargeFontLight() = capture(Device.Phone, dark = false, largeFont = true, emptyArea = true)

    @Test
    fun overnightEmptyAreaTabletLight() = capture(Device.Tablet, dark = false, emptyArea = true)

    @Test
    fun overnightEmptyAreaTabletDark() = capture(Device.Tablet, dark = true, emptyArea = true)

    @Test
    fun overnightEmptyAreaPinakesDownPhoneLight() = capture(Device.Phone, dark = false, emptyArea = true, pinakesDown = true)

    @Test
    fun overnightEmptyAreaPinakesDownPhoneDark() = capture(Device.Phone, dark = true, emptyArea = true, pinakesDown = true)
}
