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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePart
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.SheetStop

/**
 * Screenshots of motorhome search results (`"Stellplatz"`) and a caravan site place page showing
 * motorhome access, power supply, fresh water, dump station, max length, season and fee (phone
 * 412x915 dp, tablet 1280x800 dp, light and dark, plus 200% font on phone).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class MotorhomeScreenshotTest {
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
            ScreenshotTheme {
                CompositionLocalProvider(LocalRemoteImage provides StandInImage) { content() }
            }
        }
    }

    private val ulm = GeoPoint(48.401, 9.987)

    private fun overnightResult(
        id: Long,
        name: String,
        address: String,
        categoryLabel: String,
        kind: PlaceKind,
        facts: Map<String, String>,
    ): SearchResult {
        val osm = OsmId(OsmType.Node, id)
        return SearchResult(
            place =
                PlaceRef(
                    uri = osm.url,
                    name = name,
                    point = ulm,
                    osm = osm,
                    source = PlaceSource.Map,
                    address = address,
                    category = categoryLabel,
                    facts = facts,
                ),
            osmDetails = OsmDetails.from(facts),
            kind = kind,
        )
    }

    private val motorhomeSearchState =
        SearchState(
            mode = SearchMode.Results,
            query = "Overnight",
            resultsQuery = "Overnight",
            resultsCategory = AlongRouteTile.Overnight.category(),
            resultsCategoryQuery = "Overnight",
            overpass = SourceState.Answered,
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
            results =
                listOf(
                    overnightResult(
                        501L,
                        "Wohnmobilstellplatz Donaubad",
                        "Wiblinger Allee 57, 89231 Neu-Ulm",
                        "Caravan site",
                        PlaceKind.CaravanSite,
                        mapOf(
                            "tourism" to "caravan_site",
                            "motorhome" to "yes",
                            "power_supply" to "cee_blue;16a",
                            "water_point" to "yes",
                            "sanitary_dump_station" to "yes",
                            "sanitary_dump_station:grey_water" to "yes",
                            "sanitary_dump_station:chemical_toilet" to "yes",
                            "maxlength" to "8.5",
                            "fee" to "yes",
                            "charge" to "15 EUR",
                        ),
                    ),
                    overnightResult(
                        502L,
                        "Campingplatz Friedrichsau",
                        "am Donauufer 12, 89073 Ulm",
                        "Campsite",
                        PlaceKind.CampSite,
                        mapOf(
                            "tourism" to "camp_site",
                            "power_supply" to "yes",
                            "sanitary_dump_station" to "yes",
                            "seasonal" to "Apr-Oct",
                            "fee" to "yes",
                        ),
                    ),
                    overnightResult(
                        503L,
                        "Parkplatz Donauhalle",
                        "Böfinger Str. 50, 89073 Ulm",
                        "Parking",
                        PlaceKind.Parking,
                        mapOf(
                            "amenity" to "parking",
                            "motorhome" to "designated",
                            "water_point" to "yes",
                            "fee" to "no",
                        ),
                    ),
                ),
        )

    private val motorhomePage =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/501",
                    name = "Wohnmobilstellplatz Donaubad",
                    point = ulm,
                    osm = OsmId(OsmType.Node, 501),
                    source = PlaceSource.Map,
                    address = "Wiblinger Allee 57, 89231 Neu-Ulm",
                    category = "Caravan site",
                ),
            loading = emptySet(),
            keptDetails =
                KeptDetails(
                    mapOf(
                        "tourism" to "caravan_site",
                        "opening_hours" to "24/7",
                        "motorhome" to "yes",
                        "caravan" to "no",
                        "power_supply" to "cee_blue;16a",
                        "water_point" to "yes",
                        "drinking_water" to "no",
                        "sanitary_dump_station" to "yes",
                        "sanitary_dump_station:grey_water" to "yes",
                        "sanitary_dump_station:chemical_toilet" to "yes",
                        "maxlength" to "8.5",
                        "maxheight" to "3.8",
                        "seasonal" to "Apr-Oct",
                        "fee" to "yes",
                        "charge" to "15 EUR",
                        "toilets" to "yes",
                        "shower" to "hot",
                        "dog" to "leashed",
                        "washing_machine" to "yes",
                    ),
                    fetchedAt = 1_796_900_000_000,
                ),
            failed = setOf(PlacePart.Card, PlacePart.Social, PlacePart.Posts),
        )

    @Composable
    private fun Screen(
        search: SearchState = SearchState(),
        page: PlacePageState? = null,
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
            placePage =
                page?.let {
                    placeSlot(
                        it,
                        fixedPlaceContext(distance = "320 m"),
                        stop = SheetStop.Full,
                    )
                },
            search =
                MapSearch(
                    search,
                    recents = emptyList(),
                    userLocation = ulm,
                    actions = SearchActions(),
                ),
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
    fun motorhomeResultsPhoneLight() =
        capture("search-motorhome-results", Device.Phone, dark = false) { Screen(search = motorhomeSearchState) }

    @Test
    fun motorhomeResultsPhoneDark() =
        capture("search-motorhome-results", Device.Phone, dark = true) { Screen(search = motorhomeSearchState) }

    @Test
    fun motorhomeResultsTabletLight() =
        capture("search-motorhome-results", Device.Tablet, dark = false) { Screen(search = motorhomeSearchState) }

    @Test
    fun motorhomeResultsTabletDark() =
        capture("search-motorhome-results", Device.Tablet, dark = true) { Screen(search = motorhomeSearchState) }

    @Test
    fun motorhomeResultsLargeFontPhoneLight() =
        capture("search-motorhome-results", Device.Phone, dark = false, largeFont = true) { Screen(search = motorhomeSearchState) }

    @Test
    fun motorhomePagePhoneLight() = capture("place-motorhome", Device.Phone, dark = false) { Screen(page = motorhomePage) }

    @Test
    fun motorhomePagePhoneDark() = capture("place-motorhome", Device.Phone, dark = true) { Screen(page = motorhomePage) }

    @Test
    fun motorhomePageTabletLight() = capture("place-motorhome", Device.Tablet, dark = false) { Screen(page = motorhomePage) }

    @Test
    fun motorhomePageTabletDark() = capture("place-motorhome", Device.Tablet, dark = true) { Screen(page = motorhomePage) }

    @Test
    fun motorhomePageLargeFontPhoneLight() =
        capture("place-motorhome", Device.Phone, dark = false, largeFont = true) { Screen(page = motorhomePage) }
}
