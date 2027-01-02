package to.pubky.maps.map

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.fuel.FuelCountriesAnswer
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelManifest
import to.pubky.maps.fuel.FuelPriceDiskCache
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelPriceLookup
import to.pubky.maps.fuel.FuelPriceRepository
import to.pubky.maps.fuel.FuelPriceSource
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationGrid
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.fuel.LoadedFuelCountry
import to.pubky.maps.fuel.fuelStationUri
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.search.InMemoryRecentSearchStore
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SourceAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MapFuelPinsTest {
    private val nowEpochSec = 1_800_000_000L

    private fun italyMeta(
        sourceUrl: String = "https://www.mimit.gov.it/",
        rhythmHours: Int = 60,
        priceRhythmHours: Int = 168,
        fetchedAt: Long = nowEpochSec - 1_800L,
    ) = FuelCountryMeta(
        country = "it",
        sourceName = "MIMIT",
        sourceUrl = sourceUrl,
        rhythmHours = rhythmHours,
        priceRhythmHours = priceRhythmHours,
        fetchedAt = fetchedAt,
        sourceUpdatedAt = fetchedAt,
        file = "it-12345678.json.gz",
    )

    private fun denmarkMeta() =
        FuelCountryMeta(
            country = "dk",
            sourceName = "OK, Shell & Q8/F24 (BEK 1351/2025)",
            sourceUrl = "https://mobility-prices.ok.dk/",
            rhythmHours = 36,
            priceRhythmHours = 72,
            fetchedAt = nowEpochSec - 1_800L,
            sourceUpdatedAt = nowEpochSec - 1_800L,
            file = "dk-12345678.json.gz",
            currency = "DKK",
        )

    private fun station(
        id: String,
        lat: Double,
        lon: Double,
        prices: List<FuelPriceEntry>,
        country: String = "it",
    ) = FuelStation(
        id = id,
        country = country,
        lat = lat,
        lon = lon,
        brand = "Eni",
        name = "Station $id",
        prices = prices,
    )

    @Test
    fun collectMapFuelStationsInViewSkipsCountryMaxOutOfBoxAndCapsNearest() {
        val view = GeoBox(west = 9.10, south = 45.40, east = 9.20, north = 45.50)
        val inCentre =
            station(
                "center",
                45.450,
                9.150,
                listOf(FuelPriceEntry(FuelGrade.Diesel, 1.699, updatedAtEpochSec = nowEpochSec - 600L)),
            )
        val inEdge =
            station(
                "edge",
                45.490,
                9.190,
                listOf(FuelPriceEntry(FuelGrade.Diesel, 1.659, updatedAtEpochSec = nowEpochSec - 600L)),
            )
        val outside =
            station(
                "outside",
                45.550,
                9.250,
                listOf(FuelPriceEntry(FuelGrade.Diesel, 1.499, updatedAtEpochSec = nowEpochSec - 600L)),
            )
        val itMeta = italyMeta()
        val luMeta =
            FuelCountryMeta(
                country = "lu",
                sourceName = "ILR",
                sourceUrl = "https://ilr.lu/",
                rhythmHours = 36,
                priceRhythmHours = 72,
                fetchedAt = nowEpochSec,
                file = "lu-12345678.json.gz",
            )
        val answer =
            FuelCountriesAnswer(
                mapOf(
                    "it" to
                        LoadedFuelCountry(
                            itMeta,
                            listOf(inEdge, outside, inCentre),
                            FuelStationGrid.build(listOf(inEdge, outside, inCentre)),
                        ),
                    "lu" to
                        LoadedFuelCountry(
                            luMeta,
                            emptyList(),
                            FuelStationGrid.build(emptyList()),
                            maxPrices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.45)),
                        ),
                ),
            )

        val collected = collectMapFuelStationsInView(answer, view, maxStations = 1)
        assertEquals(listOf("center"), collected.map { it.station.id })

        val allInView = collectMapFuelStationsInView(answer, view)
        assertEquals(listOf("center", "edge"), allInView.map { it.station.id })
    }

    @Test
    fun resolveMapFuelGradeRespectsVehicleEvPlugLastChoiceAndFallback() {
        val meta = italyMeta()
        val stations =
            listOf(
                FuelStationPrices(
                    station(
                        "s1",
                        45.45,
                        9.15,
                        listOf(
                            FuelPriceEntry(FuelGrade.Diesel, 1.679),
                            FuelPriceEntry(FuelGrade.E10, 1.729),
                            FuelPriceEntry(FuelGrade.Lpg, 0.749),
                        ),
                    ),
                    meta,
                ),
            )

        assertEquals(
            FuelGrade.Lpg,
            resolveMapFuelGrade(stations, preferredFuelKey = "fuel:lpg", lastChosenGrade = FuelGrade.E10, isElectricOrHydrogen = false),
        )
        assertNull(
            resolveMapFuelGrade(
                stations,
                preferredFuelKey = "fuel:octane_95",
                lastChosenGrade = FuelGrade.E10,
                isElectricOrHydrogen = false,
            ),
        )
        assertNull(
            resolveMapFuelGrade(stations, preferredFuelKey = null, lastChosenGrade = FuelGrade.E10, isElectricOrHydrogen = true),
        )
        assertEquals(
            FuelGrade.E10,
            resolveMapFuelGrade(stations, preferredFuelKey = null, lastChosenGrade = FuelGrade.E10, isElectricOrHydrogen = false),
        )
        assertEquals(
            FuelGrade.Diesel,
            resolveMapFuelGrade(stations, preferredFuelKey = null, lastChosenGrade = FuelGrade.Petrol98, isElectricOrHydrogen = false),
        )
        assertEquals(
            FuelGrade.Diesel,
            resolveMapFuelGrade(stations, preferredFuelKey = null, lastChosenGrade = null, isElectricOrHydrogen = false),
        )

        // A stale Diesel price does not starve a fresh E10 price in the same view.
        val mixedFreshness =
            listOf(
                FuelStationPrices(
                    station(
                        "s3",
                        45.47,
                        9.17,
                        listOf(
                            FuelPriceEntry(FuelGrade.Diesel, 1.599, updatedAtEpochSec = nowEpochSec - 200 * 3_600L),
                            FuelPriceEntry(FuelGrade.E10, 1.719, updatedAtEpochSec = nowEpochSec - 600L),
                        ),
                    ),
                    meta,
                ),
            )
        val freshFallbackPins =
            mapFuelPins(
                stations = mixedFreshness,
                preferredFuelKey = null,
                lastChosenGrade = null,
                isElectricOrHydrogen = false,
                nowEpochSec = nowEpochSec,
            )
        assertEquals(listOf(FuelGrade.E10), freshFallbackPins.map { it.entry.grade })
    }

    @Test
    fun mapFuelPinsHighlightsCheapestSkipsStaleAndSuppressesOpenStationAfterCheapestCheck() {
        val meta = italyMeta()
        val staleMeta = italyMeta(fetchedAt = nowEpochSec - 80 * 3_600L)
        val cheap =
            FuelStationPrices(
                station("cheap", 45.4500, 9.1500, listOf(FuelPriceEntry(FuelGrade.Diesel, 1.599, updatedAtEpochSec = nowEpochSec - 600L))),
                meta,
            )
        val mid =
            FuelStationPrices(
                station("mid", 45.4600, 9.1600, listOf(FuelPriceEntry(FuelGrade.Diesel, 1.659, updatedAtEpochSec = nowEpochSec - 600L))),
                meta,
            )
        val stale =
            FuelStationPrices(
                station("stale", 45.4700, 9.1700, listOf(FuelPriceEntry(FuelGrade.Diesel, 1.299, updatedAtEpochSec = nowEpochSec - 600L))),
                staleMeta,
            )

        val pins =
            mapFuelPins(
                stations = listOf(cheap, mid, stale),
                preferredFuelKey = null,
                lastChosenGrade = null,
                isElectricOrHydrogen = false,
                nowEpochSec = nowEpochSec,
            )
        assertEquals(listOf("cheap", "mid"), pins.map { it.station.id })
        assertTrue(pins[0].isCheapest)
        assertFalse(pins[1].isCheapest)

        // When the cheapest station is already open, suppress its pill without falsely promoting mid to cheapest.
        val whileOpen =
            mapFuelPins(
                stations = listOf(cheap, mid, stale),
                preferredFuelKey = null,
                lastChosenGrade = null,
                isElectricOrHydrogen = false,
                nowEpochSec = nowEpochSec,
                suppressedPoint = GeoPoint(45.45005, 9.15005),
            )
        assertEquals(listOf("mid"), whileOpen.map { it.station.id })
        assertFalse(whileOpen[0].isCheapest)

        // URI suppression also removes a matched station cleanly.
        val byUri =
            mapFuelPins(
                stations = listOf(cheap, mid),
                preferredFuelKey = null,
                lastChosenGrade = null,
                isElectricOrHydrogen = false,
                nowEpochSec = nowEpochSec,
                suppressedUris = setOf(fuelStationUri("it", "mid")),
            )
        assertEquals(listOf("cheap"), byUri.map { it.station.id })
        assertTrue(byUri[0].isCheapest)
    }

    @Test
    fun mapFuelPinsComparesAcrossEurAndDkkCurrencies() {
        val itStation =
            FuelStationPrices(
                station("it1", 45.45, 9.15, listOf(FuelPriceEntry(FuelGrade.Petrol95, 1.95, updatedAtEpochSec = nowEpochSec - 600L))),
                italyMeta(),
            )
        val dkStation =
            FuelStationPrices(
                station(
                    "dk1",
                    55.67,
                    12.56,
                    listOf(FuelPriceEntry(FuelGrade.Petrol95, 13.49, updatedAtEpochSec = nowEpochSec - 600L, currency = "DKK")),
                    country = "dk",
                ),
                denmarkMeta(),
            )
        val pins =
            mapFuelPins(
                stations = listOf(itStation, dkStation),
                preferredFuelKey = "fuel:octane_95",
                lastChosenGrade = null,
                isElectricOrHydrogen = false,
                nowEpochSec = nowEpochSec,
            )
        assertEquals(2, pins.size)
        assertFalse(pins.first { it.station.id == "it1" }.isCheapest)
        assertTrue(pins.first { it.station.id == "dk1" }.isCheapest)
        assertEquals("13.49 kr", pins.first { it.station.id == "dk1" }.label)
    }

    @Test
    fun mapFuelCreditsUsesValidFeedAndFallsBackWhenUrlInvalid() {
        val servers = ServerDefaults.lists
        val validPin =
            MapFuelPin(
                station = station("a", 45.45, 9.15, emptyList()),
                meta = italyMeta(),
                entry = FuelPriceEntry(FuelGrade.Diesel, 1.679),
                label = "€1.679",
                isCheapest = true,
            )
        val badUrlPin =
            validPin.copy(
                station = station("b", 45.46, 9.16, emptyList()),
                meta = italyMeta(sourceUrl = "javascript:alert(1)"),
            )

        assertEquals(listOf("MIMIT"), mapFuelCredits(servers, listOf(validPin)).map { it.label })
        assertEquals(
            servers[Service.FuelPrices].flatMap { it.attribution }.map { it.label }.toList(),
            mapFuelCredits(servers, listOf(badUrlPin)).map { it.label },
        )
        assertTrue(mapFuelCredits(servers, emptyList()).isEmpty())
    }

    private fun testRepo(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        onSavedGrade: (FuelGrade) -> Unit,
        readSavedGrade: () -> FuelGrade?,
    ): FuelPriceRepository {
        val fakeCache =
            object : FuelPriceDiskCache {
                override fun readManifest(): FuelManifest? = null

                override fun writeManifest(manifestJson: String) {}

                override fun readCountryGz(
                    country: String,
                    expectedSha256: String,
                ): ByteArray? = null

                override fun writeCountryGz(
                    country: String,
                    bytes: ByteArray,
                ) {}

                override fun readLastFuelGrade(): FuelGrade? = readSavedGrade()

                override fun writeLastFuelGrade(grade: FuelGrade) = onSavedGrade(grade)
            }
        val fakeSource =
            object : FuelPriceSource {
                override suspend fun manifest(servers: List<String>) = SourceAnswer.Unreachable

                override suspend fun countryFile(
                    servers: List<String>,
                    file: String,
                    expectedSha256: String,
                ) = SourceAnswer.Unreachable
            }
        return FuelPriceRepository(
            source = fakeSource,
            cache = fakeCache,
            servers = { emptyList() },
            gunzip = { bytes, _ -> bytes },
            nowMillis = { nowEpochSec * 1_000L },
            offlineMode = { true },
            io = dispatcher,
        )
    }

    private fun emptyPlaceSearch(): PlaceSearch =
        object : PlaceSearch {
            override suspend fun photon(
                query: String,
                area: SearchArea,
                within: GeoBox?,
            ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Answered(emptyList(), "photon")

            override suspend fun pinakes(
                query: String,
                area: SearchArea,
                viewer: String?,
                within: GeoBox?,
                filters: SearchFilters,
            ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(), "pinakes")
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun searchControllerRememberedGradePersistsAcrossSessions() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var savedGrade: FuelGrade? = null
            val repo = testRepo(dispatcher, onSavedGrade = { savedGrade = it }, readSavedGrade = { savedGrade })
            val controller =
                SearchController(
                    search = emptyPlaceSearch(),
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    fuelPrices = repo,
                    io = dispatcher,
                )
            controller.setFuelGrade(FuelGrade.E10)
            assertEquals(FuelGrade.E10, repo.lastFuelGrade.value)
            advanceUntilIdle()
            assertEquals(FuelGrade.E10, savedGrade)

            // New repository instance reads the persisted grade off the main thread on first area/country check.
            val restartedRepo = testRepo(dispatcher, onSavedGrade = { savedGrade = it }, readSavedGrade = { savedGrade })
            assertNull(restartedRepo.lastFuelGrade.value)
            restartedRepo.loadCountries(listOf("it"))
            assertEquals(FuelGrade.E10, restartedRepo.lastFuelGrade.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun alongRouteSetFuelGradeUpdatesRememberedGrade() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val meta = italyMeta()
            val st =
                station(
                    "s1",
                    45.47,
                    9.19,
                    listOf(
                        FuelPriceEntry(FuelGrade.Diesel, 1.659),
                        FuelPriceEntry(FuelGrade.Petrol95, 1.799),
                    ),
                )
            val loaded = LoadedFuelCountry(meta, listOf(st), FuelStationGrid.build(listOf(st)))
            val remembered = MutableStateFlow<FuelGrade?>(null)
            var savedGrade: FuelGrade? = null
            val lookup =
                object : FuelPriceLookup {
                    override val lastFuelGrade = remembered

                    override fun rememberLastFuelGrade(grade: FuelGrade?) {
                        if (grade != null) remembered.value = grade
                    }

                    override suspend fun saveLastFuelGrade(grade: FuelGrade) {
                        rememberLastFuelGrade(grade)
                        savedGrade = grade
                    }

                    override suspend fun countriesForArea(area: SearchArea): List<String> = listOf("it")

                    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = listOf("it")

                    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer =
                        FuelCountriesAnswer(mapOf("it" to loaded))

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }
            val sources =
                to.pubky.maps.search.AlongRouteSearch(
                    placeSearch = emptyPlaceSearch(),
                    fuelPrices = lookup,
                    io = dispatcher,
                )
            val controller =
                to.pubky.maps.search.AlongRouteController(
                    sources = sources,
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )
            val directions =
                to.pubky.maps.routing.Directions(
                    placeUri = "https://www.openstreetmap.org/node/1",
                    place = GeoPoint(45.46, 9.19),
                    mode = to.pubky.maps.routing.TravelMode.Car,
                    position = GeoPoint(45.46, 9.19),
                    status =
                        to.pubky.maps.routing.RouteStatus.Found(
                            route =
                                to.pubky.maps.routing.Route(
                                    points = listOf(GeoPoint(45.46, 9.19), GeoPoint(45.50, 9.19)),
                                    seconds = 300.0,
                                    meters = 5_000.0,
                                ),
                            server = "https://valhalla1.openstreetmap.de",
                        ),
                )
            controller.pickTile(to.pubky.maps.search.AlongRouteTile.Fuel, directions)
            advanceUntilIdle()
            controller.setFuelGrade(FuelGrade.Petrol95)
            assertEquals(FuelGrade.Petrol95, remembered.value)
            advanceUntilIdle()
            assertEquals(FuelGrade.Petrol95, savedGrade)
        }

    private class CountingLookup(
        private val countries: List<String>,
        private val answer: FuelCountriesAnswer = FuelCountriesAnswer(),
    ) : FuelPriceLookup {
        var areaAsks = 0
        val loaded = ArrayList<List<String>>()

        override suspend fun countriesForArea(area: SearchArea): List<String> {
            areaAsks++
            return countries
        }

        override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = countries

        override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer {
            loaded += countries
            return answer
        }

        override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
    }

    private val milanView = GeoBox(west = 9.18, south = 45.46, east = 9.20, north = 45.47)

    @Test
    fun aHeldLayerAsksForNoCountryUntilTheMapIsMoved() =
        runTest {
            var loads = 0
            var held = true
            backgroundScope.launch {
                collectMapFuelViews(
                    isCameraMoving = { false },
                    currentCamera = { MapFuelCamera(milanView, 16.0) },
                    layerHeld = { held },
                    inZoom = { true },
                    load = { _, _ ->
                        loads++
                        null
                    },
                    publish = {},
                )
            }
            advanceTimeBy(5_000)
            assertEquals(0, loads)

            held = false
            backgroundScope.launch {
                collectMapFuelViews(
                    isCameraMoving = { false },
                    currentCamera = { MapFuelCamera(milanView, 16.0) },
                    layerHeld = { held },
                    inZoom = { true },
                    load = { _, _ ->
                        loads++
                        null
                    },
                    publish = {},
                )
            }
            advanceTimeBy(5_000)
            assertEquals(1, loads)
        }

    @Test
    fun theMapAsksOnlyForCountriesThatCanDrawAPill() =
        runTest {
            val onlyCountryWide = CountingLookup(listOf("lu", "be", "tw"))
            assertNull(loadMapFuelView(onlyCountryWide, milanView, 16.0, noPrices = false))
            assertTrue(onlyCountryWide.loaded.isEmpty())

            val border = CountingLookup(listOf("fr", "lu"))
            loadMapFuelView(border, milanView, 16.0, noPrices = false)
            assertEquals(listOf(listOf("fr")), border.loaded)
        }

    @Test
    fun anElectricVehicleWithoutAFuelAsksForNoPrices() =
        runTest {
            val ev = VehicleProfile(fuelOrPlug = "socket:type2")
            assertTrue(mapFuelNeedsNoPrices(ev))
            assertFalse(mapFuelNeedsNoPrices(VehicleProfile(fuelOrPlug = "fuel:diesel")))
            assertFalse(mapFuelNeedsNoPrices(VehicleProfile()))

            val lookup = CountingLookup(listOf("it"))
            assertNull(loadMapFuelView(lookup, milanView, 16.0, noPrices = mapFuelNeedsNoPrices(ev)))
            assertEquals(0, lookup.areaAsks)
            assertTrue(lookup.loaded.isEmpty())
        }
}
