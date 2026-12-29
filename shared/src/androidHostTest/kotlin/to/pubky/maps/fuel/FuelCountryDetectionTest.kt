package to.pubky.maps.fuel

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.inflateZlibOrGzip
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.registerSearchAssets
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FuelCountryDetectionTest {
    private fun registerBundledSearchAssets() {
        registerSearchAssets { path ->
            val file =
                listOf(
                    File("androidApp/src/main/assets/$path"),
                    File("../androidApp/src/main/assets/$path"),
                ).firstOrNull { it.isFile }
            file?.readBytes()
        }
    }

    private fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.encodeToByteArray()) }
        return out.toByteArray()
    }

    @Test
    fun detectsSevenKeylessEuropeanCountriesAndSkipsAllOtherCitySetCities() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerBundledSearchAssets()
            val dispatcher = StandardTestDispatcher(testScheduler)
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
                    gunzip = ::inflateZlibOrGzip,
                    nowMillis = { 1_798_326_000_000L },
                    io = dispatcher,
                )

            val supportedCities =
                listOf(
                    "fr" to GeoPoint(48.8566, 2.3522), // Paris
                    "es" to GeoPoint(40.4168, -3.7038), // Madrid
                    "it" to GeoPoint(41.9028, 12.4964), // Rome
                    "at" to GeoPoint(48.2082, 16.3738), // Vienna
                    "pt" to GeoPoint(38.7223, -9.1393), // Lisbon
                    "si" to GeoPoint(46.0569, 14.5058), // Ljubljana
                    "hr" to GeoPoint(45.8150, 15.9819), // Zagreb
                    "dk" to GeoPoint(55.6761, 12.5683), // Copenhagen
                    "lu" to GeoPoint(49.6116, 6.1319), // Luxembourg
                    "be" to GeoPoint(50.8503, 4.3517), // Brussels
                )
            for ((expectedCc, pt) in supportedCities) {
                assertEquals(
                    listOf(expectedCc),
                    repo.countriesForArea(SearchArea(centre = pt, zoom = 14.0, halfDiagonalMeters = 2_000.0)),
                    "Expected $expectedCc at $pt",
                )
            }
            assertEquals(
                listOf("dk"),
                repo.countriesForArea(SearchArea(centre = GeoPoint(55.1036, 14.7066), zoom = 14.0, halfDiagonalMeters = 2_000.0)),
                "Expected dk on Bornholm",
            )

            val unsupportedCitySet =
                listOf(
                    "Lucerne" to GeoPoint(47.0502, 8.3093),
                    "Berlin" to GeoPoint(52.5200, 13.4050),
                    "London" to GeoPoint(51.5074, -0.1278),
                    "New York" to GeoPoint(40.7128, -74.0060),
                    "São Paulo" to GeoPoint(-23.5505, -46.6333),
                    "Nairobi" to GeoPoint(-1.2921, 36.8219),
                    "Dubai" to GeoPoint(25.2048, 55.2708),
                    "Bangkok" to GeoPoint(13.7563, 100.5018),
                    "Tokyo" to GeoPoint(35.6762, 139.6503),
                    "Sydney" to GeoPoint(-33.8688, 151.2093),
                )
            for ((city, pt) in unsupportedCitySet) {
                assertEquals(
                    emptyList(),
                    repo.countriesForArea(SearchArea(centre = pt, zoom = 14.0, halfDiagonalMeters = 2_000.0)),
                    "Expected no fuel-price country at $city",
                )
            }
        }

    @Test
    fun diskCacheVerifiesSha256AndGunzipsCountryPayload() =
        runTest {
            val tmpDir = Files.createTempDirectory("fuel-cache-test").toFile()
            try {
                val payload =
                    """
                    {"country":"at","fetchedAt":1798326000,"stations":[
                      {"id":"1135","lat":48.20462,"lon":16.33481,"name":"Brunnentankstelle","prices":[{"grade":"diesel","price":1.659}]}
                    ]}
                    """.trimIndent()
                val gz = gzip(payload)
                val sha = gz.toByteString().sha256().hex()
                val meta =
                    FuelCountryMeta(
                        country = "at",
                        sourceName = "E-Control Spritpreisrechner",
                        sourceUrl = "https://www.e-control.at/spritpreisrechner",
                        rhythmHours = 12,
                        priceRhythmHours = 24,
                        fetchedAt = 1_798_326_000L,
                        file = "at.json.gz",
                        sha256 = sha,
                        sizeBytes = gz.size.toLong(),
                    )
                val manifest = FuelManifest(version = 1, builtAt = 1_798_326_000L, countries = listOf(meta))
                val disk = FileFuelPriceDiskCache(FileSystem.SYSTEM, tmpDir.toOkioPath())
                val source =
                    object : FuelPriceSource {
                        override suspend fun manifest(servers: List<String>) = SourceAnswer.Answered(manifest, "https://fuel.example")

                        override suspend fun countryFile(
                            servers: List<String>,
                            file: String,
                            expectedSha256: String,
                        ) = SourceAnswer.Answered(gz, "https://fuel.example")
                    }
                val repo =
                    FuelPriceRepository(
                        source = source,
                        cache = disk,
                        servers = { listOf("https://fuel.example") },
                        gunzip = ::inflateZlibOrGzip,
                        nowMillis = { 1_798_326_000_000L },
                        io = StandardTestDispatcher(testScheduler),
                    )
                val res = repo.loadCountries(listOf("at"))
                assertEquals(
                    1.659,
                    res.countries["at"]
                        ?.stations
                        ?.single()
                        ?.prices
                        ?.single()
                        ?.price,
                )

                // Second repo reads directly from disk offline.
                val offlineRepo =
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
                        cache = FileFuelPriceDiskCache(FileSystem.SYSTEM, tmpDir.toOkioPath()),
                        servers = { emptyList() },
                        gunzip = ::inflateZlibOrGzip,
                        nowMillis = { 1_798_326_000_000L },
                        offlineMode = { true },
                        io = StandardTestDispatcher(testScheduler),
                    )
                val cached = offlineRepo.loadCountries(listOf("at"))
                assertTrue(cached.countries.containsKey("at"))
                assertEquals(
                    1.659,
                    cached.countries["at"]
                        ?.stations
                        ?.single()
                        ?.prices
                        ?.single()
                        ?.price,
                )
            } finally {
                tmpDir.deleteRecursively()
            }
        }

    @Test
    fun repositoryLookupForPlaceReturnsNullWhenManifestOmitsSpain() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerBundledSearchAssets()
            val manifest = FuelManifest(version = 1, builtAt = 1_798_350_000L, countries = emptyList())
            val repo =
                FuelPriceRepository(
                    source =
                        object : FuelPriceSource {
                            override suspend fun manifest(servers: List<String>) = SourceAnswer.Answered(manifest, "https://fuel.example")

                            override suspend fun countryFile(
                                servers: List<String>,
                                file: String,
                                expectedSha256: String,
                            ) = SourceAnswer.Unreachable
                        },
                    cache = null,
                    servers = { listOf("https://fuel.example") },
                    gunzip = ::inflateZlibOrGzip,
                    nowMillis = { 1_798_350_000_000L },
                    io = StandardTestDispatcher(testScheduler),
                )
            val madridStation =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/4375",
                    name = "Repsol Madrid",
                    point = GeoPoint(40.4168, -3.7038),
                    osm = OsmId(OsmType.Node, 4375),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel"),
                )
            assertNull(repo.lookupForPlace(madridStation))

            val tokyoStation =
                madridStation.copy(
                    uri = "https://www.openstreetmap.org/node/802",
                    name = "ENEOS Tokyo",
                    point = GeoPoint(35.6762, 139.6503),
                    osm = OsmId(OsmType.Node, 802),
                )
            assertNull(repo.lookupForPlace(tokyoStation))
        }

    @Test
    fun loadsDanishBundleWithDkkPricesAndMatchesDanishBrands() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerBundledSearchAssets()
            val payload =
                """
                {
                  "country": "dk",
                  "currency": "DKK",
                  "fetchedAt": 1798551590,
                  "sourceUpdatedAt": 1798551418,
                  "stations": [
                    {
                      "id": "ok:1033",
                      "lat": 55.74512,
                      "lon": 12.48533,
                      "brand": "OK",
                      "address": "Buddinge Hovedgade 125, 2860 Søborg",
                      "prices": [
                        {"grade": "petrol95", "price": 13.49, "at": 1798551418},
                        {"grade": "diesel", "price": 14.49, "at": 1798551418}
                      ]
                    },
                    {
                      "id": "q8:8001",
                      "lat": 55.67610,
                      "lon": 12.56830,
                      "brand": "F24",
                      "address": "Vesterbrogade 10, København V 1620",
                      "prices": [
                        {"grade": "e10", "price": 13.49, "at": 1798551418},
                        {"grade": "hvo", "price": 24.99, "at": 1798551418}
                      ]
                    }
                  ]
                }
                """.trimIndent()
            val gz = gzip(payload)
            val sha = gz.toByteString().sha256().hex()
            val meta =
                FuelCountryMeta(
                    country = "dk",
                    sourceName = "OK, Shell & Q8/F24 (BEK 1351/2025)",
                    sourceUrl = "https://www.retsinformation.dk/eli/lta/2025/1351",
                    currency = "DKK",
                    rhythmHours = 24,
                    priceRhythmHours = 168,
                    fetchedAt = 1_798_551_590L,
                    sourceUpdatedAt = 1_798_551_418L,
                    stationCount = 2,
                    file = "dk-${sha.take(8)}.json.gz",
                    sha256 = sha,
                    sizeBytes = gz.size.toLong(),
                )
            val manifest = FuelManifest(version = 1, builtAt = 1_798_551_590L, countries = listOf(meta))
            val repo =
                FuelPriceRepository(
                    source =
                        object : FuelPriceSource {
                            override suspend fun manifest(servers: List<String>) = SourceAnswer.Answered(manifest, "https://fuel.example")

                            override suspend fun countryFile(
                                servers: List<String>,
                                file: String,
                                expectedSha256: String,
                            ) = SourceAnswer.Answered(gz, "https://fuel.example")
                        },
                    cache = null,
                    servers = { listOf("https://fuel.example") },
                    gunzip = ::inflateZlibOrGzip,
                    nowMillis = { 1_798_551_600_000L },
                    io = StandardTestDispatcher(testScheduler),
                )
            val okPlace =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/27132331",
                    name = "OK Søborg",
                    point = GeoPoint(55.74530, 12.48540),
                    osm = OsmId(OsmType.Node, 27132331),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "brand" to "OK"),
                )
            val found = repo.lookupForPlace(okPlace)
            assertEquals("ok:1033", found?.station?.id)
            assertEquals("13.49 kr/L", found?.bestPriceFor(FuelGrade.Petrol95)?.formattedPrice(includeLiterUnit = true))
            assertEquals("14.49 kr", found?.bestPriceFor(FuelGrade.Diesel)?.formattedPrice(includeLiterUnit = false))

            val f24Place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/27351351",
                    name = "F24 København",
                    point = GeoPoint(55.67620, 12.56840),
                    osm = OsmId(OsmType.Node, 27351351),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "brand" to "F24"),
                )
            val f24Found = repo.lookupForPlace(f24Place)
            assertEquals("q8:8001", f24Found?.station?.id)
            assertEquals("24.99 kr/L", f24Found?.bestPriceFor(FuelGrade.Hvo)?.formattedPrice(includeLiterUnit = true))
        }

    @Test
    fun loadsLuxembourgAndBelgiumMaxPricesAndPrefersOwnStationPrice() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerBundledSearchAssets()
            val luxPayload =
                """
                {
                  "country": "lu",
                  "currency": "EUR",
                  "fetchedAt": 1798568941,
                  "sourceUpdatedAt": 1798568941,
                  "stations": [],
                  "maxPrices": [
                    {"grade": "diesel", "price": 1.745, "at": 1797634800},
                    {"grade": "petrol95", "price": 1.583, "at": 1797894000},
                    {"grade": "lpg", "price": 0.861, "at": 1797894000}
                  ]
                }
                """.trimIndent()
            val bePayload =
                """
                {
                  "country": "be",
                  "currency": "EUR",
                  "fetchedAt": 1798568941,
                  "sourceUpdatedAt": 1798568941,
                  "stations": [
                    {
                      "id": "custom-1",
                      "lat": 50.8503,
                      "lon": 4.3517,
                      "brand": "Q8",
                      "prices": [{"grade": "diesel", "price": 1.999, "at": 1798568000}]
                    }
                  ],
                  "maxPrices": [
                    {"grade": "diesel", "price": 2.093, "at": 1798585200},
                    {"grade": "petrol95", "price": 1.815, "at": 1798585200},
                    {"grade": "e10", "price": 1.808, "at": 1798585200}
                  ]
                }
                """.trimIndent()
            val luGz = gzip(luxPayload)
            val beGz = gzip(bePayload)
            val luSha = luGz.toByteString().sha256().hex()
            val beSha = beGz.toByteString().sha256().hex()
            val luMeta =
                FuelCountryMeta(
                    country = "lu",
                    sourceName = "STATEC Prix maxima des carburants",
                    sourceUrl = "https://data.public.lu/fr/datasets/economie-totale-et-prix-prix-prix-de-lenergie/",
                    rhythmHours = 24,
                    priceRhythmHours = 720,
                    fetchedAt = 1_798_568_941L,
                    sourceUpdatedAt = 1_798_568_941L,
                    stationCount = 0,
                    file = "lu-${luSha.take(8)}.json.gz",
                    sha256 = luSha,
                    sizeBytes = luGz.size.toLong(),
                )
            val beMeta =
                FuelCountryMeta(
                    country = "be",
                    sourceName = "Statbel / FPS Economy (CC0)",
                    sourceUrl = "https://statbel.fgov.be/en/themes/energy/official-rate-petroleum-products",
                    rhythmHours = 24,
                    priceRhythmHours = 720,
                    fetchedAt = 1_798_568_941L,
                    sourceUpdatedAt = 1_798_568_941L,
                    stationCount = 1,
                    file = "be-${beSha.take(8)}.json.gz",
                    sha256 = beSha,
                    sizeBytes = beGz.size.toLong(),
                )
            val manifest = FuelManifest(version = 1, builtAt = 1_798_568_941L, countries = listOf(luMeta, beMeta))
            val repo =
                FuelPriceRepository(
                    source =
                        object : FuelPriceSource {
                            override suspend fun manifest(servers: List<String>) = SourceAnswer.Answered(manifest, "https://fuel.example")

                            override suspend fun countryFile(
                                servers: List<String>,
                                file: String,
                                expectedSha256: String,
                            ) = when {
                                file.startsWith("lu-") -> SourceAnswer.Answered(luGz, "https://fuel.example")
                                file.startsWith("be-") -> SourceAnswer.Answered(beGz, "https://fuel.example")
                                else -> SourceAnswer.Unreachable
                            }
                        },
                    cache = null,
                    servers = { listOf("https://fuel.example") },
                    gunzip = ::inflateZlibOrGzip,
                    nowMillis = { 1_798_568_941_000L },
                    io = StandardTestDispatcher(testScheduler),
                )

            val luxStation =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9001",
                    name = "Aral Luxembourg",
                    point = GeoPoint(49.6116, 6.1319),
                    osm = OsmId(OsmType.Node, 9001),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "fuel:diesel" to "yes", "fuel:octane_95" to "yes", "fuel:lpg" to "no"),
                )
            val luxFound = requireNotNull(repo.lookupForPlace(luxStation))
            assertTrue(luxFound.isCountryMax)
            assertEquals(listOf(FuelGrade.Diesel, FuelGrade.Petrol95), luxFound.orderedPrices().map { it.grade })
            assertEquals("At most: Diesel €1.745 · Petrol 95 €1.583", fuelSummaryText(luxFound, null, 1_798_568_941L))

            val beOwnStation =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9002",
                    name = "Q8 Brussels",
                    point = GeoPoint(50.8503, 4.3517),
                    osm = OsmId(OsmType.Node, 9002),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "brand" to "Q8"),
                )
            val beOwnFound = requireNotNull(repo.lookupForPlace(beOwnStation))
            assertEquals(false, beOwnFound.isCountryMax)
            assertEquals("custom-1", beOwnFound.station.id)

            val beCapStation =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9003",
                    name = "TotalEnergies Antwerp",
                    point = GeoPoint(51.2194, 4.4025),
                    osm = OsmId(OsmType.Node, 9003),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel"),
                )
            val beCapFound = requireNotNull(repo.lookupForPlace(beCapStation))
            assertTrue(beCapFound.isCountryMax)
            assertEquals(listOf(FuelGrade.Diesel, FuelGrade.Petrol95, FuelGrade.E10), beCapFound.orderedPrices().map { it.grade })
        }
}
