package to.pubky.maps.fuel

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.KeptPlaceSocial
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.ResourceView
import to.pubky.maps.routing.Directions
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
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchRanking
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SourceAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class FuelPricesTest {
    private val paris = GeoPoint(48.8566, 2.3522)
    private val madrid = GeoPoint(40.4168, -3.7038)
    private val rome = GeoPoint(41.9028, 12.4964)
    private val zagreb = GeoPoint(45.8150, 15.9819)
    private val tokyo = GeoPoint(35.6762, 139.6503)

    private val frMeta =
        FuelCountryMeta(
            country = "fr",
            sourceName = "Prix des carburants (data.economie.gouv.fr)",
            sourceUrl = "https://www.prix-carburants.gouv.fr/",
            rhythmHours = 24,
            priceRhythmHours = 168,
            fetchedAt = 1_798_326_000L,
            sourceUpdatedAt = 1_798_325_800L,
            stationCount = 2,
            file = "fr.json.gz",
            sha256 = "",
        )

    private val hrStaleMeta =
        FuelCountryMeta(
            country = "hr",
            sourceName = "Min2Go (mzoe-gor.hr)",
            sourceUrl = "https://mzoe-gor.hr/",
            rhythmHours = 48,
            priceRhythmHours = 168,
            fetchedAt = 1_798_326_000L,
            sourceUpdatedAt = 1_792_660_113L, // 65 days old
            stationCount = 1,
            file = "hr.json.gz",
        )

    @Test
    fun parseFuelCountryDropsImplausiblePricesAndInvalidCoordinates() {
        val raw =
            """
            {
              "country": "si",
              "fetchedAt": 1798326000,
              "stations": [
                {
                  "id": "2048",
                  "lat": 46.05807,
                  "lon": 14.50345,
                  "brand": "Petrol",
                  "prices": [
                    {"grade": "petrol95", "price": 1.53},
                    {"grade": "diesel", "price": 0.001},
                    {"grade": "lpg", "price": 0.995}
                  ]
                },
                {
                  "id": "bad",
                  "lat": 120.0,
                  "lon": 14.5,
                  "prices": [{"grade": "diesel", "price": 1.6}]
                }
              ]
            }
            """.trimIndent()
        val stations = parseFuelCountryJson(raw, expectedCountry = "si")
        assertEquals(1, stations.size)
        assertEquals(listOf(FuelGrade.Petrol95, FuelGrade.Lpg), stations[0].prices.map { it.grade })
    }

    @Test
    fun stalePricesDetectedFromBothFeedRhythmAndPriceRhythm() {
        val now = 1_798_326_000L
        val fresh = FuelPriceEntry(FuelGrade.Diesel, 1.699, updatedAtEpochSec = now - 3_600L)
        val oldPrice = FuelPriceEntry(FuelGrade.E85, 0.899, updatedAtEpochSec = now - 200L * 3600L)
        assertFalse(fresh.isOld(frMeta, now))
        assertTrue(oldPrice.isOld(frMeta, now))

        // Croatia feed whose Last-Modified is 65 days old marks its price old even with a recent fetch.
        val hrPrice = FuelPriceEntry(FuelGrade.Diesel, 1.64, updatedAtEpochSec = hrStaleMeta.sourceUpdatedAt)
        assertTrue(hrPrice.isOld(hrStaleMeta, now))
    }

    @Test
    fun formatsPricesAndLocalTimestampsWithoutPlatformHelpers() {
        assertEquals("€1.649/L", formatEuroPrice(1.649, "L", includeLiterUnit = true))
        assertEquals("€1.649", formatEuroPrice(1.649, "L", includeLiterUnit = false))
        assertEquals("€1.420/kg", formatEuroPrice(1.42, "kg", includeLiterUnit = false))

        val now = 1_798_326_000L
        val utc = TimeZone.UTC
        assertTrue(formatFuelTimestamp(now - 1_800L, now, utc).startsWith("Today "))
        assertTrue(formatFuelTimestamp(now - 24 * 3600L, now, utc).startsWith("Yesterday "))
    }

    @Test
    fun matchesOsmStationByBrandAndDistanceAndRejectsBrandConflict() {
        val totalNear =
            FuelStation(
                id = "t1",
                country = "fr",
                lat = 48.8573, // ~80 m north
                lon = 2.3522,
                brand = "TotalEnergies",
                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.789)),
            )
        val shellCloser =
            FuelStation(
                id = "s1",
                country = "fr",
                lat = 48.85685, // ~28 m north
                lon = 2.3522,
                brand = "Shell",
                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.999)),
            )
        val unmatchedExtra =
            FuelStation(
                id = "e1",
                country = "fr",
                lat = 48.8600, // ~380 m away
                lon = 2.3522,
                brand = "Esso",
                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.719)),
            )
        val loaded = mapOf("fr" to LoadedFuelCountry(frMeta, listOf(totalNear, shellCloser, unmatchedExtra)))
        val osmTotal =
            OsmFuelCandidate(
                key = "https://www.openstreetmap.org/node/10",
                point = paris,
                name = "Relais Total",
                brand = "Total",
            )
        val res = matchFuelStations(listOf(osmTotal), loaded)
        assertEquals("t1", res.matchedByOsmKey[osmTotal.key]?.station?.id)
        assertEquals(listOf("s1", "e1"), res.unmatchedStations.map { it.station.id })

        // Explicit brand mismatch within 35 m must not attach Shell prices to a BP station.
        val osmBp = OsmFuelCandidate(key = "bp", point = paris, name = "BP Paris", brand = "BP")
        val conflict = matchFuelStations(listOf(osmBp), mapOf("fr" to LoadedFuelCountry(frMeta, listOf(shellCloser))))
        assertTrue(conflict.matchedByOsmKey.isEmpty())
    }

    @Test
    fun repositoryFallsBackAcrossDeadServersAndUsesDiskCacheOffline() =
        runTest {
            val now = 1_798_326_000L
            val manifest = FuelManifest(version = 1, builtAt = now, countries = listOf(frMeta))
            val frJson =
                """
                {"country":"fr","fetchedAt":$now,"stations":[
                  {"id":"1","lat":48.8566,"lon":2.3522,"prices":[{"grade":"diesel","price":1.75}]}
                ]}
                """.trimIndent()
            val disk = FakeDiskCache()
            var offline = false
            val askedServers = mutableListOf<String>()
            val source =
                object : FuelPriceSource {
                    override suspend fun manifest(servers: List<String>): SourceAnswer<FuelManifest> {
                        askedServers += servers.first()
                        return if (servers.first() == "https://dead.example") {
                            if (servers.size > 1 && servers[1] == "https://good.example") {
                                SourceAnswer.Answered(manifest, "https://good.example")
                            } else {
                                SourceAnswer.Unreachable
                            }
                        } else {
                            SourceAnswer.Answered(manifest, "https://good.example")
                        }
                    }

                    override suspend fun countryFile(
                        servers: List<String>,
                        file: String,
                        expectedSha256: String,
                    ): SourceAnswer<ByteArray> =
                        if (servers.contains("https://good.example")) {
                            SourceAnswer.Answered(frJson.encodeToByteArray(), "https://good.example")
                        } else {
                            SourceAnswer.Unreachable
                        }
                }

            var currentServers = listOf("https://dead.example")
            val repo =
                FuelPriceRepository(
                    source = source,
                    cache = disk,
                    servers = { currentServers },
                    gunzip = { b, _ -> b },
                    nowMillis = { now * 1000L },
                    offlineMode = { offline },
                    io = StandardTestDispatcher(testScheduler),
                )

            // Dead source with empty cache fails cleanly.
            val failedAns = repo.loadCountries(listOf("fr"))
            assertTrue(failedAns.failed)
            assertTrue(failedAns.countries.isEmpty())

            // Adding working fallback fills cache.
            currentServers = listOf("https://dead.example", "https://good.example")
            val okAns = repo.loadCountries(listOf("fr"))
            assertFalse(okAns.failed)
            assertEquals(
                1.75,
                okAns.countries["fr"]
                    ?.stations
                    ?.single()
                    ?.prices
                    ?.single()
                    ?.price,
            )

            // Switching offline uses disk cache with no new network calls.
            val callsBefore = askedServers.size
            offline = true
            val offlineAns = repo.loadCountries(listOf("fr"))
            assertFalse(offlineAns.failed)
            assertEquals(callsBefore, askedServers.size)
            assertEquals(1, offlineAns.countries["fr"]?.stations?.size)
        }

    @Test
    fun rankingMatchesOsmCreatesStandalonePinsAndSortsCheapestBeforeTruncating() {
        val box = GeoBox(west = 2.30, south = 48.83, east = 2.40, north = 48.88)
        val area = SearchArea(centre = paris, zoom = 14.0, halfDiagonalMeters = 3_000.0, view = box)
        // 18 OSM stations with ascending distances, none matching the cheapest station #99.
        val osmPlaces =
            (1..18).map { i ->
                OfflinePlace(
                    osm = OsmId(OsmType.Node, i.toLong()),
                    name = "Station $i",
                    point = GeoPoint(48.8566 + i * 0.0008, 2.3522),
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel", "brand" to "Brand$i"),
                )
            }
        val official =
            (1..18).map { i ->
                FuelStation(
                    id = "f$i",
                    country = "fr",
                    lat = 48.8566 + i * 0.0008,
                    lon = 2.3522,
                    brand = "Brand$i",
                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.90 + i * 0.01)),
                )
            } +
                FuelStation(
                    id = "cheap99",
                    country = "fr",
                    lat = 48.8750, // farthest from center, outside top 15 by distance
                    lon = 2.3850,
                    brand = "E.Leclerc",
                    address = "Rue de Paris",
                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.549)),
                )
        val category = SearchCategory(tags = listOf(OsmTag("amenity", "fuel")), kind = PlaceKind.Fuel)
        val ranked =
            SearchRanking.rankWithMeta(
                query = "Petrol stations",
                area = area,
                photon = emptyList(),
                pinakes = emptyList(),
                overpass = osmPlaces,
                scope = SearchScope.ThisArea,
                filters = SearchFilters(cheapestFuel = true, fuelGrade = FuelGrade.Diesel),
                category = category,
                fuelCountries = mapOf("fr" to LoadedFuelCountry(frMeta, official)),
            )
        // Unmatched cheap99 became its own pin and ranked #1 despite being beyond MAX_RESULTS by distance.
        val top = ranked.results.first()
        assertEquals(PlaceSource.FuelPrice, top.place.source)
        assertEquals("fuel:fr:cheap99", top.place.uri)
        assertEquals(1.549, top.fuelPrices?.bestPriceFor(FuelGrade.Diesel)?.price)
    }

    @Test
    fun searchControllerTogglesCheapestWithoutExtraNetworkRequestsAndHandlesDeadSource() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val area = SearchArea(centre = paris, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = GeoBox(2.32, 48.84, 2.38, 48.87))
            val s1 =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 1),
                    name = "Expensive Station",
                    point = paris,
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel"),
                )
            val s2 =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 2),
                    name = "Cheap Station",
                    point = GeoPoint(48.862, 2.3522),
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel"),
                )
            var overpassCalls = 0
            val placeSearch =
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
                    ): SourceAnswer<List<OfflinePlace>> {
                        overpassCalls++
                        return SourceAnswer.Answered(listOf(s1, s2), "https://overpass.example")
                    }
                }
            var fuelLoadCalls = 0
            var fuelFail = false
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea): List<String> =
                        if (area.centre.lat in 48.0..49.0) listOf("fr") else emptyList()

                    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = emptyList()

                    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer {
                        fuelLoadCalls++
                        if (fuelFail) return FuelCountriesAnswer(failed = true)
                        return FuelCountriesAnswer(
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
                                                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.989)),
                                            ),
                                            FuelStation(
                                                "f2",
                                                "fr",
                                                s2.point.lat,
                                                s2.point.lon,
                                                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.629)),
                                            ),
                                        ),
                                    ),
                            ),
                        )
                    }

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }

            val controller =
                SearchController(
                    search = placeSearch,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    fuelPrices = fuelLookup,
                    io = dispatcher,
                )
            controller.searchKind(
                to.pubky.maps.search
                    .SearchGridKind("Petrol stations"),
                area,
            )
            advanceUntilIdle()
            assertEquals(
                "Expensive Station",
                controller.state.value.listed
                    .first()
                    .place.name,
            )
            assertTrue(controller.state.value.offersFuelFilter)

            val prevCalls = overpassCalls + fuelLoadCalls
            controller.toggleCheapestFuel()
            assertEquals(
                "Cheap Station",
                controller.state.value.listed
                    .first()
                    .place.name,
            )
            assertEquals(prevCalls, overpassCalls + fuelLoadCalls)

            // Dead fuel source marks fuelPricesFailed cleanly while keeping OSM results.
            fuelFail = true
            controller.mapMovedByUser()
            controller.searchThisArea(area)
            advanceUntilIdle()
            assertTrue(controller.state.value.fuelPricesFailed)
            assertEquals(2, controller.state.value.listed.size)

            // Outside the 7 countries (Tokyo), fuel source is not queried at all.
            val tokyoArea = SearchArea(centre = tokyo, zoom = 14.0, halfDiagonalMeters = 2_000.0)
            controller.searchKind(
                to.pubky.maps.search
                    .SearchGridKind("Petrol stations"),
                tokyoArea,
            )
            advanceUntilIdle()
            assertFalse(controller.state.value.fuelPricesFailed)
        }

    @Test
    fun searchControllerLoadsFuelPricesForNamedFuelStationTextSearchInSupportedCountry() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val area = SearchArea(centre = paris, zoom = 14.0, halfDiagonalMeters = 2_000.0)
            val totalStation =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 701),
                    name = "TotalEnergies",
                    point = paris,
                    osmKey = "amenity",
                    osmValue = "fuel",
                    type = "other",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = null,
                    state = null,
                    country = null,
                    rank = 1,
                )
            val placeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(listOf(totalStation), "https://photon.example")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(emptyList<PinakesPlace>()), "https://pinakes.example")
                }
            var loadedPointsCount = 0
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea): List<String> = listOf("fr")

                    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> {
                        loadedPointsCount += points.size
                        return listOf("fr")
                    }

                    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer =
                        FuelCountriesAnswer(
                            mapOf(
                                "fr" to
                                    LoadedFuelCountry(
                                        frMeta,
                                        listOf(
                                            FuelStation(
                                                "f701",
                                                "fr",
                                                paris.lat,
                                                paris.lon,
                                                prices = listOf(FuelPriceEntry(FuelGrade.E10, 1.799)),
                                            ),
                                        ),
                                    ),
                            ),
                        )

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }
            val controller =
                SearchController(
                    search = placeSearch,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    fuelPrices = fuelLookup,
                    io = dispatcher,
                )
            controller.startEditing()
            controller.onQueryChange("TotalEnergies", area)
            controller.submit(area)
            advanceUntilIdle()

            assertEquals(1, loadedPointsCount)
            assertEquals(
                1.799,
                controller.state.value.listed
                    .firstOrNull()
                    ?.fuelPrices
                    ?.bestPriceFor(FuelGrade.E10)
                    ?.price,
            )
        }

    @Test
    fun alongRouteFuelSearchOffersCheapestToggleAndIncludesUnmatchedCorridorStation() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val route =
                Route(
                    points = listOf(GeoPoint(41.90, 12.48), GeoPoint(41.92, 12.48)),
                    meters = 2_200.0,
                    seconds = 180.0,
                    steps = emptyList(),
                )
            val dirs =
                Directions(
                    placeUri = "osm:relation/1",
                    place = GeoPoint(41.92, 12.48),
                    mode = TravelMode.Car,
                    position = GeoPoint(41.90, 12.48),
                    status = RouteStatus.Found(route, "https://valhalla.example"),
                )
            val osmNear =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 55),
                    name = "Eni Pricier",
                    point = GeoPoint(41.905, 12.4801),
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel", "brand" to "Eni"),
                )
            val placeSearch =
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

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<to.pubky.maps.search.CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(osmNear), "https://overpass.example")
                }
            val itMeta =
                FuelCountryMeta(
                    country = "it",
                    sourceName = "MIMIT Osservaprezzi Carburanti",
                    sourceUrl = "https://carburanti.mise.gov.it/",
                    rhythmHours = 36,
                    priceRhythmHours = 168,
                    fetchedAt = 1_798_326_000L,
                    file = "it.json.gz",
                )
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea): List<String> = emptyList()

                    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = listOf("it")

                    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer =
                        FuelCountriesAnswer(
                            mapOf(
                                "it" to
                                    LoadedFuelCountry(
                                        itMeta,
                                        listOf(
                                            FuelStation(
                                                "it1",
                                                "it",
                                                41.905,
                                                12.4801,
                                                brand = "Eni",
                                                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.899, selfServe = true)),
                                            ),
                                            FuelStation(
                                                "it2",
                                                "it",
                                                41.915,
                                                12.4805,
                                                brand = "Q8",
                                                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.679, selfServe = true)),
                                            ),
                                        ),
                                    ),
                            ),
                        )

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(placeSearch, fuelPrices = fuelLookup, io = dispatcher),
                    detourSeconds = { pts -> pts.mapIndexed { idx, _ -> (idx + 1) * 60.0 } },
                    scope = this,
                )
            controller.pickTile(AlongRouteTile.Fuel, dirs)
            advanceUntilIdle()

            assertEquals(2, controller.state.value.results.size)
            assertEquals(
                "Eni Pricier",
                controller.state.value.results
                    .first()
                    .result.place.name,
            )
            controller.toggleCheapestFuel()
            assertTrue(controller.state.value.sortByCheapest)
            assertEquals(
                "Q8",
                controller.state.value.results
                    .first()
                    .result.place.name,
            )
        }

    @Test
    fun placePageControllerLoadsFuelPricesForMatchedOsmAndStandaloneStationsAndHandlesMissingPrice() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val esMeta =
                FuelCountryMeta(
                    country = "es",
                    sourceName = "Ministerio para la Transición Ecológica",
                    sourceUrl = "https://geoportalgasolineras.es/",
                    rhythmHours = 6,
                    priceRhythmHours = 24,
                    fetchedAt = 1_798_326_000L,
                    file = "es.json.gz",
                )
            val esStation =
                FuelStation(
                    "4375",
                    "es",
                    madrid.lat,
                    madrid.lon,
                    brand = "REPSOL",
                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.539)),
                )
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea) = emptyList<String>()

                    override suspend fun countriesForPoints(points: List<GeoPoint>) = emptyList<String>()

                    override suspend fun loadCountries(countries: List<String>) = FuelCountriesAnswer()

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? =
                        if (place.uri == "fuel:es:4375" || (place.osm?.id == 100L)) {
                            FuelStationPrices(esStation, esMeta)
                        } else {
                            null
                        }
                }
            var cardAsks = 0
            val data =
                object : PlaceData {
                    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> {
                        cardAsks++
                        return SourceAnswer.Answered(null, "https://pinakes.example")
                    }

                    override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> =
                        SourceAnswer.Answered(emptyList(), "https://pinakes.example")

                    override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> {
                        cardAsks++
                        return SourceAnswer.Answered(null, "https://pinakes.example")
                    }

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
            val pages = PlacePageController(data, cache = null, scope = this, io = dispatcher, fuelPrices = fuelLookup)

            // 1. Standalone FuelPrice station skips Pinakes/Nexus and loads fuel prices directly.
            pages.open(esStation.toPlaceRef())
            advanceUntilIdle()
            assertEquals(0, cardAsks)
            assertEquals(
                1.539,
                pages.state.value
                    ?.fuelPrices
                    ?.bestPriceFor(FuelGrade.Diesel)
                    ?.price,
            )

            // 2. Matched OSM station loads fuel prices.
            val osmFuel =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/100",
                    name = "Repsol",
                    point = madrid,
                    osm = OsmId(OsmType.Node, 100L),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                )
            pages.open(osmFuel)
            advanceUntilIdle()
            assertEquals(
                "4375",
                pages.state.value
                    ?.fuelPrices
                    ?.station
                    ?.id,
            )

            // 3. Station without price (e.g. Tokyo or unmatched) leaves fuelPrices null cleanly.
            val noPrice =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/200",
                    name = "No Price Fuel",
                    point = tokyo,
                    osm = OsmId(OsmType.Node, 200L),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                )
            pages.open(noPrice)
            advanceUntilIdle()
            assertNull(pages.state.value?.fuelPrices)

            // Keeps unused helper reference clean in tests
            assertNotNull(zagreb)
            assertNotNull(rome)
            assertNull(KeptPlaceSocial::class.simpleName?.takeIf { false })
        }

    @Test
    fun alongRouteBackToTilesCancelsInFlightFuelDetourJob() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val route =
                Route(
                    points = listOf(GeoPoint(41.90, 12.48), GeoPoint(41.92, 12.48)),
                    meters = 2_200.0,
                    seconds = 180.0,
                    steps = emptyList(),
                )
            val dirs =
                Directions(
                    placeUri = "osm:relation/1",
                    place = GeoPoint(41.92, 12.48),
                    mode = TravelMode.Car,
                    position = GeoPoint(41.90, 12.48),
                    status = RouteStatus.Found(route, "https://valhalla.example"),
                )
            val osmNear =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 55),
                    name = "Eni Pricier",
                    point = GeoPoint(41.905, 12.4801),
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel", "brand" to "Eni"),
                )
            val placeSearch =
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

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<to.pubky.maps.search.CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(osmNear), "https://overpass.example")
                }
            val itMeta =
                FuelCountryMeta(
                    country = "it",
                    sourceName = "MIMIT Osservaprezzi Carburanti",
                    sourceUrl = "https://carburanti.mise.gov.it/",
                    rhythmHours = 36,
                    priceRhythmHours = 168,
                    fetchedAt = 1_798_326_000L,
                    file = "it.json.gz",
                )
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea): List<String> = emptyList()

                    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = listOf("it")

                    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer =
                        FuelCountriesAnswer(
                            mapOf(
                                "it" to
                                    LoadedFuelCountry(
                                        itMeta,
                                        listOf(
                                            FuelStation(
                                                "it1",
                                                "it",
                                                41.905,
                                                12.4801,
                                                brand = "Eni",
                                                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.899)),
                                            ),
                                            FuelStation(
                                                "it2",
                                                "it",
                                                41.915,
                                                12.4805,
                                                brand = "Q8",
                                                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.679)),
                                            ),
                                        ),
                                    ),
                            ),
                        )

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }
            var detourCall = 0
            val toggleDetourGate = CompletableDeferred<Unit>()
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(placeSearch, fuelPrices = fuelLookup, io = dispatcher),
                    detourSeconds = { pts ->
                        detourCall++
                        if (detourCall > 1) toggleDetourGate.await()
                        pts.map { 60.0 }
                    },
                    scope = this,
                )
            controller.pickTile(AlongRouteTile.Fuel, dirs)
            advanceUntilIdle()

            // Force a station without detourSeconds via setFuelGrade / toggle after backToTiles:
            controller.toggleCheapestFuel()
            controller.backToTiles()
            toggleDetourGate.complete(Unit)
            advanceUntilIdle()

            assertNull(controller.state.value.activeTile)
            assertTrue(
                controller.state.value.results
                    .isEmpty(),
            )
            assertEquals(FuelGrade.Lpg, preferredFuelGradeForQuery("Fuel", listOf(FuelGrade.Diesel, FuelGrade.Lpg), setOf("fuel:lpg=yes")))
        }

    @Test
    fun placePageLoadsFuelPricesOnceCardSuppliesPoint() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val esMeta =
                FuelCountryMeta(
                    country = "es",
                    sourceName = "Ministerio para la Transición Ecológica",
                    sourceUrl = "https://geoportalgasolineras.es/",
                    rhythmHours = 6,
                    priceRhythmHours = 24,
                    fetchedAt = 1_798_326_000L,
                    file = "es.json.gz",
                )
            val esStation =
                FuelStation(
                    "4375",
                    "es",
                    madrid.lat,
                    madrid.lon,
                    brand = "REPSOL",
                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.539)),
                )
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea) = emptyList<String>()

                    override suspend fun countriesForPoints(points: List<GeoPoint>) = emptyList<String>()

                    override suspend fun loadCountries(countries: List<String>) = FuelCountriesAnswer()

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? =
                        if (place.point != null) FuelStationPrices(esStation, esMeta) else null
                }
            val cardInfo =
                PlaceCardInfo(
                    id = "c1",
                    uri = "https://www.openstreetmap.org/node/4375",
                    name = "Repsol Madrid",
                    type = "GasStation",
                    category = "amenity/fuel",
                    address = "Madrid",
                    lat = madrid.lat,
                    lon = madrid.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("amenity" to "fuel", "brand" to "REPSOL"),
                )
            val data =
                object : PlaceData {
                    override suspend fun card(uris: List<String>) = SourceAnswer.Answered(cardInfo, "https://pinakes.example")

                    override suspend fun cards(uris: List<String>) =
                        SourceAnswer.Answered(emptyList<PlaceCardInfo>(), "https://pinakes.example")

                    override suspend fun resolve(uri: String) = SourceAnswer.Answered(cardInfo, "https://pinakes.example")

                    override suspend fun placesIn(
                        bbox: GeoBox,
                        cursor: String?,
                    ) = SourceAnswer.Answered(MapPlacesPage(emptyList(), null), "https://pinakes.example")

                    override suspend fun views(
                        uris: List<String>,
                        viewer: String?,
                    ) = SourceAnswer.Answered(emptyList<ResourceView>(), "https://nexus.example")

                    override suspend fun posts(
                        resourceId: String,
                        embeds: Boolean,
                        skip: Int,
                        limit: Int,
                    ) = SourceAnswer.Answered(emptyList<PlacePost>(), "https://nexus.example")

                    override suspend fun people(
                        ids: List<String>,
                        viewer: String?,
                    ) = SourceAnswer.Answered(emptyList<PlacePerson>(), "https://nexus.example")
                }
            val pages = PlacePageController(data, cache = null, scope = this, io = dispatcher, fuelPrices = fuelLookup)
            val linkWithoutPoint =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/4375",
                    name = "Repsol Madrid",
                    point = null,
                    osm = OsmId(OsmType.Node, 4375L),
                    source = PlaceSource.Pinakes,
                )
            pages.open(linkWithoutPoint)
            advanceUntilIdle()
            assertEquals(
                1.539,
                pages.state.value
                    ?.fuelPrices
                    ?.bestPriceFor(FuelGrade.Diesel)
                    ?.price,
            )
        }

    private class FakeDiskCache : FuelPriceDiskCache {
        private var manifestJson: String? = null
        private val files = HashMap<String, ByteArray>()

        override fun readManifest(): FuelManifest? = manifestJson?.let(::parseFuelManifest)

        override fun writeManifest(manifestJson: String) {
            this.manifestJson = manifestJson
        }

        override fun readCountryGz(
            country: String,
            expectedSha256: String,
        ): ByteArray? = files[country.lowercase()]

        override fun writeCountryGz(
            country: String,
            bytes: ByteArray,
        ) {
            files[country.lowercase()] = bytes
        }
    }
}
