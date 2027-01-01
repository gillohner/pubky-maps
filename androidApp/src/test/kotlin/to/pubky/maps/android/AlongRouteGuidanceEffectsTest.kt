package to.pubky.maps.android

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.config.VehicleProfile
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
import to.pubky.maps.map.AlongRouteCameraEffects
import to.pubky.maps.map.AlongRouteFocusTarget
import to.pubky.maps.map.AlongRouteSearchLifecycleEffect
import to.pubky.maps.map.AlongRouteVehicleSyncEffect
import to.pubky.maps.map.GuidanceFollowingState
import to.pubky.maps.map.GuidanceOverlay
import to.pubky.maps.map.GuidedCamera
import to.pubky.maps.map.rememberAlongRouteSearchUi
import to.pubky.maps.map.rememberGuidanceFollowingState
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteLeg
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.AlongRouteController
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteSearch
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.CorridorBand
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class AlongRouteGuidanceEffectsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun station(
        id: Long,
        lat: Double,
        lon: Double,
        detourSeconds: Double? = null,
    ): AlongRoutePlace =
        AlongRoutePlace(
            result =
                SearchResult(
                    place = PlaceRef("osm:node/$id", "Stop $id", GeoPoint(lat, lon), OsmId(OsmType.Node, id), PlaceSource.Map),
                    kind = PlaceKind.Fuel,
                ),
            detourMeters = 40.0,
            alongMeters = id * 500.0,
            detourSeconds = detourSeconds,
        )

    @Test
    fun detourArrivalMidMoveDoesNotCancelAndNewStationReFrames() {
        val stateHolder =
            mutableStateOf(
                AlongRouteState(
                    open = true,
                    query = "Fuel",
                    activeTile = AlongRouteTile.Fuel,
                    results = listOf(station(1, 45.46, 9.19), station(2, 45.47, 9.20)),
                ),
            )
        var firstMoveGate = CompletableDeferred<Unit>()
        var startedBounds = 0
        var completedBounds = 0
        var cancelledBounds = 0
        var lastFittedBox: GeoBox? = null

        compose.setContent {
            AlongRouteCameraEffects(
                alongState = stateHolder.value,
                routePosition = { GeoPoint(45.45, 9.18) },
                viewportSize = DpSize(412.dp, 915.dp),
                layoutDirection = LayoutDirection.Ltr,
                currentZoom = { 13.5 },
                recenterTick = 0,
                onFitBounds = { fit ->
                    startedBounds += 1
                    lastFittedBox = fit.bounds
                    try {
                        firstMoveGate.await()
                        completedBounds += 1
                    } catch (e: CancellationException) {
                        cancelledBounds += 1
                        throw e
                    }
                },
                onFocusPlace = { _ -> },
            )
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { startedBounds == 1 }

        // Detours arrive mid-flight for the same URI set: must not cancel the active move.
        compose.runOnIdle {
            stateHolder.value =
                stateHolder.value.copy(
                    results = listOf(station(2, 45.47, 9.20, detourSeconds = 60.0), station(1, 45.46, 9.19, detourSeconds = 120.0)),
                )
        }
        compose.waitForIdle()
        assertEquals(1, startedBounds)
        assertEquals(0, cancelledBounds)

        compose.runOnIdle { firstMoveGate.complete(Unit) }
        compose.waitForIdle()
        compose.waitUntil(5_000) { completedBounds == 1 }

        // Start a second move (Back from picked station) and inject a new station mid-flight: must restart and frame the new station.
        firstMoveGate = CompletableDeferred()
        compose.runOnIdle {
            stateHolder.value = stateHolder.value.copy(selectedUri = "osm:node/1")
        }
        compose.waitForIdle()
        compose.runOnIdle {
            stateHolder.value = stateHolder.value.copy(selectedUri = null)
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { startedBounds == 2 }

        compose.runOnIdle {
            stateHolder.value =
                stateHolder.value.copy(
                    results =
                        listOf(
                            station(1, 45.46, 9.19, detourSeconds = 120.0),
                            station(2, 45.47, 9.20, detourSeconds = 60.0),
                            station(3, 45.55, 9.28, detourSeconds = 180.0),
                        ),
                )
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { startedBounds == 3 && cancelledBounds == 1 }
        compose.runOnIdle { firstMoveGate.complete(Unit) }
        compose.waitForIdle()
        compose.waitUntil(5_000) { completedBounds == 2 }
        assertTrue("expected fitted box to include station 3 at 45.55: $lastFittedBox", lastFittedBox!!.north >= 45.55)
    }

    @Test
    fun arrivalWithOpenAlongSearchClosesSearchAndShowsArrivedAndEnd() {
        val origin = GeoPoint(47.3700, 8.5400)
        val dest = GeoPoint(47.3800, 8.5400)
        val route = Route(points = listOf(origin, dest), meters = 1100.0, seconds = 120.0, steps = emptyList())
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "pinakes")

                override suspend fun overpassCorridor(
                    category: SearchCategory,
                    bands: List<CorridorBand>,
                    box: GeoBox,
                    centre: GeoPoint,
                ) = SourceAnswer.Answered(
                    listOf(
                        OfflinePlace(
                            osm = OsmId(OsmType.Node, 10),
                            name = "Agip Station",
                            point = GeoPoint(47.3750, 8.5400),
                            category = "Petrol station",
                            key = "amenity",
                            value = "fuel",
                        ),
                    ),
                    "overpass",
                )
            }
        lateinit var directions: DirectionsController
        lateinit var alongController: AlongRouteController

        compose.setContent {
            val scope = rememberCoroutineScope()
            directions = remember { DirectionsController(Routing { _, _ -> RouteAnswer.Found(route, "valhalla") }, scope) }
            alongController =
                remember {
                    AlongRouteController(AlongRouteSearch(search, io = Dispatchers.Unconfined), { pts -> pts.map { 60.0 } }, scope)
                }
            val open by directions.directions.collectAsState()
            val alongState by alongController.state.collectAsState()
            LaunchedEffect(Unit) {
                directions.start("osm:node/99", dest, origin, mode = TravelMode.Car)
            }
            val searchUi =
                rememberAlongRouteSearchUi(
                    alongController = alongController,
                    alongState = alongState,
                    directions = directions,
                    voiceInput = null,
                    now = Instant.fromEpochSeconds(1_797_000_000L),
                )
            AlongRouteSearchLifecycleEffect(
                guiding = open?.guiding == true,
                isTransit = open?.mode == TravelMode.Transit,
                arrived = open?.progress?.arrived == true,
                open = open,
                alongController = alongController,
                alongState = alongState,
                onClearGuidedTappedPlace = {},
            )
            PubkyMapsTheme(darkTheme = false) {
                val cur = open
                if (cur != null && cur.guiding) {
                    GuidanceOverlay(
                        guidance =
                            GuidanceUi(
                                directions = cur,
                                placeName = "Kunsthaus",
                                arrival = "12:05",
                                following = true,
                                onRecenter = {},
                                onRouteAgain = {},
                                onEnd = directions::endGuidance,
                                alongRouteSearch = searchUi,
                            ),
                        attribution = emptyList(),
                        snackbarHostState = remember { SnackbarHostState() },
                        onOpenMapData = {},
                    ) {}
                }
            }
        }
        compose.waitUntil(5_000) { directions.directions.value?.status is RouteStatus.Found }
        compose.runOnIdle {
            directions.startGuidance(origin)
            alongController.open()
            alongController.pickTile(AlongRouteTile.Fuel, directions.directions.value!!)
        }
        compose.waitForIdle()
        compose.onNodeWithText("Agip Station").assertIsDisplayed()
        compose.onNodeWithText("End").assertDoesNotExist()

        compose.runOnIdle {
            directions.guide(dest)
        }
        compose.waitForIdle()
        assertFalse(alongController.state.value.open)
        compose.onNodeWithText("You have arrived").assertIsDisplayed()
        compose.onNodeWithText("End").assertIsDisplayed()
    }

    @Test
    fun newRouteWithOpenAlongListClearsOldMinutes() {
        val origin = GeoPoint(47.3700, 8.5400)
        val rerouteOrigin = GeoPoint(47.3710, 8.5450)
        val dest = GeoPoint(47.3800, 8.5400)
        val routeA = Route(points = listOf(origin, dest), meters = 1100.0, seconds = 120.0, steps = emptyList())
        val routeB = Route(points = listOf(rerouteOrigin, dest), meters = 1400.0, seconds = 150.0, steps = emptyList())
        var returnRouteB = false
        val hangSecondOverpass = CompletableDeferred<Unit>()
        var overpassCalls = 0
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "pinakes")

                override suspend fun overpassCorridor(
                    category: SearchCategory,
                    bands: List<CorridorBand>,
                    box: GeoBox,
                    centre: GeoPoint,
                ): SourceAnswer<List<OfflinePlace>> {
                    overpassCalls += 1
                    if (overpassCalls > 1) hangSecondOverpass.await()
                    return SourceAnswer.Answered(
                        listOf(
                            OfflinePlace(
                                osm = OsmId(OsmType.Node, 11),
                                name = "Old Route Cafe",
                                point = GeoPoint(47.3750, 8.5410),
                                category = "Cafe",
                                key = "amenity",
                                value = "cafe",
                            ),
                        ),
                        "overpass",
                    )
                }
            }
        lateinit var directions: DirectionsController
        lateinit var alongController: AlongRouteController

        compose.setContent {
            val scope = rememberCoroutineScope()
            directions =
                remember {
                    DirectionsController(
                        Routing { _, _ -> RouteAnswer.Found(if (returnRouteB) routeB else routeA, "valhalla") },
                        scope,
                    )
                }
            alongController =
                remember {
                    AlongRouteController(AlongRouteSearch(search, io = Dispatchers.Unconfined), { pts -> pts.map { 180.0 } }, scope)
                }
            val open by directions.directions.collectAsState()
            val alongState by alongController.state.collectAsState()
            LaunchedEffect(Unit) {
                directions.start("osm:node/99", dest, origin, mode = TravelMode.Car)
            }
            val searchUi =
                rememberAlongRouteSearchUi(
                    alongController = alongController,
                    alongState = alongState,
                    directions = directions,
                    voiceInput = null,
                    now = Instant.fromEpochSeconds(1_797_000_000L),
                )
            AlongRouteSearchLifecycleEffect(
                guiding = open?.guiding == true,
                isTransit = open?.mode == TravelMode.Transit,
                arrived = open?.progress?.arrived == true,
                open = open,
                alongController = alongController,
                alongState = alongState,
                onClearGuidedTappedPlace = {},
            )
            PubkyMapsTheme(darkTheme = false) {
                val cur = open
                if (cur != null && cur.guiding) {
                    GuidanceOverlay(
                        guidance =
                            GuidanceUi(
                                directions = cur,
                                placeName = "Kunsthaus",
                                arrival = "12:05",
                                following = true,
                                onRecenter = {},
                                onRouteAgain = {},
                                onEnd = directions::endGuidance,
                                alongRouteSearch = searchUi,
                            ),
                        attribution = emptyList(),
                        snackbarHostState = remember { SnackbarHostState() },
                        onOpenMapData = {},
                    ) {}
                }
            }
        }
        compose.waitUntil(5_000) { directions.directions.value?.status is RouteStatus.Found }
        compose.runOnIdle {
            directions.startGuidance(origin)
            alongController.open()
            alongController.pickTile(AlongRouteTile.Coffee, directions.directions.value!!)
        }
        compose.waitForIdle()
        compose.onNodeWithText("Old Route Cafe").assertIsDisplayed()
        compose.onNodeWithText("+3\u00A0min\u00A0· 560\u00A0m", substring = true).assertIsDisplayed()

        compose.runOnIdle {
            returnRouteB = true
            directions.routeAgainFrom(rerouteOrigin)
        }
        compose.waitUntil(5_000) { (directions.directions.value?.status as? RouteStatus.Found)?.route == routeB }
        compose.waitForIdle()
        compose.onNodeWithText("+3 min", substring = true).assertDoesNotExist()
        hangSecondOverpass.complete(Unit)
    }

    @Test
    fun rotationWithPickedStationUpdatesPaddingAndKeepsPinInsideFreeMap() {
        val viewportSize = mutableStateOf(DpSize(412.dp, 915.dp))
        val updates = mutableListOf<AlongRouteFocusTarget>()
        val state =
            AlongRouteState(
                open = true,
                query = "Fuel",
                activeTile = AlongRouteTile.Fuel,
                results = listOf(station(1, 45.46, 9.19, detourSeconds = 60.0)),
                selectedUri = "osm:node/1",
            )

        compose.setContent {
            AlongRouteCameraEffects(
                alongState = state,
                routePosition = { GeoPoint(45.45, 9.18) },
                viewportSize = viewportSize.value,
                layoutDirection = LayoutDirection.Ltr,
                currentZoom = { 15.0 },
                recenterTick = 0,
                onFitBounds = { _ -> },
                onFocusPlace = { focus -> updates += focus },
            )
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { updates.size == 1 }
        assertEquals(136.dp, updates.last().top)

        compose.runOnIdle { viewportSize.value = DpSize(580.dp, 360.dp) }
        compose.waitForIdle()
        compose.waitUntil(5_000) { updates.size == 2 }
        val compactPad = updates.last()
        assertTrue(
            "expected compact vertical padding <= 74% of 360dp, got top=${compactPad.top} bottom=${compactPad.bottom}",
            compactPad.top + compactPad.bottom <= 360.dp * 0.74f,
        )

        compose.runOnIdle { viewportSize.value = DpSize(915.dp, 412.dp) }
        compose.waitForIdle()
        compose.waitUntil(5_000) { updates.size == 3 }
        val widePad = updates.last()
        assertTrue(widePad.left > 300.dp)
        assertEquals(24.dp, widePad.top)
    }

    @Test
    fun panDuringAlongResultsShowsRecenterWhichReFramesCameraOnTap() {
        val state =
            AlongRouteState(
                open = true,
                query = "Fuel",
                activeTile = AlongRouteTile.Fuel,
                results = listOf(station(1, 45.46, 9.19, detourSeconds = 60.0)),
            )
        var following by mutableStateOf(true)
        var recenterTick by mutableIntStateOf(0)
        var boundsCalls = 0

        compose.setContent {
            AlongRouteCameraEffects(
                alongState = state,
                routePosition = { GeoPoint(45.45, 9.18) },
                viewportSize = DpSize(412.dp, 915.dp),
                layoutDirection = LayoutDirection.Ltr,
                currentZoom = { 13.5 },
                recenterTick = recenterTick,
                onFitBounds = { _ -> boundsCalls += 1 },
                onFocusPlace = { _ -> },
            )
            val baseGuidance =
                GuidanceFixtures.ui(
                    following = following,
                    alongRouteSearch =
                        to.pubky.maps.routing.GuidanceSearchUi(
                            state = state,
                            onClose = {},
                            onBackToTiles = {},
                            onPickTile = {},
                            onSubmitQuery = {},
                            onPickPlace = {},
                        ),
                )
            PubkyMapsTheme(darkTheme = false) {
                GuidanceOverlay(
                    guidance =
                        baseGuidance.copy(
                            onRecenter = {
                                following = true
                                recenterTick += 1
                            },
                        ),
                    attribution = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onOpenMapData = {},
                ) {}
            }
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { boundsCalls == 1 }
        compose.onNodeWithContentDescription("Re-centre").assertDoesNotExist()

        compose.runOnIdle { following = false }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Re-centre").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { boundsCalls == 2 }
        assertTrue(following)
    }

    @Test
    fun rerouteWithOpenFuelTileKeepsCheapestAndChosenFuelGrade() {
        val origin = GeoPoint(47.3700, 8.5400)
        val rerouteOrigin = GeoPoint(47.3710, 8.5450)
        val dest = GeoPoint(47.3800, 8.5400)
        val routeA = Route(points = listOf(origin, dest), meters = 1100.0, seconds = 120.0, steps = emptyList())
        val routeB = Route(points = listOf(rerouteOrigin, dest), meters = 1400.0, seconds = 150.0, steps = emptyList())
        var returnRouteB = false
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "pinakes")

                override suspend fun overpassCorridor(
                    category: SearchCategory,
                    bands: List<CorridorBand>,
                    box: GeoBox,
                    centre: GeoPoint,
                ) = SourceAnswer.Answered(
                    listOf(
                        OfflinePlace(
                            osm = OsmId(OsmType.Node, 101),
                            name = "Near Station",
                            point = GeoPoint(47.3730, 8.5405),
                            category = "Petrol station",
                            key = "amenity",
                            value = "fuel",
                        ),
                        OfflinePlace(
                            osm = OsmId(OsmType.Node, 102),
                            name = "Cheap Station",
                            point = GeoPoint(47.3760, 8.5410),
                            category = "Petrol station",
                            key = "amenity",
                            value = "fuel",
                        ),
                    ),
                    "overpass",
                )
            }
        val chMeta =
            FuelCountryMeta(
                country = "ch",
                sourceName = "Test Fuel",
                sourceUrl = "https://fuel.test/",
                rhythmHours = 6,
                priceRhythmHours = 24,
                fetchedAt = 1_798_326_000L,
                file = "ch.json.gz",
            )
        val fuelLookup =
            object : FuelPriceLookup {
                override suspend fun countriesForArea(area: SearchArea): List<String> = emptyList()

                override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = listOf("ch")

                override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer =
                    FuelCountriesAnswer(
                        mapOf(
                            "ch" to
                                LoadedFuelCountry(
                                    chMeta,
                                    listOf(
                                        FuelStation(
                                            "s1",
                                            "ch",
                                            47.3730,
                                            8.5405,
                                            brand = "Near Station",
                                            prices =
                                                listOf(
                                                    FuelPriceEntry(FuelGrade.Petrol95, 1.799, selfServe = true),
                                                    FuelPriceEntry(FuelGrade.Diesel, 1.899, selfServe = true),
                                                ),
                                        ),
                                        FuelStation(
                                            "s2",
                                            "ch",
                                            47.3760,
                                            8.5410,
                                            brand = "Cheap Station",
                                            prices =
                                                listOf(
                                                    FuelPriceEntry(FuelGrade.Petrol95, 1.859, selfServe = true),
                                                    FuelPriceEntry(FuelGrade.Diesel, 1.649, selfServe = true),
                                                ),
                                        ),
                                    ),
                                ),
                        ),
                    )

                override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
            }
        lateinit var directions: DirectionsController
        lateinit var alongController: AlongRouteController

        compose.setContent {
            val scope = rememberCoroutineScope()
            directions =
                remember {
                    DirectionsController(
                        Routing { _, _ -> RouteAnswer.Found(if (returnRouteB) routeB else routeA, "valhalla") },
                        scope,
                    )
                }
            alongController =
                remember {
                    AlongRouteController(
                        AlongRouteSearch(search, fuelPrices = fuelLookup, io = Dispatchers.Unconfined),
                        { pts -> pts.mapIndexed { i, _ -> (i + 1) * 60.0 } },
                        scope,
                    )
                }
            val open by directions.directions.collectAsState()
            val alongState by alongController.state.collectAsState()
            LaunchedEffect(Unit) {
                directions.start("osm:node/99", dest, origin, mode = TravelMode.Car)
            }
            AlongRouteSearchLifecycleEffect(
                guiding = open?.guiding == true,
                isTransit = open?.mode == TravelMode.Transit,
                arrived = open?.progress?.arrived == true,
                open = open,
                alongController = alongController,
                alongState = alongState,
                onClearGuidedTappedPlace = {},
            )
        }
        compose.waitUntil(5_000) { directions.directions.value?.status is RouteStatus.Found }
        compose.runOnIdle {
            directions.startGuidance(origin)
            alongController.open()
            alongController.pickTile(AlongRouteTile.Fuel, directions.directions.value!!)
        }
        compose.waitUntil(5_000) { !alongController.state.value.loading && alongController.state.value.results.size == 2 }
        compose.runOnIdle {
            alongController.setFuelGrade(FuelGrade.Petrol95)
            alongController.toggleCheapestFuel()
        }
        compose.waitForIdle()
        assertTrue(alongController.state.value.sortByCheapest)
        assertEquals(FuelGrade.Petrol95, alongController.state.value.activeFuelGrade)

        compose.runOnIdle {
            returnRouteB = true
            directions.routeAgainFrom(rerouteOrigin)
        }
        compose.waitUntil(5_000) { (directions.directions.value?.status as? RouteStatus.Found)?.route == routeB }
        compose.waitUntil(5_000) { !alongController.state.value.loading && alongController.state.value.results.size == 2 }
        compose.waitForIdle()
        assertTrue(alongController.state.value.sortByCheapest)
        assertEquals(FuelGrade.Petrol95, alongController.state.value.activeFuelGrade)
        assertEquals(
            "Near Station",
            alongController.state.value.results
                .first()
                .result.place.name,
        )
        compose.runOnIdle {
            alongController.setFuelGrade(FuelGrade.Diesel)
        }
        compose.waitForIdle()
        assertEquals(FuelGrade.Diesel, alongController.state.value.activeFuelGrade)
        assertEquals(
            "Cheap Station",
            alongController.state.value.results
                .first()
                .result.place.name,
        )

        // Also verify rerouting with Cheapest + Diesel chosen keeps both Cheapest and Diesel.
        compose.runOnIdle {
            returnRouteB = false
            directions.routeAgainFrom(origin)
        }
        compose.waitUntil(5_000) { (directions.directions.value?.status as? RouteStatus.Found)?.route == routeA }
        compose.waitUntil(5_000) { !alongController.state.value.loading && alongController.state.value.results.size == 2 }
        compose.waitForIdle()
        assertTrue(alongController.state.value.sortByCheapest)
        assertEquals(FuelGrade.Diesel, alongController.state.value.activeFuelGrade)
        assertEquals(
            "Cheap Station",
            alongController.state.value.results
                .first()
                .result.place.name,
        )
    }

    @Test
    fun alongResultsStayOnResultsPastTenSecondReturnAndResumeFollowingOnClose() {
        val origin = GeoPoint(45.4500, 9.1800)
        val driverCamera = GuidedCamera(center = origin, zoom = 17.0, bearing = 0.0, byGesture = false, moving = false)
        val framedCamera = GuidedCamera(center = GeoPoint(45.4600, 9.1900), zoom = 13.5, bearing = 0.0, byGesture = false, moving = false)
        val pannedCamera = GuidedCamera(center = GeoPoint(45.5000, 9.2500), zoom = 13.5, bearing = 0.0, byGesture = true, moving = false)
        val cameraState = mutableStateOf(driverCamera)
        val positions = MutableStateFlow(origin)
        val alongState = mutableStateOf(AlongRouteState(open = false))
        lateinit var latestState: GuidanceFollowingState
        var driverFollowMoves = 0
        var boundsCalls = 0

        compose.setContent {
            val followingState =
                rememberGuidanceFollowingState(
                    guiding = true,
                    alongState = alongState.value,
                    hasTappedPlace = false,
                    positions = positions,
                    cameraKey = Unit,
                    readCamera = { cameraState.value },
                )
            latestState = followingState
            LaunchedEffect(followingState.followsNow) {
                if (!followingState.followsNow) return@LaunchedEffect
                positions.collect {
                    driverFollowMoves += 1
                    cameraState.value = driverCamera
                }
            }
            AlongRouteCameraEffects(
                alongState = alongState.value,
                routePosition = { positions.value },
                viewportSize = DpSize(412.dp, 915.dp),
                layoutDirection = LayoutDirection.Ltr,
                currentZoom = { cameraState.value.zoom },
                recenterTick = followingState.recenterAlongTick,
                onFitBounds = { _ ->
                    followingState.onResultsCameraMove()
                    boundsCalls += 1
                    cameraState.value = framedCamera
                },
                onFocusPlace = { _ -> },
            )
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { driverFollowMoves == 1 }
        assertTrue(latestState.followsNow)

        // Opening along-route results frames them and pauses driver tracking even as GPS updates arrive.
        compose.runOnIdle {
            alongState.value =
                AlongRouteState(
                    open = true,
                    query = "Fuel",
                    activeTile = AlongRouteTile.Fuel,
                    results = listOf(station(1, 45.46, 9.19, detourSeconds = 60.0)),
                )
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { boundsCalls == 1 }
        compose.runOnIdle { positions.value = GeoPoint(45.4505, 9.1800) }
        compose.waitForIdle()
        assertFalse(latestState.followsNow)
        assertEquals(1, driverFollowMoves)

        // Panning away while results show must stay where the user put it past 10 s and > 25 m driving.
        compose.runOnIdle { cameraState.value = pannedCamera }
        compose.waitForIdle()
        assertFalse(latestState.following)
        compose.mainClock.advanceTimeBy(12_000)
        compose.runOnIdle { positions.value = GeoPoint(45.4520, 9.1800) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertFalse(latestState.following)
        assertFalse(latestState.followsNow)
        assertEquals(1, driverFollowMoves)

        // Closing results returns to following the driver immediately.
        compose.runOnIdle { alongState.value = AlongRouteState(open = false) }
        compose.waitForIdle()
        compose.waitUntil(5_000) { latestState.following && latestState.followsNow && driverFollowMoves >= 2 }
    }

    @Test
    fun recenterWhileAlongResultsShowFramesResultsAndPickedStationViaGuidanceFollow() {
        val origin = GeoPoint(45.4500, 9.1800)
        val driverCamera = GuidedCamera(center = origin, zoom = 17.0, bearing = 0.0, byGesture = false, moving = false)
        val framedCamera = GuidedCamera(center = GeoPoint(45.4600, 9.1900), zoom = 13.5, bearing = 0.0, byGesture = false, moving = false)
        val focusCamera = GuidedCamera(center = GeoPoint(45.4600, 9.1900), zoom = 15.0, bearing = 0.0, byGesture = false, moving = false)
        val pannedCamera = GuidedCamera(center = GeoPoint(45.5000, 9.2500), zoom = 13.5, bearing = 0.0, byGesture = true, moving = false)
        val cameraState = mutableStateOf(driverCamera)
        val positions = MutableStateFlow(origin)
        val alongState =
            mutableStateOf(
                AlongRouteState(
                    open = true,
                    query = "Fuel",
                    activeTile = AlongRouteTile.Fuel,
                    results = listOf(station(1, 45.46, 9.19, detourSeconds = 60.0)),
                ),
            )
        lateinit var latestState: GuidanceFollowingState
        var driverFollowMoves = 0
        var boundsCalls = 0
        var focusCalls = 0

        compose.setContent {
            val followingState =
                rememberGuidanceFollowingState(
                    guiding = true,
                    alongState = alongState.value,
                    hasTappedPlace = false,
                    positions = positions,
                    cameraKey = Unit,
                    readCamera = { cameraState.value },
                )
            latestState = followingState
            LaunchedEffect(followingState.followsNow) {
                if (!followingState.followsNow) return@LaunchedEffect
                positions.collect { driverFollowMoves += 1 }
            }
            AlongRouteCameraEffects(
                alongState = alongState.value,
                routePosition = { positions.value },
                viewportSize = DpSize(412.dp, 915.dp),
                layoutDirection = LayoutDirection.Ltr,
                currentZoom = { cameraState.value.zoom },
                recenterTick = followingState.recenterAlongTick,
                onFitBounds = { _ ->
                    followingState.onResultsCameraMove()
                    boundsCalls += 1
                    cameraState.value = framedCamera
                },
                onFocusPlace = { _ ->
                    followingState.onResultsCameraMove()
                    focusCalls += 1
                    cameraState.value = focusCamera
                },
            )
            val baseGuidance =
                GuidanceFixtures.ui(
                    following = followingState.following,
                    alongRouteSearch =
                        to.pubky.maps.routing.GuidanceSearchUi(
                            state = alongState.value,
                            onClose = {},
                            onBackToTiles = {},
                            onPickTile = {},
                            onSubmitQuery = {},
                            onPickPlace = {},
                        ),
                )
            PubkyMapsTheme(darkTheme = false) {
                GuidanceOverlay(
                    guidance = baseGuidance.copy(onRecenter = followingState.onRecenter),
                    attribution = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onOpenMapData = {},
                ) {}
            }
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { boundsCalls == 1 }
        compose.onNodeWithContentDescription("Re-centre").assertDoesNotExist()
        assertEquals(0, driverFollowMoves)

        // Pan away from results, tap Re-centre -> re-frames results, never jumps to driver.
        compose.runOnIdle { cameraState.value = pannedCamera }
        compose.waitForIdle()
        compose.waitUntil(5_000) { !latestState.following }
        compose.onNodeWithContentDescription("Re-centre").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { boundsCalls == 2 }
        assertTrue(latestState.following)
        assertFalse(latestState.followsNow)
        assertEquals(0, driverFollowMoves)

        // With a picked station, panning and tapping Re-centre focuses that station again.
        compose.runOnIdle { alongState.value = alongState.value.copy(selectedUri = "osm:node/1") }
        compose.waitForIdle()
        compose.waitUntil(5_000) { focusCalls == 1 }
        compose.runOnIdle { cameraState.value = pannedCamera }
        compose.waitForIdle()
        compose.waitUntil(5_000) { !latestState.following }
        compose.onNodeWithContentDescription("Re-centre").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { focusCalls == 2 }
        assertTrue(latestState.following)
        assertFalse(latestState.followsNow)
        assertEquals(0, driverFollowMoves)
    }

    @Test
    fun changingVehicleFuelViaDirectionsUpdatesAlongRouteActiveFuelGrade() {
        val origin = GeoPoint(47.3700, 8.5400)
        val dest = GeoPoint(47.3800, 8.5400)
        val route = Route(points = listOf(origin, dest), meters = 1100.0, seconds = 120.0, steps = emptyList())
        var configuredFuel: String? = "fuel:diesel"
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "pinakes")

                override suspend fun overpassCorridor(
                    category: SearchCategory,
                    bands: List<CorridorBand>,
                    box: GeoBox,
                    centre: GeoPoint,
                ) = SourceAnswer.Answered(
                    listOf(
                        OfflinePlace(
                            osm = OsmId(OsmType.Node, 201),
                            name = "Fuel Stop",
                            point = GeoPoint(47.3730, 8.5405),
                            category = "Petrol station",
                            key = "amenity",
                            value = "fuel",
                        ),
                    ),
                    "overpass",
                )
            }
        val chMeta =
            FuelCountryMeta(
                country = "ch",
                sourceName = "Test Fuel",
                sourceUrl = "https://fuel.test/",
                rhythmHours = 6,
                priceRhythmHours = 24,
                fetchedAt = 1_798_326_000L,
                file = "ch.json.gz",
            )
        val fuelLookup =
            object : FuelPriceLookup {
                override suspend fun countriesForArea(area: SearchArea): List<String> = emptyList()

                override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = listOf("ch")

                override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer =
                    FuelCountriesAnswer(
                        mapOf(
                            "ch" to
                                LoadedFuelCountry(
                                    chMeta,
                                    listOf(
                                        FuelStation(
                                            "s1",
                                            "ch",
                                            47.3730,
                                            8.5405,
                                            brand = "Fuel Stop",
                                            prices =
                                                listOf(
                                                    FuelPriceEntry(FuelGrade.Petrol95, 1.799, selfServe = true),
                                                    FuelPriceEntry(FuelGrade.Diesel, 1.899, selfServe = true),
                                                ),
                                        ),
                                    ),
                                ),
                        ),
                    )

                override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
            }
        lateinit var directions: DirectionsController
        lateinit var alongController: AlongRouteController

        compose.setContent {
            val scope = rememberCoroutineScope()
            directions =
                remember {
                    DirectionsController(
                        Routing { _, _ -> RouteAnswer.Found(route, "valhalla") },
                        scope,
                    )
                }
            alongController =
                remember {
                    AlongRouteController(
                        AlongRouteSearch(
                            placeSearch = search,
                            fuelPrices = fuelLookup,
                            preferredFuel = { configuredFuel },
                            io = Dispatchers.Unconfined,
                        ),
                        { pts -> pts.map { 60.0 } },
                        scope,
                    )
                }
            val open by directions.directions.collectAsState()
            val alongState by alongController.state.collectAsState()
            LaunchedEffect(Unit) {
                directions.start("osm:node/99", dest, origin, mode = TravelMode.Car)
            }
            AlongRouteVehicleSyncEffect(alongController, directions)
            AlongRouteSearchLifecycleEffect(
                guiding = open?.guiding == true,
                isTransit = open?.mode == TravelMode.Transit,
                arrived = open?.progress?.arrived == true,
                open = open,
                alongController = alongController,
                alongState = alongState,
                onClearGuidedTappedPlace = {},
            )
        }
        compose.waitUntil(5_000) { directions.directions.value?.status is RouteStatus.Found }
        compose.runOnIdle {
            directions.startGuidance(origin)
            alongController.open()
            alongController.pickTile(AlongRouteTile.Fuel, directions.directions.value!!)
        }
        compose.waitUntil(5_000) { alongController.state.value.activeFuelGrade == FuelGrade.Diesel }

        compose.runOnIdle {
            configuredFuel = "fuel:octane_95"
            directions.onVehicleChanged(VehicleProfile(fuelOrPlug = configuredFuel))
        }
        compose.waitUntil(5_000) { alongController.state.value.activeFuelGrade == FuelGrade.Petrol95 }
    }

    @Test
    fun leavingNearEveningWithEmptyAheadResultsResumesFollowingAndShowsRecenter() {
        val origin = GeoPoint(46.0, 8.0)
        val driverCamera = GuidedCamera(center = origin, zoom = 17.0, bearing = 0.0, byGesture = false, moving = false)
        val eveningCamera = GuidedCamera(center = GeoPoint(49.0, 8.0), zoom = 13.0, bearing = 0.0, byGesture = false, moving = false)
        val pannedCamera = GuidedCamera(center = GeoPoint(46.2, 8.2), zoom = 15.0, bearing = 0.0, byGesture = true, moving = false)
        val cameraState = mutableStateOf(driverCamera)
        val positions = MutableStateFlow(origin)
        val alongState =
            mutableStateOf(
                AlongRouteState(
                    open = true,
                    query = "Overnight",
                    activeTile = AlongRouteTile.Overnight,
                    nearEvening = true,
                    results = listOf(station(1, 49.0, 8.0, detourSeconds = 120.0)),
                ),
            )
        lateinit var latestState: GuidanceFollowingState
        var driverFollowMoves = 0
        var boundsCalls = 0

        compose.setContent {
            val followingState =
                rememberGuidanceFollowingState(
                    guiding = true,
                    alongState = alongState.value,
                    hasTappedPlace = false,
                    positions = positions,
                    cameraKey = Unit,
                    readCamera = { cameraState.value },
                )
            latestState = followingState
            LaunchedEffect(followingState.followsNow) {
                if (!followingState.followsNow) return@LaunchedEffect
                positions.collect {
                    driverFollowMoves += 1
                    cameraState.value = driverCamera
                }
            }
            AlongRouteCameraEffects(
                alongState = alongState.value,
                routePosition = { positions.value },
                viewportSize = DpSize(412.dp, 915.dp),
                layoutDirection = LayoutDirection.Ltr,
                currentZoom = { cameraState.value.zoom },
                recenterTick = followingState.recenterAlongTick,
                onFitBounds = { _ ->
                    followingState.onResultsCameraMove()
                    boundsCalls += 1
                    cameraState.value = eveningCamera
                },
                onFocusPlace = { _ -> },
            )
            val baseGuidance =
                GuidanceFixtures.ui(
                    following = followingState.following,
                    alongRouteSearch =
                        to.pubky.maps.routing.GuidanceSearchUi(
                            state = alongState.value,
                            onClose = {},
                            onBackToTiles = {},
                            onSubmitQuery = {},
                            onPickTile = {},
                            onPickPlace = {},
                        ),
                )
            PubkyMapsTheme(darkTheme = false) {
                GuidanceOverlay(
                    guidance = baseGuidance.copy(onRecenter = followingState.onRecenter),
                    attribution = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onOpenMapData = {},
                ) {}
            }
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { boundsCalls == 1 }
        assertFalse(latestState.followsNow)
        assertEquals(0, driverFollowMoves)

        // Toggle Near 20:00 off (loading briefly, then empty results ahead): map must return to the driver.
        compose.runOnIdle {
            alongState.value = alongState.value.copy(nearEvening = false, loading = true, results = emptyList())
        }
        compose.waitForIdle()
        assertEquals(0, driverFollowMoves)

        compose.runOnIdle {
            alongState.value = alongState.value.copy(loading = false, results = emptyList())
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { latestState.following && latestState.followsNow && driverFollowMoves >= 1 }

        // If the user pans away while empty results are displayed, Re-centre is visible and returns to the driver.
        compose.runOnIdle { cameraState.value = pannedCamera }
        compose.waitForIdle()
        compose.waitUntil(5_000) { !latestState.following }
        compose.onNodeWithContentDescription("Re-centre").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { latestState.following && latestState.followsNow }

        // Clearing an empty local filter with the same searchId and results re-frames the pins instead of staying at the driver.
        val eveningPins = listOf(station(1, 49.0, 8.0, detourSeconds = 120.0))
        compose.runOnIdle {
            alongState.value = alongState.value.copy(nearEvening = true, results = eveningPins)
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { boundsCalls == 2 }
        compose.runOnIdle {
            alongState.value = alongState.value.copy(results = emptyList())
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { latestState.following && latestState.followsNow }
        compose.runOnIdle {
            alongState.value = alongState.value.copy(results = eveningPins)
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { boundsCalls == 3 && !latestState.followsNow }
    }

    @Test
    fun pickingNearEveningPlaceInsertsAfterEarlierStopsWhileOrdinaryPickGoesFirst() {
        // 445 km route north: Stop 1 at 111 km (index 1), Stop 2 at 389 km (index 3), destination at 445 km.
        val p0 = GeoPoint(46.0, 8.0)
        val p1 = GeoPoint(47.0, 8.0)
        val p2 = GeoPoint(48.8, 8.0)
        val p3 = GeoPoint(49.5, 8.0)
        val p4 = GeoPoint(50.0, 8.0)
        val line = listOf(p0, p1, p2, p3, p4)
        val stop100 =
            to.pubky.maps.routing
                .RouteStop("osm:node/10", p1, "Daytime Stop")
        val stop400 =
            to.pubky.maps.routing
                .RouteStop("osm:node/40", p3, "Late Stop")
        val initialRoute =
            Route(
                line,
                seconds = 14_400.0,
                meters = 445_000.0,
                legs =
                    listOf(
                        to.pubky.maps.routing
                            .RouteLeg(3_600.0, 111_000.0, endPointIndex = 1),
                        to.pubky.maps.routing
                            .RouteLeg(9_000.0, 278_000.0, endPointIndex = 3),
                        to.pubky.maps.routing
                            .RouteLeg(1_800.0, 56_000.0, endPointIndex = 4),
                    ),
            )
        val askedStops = mutableListOf<List<GeoPoint>>()
        val emptySearch =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "pinakes")
            }
        lateinit var directions: DirectionsController
        lateinit var alongController: AlongRouteController
        lateinit var searchUi: to.pubky.maps.routing.GuidanceSearchUi
        val alongState =
            mutableStateOf(
                AlongRouteState(
                    open = true,
                    query = "Overnight",
                    activeTile = AlongRouteTile.Overnight,
                    nearEvening = true,
                ),
            )

        compose.setContent {
            val scope = rememberCoroutineScope()
            directions =
                remember {
                    DirectionsController(
                        Routing { pts, _ ->
                            askedStops += pts
                            RouteAnswer.Found(initialRoute, "https://v.test")
                        },
                        scope,
                    )
                }
            alongController =
                remember {
                    AlongRouteController(AlongRouteSearch(emptySearch, io = Dispatchers.Unconfined), { pts -> pts.map { null } }, scope)
                }
            LaunchedEffect(Unit) {
                directions.start("osm:node/99", p4, p0, mode = TravelMode.Car)
            }
            searchUi =
                rememberAlongRouteSearchUi(
                    alongController = alongController,
                    alongState = alongState.value,
                    directions = directions,
                    voiceInput = null,
                    now = Instant.fromEpochSeconds(1_797_000_000L),
                )
        }
        compose.waitUntil(5_000) { directions.directions.value?.status is RouteStatus.Found }
        compose.runOnIdle {
            directions.addStop(stop100)
        }
        compose.waitUntil(5_000) {
            directions.directions.value
                ?.stops
                ?.size == 1
        }
        compose.runOnIdle {
            directions.addStop(stop400)
        }
        compose.waitUntil(5_000) {
            directions.directions.value
                ?.stops
                ?.size == 2
        }
        compose.runOnIdle {
            directions.startGuidance(p0)
            alongController.open()
            // Near 20:00 campsite at 311 km (~p2): must be inserted between stop100 and stop400.
            searchUi.onPickPlace(
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place = PlaceRef("osm:node/20", "Camp 20:00", p2, OsmId(OsmType.Node, 20), PlaceSource.Map),
                            kind = PlaceKind.CampSite,
                        ),
                    detourMeters = 40.0,
                    alongMeters = 311_000.0,
                ),
            )
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            directions.directions.value
                ?.stops
                ?.size == 3
        }
        assertEquals(
            listOf("Daytime Stop", "Camp 20:00", "Late Stop"),
            directions.directions.value
                ?.stops
                ?.map { it.name },
        )
        assertEquals(listOf(p0, p1, p2, p3, p4), askedStops.last())

        // Switching to ordinary along-route results (nearEvening = false) still prepends first.
        compose.runOnIdle {
            alongState.value = alongState.value.copy(nearEvening = false)
            alongController.open()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            searchUi.onPickPlace(
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place = PlaceRef("osm:node/5", "Coffee", GeoPoint(46.2, 8.0), OsmId(OsmType.Node, 5), PlaceSource.Map),
                            kind = PlaceKind.Cafe,
                        ),
                    detourMeters = 20.0,
                    alongMeters = 22_000.0,
                ),
            )
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            directions.directions.value
                ?.stops
                ?.size == 4
        }
        assertEquals(
            listOf("Coffee", "Daytime Stop", "Camp 20:00", "Late Stop"),
            directions.directions.value
                ?.stops
                ?.map { it.name },
        )
    }

    @Test
    fun searchNearEveningDriveOnAndPickInsertsBeforeLaterStop() {
        val p0 = GeoPoint(46.0, 8.0) // 0 km
        val pos50 = GeoPoint(46.45, 8.0) // ~50 km
        val pos60 = GeoPoint(46.54, 8.0) // ~60 km
        val pCamp = GeoPoint(49.4, 8.0) // ~378 km
        val pLateStop = GeoPoint(49.45, 8.0) // ~383.6 km (5.6 km past pCamp)
        val pDest = GeoPoint(50.0, 8.0) // ~444.8 km
        val line = listOf(p0, pCamp, pLateStop, pDest)
        val lateStop = RouteStop("osm:node/40", pLateStop, "Late Stop")
        val initialRoute =
            Route(
                line,
                seconds = 14_400.0,
                meters = 444_800.0,
                legs =
                    listOf(
                        RouteLeg(12_420.0, 383_600.0, endPointIndex = 2),
                        RouteLeg(1_980.0, 61_200.0, endPointIndex = 3),
                    ),
            )
        val campOffline =
            OfflinePlace(
                osm = OsmId(OsmType.Node, 20),
                name = "Camp 20:00",
                point = pCamp,
                category = "Campsite",
                key = "tourism",
                value = "camp_site",
            )
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "pinakes")

                override suspend fun overpassCorridor(
                    category: SearchCategory,
                    bands: List<CorridorBand>,
                    box: GeoBox,
                    centre: GeoPoint,
                ) = SourceAnswer.Answered(listOf(campOffline), "overpass")
            }
        val zurich = TimeZone.of("Europe/Zurich")
        val fixedNow = LocalDateTime(2026, 12, 29, 17, 0).toInstant(zurich)
        lateinit var directions: DirectionsController
        lateinit var alongController: AlongRouteController
        lateinit var searchUi: to.pubky.maps.routing.GuidanceSearchUi

        compose.setContent {
            val scope = rememberCoroutineScope()
            directions =
                remember {
                    DirectionsController(
                        Routing { _, _ -> RouteAnswer.Found(initialRoute, "https://v.test") },
                        scope,
                    )
                }
            alongController =
                remember {
                    AlongRouteController(
                        AlongRouteSearch(
                            search,
                            io = Dispatchers.Unconfined,
                            clock = { PlaceClock(fixedNow, zurich, zonesVersion = 1) },
                            ensureTimeZonesLoaded = {},
                        ),
                        { pts -> pts.map { 60.0 } },
                        scope,
                        detourSecondsFrom = { pts, _ -> pts.map { 60.0 } },
                    )
                }
            val alongState by alongController.state.collectAsState()
            LaunchedEffect(Unit) {
                directions.start("osm:node/99", pDest, p0, mode = TravelMode.Car)
            }
            searchUi =
                rememberAlongRouteSearchUi(
                    alongController = alongController,
                    alongState = alongState,
                    directions = directions,
                    voiceInput = null,
                    now = fixedNow,
                )
        }
        compose.waitUntil(5_000) { directions.directions.value?.status is RouteStatus.Found }
        compose.runOnIdle { directions.addStop(lateStop) }
        compose.waitUntil(5_000) {
            directions.directions.value
                ?.stops
                ?.size == 1
        }
        compose.runOnIdle {
            directions.startGuidance(p0)
            directions.guide(pos50)
            alongController.open()
            alongController.pickTile(AlongRouteTile.Overnight, directions.directions.value!!)
        }
        compose.waitUntil(5_000) {
            val s = alongController.state.value
            !s.loading && s.eveningWindow != null
        }
        compose.runOnIdle {
            alongController.toggleNearEvening(directions.directions.value!!)
        }
        compose.waitUntil(5_000) {
            val s = alongController.state.value
            s.nearEvening && !s.loading && s.results.isNotEmpty()
        }
        // Drive 10 km past the search point before tapping Add stop.
        compose.runOnIdle {
            directions.guide(pos60)
        }
        compose.waitForIdle()
        compose.runOnIdle {
            searchUi.onPickPlace(
                alongController.state.value.results
                    .single(),
            )
        }
        compose.waitUntil(5_000) {
            directions.directions.value
                ?.stops
                ?.size == 2
        }
        assertEquals(
            listOf("Camp 20:00", "Late Stop"),
            directions.directions.value
                ?.stops
                ?.map { it.name },
        )
    }

    @Test
    fun pickingStaleNearEveningResultAfterRerouteProjectsOntoNewRoute() {
        val p0 = GeoPoint(46.0, 8.0) // 0 km
        val pos50 = GeoPoint(46.45, 8.0) // ~50 km
        val pCamp = GeoPoint(49.4, 8.0) // ~378 km on initialRoute, ~328 km on reroutedRoute
        val pLateStop = GeoPoint(49.45, 8.0) // ~383.6 km on initialRoute, ~333.6 km on reroutedRoute
        val pDest = GeoPoint(50.0, 8.0) // ~444.8 km
        val initialLine = listOf(p0, pCamp, pLateStop, pDest)
        val reroutedLine = listOf(pos50, pCamp, pLateStop, pDest)
        val lateStop = RouteStop("osm:node/40", pLateStop, "Late Stop")
        val initialRoute =
            Route(
                initialLine,
                seconds = 14_400.0,
                meters = 444_800.0,
                legs =
                    listOf(
                        RouteLeg(12_420.0, 383_600.0, endPointIndex = 2),
                        RouteLeg(1_980.0, 61_200.0, endPointIndex = 3),
                    ),
            )
        val reroutedRoute =
            Route(
                reroutedLine,
                seconds = 12_780.0,
                meters = 394_800.0,
                legs =
                    listOf(
                        RouteLeg(10_800.0, 333_600.0, endPointIndex = 2),
                        RouteLeg(1_980.0, 61_200.0, endPointIndex = 3),
                    ),
            )
        var currentRoute = initialRoute
        lateinit var directions: DirectionsController
        lateinit var alongController: AlongRouteController
        lateinit var searchUi: to.pubky.maps.routing.GuidanceSearchUi
        val alongState =
            mutableStateOf(
                AlongRouteState(
                    open = true,
                    query = "Overnight",
                    activeTile = AlongRouteTile.Overnight,
                    nearEvening = true,
                    searchedRoute = initialRoute,
                ),
            )
        val emptySearch =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "pinakes")
            }

        compose.setContent {
            val scope = rememberCoroutineScope()
            directions =
                remember {
                    DirectionsController(
                        Routing { _, _ -> RouteAnswer.Found(currentRoute, "https://v.test") },
                        scope,
                    )
                }
            alongController =
                remember {
                    AlongRouteController(AlongRouteSearch(emptySearch, io = Dispatchers.Unconfined), { pts -> pts.map { null } }, scope)
                }
            LaunchedEffect(Unit) {
                directions.start("osm:node/99", pDest, p0, mode = TravelMode.Car)
            }
            searchUi =
                rememberAlongRouteSearchUi(
                    alongController = alongController,
                    alongState = alongState.value,
                    directions = directions,
                    voiceInput = null,
                    now = Instant.fromEpochSeconds(1_797_000_000L),
                )
        }
        compose.waitUntil(5_000) { directions.directions.value?.status is RouteStatus.Found }
        compose.runOnIdle { directions.addStop(lateStop) }
        compose.waitUntil(5_000) {
            directions.directions.value
                ?.stops
                ?.size == 1
        }
        compose.runOnIdle {
            directions.startGuidance(p0)
            currentRoute = reroutedRoute
            directions.routeAgainFrom(pos50)
        }
        compose.waitUntil(5_000) {
            (directions.directions.value?.status as? RouteStatus.Found)?.route == reroutedRoute
        }
        compose.runOnIdle {
            alongController.open()
            // Pick a stale AlongRoutePlace from initialRoute (routeAlongMeters ~378 km > rerouted Late Stop ~333.6 km).
            searchUi.onPickPlace(
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place = PlaceRef("osm:node/20", "Camp 20:00", pCamp, OsmId(OsmType.Node, 20), PlaceSource.Map),
                            kind = PlaceKind.CampSite,
                        ),
                    detourMeters = 40.0,
                    alongMeters = 378_000.0,
                    routeAlongMeters = 378_000.0,
                ),
            )
        }
        compose.waitUntil(5_000) {
            directions.directions.value
                ?.stops
                ?.size == 2
        }
        assertEquals(
            listOf("Camp 20:00", "Late Stop"),
            directions.directions.value
                ?.stops
                ?.map { it.name },
        )
    }

    @Test
    fun plannedAlongRouteOvernightNearEveningInsertsStopInRouteOrderAndClosesCleanly() {
        val p0 = GeoPoint(46.0, 8.0)
        val pEarly = GeoPoint(47.0, 8.0)
        val pCamp = GeoPoint(49.0, 8.0)
        val pLate = GeoPoint(49.5, 8.0)
        val pDest = GeoPoint(50.0, 8.0)
        val baseLine = listOf(p0, pEarly, pCamp, pLate, pDest)
        val plannedRoute =
            Route(
                baseLine,
                seconds = 14_400.0,
                meters = 444_800.0,
                legs =
                    listOf(
                        RouteLeg(3_600.0, 111_200.0, endPointIndex = 1),
                        RouteLeg(9_000.0, 278_000.0, endPointIndex = 3),
                        RouteLeg(1_800.0, 55_600.0, endPointIndex = 4),
                    ),
            )
        val earlyStop = RouteStop("osm:node/10", pEarly, "Early Stop")
        val lateStop = RouteStop("osm:node/40", pLate, "Late Stop")
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "pinakes")

                override suspend fun overpassCorridor(
                    category: SearchCategory,
                    bands: List<CorridorBand>,
                    box: GeoBox,
                    centre: GeoPoint,
                ) = SourceAnswer.Answered(
                    listOf(
                        OfflinePlace(
                            osm = OsmId(OsmType.Node, 20),
                            name = "Camp 20:00",
                            point = pCamp,
                            category = "Campsite",
                            key = "tourism",
                            value = "camp_site",
                        ),
                    ),
                    "overpass",
                )
            }
        val zurich = TimeZone.of("Europe/Zurich")
        val fixedNow = LocalDateTime(2026, 12, 29, 17, 0).toInstant(zurich)
        val fixedClock = PlaceClock(fixedNow, zurich)
        lateinit var directions: DirectionsController
        lateinit var alongController: AlongRouteController

        compose.setContent {
            val scope = rememberCoroutineScope()
            directions =
                remember {
                    DirectionsController(Routing { _, _ -> RouteAnswer.Found(plannedRoute, "https://v.test") }, scope)
                }
            alongController =
                remember {
                    AlongRouteController(
                        AlongRouteSearch(
                            search,
                            io = Dispatchers.Unconfined,
                            clock = { fixedClock },
                            ensureTimeZonesLoaded = {},
                        ),
                        detourSeconds = { pts -> pts.map { 60.0 } },
                        scope = scope,
                        detourSecondsFrom = { pts, _ -> pts.map { 180.0 } },
                    )
                }
            val open by directions.directions.collectAsState()
            val alongState by alongController.state.collectAsState()
            LaunchedEffect(Unit) {
                directions.start("osm:node/99", pDest, p0, mode = TravelMode.Car, stops = listOf(earlyStop, lateStop))
            }
            val plannedUi =
                if (open != null && !open!!.guiding && alongState.open && alongState.showingResults) {
                    rememberAlongRouteSearchUi(
                        alongController = alongController,
                        alongState = alongState,
                        directions = directions,
                        voiceInput = null,
                        now = fixedNow,
                        hasTileSheet = false,
                    )
                } else {
                    null
                }
            PubkyMapsTheme(darkTheme = false) {
                RouteScreen(
                    route = open?.let { RouteFixtures.ui(it) },
                    plannedAlongSearch = plannedUi,
                )
            }
        }
        compose.waitUntil(5_000) { directions.directions.value?.status is RouteStatus.Found }
        compose.runOnIdle {
            alongController.pickTile(AlongRouteTile.Overnight, directions.directions.value!!, nearEvening = true)
        }
        compose.waitUntil(5_000) {
            val s = alongController.state.value
            s.nearEvening && !s.loading && s.results.isNotEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithText("Overnight").assertIsDisplayed()
        compose.onNodeWithText("Near 20:00").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
        compose.onNodeWithText("Camp 20:00").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
        compose.onNodeWithText("Camp 20:00").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add stop").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            !alongController.state.value.open &&
                directions.directions.value
                    ?.stops
                    ?.size == 3
        }
        assertEquals(
            listOf("Early Stop", "Camp 20:00", "Late Stop"),
            directions.directions.value
                ?.stops
                ?.map { it.name },
        )

        // SystemBack on a picked result returns to the list; SystemBack on the list closes the overlay without adding a stop.
        compose.runOnIdle {
            alongController.pickTile(AlongRouteTile.Overnight, directions.directions.value!!, nearEvening = true)
        }
        compose.waitUntil(5_000) {
            val s = alongController.state.value
            s.nearEvening && !s.loading && s.results.isNotEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithText("Camp 20:00").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add stop").assertIsDisplayed()
        val pressBack = {
            compose.runOnUiThread<Unit> {
                (compose as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>)
                    .activity
                    .onBackPressedDispatcher
                    .onBackPressed()
            }
        }
        pressBack()
        compose.waitForIdle()
        assertTrue(alongController.state.value.open)
        assertTrue(alongController.state.value.selectedUri == null)
        compose.onNodeWithText("Overnight").assertIsDisplayed()

        pressBack()
        compose.waitForIdle()
        assertFalse(alongController.state.value.open)
        assertEquals(
            3,
            directions.directions.value
                ?.stops
                ?.size,
        )

        // Closing via Close button also returns to the planned route panel without adding a stop.
        compose.runOnIdle {
            alongController.pickTile(AlongRouteTile.Overnight, directions.directions.value!!, nearEvening = true)
        }
        compose.waitUntil(5_000) {
            val s = alongController.state.value
            s.nearEvening && !s.loading && s.results.isNotEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertFalse(alongController.state.value.open)
    }

    @Test
    fun plannedAlongRouteNearEveningOffStillInsertsInOrderAndIgnoresDuplicateTap() {
        val p0 = GeoPoint(46.0, 8.0)
        val pEarly = GeoPoint(46.05, 8.0)
        val pMid = GeoPoint(46.15, 8.0)
        val pLate = GeoPoint(49.5, 8.0)
        val pDest = GeoPoint(50.0, 8.0)
        val baseLine = listOf(p0, pEarly, pMid, pLate, pDest)
        val plannedRoute =
            Route(
                baseLine,
                seconds = 14_400.0,
                meters = 444_800.0,
                legs =
                    listOf(
                        RouteLeg(300.0, 5_560.0, endPointIndex = 1),
                        RouteLeg(12_300.0, 383_640.0, endPointIndex = 3),
                        RouteLeg(1_800.0, 55_600.0, endPointIndex = 4),
                    ),
            )
        val earlyStop = RouteStop("osm:node/10", pEarly, "Early Stop")
        val lateStop = RouteStop("osm:node/40", pLate, "Late Stop")
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "pinakes")

                override suspend fun overpassCorridor(
                    category: SearchCategory,
                    bands: List<CorridorBand>,
                    box: GeoBox,
                    centre: GeoPoint,
                ) = SourceAnswer.Answered(
                    listOf(
                        OfflinePlace(
                            osm = OsmId(OsmType.Node, 20),
                            name = "Start Camp",
                            point = pMid,
                            category = "Campsite",
                            key = "tourism",
                            value = "camp_site",
                        ),
                    ),
                    "overpass",
                )
            }
        val zurich = TimeZone.of("Europe/Zurich")
        val fixedNow = LocalDateTime(2026, 12, 29, 17, 0).toInstant(zurich)
        val fixedClock = PlaceClock(fixedNow, zurich)
        lateinit var directions: DirectionsController
        lateinit var alongController: AlongRouteController
        lateinit var latestSearchUi: to.pubky.maps.routing.GuidanceSearchUi
        var showExitingOverlay by mutableStateOf(false)

        compose.setContent {
            val scope = rememberCoroutineScope()
            directions =
                remember {
                    DirectionsController(Routing { _, _ -> RouteAnswer.Found(plannedRoute, "https://v.test") }, scope)
                }
            alongController =
                remember {
                    AlongRouteController(
                        AlongRouteSearch(
                            search,
                            io = Dispatchers.Unconfined,
                            clock = { fixedClock },
                            ensureTimeZonesLoaded = {},
                        ),
                        detourSeconds = { pts -> pts.map { 60.0 } },
                        scope = scope,
                        detourSecondsFrom = { pts, _ -> pts.map { 180.0 } },
                    )
                }
            val open by directions.directions.collectAsState()
            val alongState by alongController.state.collectAsState()
            LaunchedEffect(Unit) {
                directions.start("osm:node/99", pDest, p0, mode = TravelMode.Car, stops = listOf(earlyStop, lateStop))
            }
            val searchUi =
                rememberAlongRouteSearchUi(
                    alongController = alongController,
                    alongState = alongState,
                    directions = directions,
                    voiceInput = null,
                    now = fixedNow,
                    hasTileSheet = false,
                )
            latestSearchUi = searchUi
            PubkyMapsTheme(darkTheme = false) {
                RouteScreen(
                    route = open?.let { RouteFixtures.ui(it) },
                    plannedAlongSearch =
                        searchUi.takeIf {
                            showExitingOverlay ||
                                (open != null && !open!!.guiding && alongState.open && alongState.showingResults)
                        },
                )
            }
        }
        compose.waitUntil(5_000) { directions.directions.value?.status is RouteStatus.Found }
        compose.runOnIdle {
            alongController.pickTile(AlongRouteTile.Overnight, directions.directions.value!!, nearEvening = false)
        }
        compose.waitUntil(5_000) {
            val s = alongController.state.value
            !s.nearEvening && !s.loading && s.results.isNotEmpty()
        }
        val picked =
            alongController.state.value.results
                .single()
        compose.runOnIdle {
            // Two rapid taps on Add stop: second arrives after alongController.close() while sheet slides out.
            latestSearchUi.onPickPlace(picked)
            latestSearchUi.onPickPlace(picked)
        }
        compose.waitUntil(5_000) {
            !alongController.state.value.open &&
                directions.directions.value
                    ?.stops
                    ?.size == 3
        }
        assertEquals(
            listOf("Early Stop", "Start Camp", "Late Stop"),
            directions.directions.value
                ?.stops
                ?.map { it.name },
        )

        // While PlannedAlongRouteOverlay is animating out (active = false), Add stop must be disabled.
        compose.runOnIdle {
            alongController.pickTile(AlongRouteTile.Overnight, directions.directions.value!!, nearEvening = false)
        }
        compose.waitUntil(5_000) {
            val s = alongController.state.value
            !s.loading && s.results.isNotEmpty()
        }
        compose.runOnIdle {
            alongController.selectPlace(picked.result.place.uri)
            showExitingOverlay = true
        }
        compose.waitForIdle()
        compose.onNodeWithText("Add stop").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            alongController.close()
            showExitingOverlay = false
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onAllNodesWithText("Add stop").filter(isNotEnabled()).assertCountEquals(1)
        compose.mainClock.autoAdvance = true
    }
}
