package to.pubky.maps.place

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.IOException
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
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
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.registerTestSearchAssets
import to.pubky.maps.search.rowDetailsSummary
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

        override fun readMeta(): ChargerStatusCacheMeta? = meta

        override fun readFeedBytes(): ByteArray? = bytes

        override fun write(
            bytes: ByteArray,
            meta: ChargerStatusCacheMeta,
        ) {
            this.bytes = bytes
            this.meta = meta
        }

        override fun writeMeta(meta: ChargerStatusCacheMeta) {
            this.meta = meta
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
                                etag: String?,
                                lastModified: String?,
                            ): SourceAnswer<ChargerFeedResponse> {
                                fetches++
                                seenEtags += etag
                                return nextResponse(etag)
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
            assertEquals("2× CCS 180 kW, 4× Type 2 22.1 kW", matchedRow.rowDetailsSummary(includeMissingPlug = true))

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
                                etag: String?,
                                lastModified: String?,
                            ): SourceAnswer<ChargerFeedResponse> {
                                seenEtags += etag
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
                    chargerStatus = res.index!!.stations.first(),
                )
            val summary = enriched.rowDetailsSummary(includeMissingPlug = true)
            assertNotNull(summary)
            assertTrue(summary.contains("Paid"))
            assertTrue(summary.contains("CCS 180 kW"))
        }
}
