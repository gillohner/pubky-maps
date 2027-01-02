@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.fuel

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import okio.ByteString.Companion.toByteString
import okio.IOException
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.searchFuelPins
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
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteSearch
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.CategoryPresets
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
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchTypeFilter
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.alongRouteFuelEntry
import to.pubky.maps.search.categoryOf
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.registerTestSearchAssets
import kotlin.math.PI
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
        assertEquals("13.49 kr/L", formatFuelPrice(13.49, "L", includeLiterUnit = true, currency = "DKK"))
        assertEquals("13.49 kr", formatFuelPrice(13.49, "L", includeLiterUnit = false, currency = "DKK"))
        assertEquals("12.50 kr/kg", formatFuelPrice(12.5, "kg", includeLiterUnit = false, currency = "DKK"))
        assertEquals("15.49 SEK", formatFuelPrice(15.49, "L", includeLiterUnit = false, currency = "SEK"))
        assertEquals("15.49 SEK/L", formatFuelPrice(15.49, "L", includeLiterUnit = true, currency = "SEK"))

        val now = 1_798_326_000L
        val utc = TimeZone.UTC
        assertTrue(formatFuelTimestamp(now - 1_800L, now, utc).startsWith("Today "))
        assertTrue(formatFuelTimestamp(now - 24 * 3600L, now, utc).startsWith("Yesterday "))
    }

    @Test
    fun parseFuelCountryEnforcesDkkMinimumThree() {
        val raw =
            """
            {
              "country": "dk",
              "currency": "DKK",
              "fetchedAt": 1798551590,
              "stations": [
                {
                  "id": "ok:1",
                  "lat": 55.74512,
                  "lon": 12.48533,
                  "brand": "OK",
                  "prices": [
                    {"grade": "diesel", "price": 2.99},
                    {"grade": "petrol95", "price": 3.00}
                  ]
                }
              ]
            }
            """.trimIndent()
        val stations = parseFuelCountryJson(raw, expectedCountry = "dk")
        assertEquals(1, stations.size)
        assertEquals(listOf(FuelGrade.Petrol95), stations[0].prices.map { it.grade })
        val direct =
            FuelStation(
                id = "ok:2",
                country = "dk",
                lat = 55.74512,
                lon = 12.48533,
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Diesel, 2.99, currency = "DKK"),
                        FuelPriceEntry(FuelGrade.Petrol95, 3.00, currency = "DKK"),
                    ),
            )
        assertNull(direct.bestPriceFor(FuelGrade.Diesel))
        assertEquals(3.00, direct.bestPriceFor(FuelGrade.Petrol95)?.price)
    }

    @Test
    fun cheapestSortNormalizesDkkAndEurAcrossCategoryLinearAndAlongRoute() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val borderBox = GeoBox(west = 9.20, south = 54.70, east = 9.60, north = 55.00)
            val area = SearchArea(centre = GeoPoint(54.85, 9.40), zoom = 11.0, halfDiagonalMeters = 15_000.0, view = borderBox)
            val dkMeta =
                FuelCountryMeta(
                    country = "dk",
                    sourceName = "OK, Shell & Q8/F24",
                    sourceUrl = "https://www.retsinformation.dk/eli/lta/2025/1351",
                    currency = "DKK",
                    rhythmHours = 24,
                    priceRhythmHours = 168,
                    fetchedAt = 1_798_551_590L,
                    file = "dk.json.gz",
                )
            val dkStation =
                FuelStation(
                    id = "ok:1",
                    country = "dk",
                    lat = 54.86,
                    lon = 9.41,
                    brand = "OK Padborg",
                    prices = listOf(FuelPriceEntry(FuelGrade.Petrol95, 13.49, currency = "DKK")),
                )
            val deStation =
                FuelStation(
                    id = "de:1",
                    country = "fr",
                    lat = 54.84,
                    lon = 9.39,
                    brand = "Euro Flensburg",
                    prices = listOf(FuelPriceEntry(FuelGrade.Petrol95, 1.95, currency = "EUR")),
                )
            val dkOsm =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 701),
                    name = "OK Padborg",
                    point = GeoPoint(54.86, 9.41),
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel", "brand" to "OK Padborg"),
                )
            val deOsm =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 702),
                    name = "Euro Flensburg",
                    point = GeoPoint(54.84, 9.39),
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel", "brand" to "Euro Flensburg"),
                )
            val fuelCountries =
                mapOf(
                    "dk" to LoadedFuelCountry(dkMeta, listOf(dkStation)),
                    "fr" to LoadedFuelCountry(frMeta, listOf(deStation)),
                )
            val category = SearchCategory(tags = listOf(OsmTag("amenity", "fuel")), kind = PlaceKind.Fuel)

            // 1. Category search Cheapest (13.49 DKK / 7.46 ≈ €1.808 < €1.95)
            val catRanked =
                SearchRanking.rankWithMeta(
                    query = "Petrol stations",
                    area = area,
                    photon = emptyList(),
                    pinakes = emptyList(),
                    overpass = listOf(dkOsm, deOsm),
                    scope = SearchScope.ThisArea,
                    filters = SearchFilters(cheapestFuel = true, fuelGrade = FuelGrade.Petrol95),
                    category = category,
                    fuelCountries = fuelCountries,
                )
            assertEquals(
                "OK Padborg",
                catRanked.results
                    .first()
                    .place.name,
            )

            // 2. Linear search Cheapest
            val linearRanked =
                SearchRanking.rankWithMeta(
                    query = "Fuel",
                    area = area,
                    photon = emptyList(),
                    pinakes = emptyList(),
                    overpass = emptyList(),
                    offline = listOf(dkOsm, deOsm),
                    scope = SearchScope.ThisArea,
                    filters = SearchFilters(cheapestFuel = true, fuelGrade = FuelGrade.Petrol95),
                    category = null,
                    fuelCountries = fuelCountries,
                )
            assertEquals(
                "OK Padborg",
                linearRanked.results
                    .first()
                    .place.name,
            )

            // 3. Along-route Cheapest
            val route =
                Route(
                    points = listOf(GeoPoint(54.83, 9.40), GeoPoint(54.87, 9.40)),
                    meters = 4_400.0,
                    seconds = 240.0,
                    steps = emptyList(),
                )
            val dirs =
                Directions(
                    placeUri = "osm:relation/1",
                    place = GeoPoint(54.87, 9.40),
                    mode = TravelMode.Car,
                    position = GeoPoint(54.83, 9.40),
                    status = RouteStatus.Found(route, "https://valhalla.example"),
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
                    ) = SourceAnswer.Answered(listOf(deOsm, dkOsm), "https://overpass.example")
                }
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea) = listOf("dk", "fr")

                    override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("dk", "fr")

                    override suspend fun loadCountries(countries: List<String>) = FuelCountriesAnswer(fuelCountries)

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }
            val along =
                AlongRouteController(
                    sources = AlongRouteSearch(placeSearch, fuelPrices = fuelLookup, io = dispatcher),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )
            along.pickTile(AlongRouteTile.Fuel, dirs)
            advanceUntilIdle()
            along.toggleCheapestFuel()
            assertEquals(
                "OK Padborg",
                along.state.value.results
                    .first()
                    .result.place.name,
            )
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
            assertTrue(failedAns.countries.isEmpty())

            // Adding working fallback fills cache.
            currentServers = listOf("https://dead.example", "https://good.example")
            val okAns = repo.loadCountries(listOf("fr"))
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
            val fuelAreas = mutableListOf<GeoPoint>()
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea): List<String> {
                        fuelAreas += area.centre
                        return if (area.centre.lat in 48.0..49.0) listOf("fr") else emptyList()
                    }

                    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = emptyList()

                    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer {
                        fuelLoadCalls++
                        if (fuelFail) return FuelCountriesAnswer()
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

            // Dead fuel source keeps OSM results without advertising missing prices.
            fuelFail = true
            controller.mapMovedByUser()
            controller.searchThisArea(area)
            advanceUntilIdle()
            assertEquals(2, controller.state.value.listed.size)
            assertTrue(
                controller.state.value.availableFuelGrades
                    .isEmpty(),
            )

            // Outside the 7 countries (Tokyo), no country file is loaded, even with a working fuel source.
            fuelFail = false
            val callsBeforeTokyo = fuelLoadCalls
            val tokyoArea = SearchArea(centre = tokyo, zoom = 14.0, halfDiagonalMeters = 2_000.0)
            controller.mapMovedByUser()
            controller.searchThisArea(tokyoArea)
            advanceUntilIdle()
            assertEquals(tokyo, fuelAreas.last())
            assertEquals(callsBeforeTokyo, fuelLoadCalls)
            assertTrue(
                controller.state.value.availableFuelGrades
                    .isEmpty(),
            )
        }

    @Test
    fun searchControllerLoadsFuelPricesForNamedFuelStationTextSearchInSupportedCountry() {
        // Also a station whose `amenity` is a `;` list (`fuel;car_wash`), and one an offline map finds when Photon is down.
        for (amenity in listOf("fuel", "fuel;car_wash")) {
            for (offlineOnly in listOf(false, true)) fuelPricesForNamedStation(amenity to offlineOnly)
        }
    }

    private fun fuelPricesForNamedStation(case: Pair<String, Boolean>) =
        runTest {
            val (amenity, offlineOnly) = case
            val dispatcher = StandardTestDispatcher(testScheduler)
            val area = SearchArea(centre = paris, zoom = 14.0, halfDiagonalMeters = 2_000.0)
            val totalStation =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 701),
                    name = "TotalEnergies",
                    point = paris,
                    osmKey = "amenity",
                    osmValue = amenity,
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
                    ) = if (offlineOnly) {
                        SourceAnswer.Unreachable
                    } else {
                        SourceAnswer.Answered(listOf(totalStation), "https://photon.example")
                    }

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(emptyList<PinakesPlace>()), "https://pinakes.example")
                }
            val offline =
                OfflinePlaceSearch { _, _ ->
                    listOf(
                        OfflinePlace(
                            osm = OsmId(OsmType.Node, 701),
                            name = "TotalEnergies",
                            point = paris,
                            category = categoryOf("amenity", amenity, null),
                            key = "amenity",
                            value = amenity,
                            facts = mapOf("amenity" to amenity),
                        ),
                    ).takeIf { offlineOnly }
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
                    offline = offline,
                    io = dispatcher,
                )
            controller.startEditing()
            controller.onQueryChange("TotalEnergies", area)
            controller.submit(area)
            advanceUntilIdle()

            assertEquals(1, loadedPointsCount, "$amenity offline=$offlineOnly")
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
    fun searchControllerDeduplicatesFuelCountryLoadsAcrossNearAndViewAndSkipsEmptyCountries() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val parisBox = GeoBox(2.32, 48.84, 2.38, 48.87)
            val tokyoBox = GeoBox(139.62, 35.65, 139.68, 35.70)
            val parisStation =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 702),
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
            val tokyoStation =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 703),
                    name = "Eneos",
                    point = tokyo,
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
                    ) = SourceAnswer.Answered(
                        if (area.centre.lat > 45.0) listOf(parisStation) else listOf(tokyoStation),
                        "https://photon.example",
                    )

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(emptyList<PinakesPlace>()), "https://pinakes.example")
                }
            var countriesForPointsCalls = 0
            var loadCalls = 0
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea): List<String> = emptyList()

                    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> {
                        countriesForPointsCalls++
                        return if (points.any { it.lat > 45.0 }) listOf("fr") else emptyList()
                    }

                    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer {
                        loadCalls++
                        return if ("fr" in countries) {
                            FuelCountriesAnswer(
                                mapOf(
                                    "fr" to
                                        LoadedFuelCountry(
                                            frMeta,
                                            listOf(
                                                FuelStation(
                                                    "f702",
                                                    "fr",
                                                    paris.lat,
                                                    paris.lon,
                                                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.749)),
                                                ),
                                            ),
                                        ),
                                ),
                            )
                        } else {
                            FuelCountriesAnswer()
                        }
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
            controller.startEditing()
            val parisArea = SearchArea(centre = paris, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = parisBox)
            controller.onQueryChange("TotalEnergies", parisArea)
            controller.submit(parisArea)
            advanceUntilIdle()
            assertEquals(2, countriesForPointsCalls)
            assertEquals(1, loadCalls)

            val tokyoArea = SearchArea(centre = tokyo, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = tokyoBox)
            controller.onQueryChange("Eneos", tokyoArea)
            controller.submit(tokyoArea)
            advanceUntilIdle()
            assertEquals(4, countriesForPointsCalls)
            assertEquals(1, loadCalls)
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

    @Test
    fun shaMismatchRefreshesManifestOnceAndKeepsCachedFileWhenRetryFails() =
        runTest {
            val now = 1_798_326_000L
            val v1Payload =
                """
                {"country":"it","fetchedAt":$now,"stations":[
                  {"id":"1","lat":45.4642,"lon":9.1900,"brand":"Eni","prices":[{"grade":"diesel","price":1.75}]}
                ]}
                """.trimIndent().encodeToByteArray()
            val v1Sha = v1Payload.toByteString().sha256().hex()
            val v2Payload =
                """
                {"country":"it","fetchedAt":${now + 60},"stations":[
                  {"id":"1","lat":45.4642,"lon":9.1900,"brand":"Eni","prices":[{"grade":"diesel","price":1.71}]}
                ]}
                """.trimIndent().encodeToByteArray()
            val v2Sha = v2Payload.toByteString().sha256().hex()

            val metaV1 =
                FuelCountryMeta(
                    country = "it",
                    sourceName = "MIMIT",
                    sourceUrl = "https://carburanti.mise.gov.it/",
                    rhythmHours = 36,
                    priceRhythmHours = 168,
                    fetchedAt = now,
                    file = "it-${v1Sha.take(8)}.json.gz",
                    sha256 = v1Sha,
                )
            val metaV2 =
                metaV1.copy(
                    fetchedAt = now + 60,
                    file = "it-${v2Sha.take(8)}.json.gz",
                    sha256 = v2Sha,
                )
            val metaV3Bad =
                metaV1.copy(
                    fetchedAt = now + 120,
                    file = "it-deadbeef.json.gz",
                    sha256 = "0".repeat(64),
                )

            val disk = ShaCheckingFakeDiskCache()
            var currentClock = now * 1000L
            var manifestCalls = 0
            var manifestSequence = ArrayDeque(listOf(FuelManifest(1, now, listOf(metaV1)), FuelManifest(1, now + 60, listOf(metaV2))))
            val filesByName =
                mutableMapOf(
                    metaV1.file to v2Payload, // wrong bytes for metaV1 -> checksum mismatch
                    metaV2.file to v2Payload,
                    metaV3Bad.file to v2Payload, // checksum mismatch for metaV3Bad
                )
            val source =
                object : FuelPriceSource {
                    override suspend fun manifest(servers: List<String>): SourceAnswer<FuelManifest> {
                        manifestCalls++
                        val next =
                            if (manifestSequence.isNotEmpty()) {
                                manifestSequence.removeFirst()
                            } else {
                                FuelManifest(
                                    1,
                                    now + 120,
                                    listOf(metaV3Bad),
                                )
                            }
                        return SourceAnswer.Answered(next, "https://fuel.example")
                    }

                    override suspend fun countryFile(
                        servers: List<String>,
                        file: String,
                        expectedSha256: String,
                    ): SourceAnswer<ByteArray> =
                        filesByName[file]?.let { SourceAnswer.Answered(it, "https://fuel.example") } ?: SourceAnswer.Unreachable
                }
            val repo =
                FuelPriceRepository(
                    source = source,
                    cache = disk,
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { currentClock },
                    io = StandardTestDispatcher(testScheduler),
                )

            // 1. First manifest points to stale v1 whose bytes mismatch -> refreshes manifest once and succeeds with v2!
            val ok = repo.loadCountries(listOf("it"))
            assertEquals(2, manifestCalls)
            assertEquals(
                1.71,
                ok.countries["it"]
                    ?.stations
                    ?.single()
                    ?.prices
                    ?.single()
                    ?.price,
            )

            // 2. Later, a new manifest v3 points to a broken file -> refreshes manifest once, keeps v2 in use without failing!
            currentClock += 35L * 60L * 1000L // past 30 min manifest TTL
            manifestSequence =
                ArrayDeque(listOf(FuelManifest(1, now + 120, listOf(metaV3Bad)), FuelManifest(1, now + 120, listOf(metaV3Bad))))
            val kept = repo.loadCountries(listOf("it"))
            assertEquals(4, manifestCalls) // 1 initial + 1 retry -> 2 more calls
            assertEquals(
                1.71,
                kept.countries["it"]
                    ?.stations
                    ?.single()
                    ?.prices
                    ?.single()
                    ?.price,
            )

            // 3. Cold repo with NO kept file and persistent sha mismatch reads manifest again once before failing!
            val coldRepo =
                FuelPriceRepository(
                    source = source,
                    cache = ShaCheckingFakeDiskCache(),
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { currentClock },
                    io = StandardTestDispatcher(testScheduler),
                )
            manifestSequence =
                ArrayDeque(listOf(FuelManifest(1, now + 120, listOf(metaV3Bad)), FuelManifest(1, now + 120, listOf(metaV3Bad))))
            val failed = coldRepo.loadCountries(listOf("it"))
            assertTrue(failed.countries.isEmpty())
            assertEquals(6, manifestCalls)
        }

    @Test
    fun repositoryRejectsInvalidBundleFilenamesWithoutNetworkCall() =
        runTest {
            val now = 1_798_326_000L
            assertTrue(isValidFuelBundleFilename("it", "it-0123abcd.json.gz"))
            assertTrue(isValidFuelBundleFilename("fr", "fr.json.gz"))
            assertFalse(isValidFuelBundleFilename("it", "../update.json"))
            assertFalse(isValidFuelBundleFilename("it", "it/sub.json.gz"))
            assertFalse(isValidFuelBundleFilename("it", "fr-0123abcd.json.gz"))
            assertFalse(isValidFuelBundleFilename("it", "it-0123abcd.json.gz?x=1"))

            var fileCalls = 0
            val badMeta =
                FuelCountryMeta(
                    country = "it",
                    sourceName = "MIMIT",
                    sourceUrl = "https://carburanti.mise.gov.it/",
                    rhythmHours = 36,
                    priceRhythmHours = 168,
                    fetchedAt = now,
                    file = "../releases/latest/download/update.json",
                    sha256 = "a".repeat(64),
                )
            val repo =
                FuelPriceRepository(
                    source =
                        object : FuelPriceSource {
                            override suspend fun manifest(servers: List<String>) =
                                SourceAnswer.Answered(FuelManifest(1, now, listOf(badMeta)), "https://fuel.example")

                            override suspend fun countryFile(
                                servers: List<String>,
                                file: String,
                                expectedSha256: String,
                            ): SourceAnswer<ByteArray> {
                                fileCalls++
                                return SourceAnswer.Unreachable
                            }
                        },
                    cache = null,
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { now * 1000L },
                    io = StandardTestDispatcher(testScheduler),
                )
            val res = repo.loadCountries(listOf("it"))
            assertTrue(res.countries.isEmpty())
            assertEquals(0, fileCalls)
        }

    @Test
    fun milanGridExaminesHundredsNot21000StationsAndSearchControllerMatchesOnceAcrossCheapestAndGrade() =
        runTest {
            val milanCentre = GeoPoint(45.4642, 9.1900)
            val milanView = GeoBox(west = 9.170, south = 45.450, east = 9.210, north = 45.480)
            val area = SearchArea(centre = milanCentre, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = milanView)

            // Build 21,500 Italian stations: 250 in/around Milan, 21,250 spread elsewhere across Italy.
            val stations = ArrayList<FuelStation>(21_500)
            for (i in 0 until 250) {
                val lat = 45.445 + (i / 20) * 0.004
                val lon = 9.165 + (i % 20) * 0.003
                stations +=
                    FuelStation(
                        id = "mi-$i",
                        country = "it",
                        lat = lat,
                        lon = lon,
                        brand = if (i % 2 == 0) "Agip Eni" else "Q8",
                        prices =
                            listOf(
                                FuelPriceEntry(FuelGrade.Diesel, 1.65 + (i % 10) * 0.02),
                                FuelPriceEntry(FuelGrade.Petrol95, 1.75 + (i % 10) * 0.02),
                            ),
                    )
            }
            for (i in 0 until 21_250) {
                val lat = 37.0 + (i % 150) * 0.05 // 37.0..44.45 (south of Milan)
                val lon = 10.0 + (i / 150) * 0.05 // 10.0..17.1 (east of Milan)
                stations +=
                    FuelStation(
                        id = "other-$i",
                        country = "it",
                        lat = lat,
                        lon = lon,
                        brand = "Api-Ip",
                        prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.80)),
                    )
            }
            val itMeta =
                FuelCountryMeta(
                    country = "it",
                    sourceName = "MIMIT",
                    sourceUrl = "https://carburanti.mise.gov.it/",
                    rhythmHours = 36,
                    priceRhythmHours = 168,
                    fetchedAt = 1_798_326_000L,
                    file = "it-12345678.json.gz",
                )
            val loadedIt = LoadedFuelCountry(itMeta, stations)
            val osmPlaces =
                (0 until 15).map { idx ->
                    val st = stations[idx]
                    OfflinePlace(
                        osm = OsmId(OsmType.Node, 1000L + idx),
                        name = if (idx % 2 == 0) "Eni $idx" else "Q8 $idx",
                        point = st.point,
                        category = "Petrol station",
                        key = "amenity",
                        value = "fuel",
                        facts = mapOf("amenity" to "fuel", "brand" to if (idx % 2 == 0) "Eni" else "Q8"),
                    )
                }
            val category = SearchCategory(tags = listOf(OsmTag("amenity", "fuel")), kind = PlaceKind.Fuel)
            val pre =
                SearchRanking.precomputeFuelMatches(
                    rows =
                        osmPlaces.map {
                            to.pubky.maps.search.SearchResult(
                                place =
                                    PlaceRef(
                                        uri = it.osm!!.url,
                                        name = it.name,
                                        point = it.point,
                                        osm = it.osm,
                                        source = PlaceSource.Map,
                                        category = it.category,
                                        facts = it.facts,
                                    ),
                                kind = PlaceKind.Fuel,
                            )
                        },
                    fuelCountries = mapOf("it" to loadedIt),
                    area = area,
                    category = category,
                )
            assertNotNull(pre)
            assertTrue(pre.stationsExamined in 100..600, "Expected some hundreds examined, got ${pre.stationsExamined}")
            assertEquals(15, pre.matchedByOsmKey.size)

            // SearchController runs matchFuelStations ONCE across initial search + Cheapest + grade + scope.
            var matchCalls = 0
            val dispatcher = StandardTestDispatcher(testScheduler)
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
                    ) = SourceAnswer.Answered(osmPlaces, "https://overpass.example")
                }
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea) = listOf("it")

                    override suspend fun countriesForPoints(points: List<GeoPoint>) = emptyList<String>()

                    override suspend fun loadCountries(countries: List<String>) = FuelCountriesAnswer(mapOf("it" to loadedIt))

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }
            val controller =
                SearchController(
                    search = placeSearch,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    fuelPrices = fuelLookup,
                    io = dispatcher,
                    onFuelMatch = { matchCalls++ },
                )
            controller.searchKind(
                to.pubky.maps.search
                    .SearchGridKind("Petrol stations"),
                area,
            )
            advanceUntilIdle()
            val afterSearchCalls = matchCalls
            assertEquals(1, afterSearchCalls)

            controller.toggleCheapestFuel()
            controller.setFuelGrade(FuelGrade.Petrol95)
            controller.setScope(SearchScope.ThisArea)
            controller.setScope(SearchScope.Everywhere)
            assertEquals(1, matchCalls)
            assertEquals(FuelGrade.Petrol95, controller.state.value.activeFuelGrade)
        }

    @Test
    fun incrementalPublishRecomputesWhenBrandArrivesForSameCandidateUri() =
        runTest {
            val milanCentre = GeoPoint(45.4642, 9.1900)
            val area = SearchArea(centre = milanCentre, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = GeoBox(9.17, 45.45, 9.21, 45.48))
            val osm = OsmId(OsmType.Node, 42L)
            val shellStation =
                FuelStation(
                    "sh-1",
                    "it",
                    45.4642,
                    9.1900,
                    brand = "Shell",
                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.80)),
                )
            val q8Station =
                FuelStation(
                    "q8-1",
                    "it",
                    45.4643,
                    9.1900,
                    brand = "Q8",
                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.75)),
                )
            val itMeta =
                FuelCountryMeta(
                    "it",
                    "MIMIT",
                    "https://carburanti.mise.gov.it/",
                    36,
                    168,
                    1_798_326_000L,
                    file = "it-12345678.json.gz",
                )
            val loadedIt = LoadedFuelCountry(itMeta, listOf(q8Station, shellStation))

            val overpassGate = CompletableDeferred<Unit>()
            val placeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(
                        listOf(
                            PhotonPlace(
                                osm = osm,
                                name = "Station 42",
                                point = GeoPoint(45.4643, 9.1900),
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
                            ),
                        ),
                        "https://photon.example",
                    )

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
                        overpassGate.await()
                        return SourceAnswer.Answered(
                            listOf(
                                OfflinePlace(
                                    osm = osm,
                                    name = "Station 42",
                                    point = GeoPoint(45.4643, 9.1900),
                                    category = "Petrol station",
                                    key = "amenity",
                                    value = "fuel",
                                    facts = mapOf("amenity" to "fuel", "brand" to "Shell"),
                                ),
                            ),
                            "https://overpass.example",
                        )
                    }
                }
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea) = listOf("it")

                    override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("it")

                    override suspend fun loadCountries(countries: List<String>) = FuelCountriesAnswer(mapOf("it" to loadedIt))

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }
            val dispatcher = StandardTestDispatcher(testScheduler)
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
                "q8-1",
                controller.state.value.listed
                    .first { it.place.osm == osm }
                    .fuelPrices
                    ?.station
                    ?.id,
            )

            overpassGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                "sh-1",
                controller.state.value.listed
                    .first { it.place.osm == osm }
                    .fuelPrices
                    ?.station
                    ?.id,
            )
        }

    @Test
    fun brandRulesRejectSharedPlaceNamesEsCampConflictsAndAmbiguousUnbrandedPlaceLookup() {
        // 1. "Shell Milano Nord" vs "Q8 Milano Nord" must NOT match on shared "Milano"/"Nord".
        val q8Nord =
            FuelStation(
                id = "q8",
                country = "it",
                lat = 45.4642,
                lon = 9.1900,
                brand = null,
                name = "Q8 Milano Nord",
                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.79)),
            )
        val shellNordOsm =
            OsmFuelCandidate(
                key = "shell-nord",
                point = GeoPoint(45.46425, 9.1900), // 5 m away
                name = "Shell Milano Nord",
                brand = null,
            )
        assertTrue(
            matchFuelStations(listOf(shellNordOsm), mapOf("it" to LoadedFuelCountry(frMeta, listOf(q8Nord)))).matchedByOsmKey.isEmpty(),
        )

        // 2. "Es Camp" must NOT match "Esso".
        val essoStation =
            FuelStation(
                id = "esso",
                country = "es",
                lat = 39.70,
                lon = 2.90,
                brand = "Esso",
                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.55)),
            )
        val esCampOsm = OsmFuelCandidate(key = "es-camp", point = GeoPoint(39.7003, 2.90), name = "Es Camp", brand = "Es Camp")
        assertTrue(
            matchFuelStations(listOf(esCampOsm), mapOf("es" to LoadedFuelCountry(frMeta, listOf(essoStation)))).matchedByOsmKey.isEmpty(),
        )

        // 3. Explicit brand conflict within 5 m NEVER matches.
        val bpCloseOsm = OsmFuelCandidate(key = "bp-5m", point = GeoPoint(45.46424, 9.1900), name = "BP", brand = "BP")
        val shellClose =
            FuelStation("sh-5m", "it", 45.4642, 9.1900, brand = "Shell", prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.85)))
        assertTrue(
            matchFuelStations(listOf(bpCloseOsm), mapOf("it" to LoadedFuelCountry(frMeta, listOf(shellClose)))).matchedByOsmKey.isEmpty(),
        )

        // 4. Place page 1-to-1 with nearby OSM stations prevents missing station from stealing opposite carriageway price.
        val motorwaySouth = GeoPoint(44.1940, 4.7310)
        val motorwayNorth = GeoPoint(44.1946, 4.7310) // ~67 m north
        val officialNorth =
            FuelStation("m-north", "fr", motorwayNorth.lat, motorwayNorth.lon, prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.88)))
        val loadedFrMotorway = LoadedFuelCountry(frMeta, listOf(officialNorth))
        val osmNorth = OsmFuelCandidate(key = "osm-north", point = motorwayNorth, name = "Station Nord")
        assertNull(
            matchSingleFuelStation(
                point = motorwaySouth,
                name = "Station Sud",
                brand = null,
                operator = null,
                loaded = loadedFrMotorway,
                nearbyOsmCandidates = listOf(osmNorth),
            ),
        )

        // 5. Without a brand on either side, requires 1 official within 100 m and 0 others within 200 m.
        val frSingle = FuelStation("fr-1", "fr", 48.8569, 2.3522, prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.79))) // ~33 m
        val frSecond = FuelStation("fr-2", "fr", 48.8580, 2.3522, prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.81))) // ~155 m
        assertNotNull(matchSingleFuelStation(paris, "Station", null, null, LoadedFuelCountry(frMeta, listOf(frSingle))))
        assertNull(matchSingleFuelStation(paris, "Station", null, null, LoadedFuelCountry(frMeta, listOf(frSingle, frSecond))))

        // 6. Generic "Petrol station" name is not mistaken for the Slovenian "Petrol" chain, and "Shell Petrol Station" matches Shell.
        val eniSt = FuelStation("eni-1", "it", 45.4642, 9.1900, brand = "Agip Eni", prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.79)))
        val unnamedOsm = OsmFuelCandidate("unnamed-1", GeoPoint(45.46425, 9.1900), name = "Petrol station", brand = null)
        assertEquals(
            "eni-1",
            matchFuelStations(
                listOf(unnamedOsm),
                mapOf("it" to LoadedFuelCountry(frMeta, listOf(eniSt))),
            ).matchedByOsmKey["unnamed-1"]?.station?.id,
        )
        val petrolSi =
            FuelStation("petrol-1", "si", 46.05, 14.50, brand = "Petrol", prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.65)))
        val shellGeneric = OsmFuelCandidate("sh-gen", GeoPoint(46.0501, 14.50), name = "Shell Petrol Station", brand = null)
        assertTrue(
            matchFuelStations(listOf(shellGeneric), mapOf("si" to LoadedFuelCountry(frMeta, listOf(petrolSi)))).matchedByOsmKey.isEmpty(),
        )

        // 7. Same OSM element with a slightly shifted out-center coordinate is deduplicated by targetKey.
        val wayCenterOsm =
            OsmFuelCandidate(
                key = "https://www.openstreetmap.org/way/50",
                point = GeoPoint(48.8570, 2.3522),
                name = "Station",
            )
        assertNotNull(
            matchSingleFuelStation(
                point = paris,
                name = "Station",
                brand = null,
                operator = null,
                loaded = LoadedFuelCountry(frMeta, listOf(frSingle)),
                nearbyOsmCandidates = listOf(wayCenterOsm),
                targetKey = "https://www.openstreetmap.org/way/50",
            ),
        )

        // 8. "ob" in Austrian and Slovenian station names never matches ÓB or creates a brand conflict,
        // and only an exact brand or operator resolves to ÓB.
        assertTrue(knownFuelBrandsFromName("St. Georgen ob Judenburg").isEmpty())
        assertTrue(knownFuelBrandsFromName("Bencinski servis ob Dravi").isEmpty())
        assertTrue(knownFuelBrandsFromName("ÓB").isEmpty())
        assertEquals(setOf("petrol"), knownFuelBrandsFromName("Petrol ob Savi"))
        assertEquals("st georgen ob judenburg", normalizeFuelBrand("St. Georgen ob Judenburg"))
        assertEquals("ob", normalizeFuelBrand("ÓB"))
        assertEquals("ob", normalizeFuelBrand("ÓB ehf."))

        val atOfficialShell =
            FuelStation("at-sh", "at", 47.2060, 14.6600, brand = "Shell", prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.599)))
        val atPlaceOsm =
            OsmFuelCandidate(
                key = "at-ob-name",
                point = GeoPoint(47.2062, 14.6600), // ~22 m
                name = "St. Georgen ob Judenburg",
            )
        assertEquals(
            "at-sh",
            matchFuelStations(listOf(atPlaceOsm), mapOf("at" to LoadedFuelCountry(frMeta, listOf(atOfficialShell))))
                .matchedByOsmKey["at-ob-name"]
                ?.station
                ?.id,
        )
        val atNonExactObBrandOsm =
            OsmFuelCandidate(
                key = "at-ob-brand",
                point = GeoPoint(47.2062, 14.6600),
                name = "Tankstelle",
                brand = "St. Georgen ob Judenburg",
            )
        assertTrue(
            matchFuelStations(
                listOf(atNonExactObBrandOsm),
                mapOf(
                    "is" to
                        LoadedFuelCountry(
                            frMeta,
                            listOf(
                                FuelStation(
                                    "ob-only",
                                    "is",
                                    47.2060,
                                    14.6600,
                                    brand = "ÓB",
                                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.5)),
                                ),
                            ),
                        ),
                ),
            ).matchedByOsmKey.isEmpty(),
        )
        val siOfficialPetrol =
            FuelStation("si-pe", "si", 46.5500, 15.5000, brand = "Petrol", prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.519)))
        val siPlaceOsm =
            OsmFuelCandidate(
                key = "si-ob-name",
                point = GeoPoint(46.5502, 15.5000), // ~22 m
                name = "Bencinski servis ob Dravi",
            )
        assertEquals(
            "si-pe",
            matchFuelStations(listOf(siPlaceOsm), mapOf("si" to LoadedFuelCountry(frMeta, listOf(siOfficialPetrol))))
                .matchedByOsmKey["si-ob-name"]
                ?.station
                ?.id,
        )

        // 9. OSM brand=ÓB, operator=Olís keeps ÓB only and never takes a nearby Olís station's price.
        val isMeta =
            FuelCountryMeta(
                country = "is",
                sourceName = "Gasvaktin",
                sourceUrl = "https://gasvaktin.is/",
                currency = "ISK",
                rhythmHours = 96,
                priceRhythmHours = 168,
                fetchedAt = 1_798_620_000L,
                file = "is.json.gz",
            )
        val olisNearby =
            FuelStation(
                id = "ol_near",
                country = "is",
                lat = 64.1300,
                lon = -21.8500,
                brand = "Olís",
                prices = listOf(FuelPriceEntry(FuelGrade.Petrol95, 299.9)),
            )
        val obFurther =
            FuelStation(
                id = "ob_far",
                country = "is",
                lat = 64.1306,
                lon = -21.8500, // ~67 m away
                brand = "ÓB",
                prices = listOf(FuelPriceEntry(FuelGrade.Petrol95, 245.5)),
            )
        val obOsm =
            OsmFuelCandidate(
                key = "osm-ob",
                point = GeoPoint(64.13005, -21.8500), // ~6 m from Olís, ~61 m from ÓB
                name = "ÓB",
                brand = "ÓB",
                operator = "Olís",
            )
        assertTrue(
            matchFuelStations(listOf(obOsm), mapOf("is" to LoadedFuelCountry(isMeta, listOf(olisNearby))))
                .matchedByOsmKey
                .isEmpty(),
        )
        assertEquals(
            "ob_far",
            matchFuelStations(listOf(obOsm), mapOf("is" to LoadedFuelCountry(isMeta, listOf(olisNearby, obFurther))))
                .matchedByOsmKey["osm-ob"]
                ?.station
                ?.id,
        )
        val operatorOnlyOb =
            OsmFuelCandidate(
                key = "osm-ob-op",
                point = GeoPoint(64.1312, -21.8500), // ~133 m from Olís (>100 m), ~67 m from ÓB
                name = "Sjálfsafgreiðslustöð",
                brand = null,
                operator = "ÓB",
            )
        assertEquals(
            "ob_far",
            matchFuelStations(listOf(operatorOnlyOb), mapOf("is" to LoadedFuelCountry(isMeta, listOf(olisNearby, obFurther))))
                .matchedByOsmKey["osm-ob-op"]
                ?.station
                ?.id,
        )
        val operatorOnlyOlis =
            OsmFuelCandidate(
                key = "osm-olis-op",
                point = GeoPoint(64.13005, -21.8500),
                name = "Bensínstöð",
                brand = null,
                operator = "Olís",
            )
        assertEquals(
            "ol_near",
            matchFuelStations(listOf(operatorOnlyOlis), mapOf("is" to LoadedFuelCountry(isMeta, listOf(olisNearby))))
                .matchedByOsmKey["osm-olis-op"]
                ?.station
                ?.id,
        )
    }

    @Test
    fun latestTimestampLineIsOldOnlyWhenFeedOrLatestTimestampIsOld() {
        val now = 1_798_326_000L
        val prices =
            FuelStationPrices(
                FuelStation(
                    id = "1",
                    country = "fr",
                    lat = 48.8566,
                    lon = 2.3522,
                    prices =
                        listOf(
                            FuelPriceEntry(FuelGrade.Diesel, 1.649, updatedAtEpochSec = now - 3_600L), // Today, fresh
                            FuelPriceEntry(FuelGrade.E85, 0.899, updatedAtEpochSec = now - 200L * 3600L), // Old
                        ),
                ),
                frMeta.copy(fetchedAt = now, sourceUpdatedAt = now - 1_800L),
            )
        assertTrue(prices.isAnyOld(now))
        assertFalse(prices.isLatestTimestampOld(now))

        val staleLatest =
            prices.copy(
                station =
                    prices.station.copy(
                        prices = listOf(FuelPriceEntry(FuelGrade.E85, 0.899, updatedAtEpochSec = now - 200L * 3600L)),
                    ),
            )
        assertTrue(staleLatest.isLatestTimestampOld(now))
    }

    @Test
    fun notFoundCountryFileWithKeptManifestRefreshesOnceAndUnreachableDoesNot() =
        runTest {
            val now = 1_798_326_000L

            fun bundle(
                country: String,
                price: Double,
            ): ByteArray =
                """
                {"country":"$country","fetchedAt":$now,"stations":[
                  {"id":"1","lat":45.4642,"lon":9.1900,"brand":"Eni","prices":[{"grade":"diesel","price":$price}]}
                ]}
                """.trimIndent().encodeToByteArray()

            fun meta(
                country: String,
                bytes: ByteArray,
                tag: String,
            ): FuelCountryMeta {
                val sha = bytes.toByteString().sha256().hex()
                return FuelCountryMeta(
                    country = country,
                    sourceName = "Test",
                    sourceUrl = "https://fuel.example/",
                    rhythmHours = 6,
                    priceRhythmHours = 24,
                    fetchedAt = now,
                    file = "$country-$tag.json.gz",
                    sha256 = sha,
                )
            }

            val frV1 = bundle("fr", 1.81)
            val itV2 = bundle("it", 1.72)
            val esV2 = bundle("es", 1.54)
            val m1 =
                FuelManifest(
                    version = 1,
                    builtAt = now,
                    countries =
                        listOf(
                            meta("fr", frV1, "11111111"),
                            meta("it", itV2, "11111111"),
                            meta("es", esV2, "11111111"),
                        ),
                )
            val m2 =
                FuelManifest(
                    version = 1,
                    builtAt = now + 1200,
                    countries =
                        listOf(
                            meta("fr", frV1, "22222222"),
                            meta("it", itV2, "22222222"),
                            meta("es", esV2, "22222222"),
                            meta("pt", bundle("pt", 1.62), "22222222"),
                        ),
                )

            var manifestCalls = 0
            val requestedPaths = ArrayList<String>()
            var activeManifest = m1
            var ptUnreachable = false
            val engine =
                MockEngine { request ->
                    val path = request.url.encodedPath.trimStart('/')
                    requestedPaths += path
                    when (path) {
                        "fuel-manifest.json" -> {
                            manifestCalls++
                            respond(
                                content =
                                    kotlinx.serialization.json.Json
                                        .encodeToString(FuelManifest.serializer(), activeManifest),
                                status = HttpStatusCode.OK,
                            )
                        }

                        "fr-11111111.json.gz" -> {
                            respond(frV1, HttpStatusCode.OK)
                        }

                        "it-11111111.json.gz" -> {
                            respond(ByteArray(0), HttpStatusCode.NotFound)
                        }

                        "it-22222222.json.gz" -> {
                            respond(itV2, HttpStatusCode.OK)
                        }

                        "es-22222222.json.gz" -> {
                            respond(esV2, HttpStatusCode.OK)
                        }

                        "pt-22222222.json.gz" -> {
                            if (ptUnreachable) {
                                throw IOException("connection timed out")
                            } else {
                                respond(ByteArray(0), HttpStatusCode.NotFound)
                            }
                        }

                        else -> {
                            respond(ByteArray(0), HttpStatusCode.NotFound)
                        }
                    }
                }
            var clockMs = now * 1000L
            val repo =
                FuelPriceRepository(
                    source = HttpFuelPriceSource(HttpClient(engine)),
                    cache = ShaCheckingFakeDiskCache(),
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { clockMs },
                    io = StandardTestDispatcher(testScheduler),
                )

            // 1. Initial load caches M1 in memory.
            val first = repo.loadCountries(listOf("fr"))
            assertEquals(1, manifestCalls)

            // 2. 20 minutes later (within 30-min manifest TTL), CI replaced M1 -> M2 and pruned old files.
            activeManifest = m2
            clockMs += 20L * 60L * 1000L
            val second = repo.loadCountries(listOf("it", "es"))
            assertEquals(2, manifestCalls)
            assertEquals(
                1.72,
                second.countries["it"]
                    ?.stations
                    ?.single()
                    ?.prices
                    ?.single()
                    ?.price,
            )
            assertEquals(
                1.54,
                second.countries["es"]
                    ?.stations
                    ?.single()
                    ?.prices
                    ?.single()
                    ?.price,
            )
            assertFalse("es-11111111.json.gz" in requestedPaths)

            // 3. A server that does not answer at all (Unreachable) does NOT re-read the manifest.
            ptUnreachable = true
            clockMs += 5L * 60L * 1000L // still within 30-min manifest TTL since refresh
            val third = repo.loadCountries(listOf("pt"))
            assertTrue(third.countries.isEmpty())
            assertEquals(2, manifestCalls)
        }

    @Test
    fun stationsNearPointsStepsAlongLongStraightSegmentAndMatchesDistanceMeters() {
        val midStation =
            FuelStation(
                id = "mid",
                country = "it",
                lat = 45.08,
                lon = 9.12,
                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.75)),
            )
        val borderStation =
            FuelStation(
                id = "border",
                country = "it",
                lat = 45.02005,
                lon = 9.01,
                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.79)),
            )
        val grid = FuelStationGrid.build(listOf(midStation, borderStation))

        // Straight 26 km diagonal segment from (45.0, 9.0) to (45.16, 9.24): midStation is in the middle.
        val along = grid.stationsNearPoints(listOf(GeoPoint(45.0, 9.0), GeoPoint(45.16, 9.24)), radiusMeters = 5_000.0)
        assertTrue(along.any { it.id == "mid" }, "Expected midpoint station along > 10 km segment, got ${along.map { it.id }}")

        // Station 149.9 m north across the 45.02° cell boundary must be found for a 150 m query.
        val metersPerDeg = 6_371_008.8 * PI / 180.0
        val queryPt = GeoPoint(borderStation.lat - 149.9 / metersPerDeg, borderStation.lon)
        assertTrue(distanceMeters(queryPt, borderStation.point) < 150.0)
        val near = grid.stationsNear(queryPt, 150.0)
        assertTrue(near.any { it.id == "border" }, "Expected station at 149.9 m across 0.02° boundary, got ${near.map { it.id }}")
    }

    @Test
    fun corruptUpdateDoesNotOverwriteValidDiskCache() =
        runTest {
            val now = 1_798_326_000L
            val v1Payload =
                """
                {"country":"fr","fetchedAt":$now,"stations":[
                  {"id":"1","lat":48.8566,"lon":2.3522,"brand":"Total","prices":[{"grade":"diesel","price":1.75}]}
                ]}
                """.trimIndent().encodeToByteArray()
            val v1Sha = v1Payload.toByteString().sha256().hex()
            val corruptPayload = "{not valid json".encodeToByteArray()
            val corruptSha = corruptPayload.toByteString().sha256().hex()
            val metaV1 = frMeta.copy(fetchedAt = now, file = "fr-${v1Sha.take(8)}.json.gz", sha256 = v1Sha)
            val metaV2Corrupt = frMeta.copy(fetchedAt = now + 60, file = "fr-${corruptSha.take(8)}.json.gz", sha256 = corruptSha)

            val disk = ShaCheckingFakeDiskCache()
            var clockMs = now * 1000L
            var activeManifest = FuelManifest(1, now, listOf(metaV1))
            val files =
                mapOf(
                    metaV1.file to v1Payload,
                    metaV2Corrupt.file to corruptPayload,
                )
            val source =
                object : FuelPriceSource {
                    override suspend fun manifest(servers: List<String>) = SourceAnswer.Answered(activeManifest, "https://fuel.example")

                    override suspend fun countryFile(
                        servers: List<String>,
                        file: String,
                        expectedSha256: String,
                    ): SourceAnswer<ByteArray> =
                        files[file]?.let { SourceAnswer.Answered(it, "https://fuel.example") } ?: SourceAnswer.Unreachable
                }

            val repo =
                FuelPriceRepository(
                    source = source,
                    cache = disk,
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { clockMs },
                    io = StandardTestDispatcher(testScheduler),
                )
            val initial = repo.loadCountries(listOf("fr"))
            assertEquals(
                1.75,
                initial.countries["fr"]
                    ?.stations
                    ?.single()
                    ?.prices
                    ?.single()
                    ?.price,
            )

            // Manifest advances to a matching-SHA payload whose JSON is corrupt: must keep v1 on disk intact.
            activeManifest = FuelManifest(1, now + 60, listOf(metaV2Corrupt))
            clockMs += 35L * 60L * 1000L
            val afterCorrupt = repo.loadCountries(listOf("fr"))
            assertEquals(
                1.75,
                afterCorrupt.countries["fr"]
                    ?.stations
                    ?.single()
                    ?.prices
                    ?.single()
                    ?.price,
            )

            // Cold offline restart against the same disk cache must still restore v1.
            val coldOfflineRepo =
                FuelPriceRepository(
                    source = source,
                    cache = disk,
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { clockMs },
                    offlineMode = { true },
                    io = StandardTestDispatcher(testScheduler),
                )
            val restored = coldOfflineRepo.loadCountries(listOf("fr"))
            assertTrue(restored.countries.containsKey("fr"), "Expected v1 preserved on disk after corrupt update")
            assertEquals(
                1.75,
                restored.countries["fr"]
                    ?.stations
                    ?.single()
                    ?.prices
                    ?.single()
                    ?.price,
            )
        }

    @Test
    fun mismatchedCountryMetaShaIsRejectedOnFallbackDiskRead() =
        runTest {
            val now = 1_798_326_000L
            val v1Payload =
                """
                {"country":"fr","fetchedAt":$now,"stations":[
                  {"id":"1","lat":48.8566,"lon":2.3522,"prices":[{"grade":"diesel","price":1.75}]}
                ]}
                """.trimIndent().encodeToByteArray()
            val v2Meta = frMeta.copy(fetchedAt = now + 60, file = "fr-22222222.json.gz", sha256 = "b".repeat(64))
            val disk = ShaCheckingFakeDiskCache()
            disk.writeCountryGz("fr", v1Payload)
            disk.writeCountryMeta("fr", v2Meta)
            disk.writeManifest(
                kotlinx.serialization.json.Json
                    .encodeToString(FuelManifest.serializer(), FuelManifest(1, now + 60, listOf(v2Meta))),
            )

            val repo =
                FuelPriceRepository(
                    source =
                        object : FuelPriceSource {
                            override suspend fun manifest(servers: List<String>) = SourceAnswer.Unreachable

                            override suspend fun countryFile(
                                servers: List<String>,
                                file: String,
                                expectedSha256: String,
                            ) = SourceAnswer.Unreachable
                        },
                    cache = disk,
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { now * 1000L },
                    offlineMode = { true },
                    io = StandardTestDispatcher(testScheduler),
                )
            val res = repo.loadCountries(listOf("fr"))
            assertTrue(res.countries.isEmpty(), "Expected mismatched .json.gz / .meta.json SHA-256 to be rejected")
        }

    @Test
    fun fileDiskCacheRejectsMismatchedCountryMetaAndBlankFile() {
        val fs = FakeFileSystem()
        val dir = "/cache/fuel-prices".toPath()
        val cache = FileFuelPriceDiskCache(fs, dir)
        val payload = """{"country":"fr","fetchedAt":1798326000,"stations":[]}""".encodeToByteArray()
        val sha = payload.toByteString().sha256().hex()
        cache.writeCountryGz("fr", payload)
        assertNotNull(cache.readCountryGz("fr", sha.uppercase()))
        assertNull(cache.readCountryGz("fr", "0".repeat(64)))

        cache.writeCountryMeta("fr", frMeta.copy(country = "es", file = "es.json.gz", sha256 = sha))
        assertNull(cache.readCountryMeta("fr"))

        cache.writeCountryMeta("fr", frMeta.copy(country = "fr", file = "", sha256 = sha))
        assertNull(cache.readCountryMeta("fr"))

        val validMeta = frMeta.copy(country = "fr", file = "fr-${sha.take(8)}.json.gz", sha256 = sha)
        cache.writeCountryMeta("fr", validMeta)
        assertEquals(validMeta, cache.readCountryMeta("fr"))
    }

    @Test
    fun failedManifestRefreshLoadsNoUncachedCountryAndCaseInsensitiveShaReusesMemory() =
        runTest {
            val now = 1_798_326_000L
            val frPayload =
                """
                {"country":"fr","fetchedAt":$now,"stations":[
                  {"id":"1","lat":48.8566,"lon":2.3522,"prices":[{"grade":"diesel","price":1.75}]}
                ]}
                """.trimIndent().encodeToByteArray()
            val frShaLower =
                frPayload
                    .toByteString()
                    .sha256()
                    .hex()
                    .lowercase()
            val metaFrLower = frMeta.copy(fetchedAt = now, file = "fr-${frShaLower.take(8)}.json.gz", sha256 = frShaLower)
            val metaFrUpper = metaFrLower.copy(sha256 = frShaLower.uppercase())

            var manifestAnswer: SourceAnswer<FuelManifest> =
                SourceAnswer.Answered(FuelManifest(1, now, listOf(metaFrLower)), "https://fuel.example")
            var fileFetches = 0
            var gunzipCalls = 0
            var manifestAsks = 0
            var clockMs = now * 1000L
            val repo =
                FuelPriceRepository(
                    source =
                        object : FuelPriceSource {
                            override suspend fun manifest(servers: List<String>): SourceAnswer<FuelManifest> {
                                manifestAsks++
                                return manifestAnswer
                            }

                            override suspend fun countryFile(
                                servers: List<String>,
                                file: String,
                                expectedSha256: String,
                            ): SourceAnswer<ByteArray> {
                                fileFetches++
                                return SourceAnswer.Answered(frPayload, "https://fuel.example")
                            }
                        },
                    cache = ShaCheckingFakeDiskCache(),
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ ->
                        gunzipCalls++
                        b
                    },
                    nowMillis = { clockMs },
                    io = StandardTestDispatcher(testScheduler),
                )

            assertEquals(setOf("fr"), repo.loadCountries(listOf("fr")).countries.keys)
            assertEquals(1, fileFetches)
            assertEquals(1, gunzipCalls)

            // Same SHA in uppercase hex with unchanged fetchedAt reuses in-memory country without re-fetching or re-decoding.
            clockMs += 35L * 60L * 1000L
            manifestAnswer = SourceAnswer.Answered(FuelManifest(1, now, listOf(metaFrUpper)), "https://fuel.example")
            assertEquals(setOf("fr"), repo.loadCountries(listOf("fr")).countries.keys)
            assertEquals(1, fileFetches)
            assertEquals(1, gunzipCalls)

            // Stale manifest cached (only fr), manifest refresh fails, user asks for es: nothing loaded, no file asked.
            clockMs += 35L * 60L * 1000L
            manifestAnswer = SourceAnswer.Unreachable
            val asksBeforeEs = manifestAsks
            val esResult = repo.loadCountries(listOf("es"))
            assertTrue(esResult.countries.isEmpty())
            assertEquals(asksBeforeEs + 1, manifestAsks)
            assertEquals(1, fileFetches)
        }

    @Test
    fun parseFuelCountryAndGridAndAreaHardeningHandlesInvalidInputs() =
        runTest {
            val raw =
                """
                {
                  "country": "fr",
                  "fetchedAt": 1798326000,
                  "stations": [
                    {
                      "id": "   ",
                      "lat": 48.8566,
                      "lon": 2.3522,
                      "prices": [{"grade": "diesel", "price": 1.65}]
                    },
                    {
                      "id": "ok-1",
                      "lat": 48.8566,
                      "lon": 2.3522,
                      "prices": [
                        {"grade": "diesel", "price": 1.65, "at": 9223372036854775807},
                        {"grade": "e10", "price": 1.72, "at": -5}
                      ]
                    }
                  ]
                }
                """.trimIndent()
            val stations = parseFuelCountryJson(raw, expectedCountry = "fr")
            assertEquals(1, stations.size)
            assertEquals("ok-1", stations[0].id)
            assertEquals(listOf<Long?>(null, null), stations[0].prices.map { it.updatedAtEpochSec })

            val now = 1_798_326_000L
            val futureMeta = frMeta.copy(rhythmHours = -1, priceRhythmHours = -1, fetchedAt = now, sourceUpdatedAt = now)
            val freshEntry = FuelPriceEntry(FuelGrade.Diesel, 1.65, updatedAtEpochSec = now)
            assertFalse(freshEntry.isOld(futureMeta, now))
            assertFalse(FuelStationPrices(stations[0], futureMeta).isFeedOld(now))
            assertFalse(FuelStationPrices(stations[0], futureMeta).isLatestTimestampOld(now))

            val formatSafe = formatFuelTimestamp(Long.MAX_VALUE, now, TimeZone.UTC)
            assertTrue(formatSafe.isNotEmpty())

            // Grid skips invalid/NaN stations and handles interpolated segment points at extreme bounds.
            val grid =
                FuelStationGrid.build(
                    listOf(
                        stations[0],
                        FuelStation("nan", "fr", Double.NaN, 2.0, prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.6))),
                        FuelStation("oob", "fr", 90.001, 2.0, prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.6))),
                        FuelStation("pole", "fr", 90.0, 180.0, prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.6))),
                    ),
                )
            assertTrue(grid.stationsNear(GeoPoint(0.0, 2.0), 1_000.0).isEmpty())
            assertTrue(grid.stationsNear(GeoPoint(90.0, 2.0), 1_000.0).isEmpty())
            assertEquals(setOf("ok-1", "pole"), grid.stationsInBox(GeoBox(-180.0, -90.0, 180.0, 90.0)).map { it.id }.toSet())
            val poleHit = grid.stationsNearPoints(listOf(GeoPoint(89.9, 179.9), GeoPoint(90.0, 180.0)), 1_000.0)
            assertEquals(listOf("pole"), poleHit.map { it.id })

            // countriesForArea ignores out-of-range / NaN GeoBox edges while still keeping valid centre.
            registerTestSearchAssets()
            val repo =
                FuelPriceRepository(
                    source =
                        object : FuelPriceSource {
                            override suspend fun manifest(servers: List<String>) = SourceAnswer.Unreachable

                            override suspend fun countryFile(
                                servers: List<String>,
                                file: String,
                                expectedSha256: String,
                            ) = SourceAnswer.Unreachable
                        },
                    cache = null,
                    servers = { emptyList() },
                    gunzip = { b, _ -> b },
                    nowMillis = { now * 1000L },
                    io = StandardTestDispatcher(testScheduler),
                )
            val countries =
                repo.countriesForArea(
                    SearchArea(
                        centre = paris,
                        zoom = 14.0,
                        halfDiagonalMeters = 1_000.0,
                        view = GeoBox(west = -185.0, south = -95.0, east = Double.NaN, north = 95.0),
                    ),
                )
            assertEquals(listOf("fr"), countries)
        }

    @Test
    fun italyDailyFeedStaysFreshFor49And59HoursAndTurnsOldAfter60Hours() {
        // MIMIT publishes ~07:45Z with the previous day's 07:00Z snapshot (25 h..49 h old before the next file).
        val extractAt = 1_798_182_000L // 2026-12-25 07:00Z
        val itMeta =
            FuelCountryMeta(
                country = "it",
                sourceName = "MIMIT Osservaprezzi Carburanti",
                sourceUrl = "https://carburanti.mise.gov.it/",
                rhythmHours = 60,
                priceRhythmHours = 168,
                fetchedAt = extractAt + 25L * 3600L,
                sourceUpdatedAt = extractAt,
                file = "it-a696a4ec.json.gz",
            )
        val price = FuelPriceEntry(FuelGrade.Diesel, 1.729, updatedAtEpochSec = extractAt)
        val station = FuelStation("385139806", "it", 41.9, 12.48, brand = "Eni", prices = listOf(price))
        val prices = FuelStationPrices(station, itMeta)

        val beforeNextRelease = extractAt + 49L * 3600L
        assertFalse(prices.isFeedOld(beforeNextRelease))
        assertFalse(price.isOld(itMeta, beforeNextRelease))
        assertFalse(prices.isLatestTimestampOld(beforeNextRelease))

        val inside60hMargin = extractAt + 59L * 3600L
        assertFalse(prices.isFeedOld(inside60hMargin))
        assertFalse(price.isOld(itMeta, inside60hMargin))
        assertFalse(prices.isLatestTimestampOld(inside60hMargin))

        val missedRelease = extractAt + 61L * 3600L
        assertTrue(prices.isFeedOld(missedRelease))
        assertTrue(price.isOld(itMeta, missedRelease))
        assertTrue(prices.isLatestTimestampOld(missedRelease))
    }

    @Test
    fun repositorySkipsManifestOmittedCountriesSilentlyAcrossLoadSearchAlongRouteAndPlacePage() =
        runTest {
            val now = 1_798_350_000L

            val frJson =
                """
                {"country":"fr","fetchedAt":$now,"stations":[
                  {"id":"1","lat":48.8566,"lon":2.3522,"prices":[{"grade":"diesel","price":1.75}]}
                ]}
                """.trimIndent()
            val manifestAnswer: SourceAnswer<FuelManifest> =
                SourceAnswer.Answered(FuelManifest(version = 1, builtAt = now, countries = listOf(frMeta)), "https://fuel.example")
            val source =
                object : FuelPriceSource {
                    override suspend fun manifest(servers: List<String>) = manifestAnswer

                    override suspend fun countryFile(
                        servers: List<String>,
                        file: String,
                        expectedSha256: String,
                    ) = SourceAnswer.Answered(frJson.encodeToByteArray(), "https://fuel.example")
                }

            var offline = false
            val disk = FakeDiskCache()
            val repo =
                FuelPriceRepository(
                    source = source,
                    cache = disk,
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { now * 1000L },
                    offlineMode = { offline },
                    io = StandardTestDispatcher(testScheduler),
                )

            // 1. Live manifest omits Spain ("es"): no prices loaded.
            val esOnly = repo.loadCountries(listOf("es"))
            assertTrue(esOnly.countries.isEmpty())

            // 2. Border query requesting both France and Spain loads France.
            val border = repo.loadCountries(listOf("fr", "es"))
            assertEquals(setOf("fr"), border.countries.keys)

            // 3. Offline mode loads nothing for a country without a kept file.
            offline = true
            val offlineRes = repo.loadCountries(listOf("es"))
            assertTrue(offlineRes.countries.isEmpty())
            offline = false

            // 4. When manifest refresh fails with a stale disk manifest missing "es", the manifest is asked once and no file.
            var failingManifestAsks = 0
            var failingFileAsks = 0
            val failingRepo =
                FuelPriceRepository(
                    source =
                        object : FuelPriceSource {
                            override suspend fun manifest(servers: List<String>): SourceAnswer<FuelManifest> {
                                failingManifestAsks++
                                return SourceAnswer.Unreachable
                            }

                            override suspend fun countryFile(
                                servers: List<String>,
                                file: String,
                                expectedSha256: String,
                            ): SourceAnswer<ByteArray> {
                                failingFileAsks++
                                return SourceAnswer.Unreachable
                            }
                        },
                    cache = disk,
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { now * 1000L },
                    io = StandardTestDispatcher(testScheduler),
                )
            val failedRes = failingRepo.loadCountries(listOf("es"))
            assertTrue(failedRes.countries.isEmpty())
            assertEquals(1, failingManifestAsks)
            assertEquals(0, failingFileAsks)

            // 4b. Cached Spain bundle on disk is kept even if the live manifest omits Spain.
            val cachedEsDisk = ShaCheckingFakeDiskCache()
            val esMeta =
                FuelCountryMeta(
                    country = "es",
                    sourceName = "MITECO",
                    sourceUrl = "https://geoportalgasolineras.es/",
                    rhythmHours = 6,
                    priceRhythmHours = 24,
                    fetchedAt = now,
                    file = "es-11111111.json.gz",
                )
            val esJson =
                """
                {"country":"es","fetchedAt":$now,"stations":[
                  {"id":"4375","lat":40.4168,"lon":-3.7038,"prices":[{"grade":"diesel","price":1.539}]}
                ]}
                """.trimIndent()
            cachedEsDisk.writeCountryGz("es", esJson.encodeToByteArray())
            cachedEsDisk.writeCountryMeta("es", esMeta)
            val cachedOmittedRepo =
                FuelPriceRepository(
                    source = source,
                    cache = cachedEsDisk,
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { now * 1000L },
                    io = StandardTestDispatcher(testScheduler),
                )
            val keptEs = cachedOmittedRepo.loadCountries(listOf("es"))
            assertEquals(1, keptEs.countries["es"]?.stations?.size)

            // 4c. When a manifest initially lists "es", bundle returns 404, and forced refresh omits "es", nothing is loaded.
            var manifestCalls = 0
            val transitionRepo =
                FuelPriceRepository(
                    source =
                        object : FuelPriceSource {
                            override suspend fun manifest(servers: List<String>): SourceAnswer<FuelManifest> {
                                manifestCalls++
                                val list = if (manifestCalls == 1) listOf(esMeta) else listOf(frMeta)
                                return SourceAnswer.Answered(FuelManifest(1, now, list), "https://fuel.example")
                            }

                            override suspend fun countryFile(
                                servers: List<String>,
                                file: String,
                                expectedSha256: String,
                            ) = SourceAnswer.Unreachable

                            override suspend fun fetchCountryFile(
                                servers: List<String>,
                                file: String,
                                expectedSha256: String,
                            ) = FuelFileFetch.NotFound
                        },
                    cache = null,
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { now * 1000L },
                    io = StandardTestDispatcher(testScheduler),
                )
            val transitioned = transitionRepo.loadCountries(listOf("es"))
            assertTrue(transitioned.countries.isEmpty())
            assertEquals(2, manifestCalls)

            // 5. SearchController keeps Madrid OSM petrol station cleanly without grades when manifest omits Spain.
            val madridLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea) = listOf("es")

                    override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("es")

                    override suspend fun loadCountries(countries: List<String>) = repo.loadCountries(countries)

                    override suspend fun lookupForPlace(place: PlaceRef) = repo.lookupForPlace(place)
                }
            val madridArea = SearchArea(madrid, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = GeoBox(-3.72, 40.40, -3.68, 40.43))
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
            val dispatcher = StandardTestDispatcher(testScheduler)
            val searchController =
                SearchController(
                    search = search,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    fuelPrices = madridLookup,
                    io = dispatcher,
                )
            searchController.searchKind(
                to.pubky.maps.search
                    .SearchGridKind("Petrol stations"),
                madridArea,
            )
            advanceUntilIdle()
            assertEquals(
                listOf("Repsol Madrid"),
                searchController.state.value.listed
                    .map { it.place.name },
            )
            assertTrue(
                searchController.state.value.availableFuelGrades
                    .isEmpty(),
            )

            // 5b. Switching to Events (pinakesOnly) clears listed stations cleanly.
            searchController.setTypeFilter(SearchTypeFilter.Events)
            advanceUntilIdle()
            assertTrue(
                searchController.state.value.listed
                    .isEmpty(),
            )

            // 5c. Named fuel search ("Repsol") without category also reports omitted Spain via countriesForPoints.
            val repsolSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(
                        listOf(
                            PhotonPlace(
                                osm = OsmId(OsmType.Node, 4375),
                                name = "Repsol Madrid",
                                point = madrid,
                                osmKey = "amenity",
                                osmValue = "fuel",
                                type = "other",
                                street = null,
                                houseNumber = null,
                                postcode = null,
                                city = "Madrid",
                                state = null,
                                country = "Spain",
                                rank = 1,
                            ),
                        ),
                        "https://photon.example",
                    )

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(emptyList<PinakesPlace>()), "https://pinakes.example")
                }
            val namedController =
                SearchController(
                    search = repsolSearch,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    fuelPrices = madridLookup,
                    io = dispatcher,
                )
            namedController.onQueryChange("Repsol", madridArea)
            namedController.submit(madridArea)
            advanceUntilIdle()
            assertEquals(
                listOf("Repsol Madrid"),
                namedController.state.value.listed
                    .map { it.place.name },
            )
            assertTrue(
                namedController.state.value.availableFuelGrades
                    .isEmpty(),
            )

            // 6. AlongRouteController keeps Madrid corridor station without grades when manifest omits Spain.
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
            val alongController =
                AlongRouteController(
                    sources = AlongRouteSearch(search, fuelPrices = madridLookup, io = dispatcher),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )
            alongController.pickTile(AlongRouteTile.Fuel, madridDirs)
            advanceUntilIdle()
            assertEquals(
                listOf("Repsol Madrid"),
                alongController.state.value.results
                    .map { it.result.place.name },
            )
            assertTrue(
                alongController.state.value.availableFuelGrades
                    .isEmpty(),
            )

            // 7. PlacePageController leaves fuelPrices null without missing-price state for a Madrid petrol station.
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
            val pages = PlacePageController(data, cache = null, scope = this, io = dispatcher, fuelPrices = madridLookup)
            pages.open(
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/4375",
                    name = "Repsol Madrid",
                    point = madrid,
                    osm = OsmId(OsmType.Node, 4375),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel"),
                ),
            )
            advanceUntilIdle()
            assertEquals(
                "Repsol Madrid",
                pages.state.value
                    ?.place
                    ?.name,
            )
            assertNull(pages.state.value?.fuelPrices)

            // 8. AlongRouteController keeps Madrid corridor station without grades or unreachable state when fuel source fails.
            val failingFuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea) = listOf("es")

                    override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("es")

                    override suspend fun loadCountries(countries: List<String>) = FuelCountriesAnswer()

                    override suspend fun lookupForPlace(place: PlaceRef) = null
                }
            val alongFailController =
                AlongRouteController(
                    sources = AlongRouteSearch(search, fuelPrices = failingFuelLookup, io = dispatcher),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )
            alongFailController.pickTile(AlongRouteTile.Fuel, madridDirs)
            advanceUntilIdle()
            assertEquals(
                listOf("Repsol Madrid"),
                alongFailController.state.value.results
                    .map { it.result.place.name },
            )
            assertFalse(alongFailController.state.value.unreachable)
            assertTrue(
                alongFailController.state.value.availableFuelGrades
                    .isEmpty(),
            )

            // 9. PlacePageController leaves fuelPrices null for Madrid petrol station when fuel server is unreachable.
            val unreachableRepo =
                FuelPriceRepository(
                    source =
                        object : FuelPriceSource {
                            override suspend fun manifest(servers: List<String>) = SourceAnswer.Unreachable

                            override suspend fun countryFile(
                                servers: List<String>,
                                file: String,
                                expectedSha256: String,
                            ) = SourceAnswer.Unreachable
                        },
                    cache = null,
                    servers = { listOf("https://fuel.example") },
                    gunzip = { b, _ -> b },
                    nowMillis = { now * 1000L },
                    io = dispatcher,
                )
            val failingPages = PlacePageController(data, cache = null, scope = this, io = dispatcher, fuelPrices = unreachableRepo)
            failingPages.open(
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/4375",
                    name = "Repsol Madrid",
                    point = madrid,
                    osm = OsmId(OsmType.Node, 4375),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel"),
                ),
            )
            advanceUntilIdle()
            assertEquals(
                "Repsol Madrid",
                failingPages.state.value
                    ?.place
                    ?.name,
            )
            assertNull(failingPages.state.value?.fuelPrices)
        }

    @Test
    fun parsesDkkPricesAboveTenWhileEnforcingEurCapAndMatchesDanishStations() {
        val dkJson =
            """
            {
              "country": "dk",
              "fetchedAt": 1798551590,
              "stations": [
                {
                  "id": "ok:1034",
                  "lat": 55.29592,
                  "lon": 9.42464,
                  "brand": "OK",
                  "prices": [
                    {"grade": "petrol95", "price": 13.49},
                    {"grade": "diesel", "price": 14.49},
                    {"grade": "hvo", "price": 31.39},
                    {"grade": "petrol100", "price": 105.0}
                  ]
                },
                {
                  "id": "q8:8001",
                  "lat": 55.29700,
                  "lon": 9.42464,
                  "brand": "F24",
                  "prices": [{"grade": "e10", "price": 13.49}]
                }
              ]
            }
            """.trimIndent()
        val dkStations = parseFuelCountryJson(dkJson, expectedCountry = "dk")
        assertEquals(2, dkStations.size)
        assertEquals(
            listOf(FuelGrade.Petrol95, FuelGrade.Diesel, FuelGrade.Hvo),
            dkStations[0].prices.map { it.grade },
        )
        assertEquals("DKK", dkStations[0].prices[0].currency)
        assertEquals("13.49 kr/L", dkStations[0].prices[0].formattedPrice(includeLiterUnit = true))
        assertEquals("13.49 kr", dkStations[0].prices[0].formattedPrice(includeLiterUnit = false))

        // EUR feeds must still drop prices above 10.0 EUR/L.
        val frTooHighJson =
            """
            {
              "country": "fr",
              "fetchedAt": 1798551590,
              "stations": [
                {"id": "1", "lat": 48.85, "lon": 2.35, "prices": [{"grade": "diesel", "price": 13.49}]}
              ]
            }
            """.trimIndent()
        assertTrue(parseFuelCountryJson(frTooHighJson, expectedCountry = "fr").isEmpty())

        // Old manifests without currency field still default to EUR cleanly.
        val legacyManifest =
            parseFuelManifest(
                """
                {
                  "version": 1,
                  "builtAt": 1,
                  "countries": [
                    {
                      "country": "fr",
                      "sourceName": "FR",
                      "sourceUrl": "https://prix.example",
                      "rhythmHours": 24,
                      "priceRhythmHours": 168,
                      "fetchedAt": 1,
                      "file": "fr.json.gz"
                    }
                  ]
                }
                """.trimIndent(),
            )
        assertEquals("EUR", legacyManifest.countries.single().currency)

        // Brand matching works for OK, F24, and Danish characters (ø -> o).
        assertEquals("soborg", normalizeFuelBrand("Søborg"))
        val dkMeta =
            FuelCountryMeta(
                country = "dk",
                sourceName = "OK, Shell & Q8/F24 (BEK 1351/2025)",
                sourceUrl = "https://www.retsinformation.dk/eli/lta/2025/1351",
                rhythmHours = 24,
                priceRhythmHours = 168,
                fetchedAt = 1_798_551_590L,
                file = "dk.json.gz",
                currency = "DKK",
            )
        val extraDanishStation =
            FuelStation(
                id = "dk:soborg-1",
                country = "dk",
                lat = 55.74600,
                lon = 12.48600,
                brand = "Søborg",
                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 14.39, currency = "DKK")),
            )
        val loaded = mapOf("dk" to LoadedFuelCountry(dkMeta, dkStations + extraDanishStation))
        val osmOk =
            OsmFuelCandidate(
                key = "https://www.openstreetmap.org/node/1",
                point = GeoPoint(55.29595, 9.42465),
                name = "OK Søborg",
            )
        val osmF24 =
            OsmFuelCandidate(
                key = "https://www.openstreetmap.org/node/2",
                point = GeoPoint(55.29705, 9.42465),
                name = "F24 Tank",
            )
        val osmSoborg =
            OsmFuelCandidate(
                key = "https://www.openstreetmap.org/node/3",
                point = GeoPoint(55.74680, 12.48600), // ~89 m north, relies on brand match ("Søborg" vs "Soborg")
                brand = "Soborg",
            )
        val match = matchFuelStations(listOf(osmOk, osmF24, osmSoborg), loaded)
        assertEquals("ok:1034", match.matchedByOsmKey[osmOk.key]?.station?.id)
        assertEquals("q8:8001", match.matchedByOsmKey[osmF24.key]?.station?.id)
        assertEquals("dk:soborg-1", match.matchedByOsmKey[osmSoborg.key]?.station?.id)
        assertEquals(
            "Diesel 14.49 kr · Petrol 95 13.49 kr",
            fuelSummaryText(match.matchedByOsmKey.getValue(osmOk.key), FuelGrade.Diesel, 1_798_551_600L),
        )
    }

    private class ShaCheckingFakeDiskCache : FuelPriceDiskCache {
        private var manifestJson: String? = null
        private val files = HashMap<String, ByteArray>()
        private val metas = HashMap<String, FuelCountryMeta>()

        override fun readManifest(): FuelManifest? = manifestJson?.let(::parseFuelManifest)

        override fun writeManifest(manifestJson: String) {
            this.manifestJson = manifestJson
        }

        override fun readCountryGz(
            country: String,
            expectedSha256: String,
        ): ByteArray? {
            val bytes = files[country.lowercase()] ?: return null
            if (expectedSha256.isNotEmpty() &&
                !bytes
                    .toByteString()
                    .sha256()
                    .hex()
                    .equals(expectedSha256, ignoreCase = true)
            ) {
                return null
            }
            return bytes
        }

        override fun writeCountryGz(
            country: String,
            bytes: ByteArray,
        ) {
            files[country.lowercase()] = bytes
        }

        override fun readCountryMeta(country: String): FuelCountryMeta? = metas[country.lowercase()]

        override fun writeCountryMeta(
            country: String,
            meta: FuelCountryMeta,
        ) {
            metas[country.lowercase()] = meta
        }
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

    @Test
    fun brandFuelSearchUsesMyVehiclePreferredFuelGrade() =
        runTest {
            val station =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 901),
                    name = "Shell Paris",
                    point = paris,
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel", "brand" to "Shell"),
                )
            val feedStation =
                FuelStation(
                    id = "shell-901",
                    country = "fr",
                    lat = paris.lat,
                    lon = paris.lon,
                    brand = "Shell",
                    prices =
                        listOf(
                            FuelPriceEntry(FuelGrade.Diesel, 1.699),
                            FuelPriceEntry(FuelGrade.Petrol95, 1.849),
                        ),
                )
            val box = GeoBox(west = 2.30, south = 48.83, east = 2.40, north = 48.88)
            val area = SearchArea(centre = paris, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = box)
            val ranked =
                SearchRanking.rankWithMeta(
                    query = "Shell",
                    area = area,
                    photon =
                        listOf(
                            PhotonPlace(
                                osm = station.osm,
                                name = "Shell Paris",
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
                            ),
                        ),
                    pinakes = emptyList(),
                    overpass = emptyList(),
                    scope = SearchScope.AreaFirst,
                    filters = SearchFilters(),
                    category = null,
                    preferredFuel = "fuel:octane_95",
                    fuelCountries = mapOf("fr" to LoadedFuelCountry(frMeta, listOf(feedStation))),
                )
            assertEquals(FuelGrade.Petrol95, ranked.activeFuelGrade)

            val categoryRanked =
                SearchRanking.rankWithMeta(
                    query = "fuel",
                    area = area,
                    photon = emptyList(),
                    pinakes = emptyList(),
                    overpass = listOf(station),
                    scope = SearchScope.ThisArea,
                    filters = SearchFilters(),
                    category = SearchCategory(tags = listOf(OsmTag("amenity", "fuel")), kind = PlaceKind.Fuel),
                    preferredFuel = "fuel:octane_95",
                    fuelCountries = mapOf("fr" to LoadedFuelCountry(frMeta, listOf(feedStation))),
                )
            assertEquals(FuelGrade.Petrol95, categoryRanked.activeFuelGrade)
        }

    @Test
    fun parseFuelCountryNormalizesKnownUnitsAndRejectsHostileUnits() {
        val raw =
            """
            {
              "country": "pt",
              "currency": "EUR",
              "fetchedAt": 1798326000,
              "stations": [
                {
                  "id": "pt-1",
                  "lat": 38.7223,
                  "lon": -9.1393,
                  "brand": "Galp",
                  "prices": [
                    {"grade": "diesel", "price": 1.619, "unit": " l "},
                    {"grade": "cng", "price": 1.420, "unit": " KG "},
                    {"grade": "cng_m3", "price": 1.250, "unit": " M³ "},
                    {"grade": "petrol95", "price": 1.749, "unit": "gal\nline2\n${"x".repeat(500)}"},
                    {"grade": "lng", "price": 1.350, "unit": "bogus"}
                  ]
                }
              ]
            }
            """.trimIndent()
        val stations = parseFuelCountryJson(raw, expectedCountry = "pt")
        assertEquals(1, stations.size)
        val byGrade = stations.single().prices.associateBy { it.grade }
        assertEquals("L", byGrade.getValue(FuelGrade.Diesel).unit)
        assertEquals("kg", byGrade.getValue(FuelGrade.Cng).unit)
        assertEquals("m³", byGrade.getValue(FuelGrade.CngM3).unit)
        assertEquals("L", byGrade.getValue(FuelGrade.Petrol95).unit)
        assertEquals("kg", byGrade.getValue(FuelGrade.Lng).unit)
        assertEquals("€1.619", formatFuelPrice(1.619, unit = " l ", includeLiterUnit = false))
    }

    @Test
    fun searchQueryFuelOverridesVehicleFuelAndMissingVehicleFuelShowsNoPrice() {
        val station =
            OfflinePlace(
                osm = OsmId(OsmType.Node, 902),
                name = "TotalEnergies",
                point = paris,
                category = "Petrol station",
                key = "amenity",
                value = "fuel",
                facts = mapOf("amenity" to "fuel", "fuel:diesel" to "yes", "fuel:octane_95" to "yes"),
            )
        val feedStation =
            FuelStation(
                id = "tot-902",
                country = "fr",
                lat = paris.lat,
                lon = paris.lon,
                brand = "TotalEnergies",
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Diesel, 1.649),
                        FuelPriceEntry(FuelGrade.Petrol95, 1.829),
                        FuelPriceEntry(FuelGrade.E10, 1.799),
                        FuelPriceEntry(FuelGrade.Petrol98, 1.919),
                        FuelPriceEntry(FuelGrade.Lpg, 0.999),
                        FuelPriceEntry(FuelGrade.E85, 0.899),
                        FuelPriceEntry(FuelGrade.Petrol100, 2.049),
                        FuelPriceEntry(FuelGrade.Lng, 1.389),
                        FuelPriceEntry(FuelGrade.Biodiesel, 1.749),
                    ),
            )
        val box = GeoBox(west = 2.30, south = 48.83, east = 2.40, north = 48.88)
        val area = SearchArea(centre = paris, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = box)
        val fuelCountries = mapOf("fr" to LoadedFuelCountry(frMeta, listOf(feedStation)))

        fun rankFor(
            query: String,
            preferredFuel: String?,
            category: SearchCategory? = null,
        ) = SearchRanking.rankWithMeta(
            query = query,
            area = area,
            photon = emptyList(),
            pinakes = emptyList(),
            overpass = listOf(station),
            scope = SearchScope.ThisArea,
            filters = SearchFilters(),
            category = category,
            preferredFuel = preferredFuel,
            fuelCountries = fuelCountries,
        )

        // Query wins over My vehicle fuel.
        assertEquals(FuelGrade.Petrol95, rankFor("petrol 95", "fuel:diesel").activeFuelGrade)
        assertEquals(FuelGrade.E10, rankFor("e10", "fuel:diesel").activeFuelGrade)
        assertEquals(FuelGrade.Petrol98, rankFor("petrol 98", "fuel:lpg").activeFuelGrade)
        assertEquals(FuelGrade.Diesel, rankFor("diesel", "fuel:lpg").activeFuelGrade)
        assertEquals(FuelGrade.Biodiesel, rankFor("biodiesel", "fuel:diesel").activeFuelGrade)

        // Generic fuel query falls back to My vehicle's fuel mapped via FuelGrade.osmKeys.
        val fuelCat = SearchCategory(tags = listOf(OsmTag("amenity", "fuel")), kind = PlaceKind.Fuel)
        assertEquals(FuelGrade.Petrol95, rankFor("fuel", "fuel:e5", fuelCat).activeFuelGrade)
        assertEquals(FuelGrade.Petrol100, rankFor("fuel", "fuel:octane_100", fuelCat).activeFuelGrade)
        assertEquals(FuelGrade.E85, rankFor("fuel", "fuel:e85", fuelCat).activeFuelGrade)
        assertEquals(FuelGrade.Lng, rankFor("fuel", "fuel:lng", fuelCat).activeFuelGrade)
        assertEquals(FuelGrade.Biodiesel, rankFor("fuel", "fuel:biodiesel", fuelCat).activeFuelGrade)
        assertEquals(FuelGrade.Diesel, rankFor("fuel", "fuel:HGV_diesel", fuelCat).activeFuelGrade)

        // Vehicle fuels without prices in the feed show no active grade (never fall back to Diesel).
        assertNull(rankFor("fuel", "fuel:hydrogen", fuelCat).activeFuelGrade)
        assertNull(rankFor("fuel", "fuel:octane_91", fuelCat).activeFuelGrade)
    }

    @Test
    fun countryMaxPricesParseFilterFormatSearchRouteAndReevaluateOnCardArrival() =
        runTest {
            registerTestSearchAssets()
            to.pubky.maps.search.CountryLanguages
                .clearLoadedForTest()
            to.pubky.maps.search.CountryLanguages
                .ensureLoaded(StandardTestDispatcher(testScheduler))
            val now = 1_798_568_941L
            val luMeta =
                FuelCountryMeta(
                    country = "lu",
                    sourceName = "STATEC Prix maxima des carburants",
                    sourceUrl = "https://data.public.lu/fr/datasets/economie-totale-et-prix-prix-prix-de-lenergie/",
                    rhythmHours = 24,
                    priceRhythmHours = 720,
                    fetchedAt = now,
                    sourceUpdatedAt = now,
                    stationCount = 0,
                    file = "lu-11223344.json.gz",
                )
            val bundleJson =
                """
                {
                  "country": "lu",
                  "currency": "EUR",
                  "fetchedAt": $now,
                  "sourceUpdatedAt": $now,
                  "stations": [],
                  "maxPrices": [
                    {"grade": "diesel", "price": 1.745, "at": ${now - 86_400L}},
                    {"grade": "petrol95", "price": 1.583, "at": ${now - 86_400L}},
                    {"grade": "petrol98", "price": 1.702, "at": ${now - 86_400L}},
                    {"grade": "lpg", "price": 0.861, "at": ${now - 86_400L}},
                    {"grade": "cng", "price": 0.001, "at": ${now - 86_400L}}
                  ]
                }
                """.trimIndent()
            val parsed = parseFuelCountryBundle(bundleJson, expectedCountry = "lu")
            assertTrue(parsed.stations.isEmpty())
            assertEquals(
                listOf(FuelGrade.Diesel, FuelGrade.Petrol95, FuelGrade.Petrol98, FuelGrade.Lpg),
                parsed.maxPrices.map { it.grade },
            )
            val loadedLu = LoadedFuelCountry(luMeta, parsed.stations, FuelStationGrid.build(parsed.stations), parsed.maxPrices)
            val luxPoint = GeoPoint(49.6116, 6.1319)

            // No fuel:* tags -> shows all country max grades.
            val untagged = countryMaxPricesForStation(loadedLu, luxPoint, name = "Aral", facts = mapOf("amenity" to "fuel"))!!
            assertTrue(untagged.isCountryMax)
            assertEquals(4, untagged.station.prices.size)
            assertEquals("At most: Diesel €1.745 · Petrol 95 €1.583", fuelSummaryText(untagged, null, now))

            // Explicit fuel:e10=yes matches Petrol95 when LU has no separate E10 entry; fuel:lpg=no hides LPG.
            val e10Only =
                countryMaxPricesForStation(
                    loadedLu,
                    luxPoint,
                    facts = mapOf("amenity" to "fuel", "fuel:diesel" to "yes", "fuel:e10" to "yes", "fuel:lpg" to "no"),
                )!!
            assertEquals(listOf(FuelGrade.Diesel, FuelGrade.Petrol95), e10Only.station.prices.map { it.grade })

            // Hydrogen-only station with no matching legal max grade gets no max price.
            assertNull(countryMaxPricesForStation(loadedLu, luxPoint, facts = mapOf("amenity" to "fuel", "fuel:hydrogen" to "yes")))

            // SearchController attaches country max prices without adding unmatched standalone stations.
            val luLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea): List<String> = listOf("lu")

                    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = listOf("lu")

                    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer =
                        FuelCountriesAnswer(if ("lu" in countries) mapOf("lu" to loadedLu) else emptyMap())

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? =
                        countryMaxPricesForStation(
                            loadedLu,
                            place.point ?: return null,
                            place.name,
                            place.facts["brand"],
                            place.address,
                            place.facts,
                        )
                }
            val osmFuel =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 4001),
                    name = "Esso Kirchberg",
                    point = luxPoint,
                    key = "amenity",
                    value = "fuel",
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel"),
                )
            val dispatcher = StandardTestDispatcher(testScheduler)
            val searchController =
                SearchController(
                    search =
                        object : PlaceSearch {
                            override suspend fun photon(
                                query: String,
                                area: SearchArea,
                                within: GeoBox?,
                            ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Answered(emptyList(), "https://photon.example")

                            override suspend fun overpassCategory(
                                category: SearchCategory,
                                area: SearchArea,
                            ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(listOf(osmFuel), "https://overpass.example")

                            override suspend fun pinakes(
                                query: String,
                                area: SearchArea,
                                viewer: String?,
                                within: GeoBox?,
                                filters: SearchFilters,
                            ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.example")
                        },
                    recents = InMemoryRecentSearchStore(),
                    fuelPrices = luLookup,
                    scope = this,
                    io = dispatcher,
                )
            val luxArea = SearchArea(centre = luxPoint, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = GeoBox(6.10, 49.59, 6.16, 49.63))
            searchController.searchKind(
                to.pubky.maps.search
                    .SearchGridKind("Petrol stations"),
                luxArea,
            )
            advanceUntilIdle()
            val results = searchController.state.value.listed
            assertEquals(1, results.size)
            assertTrue(results[0].fuelPrices?.isCountryMax == true)
            assertEquals("At most: Diesel €1.745 · Petrol 95 €1.583", fuelSummaryText(results[0].fuelPrices!!, null, now))

            val alongOsmFuel = osmFuel.copy(point = GeoPoint(49.6158, 6.1360))
            val alongPlaceSearch =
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
                    ) = SourceAnswer.Answered(listOf(alongOsmFuel), "https://overpass.example")
                }
            val luxEnd = GeoPoint(49.6200, 6.1400)
            val luxRoute =
                Route(
                    points = listOf(luxPoint, luxEnd),
                    meters = 1_200.0,
                    seconds = 120.0,
                    steps = emptyList(),
                )
            val luxDirs =
                Directions(
                    placeUri = "osm:node/4001",
                    place = luxEnd,
                    mode = TravelMode.Car,
                    position = luxPoint,
                    status = RouteStatus.Found(luxRoute, "https://valhalla.example"),
                )
            val alongController =
                AlongRouteController(
                    sources = AlongRouteSearch(alongPlaceSearch, fuelPrices = luLookup, io = dispatcher),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )
            alongController.pickTile(AlongRouteTile.Fuel, luxDirs)
            advanceUntilIdle()
            val alongHits = alongController.state.value.results
            assertEquals(1, alongHits.size)
            assertTrue(alongHits[0].fuelPrices?.isCountryMax == true)

            // PlacePageController loads all max prices before card arrival and re-filters once card brings fuel:* tags.
            val osmPlace =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/4001",
                    name = "Esso Kirchberg",
                    point = luxPoint,
                    osm = OsmId(OsmType.Node, 4001),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                )
            val cardWithFuelTags =
                PlaceCardInfo(
                    id = "c-lu-1",
                    uri = "https://www.openstreetmap.org/node/4001",
                    name = "Esso Kirchberg",
                    type = "GasStation",
                    category = "amenity/fuel",
                    address = "Luxembourg",
                    lat = luxPoint.lat,
                    lon = luxPoint.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("amenity" to "fuel", "fuel:diesel" to "yes", "fuel:lpg" to "no"),
                )
            val placeController =
                PlacePageController(
                    data =
                        object : PlaceData {
                            override suspend fun card(uris: List<String>) =
                                SourceAnswer.Answered(cardWithFuelTags, "https://pinakes.example")

                            override suspend fun cards(uris: List<String>) =
                                SourceAnswer.Answered(emptyList<PlaceCardInfo>(), "https://pinakes.example")

                            override suspend fun resolve(uri: String) = SourceAnswer.Answered(null, "https://pinakes.example")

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
                        },
                    cache = null,
                    viewer = { null },
                    fuelPrices = luLookup,
                    scope = this,
                    io = dispatcher,
                )
            placeController.open(osmPlace)
            advanceUntilIdle()
            val pageFuel = placeController.state.value?.fuelPrices
            assertTrue(pageFuel?.isCountryMax == true)
            assertEquals(listOf(FuelGrade.Diesel), pageFuel.orderedPrices().map { it.grade })

            // An isolated fuel:e10=no in LU must not hide Petrol 95 unless 95/E5 itself is marked no.
            val luLoaded =
                LoadedFuelCountry(
                    meta = luMeta,
                    stations = emptyList(),
                    maxPrices =
                        listOf(
                            FuelPriceEntry(FuelGrade.Diesel, 1.745, updatedAtEpochSec = 1_798_568_941L),
                            FuelPriceEntry(FuelGrade.Petrol95, 1.583, updatedAtEpochSec = 1_798_568_941L),
                            FuelPriceEntry(FuelGrade.Lpg, 0.861, updatedAtEpochSec = 1_798_568_941L),
                        ),
                )
            val onlyE10No =
                countryMaxPricesForStation(
                    loaded = luLoaded,
                    point = luxPoint,
                    facts = mapOf("amenity" to "fuel", "fuel:e10" to "no"),
                )
            assertEquals(
                listOf(FuelGrade.Diesel, FuelGrade.Petrol95, FuelGrade.Lpg),
                onlyE10No?.orderedPrices()?.map { it.grade },
            )
            assertEquals(
                "fuel:diesel=yes,fuel:octane_95=no",
                fuelTagSignature(
                    mapOf(
                        "amenity" to "fuel",
                        "FUEL:Octane_95" to " NO ",
                        "fuel:diesel" to "yes",
                    ),
                ),
            )

            // When late card facts exclude all legal-max grades (e.g. hydrogen only), stale maxPrices clear.
            val cardGate = CompletableDeferred<PlaceCardInfo>()
            val hydrogenController =
                PlacePageController(
                    data =
                        object : PlaceData {
                            override suspend fun card(uris: List<String>) =
                                SourceAnswer.Answered(cardGate.await(), "https://pinakes.example")

                            override suspend fun cards(uris: List<String>) =
                                SourceAnswer.Answered(emptyList<PlaceCardInfo>(), "https://pinakes.example")

                            override suspend fun resolve(uri: String) = SourceAnswer.Answered(null, "https://pinakes.example")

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
                        },
                    cache = null,
                    viewer = { null },
                    fuelPrices = luLookup,
                    scope = this,
                    io = dispatcher,
                )
            hydrogenController.open(osmPlace)
            advanceUntilIdle()
            assertTrue(
                hydrogenController.state.value
                    ?.fuelPrices
                    ?.isCountryMax == true,
            )
            cardGate.complete(cardWithFuelTags.copy(facts = mapOf("amenity" to "fuel", "fuel:hydrogen" to "yes")))
            advanceUntilIdle()
            assertNull(hydrogenController.state.value?.fuelPrices)
        }

    @Test
    fun countryMaxPricesNeverSortAgainstRealPricesOrEnableCheapestChipAlone() =
        runTest {
            registerTestSearchAssets()
            to.pubky.maps.search.CountryLanguages
                .clearLoadedForTest()
            to.pubky.maps.search.CountryLanguages
                .ensureLoaded(StandardTestDispatcher(testScheduler))
            val now = 1_798_568_941L
            val luxPoint = GeoPoint(49.6116, 6.1319)
            val frPoint = GeoPoint(49.3580, 6.1680) // Thionville, FR (>10 km from LU border)
            val luMeta =
                FuelCountryMeta(
                    country = "lu",
                    sourceName = "STATEC Prix maxima des carburants",
                    sourceUrl = "https://data.public.lu/fr/datasets/economie-totale-et-prix-prix-prix-de-lenergie/",
                    rhythmHours = 24,
                    priceRhythmHours = 720,
                    fetchedAt = now,
                    sourceUpdatedAt = now,
                    stationCount = 0,
                    file = "lu-11223344.json.gz",
                )
            val luPrices =
                FuelStationPrices(
                    FuelStation(
                        id = "max:lu",
                        country = "lu",
                        lat = luxPoint.lat,
                        lon = luxPoint.lon,
                        prices =
                            listOf(
                                FuelPriceEntry(FuelGrade.Diesel, 1.650, updatedAtEpochSec = now),
                                FuelPriceEntry(FuelGrade.Petrol95, 1.550, updatedAtEpochSec = now),
                            ),
                    ),
                    luMeta,
                    isCountryMax = true,
                )
            val frPrices =
                FuelStationPrices(
                    FuelStation(
                        id = "fr-1",
                        country = "fr",
                        lat = frPoint.lat,
                        lon = frPoint.lon,
                        brand = "TotalEnergies",
                        prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.790, updatedAtEpochSec = now)),
                    ),
                    frMeta,
                    isCountryMax = false,
                )

            assertEquals(Double.POSITIVE_INFINITY, luPrices.cheapestEuroPriceForSort(FuelGrade.Diesel))
            assertEquals(1.790, frPrices.cheapestEuroPriceForSort(FuelGrade.Diesel))
            assertTrue(availableFuelGrades(listOf(luPrices)).isEmpty())
            assertEquals(listOf(FuelGrade.Diesel), availableFuelGrades(listOf(luPrices, frPrices)))

            // Cross-border search with Cheapest enabled: real French price sorts ahead of LU legal max.
            val loadedLu = LoadedFuelCountry(luMeta, emptyList(), maxPrices = luPrices.station.prices)
            val loadedFr = LoadedFuelCountry(frMeta, listOf(frPrices.station))
            val crossLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea): List<String> = listOf("lu", "fr")

                    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = listOf("lu", "fr")

                    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer =
                        FuelCountriesAnswer(
                            buildMap {
                                if ("lu" in countries) put("lu", loadedLu)
                                if ("fr" in countries) put("fr", loadedFr)
                            },
                        )

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }
            val luStation =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 4101),
                    name = "Aral Luxembourg",
                    point = luxPoint,
                    key = "amenity",
                    value = "fuel",
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "addr:country" to "LU"),
                )
            val frStation =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 4102),
                    name = "TotalEnergies Thionville",
                    point = frPoint,
                    key = "amenity",
                    value = "fuel",
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "brand" to "TotalEnergies", "addr:country" to "FR"),
                )
            val dispatcher = StandardTestDispatcher(testScheduler)
            val crossArea =
                SearchArea(
                    centre = GeoPoint(49.48, 6.14),
                    zoom = 11.0,
                    halfDiagonalMeters = 20_000.0,
                    view = GeoBox(6.00, 49.30, 6.30, 49.65),
                )
            val crossController =
                SearchController(
                    search =
                        object : PlaceSearch {
                            override suspend fun photon(
                                query: String,
                                area: SearchArea,
                                within: GeoBox?,
                            ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Answered(emptyList(), "https://photon.example")

                            override suspend fun overpassCategory(
                                category: SearchCategory,
                                area: SearchArea,
                            ): SourceAnswer<List<OfflinePlace>> =
                                SourceAnswer.Answered(
                                    if (area.centre.lat < 49.55) listOf(luStation, frStation) else listOf(luStation),
                                    "https://overpass.example",
                                )

                            override suspend fun pinakes(
                                query: String,
                                area: SearchArea,
                                viewer: String?,
                                within: GeoBox?,
                                filters: SearchFilters,
                            ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.example")
                        },
                    recents = InMemoryRecentSearchStore(),
                    fuelPrices = crossLookup,
                    scope = this,
                    io = dispatcher,
                )
            crossController.searchKind(
                to.pubky.maps.search
                    .SearchGridKind("Petrol stations"),
                crossArea,
            )
            advanceUntilIdle()
            assertTrue(crossController.state.value.offersFuelFilter)
            crossController.toggleCheapestFuel()
            advanceUntilIdle()
            assertEquals(
                listOf("TotalEnergies Thionville", "Aral Luxembourg"),
                crossController.state.value.listed
                    .map { it.place.title },
            )

            // Moving via searchThisArea into LU-only clears preserved Cheapest / fuelGrade once settled.
            val luxArea = SearchArea(centre = luxPoint, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = GeoBox(6.10, 49.59, 6.16, 49.63))
            crossController.setFuelGrade(FuelGrade.Diesel)
            crossController.mapMovedByUser()
            crossController.searchThisArea(luxArea)
            advanceUntilIdle()
            assertFalse(crossController.state.value.offersFuelFilter)
            assertFalse(crossController.state.value.filters.cheapestFuel)
            assertNull(crossController.state.value.filters.fuelGrade)
            assertTrue(
                crossController.state.value.availableFuelGrades
                    .isEmpty(),
            )

            // LU-only search: offersFuelFilter stays false so the Cheapest chip is never shown.
            val luOnlyController =
                SearchController(
                    search =
                        object : PlaceSearch {
                            override suspend fun photon(
                                query: String,
                                area: SearchArea,
                                within: GeoBox?,
                            ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Answered(emptyList(), "https://photon.example")

                            override suspend fun overpassCategory(
                                category: SearchCategory,
                                area: SearchArea,
                            ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(listOf(luStation), "https://overpass.example")

                            override suspend fun pinakes(
                                query: String,
                                area: SearchArea,
                                viewer: String?,
                                within: GeoBox?,
                                filters: SearchFilters,
                            ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.example")
                        },
                    recents = InMemoryRecentSearchStore(),
                    fuelPrices = crossLookup,
                    scope = this,
                    io = dispatcher,
                )
            luOnlyController.searchKind(
                to.pubky.maps.search
                    .SearchGridKind("Petrol stations"),
                luxArea,
            )
            advanceUntilIdle()
            assertFalse(luOnlyController.state.value.offersFuelFilter)
            assertTrue(
                luOnlyController.state.value.availableFuelGrades
                    .isEmpty(),
            )
            luOnlyController.toggleCheapestFuel()
            assertFalse(luOnlyController.state.value.filters.cheapestFuel)

            // Along-route in LU-only also keeps Cheapest off even when preserved from an earlier FR search.
            val frAlongStation = frStation.copy(point = GeoPoint(49.3620, 6.1720))
            val alongPlaceSearch =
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
                    ) = SourceAnswer.Answered(
                        if (centre.lat < 49.5) listOf(frAlongStation) else listOf(luStation),
                        "https://overpass.example",
                    )
                }
            val frRoute =
                Route(
                    points = listOf(frPoint, GeoPoint(49.3700, 6.1800)),
                    meters = 1_500.0,
                    seconds = 120.0,
                    steps = emptyList(),
                )
            val frDirs =
                Directions(
                    placeUri = "osm:node/4102",
                    place = GeoPoint(49.3700, 6.1800),
                    mode = TravelMode.Car,
                    position = frPoint,
                    status = RouteStatus.Found(frRoute, "https://valhalla.example"),
                )
            val luxRoute =
                Route(
                    points = listOf(luxPoint, GeoPoint(49.6200, 6.1400)),
                    meters = 1_200.0,
                    seconds = 120.0,
                    steps = emptyList(),
                )
            val luxDirs =
                Directions(
                    placeUri = "osm:node/4101",
                    place = GeoPoint(49.6200, 6.1400),
                    mode = TravelMode.Car,
                    position = luxPoint,
                    status = RouteStatus.Found(luxRoute, "https://valhalla.example"),
                )
            val alongController =
                AlongRouteController(
                    sources = AlongRouteSearch(alongPlaceSearch, fuelPrices = crossLookup, io = dispatcher),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )
            alongController.pickTile(AlongRouteTile.Fuel, frDirs)
            advanceUntilIdle()
            alongController.toggleCheapestFuel()
            assertTrue(alongController.state.value.sortByCheapest)
            alongController.pickTile(AlongRouteTile.Fuel, luxDirs, preserveFuelFilter = true)
            advanceUntilIdle()
            assertTrue(
                alongController.state.value.availableFuelGrades
                    .isEmpty(),
            )
            assertFalse(alongController.state.value.sortByCheapest)
        }

    @Test
    fun parseFuelCountryBundleValidatesUnitsCurrencyAndDeduplicatesMaxPrices() {
        val raw =
            """
            {
              "country": "lu",
              "currency": "NOT_ISO",
              "fetchedAt": 1798568941,
              "stations": [
                {
                  "id": "st-1",
                  "lat": 49.6116,
                  "lon": 6.1319,
                  "brand": "Aral",
                  "prices": [
                    {"grade": "diesel", "price": 1.745, "unit": " l "},
                    {"grade": "cng", "price": 1.420, "unit": " KG "},
                    {"grade": "cng_m3", "price": 1.250, "unit": " M³ "},
                    {"grade": "petrol95", "price": 1.583, "unit": "gal\nline2\n${"x".repeat(200)}"},
                    {"grade": "lng", "price": 1.350, "unit": "bogus"}
                  ]
                }
              ],
              "maxPrices": [
                {"grade": "diesel", "price": 1.745, "unit": "bad\nunit"},
                {"grade": "diesel", "price": 1.999, "unit": "L"},
                {"grade": "petrol95", "price": 1.583, "unit": " l "},
                {"grade": "petrol95", "price": 1.650, "unit": "L"}
              ]
            }
            """.trimIndent()
        val parsed = parseFuelCountryBundle(raw, expectedCountry = "lu")
        val stationByGrade =
            parsed.stations
                .single()
                .prices
                .associateBy { it.grade }
        assertEquals("L", stationByGrade.getValue(FuelGrade.Diesel).unit)
        assertEquals("kg", stationByGrade.getValue(FuelGrade.Cng).unit)
        assertEquals("m³", stationByGrade.getValue(FuelGrade.CngM3).unit)
        assertEquals("L", stationByGrade.getValue(FuelGrade.Petrol95).unit)
        assertEquals("kg", stationByGrade.getValue(FuelGrade.Lng).unit)
        assertEquals("EUR", stationByGrade.getValue(FuelGrade.Diesel).currency)

        assertEquals(listOf(FuelGrade.Diesel, FuelGrade.Petrol95), parsed.maxPrices.map { it.grade })
        assertEquals(1.745, parsed.maxPrices[0].price)
        assertEquals("L", parsed.maxPrices[0].unit)
        assertEquals("L", parsed.maxPrices[1].unit)
        assertEquals("EUR", parsed.maxPrices[0].currency)
        assertEquals("€1.745", formatFuelPrice(1.745, unit = "bad\nunit", includeLiterUnit = false))
    }

    @Test
    fun formatsIskPricesEnforcesBoundsAndMatchesIcelandicQueries() {
        assertTrue("is" in SUPPORTED_FUEL_COUNTRIES)
        assertEquals("ISK", defaultCurrencyForCountry("is"))
        assertEquals("232.1 ISK", formatFuelPrice(232.1, "L", includeLiterUnit = false, currency = "ISK"))
        assertEquals("232.1 ISK/L", formatFuelPrice(232.1, "L", includeLiterUnit = true, currency = "ISK"))
        assertEquals("215.0 ISK", formatFuelPrice(215.0, "L", includeLiterUnit = false, currency = "ISK"))

        val raw =
            """
            {
              "country": "is",
              "currency": "ISK",
              "fetchedAt": 1798620122,
              "sourceUpdatedAt": 1798538414,
              "stations": [
                {
                  "id": "ao_000",
                  "lat": 65.69913,
                  "lon": -18.13523,
                  "brand": "Atlantsolía",
                  "name": "Baldursnes Akureyri",
                  "prices": [
                    {"grade": "petrol95", "price": 49.9, "at": 1798538414},
                    {"grade": "e10", "price": 50.0, "at": 1798538414},
                    {"grade": "diesel", "price": 300.9, "at": 1798538414}
                  ]
                },
                {
                  "id": "co_001",
                  "lat": 64.07545,
                  "lon": -21.91518,
                  "brand": "Costco Iceland",
                  "name": "Kauptún",
                  "prices": [
                    {"grade": "petrol95", "price": 215.0, "at": 1798538414},
                    {"grade": "e10", "price": 1000.0, "at": 1798538414},
                    {"grade": "diesel", "price": 1000.1, "at": 1798538414}
                  ]
                }
              ]
            }
            """.trimIndent()
        val parsed = parseFuelCountryBundle(raw, expectedCountry = "is")
        assertEquals(2, parsed.stations.size)
        assertEquals(listOf(FuelGrade.E10, FuelGrade.Diesel), parsed.stations[0].prices.map { it.grade })
        assertEquals(listOf(FuelGrade.Petrol95, FuelGrade.E10), parsed.stations[1].prices.map { it.grade })

        val iskEntry = parsed.stations[1].prices.first()
        assertEquals("ISK", iskEntry.currency)
        assertEquals(215.0 / 145.0, iskEntry.euroPriceForSort(), 1e-9)

        val available = listOf(FuelGrade.Diesel, FuelGrade.Petrol95)
        assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery("bensín", available))
        assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery("bensin", available))
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("dísel", available))
        // Icelandic category name "Bensínstöð" must not override the user's Diesel preference.
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("Bensínstöð", available, preferredFuel = "diesel"))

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
        val pins =
            searchFuelPins(
                results =
                    listOf(
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/1",
                                    name = "Atlantsolía",
                                    point = GeoPoint(65.699, -18.135),
                                    osm = OsmId(OsmType.Node, 1),
                                    source = PlaceSource.Map,
                                ),
                            kind = PlaceKind.Fuel,
                            inView = true,
                            fuelPrices = FuelStationPrices(parsed.stations[0], isMeta),
                        ),
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/2",
                                    name = "Costco",
                                    point = GeoPoint(64.075, -21.915),
                                    osm = OsmId(OsmType.Node, 2),
                                    source = PlaceSource.Map,
                                ),
                            kind = PlaceKind.Fuel,
                            inView = true,
                            fuelPrices = FuelStationPrices(parsed.stations[1], isMeta),
                        ),
                    ),
                preferredGrade = FuelGrade.E10,
                nowEpochSec = 1_798_620_200L,
            )
        assertEquals(listOf("50.0 ISK", "1000.0 ISK"), pins.map { it.label })
        assertEquals(listOf(true, false), pins.map { it.isCheapest })
    }

    @Test
    fun formatsAudPricesEnforcesBoundsAndMatchesWaQueriesAndBrands() {
        assertTrue("au" in SUPPORTED_FUEL_COUNTRIES)
        assertEquals("AUD", defaultCurrencyForCountry("au"))
        assertEquals("A$1.677", formatFuelPrice(1.677, "L", includeLiterUnit = false, currency = "AUD"))
        assertEquals("A$1.677/L", formatFuelPrice(1.677, "L", includeLiterUnit = true, currency = "AUD"))
        assertEquals("A$1.680", formatFuelPrice(1.68, "L", includeLiterUnit = false, currency = "AUD"))
        assertEquals("au" to "wa-111111111111", parseFuelStationUri("fuel:au:wa-111111111111"))

        val raw =
            """
            {
              "country": "au",
              "currency": "AUD",
              "fetchedAt": 1798664435,
              "sourceUpdatedAt": 1798664435,
              "stations": [
                {
                  "id": "wa-111111111111",
                  "lat": -31.955,
                  "lon": 115.860,
                  "brand": "Reddy Express",
                  "name": "Shell Reddy Express Example",
                  "address": "100 Example Hwy, Perth",
                  "prices": [
                    {"grade": "petrol95", "price": 0.499, "at": 1798664435},
                    {"grade": "petrol91", "price": 1.677, "at": 1798664435},
                    {"grade": "diesel", "price": 2.027, "at": 1798664435}
                  ]
                },
                {
                  "id": "wa-222222222222",
                  "lat": -31.925,
                  "lon": 115.952,
                  "brand": "EG Ampol",
                  "name": "Ampol Foodary Sample",
                  "address": "472 Sample Hwy, Ascot",
                  "prices": [
                    {"grade": "petrol91", "price": 1.799, "at": 1798664435},
                    {"grade": "diesel", "price": 2.135, "at": 1798664435},
                    {"grade": "petrol98", "price": 10.000, "at": 1798664435},
                    {"grade": "lpg", "price": 10.001, "at": 1798664435}
                  ]
                }
              ]
            }
            """.trimIndent()
        val parsed = parseFuelCountryBundle(raw, expectedCountry = "au")
        assertEquals(2, parsed.stations.size)
        assertEquals(listOf(FuelGrade.Petrol91, FuelGrade.Diesel), parsed.stations[0].prices.map { it.grade })
        assertEquals(listOf(FuelGrade.Petrol91, FuelGrade.Diesel, FuelGrade.Petrol98), parsed.stations[1].prices.map { it.grade })
        val audEntry = parsed.stations[0].prices.last()
        assertEquals("AUD", audEntry.currency)
        assertEquals(2.027 / 1.67, audEntry.euroPriceForSort(), 1e-9)

        val available = listOf(FuelGrade.Diesel, FuelGrade.Petrol91, FuelGrade.Petrol98)
        assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("ulp", available))
        assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("petrol 91", available))
        assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("petrol", available))
        assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("Petrol station", available, preferredFuel = "fuel:octane_91"))
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("Petrol station", available, preferredFuel = "diesel"))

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
        assertEquals(
            "Diesel A$2.027 · Petrol 91 A$1.677",
            fuelSummaryText(FuelStationPrices(parsed.stations[0], auMeta), null, 1_798_664_500L),
        )
        val pins =
            searchFuelPins(
                results =
                    listOf(
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/1",
                                    name = "Shell",
                                    point = GeoPoint(-31.955, 115.860),
                                    osm = OsmId(OsmType.Node, 1),
                                    source = PlaceSource.Map,
                                ),
                            kind = PlaceKind.Fuel,
                            inView = true,
                            fuelPrices = FuelStationPrices(parsed.stations[0], auMeta),
                        ),
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/2",
                                    name = "Ampol",
                                    point = GeoPoint(-31.925, 115.952),
                                    osm = OsmId(OsmType.Node, 2),
                                    source = PlaceSource.Map,
                                ),
                            kind = PlaceKind.Fuel,
                            inView = true,
                            fuelPrices = FuelStationPrices(parsed.stations[1], auMeta),
                        ),
                    ),
                preferredGrade = FuelGrade.Petrol91,
                nowEpochSec = 1_798_664_500L,
            )
        assertEquals(listOf("A$1.677", "A$1.799"), pins.map { it.label })
        assertEquals(listOf(true, false), pins.map { it.isCheapest })

        val shellMatched =
            matchSingleFuelStation(
                point = GeoPoint(-31.9551, 115.8601),
                name = "Shell Express",
                brand = "Shell",
                operator = "Viva Energy",
                loaded = LoadedFuelCountry(auMeta, parsed.stations),
            )
        assertEquals("wa-111111111111", shellMatched?.station?.id)
        // Common European/personal words stay out of free-text name scanning unless explicitly tagged.
        assertEquals(emptySet(), knownFuelBrandsFromName("Distributore Solo Self Ugo"))
        assertEquals("solo", normalizeFuelBrand("Solo"))
        assertEquals("ugo", normalizeFuelBrand("UGO"))
    }

    @Test
    fun aFuelWatchDayIsOldAtSixTheNextMorningInPerth() {
        // FuelWatch day 2026-12-30 holds from 06:00 that day to 06:00 on 2026-12-31 Perth (UTC+8).
        val dayStart = 1_798_581_600L // 2026-12-30T06:00+08:00
        val nextDayStart = dayStart + 24 * 3600L
        val meta =
            FuelCountryMeta(
                country = "au",
                sourceName = "FuelWatch",
                sourceUrl = "https://www.fuelwatch.wa.gov.au/",
                currency = "AUD",
                rhythmHours = 24,
                priceRhythmHours = 24,
                fetchedAt = dayStart + 17 * 60,
                sourceUpdatedAt = dayStart,
                file = "au.json.gz",
            )
        val price = FuelPriceEntry(FuelGrade.Petrol91, 1.677, updatedAtEpochSec = dayStart, currency = "AUD")
        assertFalse(price.isOld(meta, nextDayStart - 60), "05:59 the next morning")
        assertTrue(price.isOld(meta, nextDayStart + 60), "06:01 the next morning")
        val station = FuelStation(id = "wa-1", country = "au", lat = -31.95, lon = 115.86, prices = listOf(price))
        assertFalse(FuelStationPrices(station, meta).isFeedOld(nextDayStart - 60))
        assertTrue(FuelStationPrices(station, meta).isFeedOld(nextDayStart + 60))
    }

    @Test
    fun ninetyOneInAnAddressOrRoadNumberIsNoPetrolGrade() {
        val france = listOf(FuelGrade.Diesel, FuelGrade.E10, FuelGrade.Petrol95, FuelGrade.Petrol98)
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("station essence 91000 Évry", france))
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("Total N91", france))
        assertEquals(FuelGrade.E10, preferredFuelGradeForQuery("carburant 91 Essonne", france, preferredFuel = "e10"))
        // A typed Petrol 91 where nobody sells it goes on to petrol.
        assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery("petrol 91", france))
        val switzerland = listOf(FuelGrade.Diesel, FuelGrade.Petrol95, FuelGrade.Petrol98)
        assertEquals(
            FuelGrade.Petrol95,
            preferredFuelGradeForQuery("Tankstelle Bahnhofstrasse 91", switzerland, preferredFuel = "octane_95"),
        )
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("Tankstelle 8091 Zürich", switzerland))
        // ULP where nobody sells Petrol 91 still asks for petrol, not Diesel.
        assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery("ulp", switzerland))
        assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery("ulp91", switzerland, preferredFuel = "diesel"))
        val wa = listOf(FuelGrade.Diesel, FuelGrade.Petrol91, FuelGrade.Petrol95)
        for (query in listOf("ULP", "ULP91", "unleaded 91", "Octane 91", "RON91", "petrol 91 Perth")) {
            assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery(query, wa), query)
        }
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("station 91 Albany Hwy", wa))
    }

    @Test
    fun unleadedWithoutAGradePicksTheRegularPetrolOfThePlace() {
        val wa = listOf(FuelGrade.Diesel, FuelGrade.Petrol91, FuelGrade.Petrol95, FuelGrade.Petrol98)
        for (query in listOf("unleaded", "Unleaded near me", "ULP", "ulp Perth", "petrol", "Caltex unleaded")) {
            assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery(query, wa, preferredFuel = "diesel"), query)
        }
        // Premium unleaded is 95 in Australia; a number still wins.
        for (query in listOf("PULP", "premium unleaded", "unleaded premium", "premium ULP", "ULP premium", "pulp 95", "ULP 95", "95 ULP")) {
            assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery(query, wa), query)
        }
        for (query in listOf("pulp 98", "98 PULP", "unleaded 98", "ULP 98", "98 ulp")) {
            assertEquals(FuelGrade.Petrol98, preferredFuelGradeForQuery(query, wa), query)
        }
        // A petrol car's own grade wins over the regular one where it is sold.
        assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery("unleaded", wa, preferredFuel = "octane_95"))
        assertEquals(FuelGrade.Petrol98, preferredFuelGradeForQuery("petrol", wa, preferredFuel = "octane_98"))
        assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("unleaded", wa, preferredFuel = "e10"))
        // ULP is the name of Petrol 91 where it is sold: it wins over the car's own grade there, and elsewhere reads as
        // unleaded.
        for (car in listOf("octane_95", "octane_98", "e10")) {
            assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("ULP", wa + FuelGrade.E10, preferredFuel = car), car)
            assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("ulp Perth", wa + FuelGrade.E10, preferredFuel = car), car)
        }
        val switzerland = listOf(FuelGrade.Diesel, FuelGrade.Petrol95, FuelGrade.Petrol98)
        assertEquals(FuelGrade.Petrol98, preferredFuelGradeForQuery("ULP", switzerland, preferredFuel = "octane_98"))

        val mx = listOf(FuelGrade.Diesel, FuelGrade.Petrol87, FuelGrade.Petrol91)
        for (query in listOf("unleaded", "gasolina sin plomo", "sin plomo")) {
            assertEquals(FuelGrade.Petrol87, preferredFuelGradeForQuery(query, mx, preferredFuel = "diesel"), query)
        }
        assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("sin plomo", mx, preferredFuel = "octane_91"))
        // In Mexico premium is Petrol 91, also beside unleaded.
        assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("premium unleaded", mx))

        val france = listOf(FuelGrade.Diesel, FuelGrade.E10, FuelGrade.Petrol95, FuelGrade.Petrol98)
        for (
        query in listOf(
            "unleaded",
            "sans plomb",
            "Sans-plomb Lyon",
            "bleifrei",
            "senza piombo",
            "sem chumbo",
            "blyfri",
            "prix essence Lyon",
        )
        ) {
            assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery(query, france, preferredFuel = "diesel"), query)
        }
        assertEquals(FuelGrade.E10, preferredFuelGradeForQuery("sans plomb", france, preferredFuel = "e10"))
        assertEquals(FuelGrade.Petrol98, preferredFuelGradeForQuery("bleifrei", france, preferredFuel = "octane_98"))
        // The station itself is no word for petrol: the vehicle's fuel stays.
        for (query in listOf("station essence", "station-essence Total", "stations essence", "station d'essence", "pompe à essence")) {
            assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery(query, france, preferredFuel = "diesel"), query)
        }
        val slovenia = listOf(FuelGrade.Diesel, FuelGrade.Petrol95)
        assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery("bencin", slovenia, preferredFuel = "diesel"))
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("bencinski servis", slovenia, preferredFuel = "diesel"))
        val e10Only = listOf(FuelGrade.Diesel, FuelGrade.E10)
        assertEquals(FuelGrade.E10, preferredFuelGradeForQuery("unleaded", e10Only, preferredFuel = "diesel"))
        // A diesel or LPG word still wins, and where no petrol is sold nothing is picked rather than Diesel.
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("unleaded or diesel", france))
        assertEquals(FuelGrade.Lpg, preferredFuelGradeForQuery("unleaded lpg", france + FuelGrade.Lpg))
        assertNull(preferredFuelGradeForQuery("unleaded", listOf(FuelGrade.Diesel, FuelGrade.Lpg)))
        // Words that only contain the letters are no unleaded word.
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("Gulpener", france))
    }

    @Test
    fun fuelWordsReadSpacesLettersAndDigitsAsAndroidDoes() {
        // The JVM's `\s`, `\b` and `\d` know only ASCII, Android's every script: these are read as on the phone.
        val france = listOf(FuelGrade.Diesel, FuelGrade.E10, FuelGrade.Petrol95, FuelGrade.Petrol98)
        // A no-break space (from a keyboard or a paste) is a space.
        assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery("sans\u00A0plomb", france, preferredFuel = "diesel"))
        assertEquals(FuelGrade.Petrol98, preferredFuelGradeForQuery("super\u00A098", france, preferredFuel = "diesel"))
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("station\u00A0essence", france, preferredFuel = "diesel"))
        val uk = listOf(FuelGrade.Diesel, FuelGrade.E10, FuelGrade.Petrol95)
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("petrol\u00A0station", uk, preferredFuel = "diesel"))
        // A letter beyond ASCII goes on with the word: `plombé` is no `plomb`.
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("sans plombé", france, preferredFuel = "diesel"))
        // A digit of another script is a number: `ULP ٩٨` is no Petrol 91 ULP, so the car's grade stays.
        val wa = listOf(FuelGrade.Diesel, FuelGrade.Petrol91, FuelGrade.Petrol95, FuelGrade.Petrol98)
        assertEquals(FuelGrade.Petrol98, preferredFuelGradeForQuery("ULP \u0669\u0668", wa, preferredFuel = "octane_98"))
    }

    @Test
    fun ninetyFiveOrNinetyEightInAPostcodeOrRoadNumberIsNoPetrolGrade() {
        val france = listOf(FuelGrade.Diesel, FuelGrade.E10, FuelGrade.Petrol95, FuelGrade.Petrol98)
        for (query in listOf("station 98000 Monaco", "Tankstelle A95", "station essence 95100 Argenteuil", "Shell Route 98")) {
            assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery(query, france), query)
        }
        assertEquals(FuelGrade.E10, preferredFuelGradeForQuery("station 98000 Monaco", france, preferredFuel = "e10"))
        // A road number beside a fuel word is still no grade.
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("Shell petrol station I-95", france))
        for (
        query in listOf(
            "super 98",
            "SP98",
            "SP-98",
            "sans plomb 98",
            "sans-plomb 98",
            "essence 98",
            "98 octane",
            "98 oktan",
            "RON 98",
            "Super 98 Monaco",
            "98 E5",
            "e5 98",
            "super plus 98",
            "premium 98",
            "petrol 98",
            "sin plomo 98",
            "sem chumbo 98",
            "gasolina 98",
            "bensín 98",
            "benzina 98",
            "98 unleaded",
            "98 super",
            "98 super plus",
            "98 benzin",
        )
        ) {
            assertEquals(FuelGrade.Petrol98, preferredFuelGradeForQuery(query, france), query)
        }
        for (
        query in listOf(
            "super 95",
            "Super-95",
            "SP95",
            "sp 95",
            "Euro 95",
            "eurosuper 95",
            "bleifrei 95",
            "95 octane",
            "95-octane",
            "95 oktan",
            "e5",
            "sp95-e5",
            "95 E5",
            "unleaded 95",
            "sin plomo 95",
            "sem chumbo 95",
            "senza piombo 95",
            "benzina 95",
            "benzin 95",
            "bencin 95",
            "bensin 95",
            "blyfri 95",
            "gasolina 95",
            "95 unleaded",
            "95 gas",
            "95 petrol",
            "95 benzin",
            "95 sin plomo",
            "95 sans plomb",
            "95 bleifrei",
        )
        ) {
            assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery(query, france), query)
        }
        // E10 stays before Petrol 95 when both are named.
        assertEquals(FuelGrade.E10, preferredFuelGradeForQuery("SP95-E10", france))
        // E5 as part of another word or number is no grade either.
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("station e50 Bonn", france))
        // After the number, SP, Euro, premium and gas before another word are a state, a price, a shop or a street,
        // and a road number glued to a letter stays a road.
        for (query in listOf("Posto Rua Augusta 95 SP", "98 euro", "95 Premium Outlets", "95 Gas Street")) {
            assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery(query, france), query)
        }
        val us = listOf(FuelGrade.Diesel, FuelGrade.Petrol87, FuelGrade.Petrol91)
        assertEquals(FuelGrade.Petrol87, preferredFuelGradeForQuery("gas station I-95", us, preferredFuel = "octane_87"))
        // Unleaded beside the road asks for the regular petrol, not a grade 95 nobody there sells.
        assertEquals(FuelGrade.Petrol87, preferredFuelGradeForQuery("Shell I-95 unleaded", us, preferredFuel = "diesel"))
        for (query in listOf("i 95 gas", "exit 98 gas")) {
            assertEquals(FuelGrade.Petrol87, preferredFuelGradeForQuery(query, us, preferredFuel = "octane_87"), query)
        }
    }

    @Test
    fun aLoneNinetyFiveOrNinetyEightBesidePetrolStationOrNearMeWordsIsAGrade() =
        runTest {
            registerTestSearchAssets()
            CategoryPresets.ensureLoaded(Dispatchers.Default)
            val france = listOf(FuelGrade.Diesel, FuelGrade.E10, FuelGrade.Petrol95, FuelGrade.Petrol98)
            for (
            query in listOf(
                "95 near me",
                "95",
                "fuel 95",
                "95 fuel",
                "gas 95",
                "Tankstelle 95",
                "gasolinera 95",
                "nafta 95",
                "petrol station 95",
                "95 gas station nearby",
                "station-service 95",
                "95, near me",
                "Tankstelle 95?",
            )
            ) {
                assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery(query, france), query)
            }
            for (query in listOf("98 near me", "fuel 98", "Tankstelle 98", "98 petrol stations")) {
                assertEquals(FuelGrade.Petrol98, preferredFuelGradeForQuery(query, france), query)
            }
            // A number glued to letters or digits, or beside any other word, is still a road, postcode or address.
            for (
            query in listOf(
                "station 98000 Monaco",
                "Tankstelle A95",
                "petrol station I-95",
                "I-95 near me",
                "Shell Route 98",
                "fuel Route 95",
                "Tankstelle Hauptstrasse 95",
                "gas station 950",
                "ME 95",
            )
            ) {
                assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery(query, france), query)
            }
        }

    @Test
    fun alongRouteShowsPetrol91BeforeLpgWhenThePreferredGradeIsMissing() {
        val meta =
            FuelCountryMeta(
                country = "au",
                sourceName = "FuelWatch",
                sourceUrl = "https://www.fuelwatch.wa.gov.au/",
                currency = "AUD",
                rhythmHours = 24,
                priceRhythmHours = 24,
                fetchedAt = 1_798_668_000L,
                sourceUpdatedAt = 1_798_668_000L,
                file = "au.json.gz",
            )
        val station =
            FuelStation(
                id = "wa-1",
                country = "au",
                lat = -31.95,
                lon = 115.86,
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Lpg, 1.099, currency = "AUD"),
                        FuelPriceEntry(FuelGrade.Petrol91, 1.677, currency = "AUD"),
                    ),
            )
        val place =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place =
                            PlaceRef(
                                uri = "osm:node/1",
                                name = "Ampol",
                                point = GeoPoint(-31.95, 115.86),
                                osm = OsmId(OsmType.Node, 1),
                                source = PlaceSource.Map,
                            ),
                        kind = PlaceKind.Fuel,
                    ),
                detourMeters = 100.0,
                alongMeters = 1_000.0,
                fuelPrices = FuelStationPrices(station, meta),
            )
        assertEquals(FuelGrade.Petrol91, alongRouteFuelEntry(place, FuelGrade.Diesel)?.grade)
        assertEquals(FuelGrade.Petrol91, alongRouteFuelEntry(place, null)?.grade)
    }

    @Test
    fun wordsThatAreBrandsOnlyInAustraliaNeedTheWholeTag() {
        for (name in listOf("Mobil Tankstelle Graz", "Gull Ísafjörður", "Atlas Tankstelle", "Liberty Garage", "Vibe Station")) {
            assertEquals(emptySet(), knownFuelBrandsFromName(name), name)
        }
        assertEquals(setOf("liberty"), knownFuelBrandsFromName("Liberty Oil Kalgoorlie"))
        for (brand in listOf("Mobil", "Gull", "Atlas", "Liberty", "Vibe")) {
            assertEquals(brand.lowercase(), normalizeFuelBrand(brand), brand)
        }
    }

    @Test
    fun formatsMxnPricesEnforcesBoundsAndMatchesMexicanQueriesAndBrands() {
        assertTrue("mx" in SUPPORTED_FUEL_COUNTRIES)
        assertEquals("MXN", defaultCurrencyForCountry("mx"))
        assertEquals("MX$23.99", formatFuelPrice(23.99, "L", includeLiterUnit = false, currency = "MXN"))
        assertEquals("MX$23.99/L", formatFuelPrice(23.99, "L", includeLiterUnit = true, currency = "MXN"))
        assertEquals("MX$24.00", formatFuelPrice(24.0, "L", includeLiterUnit = false, currency = "MXN"))
        assertEquals("mx" to "cre-2039", parseFuelStationUri("fuel:mx:cre-2039"))

        val raw =
            """
            {
              "country": "mx",
              "currency": "MXN",
              "fetchedAt": 1798682404,
              "sourceUpdatedAt": 1798682404,
              "stations": [
                {
                  "id": "cre-2039",
                  "lat": 19.38992,
                  "lon": -99.17508,
                  "name": "INN NUEVA YORK S.A. DE C.V.",
                  "prices": [
                    {"grade": "petrol87", "price": 9.99, "at": 1798682404},
                    {"grade": "petrol87", "price": 23.99, "at": 1798682404},
                    {"grade": "petrol91", "price": 26.49, "at": 1798682404},
                    {"grade": "diesel", "price": 25.89, "at": 1798682404}
                  ]
                },
                {
                  "id": "cre-2040",
                  "lat": 25.67123,
                  "lon": -100.3104,
                  "name": "PETROMAX S.A. DE C.V.",
                  "prices": [
                    {"grade": "petrol87", "price": 24.49, "at": 1798682404},
                    {"grade": "petrol91", "price": 100.00, "at": 1798682404},
                    {"grade": "diesel", "price": 100.01, "at": 1798682404}
                  ]
                }
              ]
            }
            """.trimIndent()
        val parsed = parseFuelCountryBundle(raw, expectedCountry = "mx")
        assertEquals(2, parsed.stations.size)
        assertEquals(
            listOf(FuelGrade.Petrol87, FuelGrade.Petrol91, FuelGrade.Diesel),
            parsed.stations[0].prices.map { it.grade },
        )
        assertEquals(
            listOf(FuelGrade.Petrol87, FuelGrade.Petrol91),
            parsed.stations[1].prices.map { it.grade },
        )
        val mxnEntry = parsed.stations[0].prices.first()
        assertEquals("MXN", mxnEntry.currency)
        assertEquals(23.99 / 21.0, mxnEntry.euroPriceForSort(), 1e-9)

        val mx = listOf(FuelGrade.Diesel, FuelGrade.Petrol87, FuelGrade.Petrol91)
        assertEquals(FuelGrade.Petrol87, preferredFuelGradeForQuery("magna", mx))
        assertEquals(FuelGrade.Petrol87, preferredFuelGradeForQuery("regular", mx))
        assertEquals(FuelGrade.Petrol87, preferredFuelGradeForQuery("octane 87", mx))
        assertEquals(FuelGrade.Petrol87, preferredFuelGradeForQuery("gasolina", mx))
        assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("premium", mx))
        assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("gasolina premium", mx))
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("diésel", mx))
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("gasoleo premium", mx))
        assertEquals(FuelGrade.Petrol87, preferredFuelGradeForQuery("Petrol station", mx, preferredFuel = "fuel:octane_87"))
        assertEquals(FuelGrade.Petrol91, preferredFuelGradeForQuery("Petrol station", mx, preferredFuel = "fuel:octane_92"))
        // Bare 87 in an address/road name never picks Petrol 87, and explicit 95/e5 stays null when absent.
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("station 87 Reforma", mx))
        assertNull(preferredFuelGradeForQuery("petrol 95", mx))
        assertNull(preferredFuelGradeForQuery("e5", mx))
        val wa = listOf(FuelGrade.Diesel, FuelGrade.Petrol91, FuelGrade.Petrol95)
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("premium", wa))
        assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("magna", wa))

        // SearchRanking boosts a Mexican station tagged fuel:octane_91=no + fuel:octane_92=yes when My vehicle is Petrol 91.
        val cdmx = GeoPoint(19.39, -99.17)
        val octane92Station =
            OfflinePlace(
                osm = OsmId(OsmType.Node, 8101),
                name = "Pemex Premium",
                point = GeoPoint(19.392, -99.17),
                category = "Petrol station",
                key = "amenity",
                value = "fuel",
                facts = mapOf("amenity" to "fuel", "fuel:octane_91" to "no", "fuel:octane_92" to "yes"),
            )
        val dieselOnlyCloser =
            OfflinePlace(
                osm = OsmId(OsmType.Node, 8102),
                name = "Pemex Diesel",
                point = GeoPoint(19.3905, -99.17),
                category = "Petrol station",
                key = "amenity",
                value = "fuel",
                facts = mapOf("amenity" to "fuel", "fuel:diesel" to "yes"),
            )
        val rankedByOctane91 =
            SearchRanking.rank(
                query = "fuel",
                area = SearchArea(centre = cdmx, zoom = 14.0, halfDiagonalMeters = 2_000.0),
                photon = emptyList(),
                pinakes = emptyList(),
                overpass = listOf(dieselOnlyCloser, octane92Station),
                scope = SearchScope.ThisArea,
                filters = SearchFilters(),
                category = SearchCategory(tags = listOf(OsmTag("amenity", "fuel")), kind = PlaceKind.Fuel),
                preferredFuel = "fuel:octane_91",
            )
        assertEquals("Pemex Premium", rankedByOctane91.first().place.name)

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
        assertEquals(
            "Diesel MX$25.89 · Petrol 91 MX$26.49",
            fuelSummaryText(FuelStationPrices(parsed.stations[0], mxMeta), null, 1_798_682_500L),
        )
        assertEquals(
            "Petrol 87 MX$23.99 · Diesel MX$25.89",
            fuelSummaryText(FuelStationPrices(parsed.stations[0], mxMeta), FuelGrade.Petrol87, 1_798_682_500L),
        )
        val pins =
            searchFuelPins(
                results =
                    listOf(
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/1",
                                    name = "Pemex",
                                    point = GeoPoint(19.38992, -99.17508),
                                    osm = OsmId(OsmType.Node, 1),
                                    source = PlaceSource.Map,
                                ),
                            kind = PlaceKind.Fuel,
                            inView = true,
                            fuelPrices = FuelStationPrices(parsed.stations[0], mxMeta),
                        ),
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/2",
                                    name = "Petro Seven",
                                    point = GeoPoint(25.67123, -100.3104),
                                    osm = OsmId(OsmType.Node, 2),
                                    source = PlaceSource.Map,
                                ),
                            kind = PlaceKind.Fuel,
                            inView = true,
                            fuelPrices = FuelStationPrices(parsed.stations[1], mxMeta),
                        ),
                    ),
                preferredGrade = FuelGrade.Petrol87,
                nowEpochSec = 1_798_682_500L,
            )
        assertEquals(listOf("MX$23.99", "MX$24.49"), pins.map { it.label })
        assertEquals(listOf(true, false), pins.map { it.isCheapest })

        // Unbranded CRE permittee name matches OSM Pemex within 100 m; Petromax matches Petro Seven up to 150 m.
        val loaded = LoadedFuelCountry(mxMeta, parsed.stations)
        assertEquals(
            "cre-2039",
            matchSingleFuelStation(
                point = GeoPoint(19.3900, -99.1751),
                name = "Pemex",
                brand = "Pemex",
                operator = "PEMEX",
                loaded = loaded,
            )?.station?.id,
        )
        assertEquals(
            "cre-2040",
            matchSingleFuelStation(
                point = GeoPoint(25.6723, -100.3104),
                name = "Petro Seven",
                brand = "Petro Seven",
                operator = null,
                loaded = loaded,
            )?.station?.id,
        )
        assertEquals(emptySet(), knownFuelBrandsFromName("Arco de la Independencia"))
        assertEquals("oxxo gas", normalizeFuelBrand("Oxxo"))
        assertEquals("gulf", normalizeFuelBrand("Gulf"))
        assertEquals("arco", normalizeFuelBrand("Arco"))
    }

    @Test
    fun taiwanCpcListPricesParseTwdPetrol92SearchAlongRouteAndSortParity() =
        runTest {
            registerTestSearchAssets()
            to.pubky.maps.search.CountryLanguages
                .clearLoadedForTest()
            val dispatcher = StandardTestDispatcher(testScheduler)
            to.pubky.maps.search.CountryLanguages
                .ensureLoaded(dispatcher)
            assertTrue("tw" in SUPPORTED_FUEL_COUNTRIES)
            assertTrue("tw" in COUNTRY_WIDE_ONLY_FUEL_COUNTRIES)
            assertFalse("tw" in COUNTRY_MAX_ONLY_FUEL_COUNTRIES)
            assertEquals("TWD", defaultCurrencyForCountry("tw"))
            assertEquals("NT$32.70", formatFuelPrice(32.7, "L", includeLiterUnit = false, currency = "TWD"))
            assertEquals("NT$32.70/L", formatFuelPrice(32.7, "L", includeLiterUnit = true, currency = "TWD"))

            val now = 1_798_934_400L // 2027-01-03 00:00:00 UTC
            val effectiveAt = 1_798_387_200L // 2026-12-28 00:00:00+08:00
            val raw =
                """
                {
                  "country": "tw",
                  "currency": "TWD",
                  "fetchedAt": $now,
                  "sourceUpdatedAt": $now,
                  "stations": [],
                  "listPrices": [
                    {"grade": "diesel", "price": 29.9, "at": $effectiveAt},
                    {"grade": "petrol92", "price": 31.2, "at": $effectiveAt},
                    {"grade": "petrol95", "price": 32.7, "at": $effectiveAt},
                    {"grade": "petrol98", "price": 34.7, "at": $effectiveAt},
                    {"grade": "cng", "price": 9.9, "at": $effectiveAt},
                    {"grade": "lng", "price": 100.1, "at": $effectiveAt}
                  ]
                }
                """.trimIndent()
            val parsed = parseFuelCountryBundle(raw, expectedCountry = "tw")
            assertTrue(parsed.stations.isEmpty())
            assertTrue(parsed.maxPrices.isEmpty())
            assertEquals(
                listOf(FuelGrade.Diesel, FuelGrade.Petrol92, FuelGrade.Petrol95, FuelGrade.Petrol98),
                parsed.listPrices.map { it.grade },
            )
            val twdEntry = parsed.listPrices[1]
            assertEquals("TWD", twdEntry.currency)
            assertEquals(31.2 / 34.0, twdEntry.euroPriceForSort(), 1e-9)

            val twMeta =
                FuelCountryMeta(
                    country = "tw",
                    sourceName = "CPC Corporation, Taiwan",
                    sourceUrl = "https://www.cpc.com.tw/",
                    currency = "TWD",
                    rhythmHours = 24,
                    priceRhythmHours = 192,
                    fetchedAt = now,
                    sourceUpdatedAt = now,
                    stationCount = 0,
                    file = "tw-f542f151.json.gz",
                )
            val loadedTw =
                LoadedFuelCountry(
                    meta = twMeta,
                    stations = parsed.stations,
                    grid = FuelStationGrid.build(parsed.stations),
                    listPrices = parsed.listPrices,
                )
            assertTrue(loadedTw.hasCountryWidePrices)
            val taipeiPoint = GeoPoint(25.0330, 121.5654)
            val listPrices =
                countryWidePricesForStation(
                    loadedTw,
                    taipeiPoint,
                    name = "CPC Taipei",
                    facts = mapOf("amenity" to "fuel"),
                )!!
            assertFalse(listPrices.isCountryMax)
            assertTrue(listPrices.isCountryList)
            assertTrue(listPrices.isCountryWide)
            assertFalse(listPrices.isLatestTimestampOld(now))
            assertTrue(listPrices.isLatestTimestampOld(effectiveAt + 193 * 3600L))
            assertNull(listPrices.freshPriceFor(FuelGrade.Petrol95, now))
            assertEquals(Double.POSITIVE_INFINITY, listPrices.cheapestEuroPriceForSort(FuelGrade.Petrol95))
            assertTrue(availableFuelGrades(listOf(listPrices)).isEmpty())
            assertEquals(
                "CPC list: Petrol 92 NT$31.20 · Diesel NT$29.90",
                fuelSummaryText(listPrices, FuelGrade.Petrol92, now),
            )

            // Only stations matching the country's list company (CPC in Taiwan) receive listPrices.
            assertNotNull(
                countryWidePricesForStation(
                    loadedTw,
                    taipeiPoint,
                    name = "Petrol station",
                    brand = "台灣中油",
                    facts = mapOf("amenity" to "fuel"),
                ),
            )
            assertNotNull(
                countryWidePricesForStation(
                    loadedTw,
                    taipeiPoint,
                    name = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "operator" to "台灣中油股份有限公司"),
                ),
            )
            assertNotNull(
                countryWidePricesForStation(
                    loadedTw,
                    taipeiPoint,
                    name = "臺灣中油信義站",
                    facts = mapOf("amenity" to "fuel"),
                ),
            )
            assertNull(
                countryWidePricesForStation(
                    loadedTw,
                    taipeiPoint,
                    name = "Formosa Xinyi",
                    brand = "Formosa",
                    facts = mapOf("amenity" to "fuel", "operator" to "台亞石油"),
                ),
            )
            assertNull(
                countryWidePricesForStation(
                    loadedTw,
                    taipeiPoint,
                    name = "Costco Gas",
                    brand = "Costco",
                    facts = mapOf("amenity" to "fuel"),
                ),
            )
            assertNull(
                countryWidePricesForStation(
                    loadedTw,
                    taipeiPoint,
                    name = "加油站",
                    facts = mapOf("amenity" to "fuel"),
                ),
            )
            assertNull(
                countryWidePricesForStation(
                    loadedTw,
                    taipeiPoint,
                    name = "ACPC Station",
                    facts = mapOf("amenity" to "fuel"),
                ),
            )

            // Explicit fuel:* tags filter listPrices and exclude negative tags.
            val filtered =
                countryWidePricesForStation(
                    loadedTw,
                    taipeiPoint,
                    brand = "CPC",
                    facts = mapOf("amenity" to "fuel", "fuel:diesel" to "no", "fuel:octane_92" to "yes", "fuel:octane_95" to "yes"),
                )!!
            assertEquals(listOf(FuelGrade.Petrol92, FuelGrade.Petrol95), filtered.station.prices.map { it.grade })

            // Query & vehicle fuel matching in Taiwan (Petrol 92 + Traditional Chinese terms + Petrol 91 cross-fallback).
            val twAvailable = listOf(FuelGrade.Diesel, FuelGrade.Petrol92, FuelGrade.Petrol95, FuelGrade.Petrol98)
            assertEquals(FuelGrade.Petrol92, preferredFuelGradeForQuery("petrol 92", twAvailable))
            assertEquals(FuelGrade.Petrol92, preferredFuelGradeForQuery("ulp92", twAvailable))
            assertEquals(FuelGrade.Petrol92, preferredFuelGradeForQuery("ulp-92", twAvailable))
            assertEquals(FuelGrade.Petrol92, preferredFuelGradeForQuery("92無鉛汽油", twAvailable))
            assertEquals(FuelGrade.Petrol92, preferredFuelGradeForQuery("無鉛", twAvailable))
            assertEquals(FuelGrade.Petrol92, preferredFuelGradeForQuery("92 near me", twAvailable))
            assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery("95無鉛", twAvailable))
            assertEquals(FuelGrade.Petrol98, preferredFuelGradeForQuery("98無鉛汽油", twAvailable))
            assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("柴油", twAvailable))
            assertEquals(FuelGrade.Petrol92, preferredFuelGradeForQuery("Petrol station", twAvailable, preferredFuel = "fuel:octane_92"))
            assertEquals(FuelGrade.Petrol92, preferredFuelGradeForQuery("Petrol station", twAvailable, preferredFuel = "fuel:octane_91"))
            // Bare 92 or digits attached before 92/95/98無鉛 never select those grades (fallback to unleaded/vehicle).
            assertEquals(FuelGrade.Diesel, preferredFuelGradeForQuery("Route 92 Taipei", twAvailable))
            assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery("192無鉛", twAvailable, preferredFuel = "fuel:octane_95"))
            assertEquals(FuelGrade.Petrol92, preferredFuelGradeForQuery("195無鉛", twAvailable))
            assertEquals(FuelGrade.Petrol92, preferredFuelGradeForQuery("198無鉛", twAvailable))
            assertEquals(FuelGrade.Petrol95, preferredFuelGradeForQuery("ulp-92", listOf(FuelGrade.Diesel, FuelGrade.Petrol95)))

            // SearchRanking boosts fuel:octane_92=yes for Petrol 91 vehicle and fuel:octane_91=yes for Petrol 92 vehicle.
            val twArea = SearchArea(centre = taipeiPoint, zoom = 14.0, halfDiagonalMeters = 2_000.0)
            val station92 =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 9101),
                    name = "CPC 92",
                    point = GeoPoint(25.035, 121.5654),
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel", "fuel:octane_92" to "yes"),
                )
            val station91 =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 9102),
                    name = "Station 91",
                    point = GeoPoint(25.0355, 121.5654),
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel", "fuel:octane_91" to "yes"),
                )
            val dieselCloser =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 9103),
                    name = "CPC Diesel",
                    point = GeoPoint(25.0332, 121.5654),
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel", "fuel:diesel" to "yes"),
                )
            val fuelCat = SearchCategory(tags = listOf(OsmTag("amenity", "fuel")), kind = PlaceKind.Fuel)
            val ranked91Pref =
                SearchRanking.rank(
                    query = "fuel",
                    area = twArea,
                    photon = emptyList(),
                    pinakes = emptyList(),
                    overpass = listOf(dieselCloser, station92),
                    category = fuelCat,
                    preferredFuel = "fuel:octane_91",
                )
            assertEquals(station92.osm, ranked91Pref.first().place.osm)
            val ranked92Pref =
                SearchRanking.rank(
                    query = "fuel",
                    area = twArea,
                    photon = emptyList(),
                    pinakes = emptyList(),
                    overpass = listOf(dieselCloser, station91),
                    category = fuelCat,
                    preferredFuel = "fuel:octane_92",
                )
            assertEquals(station91.osm, ranked92Pref.first().place.osm)

            // SearchController and AlongRouteSearch attach tw listPrices without enabling Cheapest alone.
            val twLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea): List<String> = listOf("tw")

                    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = listOf("tw")

                    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer =
                        FuelCountriesAnswer(if ("tw" in countries) mapOf("tw" to loadedTw) else emptyMap())

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? =
                        countryWidePricesForStation(
                            loadedTw,
                            place.point ?: return null,
                            place.name,
                            place.facts["brand"],
                            place.address,
                            place.facts,
                        )
                }
            val osmFuel =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 9104),
                    name = "CPC Xinyi",
                    point = taipeiPoint,
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel", "brand" to "CPC"),
                )
            val formosaFuel =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 9105),
                    name = "台亞忠孝站",
                    point = GeoPoint(25.0335, 121.5660),
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel", "brand" to "台塑石油", "operator" to "台亞石油"),
                )
            val unbrandedFuel =
                OfflinePlace(
                    osm = OsmId(OsmType.Node, 9106),
                    name = "加油站",
                    point = GeoPoint(25.0338, 121.5664),
                    category = "Petrol station",
                    key = "amenity",
                    value = "fuel",
                    facts = mapOf("amenity" to "fuel"),
                )
            val twSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Answered(emptyList(), "https://photon.example")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> =
                        SourceAnswer.Answered(listOf(osmFuel, formosaFuel, unbrandedFuel), "https://overpass.example")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.example")
                }
            val searchController =
                SearchController(
                    search = twSearch,
                    recents = InMemoryRecentSearchStore(),
                    fuelPrices = twLookup,
                    scope = this,
                    io = dispatcher,
                )
            searchController.searchKind(
                to.pubky.maps.search
                    .SearchGridKind("Petrol stations"),
                twArea.copy(view = GeoBox(121.54, 25.01, 121.59, 25.06)),
            )
            advanceUntilIdle()
            val results = searchController.state.value.listed
            assertEquals(3, results.size)
            val cpcRow = results.first { it.place.osm == osmFuel.osm }
            val formosaRow = results.first { it.place.osm == formosaFuel.osm }
            val unbrandedRow = results.first { it.place.osm == unbrandedFuel.osm }
            val cpcPrices = assertNotNull(cpcRow.fuelPrices)
            assertTrue(cpcPrices.isCountryList)
            assertFalse(cpcPrices.isCountryMax)
            assertEquals("CPC list: Diesel NT$29.90 · Petrol 95 NT$32.70", fuelSummaryText(cpcPrices, null, now))
            assertNull(formosaRow.fuelPrices)
            assertNull(unbrandedRow.fuelPrices)

            val alongFuel = osmFuel.copy(point = GeoPoint(25.036, 121.568))
            val alongFormosa = formosaFuel.copy(point = GeoPoint(25.037, 121.569))
            val alongUnbranded = unbrandedFuel.copy(point = GeoPoint(25.038, 121.570))
            val alongPlaceSearch =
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
                    ) = SourceAnswer.Answered(listOf(alongFuel, alongFormosa, alongUnbranded), "https://overpass.example")
                }
            val alongEnd = GeoPoint(25.040, 121.572)
            val alongRoute =
                Route(
                    points = listOf(taipeiPoint, alongEnd),
                    meters = 1_100.0,
                    seconds = 90.0,
                    steps = emptyList(),
                )
            val alongDirs =
                Directions(
                    placeUri = "osm:node/9104",
                    place = alongEnd,
                    mode = TravelMode.Car,
                    position = taipeiPoint,
                    status = RouteStatus.Found(alongRoute, "https://valhalla.example"),
                )
            val alongController =
                AlongRouteController(
                    sources = AlongRouteSearch(alongPlaceSearch, fuelPrices = twLookup, io = dispatcher),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )
            alongController.pickTile(AlongRouteTile.Fuel, alongDirs)
            advanceUntilIdle()
            assertEquals(3, alongController.state.value.results.size)
            assertTrue(
                alongController.state.value.results
                    .first { it.result.place.osm == alongFuel.osm }
                    .fuelPrices
                    ?.isCountryList == true,
            )
            assertNull(
                alongController.state.value.results
                    .first { it.result.place.osm == alongFormosa.osm }
                    .fuelPrices,
            )
            assertNull(
                alongController.state.value.results
                    .first { it.result.place.osm == alongUnbranded.osm }
                    .fuelPrices,
            )
            assertTrue(
                alongController.state.value.availableFuelGrades
                    .isEmpty(),
            )

            // PlacePageController re-evaluates and clears isCountryList when late card fuel:* tags arrive.
            val cardGate = CompletableDeferred<PlaceCardInfo>()
            val placeController =
                PlacePageController(
                    data =
                        object : PlaceData {
                            override suspend fun card(uris: List<String>) =
                                SourceAnswer.Answered(cardGate.await(), "https://pinakes.example")

                            override suspend fun cards(uris: List<String>) =
                                SourceAnswer.Answered(emptyList<PlaceCardInfo>(), "https://pinakes.example")

                            override suspend fun resolve(uri: String) = SourceAnswer.Answered(null, "https://pinakes.example")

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
                        },
                    cache = null,
                    viewer = { null },
                    fuelPrices = twLookup,
                    scope = this,
                    io = dispatcher,
                )
            val twPlaceRef =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9104",
                    name = "CPC Xinyi",
                    point = taipeiPoint,
                    osm = OsmId(OsmType.Node, 9104),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel"),
                )
            placeController.open(twPlaceRef)
            advanceUntilIdle()
            assertEquals(
                4,
                placeController.state.value
                    ?.fuelPrices
                    ?.station
                    ?.prices
                    ?.size,
            )
            cardGate.complete(
                PlaceCardInfo(
                    id = "c-tw-1",
                    uri = twPlaceRef.uri,
                    name = "CPC Xinyi",
                    type = "GasStation",
                    category = "amenity/fuel",
                    address = "Taipei",
                    lat = taipeiPoint.lat,
                    lon = taipeiPoint.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("amenity" to "fuel", "fuel:octane_92" to "yes", "fuel:diesel" to "no"),
                ),
            )
            advanceUntilIdle()
            assertEquals(
                listOf(FuelGrade.Petrol92),
                placeController.state.value
                    ?.fuelPrices
                    ?.station
                    ?.prices
                    ?.map { it.grade },
            )
            // When late card facts leave only unsupported fuels (e.g. hydrogen only), stale listPrices clear.
            val clearGate = CompletableDeferred<PlaceCardInfo>()
            val clearController =
                PlacePageController(
                    data =
                        object : PlaceData {
                            override suspend fun card(uris: List<String>) =
                                SourceAnswer.Answered(clearGate.await(), "https://pinakes.example")

                            override suspend fun cards(uris: List<String>) =
                                SourceAnswer.Answered(emptyList<PlaceCardInfo>(), "https://pinakes.example")

                            override suspend fun resolve(uri: String) = SourceAnswer.Answered(null, "https://pinakes.example")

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
                        },
                    cache = null,
                    viewer = { null },
                    fuelPrices = twLookup,
                    scope = this,
                    io = dispatcher,
                )
            clearController.open(twPlaceRef)
            advanceUntilIdle()
            assertTrue(
                clearController.state.value
                    ?.fuelPrices
                    ?.isCountryList == true,
            )
            clearGate.complete(
                PlaceCardInfo(
                    id = "c-tw-2",
                    uri = twPlaceRef.uri,
                    name = "CPC Xinyi",
                    type = "GasStation",
                    category = "amenity/fuel",
                    address = "Taipei",
                    lat = taipeiPoint.lat,
                    lon = taipeiPoint.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("amenity" to "fuel", "fuel:hydrogen" to "yes"),
                ),
            )
            advanceUntilIdle()
            assertNull(clearController.state.value?.fuelPrices)

            // Late card facts bringing CPC operator (after initial generic open) trigger re-evaluation.
            val operatorGate = CompletableDeferred<PlaceCardInfo>()
            val operatorController =
                PlacePageController(
                    data =
                        object : PlaceData {
                            override suspend fun card(uris: List<String>) =
                                SourceAnswer.Answered(operatorGate.await(), "https://pinakes.example")

                            override suspend fun cards(uris: List<String>) =
                                SourceAnswer.Answered(emptyList<PlaceCardInfo>(), "https://pinakes.example")

                            override suspend fun resolve(uri: String) = SourceAnswer.Answered(null, "https://pinakes.example")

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
                        },
                    cache = null,
                    viewer = { null },
                    fuelPrices = twLookup,
                    scope = this,
                    io = dispatcher,
                )
            val genericTwRef =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9107",
                    name = "加油站",
                    point = taipeiPoint,
                    osm = OsmId(OsmType.Node, 9107),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel"),
                )
            operatorController.open(genericTwRef)
            advanceUntilIdle()
            assertNull(operatorController.state.value?.fuelPrices)
            operatorGate.complete(
                PlaceCardInfo(
                    id = "c-tw-3",
                    uri = genericTwRef.uri,
                    name = "加油站",
                    type = "GasStation",
                    category = "amenity/fuel",
                    address = "Taipei",
                    lat = taipeiPoint.lat,
                    lon = taipeiPoint.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("amenity" to "fuel", "operator" to "台灣中油股份有限公司"),
                ),
            )
            advanceUntilIdle()
            assertTrue(
                operatorController.state.value
                    ?.fuelPrices
                    ?.isCountryList == true,
            )

            // Late card with brand="CPC" and no OsmDetails fields (cardOsm == null) also attaches CPC list prices.
            val brandOnlyGate = CompletableDeferred<PlaceCardInfo>()
            val brandOnlyController =
                PlacePageController(
                    data =
                        object : PlaceData {
                            override suspend fun card(uris: List<String>) =
                                SourceAnswer.Answered(brandOnlyGate.await(), "https://pinakes.example")

                            override suspend fun cards(uris: List<String>) =
                                SourceAnswer.Answered(emptyList<PlaceCardInfo>(), "https://pinakes.example")

                            override suspend fun resolve(uri: String) = SourceAnswer.Answered(null, "https://pinakes.example")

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
                        },
                    cache = null,
                    viewer = { null },
                    fuelPrices = twLookup,
                    scope = this,
                    io = dispatcher,
                )
            brandOnlyController.open(genericTwRef.copy(uri = "https://www.openstreetmap.org/node/9108", osm = OsmId(OsmType.Node, 9108)))
            advanceUntilIdle()
            assertNull(brandOnlyController.state.value?.fuelPrices)
            brandOnlyGate.complete(
                PlaceCardInfo(
                    id = "c-tw-4",
                    uri = "https://www.openstreetmap.org/node/9108",
                    name = "加油站",
                    type = "GasStation",
                    category = "amenity/fuel",
                    address = "Taipei",
                    lat = taipeiPoint.lat,
                    lon = taipeiPoint.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("amenity" to "fuel", "brand" to "CPC"),
                ),
            )
            advanceUntilIdle()
            assertTrue(
                brandOnlyController.state.value
                    ?.fuelPrices
                    ?.isCountryList == true,
            )

            // A second list-price country with its own company rule gates and labels by its company.
            val customCountry =
                LoadedFuelCountry(
                    meta = twMeta.copy(country = "xx"),
                    stations = emptyList(),
                    listPrices = parsed.listPrices,
                    listCompany = CountryListCompany(label = "Acme", latinNames = setOf("acme")),
                )
            val acmeMatch =
                countryWidePricesForStation(
                    customCountry,
                    taipeiPoint,
                    name = "Acme Fuel",
                    facts = mapOf("amenity" to "fuel"),
                )
            assertNotNull(acmeMatch)
            assertEquals("Acme list: Petrol 92 NT$31.20 · Diesel NT$29.90", fuelSummaryText(acmeMatch, FuelGrade.Petrol92, now))
            assertNull(
                countryWidePricesForStation(
                    customCountry,
                    taipeiPoint,
                    name = "CPC Taipei",
                    brand = "CPC",
                    facts = mapOf("amenity" to "fuel"),
                ),
            )
        }
}
