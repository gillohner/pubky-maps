package to.pubky.maps.place

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.IOException
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.searchCredits
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.AlongRouteController
import to.pubky.maps.search.AlongRouteSearch
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.CorridorBand
import to.pubky.maps.search.InMemoryRecentSearchStore
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchRanking
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.SourceState
import to.pubky.maps.search.firstRowKey
import to.pubky.maps.search.registerTestSearchAssets
import to.pubky.maps.search.rowDetailsSummary
import kotlin.coroutines.CoroutineContext
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

class ChargerStatusTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private class FakeClock(
        var nowMs: Long,
    ) : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(nowMs)
    }

    private class MemoryDiskCache : ChargerStatusDiskCache {
        var meta: ChargerStatusCacheMeta? = null
        var bytes: ByteArray? = null
        var readMetaCalls: Int = 0
        val writtenServers = mutableListOf<String>()

        override fun readMeta(): ChargerStatusCacheMeta? {
            readMetaCalls++
            return meta
        }

        override fun readFeedBytes(): ByteArray? = bytes

        override fun write(
            bytes: ByteArray,
            meta: ChargerStatusCacheMeta,
        ) {
            this.bytes = bytes
            this.meta = meta
            writtenServers += meta.serverUrl
        }

        override fun writeMeta(meta: ChargerStatusCacheMeta) {
            this.meta = meta
            writtenServers += meta.serverUrl
        }
    }

    private val sampleGeoJson =
        """
        {
          "type": "FeatureCollection",
          "features": [
            {
              "id": "NL-ALL-001",
              "type": "Feature",
              "geometry": { "type": "Point", "coordinates": [4.9000, 52.3700] },
              "properties": {
                "cpo_id": "ALL",
                "address": "Damrak 1",
                "country": "NLD",
                "owner_name": null,
                "last_updated": "2026-12-27T00:10:00Z",
                "operator_name": "Allego",
                "availabilities": [
                  {
                    "total": 2,
                    "available": 1,
                    "power_max": 180000.0,
                    "power_type": "DC",
                    "tariff_ids": ["t1"],
                    "connector_type": "IEC_62196_T2_COMBO",
                    "connector_format": "CABLE"
                  },
                  {
                    "total": 2,
                    "available": 0,
                    "power_max": 22080.0,
                    "power_type": "AC3",
                    "tariff_ids": ["t2"],
                    "connector_type": "IEC_62196_T2",
                    "connector_format": "SOCKET"
                  },
                  {
                    "total": 2,
                    "available": 2,
                    "power_max": 22080.0,
                    "power_type": "AC3",
                    "tariff_ids": ["t3"],
                    "connector_type": "IEC_62196_T2",
                    "connector_format": "SOCKET"
                  }
                ]
              }
            },
            {
              "id": "NL-FAS-002",
              "type": "Feature",
              "geometry": { "type": "Point", "coordinates": [4.9050, 52.3710] },
              "properties": {
                "operator_name": "Fastned",
                "address": "Prins Hendrikkade 5",
                "last_updated": "2026-12-27T00:15:00Z",
                "availabilities": [
                  {
                    "total": 4,
                    "available": 0,
                    "power_max": 300000.0,
                    "connector_type": "IEC_62196_T2_COMBO",
                    "connector_format": "CABLE"
                  },
                  {
                    "total": 2,
                    "available": 1,
                    "power_max": 22000.0,
                    "connector_type": "IEC_62196_T2",
                    "connector_format": "CABLE"
                  }
                ]
              }
            }
          ]
        }
        """.trimIndent()

    private fun amsterdamPoint() = GeoPoint(52.3700, 4.9000)

    private fun amsterdamArea() =
        SearchArea(
            centre = amsterdamPoint(),
            zoom = 14.0,
            halfDiagonalMeters = 1500.0,
            view = GeoBox(west = 4.88, south = 52.36, east = 4.92, north = 52.38),
        )

    private fun countryLookup(point: GeoPoint): String? =
        when {
            point.lat in 50.7..53.7 && point.lon in 3.3..7.3 -> "NL"
            point.lat in 47.0..47.6 && point.lon in 8.0..9.0 -> "CH"
            else -> "DE"
        }

    @Test
    fun streamingParserAggregatesConnectorsClampsCountsAndRejectsInvalidJson() {
        val nowMs = 1_798_330_200_000L
        val index =
            parseNdwChargerGeoJsonStream(
                Buffer().writeUtf8(sampleGeoJson),
                fetchedAtMs = nowMs,
                sourceName = "NDW Open Data",
                sourceUrl = "https://opendata.ndw.nu",
            )
        assertEquals(2, index.stations.size)
        val first = index.stations[0]
        assertEquals("NL-ALL-001", first.stationId)
        assertEquals("Allego", first.operator)
        assertEquals("Damrak 1", first.address)
        // Two identical Type 2 22.1 kW tariff rows merged into 4 total, 2 available; CCS 180 kW sorted first.
        assertEquals(2, first.connectors.size)
        assertEquals("type2_combo", first.connectors[0].plugKey)
        assertEquals("CCS 180 kW", first.connectors[0].plugText())
        assertEquals("1 of 2 available", first.connectors[0].availabilityText())
        assertEquals("type2", first.connectors[1].plugKey)
        assertEquals(4, first.connectors[1].total)
        assertEquals(2, first.connectors[1].available)
        assertEquals(3, first.availableCount)
        assertEquals(6, first.totalCount)
        assertEquals("3 of 6 available", first.availabilitySummaryText())
        assertFalse(first.isOld(nowMs + 10 * 60_000L))
        assertTrue(first.isOld(nowMs + 31 * 60_000L))

        val second = index.stations[1]
        assertEquals("type2_cable", second.connectors[1].plugKey)
        assertTrue(second.matchesFilter("type2_cable", null, availableOnly = true))
        assertFalse(second.matchesFilter("type2_combo", null, availableOnly = true))
        assertTrue(second.matchesFilter("type2_combo", 300, availableOnly = false))

        assertFailsWith<IOException> {
            parseNdwChargerGeoJsonStream(Buffer().writeUtf8("<html>error</html>"), fetchedAtMs = nowMs)
        }

        // Non-Point geometries (including coordinates before type) are skipped without failing the feed.
        val withPolygon =
            """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "id": "POLY-1",
                  "type": "Feature",
                  "geometry": { "coordinates": [[[4.9, 52.3], [4.91, 52.3], [4.91, 52.31], [4.9, 52.3]]], "type": "Polygon" },
                  "properties": { "availabilities": [{ "total": 2, "available": 1 }] }
                },
                {
                  "id": "NL-OK-1",
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [4.9001, 52.3701] },
                  "properties": {
                    "cpo_id": "ALL",
                    "operator_name": "Allego",
                    "availabilities": [{ "total": 2, "available": 2, "connector_type": "IEC_62196_T2_COMBO", "power_max": 150000 }]
                  }
                }
              ]
            }
            """.trimIndent()
        val polygonFiltered = parseNdwChargerGeoJsonStream(Buffer().writeUtf8(withPolygon), fetchedAtMs = nowMs)
        assertEquals(listOf("NL-OK-1"), polygonFiltered.stations.map { it.stationId })
    }

    @Test
    fun operatorAliasesAndDistanceLimitsPreventFalseMatches() {
        val index = parseNdwChargerGeoJsonStream(Buffer().writeUtf8(sampleGeoJson), fetchedAtMs = 1000L)
        val nearAllegoAlias =
            OsmChargerCandidate(
                key = "osm:1",
                point = GeoPoint(52.3706, 4.9000), // ~67 m north, within 120 m brand radius
                operator = "Allego B.V.",
            )
        val conflictingOperator =
            OsmChargerCandidate(
                key = "osm:2",
                point = GeoPoint(52.3703, 4.9000), // ~33 m north, > 15 m conflict cap
                operator = "Vattenfall",
            )
        val duplicateOsm =
            OsmChargerCandidate(
                key = "osm:3",
                point = GeoPoint(52.37005, 4.9000), // ~5 m away, closer than osm:1
                operator = "Allego",
            )
        val result =
            matchChargers(
                candidates = listOf(nearAllegoAlias, conflictingOperator, duplicateOsm),
                index = index,
                box = GeoBox(west = 4.88, south = 52.36, east = 4.92, north = 52.38),
            )
        // Greedy 1-to-1: osm:3 wins NL-ALL-001; osm:1 cannot double-claim it; osm:2 conflicts; NL-FAS-002 is unmatched.
        assertEquals("NL-ALL-001", result.matchedByOsmKey["osm:3"]?.stationId)
        assertNull(result.matchedByOsmKey["osm:1"])
        assertNull(result.matchedByOsmKey["osm:2"])
        assertEquals(listOf("NL-FAS-002"), result.unmatchedStations.map { it.stationId })

        assertEquals("vattenfall", normalizeChargerOperator("Nuon"))
        assertEquals("shell recharge", normalizeChargerOperator("The New Motion"))
    }

    @Test
    fun repositorySkipsNonNetherlandsCachesTtlRevalidatesAndHandlesOfflineAnd429() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val clock = FakeClock(1_000_000L)
            val cache = MemoryDiskCache()
            var offline = false
            var fetches = 0
            val seenEtags = mutableListOf<String?>()
            val defaultServer = ServerDefaults.lists[Service.ChargerStatus].first()
            var nextResponse: (String?) -> SourceAnswer<ChargerFeedResponse> = {
                SourceAnswer.Answered(
                    ChargerFeedResponse.Body(
                        bytes = sampleGeoJson.encodeToByteArray(),
                        server = defaultServer,
                        etag = "\"v1\"",
                    ),
                    server = defaultServer.url,
                )
            }
            val repo =
                ChargerStatusRepository(
                    source =
                        object : ChargerStatusSource {
                            override suspend fun fetchFeed(
                                servers: List<ServerEntry>,
                                cached: ChargerStatusCacheMeta?,
                            ): SourceAnswer<ChargerFeedResponse> {
                                fetches++
                                seenEtags += cached?.etag
                                return nextResponse(cached?.etag)
                            }
                        },
                    cache = cache,
                    servers = { ServerDefaults.lists[Service.ChargerStatus] },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    offlineMode = { offline },
                    clock = clock,
                    io = dispatcher,
                    work = dispatcher,
                    countryOf = ::countryLookup,
                )

            // Zurich does not fetch NL data.
            val chRes =
                repo.loadIndexForArea(
                    SearchArea(GeoPoint(47.37, 8.54), 14.0, 1000.0, GeoBox(8.5, 47.35, 8.56, 47.39)),
                )
            assertNull(chRes.index)
            assertFalse(chRes.failed)
            assertEquals(0, fetches)

            // Amsterdam fetches once and caches for 5 minutes.
            val first = repo.loadIndexForArea(amsterdamArea())
            assertNotNull(first.index)
            assertEquals(1, fetches)
            assertEquals(listOf<String?>(null), seenEtags)

            clock.nowMs += 60_000L
            val second = repo.loadIndexForArea(amsterdamArea())
            assertNotNull(second.index)
            assertEquals(1, fetches)

            // Past TTL: sends ETag and updates fetchedAtMs on 304 Not Modified without re-downloading.
            clock.nowMs += 5 * 60_000L
            nextResponse = {
                SourceAnswer.Answered(
                    ChargerFeedResponse.NotModified(
                        server = defaultServer,
                        etag = "\"v2\"",
                    ),
                    server = defaultServer.url,
                )
            }
            val third = repo.loadIndexForArea(amsterdamArea())
            assertEquals(2, fetches)
            assertEquals("\"v1\"", seenEtags[1])
            assertEquals(clock.nowMs, third.index?.fetchedAtMs)

            // Unreachable / 429 enters cooldown and keeps cached data without failing.
            clock.nowMs += 6 * 60_000L
            nextResponse = { SourceAnswer.Unreachable }
            val fourth = repo.loadIndexForArea(amsterdamArea())
            assertEquals(3, fetches)
            assertFalse(fourth.failed)
            assertNotNull(fourth.index)
            clock.nowMs += 30_000L
            repo.loadIndexForArea(amsterdamArea())
            assertEquals(3, fetches)

            // Offline mode skips network and still serves disk cache.
            offline = true
            clock.nowMs += 20 * 60_000L
            val fifth = repo.loadIndexForArea(amsterdamArea())
            assertEquals(3, fetches)
            assertNotNull(fifth.index)
            assertFalse(fifth.failed)
        }

    @Test
    fun searchControllerEnrichesChargersAndFiltersAvailableNowLocally() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val index = parseNdwChargerGeoJsonStream(Buffer().writeUtf8(sampleGeoJson), fetchedAtMs = 10_000L)
            var overpassCalls = 0
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Answered(emptyList(), "https://photon.test")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.test")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        overpassCalls++
                        return SourceAnswer.Answered(
                            listOf(
                                OfflinePlace(
                                    osm = OsmId(OsmType.Node, 9001L),
                                    name = "Allego Damrak",
                                    point = GeoPoint(52.3701, 4.9001),
                                    key = "amenity",
                                    value = "charging_station",
                                    category = "Charging station",
                                    facts = mapOf("amenity" to "charging_station", "operator" to "Allego"),
                                    askedPlugs = true,
                                ),
                            ),
                            "https://overpass.test",
                        )
                    }
                }
            val lookup =
                object : ChargerStatusLookup {
                    override suspend fun touchesSupportedCountry(area: SearchArea): Boolean = true

                    override suspend fun touchesSupportedCountry(points: List<GeoPoint>): Boolean = true

                    override suspend fun loadIndexForArea(area: SearchArea): ChargerStatusLoadResult = ChargerStatusLoadResult(index)

                    override suspend fun loadIndexForPoints(points: List<GeoPoint>): ChargerStatusLoadResult =
                        ChargerStatusLoadResult(index)

                    override suspend fun lookupForPlace(
                        place: PlaceRef,
                        facts: Map<String, String>?,
                    ): LiveChargerStatus? = null
                }
            val controller =
                SearchController(
                    search = search,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    chargerStatus = lookup,
                    io = dispatcher,
                )
            controller.onQueryChange("charging", amsterdamArea())
            controller.submit(amsterdamArea())
            testScheduler.advanceUntilIdle()

            val state = controller.state.value
            assertEquals(1, overpassCalls)
            assertEquals(2, state.listed.size)
            assertTrue(state.offersAvailableChargerFilter)
            val matchedRow = state.listed.first()
            assertEquals("Allego Damrak", matchedRow.place.name)
            assertEquals("3 of 6 available", matchedRow.chargerStatus?.availabilitySummaryText())
            // Missing OSM socket:* tags are enriched from NDW instead of showing "Plug not known".
            assertEquals(
                "2× CCS 180 kW, 4× Type 2 22.1 kW",
                matchedRow.rowDetailsSummary(includeMissingPlug = true, unit = DistanceUnit.Kilometres),
            )

            // Filtering CCS + Available now keeps Allego (1 CCS free) and drops Fastned (0 CCS free) locally.
            controller.setChargerPlug("type2_combo")
            controller.setAvailableOnly(true)
            assertEquals(1, overpassCalls)
            assertEquals(
                listOf("Allego Damrak"),
                controller.state.value.listed
                    .map { it.place.name },
            )
        }

    @Test
    fun alongRouteAndPlacePageControllerLoadLiveChargerStatus() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val index = parseNdwChargerGeoJsonStream(Buffer().writeUtf8(sampleGeoJson), fetchedAtMs = 10_000L)
            val lookup =
                object : ChargerStatusLookup {
                    override suspend fun touchesSupportedCountry(area: SearchArea): Boolean = true

                    override suspend fun touchesSupportedCountry(points: List<GeoPoint>): Boolean = true

                    override suspend fun loadIndexForArea(area: SearchArea): ChargerStatusLoadResult = ChargerStatusLoadResult(index)

                    override suspend fun loadIndexForPoints(points: List<GeoPoint>): ChargerStatusLoadResult =
                        ChargerStatusLoadResult(index)

                    override suspend fun lookupForPlace(
                        place: PlaceRef,
                        facts: Map<String, String>?,
                    ): LiveChargerStatus? = index.stations.firstOrNull { it.stationId == "NL-ALL-001" }
                }
            val alongSearch =
                AlongRouteSearch(
                    placeSearch =
                        object : PlaceSearch {
                            override suspend fun photon(
                                query: String,
                                area: SearchArea,
                                within: GeoBox?,
                            ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Answered(emptyList(), "https://photon.test")

                            override suspend fun pinakes(
                                query: String,
                                area: SearchArea,
                                viewer: String?,
                                within: GeoBox?,
                                filters: SearchFilters,
                            ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.test")

                            override suspend fun overpassCorridor(
                                category: SearchCategory,
                                bands: List<CorridorBand>,
                                box: GeoBox,
                                centre: GeoPoint,
                            ): SourceAnswer<List<OfflinePlace>> =
                                SourceAnswer.Answered(
                                    listOf(
                                        OfflinePlace(
                                            osm = OsmId(OsmType.Node, 9001L),
                                            name = "Allego Damrak",
                                            point = GeoPoint(52.3701, 4.9001),
                                            key = "amenity",
                                            value = "charging_station",
                                            category = "Charging station",
                                            facts = mapOf("amenity" to "charging_station", "operator" to "Allego"),
                                        ),
                                    ),
                                    "https://overpass.test",
                                )
                        },
                    chargerStatus = lookup,
                    io = dispatcher,
                )
            val route = Route(points = listOf(amsterdamPoint(), GeoPoint(52.39, 4.92)), seconds = 300.0, meters = 3000.0)
            val alongController = AlongRouteController(alongSearch, detourSeconds = { listOf(60.0) }, scope = this)
            alongController.pickTile(
                AlongRouteTile.Charging,
                Directions(
                    placeUri = "osm:node/1",
                    place = GeoPoint(52.39, 4.92),
                    mode = TravelMode.Car,
                    position = amsterdamPoint(),
                    status = RouteStatus.Found(route, "https://valhalla.test"),
                    guiding = true,
                    progress =
                        RouteProgress(
                            segment = 0,
                            along = 0.0,
                            offBy = 0.0,
                            offRoute = false,
                            arrived = false,
                            nextStep = null,
                            toNextStep = 3000.0,
                            metersLeft = 3000.0,
                            secondsLeft = 300.0,
                            ahead = 0.0,
                        ),
                ),
            )
            testScheduler.advanceUntilIdle()
            assertEquals(
                "3 of 6 available",
                alongController.state.value.results
                    .single()
                    .result.chargerStatus
                    ?.availabilitySummaryText(),
            )

            var pinakesCalls = 0
            val data =
                object : PlaceData by FakePlaceData() {
                    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> {
                        pinakesCalls++
                        return SourceAnswer.Answered(null, "https://pinakes.test")
                    }
                }
            val pageController = PlacePageController(data, cache = null, scope = this, io = dispatcher, chargerStatus = lookup)
            val standalone = index.stations.first().toStandalonePlaceRef()
            pageController.open(standalone)
            testScheduler.advanceUntilIdle()
            assertEquals(0, pinakesCalls)
            assertEquals(
                "NL-ALL-001",
                pageController.state.value
                    ?.chargerStatus
                    ?.stationId,
            )

            val osmCharger =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9001",
                    name = "Allego Damrak",
                    point = GeoPoint(52.3701, 4.9001),
                    osm = OsmId(OsmType.Node, 9001L),
                    source = PlaceSource.Map,
                    category = "Charging station",
                    facts = mapOf("amenity" to "charging_station", "operator" to "Allego"),
                )
            pageController.open(osmCharger)
            testScheduler.advanceUntilIdle()
            assertEquals(1, pinakesCalls)
            assertEquals(
                "NL-ALL-001",
                pageController.state.value
                    ?.chargerStatus
                    ?.stationId,
            )
        }

    @Test
    fun corruptDiskCacheIgnoresStaleEtagAndRowDetailsSummaryPreservesOsmFields() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val cache = MemoryDiskCache()
            // Pre-populate stale metadata with corrupt/missing feed bytes so conditional 304 cannot be requested.
            cache.write(
                "not json".encodeToByteArray(),
                ChargerStatusCacheMeta(
                    fetchedAtMs = 500_000L,
                    serverUrl = ServerDefaults.lists[Service.ChargerStatus].first().url,
                    sourceName = ServerDefaults.ndwChargers.chipLabel ?: ServerDefaults.ndwChargers.label,
                    sourceUrl = ServerDefaults.ndwChargers.url,
                    etag = "\"stale-etag\"",
                ),
            )
            val seenEtags = mutableListOf<String?>()
            val defaultServer = ServerDefaults.lists[Service.ChargerStatus].first()
            val repo =
                ChargerStatusRepository(
                    source =
                        object : ChargerStatusSource {
                            override suspend fun fetchFeed(
                                servers: List<ServerEntry>,
                                cached: ChargerStatusCacheMeta?,
                            ): SourceAnswer<ChargerFeedResponse> {
                                seenEtags += cached?.etag
                                return SourceAnswer.Answered(
                                    ChargerFeedResponse.Body(
                                        bytes = sampleGeoJson.encodeToByteArray(),
                                        server = defaultServer,
                                        etag = "\"fresh\"",
                                    ),
                                    server = defaultServer.url,
                                )
                            }
                        },
                    cache = cache,
                    servers = { ServerDefaults.lists[Service.ChargerStatus] },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    offlineMode = { false },
                    clock = FakeClock(1_000_000L),
                    io = dispatcher,
                    work = dispatcher,
                    countryOf = ::countryLookup,
                )
            val res = repo.loadIndexForArea(amsterdamArea())
            assertNotNull(res.index)
            assertEquals(listOf<String?>(null), seenEtags)

            val enriched =
                SearchResult(
                    place =
                        PlaceRef(
                            uri = "https://www.openstreetmap.org/node/9001",
                            name = "Camper Charger",
                            point = amsterdamPoint(),
                            osm = OsmId(OsmType.Node, 9001L),
                            source = PlaceSource.Map,
                            category = "Charging station",
                        ),
                    kind = PlaceKind.Fuel,
                    osmDetails =
                        OsmDetails.from(
                            mapOf(
                                "amenity" to "charging_station",
                                "motorhome" to "yes",
                                "fee" to "yes",
                            ),
                        ),
                    chargerStatus = res.index.stations.first(),
                )
            val summary = enriched.rowDetailsSummary(includeMissingPlug = true, unit = DistanceUnit.Kilometres)
            assertNotNull(summary)
            assertTrue(summary.contains("Paid"))
            assertTrue(summary.contains("CCS 180 kW"))
        }

    @Test
    fun spatialQueryExaminesLocalStationsAndMatchesOnceAcrossFilterToggles() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val stations =
                buildList {
                    // 120 stations in Amsterdam
                    repeat(120) { i ->
                        add(
                            LiveChargerStatus(
                                stationId = "NL-AMS-$i",
                                point = GeoPoint(52.365 + (i % 12) * 0.0008, 4.890 + (i / 12) * 0.0012),
                                operator = if (i % 2 == 0) "Allego" else "Vattenfall InCharge",
                                connectors =
                                    listOf(
                                        ChargerConnectorAvailability("type2_combo", "CCS", total = 2, available = 1, powerKw = 150.0),
                                    ),
                                fetchedAtMs = 10_000L,
                            ),
                        )
                    }
                    // 1,800 stations across Utrecht, Rotterdam, Eindhoven, Groningen (outside Amsterdam view)
                    repeat(1_800) { i ->
                        val baseLat = 51.40 + (i % 30) * 0.05
                        val baseLon = 4.40 + (i / 30) * 0.025
                        add(
                            LiveChargerStatus(
                                stationId = "NL-OTHER-$i",
                                point = GeoPoint(baseLat, baseLon),
                                operator = "Fastned",
                                connectors =
                                    listOf(
                                        ChargerConnectorAvailability("type2_combo", "CCS", total = 4, available = 2, powerKw = 300.0),
                                    ),
                                fetchedAtMs = 10_000L,
                            ),
                        )
                    }
                }
            val index =
                ChargerStatusIndex(stations, fetchedAtMs = 10_000L, sourceName = "NDW Open Data", sourceUrl = "https://opendata.ndw.nu")
            val matchExaminedCounts = mutableListOf<Int>()
            val amsView = GeoBox(west = 4.888, south = 52.363, east = 4.906, north = 52.376)
            val area = SearchArea(GeoPoint(52.370, 4.897), zoom = 14.0, halfDiagonalMeters = 750.0, view = amsView)
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Answered(emptyList(), "https://photon.test")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.test")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> =
                        SourceAnswer.Answered(
                            listOf(
                                OfflinePlace(
                                    osm = OsmId(OsmType.Node, 9001L),
                                    name = "Allego Center",
                                    point = GeoPoint(52.365, 4.890),
                                    key = "amenity",
                                    value = "charging_station",
                                    category = "Charging station",
                                    facts = mapOf("amenity" to "charging_station", "operator" to "Allego"),
                                    askedPlugs = true,
                                ),
                            ),
                            "https://overpass.test",
                        )
                }
            val lookup =
                object : ChargerStatusLookup {
                    override suspend fun touchesSupportedCountry(area: SearchArea): Boolean = true

                    override suspend fun touchesSupportedCountry(points: List<GeoPoint>): Boolean = true

                    override suspend fun loadIndexForArea(area: SearchArea): ChargerStatusLoadResult = ChargerStatusLoadResult(index)

                    override suspend fun loadIndexForPoints(points: List<GeoPoint>): ChargerStatusLoadResult =
                        ChargerStatusLoadResult(index)

                    override suspend fun lookupForPlace(
                        place: PlaceRef,
                        facts: Map<String, String>?,
                    ): LiveChargerStatus? = null
                }
            val controller =
                SearchController(
                    search = search,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    chargerStatus = lookup,
                    io = dispatcher,
                    onChargerMatch = { examined -> matchExaminedCounts += examined },
                )
            controller.onQueryChange("charging", area)
            controller.submit(area)
            testScheduler.advanceUntilIdle()

            assertEquals(1, matchExaminedCounts.size)
            assertTrue(
                matchExaminedCounts.single() < 300,
                "Expected < 300 stations examined in Amsterdam, got ${matchExaminedCounts.single()}",
            )

            // Toggling Available now + Plug reuses precomputed matches without re-running matchChargers.
            controller.setAvailableOnly(true)
            controller.setChargerPlug("type2_combo")
            assertEquals(1, matchExaminedCounts.size)
            assertTrue(
                controller.state.value.listed
                    .isNotEmpty(),
            )
        }

    @Test
    fun differingOperatorsRejectBesideSecondCandidateAndUnbrandedRequiresSingle60mStation() {
        val basePoint = GeoPoint(52.3700, 4.9000)
        // Differing known operators <= 15 m match ONLY when no 2nd candidate lies within 60 m.
        val isolatedNdw =
            LiveChargerStatus(
                stationId = "NL-VLN-1",
                point = basePoint,
                operator = "Velian",
                connectors = listOf(ChargerConnectorAvailability("type2", "Type 2", total = 2, available = 1)),
                fetchedAtMs = 1L,
            )
        val osmConflict = OsmChargerCandidate("osm:1", GeoPoint(52.37005, 4.9000), name = "Equans", operator = "Equans")
        val isolatedMatch = matchChargers(listOf(osmConflict), ChargerStatusIndex(listOf(isolatedNdw), 1L, "NDW", "https://ndw.nu"))
        assertEquals("NL-VLN-1", isolatedMatch.matchedByOsmKey["osm:1"]?.stationId)

        // Adding a 2nd unclaimed OSM candidate 30 m away blocks the differing-operator match.
        val secondOsm = OsmChargerCandidate("osm:2", GeoPoint(52.37027, 4.9000), name = "Other", operator = "OtherOp")
        val besideOsmMatch =
            matchChargers(listOf(osmConflict, secondOsm), ChargerStatusIndex(listOf(isolatedNdw), 1L, "NDW", "https://ndw.nu"))
        assertNull(besideOsmMatch.matchedByOsmKey["osm:1"])

        // Adding a 2nd unclaimed NDW station 40 m away also blocks the differing-operator match.
        val secondNdw =
            LiveChargerStatus(
                stationId = "NL-ALL-2",
                point = GeoPoint(52.37035, 4.9000),
                operator = "Allego",
                connectors = listOf(ChargerConnectorAvailability("type2", "Type 2", total = 2, available = 2)),
                fetchedAtMs = 1L,
            )
        val besideNdwMatch =
            matchChargers(
                listOf(osmConflict),
                ChargerStatusIndex(listOf(isolatedNdw, secondNdw), 1L, "NDW", "https://ndw.nu"),
            )
        assertNull(besideNdwMatch.matchedByOsmKey["osm:1"])

        // Missing operator on either side within 60 m is rejected when 2 unclaimed official stations lie in 60 m.
        val unbrandedOsm = OsmChargerCandidate("osm:u", GeoPoint(52.37005, 4.9000), name = "Charging station")
        val unbrandedTwoOfficial =
            matchChargers(
                listOf(unbrandedOsm),
                ChargerStatusIndex(listOf(isolatedNdw, secondNdw), 1L, "NDW", "https://ndw.nu"),
            )
        assertNull(unbrandedTwoOfficial.matchedByOsmKey["osm:u"])

        // Single official station within 60 m still matches unbranded OSM station.
        val unbrandedSingle =
            matchChargers(
                listOf(unbrandedOsm),
                ChargerStatusIndex(listOf(isolatedNdw), 1L, "NDW", "https://ndw.nu"),
            )
        assertEquals("NL-VLN-1", unbrandedSingle.matchedByOsmKey["osm:u"]?.stationId)

        // Missing explicit standalone stationId returns null instead of claiming a neighbor NDW station.
        assertNull(
            matchSingleCharger(
                point = basePoint,
                name = "Removed NDW",
                stationId = "NL-REMOVED-999",
                index = ChargerStatusIndex(listOf(isolatedNdw), 1L, "NDW", "https://ndw.nu"),
            ),
        )
    }

    @Test
    fun placePage1To1AndCarriedSearchStatusPreventNeighborMisattribution() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val cache = MemoryDiskCache()
            val index = parseNdwChargerGeoJsonStream(Buffer().writeUtf8(sampleGeoJson), fetchedAtMs = 10_000L)
            val defaultServer = ServerDefaults.lists[Service.ChargerStatus].first()
            val gzBytes = sampleGeoJson.encodeToByteArray()
            val allegoPoint = GeoPoint(52.3701, 4.9001)
            val neighborPoint = GeoPoint(52.37008, 4.90005)
            val repo =
                ChargerStatusRepository(
                    source =
                        object : ChargerStatusSource {
                            override suspend fun fetchFeed(
                                servers: List<ServerEntry>,
                                cached: ChargerStatusCacheMeta?,
                            ): SourceAnswer<ChargerFeedResponse> =
                                SourceAnswer.Answered(ChargerFeedResponse.Body(gzBytes, defaultServer), defaultServer.url)
                        },
                    cache = cache,
                    servers = { listOf(defaultServer) },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    clock = FakeClock(10_000L),
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                    nearbyOsmChargers = {
                        listOf(
                            OsmChargerCandidate(
                                key = "https://www.openstreetmap.org/node/9001",
                                point = allegoPoint,
                                name = "Allego Damrak",
                                operator = "Allego",
                            ),
                            OsmChargerCandidate(
                                key = "https://www.openstreetmap.org/node/9002",
                                point = neighborPoint,
                                name = "Neighbor Bay",
                                operator = "Ecotap",
                            ),
                        )
                    },
                )
            val neighborRef =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9002",
                    name = "Neighbor Bay",
                    point = neighborPoint,
                    osm = OsmId(OsmType.Node, 9002L),
                    source = PlaceSource.Map,
                    category = "Charging station",
                    facts = mapOf("amenity" to "charging_station", "operator" to "Ecotap"),
                )
            // Even when opening the Place Page directly, Allego claims NL-ALL-001 1-to-1 so Ecotap stays null.
            assertNull(repo.lookupForPlace(neighborRef))

            val allegoRef =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9001",
                    name = "Allego Damrak",
                    point = allegoPoint,
                    osm = OsmId(OsmType.Node, 9001L),
                    source = PlaceSource.Map,
                    category = "Charging station",
                    facts = mapOf("amenity" to "charging_station", "operator" to "Allego"),
                )
            assertEquals("NL-ALL-001", repo.lookupForPlace(allegoRef)?.stationId)

            // When search already resolved a neighbor as unmatched (chargerStatusResolved = true, status = null),
            // PlacePageController preserves that decision without calling lookupForPlace.
            var placeLookups = 0
            val fallbackLookup =
                object : ChargerStatusLookup {
                    override suspend fun touchesSupportedCountry(area: SearchArea): Boolean = true

                    override suspend fun touchesSupportedCountry(points: List<GeoPoint>): Boolean = true

                    override suspend fun loadIndexForArea(area: SearchArea): ChargerStatusLoadResult = ChargerStatusLoadResult(index)

                    override suspend fun loadIndexForPoints(points: List<GeoPoint>): ChargerStatusLoadResult =
                        ChargerStatusLoadResult(index)

                    override suspend fun lookupForPlace(
                        place: PlaceRef,
                        facts: Map<String, String>?,
                    ): LiveChargerStatus? {
                        placeLookups++
                        return index.stations.first()
                    }
                }
            val data = object : PlaceData by FakePlaceData() {}
            val pages = PlacePageController(data, cache = null, scope = this, io = dispatcher, chargerStatus = fallbackLookup)
            pages.open(neighborRef, initialChargerStatus = null, chargerStatusResolved = true)
            testScheduler.advanceUntilIdle()
            assertEquals(0, placeLookups)
            assertNull(pages.state.value?.chargerStatus)
        }

    @Test
    fun availableNowPlusPlugExcludesOsmRuledOutStationsFromUnknown() {
        val ams = amsterdamArea()
        val withLiveCcs =
            OfflinePlace(
                osm = OsmId(OsmType.Node, 1L),
                name = "Live CCS",
                point = GeoPoint(52.3701, 4.9001),
                key = "amenity",
                value = "charging_station",
                category = "Charging station",
                facts = mapOf("amenity" to "charging_station", "operator" to "Allego", "socket:type2_combo" to "2"),
            )
        val osmRuledOutChademo =
            OfflinePlace(
                osm = OsmId(OsmType.Node, 2L),
                name = "Ruled Out CHAdeMO",
                point = GeoPoint(52.3720, 4.9020),
                key = "amenity",
                value = "charging_station",
                category = "Charging station",
                facts = mapOf("amenity" to "charging_station", "socket:chademo" to "2"),
            )
        val osmKnownCcsNoLive =
            OfflinePlace(
                osm = OsmId(OsmType.Node, 3L),
                name = "Known CCS No Live",
                point = GeoPoint(52.3730, 4.9030),
                key = "amenity",
                value = "charging_station",
                category = "Charging station",
                facts = mapOf("amenity" to "charging_station", "socket:type2_combo" to "2"),
            )
        val noPlugNoLive =
            OfflinePlace(
                osm = OsmId(OsmType.Node, 4L),
                name = "Untagged Charger",
                point = GeoPoint(52.3740, 4.9040),
                key = "amenity",
                value = "charging_station",
                category = "Charging station",
                facts = mapOf("amenity" to "charging_station"),
            )
        val index =
            ChargerStatusIndex(
                listOf(
                    LiveChargerStatus(
                        stationId = "NL-LIVE-1",
                        point = GeoPoint(52.3701, 4.9001),
                        operator = "Allego",
                        connectors = listOf(ChargerConnectorAvailability("type2_combo", "CCS", total = 2, available = 1, powerKw = 150.0)),
                        fetchedAtMs = 1L,
                    ),
                ),
                fetchedAtMs = 1L,
                sourceName = "NDW Open Data",
                sourceUrl = "https://opendata.ndw.nu",
            )
        val category = SearchCategory(tags = listOf(OsmTag("amenity", "charging_station")), kind = PlaceKind.Fuel, allowsUnnamed = true)

        // Known CCS without live status alone -> only lacks live status (unknownHasMissingPlugPower == false)
        val rankedKnownCcs =
            SearchRanking.rankWithMeta(
                query = "charging",
                area = ams,
                photon = emptyList(),
                pinakes = emptyList(),
                category = category,
                overpass = listOf(withLiveCcs, osmRuledOutChademo, osmKnownCcsNoLive),
                filters = SearchFilters(chargerPlug = "type2_combo", availableOnly = true),
                chargerIndex = index,
            )
        assertEquals(listOf("Live CCS"), rankedKnownCcs.results.map { it.place.name })
        assertEquals(1, rankedKnownCcs.unknownChargerCount)
        assertFalse(rankedKnownCcs.unknownHasMissingPlugPower)

        // Verify revealing unknown omits Ruled Out CHAdeMO completely.
        val revealed =
            SearchRanking.rankWithMeta(
                query = "charging",
                area = ams,
                photon = emptyList(),
                pinakes = emptyList(),
                category = category,
                overpass = listOf(withLiveCcs, osmRuledOutChademo, osmKnownCcsNoLive, noPlugNoLive),
                filters = SearchFilters(chargerPlug = "type2_combo", availableOnly = true),
                showUnknownChargers = true,
                chargerIndex = index,
            )
        val revealedNames = revealed.results.map { it.place.name }
        assertTrue("Known CCS No Live" in revealedNames)
        assertTrue("Untagged Charger" in revealedNames)
        assertFalse("Ruled Out CHAdeMO" in revealedNames)

        val rankedMixed =
            SearchRanking.rankWithMeta(
                query = "charging",
                area = ams,
                photon = emptyList(),
                pinakes = emptyList(),
                category = category,
                overpass = listOf(withLiveCcs, osmKnownCcsNoLive, noPlugNoLive),
                filters = SearchFilters(chargerPlug = "type2_combo", availableOnly = true),
                chargerIndex = index,
            )
        assertEquals(2, rankedMixed.unknownChargerCount)
        assertTrue(rankedMixed.unknownHasMissingPlugPower)
    }

    @Test
    fun meteredTtlHotCacheAndOfflineSkipReadMetaAndTrimMemoryReloadsFromDisk() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val clock = FakeClock(1_000_000L)
            var offline = false
            var metered = true
            var fetches = 0
            val defaultServer = ServerDefaults.lists[Service.ChargerStatus].first()
            val cache = MemoryDiskCache()
            val repo =
                ChargerStatusRepository(
                    source =
                        object : ChargerStatusSource {
                            override suspend fun fetchFeed(
                                servers: List<ServerEntry>,
                                cached: ChargerStatusCacheMeta?,
                            ): SourceAnswer<ChargerFeedResponse> {
                                fetches++
                                return if (fetches == 1) {
                                    SourceAnswer.Answered(
                                        ChargerFeedResponse.Body(sampleGeoJson.encodeToByteArray(), defaultServer, etag = "\"v1\""),
                                        defaultServer.url,
                                    )
                                } else {
                                    SourceAnswer.Answered(
                                        ChargerFeedResponse.NotModified(defaultServer, etag = "\"v1\""),
                                        defaultServer.url,
                                    )
                                }
                            }
                        },
                    cache = cache,
                    servers = { listOf(defaultServer) },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    offlineMode = { offline },
                    isMetered = { metered },
                    clock = clock,
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                )

            assertNotNull(repo.loadIndexForArea(amsterdamArea()).index)
            assertEquals(1, fetches)
            val metaAfterColdStart = cache.readMetaCalls

            // At +10 min on metered (15 min TTL), memory cache is hot and never touches readMeta().
            clock.nowMs += 10 * 60_000L
            assertNotNull(repo.loadIndexForArea(amsterdamArea()).index)
            assertEquals(1, fetches)
            assertEquals(metaAfterColdStart, cache.readMetaCalls)

            // At +16 min (past 15 min metered TTL), revalidates once with 304 in O(1).
            clock.nowMs += 6 * 60_000L
            val revalidated = repo.loadIndexForArea(amsterdamArea()).index
            assertEquals(2, fetches)
            assertEquals(2, revalidated?.size)
            assertEquals(clock.nowMs, revalidated?.fetchedAtMs)

            // Switch to Wi-Fi (unmetered, 5 min TTL): +6 min triggers 304 refresh.
            metered = false
            clock.nowMs += 6 * 60_000L
            assertNotNull(repo.loadIndexForArea(amsterdamArea()).index)
            assertEquals(3, fetches)

            // Offline hit skips readMeta() and fetches when index is in memory.
            offline = true
            clock.nowMs += 20 * 60_000L
            assertNotNull(repo.loadIndexForArea(amsterdamArea()).index)
            assertEquals(3, fetches)
            assertEquals(metaAfterColdStart, cache.readMetaCalls)

            // trimMemory() releases in-memory index; offline reload recovers from disk cache via readMeta().
            repo.trimMemory()
            val reloaded = repo.loadIndexForArea(amsterdamArea()).index
            assertEquals(2, reloaded?.size)
            assertEquals(3, fetches)
            assertEquals(metaAfterColdStart + 1, cache.readMetaCalls)
        }

    @Test
    fun nameSearchAndNonChargingAlongRouteNeverFetchNdwFeed() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var feedCalls = 0
            val trackingLookup =
                object : ChargerStatusLookup {
                    override suspend fun touchesSupportedCountry(area: SearchArea): Boolean = true

                    override suspend fun touchesSupportedCountry(points: List<GeoPoint>): Boolean = true

                    override suspend fun loadIndexForArea(area: SearchArea): ChargerStatusLoadResult {
                        feedCalls++
                        return ChargerStatusLoadResult()
                    }

                    override suspend fun loadIndexForPoints(points: List<GeoPoint>): ChargerStatusLoadResult {
                        feedCalls++
                        return ChargerStatusLoadResult()
                    }

                    override suspend fun lookupForPlace(
                        place: PlaceRef,
                        facts: Map<String, String>?,
                    ): LiveChargerStatus? = null
                }
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> =
                        SourceAnswer.Answered(
                            listOf(
                                PhotonPlace(
                                    osm = OsmId(OsmType.Node, 9001L),
                                    name = "Allego Damrak",
                                    point = amsterdamPoint(),
                                    osmKey = "amenity",
                                    osmValue = "charging_station",
                                    type = "amenity",
                                    street = null,
                                    houseNumber = null,
                                    postcode = null,
                                    city = null,
                                    state = null,
                                    country = null,
                                    rank = 1,
                                ),
                            ),
                            "https://photon.test",
                        )

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> =
                        SourceAnswer.Answered(
                            listOf(
                                OfflinePlace(
                                    osm = OsmId(OsmType.Node, 9002L),
                                    name = "Rest Stop Charger",
                                    point = amsterdamPoint(),
                                    key = "amenity",
                                    value = "charging_station",
                                    category = "Charging station",
                                    facts = mapOf("amenity" to "charging_station"),
                                ),
                            ),
                            "https://overpass.test",
                        )

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.test")
                }
            val searchController =
                SearchController(
                    search = search,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    chargerStatus = trackingLookup,
                    io = dispatcher,
                )
            searchController.onQueryChange("Allego Damrak", amsterdamArea())
            searchController.submit(amsterdamArea())
            testScheduler.advanceUntilIdle()
            assertEquals(0, feedCalls)

            val route =
                Route(
                    points = listOf(GeoPoint(52.360, 4.890), GeoPoint(52.380, 4.910)),
                    seconds = 200.0,
                    meters = 3_000.0,
                )
            val alongRoute =
                AlongRouteController(
                    sources = AlongRouteSearch(search, chargerStatus = trackingLookup, io = dispatcher),
                    detourSeconds = { points -> List(points.size) { 60.0 } },
                    scope = this,
                )
            alongRoute.pickTile(
                AlongRouteTile.Fuel,
                Directions(
                    placeUri = "osm:node/1",
                    place = GeoPoint(52.380, 4.910),
                    mode = TravelMode.Car,
                    position = GeoPoint(52.360, 4.890),
                    status = RouteStatus.Found(route, "https://valhalla.test"),
                    guiding = true,
                    progress =
                        RouteProgress(
                            segment = 0,
                            along = 0.0,
                            offBy = 0.0,
                            offRoute = false,
                            arrived = false,
                            nextStep = null,
                            toNextStep = 3_000.0,
                            metersLeft = 3_000.0,
                            secondsLeft = 200.0,
                            ahead = 0.0,
                        ),
                ),
            )
            testScheduler.advanceUntilIdle()
            assertEquals(0, feedCalls)
        }

    @Test
    fun twoCallersShareSingleDownloadAndCancellingFirstDoesNotCancelDownload() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gate = CompletableDeferred<Unit>()
            val started = CompletableDeferred<Unit>()
            var fetches = 0
            val defaultServer = ServerDefaults.lists[Service.ChargerStatus].first()
            val repo =
                ChargerStatusRepository(
                    source =
                        object : ChargerStatusSource {
                            override suspend fun fetchFeed(
                                servers: List<ServerEntry>,
                                cached: ChargerStatusCacheMeta?,
                            ): SourceAnswer<ChargerFeedResponse> {
                                fetches++
                                started.complete(Unit)
                                gate.await()
                                return SourceAnswer.Answered(
                                    ChargerFeedResponse.Body(sampleGeoJson.encodeToByteArray(), defaultServer),
                                    defaultServer.url,
                                )
                            }
                        },
                    cache = MemoryDiskCache(),
                    servers = { listOf(defaultServer) },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    offlineMode = { false },
                    clock = FakeClock(1_000_000L),
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                )

            val job1 = launch { repo.loadIndexForArea(amsterdamArea()) }
            var result2: ChargerStatusLoadResult? = null
            val job2 = launch { result2 = repo.loadIndexForPoints(listOf(amsterdamPoint())) }
            started.await()
            assertEquals(1, fetches)
            job1.cancel()
            gate.complete(Unit)
            job2.join()
            testScheduler.advanceUntilIdle()

            assertEquals(1, fetches)
            assertEquals(2, result2?.index?.size)
        }

    @Test
    fun chargerStatusFeedUrlAndSearchCreditsWorkForQueriesAndNdwRows() {
        assertEquals(
            "https://example.org/custom.geojson?token=abc#frag",
            chargerStatusFeedUrl("https://example.org/custom.geojson?token=abc#frag"),
        )
        assertEquals(
            "https://opendata.ndw.nu/charging_point_locations.geojson.gz",
            chargerStatusFeedUrl("https://opendata.ndw.nu/"),
        )

        val liveStation =
            LiveChargerStatus(
                stationId = "NL-1",
                point = amsterdamPoint(),
                operator = "Allego",
                connectors = listOf(ChargerConnectorAvailability("type2", "Type 2", total = 2, available = 1)),
                fetchedAtMs = 1_000L,
            )
        val withoutNdw =
            searchCredits(
                ServerDefaults.lists,
                SearchState(
                    photon = SourceState.Answered,
                    results =
                        listOf(
                            SearchResult(
                                place = PlaceRef("https://osm.org/node/1", "Cafe", amsterdamPoint(), null, PlaceSource.Map),
                            ),
                        ),
                ),
            )
        assertFalse(ServerDefaults.ndwChargers in withoutNdw)

        val withNdw =
            searchCredits(
                ServerDefaults.lists,
                SearchState(
                    photon = SourceState.Answered,
                    results =
                        listOf(
                            SearchResult(
                                place = PlaceRef("https://osm.org/node/2", "Allego", amsterdamPoint(), null, PlaceSource.Map),
                                chargerStatus = liveStation,
                            ),
                        ),
                ),
            )
        assertTrue(ServerDefaults.ndwChargers in withNdw)

        val loadingPhotonCredits =
            searchCredits(
                ServerDefaults.lists,
                SearchState(photon = SourceState.Loading, offlineMaps = SourceState.Answered),
            )
        assertEquals(ServerDefaults.lists.searchAttribution(), loadingPhotonCredits)
        val offlinePhotonCredits =
            searchCredits(
                ServerDefaults.lists,
                SearchState(photon = SourceState.Unreachable, offlineMaps = SourceState.Answered),
            )
        assertEquals(ServerDefaults.lists.mapAttribution(), offlinePhotonCredits)

        val outageKey =
            firstRowKey(
                SearchState(
                    mode = to.pubky.maps.search.SearchMode.Results,
                    query = "charging",
                    resultsQuery = "charging",
                    overpass = SourceState.Answered,
                    filters = SearchFilters(availableOnly = true),
                    unknownChargerCount = 3,
                    chargerStatusFailed = true,
                ),
                recentsShown = false,
            )
        assertEquals("status", outageKey)
    }

    @Test
    fun touchesSupportedCountryIgnoresOutOfBoundsViewCorners() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo =
                ChargerStatusRepository(
                    source =
                        object : ChargerStatusSource {
                            override suspend fun fetchFeed(
                                servers: List<ServerEntry>,
                                cached: ChargerStatusCacheMeta?,
                            ): SourceAnswer<ChargerFeedResponse> = SourceAnswer.Unreachable
                        },
                    cache = null,
                    servers = { ServerDefaults.lists[Service.ChargerStatus] },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    clock = FakeClock(1_000_000L),
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                )

            assertTrue(
                repo.touchesSupportedCountry(
                    SearchArea(
                        centre = amsterdamPoint(),
                        zoom = 14.0,
                        halfDiagonalMeters = 1000.0,
                        view = GeoBox(west = -185.0, south = -95.0, east = 185.0, north = 95.0),
                    ),
                ),
            )
            assertFalse(
                repo.touchesSupportedCountry(
                    SearchArea(
                        centre = GeoPoint(47.37, 8.54),
                        zoom = 14.0,
                        halfDiagonalMeters = 1000.0,
                        view = GeoBox(west = 8.5, south = -92.0, east = 8.6, north = 47.4),
                    ),
                ),
            )
            // A non-NL centre still matches when a valid NL corner accompanies an out-of-bounds corner.
            assertTrue(
                repo.touchesSupportedCountry(
                    SearchArea(
                        centre = GeoPoint(47.37, 8.54),
                        zoom = 14.0,
                        halfDiagonalMeters = 1000.0,
                        view = GeoBox(west = 4.90, south = 52.37, east = 185.0, north = 95.0),
                    ),
                ),
            )
        }

    @Test
    fun serverListChangesBypassTtlClearCooldownAndNeverReuseOtherServerEtagOrData() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val clock = FakeClock(1_000_000L)
            val cache = MemoryDiskCache()
            var offline = false
            val serverA = ServerEntry("Server A", "https://a.example/chargers.geojson.gz")
            val serverB = ServerEntry("Server B", "https://b.example/chargers.geojson.gz")
            val serverC = ServerEntry("Server C", "https://c.example/chargers.geojson.gz")
            var configuredServers = listOf(serverA)
            val calls = mutableListOf<Triple<List<String>, String?, String?>>()
            var responder: (List<ServerEntry>, String?) -> SourceAnswer<ChargerFeedResponse> = { servers, _ ->
                SourceAnswer.Answered(
                    ChargerFeedResponse.Body(
                        bytes = sampleGeoJson.encodeToByteArray(),
                        server = servers.first(),
                        etag = "\"a-v1\"",
                        lastModified = "Mon, 28 Dec 2026 00:00:00 GMT",
                    ),
                    server = servers.first().url,
                )
            }
            val source =
                object : ChargerStatusSource {
                    override suspend fun fetchFeed(
                        servers: List<ServerEntry>,
                        cached: ChargerStatusCacheMeta?,
                    ): SourceAnswer<ChargerFeedResponse> {
                        calls += Triple(servers.map { it.url }, cached?.etag, cached?.lastModified)
                        return responder(servers, cached?.etag)
                    }
                }

            fun newRepo(): ChargerStatusRepository =
                ChargerStatusRepository(
                    source = source,
                    cache = cache,
                    servers = { configuredServers },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    offlineMode = { offline },
                    clock = clock,
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                )

            val repo = newRepo()
            val first = repo.loadIndexForArea(amsterdamArea())
            assertEquals("Server A", first.index?.sourceName)
            assertEquals(1, calls.size)

            // Switching primary server within TTL immediately queries B without sending A's ETag/Last-Modified.
            clock.nowMs += 10_000L
            configuredServers = listOf(serverB)
            val serverBGeoJson = sampleGeoJson.replace("Allego", "Fastned-B")
            responder = { _, _ ->
                SourceAnswer.Answered(
                    ChargerFeedResponse.Body(
                        bytes = serverBGeoJson.encodeToByteArray(),
                        server = serverB,
                        etag = "\"b-v1\"",
                    ),
                    server = serverB.url,
                )
            }
            val second = repo.loadIndexForArea(amsterdamArea())
            assertEquals(2, calls.size)
            assertEquals(listOf(serverB.url), calls[1].first)
            assertNull(calls[1].second)
            assertNull(calls[1].third)
            assertEquals("Server B", second.index?.sourceName)
            assertEquals(
                "Fastned-B",
                second.index
                    ?.stations
                    ?.first()
                    ?.operator,
            )

            // On a fresh repo / cold start with disk cache from B, switching to C ignores B's disk TTL and ETag.
            clock.nowMs += 10_000L
            configuredServers = listOf(serverC)
            val serverCGeoJson = sampleGeoJson.replace("Allego", "Shell-C")
            responder = { _, _ ->
                SourceAnswer.Answered(
                    ChargerFeedResponse.Body(
                        bytes = serverCGeoJson.encodeToByteArray(),
                        server = serverC,
                        etag = "\"c-v1\"",
                    ),
                    server = serverC.url,
                )
            }
            val restarted = newRepo()
            val third = restarted.loadIndexForArea(amsterdamArea())
            assertEquals(3, calls.size)
            assertNull(calls[2].second)
            assertEquals("Server C", third.index?.sourceName)
            assertEquals(
                "Shell-C",
                third.index
                    ?.stations
                    ?.first()
                    ?.operator,
            )

            // Enter cooldown on C, then switch back to B: cooldown clears and B fails without reusing removed C's cache.
            clock.nowMs += 6 * 60_000L
            responder = { _, _ -> SourceAnswer.Unreachable }
            val failedC = restarted.loadIndexForArea(amsterdamArea())
            assertEquals(4, calls.size)
            assertFalse(failedC.failed)
            assertEquals("Server C", failedC.index?.sourceName)

            clock.nowMs += 10_000L
            configuredServers = listOf(serverB)
            val failedB = restarted.loadIndexForArea(amsterdamArea())
            assertEquals(5, calls.size)
            assertTrue(failedB.failed)
            assertNull(failedB.index)

            // Emptying the server list returns no cached index and makes no fetch.
            configuredServers = listOf(serverA)
            responder = { _, _ ->
                SourceAnswer.Answered(
                    ChargerFeedResponse.Body(sampleGeoJson.encodeToByteArray(), serverA, etag = "\"a-v2\""),
                    server = serverA.url,
                )
            }
            assertNotNull(restarted.loadIndexForArea(amsterdamArea()).index)
            configuredServers = emptyList()
            val emptyRes = restarted.loadIndexForArea(amsterdamArea())
            assertNull(emptyRes.index)
            assertFalse(emptyRes.failed)

            // Reject a NotModified answer whose serverUrl does not match the cached entry's serverUrl.
            configuredServers = listOf(serverA)
            assertNotNull(restarted.loadIndexForArea(amsterdamArea()).index)
            clock.nowMs += 6 * 60_000L
            responder = { _, _ ->
                SourceAnswer.Answered(
                    ChargerFeedResponse.NotModified(server = serverB, etag = "\"spoof\""),
                    server = serverB.url,
                )
            }
            val mismatchedNotMod = restarted.loadIndexForArea(amsterdamArea())
            assertEquals("Server A", mismatchedNotMod.index?.sourceName)

            // Offline mode: reordering [A, B] -> [B, A] keeps cached A; removing A ([B]) withholds it (in memory & after trimMemory).
            offline = true
            configuredServers = listOf(serverB, serverA)
            assertEquals("Server A", restarted.loadIndexForArea(amsterdamArea()).index?.sourceName)
            configuredServers = listOf(serverB)
            assertNull(restarted.loadIndexForArea(amsterdamArea()).index)
            restarted.trimMemory()
            assertNull(restarted.loadIndexForArea(amsterdamArea()).index)
            configuredServers = listOf(serverB, serverA)
            assertEquals("Server A", restarted.loadIndexForArea(amsterdamArea()).index?.sourceName)
        }

    @Test
    fun concurrentActiveLoadWaiterRefetchesWhenServerListChangesMidFlight() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val clock = FakeClock(1_000_000L)
            val serverA = ServerEntry("Server A", "https://a.example/chargers.geojson.gz")
            val serverB = ServerEntry("Server B", "https://b.example/chargers.geojson.gz")
            var configuredServers = listOf(serverA)
            val aStarted = CompletableDeferred<Unit>()
            val aRelease = CompletableDeferred<Unit>()
            val requested = mutableListOf<List<String>>()
            val repo =
                ChargerStatusRepository(
                    source =
                        object : ChargerStatusSource {
                            override suspend fun fetchFeed(
                                servers: List<ServerEntry>,
                                cached: ChargerStatusCacheMeta?,
                            ): SourceAnswer<ChargerFeedResponse> {
                                requested += servers.map { it.url }
                                val firstUrl = servers.first().url
                                if (firstUrl == serverA.url) {
                                    aStarted.complete(Unit)
                                    aRelease.await()
                                }
                                return SourceAnswer.Answered(
                                    ChargerFeedResponse.Body(sampleGeoJson.encodeToByteArray(), servers.first()),
                                    server = firstUrl,
                                )
                            }
                        },
                    cache = null,
                    servers = { configuredServers },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    clock = clock,
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                )

            var firstRes: ChargerStatusLoadResult? = null
            var secondRes: ChargerStatusLoadResult? = null
            val job1 = launch { firstRes = repo.loadIndexForArea(amsterdamArea()) }
            aStarted.await()
            configuredServers = listOf(serverB)
            val job2 = launch { secondRes = repo.loadIndexForArea(amsterdamArea()) }
            testScheduler.runCurrent()
            aRelease.complete(Unit)
            job1.join()
            job2.join()

            assertEquals(listOf(listOf(serverA.url), listOf(serverB.url)), requested)
            // A left the list while it answered: its answer is dropped and the first caller gets B's too.
            assertEquals("Server B", firstRes?.index?.sourceName)
            assertEquals("Server B", secondRes?.index?.sourceName)
        }

    /** One recorded request of [RecordingSource]: the list asked, and the cached copy's server and validators. */
    private data class FeedCall(
        val servers: List<String>,
        val cachedServer: String?,
        val etag: String?,
        val lastModified: String?,
    )

    private class RecordingSource(
        var respond: suspend (List<ServerEntry>) -> SourceAnswer<ChargerFeedResponse>,
    ) : ChargerStatusSource {
        val calls = mutableListOf<FeedCall>()

        override suspend fun fetchFeed(
            servers: List<ServerEntry>,
            cached: ChargerStatusCacheMeta?,
        ): SourceAnswer<ChargerFeedResponse> {
            calls += FeedCall(servers.map { it.url }, cached?.serverUrl, cached?.etag, cached?.lastModified)
            return respond(servers)
        }
    }

    /** Runs the first dispatch through [onFirstDispatch]: the moment a load is handed to the download scope. */
    private class FirstDispatchHook(
        private val inner: CoroutineDispatcher,
        private val onFirstDispatch: () -> Unit,
    ) : CoroutineDispatcher() {
        private var fired = false

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            if (!fired) {
                fired = true
                onFirstDispatch()
            }
            inner.dispatch(context, block)
        }
    }

    private val feedServerA = ServerEntry("Server A", "https://a.example/chargers.geojson.gz")
    private val feedServerB = ServerEntry("Server B", "https://b.example/chargers.geojson.gz")

    private fun feedBody(
        server: ServerEntry,
        etag: String? = null,
        lastModified: String? = null,
    ): SourceAnswer<ChargerFeedResponse> =
        SourceAnswer.Answered(ChargerFeedResponse.Body(sampleGeoJson.encodeToByteArray(), server, etag, lastModified), server.url)

    @Test
    fun twoServersColdStartFromDiskKeepsTheTtlForTheNextCall() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val clock = FakeClock(1_000_000L)
            val cache = MemoryDiskCache()
            val source = RecordingSource { feedBody(feedServerA, etag = "\"a-v1\"") }

            fun repo() =
                ChargerStatusRepository(
                    source = source,
                    cache = cache,
                    servers = { listOf(feedServerA, feedServerB) },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    offlineMode = { false },
                    clock = clock,
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                )
            assertNotNull(repo().loadIndexForArea(amsterdamArea()).index)
            assertEquals(1, source.calls.size)

            // A cold start within the 5 minutes reads the copy from disk, and the call after it reads it from memory:
            // the same rule for both, so neither asks the server again.
            val restarted = repo()
            clock.nowMs += 10_000L
            assertNotNull(restarted.loadIndexForArea(amsterdamArea()).index)
            clock.nowMs += 10_000L
            assertNotNull(restarted.loadIndexForArea(amsterdamArea()).index)
            assertEquals(1, source.calls.size)
        }

    @Test
    fun failoverCopyRevalidatesWithItsOwnEtagAndA304WithoutValidatorsNeverRefreshes() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val clock = FakeClock(1_000_000L)
            // A is down: B answers, with an ETag.
            val source = RecordingSource { feedBody(feedServerB, etag = "\"b-v1\"") }
            val repo =
                ChargerStatusRepository(
                    source = source,
                    cache = MemoryDiskCache(),
                    servers = { listOf(feedServerA, feedServerB) },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    offlineMode = { false },
                    clock = clock,
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                )
            assertEquals("Server B", repo.loadIndexForArea(amsterdamArea()).index?.sourceName)

            // Past the TTL the request carries B's ETag for B, and B's 304 refreshes the copy without a download.
            clock.nowMs += 6 * 60_000L
            source.respond = { SourceAnswer.Answered(ChargerFeedResponse.NotModified(feedServerB, etag = "\"b-v1\""), feedServerB.url) }
            val revalidated = repo.loadIndexForArea(amsterdamArea()).index
            assertEquals(FeedCall(listOf(feedServerA.url, feedServerB.url), feedServerB.url, "\"b-v1\"", null), source.calls[1])
            assertEquals(clock.nowMs, revalidated?.fetchedAtMs)

            // A copy whose server sent neither ETag nor Last-Modified: a 304 answers no question, so it is a fault.
            clock.nowMs += 6 * 60_000L
            source.respond = { feedBody(feedServerA) }
            val plain = repo.loadIndexForArea(amsterdamArea()).index
            assertEquals("Server A", plain?.sourceName)
            val plainFetchedAt = clock.nowMs
            clock.nowMs += 6 * 60_000L
            source.respond = { SourceAnswer.Answered(ChargerFeedResponse.NotModified(feedServerA), feedServerA.url) }
            val after304 = repo.loadIndexForArea(amsterdamArea())
            assertEquals(4, source.calls.size)
            assertNull(source.calls[3].etag)
            assertNull(source.calls[3].lastModified)
            assertEquals(plainFetchedAt, after304.index?.fetchedAtMs)
        }

    @Test
    fun serverListChangedBetweenLockAndLoadFetchesTheLockedListThenTheNewOne() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val cache = MemoryDiskCache()
            var configured = listOf(feedServerA)
            val source = RecordingSource { servers -> feedBody(servers.first()) }
            val repo =
                ChargerStatusRepository(
                    source = source,
                    cache = cache,
                    servers = { configured },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    offlineMode = { false },
                    clock = FakeClock(1_000_000L),
                    io = dispatcher,
                    work = dispatcher,
                    // The list changes right after the load took its snapshot and before the load runs.
                    downloadScope = CoroutineScope(SupervisorJob() + FirstDispatchHook(dispatcher) { configured = listOf(feedServerB) }),
                    countryOf = ::countryLookup,
                )
            val res = repo.loadIndexForArea(amsterdamArea())

            // The load asks the list it was started for; A's answer is no longer wanted and B is asked next.
            assertEquals(listOf(listOf(feedServerA.url), listOf(feedServerB.url)), source.calls.map { it.servers })
            assertEquals("Server B", res.index?.sourceName)
            assertEquals(listOf(feedServerB.url), cache.writtenServers)
        }

    @Test
    fun answerFromAServerRemovedDuringTheLoadIsNeitherStoredNorShown() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val cache = MemoryDiskCache()
            var configured = listOf(feedServerA)
            val source =
                RecordingSource { servers ->
                    // The user removes A while A is still sending the feed.
                    if (servers.first() == feedServerA) configured = listOf(feedServerB)
                    feedBody(servers.first())
                }
            val repo =
                ChargerStatusRepository(
                    source = source,
                    cache = cache,
                    servers = { configured },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    offlineMode = { false },
                    clock = FakeClock(1_000_000L),
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                )
            val res = repo.loadIndexForArea(amsterdamArea())

            assertEquals(listOf(listOf(feedServerA.url), listOf(feedServerB.url)), source.calls.map { it.servers })
            assertEquals("Server B", res.index?.sourceName)
            assertEquals(listOf(feedServerB.url), cache.writtenServers)
        }

    @Test
    fun serverRemovedWhileItsFeedIsParsedIsNeitherStoredNorShown() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val cache = MemoryDiskCache()
            var configured = listOf(feedServerA, feedServerB)
            val source = RecordingSource { servers -> feedBody(servers.first()) }
            val repo =
                ChargerStatusRepository(
                    source = source,
                    cache = cache,
                    servers = { configured },
                    openFeedSource = { bytes ->
                        // The user removes A while A's feed is being read.
                        if (configured.first() == feedServerA) configured = listOf(feedServerB)
                        Buffer().write(bytes)
                    },
                    offlineMode = { false },
                    clock = FakeClock(1_000_000L),
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                )
            val res = repo.loadIndexForArea(amsterdamArea())

            assertEquals(listOf(listOf(feedServerA.url, feedServerB.url), listOf(feedServerB.url)), source.calls.map { it.servers })
            assertEquals("Server B", res.index?.sourceName)
            assertEquals(listOf(feedServerB.url), cache.writtenServers)

            // A fresh copy on disk from A, read at a cold start while the user removes A: not shown either.
            configured = listOf(feedServerA, feedServerB)
            source.respond = { servers -> feedBody(servers.first()) }
            val restartedWithA =
                ChargerStatusRepository(
                    source = source,
                    cache = cache,
                    servers = { configured },
                    openFeedSource = { bytes -> Buffer().write(bytes) },
                    offlineMode = { false },
                    clock = FakeClock(1_000_000L),
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                )
            assertEquals("Server A", restartedWithA.loadIndexForArea(amsterdamArea()).index?.sourceName)
            val coldStart =
                ChargerStatusRepository(
                    source = source,
                    cache = cache,
                    servers = { configured },
                    openFeedSource = { bytes ->
                        configured = listOf(feedServerB)
                        Buffer().write(bytes)
                    },
                    offlineMode = { false },
                    clock = FakeClock(1_000_000L),
                    io = dispatcher,
                    work = dispatcher,
                    downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                    countryOf = ::countryLookup,
                )
            val callsBefore = source.calls.size
            assertEquals("Server B", coldStart.loadIndexForArea(amsterdamArea()).index?.sourceName)
            assertEquals(listOf(listOf(feedServerB.url)), source.calls.drop(callsBefore).map { it.servers })
        }

    @Test
    fun failedAnswerAfterTheCopysServerWasRemovedAsksTheNewList() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            // The first answer cannot be used: no server answers, B's feed does not parse, or B sends a 304 for validators it never got.
            val unusable =
                listOf(
                    SourceAnswer.Unreachable,
                    SourceAnswer.Answered(
                        ChargerFeedResponse.Body("not a feed".encodeToByteArray(), feedServerB, null, null),
                        feedServerB.url,
                    ),
                    SourceAnswer.Answered(ChargerFeedResponse.NotModified(feedServerB, "\"b-v1\"", null), feedServerB.url),
                )
            for (answer in unusable) {
                val clock = FakeClock(1_000_000L)
                val cache = MemoryDiskCache()
                var configured = listOf(feedServerA, feedServerB)
                val source = RecordingSource { feedBody(feedServerA, etag = "\"a-v1\"") }
                val repo =
                    ChargerStatusRepository(
                        source = source,
                        cache = cache,
                        servers = { configured },
                        openFeedSource = { bytes -> Buffer().write(bytes) },
                        offlineMode = { false },
                        clock = clock,
                        io = dispatcher,
                        work = dispatcher,
                        downloadScope = CoroutineScope(SupervisorJob() + dispatcher),
                        countryOf = ::countryLookup,
                    )
                assertEquals("Server A", repo.loadIndexForArea(amsterdamArea()).index?.sourceName)

                // Past the TTL the load fails, and the user removes A meanwhile: A's copy is not the fallback, the new
                // list is asked.
                clock.nowMs += 6 * 60_000L
                source.respond = { servers ->
                    if (servers.first() == feedServerA) {
                        configured = listOf(feedServerB)
                        answer
                    } else {
                        feedBody(feedServerB)
                    }
                }
                val res = repo.loadIndexForArea(amsterdamArea())
                assertEquals(
                    listOf(listOf(feedServerA.url, feedServerB.url), listOf(feedServerB.url)),
                    source.calls.drop(1).map { it.servers },
                    "after $answer",
                )
                assertEquals("Server B", res.index?.sourceName, "after $answer")
                assertEquals(listOf(feedServerA.url, feedServerB.url), cache.writtenServers)
            }
        }

    @Test
    fun streamingParserAcceptsNumericFeatureIdsAndRejectsNonFiniteConnectorCountsAndBadEpochs() {
        val nowMs = 1_798_330_200_000L
        val mixedJson =
            """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "id": 42019,
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [4.9000, 52.3700] },
                  "properties": {
                    "operator_name": "NumericIdBay",
                    "last_updated": "1960-01-01T00:00:00Z",
                    "availabilities": [
                      { "total": 2, "available": 1, "power_max": 50000.0, "connector_type": "IEC_62196_T2_COMBO" }
                    ]
                  }
                },
                {
                  "id": "NL-AVAIL-INF",
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [4.9005, 52.3705] },
                  "properties": {
                    "operator_name": "AvailInfBay",
                    "last_updated": "+10000-01-01T00:00:00Z",
                    "availabilities": [
                      { "total": 4, "available": 1e500, "power_max": 22000.0, "connector_type": "IEC_62196_T2" },
                      { "total": 10001, "available": 1, "power_max": 22000.0, "connector_type": "IEC_62196_T2" },
                      { "total": -1, "available": 0, "power_max": 22000.0, "connector_type": "IEC_62196_T2" }
                    ]
                  }
                },
                {
                  "id": "NL-INF-1",
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [4.9010, 52.3710] },
                  "properties": {
                    "operator_name": "OverflowBay",
                    "availabilities": [
                      { "total": 1e500, "available": 1e500, "power_max": 22000.0, "connector_type": "IEC_62196_T2" }
                    ]
                  }
                }
              ]
            }
            """.trimIndent()
        val index = parseNdwChargerGeoJsonStream(Buffer().writeUtf8(mixedJson), fetchedAtMs = nowMs)
        assertEquals(2, index.stations.size)
        val first = index.stations[0]
        assertEquals("42019", first.stationId)
        assertNull(first.lastUpdatedEpochSec)
        assertEquals(2, first.totalCount)
        assertEquals(1, first.availableCount)

        val second = index.stations[1]
        assertEquals("NL-AVAIL-INF", second.stationId)
        assertNull(second.lastUpdatedEpochSec)
        assertEquals(4, second.totalCount)
        assertEquals(0, second.availableCount)
    }
}
