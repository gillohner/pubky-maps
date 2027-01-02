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
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.place.ChargerConnectorAvailability
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.LiveChargerStatus
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceClock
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
            unknownChargerCount = 1,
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
                    // Read from a source that asks for plugs, so no socket tag means "Plug not known".
                    askedPlugs = true,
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
        searchClock: PlaceClock? = null,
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
                    now = searchClock,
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

    private val liveClock = zurichClock(LocalDateTime(LocalDate(2026, 12, 10), LocalTime(10, 0)))
    private val liveNowMs = liveClock.now.toEpochMilliseconds()
    private val placeFixedNowMs = 1_797_000_000_000L
    private val amsterdamCentre = GeoPoint(52.3702, 4.9002)

    private val liveAllegoStatus =
        LiveChargerStatus(
            stationId = "NL-ALL-001",
            point = amsterdamCentre,
            operator = "Allego",
            address = "Damrak 1",
            connectors =
                listOf(
                    ChargerConnectorAvailability("type2_combo", "CCS", total = 2, available = 1, powerKw = 180.0),
                    ChargerConnectorAvailability("type2", "Type 2", total = 4, available = 2, powerKw = 22.1),
                ),
            fetchedAtMs = liveNowMs - 4 * 60_000L,
        )

    private val staleFastnedStatus =
        LiveChargerStatus(
            stationId = "NL-FAS-002",
            point = GeoPoint(52.3712, 4.9022),
            operator = "Fastned",
            address = "Prins Hendrikkade 2",
            connectors =
                listOf(
                    ChargerConnectorAvailability("type2_combo", "CCS", total = 4, available = 0, powerKw = 300.0),
                    ChargerConnectorAvailability("type2_cable", "Type 2 cable", total = 2, available = 2, powerKw = 43.0),
                ),
            fetchedAtMs = liveNowMs - 45 * 60_000L,
        )

    private val chargerLiveSearchState =
        SearchState(
            mode = SearchMode.Results,
            query = "charging",
            resultsQuery = "charging",
            resultsCategory = chargingCategory,
            resultsCategoryQuery = "charging",
            overpass = SourceState.Answered,
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
            filters = SearchFilters(chargerPlug = "type2_combo", availableOnly = true),
            results =
                listOf(
                    SearchResult(
                        place =
                            PlaceRef(
                                uri = "https://www.openstreetmap.org/node/9001",
                                name = "Allego Damrak",
                                point = amsterdamCentre,
                                osm = OsmId(OsmType.Node, 9001L),
                                source = PlaceSource.Map,
                                address = "Damrak 1, Amsterdam",
                                category = "Charging station",
                                facts = mapOf("amenity" to "charging_station", "operator" to "Allego"),
                            ),
                        kind = PlaceKind.Fuel,
                        osmDetails = OsmDetails.from(mapOf("amenity" to "charging_station", "operator" to "Allego")),
                        chargerStatus = liveAllegoStatus,
                    ),
                    SearchResult(
                        place = staleFastnedStatus.toStandalonePlaceRef(),
                        kind = PlaceKind.Fuel,
                        chargerStatus = staleFastnedStatus,
                    ),
                ),
        )

    private val chargerLivePage =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9001",
                    name = "Allego Damrak",
                    point = amsterdamCentre,
                    osm = OsmId(OsmType.Node, 9001L),
                    source = PlaceSource.Map,
                    address = "Damrak 1, Amsterdam",
                    category = "Charging station",
                    facts =
                        mapOf(
                            "amenity" to "charging_station",
                            "operator" to "Allego",
                            "opening_hours" to "24/7",
                        ),
                ),
            loading = emptySet(),
            chargerStatus = liveAllegoStatus.copy(fetchedAtMs = placeFixedNowMs - 4 * 60_000L),
        )

    private val chargerLiveOldPage =
        PlacePageState(
            place = staleFastnedStatus.toStandalonePlaceRef(),
            loading = emptySet(),
            chargerStatus = staleFastnedStatus.copy(fetchedAtMs = placeFixedNowMs - 45 * 60_000L),
        )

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

    private val frMeta =
        FuelCountryMeta(
            country = "fr",
            sourceName = "Prix des carburants (data.economie.gouv.fr)",
            sourceUrl = "https://www.prix-carburants.gouv.fr/",
            rhythmHours = 6,
            priceRhythmHours = 24,
            fetchedAt = 1_796_996_400L,
            file = "fr.json.gz",
        )

    private val fuelCategory =
        SearchCategory(
            tags = listOf(OsmTag("amenity", "fuel")),
            kind = PlaceKind.Fuel,
            allowsUnnamed = true,
        )

    private val fuelPricesSearchState =
        SearchState(
            mode = SearchMode.Results,
            query = "Petrol stations",
            resultsQuery = "Petrol stations",
            resultsCategory = fuelCategory,
            resultsCategoryQuery = "Petrol stations",
            filters = SearchFilters(cheapestFuel = true, fuelGrade = FuelGrade.Diesel),
            availableFuelGrades = listOf(FuelGrade.Diesel, FuelGrade.E10, FuelGrade.Petrol95, FuelGrade.Petrol98),
            activeFuelGrade = FuelGrade.Diesel,
            overpass = SourceState.Answered,
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
            results =
                listOf(
                    SearchResult(
                        place =
                            PlaceRef(
                                uri = "https://www.openstreetmap.org/node/301",
                                name = "E.Leclerc Station-Service",
                                point = GeoPoint(48.859, 2.349),
                                osm = OsmId(OsmType.Node, 301),
                                source = PlaceSource.Map,
                                address = "Rue du Temple 44, Paris",
                                category = "Petrol station",
                                facts = mapOf("amenity" to "fuel", "brand" to "E.Leclerc"),
                            ),
                        osmDetails = OsmDetails.from(mapOf("amenity" to "fuel", "fuel:diesel" to "yes", "fuel:e10" to "yes")),
                        kind = PlaceKind.Fuel,
                        fuelPrices =
                            FuelStationPrices(
                                FuelStation(
                                    id = "75003001",
                                    country = "fr",
                                    lat = 48.859,
                                    lon = 2.349,
                                    brand = "E.Leclerc",
                                    prices =
                                        listOf(
                                            FuelPriceEntry(FuelGrade.Diesel, 1.589, updatedAtEpochSec = 1_796_996_000L),
                                            FuelPriceEntry(FuelGrade.E10, 1.679, updatedAtEpochSec = 1_796_996_000L),
                                        ),
                                ),
                                frMeta,
                            ),
                    ),
                    SearchResult(
                        place =
                            PlaceRef(
                                uri = "fuel:fr:75004002",
                                name = "Intermarché Express",
                                point = GeoPoint(48.854, 2.356),
                                osm = null,
                                source = PlaceSource.FuelPrice,
                                address = "Boulevard Henri IV 18, Paris",
                                category = "Petrol station",
                                facts = mapOf("amenity" to "fuel", "brand" to "Intermarché"),
                            ),
                        osmDetails = OsmDetails.from(mapOf("amenity" to "fuel", "fuel:diesel" to "yes")),
                        kind = PlaceKind.Fuel,
                        fuelPrices =
                            FuelStationPrices(
                                FuelStation(
                                    id = "75004002",
                                    country = "fr",
                                    lat = 48.854,
                                    lon = 2.356,
                                    brand = "Intermarché",
                                    prices =
                                        listOf(
                                            FuelPriceEntry(FuelGrade.Diesel, 1.629, updatedAtEpochSec = 1_796_800_000L),
                                        ),
                                ),
                                frMeta,
                            ),
                    ),
                ),
        )

    private val fuelPricesPage =
        fuelPage.copy(
            place =
                fuelPage.place.copy(
                    name = "TotalEnergies Rivoli",
                    point = GeoPoint(48.8566, 2.3522),
                    address = "Rue de Rivoli 12, Paris",
                ),
            fuelPrices =
                FuelStationPrices(
                    FuelStation(
                        id = "75001001",
                        country = "fr",
                        lat = 48.8566,
                        lon = 2.3522,
                        brand = "TotalEnergies",
                        prices =
                            listOf(
                                FuelPriceEntry(FuelGrade.Diesel, 1.649, updatedAtEpochSec = 1_796_996_000L, selfServe = true),
                                FuelPriceEntry(FuelGrade.E10, 1.729, updatedAtEpochSec = 1_796_996_000L, selfServe = true),
                                FuelPriceEntry(FuelGrade.Petrol98, 1.839, updatedAtEpochSec = 1_796_800_000L, selfServe = false),
                            ),
                    ),
                    frMeta,
                ),
        )

    @Test
    fun fuelPricesResultsPhoneLight() = capture("search-fuel-prices", Device.Phone, dark = false) { Screen(search = fuelPricesSearchState) }

    @Test
    fun fuelPricesResultsPhoneDark() = capture("search-fuel-prices", Device.Phone, dark = true) { Screen(search = fuelPricesSearchState) }

    @Test
    fun fuelPricesResultsTabletLight() =
        capture("search-fuel-prices", Device.Tablet, dark = false) { Screen(search = fuelPricesSearchState) }

    @Test
    fun fuelPricesResultsTabletDark() = capture("search-fuel-prices", Device.Tablet, dark = true) { Screen(search = fuelPricesSearchState) }

    @Test
    fun fuelPricesResultsLargeFontPhoneLight() =
        capture("search-fuel-prices", Device.Phone, dark = false, largeFont = true) { Screen(search = fuelPricesSearchState) }

    @Test
    fun fuelPricesPagePhoneLight() = capture("place-fuel-prices", Device.Phone, dark = false) { Screen(page = fuelPricesPage) }

    @Test
    fun fuelPricesPagePhoneDark() = capture("place-fuel-prices", Device.Phone, dark = true) { Screen(page = fuelPricesPage) }

    @Test
    fun fuelPricesPageTabletLight() = capture("place-fuel-prices", Device.Tablet, dark = false) { Screen(page = fuelPricesPage) }

    @Test
    fun fuelPricesPageTabletDark() = capture("place-fuel-prices", Device.Tablet, dark = true) { Screen(page = fuelPricesPage) }

    @Test
    fun fuelPricesPageLargeFontPhoneLight() =
        capture("place-fuel-prices", Device.Phone, dark = false, largeFont = true) { Screen(page = fuelPricesPage) }

    @Test
    fun chargerLiveSearchPhoneLight() =
        capture("search-charger-live", Device.Phone, dark = false) {
            Screen(search = chargerLiveSearchState, searchClock = liveClock)
        }

    @Test
    fun chargerLiveSearchPhoneDark() =
        capture("search-charger-live", Device.Phone, dark = true) {
            Screen(search = chargerLiveSearchState, searchClock = liveClock)
        }

    @Test
    fun chargerLiveSearchTabletLight() =
        capture("search-charger-live", Device.Tablet, dark = false) {
            Screen(search = chargerLiveSearchState, searchClock = liveClock)
        }

    @Test
    fun chargerLiveSearchTabletDark() =
        capture("search-charger-live", Device.Tablet, dark = true) {
            Screen(search = chargerLiveSearchState, searchClock = liveClock)
        }

    @Test
    fun chargerLiveSearchLargeFontPhoneLight() =
        capture("search-charger-live", Device.Phone, dark = false, largeFont = true) {
            Screen(search = chargerLiveSearchState, searchClock = liveClock)
        }

    @Test
    fun chargerLivePagePhoneLight() = capture("place-charger-live", Device.Phone, dark = false) { Screen(page = chargerLivePage) }

    @Test
    fun chargerLivePagePhoneDark() = capture("place-charger-live", Device.Phone, dark = true) { Screen(page = chargerLivePage) }

    @Test
    fun chargerLivePageTabletLight() = capture("place-charger-live", Device.Tablet, dark = false) { Screen(page = chargerLivePage) }

    @Test
    fun chargerLivePageTabletDark() = capture("place-charger-live", Device.Tablet, dark = true) { Screen(page = chargerLivePage) }

    @Test
    fun chargerLivePageLargeFontPhoneLight() =
        capture("place-charger-live", Device.Phone, dark = false, largeFont = true) { Screen(page = chargerLivePage) }

    @Test
    fun chargerLiveOldPagePhoneLight() = capture("place-charger-live-old", Device.Phone, dark = false) { Screen(page = chargerLiveOldPage) }

    private val luMaxFuelMeta =
        FuelCountryMeta(
            country = "lu",
            sourceName = "STATEC Prix maxima des carburants",
            sourceUrl = "https://data.public.lu/fr/datasets/economie-totale-et-prix-prix-prix-de-lenergie/",
            rhythmHours = 24,
            priceRhythmHours = 720,
            fetchedAt = 1_796_996_400L,
            sourceUpdatedAt = 1_796_996_400L,
            stationCount = 0,
            file = "lu.json.gz",
        )

    private val luMaxFuelPage =
        fuelPage.copy(
            place =
                fuelPage.place.copy(
                    name = "Aral Kirchberg",
                    point = GeoPoint(49.6116, 6.1319),
                    address = "Avenue John F. Kennedy 24, Luxembourg",
                ),
            fuelPrices =
                FuelStationPrices(
                    FuelStation(
                        id = "max:lu",
                        country = "lu",
                        lat = 49.6116,
                        lon = 6.1319,
                        brand = "Aral",
                        prices =
                            listOf(
                                FuelPriceEntry(FuelGrade.Diesel, 1.745, updatedAtEpochSec = 1_796_996_000L),
                                FuelPriceEntry(FuelGrade.Petrol95, 1.583, updatedAtEpochSec = 1_796_996_000L),
                                FuelPriceEntry(FuelGrade.Petrol98, 1.702, updatedAtEpochSec = 1_796_996_000L),
                            ),
                    ),
                    luMaxFuelMeta,
                    isCountryMax = true,
                ),
        )

    @Test
    fun fuelMaxPricesPagePhoneLight() = capture("place-fuel-max-prices", Device.Phone, dark = false) { Screen(page = luMaxFuelPage) }

    @Test
    fun fuelMaxPricesPagePhoneDark() = capture("place-fuel-max-prices", Device.Phone, dark = true) { Screen(page = luMaxFuelPage) }

    @Test
    fun fuelMaxPricesPageTabletLight() = capture("place-fuel-max-prices", Device.Tablet, dark = false) { Screen(page = luMaxFuelPage) }

    @Test
    fun fuelMaxPricesPageLargeFontPhoneLight() =
        capture("place-fuel-max-prices", Device.Phone, dark = false, largeFont = true) { Screen(page = luMaxFuelPage) }
}
