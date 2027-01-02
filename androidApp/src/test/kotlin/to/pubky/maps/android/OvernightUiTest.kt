package to.pubky.maps.android

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.rememberAlongRouteSearchUi
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.Routing
import to.pubky.maps.search.AlongRouteController
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteSearch
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.EveningWindow
import to.pubky.maps.search.OvernightFilter
import to.pubky.maps.search.OvernightFilters
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class OvernightUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val ulm = GeoPoint(48.401, 9.987)

    private val overnightResults =
        listOf(
            SearchResult(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/501",
                        name = "Stellplatz Donaubad",
                        point = ulm,
                        osm = OsmId(OsmType.Node, 501),
                        source = PlaceSource.Map,
                        address = "Wiblinger Allee 57, Neu-Ulm",
                        category = "Caravan site",
                        facts =
                            mapOf(
                                "tourism" to "caravan_site",
                                "fee" to "yes",
                                "charge" to "15 EUR",
                                "power_supply" to "yes",
                                "water_point" to "yes",
                                "sanitary_dump_station" to "yes",
                                "maxlength" to "8.5",
                            ),
                    ),
                osmDetails =
                    OsmDetails.from(
                        mapOf(
                            "tourism" to "caravan_site",
                            "fee" to "yes",
                            "charge" to "15 EUR",
                            "power_supply" to "yes",
                            "water_point" to "yes",
                            "sanitary_dump_station" to "yes",
                            "maxlength" to "8.5",
                        ),
                    ),
                kind = PlaceKind.CaravanSite,
            ),
            SearchResult(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/502",
                        name = "Parkplatz Donau",
                        point = ulm,
                        osm = OsmId(OsmType.Node, 502),
                        source = PlaceSource.Map,
                        address = "Ulm",
                        category = "Parking",
                        facts = mapOf("amenity" to "parking", "motorhome" to "yes", "fee" to "no"),
                    ),
                osmDetails = OsmDetails.from(mapOf("amenity" to "parking", "motorhome" to "yes", "fee" to "no")),
                kind = PlaceKind.Parking,
            ),
        )

    @Test
    fun overnightSearchRowShowsPriceAndUtilityIconsWithTalkBackAndOmitsDuplicates() {
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = "Overnight",
                resultsQuery = "Overnight",
                resultsCategory = AlongRouteTile.Overnight.category(),
                resultsCategoryQuery = "Overnight",
                overpass = SourceState.Answered,
                results = overnightResults,
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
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
                    search = MapSearch(state, recents = emptyList(), userLocation = ulm, actions = SearchActions()),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Stellplatz Donaubad").assertIsDisplayed()
        compose.onNodeWithText("15\u00A0EUR").assertIsDisplayed()
        assertEquals(2, compose.onAllNodesWithText("Free").fetchSemanticsNodes().size)
        compose.onAllNodesWithText("Free")[1].assertIsDisplayed()
        compose.onNodeWithContentDescription("Power hookup").assertIsDisplayed()
        compose.onNodeWithContentDescription("Fresh water").assertIsDisplayed()
        compose.onNodeWithContentDescription("Dump station").assertIsDisplayed()
        // Max length stays below while redundant amenity words are omitted from the detail line.
        compose.onNodeWithText("Max length 8.5\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("Power hookup", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Paid (15 EUR)", substring = true).assertDoesNotExist()
    }

    @Test
    fun overnightSearchRowCollapsesLongTariffToPaid() {
        val longTariff =
            "PKW 2 Std 3 EUR,4 Std 6 EUR, 8 Std 10 EUR, Tag 12 EUR, Busse LKW Wohnmobile 1 Std 3 EUR"
        val tariffParking =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/504",
                        name = "Lustgarten",
                        point = ulm,
                        osm = OsmId(OsmType.Node, 504),
                        source = PlaceSource.Map,
                        address = "Potsdam",
                        category = "Parking",
                        facts = mapOf("amenity" to "parking", "motorhome" to "yes", "fee" to "yes", "charge" to longTariff),
                    ),
                osmDetails =
                    OsmDetails.from(
                        mapOf("amenity" to "parking", "motorhome" to "yes", "fee" to "yes", "charge" to longTariff),
                    ),
                kind = PlaceKind.Parking,
            )
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = "Overnight",
                resultsQuery = "Overnight",
                resultsCategory = AlongRouteTile.Overnight.category(),
                resultsCategoryQuery = "Overnight",
                overpass = SourceState.Answered,
                results = listOf(tariffParking),
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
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
                    search = MapSearch(state, recents = emptyList(), userLocation = ulm, actions = SearchActions()),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Lustgarten").assertIsDisplayed()
        compose.onNodeWithText("Paid").assertIsDisplayed()
        compose.onNodeWithText("PKW 2 Std", substring = true).assertDoesNotExist()
    }

    @Test
    fun overnightEmptyBecauseTooShortShowsClearMessageInSearchAndAlongRoute() {
        val searchState =
            SearchState(
                mode = SearchMode.Results,
                query = "Overnight",
                resultsQuery = "Overnight",
                resultsCategory = AlongRouteTile.Overnight.category(),
                resultsCategoryQuery = "Overnight",
                overpass = SourceState.Answered,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                hiddenTooShortCount = 2,
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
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
                    search = MapSearch(searchState, recents = emptyList(), userLocation = ulm, actions = SearchActions()),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("2 places here are too small for your vehicle").assertIsDisplayed()
    }

    @Test
    @Config(fontScale = 2f)
    fun alongRouteOvernightRowShowsIconsAt200PercentFont() {
        val instant = LocalDateTime(2026, 12, 27, 12, 0).toInstant(TimeZone.UTC)
        val item =
            AlongRoutePlace(
                result = overnightResults.first(),
                detourMeters = 80.0,
                alongMeters = 2_400.0,
                detourSeconds = 120.0,
            )
        val alongState =
            AlongRouteState(
                open = true,
                query = "Overnight",
                activeTile = AlongRouteTile.Overnight,
                loading = false,
                results = listOf(item),
            )
        compose.setContent {
            val scope = rememberCoroutineScope()
            val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, scope)
            val emptySearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Unreachable

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> = SourceAnswer.Unreachable
                }
            val alongController = AlongRouteController(AlongRouteSearch(emptySearch), { emptyList() }, scope)
            val searchUi =
                rememberAlongRouteSearchUi(
                    alongController = alongController,
                    alongState = alongState,
                    directions = directions,
                    voiceInput = null,
                    now = instant,
                )
            PubkyMapsTheme(darkTheme = false) {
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
                    guidance = GuidanceFixtures.ui(alongRouteSearch = searchUi),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Stellplatz Donaubad").assertIsDisplayed()
        compose.onNodeWithText("15\u00A0EUR").assertIsDisplayed()
        compose.onNodeWithContentDescription("Power hookup").assertIsDisplayed()
        compose.onNodeWithContentDescription("Fresh water").assertIsDisplayed()
        compose.onNodeWithContentDescription("Dump station").assertIsDisplayed()
    }

    @Test
    fun alongRouteEmptyBecauseTooShortShowsClearMessage() {
        val instant = LocalDateTime(2026, 12, 27, 12, 0).toInstant(TimeZone.UTC)
        val alongState =
            AlongRouteState(
                open = true,
                query = "Overnight",
                activeTile = AlongRouteTile.Overnight,
                loading = false,
                results = emptyList(),
                hiddenTooShortCount = 2,
            )
        compose.setContent {
            val scope = rememberCoroutineScope()
            val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, scope)
            val emptySearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Unreachable

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> = SourceAnswer.Unreachable
                }
            val alongController = AlongRouteController(AlongRouteSearch(emptySearch), { emptyList() }, scope)
            val searchUi =
                rememberAlongRouteSearchUi(
                    alongController = alongController,
                    alongState = alongState,
                    directions = directions,
                    voiceInput = null,
                    now = instant,
                )
            PubkyMapsTheme(darkTheme = false) {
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
                    guidance = GuidanceFixtures.ui(alongRouteSearch = searchUi),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("2 places along your route are too small for your vehicle").assertIsDisplayed()
    }

    @Test
    fun overnightSearchShowsFilterChipsAndEmptyMessage() {
        val toggled = ArrayList<OvernightFilter>()
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = "Overnight",
                resultsQuery = "Overnight",
                resultsCategory = AlongRouteTile.Overnight.category(),
                resultsCategoryQuery = "Overnight",
                overpass = SourceState.Answered,
                results = emptyList(),
                filters = SearchFilters(overnight = OvernightFilters(free = true, dump = true)),
                // A search of the map in view, which lists stay spots: Quiet and Nature are offered.
                listsStaySpots = true,
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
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
                            userLocation = ulm,
                            actions = SearchActions(onToggleOvernightFilter = { toggled += it }),
                        ),
                ) {}
            }
        }
        compose.waitForIdle()
        for (label in OvernightFilter.entries.map { it.label }) {
            scrollChipRowTo(label)
            compose.onNodeWithText(label).assertIsDisplayed()
        }
        compose.onNodeWithText("No overnight places match Free\u00A0· Dump").assertIsDisplayed()
        scrollChipRowTo("Free")
        compose.onNodeWithText("Free").performClick()
        scrollChipRowTo("No campsites")
        compose.onNodeWithText("No campsites").performClick()
        assertEquals(listOf(OvernightFilter.Free, OvernightFilter.NoCampsites), toggled)
    }

    @Test
    fun campsiteSearchOmitsNoCampsitesFilterChip() {
        val campsiteCategory =
            to.pubky.maps.search
                .searchCategoryOf("campsite", listOf("en"))
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = "campsite",
                resultsQuery = "campsite",
                resultsCategory = campsiteCategory,
                resultsCategoryQuery = "campsite",
                overpass = SourceState.Answered,
                results = listOf(overnightResults.first()),
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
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
                    search = MapSearch(state, recents = emptyList(), userLocation = ulm, actions = SearchActions()),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Free").assertIsDisplayed()
        scrollChipRowTo("Open all year")
        compose.onNodeWithText("Open now").assertIsDisplayed()
        compose.onNodeWithText("Open all year").assertIsDisplayed()
        compose.onNodeWithText("Quiet").assertDoesNotExist()
        compose.onNodeWithText("Nature").assertDoesNotExist()
        compose.onNodeWithText("No campsites").assertDoesNotExist()
    }

    @Test
    fun alongRouteOvernightShowsFilterChipsAndKeepsThemWhenEmpty() {
        val toggled = ArrayList<OvernightFilter>()
        val instant = LocalDateTime(2026, 12, 27, 12, 0).toInstant(TimeZone.UTC)
        val alongState =
            AlongRouteState(
                open = true,
                query = "Overnight",
                activeTile = AlongRouteTile.Overnight,
                loading = false,
                results = emptyList(),
                overnightFilters = OvernightFilters(free = true, dump = true),
                offersOvernightFilter = true,
                offersNoCampsitesFilter = true,
            )
        compose.setContent {
            val scope = rememberCoroutineScope()
            val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, scope)
            val emptySearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Unreachable

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> = SourceAnswer.Unreachable
                }
            val alongController = AlongRouteController(AlongRouteSearch(emptySearch), { emptyList() }, scope)
            val searchUi =
                rememberAlongRouteSearchUi(
                    alongController = alongController,
                    alongState = alongState,
                    directions = directions,
                    voiceInput = null,
                    now = instant,
                ).copy(onToggleOvernightFilter = { toggled += it })
            PubkyMapsTheme(darkTheme = false) {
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
                    guidance = GuidanceFixtures.ui(alongRouteSearch = searchUi),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Nothing along your route matches Free\u00A0· Dump").assertIsDisplayed()
        compose.onNodeWithText("Dump").assertIsDisplayed().performClick()
        // No stay spot is listed along a route, and Quiet and Nature keep only those: neither is offered,
        // where they would sit between Laundry and Open now.
        scrollChipRowTo("Open now")
        compose.onNodeWithText("Laundry").assertIsDisplayed()
        compose.onNodeWithText("Quiet").assertDoesNotExist()
        compose.onNodeWithText("Nature").assertDoesNotExist()
        scrollChipRowTo("No campsites")
        compose.onNodeWithText("No campsites").assertIsDisplayed().performClick()
        assertEquals(listOf(OvernightFilter.Dump, OvernightFilter.NoCampsites), toggled)
    }

    @Test
    fun nearEveningEmptyBecauseTooShortExplainsVehicleLength() {
        val instant = LocalDateTime(2026, 12, 27, 17, 0).toInstant(TimeZone.UTC)
        val alongState =
            AlongRouteState(
                open = true,
                query = "Overnight",
                activeTile = AlongRouteTile.Overnight,
                offersOvernightFilter = true,
                offersNoCampsitesFilter = true,
                eveningWindow =
                    EveningWindow(
                        hour = 20,
                        targetAlong = 200_000.0,
                        startAlong = 185_000.0,
                        endAlong = 215_000.0,
                        aheadMeters = 200_000.0,
                    ),
                nearEvening = true,
                hiddenTooShortCount = 2,
            )
        compose.setContent {
            val scope = rememberCoroutineScope()
            val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, scope)
            val emptySearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Unreachable

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> = SourceAnswer.Unreachable
                }
            val alongController = AlongRouteController(AlongRouteSearch(emptySearch), { emptyList() }, scope)
            val searchUi =
                rememberAlongRouteSearchUi(
                    alongController = alongController,
                    alongState = alongState,
                    directions = directions,
                    voiceInput = null,
                    now = instant,
                )
            PubkyMapsTheme(darkTheme = false) {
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
                    guidance = GuidanceFixtures.ui(alongRouteSearch = searchUi),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("2 places near 20:00 are too small for your vehicle").assertIsDisplayed()
    }

    private fun alongRouteUi(alongState: AlongRouteState): to.pubky.maps.routing.GuidanceSearchUi {
        val instant = LocalDateTime(2026, 12, 27, 12, 0).toInstant(TimeZone.UTC)
        return to.pubky.maps.routing.GuidanceSearchUi(
            state = alongState,
            onClose = {},
            onBackToTiles = {},
            onPickTile = {},
            onSubmitQuery = {},
            onPickPlace = {},
            now =
                to.pubky.maps.place
                    .PlaceClock(instant, TimeZone.UTC),
        )
    }

    @Test
    fun alongRouteOvernightPickedCardShowsPriceAndUtilityIcons() {
        val item =
            AlongRoutePlace(
                result = overnightResults.first(),
                detourMeters = 80.0,
                alongMeters = 2_400.0,
                detourSeconds = 120.0,
            )
        val searchUi =
            alongRouteUi(
                AlongRouteState(
                    open = true,
                    query = "Overnight",
                    activeTile = AlongRouteTile.Overnight,
                    offersOvernightFilter = true,
                    offersNoCampsitesFilter = true,
                    results = overnightResults.mapIndexed { idx, res -> AlongRoutePlace(res, 80.0, 2_400.0 + idx * 500, 120.0) },
                    selectedUri = item.result.place.uri,
                ),
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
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
                    guidance = GuidanceFixtures.ui(alongRouteSearch = searchUi),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Stellplatz Donaubad").assertIsDisplayed()
        compose.onNodeWithText("15\u00A0EUR").assertIsDisplayed()
        compose.onNodeWithContentDescription("Power hookup").assertIsDisplayed()
        compose.onNodeWithContentDescription("Fresh water").assertIsDisplayed()
        compose.onNodeWithContentDescription("Dump station").assertIsDisplayed()
        compose.onNodeWithText("Add stop").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp-notnight-mdpi", fontScale = 2f)
    fun alongRouteOvernightPickedCardWrapsAt200PercentFontOnSplitPhone() {
        val item =
            AlongRoutePlace(
                result = overnightResults.first(),
                detourMeters = 80.0,
                alongMeters = 2_400.0,
                detourSeconds = 120.0,
            )
        val searchUi =
            alongRouteUi(
                AlongRouteState(
                    open = true,
                    query = "Overnight",
                    activeTile = AlongRouteTile.Overnight,
                    offersOvernightFilter = true,
                    offersNoCampsitesFilter = true,
                    results = listOf(item),
                    selectedUri = item.result.place.uri,
                ),
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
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
                    guidance = GuidanceFixtures.ui(alongRouteSearch = searchUi),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Stellplatz Donaubad").assertIsDisplayed()
        compose.onNodeWithText("15\u00A0EUR").assertIsDisplayed()
        compose.onNodeWithContentDescription("Power hookup").assertIsDisplayed()
        compose.onNodeWithContentDescription("Fresh water").assertIsDisplayed()
        compose.onNodeWithContentDescription("Dump station").assertIsDisplayed()
        compose.onNodeWithText("Add stop").assertIsDisplayed()
    }

    @Test
    fun plannedAlongRouteOvernightPickedCardShowsFreeSummary() {
        val freeItem =
            AlongRoutePlace(
                result = overnightResults[1],
                detourMeters = 50.0,
                alongMeters = 316_400.0,
                detourSeconds = 180.0,
            )
        val searchUi =
            alongRouteUi(
                AlongRouteState(
                    open = true,
                    query = "Overnight",
                    activeTile = AlongRouteTile.Overnight,
                    offersOvernightFilter = true,
                    offersNoCampsitesFilter = true,
                    eveningWindow =
                        EveningWindow(
                            hour = 20,
                            targetAlong = 318_000.0,
                            startAlong = 303_000.0,
                            endAlong = 333_000.0,
                            aheadMeters = 318_000.0,
                        ),
                    nearEvening = true,
                    results = listOf(freeItem),
                    selectedUri = freeItem.result.place.uri,
                ),
            ).copy(hasTileSheet = false)
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                RouteScreen(RouteFixtures.ui(), plannedAlongSearch = searchUi)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Parkplatz Donau").assertIsDisplayed()
        compose.onNodeWithText("Free").assertIsDisplayed()
        compose.onNodeWithText("Add stop").assertIsDisplayed()
    }

    /**
     * The chips scroll sideways where they do not all fit: bring the one of [label] into view. The row is the one
     * list with a column for (nearly) every filter, as a chip it holds may scroll away on the way.
     */
    private fun scrollChipRowTo(label: String) {
        compose
            .onAllNodes(hasScrollToNodeAction() and chipRow)
            .onLast()
            .performScrollToNode(hasText(label))
        compose.waitForIdle()
    }

    /**
     * A row with at least a column for every overnight filter but No campsites (left out on campsite searches),
     * Quiet, and Nature (left out where no stay spot is listed).
     */
    private val chipRow =
        SemanticsMatcher("a row of the overnight filters") {
            (it.config.getOrNull(SemanticsProperties.CollectionInfo)?.columnCount ?: 0) >= OvernightFilter.entries.size - 3
        }
}
