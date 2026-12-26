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
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.SheetStop

/**
 * Screenshots of EV charger & fuel station OSM details on the search list and place page (phone
 * 412x915 dp, tablet 1280x800 dp, light and dark, plus 200% font on phone).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class ChargerAndFuelScreenshotTest {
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

    private val berlin = GeoPoint(52.52, 13.405)

    private val chargingCategory =
        SearchCategory(
            tags = listOf(OsmTag("amenity", "charging_station")),
            kind = PlaceKind.Fuel,
            allowsUnnamed = true,
        )

    private fun chargerResult(
        id: Long,
        name: String,
        address: String,
        facts: Map<String, String>,
    ): SearchResult {
        val osm = OsmId(OsmType.Node, id)
        return SearchResult(
            place =
                PlaceRef(
                    uri = osm.url,
                    name = name,
                    point = berlin,
                    osm = osm,
                    source = PlaceSource.Map,
                    address = address,
                    category = "Charging station",
                    facts = facts,
                ),
            osmDetails = OsmDetails.from(facts),
            kind = chargingCategory.kind,
        )
    }

    private val chargerSearchState =
        SearchState(
            mode = SearchMode.Results,
            query = "charging",
            resultsQuery = "charging",
            resultsCategory = chargingCategory,
            resultsCategoryQuery = "charging",
            filters = SearchFilters(chargerPlug = "type2_combo", minPowerKw = 150),
            overpass = SourceState.Answered,
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
            results =
                listOf(
                    chargerResult(
                        101L,
                        "Fastned Berlin Mitte",
                        "Invalidenstraße 65, 10557 Berlin",
                        mapOf(
                            "amenity" to "charging_station",
                            "operator" to "Fastned",
                            "socket:type2_combo" to "4",
                            "socket:type2_combo:output" to "300 kW",
                            "socket:chademo" to "1",
                            "socket:chademo:output" to "50 kW",
                            "fee" to "yes",
                            "payment:contactless" to "yes",
                            "payment:app" to "yes",
                        ),
                    ),
                    chargerResult(
                        102L,
                        "EnBW City Hub",
                        "Alexanderplatz 3, 10178 Berlin",
                        mapOf(
                            "amenity" to "charging_station",
                            "operator" to "EnBW",
                            "socket:type2_combo" to "2",
                            "socket:type2_combo:output" to "150 kW",
                            "socket:type2" to "2",
                            "socket:type2:output" to "22 kW",
                            "fee" to "yes",
                        ),
                    ),
                    chargerResult(
                        103L,
                        "Berlin Charger (untagged)",
                        "Spandauer Damm 10, 14059 Berlin",
                        mapOf("amenity" to "charging_station"),
                    ),
                ),
        )

    private val chargerPage =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/101",
                    name = "Fastned Berlin Mitte",
                    point = berlin,
                    osm = OsmId(OsmType.Node, 101),
                    source = PlaceSource.Map,
                    address = "Invalidenstraße 65, 10557 Berlin",
                    category = "Charging station",
                ),
            loading = emptySet(),
            keptDetails =
                KeptDetails(
                    mapOf(
                        "amenity" to "charging_station",
                        "operator" to "Fastned",
                        "opening_hours" to "24/7",
                        "socket:type2_combo" to "4",
                        "socket:type2_combo:output" to "300 kW",
                        "socket:chademo" to "1",
                        "socket:chademo:output" to "50 kW",
                        "fee" to "yes",
                        "charge" to "0.69 EUR/kWh",
                        "payment:contactless" to "yes",
                        "payment:app" to "yes",
                    ),
                    fetchedAt = 1_796_900_000_000,
                ),
            failed = setOf(PlacePart.Card, PlacePart.Social, PlacePart.Posts),
        )

    private val unknownChargerPage =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/103",
                    name = "Berlin Charger",
                    point = berlin,
                    osm = OsmId(OsmType.Node, 103),
                    source = PlaceSource.Map,
                    address = "Spandauer Damm 10, 14059 Berlin",
                    category = "Charging station",
                    facts = mapOf("amenity" to "charging_station", "operator" to "Berliner Stadtwerke"),
                ),
            loading = emptySet(),
        )

    private val fuelPage =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/201",
                    name = "ARAL Tankstelle",
                    point = berlin,
                    osm = OsmId(OsmType.Node, 201),
                    source = PlaceSource.Map,
                    address = "Heerstraße 90, 14055 Berlin",
                    category = "Petrol station",
                ),
            loading = emptySet(),
            keptDetails =
                KeptDetails(
                    mapOf(
                        "amenity" to "fuel",
                        "operator" to "Aral",
                        "opening_hours" to "24/7",
                        "fuel:diesel" to "yes",
                        "fuel:octane_95" to "yes",
                        "fuel:octane_98" to "yes",
                        "fuel:lpg" to "yes",
                        "fuel:adblue" to "yes",
                        "payment:contactless" to "yes",
                        "payment:cards" to "yes",
                        "payment:dkv" to "yes",
                        "payment:uta" to "yes",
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
                        fixedPlaceContext(distance = "450 m"),
                        stop = SheetStop.Full,
                    )
                },
            search =
                MapSearch(
                    search,
                    recents = emptyList(),
                    userLocation = berlin,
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
    fun chargerResultsPhoneLight() = capture("search-charger-results", Device.Phone, dark = false) { Screen(search = chargerSearchState) }

    @Test
    fun chargerResultsPhoneDark() = capture("search-charger-results", Device.Phone, dark = true) { Screen(search = chargerSearchState) }

    @Test
    fun chargerResultsTabletLight() = capture("search-charger-results", Device.Tablet, dark = false) { Screen(search = chargerSearchState) }

    @Test
    fun chargerResultsTabletDark() = capture("search-charger-results", Device.Tablet, dark = true) { Screen(search = chargerSearchState) }

    @Test
    fun chargerResultsLargeFontPhoneLight() =
        capture("search-charger-results", Device.Phone, dark = false, largeFont = true) { Screen(search = chargerSearchState) }

    @Test
    fun chargerPagePhoneLight() = capture("place-charger", Device.Phone, dark = false) { Screen(page = chargerPage) }

    @Test
    fun chargerPagePhoneDark() = capture("place-charger", Device.Phone, dark = true) { Screen(page = chargerPage) }

    @Test
    fun chargerPageTabletLight() = capture("place-charger", Device.Tablet, dark = false) { Screen(page = chargerPage) }

    @Test
    fun chargerPageTabletDark() = capture("place-charger", Device.Tablet, dark = true) { Screen(page = chargerPage) }

    @Test
    fun chargerUnknownPlugPhoneLight() =
        capture("place-charger-unknown-plug", Device.Phone, dark = false) { Screen(page = unknownChargerPage) }

    @Test
    fun chargerUnknownPlugTabletDark() =
        capture("place-charger-unknown-plug", Device.Tablet, dark = true) { Screen(page = unknownChargerPage) }

    @Test
    fun fuelPagePhoneLight() = capture("place-fuel", Device.Phone, dark = false) { Screen(page = fuelPage) }

    @Test
    fun fuelPagePhoneDark() = capture("place-fuel", Device.Phone, dark = true) { Screen(page = fuelPage) }

    @Test
    fun fuelPageTabletLight() = capture("place-fuel", Device.Tablet, dark = false) { Screen(page = fuelPage) }

    @Test
    fun fuelPageTabletDark() = capture("place-fuel", Device.Tablet, dark = true) { Screen(page = fuelPage) }

    @Test
    fun fuelPageLargeFontPhoneLight() = capture("place-fuel", Device.Phone, dark = false, largeFont = true) { Screen(page = fuelPage) }
}
