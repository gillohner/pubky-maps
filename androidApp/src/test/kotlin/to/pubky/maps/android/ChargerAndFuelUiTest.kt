package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.fuel.FuelCountriesAnswer
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelPriceLookup
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.fuel.LoadedFuelCountry
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.ChargerConnectorAvailability
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.LiveChargerStatus
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.ResourceView
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.GuidanceSearchOverlay
import to.pubky.maps.routing.GuidanceSearchUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.AlongRouteController
import to.pubky.maps.search.AlongRouteSearch
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.InMemoryRecentSearchStore
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PinakesPlace
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.Space

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class ChargerAndFuelUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val berlin = GeoPoint(52.52, 13.405)

    private val chargingCategory =
        SearchCategory(
            tags = listOf(OsmTag("amenity", "charging_station")),
            kind = PlaceKind.Fuel,
            allowsUnnamed = true,
        )

    private fun chargingResult(
        id: Long,
        name: String,
        facts: Map<String, String>,
        askedPlugs: Boolean = false,
    ): SearchResult {
        val osm = OsmId(OsmType.Node, id)
        val ref =
            PlaceRef(
                uri = osm.url,
                name = name,
                point = GeoPoint(52.521, 13.406),
                osm = osm,
                source = PlaceSource.Map,
                category = "Charging station",
                facts = facts,
                askedPlugs = askedPlugs,
            )
        return SearchResult(
            place = ref,
            osmDetails = OsmDetails.from(facts),
            kind = PlaceKind.Fuel,
        )
    }

    @Test
    fun plugAndMinKwDropdownChipsInvokeFilterCallbacksAndReset() {
        val plugChanges = mutableListOf<String?>()
        val powerChanges = mutableListOf<Int?>()
        val results =
            listOf(
                chargingResult(
                    1L,
                    "Fastned Berlin",
                    mapOf(
                        "amenity" to "charging_station",
                        "operator" to "Fastned",
                        "socket:type2_combo" to "2",
                        "socket:type2_combo:output" to "300 kW",
                        "fee" to "yes",
                    ),
                ),
                chargingResult(
                    2L,
                    "Kiez Charger",
                    mapOf("amenity" to "charging_station"),
                    // From the charger search, which asks Overpass for plugs: none tagged is "Plug not known".
                    askedPlugs = true,
                ),
            )
        val filters = SearchFilters()
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            SearchState(
                                mode = SearchMode.Results,
                                query = "charging",
                                resultsQuery = "charging",
                                resultsCategory = chargingCategory,
                                resultsCategoryQuery = "charging",
                                results = results,
                                filters = filters,
                                overpass = SourceState.Answered,
                            ),
                            recents = emptyList(),
                            userLocation = berlin,
                            actions =
                                SearchActions(
                                    onChargerPlugChange = { plugChanges += it },
                                    onMinPowerKwChange = { powerChanges += it },
                                ),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        // Row shows socket summary and fee for Fastned, and "Plug not known" for Kiez Charger.
        compose.onNodeWithText("2× CCS 300\u00A0kW\u00A0· Paid", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Plug not known", substring = true).assertIsDisplayed()

        // Pick CCS from Plug dropdown.
        compose.onNodeWithText("Plug").performClick()
        compose.onNode(hasText("CCS") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(listOf("type2_combo"), plugChanges)

        // Pick 150+ kW from Min kW dropdown.
        compose.onNodeWithText("Min kW").performClick()
        compose.onNode(hasText("150+ kW") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(listOf(150), powerChanges)
    }

    @Test
    fun activeChargerFiltersCanBeClearedFromDropdownAndShowEmptyMessage() {
        val plugChanges = mutableListOf<String?>()
        val powerChanges = mutableListOf<Int?>()
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            SearchState(
                                mode = SearchMode.Results,
                                query = "charging",
                                resultsQuery = "charging",
                                resultsCategory = chargingCategory,
                                resultsCategoryQuery = "charging",
                                scope = SearchScope.ThisArea,
                                resultsViewKnown = true,
                                results = emptyList(),
                                filters = SearchFilters(chargerPlug = "type2_combo", minPowerKw = 300),
                                overpass = SourceState.Answered,
                                photon = SourceState.Answered,
                                pinakes = SourceState.Answered,
                            ),
                            recents = emptyList(),
                            userLocation = berlin,
                            actions =
                                SearchActions(
                                    onChargerPlugChange = { plugChanges += it },
                                    onMinPowerKwChange = { powerChanges += it },
                                ),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("No matching charging stations in this area").assertIsDisplayed()

        compose.onNodeWithText("CCS").performClick()
        compose.onNode(hasText("Any plug") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(listOf<String?>(null), plugChanges)

        compose.onNodeWithText("300+ kW").performClick()
        compose.onNode(hasText("Any power") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(listOf<Int?>(null), powerChanges)
    }

    @Test
    fun placePageShowsPlugNotKnownForUntaggedChargerAndFuelDetailsForFuelStation() {
        val unknownCharger =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/701",
                        name = "Pillar Charger",
                        point = berlin,
                        osm = OsmId(OsmType.Node, 701),
                        source = PlaceSource.Map,
                        category = "Charging station",
                        facts = mapOf("amenity" to "charging_station", "operator" to "Stadtwerke"),
                        // Read from a source that asks for plugs, so no socket tag means "Plug not known".
                        askedPlugs = true,
                    ),
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(unknownCharger, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("Plug not known").assertIsDisplayed()
        compose.onNodeWithText("Run by Stadtwerke").assertIsDisplayed()
    }

    @Test
    fun photonNameSearchWithoutOsmFactsDoesNotShowPlugNotKnown() {
        val barePhotonResult =
            chargingResult(
                3L,
                "Fastned Bare",
                emptyMap(),
            ).let {
                SearchResult(
                    place = it.place.copy(facts = emptyMap(), source = PlaceSource.Photon),
                    osmDetails = null,
                    kind = it.kind,
                )
            }
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            SearchState(
                                mode = SearchMode.Results,
                                query = "Fastned",
                                resultsQuery = "Fastned",
                                results = listOf(barePhotonResult),
                                photon = SourceState.Answered,
                                pinakes = SourceState.Answered,
                            ),
                            recents = emptyList(),
                            userLocation = berlin,
                            actions = SearchActions(),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("Fastned Bare").assertIsDisplayed()
        compose.onNodeWithText("Plug not known", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Plug").assertDoesNotExist()
    }

    @Test
    fun filterWithOneMatchAndThreeUnknownShowsLineAndTapRevealsUnknownAfterMatch() {
        val view = GeoBox(west = 13.38, south = 52.50, east = 13.43, north = 52.54)
        val area = SearchArea(berlin, zoom = 14.0, halfDiagonalMeters = 1_500.0, view = view)
        val overpassPlaces =
            listOf(
                OfflinePlace(
                    name = "Ionity Match",
                    osm = OsmId(OsmType.Node, 501),
                    key = "amenity",
                    value = "charging_station",
                    category = "Charging station",
                    point = GeoPoint(52.521, 13.405),
                    facts =
                        mapOf(
                            "amenity" to "charging_station",
                            "socket:type2_combo" to "4",
                            "socket:type2_combo:output" to "350 kW",
                        ),
                ),
                OfflinePlace(
                    name = "Unknown Charger 1",
                    osm = OsmId(OsmType.Node, 502),
                    key = "amenity",
                    value = "charging_station",
                    category = "Charging station",
                    point = GeoPoint(52.522, 13.405),
                    facts = mapOf("amenity" to "charging_station"),
                ),
                OfflinePlace(
                    name = "Unknown Charger 2",
                    osm = OsmId(OsmType.Node, 503),
                    key = "amenity",
                    value = "charging_station",
                    category = "Charging station",
                    point = GeoPoint(52.523, 13.405),
                    facts = mapOf("amenity" to "charging_station"),
                ),
                OfflinePlace(
                    name = "Unknown Charger 3",
                    osm = OsmId(OsmType.Node, 504),
                    key = "amenity",
                    value = "charging_station",
                    category = "Charging station",
                    point = GeoPoint(52.524, 13.405),
                    facts = mapOf("amenity" to "charging_station"),
                ),
            )
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.example")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.example")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ) = SourceAnswer.Answered(overpassPlaces, "https://ovp.example")
            }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val controller =
                remember {
                    SearchController(search, InMemoryRecentSearchStore(), scope, io = Dispatchers.Unconfined).apply {
                        startEditing()
                        onQueryChange("charging", area)
                        submit(area)
                    }
                }
            val state by controller.state.collectAsState()
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            state,
                            recents = emptyList(),
                            userLocation = berlin,
                            actions =
                                SearchActions(
                                    onChargerPlugChange = controller::setChargerPlug,
                                    onMinPowerKwChange = controller::setMinPowerKw,
                                    onShowUnknownChargers = controller::showUnknownChargers,
                                ),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Plug").performClick()
        compose.onNode(hasText("CCS") and hasAnyAncestor(isPopup())).performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Ionity Match").assertIsDisplayed()
        compose.onNodeWithText("Unknown Charger 1").assertDoesNotExist()
        compose.onNodeWithText("3 more without plug or power data").assertIsDisplayed().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Ionity Match").assertIsDisplayed()
        compose.onNodeWithText("Unknown Charger 1").assertIsDisplayed()
        compose.onNodeWithText("Unknown Charger 2").assertIsDisplayed()
        compose.onNodeWithText("Unknown Charger 3").assertIsDisplayed()
        compose.onNodeWithText("3 more without plug or power data").assertDoesNotExist()
    }

    @Test
    fun filterWithZeroMatchesAndPinakesUnreachableShowsEmptyFilterBeforePinakesNotice() {
        val view = GeoBox(west = 13.38, south = 52.50, east = 13.43, north = 52.54)
        val area = SearchArea(berlin, zoom = 14.0, halfDiagonalMeters = 1_500.0, view = view)
        val unknownPlaces =
            (1..3).map { i ->
                OfflinePlace(
                    name = "Unknown Charger $i",
                    osm = OsmId(OsmType.Node, 600L + i),
                    key = "amenity",
                    value = "charging_station",
                    category = "Charging station",
                    point = GeoPoint(52.52 + i * 0.001, 13.405),
                    facts = mapOf("amenity" to "charging_station"),
                )
            }
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.example")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Unreachable

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ) = SourceAnswer.Answered(unknownPlaces, "https://ovp.example")
            }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val controller =
                remember {
                    SearchController(search, InMemoryRecentSearchStore(), scope, io = Dispatchers.Unconfined).apply {
                        startEditing()
                        onQueryChange("charging", area)
                        submit(area)
                    }
                }
            val state by controller.state.collectAsState()
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            state,
                            recents = emptyList(),
                            userLocation = berlin,
                            actions =
                                SearchActions(
                                    onChargerPlugChange = controller::setChargerPlug,
                                    onMinPowerKwChange = controller::setMinPowerKw,
                                    onShowUnknownChargers = controller::showUnknownChargers,
                                ),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Plug").performClick()
        compose.onNode(hasText("CCS") and hasAnyAncestor(isPopup())).performClick()
        compose.waitForIdle()

        compose.onNodeWithText("No charging stations match your plug or power filter").assertIsDisplayed()
        compose.onNodeWithText("Pubky places are not answering").assertDoesNotExist()
        compose.onNodeWithText("3 more without plug or power data").assertIsDisplayed().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Unknown Charger 1").assertIsDisplayed()
        compose.onNodeWithText("Unknown Charger 2").assertIsDisplayed()
        compose.onNodeWithText("Unknown Charger 3").assertIsDisplayed()
    }

    @Test
    fun placePageDoesNotShowPlugNotKnownForOldOfflineAreaWithoutPlugQuery() {
        val oldAreaCharger =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/702",
                        name = "Old Area Charger",
                        point = berlin,
                        osm = OsmId(OsmType.Node, 702),
                        source = PlaceSource.Map,
                        category = "Charging station",
                    ),
                keptDetails =
                    KeptDetails(
                        facts = mapOf("opening_hours" to "24/7", "operator" to "Stadtwerke"),
                        fetchedAt = 1_796_000_000_000,
                        askedPlugs = false,
                    ),
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(oldAreaCharger, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("Run by Stadtwerke").assertIsDisplayed()
        compose.onNodeWithText("Plug not known").assertDoesNotExist()
    }

    @Test
    fun placePageShowsVegetarianAndFeeRowsTogether() {
        val placeWithVegAndFee =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/703",
                        name = "Green Stop",
                        point = berlin,
                        osm = OsmId(OsmType.Node, 703),
                        source = PlaceSource.Map,
                        facts = mapOf("diet:vegetarian" to "yes", "fee" to "yes", "payment:cash" to "yes"),
                    ),
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(placeWithVegAndFee, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("Vegetarian options").assertIsDisplayed()
        compose.onNodeWithText("Paid").assertIsDisplayed()
        compose.onNodeWithText("Accepts Cash").assertIsDisplayed()
    }

    @Test
    fun fuelPageDisplaysMatchedLivePricesWithOldBadgeAndSourceLink() {
        val openedUrls = mutableListOf<String>()
        val frMeta =
            FuelCountryMeta(
                country = "fr",
                sourceName = "Prix des carburants (data.economie.gouv.fr)",
                sourceUrl = "https://www.prix-carburants.gouv.fr/",
                rhythmHours = 6,
                priceRhythmHours = 24,
                fetchedAt = 1_796_996_400L, // 1h before fixedPlaceContext().nowMillis
                file = "fr.json.gz",
            )
        val station =
            FuelStation(
                id = "75001001",
                country = "fr",
                lat = 48.8566,
                lon = 2.3522,
                brand = "TotalEnergies",
                name = "Relais Rivoli",
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Diesel, 1.649, updatedAtEpochSec = 1_796_996_000L),
                        FuelPriceEntry(FuelGrade.E10, 1.739, updatedAtEpochSec = 1_796_800_000L), // older than 24h -> Old
                    ),
            )
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/801",
                        name = "TotalEnergies",
                        point = GeoPoint(48.8566, 2.3522),
                        osm = OsmId(OsmType.Node, 801),
                        source = PlaceSource.Map,
                        address = "Rue de Rivoli 12, Paris",
                        category = "Petrol station",
                    ),
                loading = emptySet(),
                fuelPrices = FuelStationPrices(station, frMeta),
            )
        val actions = signedOutActions.copy(onOpenLink = { openedUrls += it })
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(page, fixedPlaceContext(), actions = actions, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("Fuel prices").assertIsDisplayed()
        compose.onNodeWithText("€1.649/L").assertIsDisplayed()
        compose.onNodeWithText("€1.739/L").assertIsDisplayed()
        compose.onNodeWithText("Old").assertIsDisplayed()
        compose.onNodeWithText("Source: Prix des carburants (data.economie.gouv.fr)").performClick()
        assertEquals(listOf("https://www.prix-carburants.gouv.fr/"), openedUrls)
    }

    @Test
    fun danishFuelPageDisplaysDkkPricesAndLegalSourceLink() {
        val openedUrls = mutableListOf<String>()
        val dkMeta =
            FuelCountryMeta(
                country = "dk",
                sourceName = "OK, Shell & Q8/F24 (BEK 1351/2025)",
                sourceUrl = "https://www.retsinformation.dk/eli/lta/2025/1351",
                currency = "DKK",
                rhythmHours = 24,
                priceRhythmHours = 168,
                fetchedAt = 1_796_996_400L,
                file = "dk.json.gz",
            )
        val station =
            FuelStation(
                id = "ok:1033",
                country = "dk",
                lat = 55.74512,
                lon = 12.48533,
                brand = "OK",
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Diesel, 14.49, updatedAtEpochSec = 1_796_996_000L, currency = "DKK"),
                        FuelPriceEntry(FuelGrade.Petrol95, 13.49, updatedAtEpochSec = 1_796_996_000L, currency = "DKK"),
                    ),
            )
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/27132331",
                        name = "OK",
                        point = GeoPoint(55.74512, 12.48533),
                        osm = OsmId(OsmType.Node, 27132331),
                        source = PlaceSource.Map,
                        address = "Buddinge Hovedgade 125, 2860 Søborg",
                        category = "Petrol station",
                    ),
                loading = emptySet(),
                fuelPrices = FuelStationPrices(station, dkMeta),
            )
        val actions = signedOutActions.copy(onOpenLink = { openedUrls += it })
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(page, fixedPlaceContext(), actions = actions, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("Fuel prices").assertIsDisplayed()
        compose.onNodeWithText("14.49\u00A0kr/L").assertIsDisplayed()
        compose.onNodeWithText("13.49\u00A0kr/L").assertIsDisplayed()
        compose.onNodeWithText("Source: OK, Shell & Q8/F24 (BEK 1351/2025)").performClick()
        assertEquals(listOf("https://www.retsinformation.dk/eli/lta/2025/1351"), openedUrls)
    }

    @Test
    fun icelandicFuelPageDisplaysIskPricesAndGasvaktinSourceLink() {
        val openedUrls = mutableListOf<String>()
        val isMeta =
            FuelCountryMeta(
                country = "is",
                sourceName = "Gasvaktin",
                sourceUrl = "https://gasvaktin.is/",
                currency = "ISK",
                rhythmHours = 96,
                priceRhythmHours = 168,
                fetchedAt = 1_798_620_122L,
                sourceUpdatedAt = 1_798_538_414L,
                file = "is.json.gz",
            )
        val station =
            FuelStation(
                id = "ao_000",
                country = "is",
                lat = 65.69913,
                lon = -18.13523,
                brand = "Atlantsolía",
                name = "Baldursnes Akureyri",
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Diesel, 300.9, updatedAtEpochSec = 1_798_538_414L, currency = "ISK"),
                        FuelPriceEntry(FuelGrade.Petrol95, 232.1, updatedAtEpochSec = 1_798_538_414L, currency = "ISK"),
                    ),
            )
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/6010",
                        name = "Atlantsolía",
                        point = GeoPoint(65.69913, -18.13523),
                        osm = OsmId(OsmType.Node, 6010),
                        source = PlaceSource.Map,
                        address = "Baldursnes, Akureyri",
                        category = "Petrol station",
                    ),
                loading = emptySet(),
                fuelPrices = FuelStationPrices(station, isMeta),
            )
        val actions = signedOutActions.copy(onOpenLink = { openedUrls += it })
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(page, fixedPlaceContext(), actions = actions, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("Fuel prices").assertIsDisplayed()
        compose.onNodeWithText("300.9\u00A0ISK/L").assertIsDisplayed()
        compose.onNodeWithText("232.1\u00A0ISK/L").assertIsDisplayed()
        compose.onNodeWithText("Source: Gasvaktin").performClick()
        assertEquals(listOf("https://gasvaktin.is/"), openedUrls)
    }

    @Test
    fun westernAustraliaFuelPageDisplaysAudPricesPetrol91AndFuelWatchSourceLink() {
        val openedUrls = mutableListOf<String>()
        val auMeta =
            FuelCountryMeta(
                country = "au",
                sourceName = "FuelWatch",
                sourceUrl = "https://www.fuelwatch.wa.gov.au/",
                currency = "AUD",
                rhythmHours = 24,
                priceRhythmHours = 24,
                fetchedAt = 1_798_664_435L,
                sourceUpdatedAt = 1_798_664_435L,
                file = "au.json.gz",
            )
        val station =
            FuelStation(
                id = "wa-111111111111",
                country = "au",
                lat = -31.955,
                lon = 115.860,
                brand = "Reddy Express",
                name = "Shell Reddy Express Perth",
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Petrol91, 1.677, updatedAtEpochSec = 1_798_664_435L, currency = "AUD"),
                        FuelPriceEntry(FuelGrade.Diesel, 2.027, updatedAtEpochSec = 1_798_664_435L, currency = "AUD"),
                    ),
            )
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/7010",
                        name = "Shell Express",
                        point = GeoPoint(-31.955, 115.860),
                        osm = OsmId(OsmType.Node, 7010),
                        source = PlaceSource.Map,
                        address = "100 Sample Hwy, Perth",
                        category = "Petrol station",
                    ),
                loading = emptySet(),
                fuelPrices = FuelStationPrices(station, auMeta),
            )
        val actions = signedOutActions.copy(onOpenLink = { openedUrls += it })
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(page, fixedPlaceContext(), actions = actions, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("Fuel prices").assertIsDisplayed()
        compose.onNodeWithText("Petrol 91").assertIsDisplayed()
        compose.onNodeWithText("A$1.677/L").assertIsDisplayed()
        compose.onNodeWithText("A$2.027/L").assertIsDisplayed()
        compose.onNodeWithText("Source: FuelWatch").performClick()
        assertEquals(listOf("https://www.fuelwatch.wa.gov.au/"), openedUrls)
    }

    @Test
    fun mexicoFuelPageDisplaysMxnPricesPetrol87AndCreSourceLink() {
        val openedUrls = mutableListOf<String>()
        val mxMeta =
            FuelCountryMeta(
                country = "mx",
                sourceName = "Comisión Reguladora de Energía",
                sourceUrl = "https://www.gob.mx/cre",
                currency = "MXN",
                rhythmHours = 24,
                priceRhythmHours = 168,
                fetchedAt = 1_798_682_404L,
                sourceUpdatedAt = 1_798_682_404L,
                file = "mx.json.gz",
            )
        val station =
            FuelStation(
                id = "cre-2039",
                country = "mx",
                lat = 19.38992,
                lon = -99.17508,
                name = "INN NUEVA YORK S.A. DE C.V.",
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Petrol87, 23.99, updatedAtEpochSec = 1_798_682_404L, currency = "MXN"),
                        FuelPriceEntry(FuelGrade.Petrol91, 26.49, updatedAtEpochSec = 1_798_682_404L, currency = "MXN"),
                        FuelPriceEntry(FuelGrade.Diesel, 25.89, updatedAtEpochSec = 1_798_682_404L, currency = "MXN"),
                    ),
            )
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/473196181",
                        name = "Pemex",
                        point = GeoPoint(19.38992, -99.17508),
                        osm = OsmId(OsmType.Node, 473196181),
                        source = PlaceSource.Map,
                        address = "Av. Insurgentes Sur, Ciudad de México",
                        category = "Petrol station",
                    ),
                loading = emptySet(),
                fuelPrices = FuelStationPrices(station, mxMeta),
            )
        val actions = signedOutActions.copy(onOpenLink = { openedUrls += it })
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(page, fixedPlaceContext(), actions = actions, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("Fuel prices").assertIsDisplayed()
        compose.onNodeWithText("Petrol 87").assertIsDisplayed()
        compose.onNodeWithText("MX$23.99/L").assertIsDisplayed()
        compose.onNodeWithText("MX$26.49/L").assertIsDisplayed()
        compose.onNodeWithText("MX$25.89/L").assertIsDisplayed()
        compose.onNodeWithText("Source: Comisión Reguladora de Energía").performClick()
        assertEquals(listOf("https://www.gob.mx/cre"), openedUrls)
    }

    @Test
    fun luxembourgMaxFuelPricesShowAtMostInSearchAndPlacePage() {
        val openedUrls = mutableListOf<String>()
        val luMeta =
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
        val prices =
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
                        ),
                ),
                luMeta,
                isCountryMax = true,
            )
        val searchState =
            SearchState(
                mode = SearchMode.Results,
                query = "fuel",
                resultsQuery = "fuel",
                results =
                    listOf(
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "https://www.openstreetmap.org/node/9001",
                                    name = "Aral Luxembourg",
                                    point = GeoPoint(49.6116, 6.1319),
                                    osm = OsmId(OsmType.Node, 9001),
                                    source = PlaceSource.Map,
                                    address = "Route d'Arlon 12, Luxembourg",
                                    category = "Petrol station",
                                ),
                            kind = PlaceKind.Fuel,
                            fuelPrices = prices,
                        ),
                    ),
                overpass = SourceState.Answered,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        val page =
            PlacePageState(
                place = searchState.results[0].place,
                loading = emptySet(),
                fuelPrices = prices,
            )
        val actions = signedOutActions.copy(onOpenLink = { openedUrls += it })
        var showPlace by mutableStateOf(false)
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        if (showPlace) {
                            null
                        } else {
                            MapSearch(
                                searchState,
                                recents = emptyList(),
                                userLocation = GeoPoint(49.6116, 6.1319),
                                actions = SearchActions(),
                            )
                        },
                    placePage =
                        if (showPlace) {
                            placeSlot(page, fixedPlaceContext(), actions = actions, stop = SheetStop.Full)
                        } else {
                            null
                        },
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("At most: Diesel €1.745\u00A0· Petrol 95 €1.583").assertIsDisplayed()
        showPlace = true
        compose.waitForIdle()
        compose.onNodeWithText("at most €1.745/L").assertIsDisplayed()
        compose.onNodeWithText("at most €1.583/L").assertIsDisplayed()
        compose.onNodeWithText("Legal maximum\u00A0· Updated", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Source: STATEC Prix maxima des carburants").performClick()
        assertEquals(listOf("https://data.public.lu/fr/datasets/economie-totale-et-prix-prix-prix-de-lenergie/"), openedUrls)
    }

    @Test
    fun taiwanListFuelPricesShowListPrefixAndReferencePriceWithoutAtMost() {
        val openedUrls = mutableListOf<String>()
        val twMeta =
            FuelCountryMeta(
                country = "tw",
                sourceName = "CPC Corporation, Taiwan",
                sourceUrl = "https://www.cpc.com.tw/",
                currency = "TWD",
                rhythmHours = 24,
                priceRhythmHours = 192,
                fetchedAt = 1_798_934_400L,
                sourceUpdatedAt = 1_798_934_400L,
                stationCount = 0,
                file = "tw.json.gz",
            )
        val prices =
            FuelStationPrices(
                FuelStation(
                    id = "list:tw",
                    country = "tw",
                    lat = 25.0330,
                    lon = 121.5654,
                    brand = "CPC",
                    prices =
                        listOf(
                            FuelPriceEntry(FuelGrade.Diesel, 29.9, updatedAtEpochSec = 1_798_387_200L, currency = "TWD"),
                            FuelPriceEntry(FuelGrade.Petrol92, 31.2, updatedAtEpochSec = 1_798_387_200L, currency = "TWD"),
                            FuelPriceEntry(FuelGrade.Petrol95, 32.7, updatedAtEpochSec = 1_798_387_200L, currency = "TWD"),
                        ),
                ),
                twMeta,
                isCountryList = true,
            )
        val searchState =
            SearchState(
                mode = SearchMode.Results,
                query = "petrol 92",
                resultsQuery = "petrol 92",
                activeFuelGrade = FuelGrade.Petrol92,
                results =
                    listOf(
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "https://www.openstreetmap.org/node/910001",
                                    name = "CPC Taipei Station",
                                    point = GeoPoint(25.0330, 121.5654),
                                    osm = OsmId(OsmType.Node, 910001),
                                    source = PlaceSource.Map,
                                    address = "Section 5, Xinyi Rd, Taipei",
                                    category = "Petrol station",
                                ),
                            kind = PlaceKind.Fuel,
                            fuelPrices = prices,
                        ),
                    ),
                overpass = SourceState.Answered,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        val page =
            PlacePageState(
                place = searchState.results[0].place,
                loading = emptySet(),
                fuelPrices = prices,
            )
        val actions = signedOutActions.copy(onOpenLink = { openedUrls += it })
        var showPlace by mutableStateOf(false)
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        if (showPlace) {
                            null
                        } else {
                            MapSearch(
                                searchState,
                                recents = emptyList(),
                                userLocation = GeoPoint(25.0330, 121.5654),
                                actions = SearchActions(),
                            )
                        },
                    placePage =
                        if (showPlace) {
                            placeSlot(page, fixedPlaceContext(), actions = actions, stop = SheetStop.Full)
                        } else {
                            null
                        },
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("CPC list: Petrol 92 NT$31.20\u00A0· Diesel NT$29.90").assertIsDisplayed()
        showPlace = true
        compose.waitForIdle()
        compose.onNodeWithText("Petrol 92").assertIsDisplayed()
        compose.onNodeWithText("NT$31.20/L").assertIsDisplayed()
        compose.onNodeWithText("NT$29.90/L").assertIsDisplayed()
        compose.onNodeWithText("at most", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Legal maximum", substring = true).assertDoesNotExist()
        compose.onNodeWithText("CPC reference price\u00A0· Updated", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Source: CPC Corporation, Taiwan").performClick()
        assertEquals(listOf("https://www.cpc.com.tw/"), openedUrls)
    }

    @Test
    fun nonCpcTaiwanStationShowsNoFuelPriceAndNoMissingPriceNotice() {
        val formosaPlace =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/910002",
                name = "Formosa Xinyi",
                point = GeoPoint(25.0335, 121.5660),
                osm = OsmId(OsmType.Node, 910002),
                source = PlaceSource.Map,
                address = "Section 5, Xinyi Rd, Taipei",
                category = "Petrol station",
                facts = mapOf("amenity" to "fuel", "brand" to "Formosa"),
            )
        val searchState =
            SearchState(
                mode = SearchMode.Results,
                query = "fuel",
                resultsQuery = "fuel",
                results = listOf(SearchResult(place = formosaPlace, kind = PlaceKind.Fuel, fuelPrices = null)),
                overpass = SourceState.Answered,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        val page = PlacePageState(place = formosaPlace, loading = emptySet(), fuelPrices = null)
        var showPlace by mutableStateOf(false)
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        if (showPlace) {
                            null
                        } else {
                            MapSearch(
                                searchState,
                                recents = emptyList(),
                                userLocation = GeoPoint(25.0335, 121.5660),
                                actions = SearchActions(),
                            )
                        },
                    placePage =
                        if (showPlace) {
                            placeSlot(page, fixedPlaceContext(), actions = signedOutActions, stop = SheetStop.Full)
                        } else {
                            null
                        },
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("Formosa Xinyi").assertIsDisplayed()
        compose.onNodeWithText("CPC", substring = true).assertDoesNotExist()
        compose.onNodeWithText("List:", substring = true).assertDoesNotExist()
        showPlace = true
        compose.waitForIdle()
        compose.onNodeWithText("Formosa Xinyi").assertIsDisplayed()
        compose.onNodeWithText("Fuel prices").assertDoesNotExist()
        compose.onNodeWithText("CPC", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Reference price", substring = true).assertDoesNotExist()
        compose.onNodeWithText("no price", substring = true, ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("missing", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun standaloneFuelStationShowsPricesAndHidesOsmWriteActions() {
        val esMeta =
            FuelCountryMeta(
                country = "es",
                sourceName = "Ministerio para la Transición Ecológica",
                sourceUrl = "https://geoportalgasolineras.es/",
                rhythmHours = 6,
                priceRhythmHours = 24,
                fetchedAt = 1_796_996_400L,
                file = "es.json.gz",
            )
        val station =
            FuelStation(
                id = "4375",
                country = "es",
                lat = 40.4168,
                lon = -3.7038,
                brand = "REPSOL",
                address = "Paseo del Prado 10",
                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.539, updatedAtEpochSec = 1_796_996_000L)),
            )
        val page =
            PlacePageState(
                place = station.toPlaceRef(),
                loading = emptySet(),
                fuelPrices = FuelStationPrices(station, esMeta),
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage =
                        placeSlot(
                            page,
                            fixedPlaceContext(),
                            actions = signedOutActions.copy(onReportProblem = {}),
                            stop = SheetStop.Full,
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("Fuel prices").assertIsDisplayed()
        compose.onNodeWithText("€1.539/L").assertIsDisplayed()
        compose.onAllNodesWithText("Report a map problem").assertCountEquals(0)
        compose.onAllNodesWithText("Correct this place").assertCountEquals(0)
    }

    @Test
    fun fuelStationWithoutPriceShowsNoFuelPriceSection() {
        val noPricePage =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/802",
                        name = "ENEOS Tokyo",
                        point = GeoPoint(35.6762, 139.6503),
                        osm = OsmId(OsmType.Node, 802),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel"),
                    ),
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(noPricePage, fixedPlaceContext(), stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("ENEOS Tokyo").assertIsDisplayed()
        compose.onAllNodesWithText("Fuel prices").assertCountEquals(0)
    }

    @Test
    fun fuelSearchOffersCheapestToggleGradeFilterAndKeepsStationsWhenSourceFails() {
        val paris = GeoPoint(48.8566, 2.3522)
        val area = SearchArea(paris, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = GeoBox(2.32, 48.84, 2.38, 48.87))
        val s1 =
            OfflinePlace(
                osm = OsmId(OsmType.Node, 901),
                name = "Pricier Station",
                point = paris,
                category = "Petrol station",
                key = "amenity",
                value = "fuel",
                facts = mapOf("amenity" to "fuel"),
            )
        val s2 =
            OfflinePlace(
                osm = OsmId(OsmType.Node, 902),
                name = "Budget Fuel",
                point = GeoPoint(48.862, 2.3522),
                category = "Petrol station",
                key = "amenity",
                value = "fuel",
                facts = mapOf("amenity" to "fuel"),
            )
        val frMeta =
            FuelCountryMeta(
                country = "fr",
                sourceName = "Prix des carburants (data.economie.gouv.fr)",
                sourceUrl = "https://www.prix-carburants.gouv.fr/",
                rhythmHours = 6,
                priceRhythmHours = 24,
                fetchedAt = 1_796_996_400L,
                file = "fr.json.gz",
            )
        var fuelFail = false
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.example")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "https://pinakes.example")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ) = SourceAnswer.Answered(listOf(s1, s2), "https://ovp.example")
            }
        val fuelLookup =
            object : FuelPriceLookup {
                override suspend fun countriesForArea(area: SearchArea) = listOf("fr")

                override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("fr")

                override suspend fun loadCountries(countries: List<String>) =
                    if (fuelFail) {
                        FuelCountriesAnswer()
                    } else {
                        FuelCountriesAnswer(
                            mapOf(
                                "fr" to
                                    LoadedFuelCountry(
                                        frMeta,
                                        listOf(
                                            FuelStation(
                                                "f1",
                                                "fr",
                                                s1.point.lat,
                                                s1.point.lon,
                                                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.949)),
                                            ),
                                            FuelStation(
                                                "f2",
                                                "fr",
                                                s2.point.lat,
                                                s2.point.lon,
                                                prices =
                                                    listOf(
                                                        FuelPriceEntry(FuelGrade.Diesel, 1.599),
                                                        FuelPriceEntry(FuelGrade.E10, 1.689),
                                                    ),
                                            ),
                                        ),
                                    ),
                            ),
                        )
                    }

                override suspend fun lookupForPlace(place: PlaceRef) = null
            }
        lateinit var searchController: SearchController
        compose.setContent {
            val scope = rememberCoroutineScope()
            val controller =
                remember {
                    SearchController(
                        search,
                        InMemoryRecentSearchStore(),
                        scope,
                        fuelPrices = fuelLookup,
                        io = Dispatchers.Unconfined,
                    ).apply {
                        searchKind(
                            to.pubky.maps.search
                                .SearchGridKind("Petrol stations"),
                            area,
                        )
                    }
                }.also { searchController = it }
            val state by controller.state.collectAsState()
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            state,
                            recents = emptyList(),
                            userLocation = paris,
                            actions =
                                SearchActions(
                                    onToggleCheapestFuel = controller::toggleCheapestFuel,
                                    onFuelGradeChange = controller::setFuelGrade,
                                    onSearchThisArea = { controller.searchThisArea(area) },
                                ),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Cheapest").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Budget Fuel").assertIsDisplayed()
        compose.onNodeWithText("Diesel €1.599", substring = true).assertIsDisplayed()

        compose.onNodeWithText("Diesel").performClick()
        compose.onNode(hasText("E10") and hasAnyAncestor(isPopup())).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("E10 €1.689", substring = true).assertIsDisplayed()

        fuelFail = true
        compose.runOnUiThread {
            searchController.mapMovedByUser()
            searchController.searchThisArea(area)
        }
        compose.waitForIdle()
        compose.onNodeWithText("Budget Fuel").assertIsDisplayed()
        compose.onNodeWithText("Fuel prices are not answering").assertDoesNotExist()
    }

    @Test
    fun fuelPageRejectsUnsafeSourceUrlScheme() {
        val openedUrls = mutableListOf<String>()
        val unsafeMeta =
            FuelCountryMeta(
                country = "hr",
                sourceName = "Untrusted Feed",
                sourceUrl = "intent://scan/#Intent;scheme=zxing;end",
                rhythmHours = 48,
                priceRhythmHours = 168,
                fetchedAt = 1_796_996_400L,
                file = "hr.json.gz",
            )
        val station =
            FuelStation(
                id = "1",
                country = "hr",
                lat = 45.8150,
                lon = 15.9819,
                brand = "INA",
                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.499, updatedAtEpochSec = 1_796_996_000L)),
            )
        val page =
            PlacePageState(
                place = station.toPlaceRef(),
                loading = emptySet(),
                fuelPrices = FuelStationPrices(station, unsafeMeta),
            )
        val actions = signedOutActions.copy(onOpenLink = { openedUrls += it })
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(page, fixedPlaceContext(), actions = actions, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("Source: Untrusted Feed").assertIsDisplayed().performClick()
        assertEquals(emptyList<String>(), openedUrls)
    }

    @Test
    fun searchRowWithFuelPricesOmitsDuplicateFuelNamesWhileKeepingPayment() {
        val paris = GeoPoint(48.8566, 2.3522)
        val frMeta =
            FuelCountryMeta(
                country = "fr",
                sourceName = "Prix des carburants",
                sourceUrl = "https://www.prix-carburants.gouv.fr/",
                rhythmHours = 6,
                priceRhythmHours = 24,
                fetchedAt = 1_796_996_400L,
                file = "fr-12345678.json.gz",
            )
        val station =
            FuelStation(
                id = "75001001",
                country = "fr",
                lat = paris.lat,
                lon = paris.lon,
                brand = "TotalEnergies",
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Diesel, 1.649, updatedAtEpochSec = 1_796_996_000L, selfServe = true),
                        FuelPriceEntry(FuelGrade.E10, 1.729, updatedAtEpochSec = 1_796_996_000L, selfServe = true),
                    ),
            )
        val rowResult =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/301",
                        name = "TotalEnergies Rivoli",
                        point = paris,
                        osm = OsmId(OsmType.Node, 301),
                        source = PlaceSource.Map,
                        address = "Rue de Rivoli 12, Paris",
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "fuel:diesel" to "yes", "fuel:e10" to "yes", "payment:cards" to "yes"),
                    ),
                osmDetails =
                    OsmDetails.from(
                        mapOf("amenity" to "fuel", "fuel:diesel" to "yes", "fuel:e10" to "yes", "payment:cards" to "yes"),
                    ),
                kind = PlaceKind.Fuel,
                fuelPrices = FuelStationPrices(station, frMeta),
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            SearchState(
                                mode = SearchMode.Results,
                                query = "Petrol stations",
                                resultsQuery = "Petrol stations",
                                results = listOf(rowResult),
                                overpass = SourceState.Answered,
                            ),
                            recents = emptyList(),
                            userLocation = paris,
                            actions = SearchActions(),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("Diesel €1.649\u00A0· E10 €1.729", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cards").assertIsDisplayed()
        compose.onAllNodesWithText("Diesel, E10", substring = true).assertCountEquals(0)
    }

    @Test
    fun placePageKeepsFreshUpdatedLineWhenOnlyOneGradeIsOld() {
        val paris = GeoPoint(48.8566, 2.3522)
        val frMeta =
            FuelCountryMeta(
                country = "fr",
                sourceName = "Prix des carburants",
                sourceUrl = "https://www.prix-carburants.gouv.fr/",
                rhythmHours = 6,
                priceRhythmHours = 24,
                fetchedAt = 1_796_996_400L,
                file = "fr-12345678.json.gz",
            )
        val station =
            FuelStation(
                id = "75001001",
                country = "fr",
                lat = paris.lat,
                lon = paris.lon,
                brand = "TotalEnergies",
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Diesel, 1.649, updatedAtEpochSec = 1_796_996_000L, selfServe = true),
                        FuelPriceEntry(FuelGrade.E10, 1.729, updatedAtEpochSec = 1_796_996_000L, selfServe = true),
                        FuelPriceEntry(FuelGrade.Petrol98, 1.839, updatedAtEpochSec = 1_796_800_000L, selfServe = false),
                    ),
            )
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/301",
                        name = "TotalEnergies Rivoli",
                        point = paris,
                        osm = OsmId(OsmType.Node, 301),
                        source = PlaceSource.Map,
                        address = "Rue de Rivoli 12, Paris",
                        category = "Petrol station",
                    ),
                loading = emptySet(),
                fuelPrices = FuelStationPrices(station, frMeta),
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(page, fixedPlaceContext(), stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("Old").assertIsDisplayed()
        compose.onAllNodesWithText("Old\u00A0·", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Updated ", substring = true).assertIsDisplayed()
    }

    @Test
    fun searchShowsAvailableNowChipLiveAvailabilityAndEmptyStatus() {
        val nowClock = zurichClock(LocalDateTime(LocalDate(2026, 12, 10), LocalTime(10, 0)))
        val nowMs = nowClock.now.toEpochMilliseconds()
        val amsterdam = GeoPoint(52.3702, 4.9002)
        val liveAllego =
            LiveChargerStatus(
                stationId = "NL-ALL-001",
                point = amsterdam,
                operator = "Allego",
                address = "Damrak 1",
                connectors =
                    listOf(
                        ChargerConnectorAvailability("type2_combo", "CCS", total = 2, available = 1, powerKw = 180.0),
                        ChargerConnectorAvailability("type2", "Type 2", total = 4, available = 2, powerKw = 22.1),
                    ),
                fetchedAtMs = nowMs - 4 * 60_000L,
            )
        val staleFastned =
            LiveChargerStatus(
                stationId = "NL-FAS-002",
                point = GeoPoint(52.3712, 4.9022),
                operator = "Fastned",
                address = "Prins Hendrikkade 2",
                connectors =
                    listOf(
                        ChargerConnectorAvailability("type2_combo", "CCS", total = 4, available = 0, powerKw = 300.0),
                    ),
                fetchedAtMs = nowMs - 45 * 60_000L,
            )
        val chargingCategory =
            SearchCategory(
                tags = listOf(OsmTag("amenity", "charging_station")),
                kind = PlaceKind.Fuel,
                allowsUnnamed = true,
            )
        var availableOnlyClicks = 0
        var availableOnlyFilter = false
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            state =
                                SearchState(
                                    mode = SearchMode.Results,
                                    query = "charging",
                                    resultsQuery = "charging",
                                    resultsCategory = chargingCategory,
                                    resultsCategoryQuery = "charging",
                                    overpass = SourceState.Answered,
                                    photon = SourceState.Answered,
                                    pinakes = SourceState.Answered,
                                    results =
                                        listOf(
                                            SearchResult(
                                                place =
                                                    PlaceRef(
                                                        uri = "https://www.openstreetmap.org/node/9001",
                                                        name = "Allego Damrak",
                                                        point = amsterdam,
                                                        osm = OsmId(OsmType.Node, 9001L),
                                                        source = PlaceSource.Map,
                                                        address = "Damrak 1",
                                                        category = "Charging station",
                                                        facts = mapOf("amenity" to "charging_station"),
                                                    ),
                                                kind = PlaceKind.Fuel,
                                                osmDetails =
                                                    OsmDetails.from(
                                                        mapOf("amenity" to "charging_station", "operator" to "Allego"),
                                                    ),
                                                chargerStatus = liveAllego,
                                            ),
                                            SearchResult(
                                                place =
                                                    PlaceRef(
                                                        uri = "charger:ndw:NL-FAS-002",
                                                        name = "Fastned",
                                                        point = GeoPoint(52.3712, 4.9022),
                                                        osm = null,
                                                        source = PlaceSource.ChargerStatus,
                                                        address = "Prins Hendrikkade 2",
                                                        category = "Charging station",
                                                    ),
                                                kind = PlaceKind.Fuel,
                                                chargerStatus = staleFastned,
                                            ),
                                        ),
                                ),
                            recents = emptyList(),
                            userLocation = amsterdam,
                            now = nowClock,
                            actions =
                                SearchActions(
                                    onAvailableOnlyChange = {
                                        availableOnlyClicks++
                                        availableOnlyFilter = it
                                    },
                                ),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("Available now").assertIsDisplayed().performClick()
        assertEquals(1, availableOnlyClicks)
        assertTrue(availableOnlyFilter)
        compose.onNode(hasText("3 of 6 available", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("0 of 4 available\u00A0· Old", substring = true)).assertIsDisplayed()
    }

    @Test
    fun searchShowsAvailableNowEmptyStatusMessage() {
        val chargingCategory =
            SearchCategory(
                tags = listOf(OsmTag("amenity", "charging_station")),
                kind = PlaceKind.Fuel,
                allowsUnnamed = true,
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            state =
                                SearchState(
                                    mode = SearchMode.Results,
                                    query = "charging",
                                    resultsQuery = "charging",
                                    resultsCategory = chargingCategory,
                                    resultsCategoryQuery = "charging",
                                    overpass = SourceState.Answered,
                                    photon = SourceState.Answered,
                                    pinakes = SourceState.Answered,
                                    scope = SearchScope.ThisArea,
                                    resultsViewKnown = true,
                                    filters = SearchFilters(availableOnly = true),
                                    results = emptyList(),
                                ),
                            recents = emptyList(),
                            userLocation = GeoPoint(52.3702, 4.9002),
                            actions = SearchActions(),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("No available charging stations in this area").assertIsDisplayed()
    }

    @Test
    fun searchShowsChargerOutageInsteadOfEmptyAvailableMessage() {
        val chargingCategory =
            SearchCategory(
                tags = listOf(OsmTag("amenity", "charging_station")),
                kind = PlaceKind.Fuel,
                allowsUnnamed = true,
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            state =
                                SearchState(
                                    mode = SearchMode.Results,
                                    query = "charging",
                                    resultsQuery = "charging",
                                    resultsCategory = chargingCategory,
                                    resultsCategoryQuery = "charging",
                                    overpass = SourceState.Answered,
                                    photon = SourceState.Answered,
                                    pinakes = SourceState.Answered,
                                    chargerStatusFailed = true,
                                    scope = SearchScope.ThisArea,
                                    resultsViewKnown = true,
                                    filters = SearchFilters(availableOnly = true),
                                    results = emptyList(),
                                ),
                            recents = emptyList(),
                            userLocation = GeoPoint(52.3702, 4.9002),
                            actions = SearchActions(),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("Live charger status is not answering").assertIsDisplayed()
        compose.onNodeWithText("No available charging stations in this area").assertDoesNotExist()
    }

    @Test
    fun placePageShowsLiveAvailabilityAndHidesOsmWritesForStandalonePin() {
        val fixedNow = 1_797_000_000_000L
        val amsterdam = GeoPoint(52.3702, 4.9002)
        val freshStatus =
            LiveChargerStatus(
                stationId = "NL-ALL-001",
                point = amsterdam,
                operator = "Allego",
                address = "Damrak 1",
                connectors =
                    listOf(
                        ChargerConnectorAvailability("type2_combo", "CCS", total = 2, available = 1, powerKw = 180.0),
                        ChargerConnectorAvailability("type2", "Type 2", total = 4, available = 2, powerKw = 22.1),
                    ),
                fetchedAtMs = fixedNow - 4 * 60_000L,
            )
        val osmChargerWithLive =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/9001",
                        name = "Allego Damrak",
                        point = amsterdam,
                        osm = OsmId(OsmType.Node, 9001L),
                        source = PlaceSource.Map,
                        address = "Damrak 1, Amsterdam",
                        category = "Charging station",
                        facts = mapOf("amenity" to "charging_station", "operator" to "Allego"),
                        // Plugs were asked, so only the live status keeps "Plug not known" away.
                        askedPlugs = true,
                    ),
                loading = emptySet(),
                chargerStatus = freshStatus,
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(osmChargerWithLive, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("Live availability").assertIsDisplayed()
        compose.onNodeWithText("CCS 180\u00A0kW").assertIsDisplayed()
        compose.onNodeWithText("1 of 2 available").assertIsDisplayed()
        compose.onNodeWithText("Type 2 22.1\u00A0kW").assertIsDisplayed()
        compose.onNodeWithText("2 of 4 available").assertIsDisplayed()
        compose.onNode(hasText("Checked 15:36", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Plug not known").assertDoesNotExist()
    }

    @Test
    fun placePageStandaloneChargerStatusShowsOldBadgeAndSkipsOsmActions() {
        val fixedNow = 1_797_000_000_000L
        val amsterdam = GeoPoint(52.3712, 4.9022)
        val staleStatus =
            LiveChargerStatus(
                stationId = "NL-FAS-002",
                point = amsterdam,
                operator = "Fastned",
                address = "Prins Hendrikkade 2",
                connectors =
                    listOf(
                        ChargerConnectorAvailability("type2_combo", "CCS", total = 4, available = 0, powerKw = 300.0),
                    ),
                fetchedAtMs = fixedNow - 45 * 60_000L,
            )
        val standalonePage =
            PlacePageState(
                place = staleStatus.toStandalonePlaceRef(),
                loading = emptySet(),
                chargerStatus = staleStatus,
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placeSlot(standalonePage, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("Live availability").assertIsDisplayed()
        compose.onNodeWithText("0 of 4 available").assertIsDisplayed()
        compose.onNode(hasText("Old\u00A0· Checked 14:55\u00A0· NDW Open Data", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Live charger status: NDW Open Data").assertExists()
        compose.onNodeWithText("Correct this place").assertDoesNotExist()
        compose.onNodeWithText("Report a map problem").assertDoesNotExist()
        compose.onNode(hasText("OpenStreetMap contributors", substring = true)).assertDoesNotExist()
    }

    @Test
    fun availableNowUnknownFooterUsesAccurateWordingAndHidesWhenChargerFeedFails() {
        val amsterdam = GeoPoint(52.3702, 4.9002)
        val chargingCategory =
            SearchCategory(
                tags = listOf(OsmTag("amenity", "charging_station")),
                kind = PlaceKind.Fuel,
                allowsUnnamed = true,
            )
        val liveAllego =
            LiveChargerStatus(
                stationId = "NL-ALL-001",
                point = amsterdam,
                operator = "Allego",
                connectors = listOf(ChargerConnectorAvailability("type2_combo", "CCS", total = 2, available = 1, powerKw = 180.0)),
                fetchedAtMs = 1_000_000L,
            )
        val row =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/9001",
                        name = "Allego Damrak",
                        point = amsterdam,
                        osm = OsmId(OsmType.Node, 9001L),
                        source = PlaceSource.Map,
                        category = "Charging station",
                        facts = mapOf("amenity" to "charging_station"),
                    ),
                kind = PlaceKind.Fuel,
                chargerStatus = liveAllego,
            )
        val baseState =
            SearchState(
                mode = SearchMode.Results,
                query = "charging",
                resultsQuery = "charging",
                resultsCategory = chargingCategory,
                resultsCategoryQuery = "charging",
                overpass = SourceState.Answered,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                filters = SearchFilters(availableOnly = true),
                unknownChargerCount = 2,
                unknownHasMissingPlugPower = false,
                results = listOf(row),
            )

        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search = MapSearch(state = baseState, recents = emptyList(), userLocation = amsterdam, actions = SearchActions()),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("2 more without live status").assertIsDisplayed()
        compose.onNodeWithText("2 more without plug or power data").assertDoesNotExist()
    }

    @Test
    fun availableNowPlugFilterMissingDataShowsLiveStatusOrPlugWordingAndHidesOnFeedOutage() {
        val amsterdam = GeoPoint(52.3702, 4.9002)
        val chargingCategory =
            SearchCategory(
                tags = listOf(OsmTag("amenity", "charging_station")),
                kind = PlaceKind.Fuel,
                allowsUnnamed = true,
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            state =
                                SearchState(
                                    mode = SearchMode.Results,
                                    query = "charging",
                                    resultsQuery = "charging",
                                    resultsCategory = chargingCategory,
                                    resultsCategoryQuery = "charging",
                                    overpass = SourceState.Answered,
                                    photon = SourceState.Answered,
                                    pinakes = SourceState.Answered,
                                    filters = SearchFilters(availableOnly = true, chargerPlug = "type2_combo"),
                                    unknownChargerCount = 2,
                                    unknownHasMissingPlugPower = true,
                                    chargerStatusFailed = false,
                                ),
                            recents = emptyList(),
                            userLocation = amsterdam,
                            actions = SearchActions(),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("2 more without live status or plug data").assertIsDisplayed()
    }

    @Test
    fun availableNowOutageHidesUnknownChargersFooterEvenWithUnknownCount() {
        val amsterdam = GeoPoint(52.3702, 4.9002)
        val chargingCategory =
            SearchCategory(
                tags = listOf(OsmTag("amenity", "charging_station")),
                kind = PlaceKind.Fuel,
                allowsUnnamed = true,
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            state =
                                SearchState(
                                    mode = SearchMode.Results,
                                    query = "charging",
                                    resultsQuery = "charging",
                                    resultsCategory = chargingCategory,
                                    resultsCategoryQuery = "charging",
                                    overpass = SourceState.Answered,
                                    photon = SourceState.Answered,
                                    pinakes = SourceState.Answered,
                                    filters = SearchFilters(availableOnly = true),
                                    unknownChargerCount = 4,
                                    unknownHasMissingPlugPower = false,
                                    chargerStatusFailed = true,
                                ),
                            recents = emptyList(),
                            userLocation = amsterdam,
                            actions = SearchActions(),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("Live charger status is not answering").assertIsDisplayed()
        compose.onNodeWithText("4 more without live status").assertDoesNotExist()
    }

    @Test
    fun searchRowShowsCheckTimeBetween5And30MinAndOldPast30Min() {
        val nowClock = zurichClock(LocalDateTime(LocalDate(2026, 12, 10), LocalTime(10, 0)))
        val nowMs = nowClock.now.toEpochMilliseconds()
        val amsterdam = GeoPoint(52.3702, 4.9002)
        val fresh2Min =
            LiveChargerStatus(
                stationId = "NL-FRESH",
                point = amsterdam,
                operator = "Fresh EV",
                connectors = listOf(ChargerConnectorAvailability("type2", "Type 2", total = 4, available = 2)),
                fetchedAtMs = nowMs - 2 * 60_000L,
            )
        val mid10Min =
            LiveChargerStatus(
                stationId = "NL-MID",
                point = amsterdam,
                operator = "Mid EV",
                connectors = listOf(ChargerConnectorAvailability("type2", "Type 2", total = 6, available = 3)),
                fetchedAtMs = nowMs - 10 * 60_000L,
            )
        val old45Min =
            LiveChargerStatus(
                stationId = "NL-OLD",
                point = amsterdam,
                operator = "Old EV",
                connectors = listOf(ChargerConnectorAvailability("type2_combo", "CCS", total = 4, available = 0)),
                fetchedAtMs = nowMs - 45 * 60_000L,
            )
        val chargingCategory =
            SearchCategory(
                tags = listOf(OsmTag("amenity", "charging_station")),
                kind = PlaceKind.Fuel,
                allowsUnnamed = true,
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            state =
                                SearchState(
                                    mode = SearchMode.Results,
                                    query = "charging",
                                    resultsQuery = "charging",
                                    resultsCategory = chargingCategory,
                                    resultsCategoryQuery = "charging",
                                    overpass = SourceState.Answered,
                                    photon = SourceState.Answered,
                                    pinakes = SourceState.Answered,
                                    results =
                                        listOf(
                                            SearchResult(
                                                place = fresh2Min.toStandalonePlaceRef(),
                                                kind = PlaceKind.Fuel,
                                                chargerStatus = fresh2Min,
                                            ),
                                            SearchResult(
                                                place = mid10Min.toStandalonePlaceRef(),
                                                kind = PlaceKind.Fuel,
                                                chargerStatus = mid10Min,
                                            ),
                                            SearchResult(
                                                place = old45Min.toStandalonePlaceRef(),
                                                kind = PlaceKind.Fuel,
                                                chargerStatus = old45Min,
                                            ),
                                        ),
                                ),
                            recents = emptyList(),
                            userLocation = amsterdam,
                            now = nowClock,
                            actions = SearchActions(),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        // 2 min old -> no check time, no Old
        compose.onNode(hasText("2 of 4 available", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("09:58", substring = true)).assertDoesNotExist()
        compose.onNode(hasText("2 of 4 available\u00A0· Old", substring = true)).assertDoesNotExist()
        // 10 min old -> shows HH:mm (09:50)
        compose.onNode(hasText("3 of 6 available\u00A0· 09:50", substring = true)).assertIsDisplayed()
        // 45 min old -> shows Old
        compose.onNode(hasText("0 of 4 available\u00A0· Old", substring = true)).assertIsDisplayed()
    }

    @Test
    fun fuelSearchInOmittedCountryKeepsStationsWithoutMissingPriceMessage() {
        val madrid = GeoPoint(40.4168, -3.7038)
        val area = SearchArea(madrid, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = GeoBox(-3.72, 40.40, -3.68, 40.43))
        val madridStation =
            OfflinePlace(
                osm = OsmId(OsmType.Node, 4375),
                name = "Repsol Madrid",
                point = madrid,
                category = "Petrol station",
                key = "amenity",
                value = "fuel",
                facts = mapOf("amenity" to "fuel", "brand" to "Repsol"),
            )
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.example")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList<PinakesPlace>()), "https://pinakes.example")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ) = SourceAnswer.Answered(listOf(madridStation), "https://ovp.example")
            }
        val fuelLookup =
            object : FuelPriceLookup {
                override suspend fun countriesForArea(area: SearchArea) = listOf("es")

                override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("es")

                override suspend fun loadCountries(countries: List<String>) = FuelCountriesAnswer()

                override suspend fun lookupForPlace(place: PlaceRef) = null
            }

        compose.setContent {
            val scope = rememberCoroutineScope()
            val controller =
                remember {
                    SearchController(
                        search,
                        InMemoryRecentSearchStore(),
                        scope,
                        fuelPrices = fuelLookup,
                        io = Dispatchers.Unconfined,
                    ).apply {
                        searchKind(
                            to.pubky.maps.search
                                .SearchGridKind("Petrol stations"),
                            area,
                        )
                    }
                }
            val state by controller.state.collectAsState()
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search = MapSearch(state, recents = emptyList(), userLocation = madrid, actions = SearchActions()),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Repsol Madrid").assertIsDisplayed()
        compose.onNodeWithText("Fuel prices for Spain are not available now").assertDoesNotExist()
        compose.onNodeWithText("Fuel prices are not answering").assertDoesNotExist()
    }

    @Test
    fun placePageInOmittedOrFailingCountryHidesMissingFuelPriceSection() {
        val madrid = GeoPoint(40.4168, -3.7038)
        val madridStation =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/4375",
                name = "Repsol Madrid",
                point = madrid,
                osm = OsmId(OsmType.Node, 4375),
                source = PlaceSource.Map,
                category = "Petrol station",
                facts = mapOf("amenity" to "fuel"),
            )
        val data =
            object : PlaceData {
                override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> =
                    SourceAnswer.Answered(null, "https://pinakes.example")

                override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> =
                    SourceAnswer.Answered(emptyList(), "https://pinakes.example")

                override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> =
                    SourceAnswer.Answered(null, "https://pinakes.example")

                override suspend fun placesIn(
                    bbox: GeoBox,
                    cursor: String?,
                ): SourceAnswer<MapPlacesPage> = SourceAnswer.Answered(MapPlacesPage(emptyList(), null), "https://pinakes.example")

                override suspend fun views(
                    uris: List<String>,
                    viewer: String?,
                ): SourceAnswer<List<ResourceView>> = SourceAnswer.Answered(emptyList(), "https://nexus.example")

                override suspend fun posts(
                    resourceId: String,
                    embeds: Boolean,
                    skip: Int,
                    limit: Int,
                ): SourceAnswer<List<PlacePost>> = SourceAnswer.Answered(emptyList(), "https://nexus.example")

                override suspend fun people(
                    ids: List<String>,
                    viewer: String?,
                ): SourceAnswer<List<PlacePerson>> = SourceAnswer.Answered(emptyList(), "https://nexus.example")
            }
        val failingFuelLookup =
            object : FuelPriceLookup {
                override suspend fun countriesForArea(area: SearchArea) = listOf("es")

                override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("es")

                override suspend fun loadCountries(countries: List<String>) = FuelCountriesAnswer()

                override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = error("fuel prices unreachable")
            }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val controller =
                remember {
                    PlacePageController(
                        data,
                        cache = null,
                        scope = scope,
                        io = Dispatchers.Unconfined,
                        fuelPrices = failingFuelLookup,
                    )
                }
            LaunchedEffect(Unit) { controller.open(madridStation) }
            val page by controller.state.collectAsState()
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = page?.let { placeSlot(it, fixedPlaceContext(), stop = SheetStop.Full) },
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Repsol Madrid").assertIsDisplayed()
        compose.onNodeWithText("Details").assertIsDisplayed()
        compose.onAllNodesWithText("Fuel prices").assertCountEquals(0)
        compose.onNodeWithText("Fuel prices for Spain are not available now").assertDoesNotExist()
        compose.onNodeWithText("Fuel prices are not answering").assertDoesNotExist()
    }

    @Test
    fun alongRouteFuelSearchShowsStationsWithoutMissingPriceMessage() {
        val madrid = GeoPoint(40.4168, -3.7038)
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.example")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList<PinakesPlace>()), "https://pinakes.example")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ) = SourceAnswer.Answered(
                    listOf(
                        OfflinePlace(
                            osm = OsmId(OsmType.Node, 4375),
                            name = "Repsol Madrid",
                            point = madrid,
                            category = "Petrol station",
                            key = "amenity",
                            value = "fuel",
                            facts = mapOf("amenity" to "fuel"),
                        ),
                    ),
                    "https://ovp.example",
                )
            }
        val failingFuelLookup =
            object : FuelPriceLookup {
                override suspend fun countriesForArea(area: SearchArea) = listOf("es")

                override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("es")

                override suspend fun loadCountries(countries: List<String>) = FuelCountriesAnswer()

                override suspend fun lookupForPlace(place: PlaceRef) = null
            }
        val madridRoute =
            Route(
                points = listOf(madrid, GeoPoint(40.4368, -3.7038)),
                meters = 2_200.0,
                seconds = 180.0,
                steps = emptyList(),
            )
        val madridDirs =
            Directions(
                placeUri = "osm:node/4375",
                place = GeoPoint(40.4368, -3.7038),
                mode = TravelMode.Car,
                position = madrid,
                status = RouteStatus.Found(madridRoute, "https://valhalla.example"),
            )
        compose.setContent {
            val scope = rememberCoroutineScope()
            val controller =
                remember {
                    AlongRouteController(
                        sources = AlongRouteSearch(search, fuelPrices = failingFuelLookup, io = Dispatchers.Unconfined),
                        detourSeconds = { pts -> pts.map { 60.0 } },
                        scope = scope,
                    )
                }
            LaunchedEffect(Unit) { controller.pickTile(AlongRouteTile.Fuel, madridDirs) }
            val state by controller.state.collectAsState()
            PubkyMapsTheme {
                GuidanceSearchOverlay(
                    GuidanceSearchUi(
                        state = state,
                        onClose = {},
                        onBackToTiles = {},
                        onPickTile = {},
                        onSubmitQuery = {},
                        onPickPlace = {},
                    ),
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Repsol Madrid").assertIsDisplayed()
        compose.onNodeWithText("Fuel prices for Spain are not available now").assertDoesNotExist()
        compose.onNodeWithText("Fuel prices are not answering").assertDoesNotExist()
    }

    private fun setLiveAvailabilityContent(
        initialFontScale: Float,
        connectors: List<ChargerConnectorAvailability>,
    ): Pair<androidx.compose.runtime.MutableState<Float>, () -> Dp> {
        val fixedNow = 1_797_000_000_000L
        val amsterdam = GeoPoint(52.3702, 4.9002)
        val status =
            LiveChargerStatus(
                stationId = "NL-ALL-001",
                point = amsterdam,
                operator = "Allego",
                address = "Damrak 1",
                connectors = connectors,
                fetchedAtMs = fixedNow - 4 * 60_000L,
            )
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/9001",
                        name = "Allego Damrak",
                        point = amsterdam,
                        osm = OsmId(OsmType.Node, 9001L),
                        source = PlaceSource.Map,
                        address = "Damrak 1, Amsterdam",
                        category = "Charging station",
                    ),
                loading = emptySet(),
                chargerStatus = status,
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-12-16"), LocalTime(15, 40)),
                nowMillis = fixedNow,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = "450 m",
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
            )
        val fontScaleState = mutableStateOf(initialFontScale)
        var expectedBoltDp = 0.dp
        compose.setContent {
            val base = LocalDensity.current
            val scaled = Density(base.density, fontScale = fontScaleState.value)
            val measuredBolt = with(scaled) { 20.sp.toDp() }
            SideEffect { expectedBoltDp = measuredBolt }
            CompositionLocalProvider(LocalDensity provides scaled) {
                PubkyMapsTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PlaceSections(page, context, actions)
                    }
                }
            }
        }
        compose.waitForIdle()
        return fontScaleState to { expectedBoltDp }
    }

    private fun textLineCount(text: String): Int {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single().lineCount
    }

    @Test
    fun liveAvailabilityScalesBoltIconAndStacksAvailabilityUnderFullWidthPlugAtLargeFont() {
        val (fontScaleState, expectedBolt) =
            setLiveAvailabilityContent(
                initialFontScale = 1f,
                connectors =
                    listOf(
                        ChargerConnectorAvailability("type2_combo", "CCS", total = 2, available = 1, powerKw = 180.0),
                        ChargerConnectorAvailability("type2", "Type 2", total = 4, available = 2, powerKw = 22.1),
                    ),
            )
        val normalExpectedBolt = expectedBolt()
        val normalPlug = compose.onNodeWithText("CCS 180\u00A0kW", useUnmergedTree = true)
        val normalAvail = compose.onNodeWithText("1 of 2 available", useUnmergedTree = true)
        val normalRowBounds = compose.onNode(hasText("CCS 180\u00A0kW")).getUnclippedBoundsInRoot()
        val normalPlugBounds = normalPlug.getUnclippedBoundsInRoot()
        val normalAvailBounds = normalAvail.getUnclippedBoundsInRoot()
        val normalBoltWidth = normalPlugBounds.left - normalRowBounds.left - Space.md
        assertEquals(20.dp.value, normalExpectedBolt.value, 0.5f)
        assertEquals(20.dp.value, normalBoltWidth.value, 0.5f)
        assertEquals(1, textLineCount("CCS 180\u00A0kW"))
        assertTrue(normalPlugBounds.right <= normalAvailBounds.left)
        assertTrue(normalPlugBounds.top < normalAvailBounds.bottom && normalAvailBounds.top < normalPlugBounds.bottom)

        fontScaleState.value = 2f
        compose.waitForIdle()
        val largeExpectedBolt = expectedBolt()
        assertTrue("Expected scaled 20.sp bolt >= 28 dp, got $largeExpectedBolt", largeExpectedBolt >= 28.dp)
        for ((plug, avail) in listOf("CCS 180\u00A0kW" to "1 of 2 available", "Type 2 22.1\u00A0kW" to "2 of 4 available")) {
            val rowBounds = compose.onNode(hasText(plug)).getUnclippedBoundsInRoot()
            val plugBounds = compose.onNodeWithText(plug, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val availBounds = compose.onNodeWithText(avail, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val boltWidth = plugBounds.left - rowBounds.left - Space.md
            assertEquals(largeExpectedBolt.value, boltWidth.value, 0.5f)
            assertEquals("Expected '$plug' on 1 full-width line", 1, textLineCount(plug))
            assertEquals("Expected '$avail' on 1 line", 1, textLineCount(avail))
            assertTrue("Expected '$avail' below '$plug'", availBounds.top >= plugBounds.bottom - 1.dp)
            assertEquals(rowBounds.right.value, availBounds.right.value, 1f)
        }
    }

    @Test
    @Config(sdk = [36], qualifiers = "w360dp-h780dp")
    fun liveAvailabilityOnNarrowPhoneAtLargeFontDoesNotSqueezeLongPlugOrAvailability() {
        val (_, expectedBolt) =
            setLiveAvailabilityContent(
                initialFontScale = 2f,
                connectors =
                    listOf(
                        ChargerConnectorAvailability("type2", "Type 2", total = 12, available = 10, powerKw = 22.1),
                        ChargerConnectorAvailability("chademo", "CCS, CHAdeMO", total = 4, available = 2, powerKw = 150.0),
                    ),
            )
        val type2Row = compose.onNode(hasText("Type 2 22.1\u00A0kW")).getUnclippedBoundsInRoot()
        val type2Plug = compose.onNodeWithText("Type 2 22.1\u00A0kW", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val type2Avail = compose.onNodeWithText("10 of 12 available", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(expectedBolt().value, (type2Plug.left - type2Row.left - Space.md).value, 0.5f)
        assertEquals(1, textLineCount("Type 2 22.1\u00A0kW"))
        assertEquals(1, textLineCount("10 of 12 available"))
        assertTrue(type2Avail.top >= type2Plug.bottom - 1.dp)

        val multiRow = compose.onNode(hasText("CCS, CHAdeMO 150\u00A0kW")).getUnclippedBoundsInRoot()
        val multiPlug = compose.onNodeWithText("CCS, CHAdeMO 150\u00A0kW", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val multiAvail = compose.onNodeWithText("2 of 4 available", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Expected wrapped multi-plug label <= 2 lines", textLineCount("CCS, CHAdeMO 150\u00A0kW") <= 2)
        assertTrue("Expected wide wrapped plug label >= 200 dp", multiPlug.right - multiPlug.left >= 200.dp)
        assertEquals(1, textLineCount("2 of 4 available"))
        assertTrue(multiAvail.top >= multiPlug.bottom - 1.dp)
        assertEquals(multiRow.right.value, multiAvail.right.value, 1f)
    }
}
