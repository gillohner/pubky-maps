@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.fuel

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import to.pubky.maps.config.TestOnlyReset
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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

    @Test
    fun borderMaxPricesRespectAddrCountryWithholdWithinThreeKmAndAskStationNeighbourFirst() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerBundledSearchAssets()
            CountryLanguages.ensureLoaded(StandardTestDispatcher(testScheduler))
            val now = 1_798_568_941L
            val luxPayload =
                """
                {
                  "country": "lu",
                  "currency": "EUR",
                  "fetchedAt": $now,
                  "sourceUpdatedAt": $now,
                  "stations": [],
                  "maxPrices": [
                    {"grade": "diesel", "price": 1.745, "at": $now},
                    {"grade": "petrol95", "price": 1.583, "at": $now}
                  ]
                }
                """.trimIndent()
            val bePayload =
                """
                {
                  "country": "be",
                  "currency": "EUR",
                  "fetchedAt": $now,
                  "sourceUpdatedAt": $now,
                  "stations": [],
                  "maxPrices": [
                    {"grade": "diesel", "price": 2.093, "at": $now}
                  ]
                }
                """.trimIndent()
            // Audun-le-Tiche (FR) lies at (49.4730, 5.9570) inside LU's simplified polygon (<3 km from FR).
            val audunFr = GeoPoint(49.4730, 5.9570)
            // Remich (LU) lies at (49.5450, 6.3670) inside DE's simplified polygon (<3 km from LU).
            val remichLu = GeoPoint(49.5450, 6.3670)
            // Ostend (BE) lies on the coast >30 km from any other country.
            val ostendBe = GeoPoint(51.2154, 2.9286)
            val frPayload =
                """
                {
                  "country": "fr",
                  "currency": "EUR",
                  "fetchedAt": $now,
                  "sourceUpdatedAt": $now,
                  "stations": [
                    {
                      "id": "fr-border-1",
                      "lat": ${audunFr.lat},
                      "lon": ${audunFr.lon},
                      "brand": "TotalEnergies",
                      "prices": [{"grade": "diesel", "price": 1.812, "at": $now}]
                    }
                  ]
                }
                """.trimIndent()
            val luGz = gzip(luxPayload)
            val beGz = gzip(bePayload)
            val frGz = gzip(frPayload)
            val luMeta =
                FuelCountryMeta(
                    country = "lu",
                    sourceName = "STATEC",
                    sourceUrl = "https://data.public.lu/",
                    rhythmHours = 24,
                    priceRhythmHours = 720,
                    fetchedAt = now,
                    sourceUpdatedAt = now,
                    file = "lu-${luGz.toByteString().sha256().hex().take(8)}.json.gz",
                    sha256 = luGz.toByteString().sha256().hex(),
                    sizeBytes = luGz.size.toLong(),
                )
            val beMeta =
                FuelCountryMeta(
                    country = "be",
                    sourceName = "Statbel",
                    sourceUrl = "https://statbel.fgov.be/",
                    rhythmHours = 24,
                    priceRhythmHours = 720,
                    fetchedAt = now,
                    sourceUpdatedAt = now,
                    file = "be-${beGz.toByteString().sha256().hex().take(8)}.json.gz",
                    sha256 = beGz.toByteString().sha256().hex(),
                    sizeBytes = beGz.size.toLong(),
                )
            val frMeta =
                FuelCountryMeta(
                    country = "fr",
                    sourceName = "Prix carburants",
                    sourceUrl = "https://www.prix-carburants.gouv.fr/",
                    rhythmHours = 12,
                    priceRhythmHours = 72,
                    fetchedAt = now,
                    sourceUpdatedAt = now,
                    stationCount = 1,
                    file = "fr-${frGz.toByteString().sha256().hex().take(8)}.json.gz",
                    sha256 = frGz.toByteString().sha256().hex(),
                    sizeBytes = frGz.size.toLong(),
                )
            val loadedMap =
                mapOf(
                    "lu" to LoadedFuelCountry(luMeta, emptyList(), maxPrices = parseFuelCountryBundle(luxPayload, "lu").maxPrices),
                    "be" to LoadedFuelCountry(beMeta, emptyList(), maxPrices = parseFuelCountryBundle(bePayload, "be").maxPrices),
                    "fr" to LoadedFuelCountry(frMeta, parseFuelCountryBundle(frPayload, "fr").stations),
                )

            // countryMaxPricesAt: without addr:country inside 3 km border zone -> null.
            assertNull(countryMaxPricesAt(loadedMap, audunFr, name = "TotalEnergies", facts = mapOf("amenity" to "fuel")))
            // Explicit addr:country=FR -> null even inside LU simplified polygon.
            assertNull(
                countryMaxPricesAt(
                    loadedMap,
                    audunFr,
                    name = "TotalEnergies",
                    facts = mapOf("amenity" to "fuel", "addr:country" to "FR"),
                ),
            )
            // Explicit addr:country=LU -> LU max even inside DE or border zone.
            assertEquals(
                "lu",
                countryMaxPricesAt(
                    loadedMap,
                    audunFr,
                    name = "Aral",
                    facts = mapOf("amenity" to "fuel", "addr:country" to "LU"),
                )?.station?.country,
            )
            assertEquals(
                "lu",
                countryMaxPricesAt(
                    loadedMap,
                    remichLu,
                    name = "Esso Remich",
                    facts = mapOf("amenity" to "fuel", "addr:country" to "LU"),
                )?.station?.country,
            )
            // Coastal BE (>3 km from other countries) and inland LU still show max without addr:country.
            assertEquals(
                "be",
                countryMaxPricesAt(
                    loadedMap,
                    ostendBe,
                    name = "Q8 Ostend",
                    facts = mapOf("amenity" to "fuel"),
                )?.station?.country,
            )
            assertEquals(
                "lu",
                countryMaxPricesAt(
                    loadedMap,
                    GeoPoint(49.6116, 6.1319),
                    name = "Aral Luxembourg",
                    facts = mapOf("amenity" to "fuel"),
                )?.station?.country,
            )

            // lookupForPlace near border checks station-level neighbour (FR) before withholding max.
            val manifest = FuelManifest(version = 1, builtAt = now, countries = listOf(luMeta, beMeta, frMeta))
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
                                file.startsWith("fr-") -> SourceAnswer.Answered(frGz, "https://fuel.example")
                                else -> SourceAnswer.Unreachable
                            }
                        },
                    cache = null,
                    servers = { listOf("https://fuel.example") },
                    gunzip = ::inflateZlibOrGzip,
                    nowMillis = { now * 1_000L },
                    io = StandardTestDispatcher(testScheduler),
                )

            val audunMatched =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9101",
                    name = "TotalEnergies Audun-le-Tiche",
                    point = audunFr,
                    osm = OsmId(OsmType.Node, 9101),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "brand" to "TotalEnergies"),
                )
            val matchedFr = requireNotNull(repo.lookupForPlace(audunMatched))
            assertEquals(false, matchedFr.isCountryMax)
            assertEquals("fr-border-1", matchedFr.station.id)

            // Unmatched station near border without addr:country gets NO LU legal max.
            val audunUnmatched =
                audunMatched.copy(
                    uri = "https://www.openstreetmap.org/node/9102",
                    name = "Unknown Border Pump",
                    point = GeoPoint(49.4765, 5.9620),
                    osm = OsmId(OsmType.Node, 9102),
                    facts = mapOf("amenity" to "fuel"),
                )
            assertNull(repo.lookupForPlace(audunUnmatched))

            // Same border coordinates with explicit addr:country=LU get LU max.
            val audunConfirmedLu = audunUnmatched.copy(facts = mapOf("amenity" to "fuel", "addr:country" to "LU"))
            assertTrue(requireNotNull(repo.lookupForPlace(audunConfirmedLu)).isCountryMax)

            val remichConfirmedLu =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9103",
                    name = "Esso Remich",
                    point = remichLu,
                    osm = OsmId(OsmType.Node, 9103),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "addr:country" to "LU"),
                )
            assertTrue(requireNotNull(repo.lookupForPlace(remichConfirmedLu)).isCountryMax)

            // PlacePageController re-evaluates fuel prices when card brings addr:country=LU near a border.
            val cardGate = kotlinx.coroutines.CompletableDeferred<to.pubky.maps.place.PlaceCardInfo>()
            val placeController =
                to.pubky.maps.place.PlacePageController(
                    data =
                        object : to.pubky.maps.place.PlaceData {
                            override suspend fun card(uris: List<String>) =
                                SourceAnswer.Answered(cardGate.await(), "https://pinakes.example")

                            override suspend fun cards(uris: List<String>) =
                                SourceAnswer.Answered(emptyList<to.pubky.maps.place.PlaceCardInfo>(), "https://pinakes.example")

                            override suspend fun resolve(uri: String) = SourceAnswer.Answered(null, "https://pinakes.example")

                            override suspend fun placesIn(
                                bbox: to.pubky.maps.place.GeoBox,
                                cursor: String?,
                            ) = SourceAnswer.Answered(
                                to.pubky.maps.place
                                    .MapPlacesPage(emptyList(), null),
                                "https://pinakes.example",
                            )

                            override suspend fun views(
                                uris: List<String>,
                                viewer: String?,
                            ) = SourceAnswer.Answered(emptyList<to.pubky.maps.place.ResourceView>(), "https://nexus.example")

                            override suspend fun posts(
                                resourceId: String,
                                embeds: Boolean,
                                skip: Int,
                                limit: Int,
                            ) = SourceAnswer.Answered(emptyList<to.pubky.maps.place.PlacePost>(), "https://nexus.example")

                            override suspend fun people(
                                ids: List<String>,
                                viewer: String?,
                            ) = SourceAnswer.Answered(emptyList<to.pubky.maps.place.PlacePerson>(), "https://nexus.example")
                        },
                    cache = null,
                    viewer = { null },
                    fuelPrices = repo,
                    scope = this,
                    io = StandardTestDispatcher(testScheduler),
                )
            val borderPoint = requireNotNull(audunUnmatched.point)
            placeController.open(audunUnmatched)
            testScheduler.advanceUntilIdle()
            assertNull(placeController.state.value?.fuelPrices)
            cardGate.complete(
                to.pubky.maps.place.PlaceCardInfo(
                    id = "c-border",
                    uri = audunUnmatched.uri,
                    name = audunUnmatched.name,
                    type = "GasStation",
                    category = "amenity/fuel",
                    address = "Luxembourg",
                    lat = borderPoint.lat,
                    lon = borderPoint.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("amenity" to "fuel", "fuel:diesel" to "yes", "addr:country" to "LU"),
                ),
            )
            testScheduler.advanceUntilIdle()
            assertEquals(
                "lu",
                placeController.state.value
                    ?.fuelPrices
                    ?.station
                    ?.country,
            )
            assertTrue(
                placeController.state.value
                    ?.fuelPrices
                    ?.isCountryMax == true,
            )
        }

    @Test
    fun loadsIcelandBundleWithIskPricesAndMatchesIcelandicBrands() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerBundledSearchAssets()
            val payload =
                """
                {
                  "country": "is",
                  "currency": "ISK",
                  "fetchedAt": 1798620122,
                  "sourceUpdatedAt": 1798538414,
                  "stations": [
                    {
                      "id": "co_001",
                      "lat": 64.07545,
                      "lon": -21.91518,
                      "brand": "Costco Iceland",
                      "name": "Kauptún",
                      "prices": [
                        {"grade": "petrol95", "price": 215.0, "at": 1798538414},
                        {"grade": "diesel", "price": 284.0, "at": 1798538414}
                      ]
                    },
                    {
                      "id": "ob_001",
                      "lat": 64.09916,
                      "lon": -21.88080,
                      "brand": "ÓB",
                      "name": "Kópavogur",
                      "prices": [
                        {"grade": "petrol95", "price": 232.1, "at": 1798538414},
                        {"grade": "diesel", "price": 300.9, "at": 1798538414}
                      ]
                    },
                    {
                      "id": "or_001",
                      "lat": 64.15130,
                      "lon": -21.98507,
                      "brand": "Orkan",
                      "name": "Eiðistorg",
                      "prices": [
                        {"grade": "petrol95", "price": 231.9, "at": 1798538414},
                        {"grade": "diesel", "price": 300.5, "at": 1798538414}
                      ]
                    },
                    {
                      "id": "ol_001",
                      "lat": 64.13722,
                      "lon": -21.80773,
                      "brand": "Olís",
                      "name": "Sæbraut",
                      "prices": [
                        {"grade": "petrol95", "price": 248.9, "at": 1798538414},
                        {"grade": "diesel", "price": 311.5, "at": 1798538414}
                      ]
                    }
                  ]
                }
                """.trimIndent()
            val gz = gzip(payload)
            val sha = gz.toByteString().sha256().hex()
            val meta =
                FuelCountryMeta(
                    country = "is",
                    sourceName = "Gasvaktin",
                    sourceUrl = "https://gasvaktin.is/",
                    currency = "ISK",
                    rhythmHours = 96,
                    priceRhythmHours = 168,
                    fetchedAt = 1_798_620_122L,
                    sourceUpdatedAt = 1_798_538_414L,
                    stationCount = 4,
                    file = "is-${sha.take(8)}.json.gz",
                    sha256 = sha,
                    sizeBytes = gz.size.toLong(),
                )
            val manifest = FuelManifest(version = 1, builtAt = 1_798_620_122L, countries = listOf(meta))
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
                    nowMillis = { 1_798_620_200_000L },
                    io = StandardTestDispatcher(testScheduler),
                )

            val costcoPlace =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/6001",
                    name = "Costco eldsneyti",
                    point = GeoPoint(64.07548, -21.91512),
                    osm = OsmId(OsmType.Node, 6001),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "brand" to "Costco", "operator" to "Costco"),
                )
            val costcoFound = repo.lookupForPlace(costcoPlace)
            assertEquals("co_001", costcoFound?.station?.id)
            assertEquals("215.0 ISK/L", costcoFound?.bestPriceFor(FuelGrade.Petrol95)?.formattedPrice(includeLiterUnit = true))

            val obPlace =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/6002",
                    name = "ÓB",
                    point = GeoPoint(64.09912, -21.88085),
                    osm = OsmId(OsmType.Node, 6002),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "brand" to "ÓB", "operator" to "Olís"),
                )
            val obFound = repo.lookupForPlace(obPlace)
            assertEquals("ob_001", obFound?.station?.id)
            assertEquals("300.9 ISK", obFound?.bestPriceFor(FuelGrade.Diesel)?.formattedPrice(includeLiterUnit = false))

            val skeljungurPlace =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/6003",
                    name = "Skeljungur",
                    point = GeoPoint(64.15110, -21.98490),
                    osm = OsmId(OsmType.Node, 6003),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "brand" to "Skeljungur"),
                )
            val orkanFound = repo.lookupForPlace(skeljungurPlace)
            assertEquals("or_001", orkanFound?.station?.id)

            val olisPlace =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/6004",
                    name = "Þjónustustöð Sæbraut",
                    point = GeoPoint(64.13715, -21.80780),
                    osm = OsmId(OsmType.Node, 6004),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "brand" to "Olíuverslun Íslands hf.", "operator" to "Olís ehf."),
                )
            val olisFound = repo.lookupForPlace(olisPlace)
            assertEquals("ol_001", olisFound?.station?.id)

            // An ÓB station next to an Olís station must never take Olís's dearer price via operator=Olís.
            val obNearOlisPlace =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/6005",
                    name = "ÓB",
                    point = GeoPoint(64.13720, -21.80770),
                    osm = OsmId(OsmType.Node, 6005),
                    source = PlaceSource.Map,
                    category = "Petrol station",
                    facts = mapOf("amenity" to "fuel", "brand" to "ÓB", "operator" to "Olís"),
                )
            assertNull(repo.lookupForPlace(obNearOlisPlace))
        }

    @Test
    fun westernAustraliaFuelWatchMatchesRealCountryPolygonsAndStationBrands() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerBundledSearchAssets()
            val payload =
                """
                {
                  "country": "au",
                  "currency": "AUD",
                  "fetchedAt": 1798664435,
                  "sourceUpdatedAt": 1798664435,
                  "stations": [
                    {
                      "id": "wa-shell",
                      "lat": -31.9550,
                      "lon": 115.8600,
                      "brand": "Reddy Express",
                      "name": "Shell Reddy Express Perth",
                      "address": "100 Sample Hwy, Perth",
                      "prices": [
                        {"grade": "petrol91", "price": 1.677, "at": 1798664435},
                        {"grade": "diesel", "price": 2.027, "at": 1798664435}
                      ]
                    },
                    {
                      "id": "wa-ampol",
                      "lat": -31.9250,
                      "lon": 115.9520,
                      "brand": "EG Ampol",
                      "name": "Ampol Foodary Ascot",
                      "address": "472 Sample Hwy, Ascot",
                      "prices": [
                        {"grade": "petrol91", "price": 1.719, "at": 1798664435},
                        {"grade": "diesel_plus", "price": 2.135, "at": 1798664435}
                      ]
                    },
                    {
                      "id": "wa-atlas",
                      "lat": -31.8800,
                      "lon": 115.8900,
                      "brand": "Atlas",
                      "name": "Atlas Fuel Example",
                      "prices": [
                        {"grade": "petrol91", "price": 1.659, "at": 1798664435}
                      ]
                    },
                    {
                      "id": "wa-ugo",
                      "lat": -31.9800,
                      "lon": 115.8200,
                      "brand": "UGO",
                      "name": "UGO Sample",
                      "prices": [
                        {"grade": "petrol91", "price": 1.649, "at": 1798664435}
                      ]
                    },
                    {
                      "id": "wa-burk",
                      "lat": -31.8550,
                      "lon": 115.9050,
                      "brand": "Burk",
                      "name": "Burk Sample",
                      "prices": [
                        {"grade": "petrol91", "price": 1.689, "at": 1798664435}
                      ]
                    },
                    {
                      "id": "wa-ff",
                      "lat": -35.0100,
                      "lon": 117.8700,
                      "brand": "FastFuel 24/7",
                      "name": "FastFuel 24/7 Albany",
                      "prices": [
                        {"grade": "petrol91", "price": 1.699, "at": 1798664435}
                      ]
                    }
                  ]
                }
                """.trimIndent()
            val gz = gzip(payload)
            val sha = gz.toByteString().sha256().hex()
            val meta =
                FuelCountryMeta(
                    country = "au",
                    sourceName = "FuelWatch",
                    sourceUrl = "https://www.fuelwatch.wa.gov.au/",
                    currency = "AUD",
                    rhythmHours = 24,
                    priceRhythmHours = 24,
                    fetchedAt = 1_798_664_435L,
                    sourceUpdatedAt = 1_798_664_435L,
                    stationCount = 6,
                    file = "au-${sha.take(8)}.json.gz",
                    sha256 = sha,
                    sizeBytes = gz.size.toLong(),
                )
            val manifest = FuelManifest(version = 1, builtAt = 1_798_664_435L, countries = listOf(meta))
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
                    nowMillis = { 1_798_664_500_000L },
                    io = StandardTestDispatcher(testScheduler),
                )

            assertEquals(
                listOf("au"),
                repo.countriesForArea(SearchArea(centre = GeoPoint(-31.9505, 115.8605), zoom = 12.0, halfDiagonalMeters = 5_000.0)),
            )
            assertEquals(
                listOf("au"),
                repo.countriesForArea(SearchArea(centre = GeoPoint(-35.0100, 117.8700), zoom = 12.0, halfDiagonalMeters = 5_000.0)),
            )
            // Sydney (NSW) is outside Western Australia's bounds, so it asks no au bundle.
            assertEquals(
                emptyList(),
                repo.countriesForArea(SearchArea(centre = GeoPoint(-33.8688, 151.2093), zoom = 12.0, halfDiagonalMeters = 5_000.0)),
            )
            assertNull(
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/7099",
                        name = "Shell Sydney",
                        point = GeoPoint(-33.8688, 151.2093),
                        osm = OsmId(OsmType.Node, 7099),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "Shell", "addr:country" to "AU"),
                    ),
                ),
            )

            val shellMatch =
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/7001",
                        name = "Shell Express",
                        point = GeoPoint(-31.9551, 115.8601),
                        osm = OsmId(OsmType.Node, 7001),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "Shell", "operator" to "Viva Energy"),
                    ),
                )
            assertEquals("wa-shell", shellMatch?.station?.id)
            assertEquals("A$1.677/L", shellMatch?.bestPriceFor(FuelGrade.Petrol91)?.formattedPrice(includeLiterUnit = true))

            val ampolMatch =
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/7002",
                        name = "Ampol",
                        point = GeoPoint(-31.9251, 115.9521),
                        osm = OsmId(OsmType.Node, 7002),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "Ampol"),
                    ),
                )
            assertEquals("wa-ampol", ampolMatch?.station?.id)

            val atlasMatch =
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/7003",
                        name = "Atlas Fuel",
                        point = GeoPoint(-31.8801, 115.8901),
                        osm = OsmId(OsmType.Node, 7003),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "Atlas Fuel"),
                    ),
                )
            assertEquals("wa-atlas", atlasMatch?.station?.id)

            val ugoMatch =
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/7004",
                        name = "U-Go",
                        point = GeoPoint(-31.9801, 115.8201),
                        osm = OsmId(OsmType.Node, 7004),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "U-Go"),
                    ),
                )
            assertEquals("wa-ugo", ugoMatch?.station?.id)

            val burkMatch =
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/7005",
                        name = "Burk Fuel",
                        point = GeoPoint(-31.8551, 115.9051),
                        osm = OsmId(OsmType.Node, 7005),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "Burk Pty Ltd"),
                    ),
                )
            assertEquals("wa-burk", burkMatch?.station?.id)

            val ffMatch =
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/7006",
                        name = "Fast Fuel 24/7",
                        point = GeoPoint(-35.0101, 117.8701),
                        osm = OsmId(OsmType.Node, 7006),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "Fast Fuel 24/7"),
                    ),
                )
            assertEquals("wa-ff", ffMatch?.station?.id)

            // Caltex and Ampol are distinct chains in WA and must never match across brand conflicts.
            val caltexNearAmpol =
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/7007",
                        name = "Caltex",
                        point = GeoPoint(-31.9252, 115.9522),
                        osm = OsmId(OsmType.Node, 7007),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "Caltex"),
                    ),
                )
            assertNull(caltexNearAmpol)
        }

    @Test
    fun mexicoCreMatchesRealCountryPolygonsAndPermitteeOrBrandStations() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerBundledSearchAssets()
            val payload =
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
                        {"grade": "petrol87", "price": 23.99, "at": 1798682404},
                        {"grade": "petrol91", "price": 26.49, "at": 1798682404},
                        {"grade": "diesel", "price": 25.89, "at": 1798682404}
                      ]
                    },
                    {
                      "id": "cre-2040",
                      "lat": 25.67123,
                      "lon": -100.31040,
                      "name": "PETROMAX S.A. DE C.V.",
                      "prices": [
                        {"grade": "petrol87", "price": 24.49, "at": 1798682404}
                      ]
                    },
                    {
                      "id": "cre-2041",
                      "lat": 19.38827,
                      "lon": -99.17958,
                      "name": "SERVICIOS GASOLINEROS OXXO GAS S.A. DE C.V.",
                      "prices": [
                        {"grade": "petrol87", "price": 23.89, "at": 1798682404}
                      ]
                    }
                  ]
                }
                """.trimIndent()
            val gz = gzip(payload)
            val sha = gz.toByteString().sha256().hex()
            val meta =
                FuelCountryMeta(
                    country = "mx",
                    sourceName = "Comisión Reguladora de Energía",
                    sourceUrl = "https://www.gob.mx/cre",
                    currency = "MXN",
                    rhythmHours = 24,
                    priceRhythmHours = 168,
                    fetchedAt = 1_798_682_404L,
                    sourceUpdatedAt = 1_798_682_404L,
                    stationCount = 3,
                    file = "mx-${sha.take(8)}.json.gz",
                    sha256 = sha,
                    sizeBytes = gz.size.toLong(),
                )
            val manifest = FuelManifest(version = 1, builtAt = 1_798_682_404L, countries = listOf(meta))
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
                    nowMillis = { 1_798_682_500_000L },
                    io = StandardTestDispatcher(testScheduler),
                )

            assertEquals(
                listOf("mx"),
                repo.countriesForArea(SearchArea(centre = GeoPoint(19.4326, -99.1332), zoom = 12.0, halfDiagonalMeters = 5_000.0)),
            )

            val pemexMatch =
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/473196181",
                        name = "Inn Nueva York",
                        point = GeoPoint(19.38995, -99.17510),
                        osm = OsmId(OsmType.Node, 473196181),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "Pemex", "operator" to "PEMEX"),
                    ),
                )
            assertEquals("cre-2039", pemexMatch?.station?.id)
            assertEquals("MX$23.99/L", pemexMatch?.bestPriceFor(FuelGrade.Petrol87)?.formattedPrice(includeLiterUnit = true))

            val petroSevenMatch =
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/8002",
                        name = "Petro Seven",
                        point = GeoPoint(25.6722, -100.3104),
                        osm = OsmId(OsmType.Node, 8002),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "Petro Seven"),
                    ),
                )
            assertEquals("cre-2040", petroSevenMatch?.station?.id)

            val oxxoMatch =
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/2963402542",
                        name = "Oxxo Georgia",
                        point = GeoPoint(19.3883, -99.1796),
                        osm = OsmId(OsmType.Node, 2963402542),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "Oxxo"),
                    ),
                )
            assertEquals("cre-2041", oxxoMatch?.station?.id)
        }

    @Test
    fun taiwanCpcListPricesResolveViaRealCountryPolygonsAndTagFiltering() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerBundledSearchAssets()
            val now = 1_798_934_400L
            val effectiveAt = 1_798_387_200L
            val twBundle =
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
                    {"grade": "petrol98", "price": 34.7, "at": $effectiveAt}
                  ]
                }
                """.trimIndent()
            val gz = gzip(twBundle)
            val sha = gz.toByteString().sha256().hex()
            val meta =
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
                    file = "tw-${sha.take(8)}.json.gz",
                    sha256 = sha,
                    sizeBytes = gz.size.toLong(),
                )
            val manifest = FuelManifest(version = 1, builtAt = now, countries = listOf(meta))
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
                    nowMillis = { now * 1_000L },
                    io = StandardTestDispatcher(testScheduler),
                )

            assertEquals(
                listOf("tw"),
                repo.countriesForArea(SearchArea(centre = GeoPoint(25.0330, 121.5654), zoom = 12.0, halfDiagonalMeters = 5_000.0)),
            )

            val taipeiMatch =
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/910001",
                        name = "CPC Taipei Station",
                        point = GeoPoint(25.0330, 121.5654),
                        osm = OsmId(OsmType.Node, 910001),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "fuel:octane_92" to "yes", "fuel:octane_95" to "yes"),
                    ),
                )
            assertNotNull(taipeiMatch)
            assertFalse(taipeiMatch.isCountryMax)
            assertTrue(taipeiMatch.isCountryList)
            assertEquals("list:tw", taipeiMatch.station.id)
            assertEquals(listOf(FuelGrade.Petrol92, FuelGrade.Petrol95), taipeiMatch.station.prices.map { it.grade })
            assertEquals("NT$31.20/L", taipeiMatch.bestPriceFor(FuelGrade.Petrol92)?.formattedPrice(includeLiterUnit = true))

            // CPC matched by operator only, while Formosa, Costco, and unbranded stations in Taipei get null.
            assertNotNull(
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/910002",
                        name = "加油站",
                        point = GeoPoint(25.0330, 121.5654),
                        osm = OsmId(OsmType.Node, 910002),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "operator" to "中油"),
                    ),
                ),
            )
            assertNull(
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/910003",
                        name = "Formosa Taipei",
                        point = GeoPoint(25.0330, 121.5654),
                        osm = OsmId(OsmType.Node, 910003),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel", "brand" to "Formosa"),
                    ),
                ),
            )
            assertNull(
                repo.lookupForPlace(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/910004",
                        name = "Petrol station",
                        point = GeoPoint(25.0330, 121.5654),
                        osm = OsmId(OsmType.Node, 910004),
                        source = PlaceSource.Map,
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel"),
                    ),
                ),
            )
        }
}
