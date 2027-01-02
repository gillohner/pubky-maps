package to.pubky.maps.search

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import to.pubky.maps.config.DistanceUnit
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
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.KeptPlaceDetails
import to.pubky.maps.place.OvernightRowSummary
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.routeProgress
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class AlongRouteSearchTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private val start = GeoPoint(47.3900, 8.5400)
    private val mid = GeoPoint(47.3800, 8.5400)
    private val end = GeoPoint(47.3700, 8.5480)
    private val route = Route(listOf(start, mid, end), seconds = 420.0, meters = 2_400.0)
    private val directions =
        Directions(
            placeUri = "osm:relation/3768127",
            place = end,
            mode = TravelMode.Car,
            position = mid,
            status = RouteStatus.Found(route, "https://valhalla.test"),
            guiding = true,
            progress =
                RouteProgress(
                    segment = 1,
                    along = 1_100.0,
                    offBy = 0.0,
                    offRoute = false,
                    arrived = false,
                    nextStep = null,
                    toNextStep = 1_300.0,
                    metersLeft = 1_300.0,
                    secondsLeft = 220.0,
                    ahead = 160.0,
                ),
        )

    @Test
    fun eightBigTilesCoverRequiredCategoriesAndIcons() {
        assertEquals(
            listOf("Fuel", "Charging", "Food", "Coffee", "Toilets", "Parking", "Groceries", "Overnight"),
            AlongRouteTile.entries.map { it.label },
        )
        for (tile in AlongRouteTile.entries) {
            assertNotNull(tile.icon())
            assertTrue(tile.category().tags.isNotEmpty())
        }
        assertTrue(AlongRouteTile.Charging.allowsUnnamed)
        assertTrue(AlongRouteTile.Toilets.allowsUnnamed)
        assertTrue(AlongRouteTile.Parking.allowsUnnamed)
        assertEquals(OVERNIGHT_CATEGORY, AlongRouteTile.Overnight.category())
    }

    @Test
    fun overnightTileListsMotorhomeSitesAndOnlyTheCarParksThatAllowMotorhomes() =
        runTest {
            fun place(
                id: Long,
                name: String,
                key: String,
                value: String,
                facts: Map<String, String> = emptyMap(),
            ) = OfflinePlace(
                name = name,
                osm = OsmId(OsmType.Node, id),
                key = key,
                value = value,
                category = null,
                point = GeoPoint(47.3750 + id * 0.0001, 8.5440),
                facts = facts,
            )
            val site = place(1, "Stellplatz Hafen", "tourism", "caravan_site")
            val vanParking = place(2, "Parking Seeufer", "amenity", "parking", mapOf("motorhome" to "designated"))
            val keptVanParking = place(3, "Parking Kirche", "amenity", "parking")
            // A downloaded region lists every car park; most say nothing about motorhomes.
            val plainParking = place(4, "Parkhaus Mitte", "amenity", "parking")
            val tentsOnly = place(5, "Zeltplatz Wiese", "tourism", "camp_site", mapOf("caravans" to "no"))
            var askedTags: List<OsmTag>? = null
            val offlineAsks = mutableListOf<Pair<List<OsmTag>, Map<String, Set<String>>>>()
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> {
                        askedTags = category.tags
                        return SourceAnswer.Answered(listOf(site, vanParking), "overpass")
                    }
                }
            val offline =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ): List<OfflinePlace> = emptyList()

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ): List<OfflinePlace> {
                        offlineAsks += tags to requiredFacts
                        // As a region file answers: the car parks whose kept details carry the facts asked.
                        return listOf(keptVanParking, plainParking, tentsOnly).filter { place ->
                            OsmTag(place.key, place.value) in tags &&
                                (requiredFacts.isEmpty() || place == keptVanParking)
                        }
                    }
                }
            val kept =
                object : KeptOpeningHours {
                    override suspend fun hoursOf(elements: Collection<OsmId>): Map<OsmId, String> = emptyMap()

                    override suspend fun factsOf(elements: Collection<OsmId>): Map<OsmId, Map<String, String>> =
                        mapOf(keptVanParking.osm!! to mapOf("amenity" to "parking", "motorhome" to "yes"))
                }
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            offline = offline,
                            hours = kept,
                            io = StandardTestDispatcher(testScheduler),
                        ),
                    detourSeconds = { points -> points.map { null } },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, directions)
            advanceUntilIdle()

            assertEquals(OVERNIGHT_CATEGORY.tags, askedTags)
            // Offline, car parks are asked on their own with their motorhome tag, so the many that say
            // nothing cannot crowd the campsites out of a capped answer.
            assertEquals(
                listOf(
                    listOf(OsmTag("tourism", "caravan_site"), OsmTag("tourism", "camp_site")) to emptyMap(),
                    listOf(OsmTag("amenity", "parking")) to mapOf("motorhome" to setOf("yes", "designated")),
                ),
                offlineAsks,
            )
            assertEquals(
                setOf("Stellplatz Hafen", "Parking Seeufer", "Parking Kirche"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )
        }

    @Test
    fun overnightAlongRouteKeepsCampsitesAndOverpassWhenOfflineParkingAskThrows() =
        runTest {
            fun place(
                id: Long,
                name: String,
                key: String,
                value: String,
                facts: Map<String, String> = emptyMap(),
            ) = OfflinePlace(
                name = name,
                osm = OsmId(OsmType.Node, id),
                key = key,
                value = value,
                category = null,
                point = GeoPoint(47.3750 + id * 0.0001, 8.5440),
                facts = facts,
            )
            val camp = place(1, "Camping Fluss", "tourism", "camp_site")
            val site = place(2, "Stellplatz Süd", "tourism", "caravan_site")
            val privateCamp = place(3, "Camping Privé", "tourism", "camp_site", mapOf("access" to "private"))
            val noOvernight = place(4, "Parkplatz Tag", "amenity", "parking", mapOf("motorhome" to "yes", "overnight" to "no"))
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(site, noOvernight), "overpass")
                }
            val offlineWithFailingSecondAsk =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ): List<OfflinePlace> = emptyList()

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ): List<OfflinePlace> {
                        if (OsmTag("amenity", "parking") in tags) error("details table corrupt")
                        return listOf(camp, privateCamp)
                    }
                }
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            offline = offlineWithFailingSecondAsk,
                            io = StandardTestDispatcher(testScheduler),
                        ),
                    detourSeconds = { points -> points.map { null } },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, directions)
            advanceUntilIdle()

            assertEquals(
                setOf("Stellplatz Süd", "Camping Fluss"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )
        }

    @Test
    fun overnightAlongRouteHidesShortSitesAndUpdatesOnVehicleChange() =
        runTest {
            var vehicleLength: Double? = 7.5

            fun site(
                id: Long,
                name: String,
                maxlength: String?,
            ) = OfflinePlace(
                name = name,
                osm = OsmId(OsmType.Node, id),
                key = "tourism",
                value = "caravan_site",
                category = "Caravan site",
                point = GeoPoint(47.3720 + id * 0.001, 8.5405),
                facts = listOfNotNull(maxlength?.let { "maxlength" to it }).toMap(),
            )
            val shortMetric = site(1, "Kurzer Stellplatz", "6.5")
            val shortImperial = site(2, "Short Feet Park", "20'")
            val fitsExact = site(3, "Exact Fit Aire", "7.5m")
            val unknownLength = site(4, "Open Field Camp", null)
            val refusedPinakes =
                PinakesPlace(
                    uri = "https://pubky.example/place/camp-no",
                    name = "No Caravan Camp",
                    point = GeoPoint(47.375, 8.541),
                    type = "Campground",
                    osm = OsmId(OsmType.Node, 99),
                    collections = 1,
                    rank = 0,
                    typePath = listOf("Thing", "Place", "Campground"),
                )
            val shortRefusedCamp =
                OfflinePlace(
                    name = "No Caravan Camp",
                    osm = OsmId(OsmType.Node, 99),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(47.375, 8.541),
                    facts = mapOf("caravans" to "no"),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(listOf(refusedPinakes)), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(shortMetric, shortImperial, fitsExact, unknownLength, shortRefusedCamp), "overpass")
                }
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            vehicleLengthMeters = { vehicleLength },
                        ),
                    detourSeconds = { points -> points.map { 180.0 } },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, directions)
            advanceUntilIdle()
            assertEquals(
                setOf("Exact Fit Aire", "Open Field Camp"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )
            assertEquals(2, controller.state.value.hiddenTooShortCount)
            assertEquals(
                listOf(180.0, 180.0),
                controller.state.value.results
                    .map { it.detourSeconds },
            )
            assertTrue(!controller.state.value.computingDetours)

            // Longer vehicle hides Exact Fit too (3 shorter sites total -> empty list with count).
            vehicleLength = 9.0
            controller.onVehicleChanged()
            assertEquals(
                setOf("Open Field Camp"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )
            assertEquals(3, controller.state.value.hiddenTooShortCount)
            assertEquals(
                listOf(180.0),
                controller.state.value.results
                    .map { it.detourSeconds },
            )
            assertTrue(!controller.state.value.computingDetours)

            // Shorter vehicle reveals all fitting sites again and keeps already computed detours on Exact Fit / Open Field.
            vehicleLength = 5.0
            controller.onVehicleChanged()
            advanceUntilIdle()
            assertEquals(
                setOf("Kurzer Stellplatz", "Short Feet Park", "Exact Fit Aire", "Open Field Camp"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )
            assertEquals(0, controller.state.value.hiddenTooShortCount)
            assertEquals(
                180.0,
                controller.state.value.results
                    .first { it.result.place.title == "Exact Fit Aire" }
                    .detourSeconds,
            )
            assertTrue(!controller.state.value.computingDetours)
        }

    @Test
    fun overnightAlongRouteHidesCarParksLowerThanTheVehicleAndUpdatesOnVehicleChange() =
        runTest {
            var vehicleHeight: Double? = 3.0
            val lowCarPark =
                OfflinePlace(
                    name = "Parkhaus Sihlquai",
                    osm = OsmId(OsmType.Way, 11),
                    key = "amenity",
                    value = "parking",
                    category = "Parking",
                    point = GeoPoint(47.3731, 8.5405),
                    facts = mapOf("amenity" to "parking", "motorhome" to "yes", "maxheight" to "2.0"),
                )
            val openSite =
                OfflinePlace(
                    name = "Stellplatz Limmat",
                    osm = OsmId(OsmType.Node, 12),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.3741, 8.5405),
                    facts = mapOf("tourism" to "caravan_site"),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(listOf(lowCarPark, openSite), "overpass")
                }
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            vehicleHeightMeters = { vehicleHeight },
                        ),
                    detourSeconds = { points -> points.map { 120.0 } },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, directions)
            advanceUntilIdle()
            assertEquals(
                listOf("Stellplatz Limmat"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
            assertEquals(1, controller.state.value.hiddenTooShortCount)

            vehicleHeight = 1.9
            controller.onVehicleChanged()
            advanceUntilIdle()
            assertEquals(
                setOf("Parkhaus Sihlquai", "Stellplatz Limmat"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )
            assertEquals(0, controller.state.value.hiddenTooShortCount)
        }

    @Test
    fun overnightAlongRouteChecksARestAreaThatTakesMotorhomesAndASemicolonCarParkButNotARoad() =
        runTest {
            // Before, the rest area and the car park with a dump station were listed although the vehicle
            // does not fit under their 2 m roof; the road's `motorhome=yes` is an access tag, no stop.
            fun place(
                id: Long,
                name: String,
                lat: Double,
                key: String,
                value: String,
                facts: Map<String, String>,
            ) = OfflinePlace(
                name = name,
                osm = OsmId(OsmType.Way, id),
                key = key,
                value = value,
                category = categoryOf(key, value, null),
                point = GeoPoint(lat, 8.5405),
                facts = facts,
            )
            val places =
                listOf(
                    place(21, "Raststätte Forch", 47.3731, "highway", "services", mapOf("motorhome" to "yes", "maxheight" to "2.0")),
                    place(
                        22,
                        "Parkplatz Sihl",
                        47.3736,
                        "amenity",
                        "parking;sanitary_dump_station",
                        mapOf("amenity" to "parking;sanitary_dump_station", "motorhome" to "yes", "maxheight" to "2.0"),
                    ),
                    place(23, "Seestrasse", 47.3741, "highway", "secondary", mapOf("motorhome" to "yes", "maxheight" to "2.0")),
                    place(24, "Stellplatz Limmat", 47.3746, "tourism", "caravan_site", mapOf("tourism" to "caravan_site")),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(places, "overpass")
                }
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            vehicleHeightMeters = { 3.0 },
                        ),
                    detourSeconds = { points -> points.map { 120.0 } },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, directions)
            advanceUntilIdle()
            assertEquals(
                setOf("Seestrasse", "Stellplatz Limmat"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )
            assertEquals(2, controller.state.value.hiddenTooShortCount)
        }

    @Test
    fun overnightAlongRouteOnVehicleChangedHidesRestAreaAndCarParkButKeepsNamedRoad() =
        runTest {
            var vehicleHeight: Double? = 1.8

            fun place(
                id: Long,
                name: String,
                lat: Double,
                key: String,
                value: String,
                facts: Map<String, String>,
            ) = OfflinePlace(
                name = name,
                osm = OsmId(OsmType.Way, id),
                key = key,
                value = value,
                category = categoryOf(key, value, null),
                point = GeoPoint(lat, 8.5405),
                facts = facts,
            )
            val places =
                listOf(
                    place(21, "Raststätte Forch", 47.3731, "highway", "services", mapOf("motorhome" to "yes", "maxheight" to "2.0")),
                    place(
                        22,
                        "Parkplatz Sihl",
                        47.3736,
                        "amenity",
                        "parking;sanitary_dump_station",
                        mapOf("amenity" to "parking;sanitary_dump_station", "motorhome" to "yes", "maxheight" to "2.0"),
                    ),
                    place(23, "Seestrasse", 47.3741, "highway", "secondary", mapOf("motorhome" to "yes", "maxheight" to "2.0")),
                    place(24, "Stellplatz Limmat", 47.3746, "tourism", "caravan_site", mapOf("tourism" to "caravan_site")),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(places, "overpass")
                }
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            vehicleHeightMeters = { vehicleHeight },
                        ),
                    detourSeconds = { points -> points.map { 120.0 } },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, directions)
            advanceUntilIdle()
            assertEquals(
                setOf("Raststätte Forch", "Parkplatz Sihl", "Seestrasse", "Stellplatz Limmat"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )
            assertEquals(0, controller.state.value.hiddenTooShortCount)

            vehicleHeight = 3.0
            controller.onVehicleChanged()
            advanceUntilIdle()
            assertEquals(
                setOf("Seestrasse", "Stellplatz Limmat"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )
            assertEquals(2, controller.state.value.hiddenTooShortCount)

            vehicleHeight = 1.8
            controller.onVehicleChanged()
            advanceUntilIdle()
            assertEquals(
                setOf("Raststätte Forch", "Parkplatz Sihl", "Seestrasse", "Stellplatz Limmat"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )
            assertEquals(0, controller.state.value.hiddenTooShortCount)
        }

    @Test
    fun routePointsAheadSkipsAlreadyPassedSegmentAndSamplesPolyline() {
        val ahead = routePointsAhead(route, directions.progress, mid)
        assertEquals(listOf(mid, end), ahead)
        val longRoute =
            Route(
                points = (0..25).map { i -> GeoPoint(47.37 + i * 0.02, 8.54) },
                seconds = 3600.0,
                meters = 55_000.0,
            )
        val capped = routePointsAhead(longRoute, null, longRoute.points.first(), maxMeters = 10_000.0)
        assertTrue(capped.size >= 2)
        val sampled = samplePolyline(capped, maxSamples = 5)
        assertEquals(5, sampled.size)
        assertEquals(capped.first(), sampled.first())
        assertEquals(capped.last(), sampled.last())
    }

    @Test
    fun tileSearchQueriesCorridorFiltersFarPlacesShowsDistanceFirstThenSortsByDetourMinutes() =
        runTest {
            val onRouteNear =
                OfflinePlace(
                    name = "Near Café",
                    osm = OsmId(OsmType.Node, 1),
                    key = "amenity",
                    value = "cafe",
                    category = "Café",
                    point = GeoPoint(47.3750, 8.5440),
                )
            val slightlyOffRoute =
                OfflinePlace(
                    name = "Side Street Coffee",
                    osm = OsmId(OsmType.Node, 2),
                    key = "amenity",
                    value = "cafe",
                    category = "Café",
                    point = GeoPoint(47.3750, 8.5495),
                )
            val farOutsideCorridor =
                OfflinePlace(
                    name = "Far Away Café",
                    osm = OsmId(OsmType.Node, 3),
                    key = "amenity",
                    value = "cafe",
                    category = "Café",
                    point = GeoPoint(47.4200, 8.6000),
                )
            var askedCorridor: List<GeoPoint>? = null
            var askedRadii: List<Int>? = null
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> {
                        askedCorridor = bands.flatMap { it.points }.distinct()
                        askedRadii = bands.map { it.radiusMeters }
                        return SourceAnswer.Answered(listOf(slightlyOffRoute, onRouteNear, farOutsideCorridor), "overpass")
                    }
                }
            val detourGate = CompletableDeferred<List<Double?>>()
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(fakeSearch),
                    detourSeconds = { candidates -> detourGate.await() },
                    scope = this,
                )

            controller.open()
            assertTrue(controller.state.value.open)
            controller.pickTile(AlongRouteTile.Coffee, directions)
            runCurrent()

            assertNotNull(askedCorridor)
            assertEquals(listOf(300, 300, 2500), askedRadii)
            val beforeDetours = controller.state.value
            assertFalse(beforeDetours.loading)
            assertTrue(beforeDetours.computingDetours)
            assertEquals(listOf("Near Café", "Side Street Coffee"), beforeDetours.results.map { it.result.place.title })
            assertEquals(listOf(null, null), beforeDetours.results.map { it.detourSeconds })

            // Routing says Side Street Coffee has a shorter detour (120 s) than Near Café (300 s).
            detourGate.complete(listOf(300.0, 120.0))
            advanceUntilIdle()

            val afterDetours = controller.state.value
            assertFalse(afterDetours.computingDetours)
            assertEquals(listOf("Side Street Coffee", "Near Café"), afterDetours.results.map { it.result.place.title })
            assertEquals(listOf(120.0, 300.0), afterDetours.results.map { it.detourSeconds })
        }

    @Test
    fun textSearchQueriesPhotonAndPinakesWithinCorridorAndOfflineFallbackWorks() =
        runTest {
            var photonWithin: GeoBox? = null
            var pinakesQuery: String? = null
            val fakeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> {
                        photonWithin = within
                        return SourceAnswer.Unreachable
                    }

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> {
                        pinakesQuery = query
                        return SourceAnswer.Unreachable
                    }
                }
            val offlinePlace =
                OfflinePlace(
                    name = "Migros Limmatquai",
                    osm = OsmId(OsmType.Node, 55),
                    key = "shop",
                    value = "supermarket",
                    category = "Supermarket",
                    point = GeoPoint(47.3740, 8.5445),
                )
            val offline =
                OfflinePlaceSearch { query, _ ->
                    if (query.equals("Migros", ignoreCase = true)) listOf(offlinePlace) else emptyList()
                }
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(fakeSearch, offline = offline, io = StandardTestDispatcher(testScheduler)),
                    detourSeconds = { listOf(60.0) },
                    scope = this,
                )

            controller.searchText("Migros", directions)
            advanceUntilIdle()

            assertNotNull(photonWithin)
            assertEquals("Migros", pinakesQuery)
            val res = controller.state.value.results
            assertEquals(1, res.size)
            assertEquals(
                "Migros Limmatquai",
                res
                    .single()
                    .result.place.title,
            )
            assertEquals(60.0, res.single().detourSeconds)
        }

    @Test
    fun overnightFilterAlongRouteOfflineSaysWhenOfflineMapsLackItsTags() =
        runTest {
            val allDownSearch =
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

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable
                }
            val site =
                OfflinePlace(
                    name = "Stellplatz Hafen",
                    osm = OsmId(OsmType.Node, 1),
                    key = "tourism",
                    value = "caravan_site",
                    category = null,
                    point = GeoPoint(47.3751, 8.5440),
                    facts = mapOf("tourism" to "caravan_site", "power_supply" to "yes"),
                )
            // An area saved before showers and dogs were kept: `power_supply`, nothing else.
            val offline =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ): List<OfflinePlace> = emptyList()

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ): List<OfflinePlace> = listOf(site).filter { OsmTag(it.key, it.value) in tags }

                    override suspend fun hasFactKeys(
                        keys: Set<String>,
                        area: SearchArea,
                    ): Boolean = "power_supply" in keys
                }
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(allDownSearch, offline = offline, io = StandardTestDispatcher(testScheduler)),
                    detourSeconds = { points -> points.map { null } },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, directions)
            advanceUntilIdle()
            assertEquals(
                listOf("Stellplatz Hafen"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
            assertFalse(OvernightFilter.Power in controller.state.value.offlineOvernightWithoutFacts)

            controller.toggleOvernightFilter(OvernightFilter.Showers)
            val state = controller.state.value
            assertEquals(emptyList(), state.results)
            assertEquals(
                "Your offline maps don't say which sites have showers",
                state.overnightFilters.offlineMissingLine(state.offlineOvernightWithoutFacts),
            )
            // Power is kept: the line names the filter the maps cannot answer, then none.
            controller.toggleOvernightFilter(OvernightFilter.Showers)
            controller.toggleOvernightFilter(OvernightFilter.Power)
            assertNull(
                controller.state.value.overnightFilters
                    .offlineMissingLine(controller.state.value.offlineOvernightWithoutFacts),
            )
        }

    @Test
    fun reportsUnreachableWhenAllQueriedOnlineSourcesFailWithoutOfflineHits() =
        runTest {
            val allDownSearch =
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

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable
                }
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(allDownSearch, offline = null, io = StandardTestDispatcher(testScheduler)),
                    detourSeconds = { emptyList() },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Coffee, directions)
            advanceUntilIdle()
            assertTrue(controller.state.value.unreachable)

            controller.searchText("bakery", directions)
            advanceUntilIdle()
            assertTrue(controller.state.value.unreachable)
        }

    @Test
    fun corridorBandsEmitNarrowAndWideRingsNearToFarWithDenseSamplesAndTrimShortRoutes() {
        // Under 1 km: one narrow 300 m band and one wide 2500 m band.
        val shortStart = GeoPoint(47.3760, 8.5400)
        val shortEnd = GeoPoint(47.3810, 8.5400)
        val shortBands = corridorBands(listOf(shortStart, shortEnd))
        assertEquals(listOf(300 to 100, 2500 to 100), shortBands.map { it.radiusMeters to it.limit })

        // Long curved route (> 30 km, dense vertices): all 6 bands with narrow samples (11, 14, 24) and wide (6, 6, 8).
        val densePoints = (0..1_500).map { i -> GeoPoint(47.37 + i * 0.0002, 8.54 + (i % 5) * 0.00005) }
        val longAhead = routePointsAhead(Route(densePoints, seconds = 2400.0, meters = 34_000.0), null, densePoints.first())
        val longBands = corridorBands(longAhead)
        assertEquals(
            listOf(300 to 100, 300 to 100, 300 to 100, 2500 to 100, 2500 to 60, 2500 to 60),
            longBands.map { it.radiusMeters to it.limit },
        )
        assertEquals(listOf(11, 14, 24, 6, 6, 8), longBands.map { it.points.size })
        assertEquals(longAhead.first(), longBands.first().points.first())
    }

    @Test
    fun rankingGroupsDetoursWithin300mAndOrdersEqualMinutesByDistanceAhead() =
        runTest {
            // Straight north route of 20 km along lon 8.5400.
            val origin = GeoPoint(52.5000, 13.4000)
            val dest = GeoPoint(52.6800, 13.4000)
            val straightRoute = Route(listOf(origin, dest), seconds = 1800.0, meters = 20_000.0)
            val straightDirs =
                Directions(
                    placeUri = "osm:node/900",
                    place = dest,
                    mode = TravelMode.Car,
                    position = origin,
                    status = RouteStatus.Found(straightRoute, "https://valhalla.test"),
                    guiding = true,
                )
            // 1) 74 m off route, 16.7 km ahead; 2) 102 m off route, 500 m ahead; 3) 700 m off route, 200 m ahead.
            val farNearLine =
                OfflinePlace(
                    name = "Far On-Line Café",
                    osm = OsmId(OsmType.Node, 101),
                    key = "amenity",
                    value = "cafe",
                    category = "Café",
                    point = GeoPoint(52.6500, 13.4011),
                )
            val nearSlightlyOff =
                OfflinePlace(
                    name = "Near Café",
                    osm = OsmId(OsmType.Node, 102),
                    key = "amenity",
                    value = "cafe",
                    category = "Café",
                    point = GeoPoint(52.5045, 13.4015),
                )
            val veryNearFarOff =
                OfflinePlace(
                    name = "Side Street Café",
                    osm = OsmId(OsmType.Node, 103),
                    key = "amenity",
                    value = "cafe",
                    category = "Café",
                    point = GeoPoint(52.5018, 13.4103),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> =
                        SourceAnswer.Answered(listOf(farNearLine, veryNearFarOff, nearSlightlyOff), "overpass")
                }
            val gate = CompletableDeferred<List<Double?>>()
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(fakeSearch),
                    detourSeconds = { gate.await() },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Coffee, straightDirs)
            runCurrent()

            // Initial ranking: both <= 300 m rank before 700 m off route, and 500 m ahead beats 16.7 km ahead.
            assertEquals(
                listOf("Near Café", "Far On-Line Café", "Side Street Café"),
                controller.state.value.results
                    .map { it.result.place.title },
            )

            // Equal rounded minutes (+3 min for Near Café 190 s and Far On-Line Café 165 s) still order nearer ahead first.
            gate.complete(listOf(190.0, 165.0, 300.0))
            advanceUntilIdle()
            assertEquals(
                listOf("Near Café", "Far On-Line Café", "Side Street Café"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
        }

    @Test
    fun pickTileClearsOverpassErrorCooldownsWithoutDropping429() =
        runTest {
            var resetCalls = 0
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(emptyList(), "overpass")

                    override suspend fun resetOverpassErrors() {
                        resetCalls++
                    }
                }
            val straightRoute =
                Route(
                    points = listOf(start, mid, end),
                    seconds = 180.0,
                    meters = 2_000.0,
                )
            val dirs =
                Directions(
                    placeUri = "osm:relation/3768127",
                    place = end,
                    mode = TravelMode.Car,
                    position = start,
                    status = RouteStatus.Found(straightRoute, "https://valhalla.test"),
                )
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(fakeSearch),
                    detourSeconds = { emptyList() },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Coffee, dirs)
            advanceUntilIdle()
            assertEquals(1, resetCalls)
        }

    @Test
    fun alongRouteMergesKeptChargerAndFuelFactsFromOfflineDetails() =
        runTest {
            val osm = OsmId(OsmType.Node, 4444)
            val kept =
                KeptPlaceDetails { id ->
                    if (id == osm) {
                        KeptDetails(
                            mapOf(
                                "amenity" to "fuel",
                                "fuel:diesel" to "yes",
                                "fuel:lpg" to "yes",
                                "fuel:adblue" to "yes",
                                "payment:dkv" to "yes",
                            ),
                            fetchedAt = 1_000L,
                        )
                    } else {
                        null
                    }
                }
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(emptyList(), "overpass")
                }
            val offline =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ) = emptyList<OfflinePlace>()

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ) = listOf(
                        OfflinePlace(
                            name = "Autohof Fuel",
                            osm = osm,
                            key = "amenity",
                            value = "fuel",
                            category = "Petrol station",
                            point = mid,
                        ),
                    )
                }
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            offline = offline,
                            hours = kept.openingHours(StandardTestDispatcher(testScheduler)),
                        ),
                    detourSeconds = { emptyList() },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Fuel, directions)
            advanceUntilIdle()
            val details =
                controller.state.value.results
                    .single()
                    .result.osmDetails
            assertNotNull(details)
            assertEquals(listOf("Diesel", "LPG", "AdBlue"), details.fuels)
            assertEquals(listOf("DKV"), details.payments)
        }

    @Test
    fun stationsBehindStartAreExcludedAndMaxResultsAndDetourCandidatesAreEight() =
        runTest {
            val behindStation =
                OfflinePlace(
                    name = "Behind Café",
                    osm = OsmId(OsmType.Node, 9001),
                    key = "amenity",
                    value = "cafe",
                    category = "Café",
                    // Route goes south from mid (47.3800) to end (47.3700); 47.3815 is ~167 m behind mid.
                    point = GeoPoint(47.3815, 8.5400),
                )
            val aheadStations =
                (1..10).map { i ->
                    OfflinePlace(
                        name = "Ahead Café $i",
                        osm = OsmId(OsmType.Node, 9100L + i),
                        key = "amenity",
                        value = "cafe",
                        category = "Café",
                        point = GeoPoint(47.3795 - i * 0.0005, 8.5400 + i * 0.0004),
                    )
                }
            var detourCountAsked = 0
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(listOf(behindStation) + aheadStations, "overpass")
                }
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(fakeSearch),
                    detourSeconds = { pts ->
                        detourCountAsked = pts.size
                        List(pts.size) { idx -> (idx + 1) * 60.0 }
                    },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Coffee, directions)
            advanceUntilIdle()

            val results = controller.state.value.results
            assertEquals(8, results.size)
            assertEquals(8, detourCountAsked)
            assertFalse(results.any { it.result.place.name == "Behind Café" })
        }

    @Test
    fun onRouteDetectsOppositeCarriagewayAndMissingDetourSeconds() {
        val cafe =
            SearchResult(
                place = PlaceRef("osm:node/1", "Stop", GeoPoint(47.37, 8.54), null, PlaceSource.Map),
                kind = PlaceKind.Cafe,
            )
        // Opposite carriageway: only 20 m perpendicular, yet +4 min (240 s) driving detour.
        assertFalse(AlongRoutePlace(cafe, detourMeters = 20.0, alongMeters = 800.0, detourSeconds = 240.0).isOnRoute)
        // Confirmed on-route ahead: < 50 m and < 30 s detour.
        assertTrue(AlongRoutePlace(cafe, detourMeters = 15.0, alongMeters = 800.0, detourSeconds = 12.0).isOnRoute)
        // Unknown routing detour time must never claim On route.
        assertFalse(AlongRoutePlace(cafe, detourMeters = 10.0, alongMeters = 800.0, detourSeconds = null).isOnRoute)
        // At/behind start cannot be On route.
        assertFalse(AlongRoutePlace(cafe, detourMeters = 10.0, alongMeters = 0.0, detourSeconds = 0.0).isOnRoute)
    }

    @Test
    fun pinAndDetourLabelsAndUnnamedTitleAndImportantOpening() {
        val meta =
            FuelCountryMeta(
                country = "it",
                sourceName = "MIMIT",
                sourceUrl = "https://carburanti.mise.gov.it/",
                rhythmHours = 36,
                priceRhythmHours = 168,
                fetchedAt = 1_700_000_000L,
                file = "it.json.gz",
            )
        val prices =
            FuelStationPrices(
                FuelStation("it1", "it", 45.46, 9.19, prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.679))),
                meta,
            )
        val unnamedBrand =
            SearchResult(
                place = PlaceRef("osm:node/2", name = null, GeoPoint(45.46, 9.19), null, PlaceSource.Map, facts = mapOf("brand" to "Eni")),
                kind = PlaceKind.Fuel,
                fuelPrices = prices,
            )
        val whollyUnnamed =
            SearchResult(
                place = PlaceRef("osm:node/3", name = null, GeoPoint(45.46, 9.19), null, PlaceSource.Map),
                kind = PlaceKind.Fuel,
            )
        assertEquals("Eni", alongRoutePlaceTitle(unnamedBrand))
        assertEquals("Petrol station", alongRoutePlaceTitle(whollyUnnamed))

        val fuelStop =
            AlongRoutePlace(unnamedBrand, detourMeters = 120.0, alongMeters = 1_300.0, detourSeconds = 120.0, fuelPrices = prices)
        assertEquals("€1.679", alongRoutePinLabel(fuelStop, FuelGrade.Diesel, nowEpochSec = 1_700_003_600L))
        assertEquals("+2 min", alongRoutePinLabel(fuelStop, FuelGrade.Diesel, nowEpochSec = 1_700_000_000L + 37L * 3600L))
        assertEquals("+2 min", alongRoutePinLabel(fuelStop, FuelGrade.Petrol95, nowEpochSec = 1_700_003_600L))
        assertEquals("+2 min", alongRoutePinLabel(fuelStop, null, nowEpochSec = 1_700_003_600L))
        assertEquals("+2\u00A0min\u00A0· 1.3\u00A0km", alongRouteDetourLabel(fuelStop, DistanceUnit.Kilometres))

        val onRouteNonFuel = AlongRoutePlace(whollyUnnamed, detourMeters = 12.0, alongMeters = 600.0, detourSeconds = 10.0)
        assertEquals("On route", alongRoutePinLabel(onRouteNonFuel, null))
        assertEquals("On route\u00A0· 600\u00A0m", alongRouteDetourLabel(onRouteNonFuel, DistanceUnit.Kilometres))

        val unknownTime = AlongRoutePlace(whollyUnnamed, detourMeters = 180.0, alongMeters = 900.0, detourSeconds = null)
        assertNull(alongRoutePinLabel(unknownTime, null))
        assertEquals("900\u00A0m\u00A0· 180\u00A0m off route", alongRouteDetourLabel(unknownTime, DistanceUnit.Kilometres))

        val clock = PlaceClock(Instant.fromEpochSeconds(1_700_040_000L), TimeZone.UTC) // ~12:00 UTC
        val point = GeoPoint(0.0, 0.0)
        assertEquals("Closed", alongRouteImportantOpeningText("Mo-Fr 00:00-01:00", clock, point)?.text)
        assertEquals("Open 24 hours", alongRouteImportantOpeningText("24/7", clock, point)?.text)
        assertNull(alongRouteImportantOpeningText("Mo-Su 06:00-22:00", clock, point))
    }

    @Test
    fun unnamedFuelStationRetainedAndSelectPlaceTracksSelection() =
        runTest {
            val unnamedFuel =
                OfflinePlace(
                    name = "",
                    osm = OsmId(OsmType.Node, 9200),
                    key = "amenity",
                    value = "fuel",
                    category = "Petrol station",
                    facts = mapOf("brand" to "Q8"),
                    point = GeoPoint(47.3750, 8.5440),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(listOf(unnamedFuel), "overpass")
                }
            val controller = AlongRouteController(AlongRouteSearch(fakeSearch), { listOf(60.0) }, this)
            controller.pickTile(AlongRouteTile.Fuel, directions)
            advanceUntilIdle()

            val firstState = controller.state.value
            assertEquals(1, firstState.results.size)
            val firstUri =
                firstState.results
                    .single()
                    .result.place.uri
            val firstId = firstState.searchId

            controller.selectPlace(firstUri)
            assertEquals(
                firstUri,
                controller.state.value.selectedPlace
                    ?.result
                    ?.place
                    ?.uri,
            )

            controller.selectPlace(null)
            assertNull(controller.state.value.selectedPlace)

            controller.pickTile(AlongRouteTile.Coffee, directions)
            advanceUntilIdle()
            assertTrue(controller.state.value.searchId > firstId)
            assertNull(controller.state.value.selectedUri)
        }

    @Test
    fun behindStartHandlesLateralGpsOffsetNearFirstVertexAndOmitsZeroMeters() {
        // Road runs north along lon=8.5400: p0 -> p1 (3 m north of driver latitude) -> p2 (200 m north).
        // Even with 25 m and 45 m lateral GPS offsets near p1, projecting onto segment 0 keeps the
        // forward heading north, so stations 45 m and 50 m behind are excluded and ahead stations stay.
        val p0 = GeoPoint(47.3790, 8.5400)
        val p1 = GeoPoint(47.38003, 8.5400)
        val p2 = GeoPoint(47.3820, 8.5400)
        val offsetRoute = Route(listOf(p0, p1, p2), seconds = 120.0, meters = 310.0)
        val behind45 = GeoPoint(47.3796, 8.5400) // ~45 m south behind the car
        val behind50 = GeoPoint(47.37955, 8.5400) // ~50 m south behind the car
        val besideRoadAhead = GeoPoint(47.3805, 8.5404) // ~55 m north ahead

        for (gpsOffset in listOf(GeoPoint(47.3800, 8.54033), GeoPoint(47.3800, 8.54060))) {
            val progress = routeProgress(offsetRoute, gpsOffset)
            val ahead = routePointsAhead(offsetRoute, progress, gpsOffset)
            val heading = routeStartHeading(offsetRoute, progress)
            assertTrue(isBehindPolylineStart(behind45, ahead, startHeading = heading))
            assertTrue(isBehindPolylineStart(behind50, ahead, startHeading = heading))
            assertFalse(isBehindPolylineStart(besideRoadAhead, ahead, startHeading = heading))
        }

        val cafe =
            SearchResult(
                place = PlaceRef("osm:node/77", "Roadside", GeoPoint(47.38, 8.54), null, PlaceSource.Map),
                kind = PlaceKind.Cafe,
            )
        val rightHere = AlongRoutePlace(cafe, detourMeters = 80.0, alongMeters = 0.0, detourSeconds = 120.0)
        assertEquals("+2\u00A0min", alongRouteDetourLabel(rightHere, DistanceUnit.Kilometres))
        val rightHereNoTime = AlongRoutePlace(cafe, detourMeters = 80.0, alongMeters = 0.0, detourSeconds = null)
        assertEquals("80\u00A0m off route", alongRouteDetourLabel(rightHereNoTime, DistanceUnit.Kilometres))
    }

    @Test
    fun sharpTurnAheadDoesNotDropPlaceBeforeTurnAndDropsBehindAtTenAndFortyMeters() {
        // Route runs 111 m north to a sharp 90° right turn (p1 -> p2 east).
        // A station 5.5 m before the turn and 25 m west sits just ahead/beside before the turn;
        // a station 50 m behind the driver is excluded whether 10 m, 40 m, or 0.2 m before the turn.
        val p0 = GeoPoint(47.3790, 8.5400)
        val p1 = GeoPoint(47.3800, 8.5400)
        val p2 = GeoPoint(47.3800, 8.5426)
        val turnRoute = Route(listOf(p0, p1, p2), seconds = 60.0, meters = 307.0)
        val beforeTurnOutside = GeoPoint(47.37995, 8.53967)

        val driver10 = GeoPoint(47.37991, 8.5400)
        val progress10 = routeProgress(turnRoute, driver10)
        val ahead10 = routePointsAhead(turnRoute, progress10, driver10)
        val heading10 = routeStartHeading(turnRoute, progress10)
        val behind50From10 = GeoPoint(47.37946, 8.5400)
        assertFalse(isBehindPolylineStart(beforeTurnOutside, ahead10, startHeading = heading10))
        assertTrue(isBehindPolylineStart(behind50From10, ahead10, startHeading = heading10))

        val driver40 = GeoPoint(47.37964, 8.5400)
        val progress40 = routeProgress(turnRoute, driver40)
        val ahead40 = routePointsAhead(turnRoute, progress40, driver40)
        val heading40 = routeStartHeading(turnRoute, progress40)
        val behind50From40 = GeoPoint(47.37919, 8.5400)
        assertFalse(isBehindPolylineStart(beforeTurnOutside, ahead40, startHeading = heading40))
        assertTrue(isBehindPolylineStart(behind50From40, ahead40, startHeading = heading40))

        // Even 0.2 m before the turn vertex, segment 0's heading keeps the behind check aligned with p0 -> p1.
        val driverNearVertex = GeoPoint(47.379998, 8.5400)
        val progressNear = routeProgress(turnRoute, driverNearVertex)
        val aheadNear = routePointsAhead(turnRoute, progressNear, driverNearVertex)
        val headingNear = routeStartHeading(turnRoute, progressNear)
        assertFalse(isBehindPolylineStart(beforeTurnOutside, aheadNear, startHeading = headingNear))
        assertTrue(isBehindPolylineStart(behind50From10, aheadNear, startHeading = headingNear))

        // Without progress, routePointsAhead keeps starting at position and isBehindPolylineStart uses first two points.
        val aheadNoProgress = routePointsAhead(turnRoute, null, driver40)
        assertEquals(driver40, aheadNoProgress.first())
        assertFalse(isBehindPolylineStart(beforeTurnOutside, aheadNoProgress))
        assertTrue(isBehindPolylineStart(behind50From40, aheadNoProgress))

        // At t == 1.0 across the prime meridian (0.0 lon), start snaps cleanly to segEnd with no 1-ULP stub.
        val pmStart = GeoPoint(51.5000, -0.0010)
        val pmTurn = GeoPoint(51.5000, 0.0005)
        val pmEnd = GeoPoint(51.5020, 0.0005)
        val pmRoute = Route(listOf(pmStart, pmTurn, pmEnd), seconds = 30.0, meters = 300.0)
        val pmPos = GeoPoint(51.5000, 0.0006)
        val pmProgress =
            RouteProgress(
                segment = 0,
                along = 100.0,
                offBy = 5.0,
                offRoute = false,
                arrived = false,
                nextStep = null,
                toNextStep = 200.0,
                metersLeft = 200.0,
                secondsLeft = 20.0,
                ahead = 90.0,
            )
        val pmAhead = routePointsAhead(pmRoute, pmProgress, pmPos)
        assertEquals(listOf(pmTurn, pmEnd), pmAhead)
    }

    @Test
    fun alongControllerExcludesBehindStationsWithLateralGpsOffsetAndKeepsPlaceBeforeSharpTurn() =
        runTest {
            val p0 = GeoPoint(47.3790, 8.5400)
            val p1 = GeoPoint(47.3800, 8.5400)
            val p2 = GeoPoint(47.3800, 8.5426)
            val turnRoute = Route(listOf(p0, p1, p2), seconds = 60.0, meters = 307.0)
            val driverNearTurn = GeoPoint(47.379998, 8.53967) // 0.2 m south of turn, 25 m west laterally
            val progress = routeProgress(turnRoute, driverNearTurn)
            val dir =
                Directions(
                    placeUri = "osm:node/99",
                    place = p2,
                    mode = TravelMode.Car,
                    position = driverNearTurn,
                    status = RouteStatus.Found(turnRoute, "https://valhalla.test"),
                    guiding = true,
                    progress = progress,
                )
            val beforeTurn =
                OfflinePlace(
                    name = "Before Turn Cafe",
                    osm = OsmId(OsmType.Node, 9301),
                    key = "amenity",
                    value = "cafe",
                    category = "Café",
                    point = GeoPoint(47.37995, 8.53967),
                )
            val behind50 =
                OfflinePlace(
                    name = "Behind 50m Cafe",
                    osm = OsmId(OsmType.Node, 9302),
                    key = "amenity",
                    value = "cafe",
                    category = "Café",
                    point = GeoPoint(47.37950, 8.5400),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(beforeTurn, behind50), "overpass")
                }
            val controller =
                AlongRouteController(
                    AlongRouteSearch(fakeSearch, io = StandardTestDispatcher(testScheduler)),
                    { pts -> pts.map { 30.0 } },
                    this,
                )
            controller.pickTile(AlongRouteTile.Coffee, dir)
            advanceUntilIdle()
            assertEquals(
                listOf("Before Turn Cafe"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
        }

    @Test
    fun alongControllerWithoutProgressYetStartsAtDriverOnTheRoadAndDropsStationsBehind() =
        runTest {
            // Before guidance's first fix there is no progress: the driver is 10 m beside the road,
            // 2 m before route point p1. The corridor starts where the driver is on the road and heads
            // north along p0 -> p1, so a cafe 45 m behind is gone and one ahead stays.
            val p0 = GeoPoint(47.3790, 8.5400)
            val p1 = GeoPoint(47.38003, 8.5400)
            val p2 = GeoPoint(47.3820, 8.5400)
            val road = Route(listOf(p0, p1, p2), seconds = 120.0, meters = 310.0)
            val driver = GeoPoint(47.38001, 8.54013)
            val dir =
                Directions(
                    placeUri = "osm:node/99",
                    place = p2,
                    mode = TravelMode.Car,
                    position = driver,
                    status = RouteStatus.Found(road, "https://valhalla.test"),
                    guiding = true,
                    progress = null,
                )
            val ahead = OfflinePlace("Ahead Cafe", OsmId(OsmType.Node, 9401), "amenity", "cafe", "Café", GeoPoint(47.3805, 8.5404))
            val behind = OfflinePlace("Behind Cafe", OsmId(OsmType.Node, 9402), "amenity", "cafe", "Café", GeoPoint(47.3796, 8.5400))
            val controller =
                AlongRouteController(
                    AlongRouteSearch(corridorSearch(listOf(ahead, behind)), io = StandardTestDispatcher(testScheduler)),
                    { pts -> pts.map { 30.0 } },
                    this,
                )
            controller.pickTile(AlongRouteTile.Coffee, dir)
            advanceUntilIdle()
            assertEquals(
                listOf("Ahead Cafe"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
        }

    @Test
    fun cheapestKeptOverRerouteThenSwitchedOffWhileMinutesLoadGivesTheShownPlacesMinutes() =
        runTest {
            var gate: CompletableDeferred<Unit>? = null
            var calls = 0
            val controller =
                fuelCorridorController(this) { pts ->
                    calls++
                    val waitFor = gate
                    gate = null
                    waitFor?.await()
                    // The two farthest (cheapest) stations get no minutes from the router.
                    pts.map { if (it.lat > 47.400) null else 60.0 + (it.lat - 47.37) * 10_000 }
                }
            controller.pickTile(AlongRouteTile.Fuel, fuelDirections)
            advanceUntilIdle()
            controller.toggleCheapestFuel()
            advanceUntilIdle()
            assertTrue(controller.state.value.sortByCheapest)

            val minutesLoad = CompletableDeferred<Unit>()
            gate = minutesLoad
            controller.pickTile(AlongRouteTile.Fuel, fuelDirections, preserveFuelFilter = true)
            advanceUntilIdle()
            assertTrue(controller.state.value.sortByCheapest)
            assertTrue(controller.state.value.computingDetours)
            controller.toggleCheapestFuel()
            assertFalse(controller.state.value.sortByCheapest)
            val callsBefore = calls
            minutesLoad.complete(Unit)
            advanceUntilIdle()

            val shown = controller.state.value.results
            val nearest =
                shown.filter {
                    it.result.place.point!!
                        .lat < 47.378
                }
            assertEquals(2, nearest.size)
            assertTrue(nearest.all { it.detourSeconds != null }, "nearest stations without minutes: $nearest")
            assertEquals(callsBefore + 1, calls)
        }

    @Test
    fun cheapestKeptOverRerouteWithEmptyMinutesAsksTheRouterOnce() =
        runTest {
            var calls = 0
            var noMinutes = false
            val controller =
                fuelCorridorController(this) { pts ->
                    calls++
                    if (noMinutes) pts.map { null } else pts.map { 120.0 }
                }
            controller.pickTile(AlongRouteTile.Fuel, fuelDirections)
            advanceUntilIdle()
            controller.toggleCheapestFuel()
            advanceUntilIdle()
            assertTrue(controller.state.value.sortByCheapest)

            noMinutes = true
            val callsBefore = calls
            controller.pickTile(AlongRouteTile.Fuel, fuelDirections, preserveFuelFilter = true)
            advanceUntilIdle()
            assertTrue(controller.state.value.sortByCheapest)
            assertEquals(callsBefore + 1, calls)
        }

    private val fuelRoute = Route(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.4300, 8.5400)), seconds = 300.0, meters = 6_670.0)

    private val fuelDirections =
        Directions(
            placeUri = "osm:node/98",
            place = GeoPoint(47.4300, 8.5400),
            mode = TravelMode.Car,
            position = GeoPoint(47.3700, 8.5400),
            status = RouteStatus.Found(fuelRoute, "https://valhalla.test"),
            guiding = true,
            progress = routeProgress(fuelRoute, GeoPoint(47.3700, 8.5400)),
        )

    /** Ten stations from the fuel file along [fuelRoute], each farther one cheaper. */
    private fun fuelCorridorController(
        scope: TestScope,
        grades: List<FuelGrade> = listOf(FuelGrade.Diesel),
        detourSeconds: suspend (List<GeoPoint>) -> List<Double?>,
    ): AlongRouteController {
        val meta =
            FuelCountryMeta(
                country = "it",
                sourceName = "Test Fuel",
                sourceUrl = "https://fuel.test/",
                rhythmHours = 24,
                priceRhythmHours = 24,
                fetchedAt = 1_798_326_000L,
                file = "it.json.gz",
            )
        val stations =
            (0 until 10).map { i ->
                FuelStation(
                    "f$i",
                    "it",
                    47.3710 + i * 0.004,
                    8.5402,
                    brand = "Brand $i",
                    prices = grades.map { grade -> FuelPriceEntry(grade, 1.900 - i * 0.02, selfServe = true) },
                )
            }
        val lookup =
            object : FuelPriceLookup {
                override suspend fun countriesForArea(area: SearchArea): List<String> = emptyList()

                override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = listOf("it")

                override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer =
                    FuelCountriesAnswer(mapOf("it" to LoadedFuelCountry(meta, stations)))

                override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
            }
        return AlongRouteController(
            AlongRouteSearch(corridorSearch(emptyList()), fuelPrices = lookup, io = StandardTestDispatcher(scope.testScheduler)),
            detourSeconds,
            scope,
        )
    }

    private fun corridorSearch(places: List<OfflinePlace>) =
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
            ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

            override suspend fun overpassCorridor(
                category: SearchCategory,
                bands: List<CorridorBand>,
                box: GeoBox,
                centre: GeoPoint,
            ) = SourceAnswer.Answered(places, "overpass")
        }

    @Test
    fun onVehicleChangedDoesNotRerequestDetoursForFuelOrFood() =
        runTest {
            var vehicleLength: Double? = 6.0
            var detourRequests = 0
            val cafe =
                OfflinePlace(
                    name = "Corridor Café",
                    osm = OsmId(OsmType.Node, 5501),
                    key = "amenity",
                    value = "cafe",
                    category = "Café",
                    point = mid,
                )
            val fuel =
                OfflinePlace(
                    name = "Corridor Tankstelle",
                    osm = OsmId(OsmType.Node, 5502),
                    key = "amenity",
                    value = "fuel",
                    category = "Petrol station",
                    point = mid,
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> =
                        SourceAnswer.Answered(
                            if (category.tags.any { it.value == "fuel" }) listOf(fuel) else listOf(cafe),
                            "overpass",
                        )
                }
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            vehicleLengthMeters = { vehicleLength },
                        ),
                    detourSeconds = { points ->
                        detourRequests++
                        points.map { null }
                    },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Fuel, directions)
            advanceUntilIdle()
            assertEquals(1, detourRequests)
            vehicleLength = 8.0
            controller.onVehicleChanged()
            advanceUntilIdle()
            assertEquals(1, detourRequests)

            controller.pickTile(AlongRouteTile.Food, directions)
            advanceUntilIdle()
            assertEquals(2, detourRequests)
            vehicleLength = 9.0
            controller.onVehicleChanged()
            advanceUntilIdle()
            assertEquals(2, detourRequests)
        }

    @Test
    fun antimeridianCorridorKeepsAheadStationsAndDropsBehindAcrossDateLine() =
        runTest {
            val p0 = GeoPoint(-16.8000, 179.9900)
            val p1 = GeoPoint(-16.8000, -179.9900)
            val p2 = GeoPoint(-16.8000, -179.9600)
            val road = Route(listOf(p0, p1, p2), seconds = 300.0, meters = 5_300.0)
            val driver = GeoPoint(-16.8000, 179.9950)
            val progress = routeProgress(road, driver)

            val aheadShort = routePointsAhead(road, progress, driver, maxMeters = 1_500.0)
            assertTrue(aheadShort.size >= 2)
            assertTrue(kotlin.math.abs(aheadShort.first().lon) > 179.9, "projected start jumped: ${aheadShort.first()}")
            assertTrue(kotlin.math.abs(aheadShort.last().lon) > 179.9, "truncated end jumped: ${aheadShort.last()}")

            val sampled = samplePolyline(listOf(p0, p1), maxSamples = 3)
            assertTrue(kotlin.math.abs(sampled[1].lon) > 179.9, "samplePolyline midpoint jumped: ${sampled[1]}")

            val bands = corridorBands(aheadShort)
            assertTrue(bands.isNotEmpty())
            assertTrue(
                bands.all { band -> band.points.all { kotlin.math.abs(it.lon) > 179.9 } },
                "corridor band point jumped across antimeridian: $bands",
            )

            val dir =
                Directions(
                    placeUri = "osm:node/180",
                    place = p2,
                    mode = TravelMode.Car,
                    position = driver,
                    status = RouteStatus.Found(road, "https://valhalla.test"),
                    guiding = true,
                    progress = progress,
                )
            val aheadCafe =
                OfflinePlace("Taveuni Cafe", OsmId(OsmType.Node, 9501), "amenity", "cafe", "Café", GeoPoint(-16.8000, -179.9950))
            val behindCafe =
                OfflinePlace("Behind DateLine Cafe", OsmId(OsmType.Node, 9502), "amenity", "cafe", "Café", GeoPoint(-16.8000, 179.9910))
            var askedArea: SearchArea? = null
            var askedPinakesWithin: GeoBox? = GeoBox(-1.0, -1.0, 1.0, 1.0)
            val fakeSearch =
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
                    ): SourceAnswer<PinakesAnswer> {
                        askedArea = area
                        askedPinakesWithin = within
                        return SourceAnswer.Answered(PinakesAnswer(), "pinakes")
                    }

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(aheadCafe, behindCafe), "overpass")
                }
            val controller =
                AlongRouteController(
                    AlongRouteSearch(fakeSearch, io = StandardTestDispatcher(testScheduler)),
                    { pts -> pts.map { 30.0 } },
                    this,
                )
            controller.pickTile(AlongRouteTile.Coffee, dir)
            advanceUntilIdle()

            assertEquals(
                listOf("Taveuni Cafe"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
            val capturedArea = assertNotNull(askedArea)
            assertNull(capturedArea.view)
            assertNull(askedPinakesWithin)
            assertTrue(capturedArea.halfDiagonalMeters < 15_000.0, "halfDiagonal=${capturedArea.halfDiagonalMeters}")

            // Heading on the west side (179.990 -> 179.995) with an ahead point across the date line (-179.995).
            assertFalse(
                isBehindPolylineStart(
                    point = GeoPoint(-16.8000, -179.9950),
                    polyline = listOf(GeoPoint(-16.8000, 179.9950), GeoPoint(-16.8000, -179.9900)),
                    alongMeters = 0.0,
                    startHeading = GeoPoint(-16.8000, 179.9900) to GeoPoint(-16.8000, 179.9950),
                ),
            )
            // Normal non-crossing corridorBox stays tight.
            val zurichBox = corridorBox(listOf(start, end))
            assertTrue(zurichBox.west > 8.5 && zurichBox.east < 8.6, "zurichBox=$zurichBox")
        }

    @Test
    fun routeStartHeadingFallsBackBackwardOnTrailingZeroLengthSegmentAndDropsBehindStations() =
        runTest {
            val p0 = GeoPoint(47.3790, 8.5400)
            val p1 = GeoPoint(47.3800, 8.5400)
            val duplicateTail = Route(listOf(p0, p1, p1), seconds = 60.0, meters = 111.0)
            val progress =
                RouteProgress(
                    segment = 1,
                    along = 111.0,
                    offBy = 0.0,
                    offRoute = false,
                    arrived = false,
                    nextStep = null,
                    toNextStep = 0.0,
                    metersLeft = 0.0,
                    secondsLeft = 0.0,
                    ahead = 0.0,
                )
            assertEquals(p0 to p1, routeStartHeading(duplicateTail, progress))

            val dir =
                Directions(
                    placeUri = "osm:node/97",
                    place = p1,
                    mode = TravelMode.Car,
                    position = p1,
                    status = RouteStatus.Found(duplicateTail, "https://valhalla.test"),
                    guiding = true,
                    progress = progress,
                )
            val aheadCafe = OfflinePlace("Ahead End Cafe", OsmId(OsmType.Node, 9601), "amenity", "cafe", "Café", GeoPoint(47.3805, 8.5400))
            val behindCafe =
                OfflinePlace("Behind End Cafe", OsmId(OsmType.Node, 9602), "amenity", "cafe", "Café", GeoPoint(47.3795, 8.5400))
            val controller =
                AlongRouteController(
                    AlongRouteSearch(corridorSearch(listOf(aheadCafe, behindCafe)), io = StandardTestDispatcher(testScheduler)),
                    { pts -> pts.map { 30.0 } },
                    this,
                )
            controller.pickTile(AlongRouteTile.Coffee, dir)
            advanceUntilIdle()

            assertEquals(
                listOf("Ahead End Cafe"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
        }

    @Test
    fun preserveFuelFilterOnlyCarriesCheapestAndGradeForSameTileAndQuery() =
        runTest {
            val controller =
                fuelCorridorController(
                    this,
                    grades = listOf(FuelGrade.Diesel, FuelGrade.Petrol95),
                ) { pts -> pts.map { 60.0 } }

            controller.pickTile(AlongRouteTile.Fuel, fuelDirections)
            advanceUntilIdle()
            controller.setFuelGrade(FuelGrade.Petrol95)
            controller.toggleCheapestFuel()
            advanceUntilIdle()
            assertTrue(controller.state.value.sortByCheapest)
            assertEquals(FuelGrade.Petrol95, controller.state.value.activeFuelGrade)

            // Switching to another tile must not inherit Cheapest or the fuel grade.
            controller.pickTile(AlongRouteTile.Coffee, fuelDirections, preserveFuelFilter = true)
            advanceUntilIdle()
            assertFalse(controller.state.value.sortByCheapest)
            assertNull(controller.state.value.activeFuelGrade)

            // Re-enable on Fuel with Petrol95, then verify switching from tile to text query resets both.
            controller.pickTile(AlongRouteTile.Fuel, fuelDirections)
            advanceUntilIdle()
            controller.setFuelGrade(FuelGrade.Petrol95)
            controller.toggleCheapestFuel()
            advanceUntilIdle()
            assertTrue(controller.state.value.sortByCheapest)
            assertEquals(FuelGrade.Petrol95, controller.state.value.activeFuelGrade)
            controller.searchText("Fuel", fuelDirections, preserveFuelFilter = true)
            advanceUntilIdle()
            assertFalse(controller.state.value.sortByCheapest)
            assertEquals(FuelGrade.Diesel, controller.state.value.activeFuelGrade)

            // Different text query resets, whereas the exact same text query preserves.
            controller.searchText("petrol station", fuelDirections)
            advanceUntilIdle()
            controller.setFuelGrade(FuelGrade.Petrol95)
            controller.toggleCheapestFuel()
            advanceUntilIdle()
            assertTrue(controller.state.value.sortByCheapest)
            assertEquals(FuelGrade.Petrol95, controller.state.value.activeFuelGrade)
            controller.searchText("petrol station", fuelDirections, preserveFuelFilter = true)
            advanceUntilIdle()
            assertTrue(controller.state.value.sortByCheapest)
            assertEquals(FuelGrade.Petrol95, controller.state.value.activeFuelGrade)
            controller.searchText("gas station", fuelDirections, preserveFuelFilter = true)
            advanceUntilIdle()
            assertFalse(controller.state.value.sortByCheapest)
            assertEquals(FuelGrade.Diesel, controller.state.value.activeFuelGrade)

            // Backing out to tiles clears the active search, so preserveFuelFilter no longer applies.
            controller.pickTile(AlongRouteTile.Fuel, fuelDirections)
            advanceUntilIdle()
            controller.toggleCheapestFuel()
            advanceUntilIdle()
            controller.backToTiles()
            controller.pickTile(AlongRouteTile.Fuel, fuelDirections, preserveFuelFilter = true)
            advanceUntilIdle()
            assertFalse(controller.state.value.sortByCheapest)
        }

    @Test
    fun alongRouteFuelSearchUsesVehicleFuelAndUpdatesOnVehicleChangeUnlessUserPickedGrade() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val start = GeoPoint(48.8566, 2.3522)
            val mid = GeoPoint(48.8580, 2.3522)
            val end = GeoPoint(48.8600, 2.3522)
            val route = Route(listOf(start, mid, end), meters = 400.0, seconds = 60.0, steps = emptyList())
            val directions =
                Directions(
                    placeUri = "osm:node/901",
                    place = end,
                    mode = TravelMode.Car,
                    position = start,
                    status = RouteStatus.Found(route, "https://valhalla.example"),
                )
            val stationA =
                OfflinePlace(
                    name = "Station Alpha",
                    osm = OsmId(OsmType.Node, 6601),
                    key = "amenity",
                    value = "fuel",
                    category = "Petrol station",
                    point = mid,
                )
            val stationB =
                OfflinePlace(
                    name = "Station Beta",
                    osm = OsmId(OsmType.Node, 6602),
                    key = "amenity",
                    value = "fuel",
                    category = "Petrol station",
                    point = GeoPoint(48.8584, 2.3522),
                )
            val frMeta =
                FuelCountryMeta(
                    country = "fr",
                    sourceName = "Ministry of Economy",
                    sourceUrl = "https://www.prix-carburants.gouv.fr/",
                    rhythmHours = 24,
                    priceRhythmHours = 720,
                    fetchedAt = 1_796_996_400L,
                    file = "fr.json.gz",
                )
            var fuelCountries =
                mapOf(
                    "fr" to
                        LoadedFuelCountry(
                            frMeta,
                            listOf(
                                FuelStation(
                                    "fr1",
                                    "fr",
                                    mid.lat,
                                    mid.lon,
                                    name = "Station Alpha",
                                    prices =
                                        listOf(
                                            FuelPriceEntry(FuelGrade.Diesel, 1.599),
                                            FuelPriceEntry(FuelGrade.Petrol95, 1.849),
                                            FuelPriceEntry(FuelGrade.Lpg, 0.999),
                                        ),
                                ),
                                FuelStation(
                                    "fr2",
                                    "fr",
                                    48.8584,
                                    2.3522,
                                    name = "Station Beta",
                                    prices =
                                        listOf(
                                            FuelPriceEntry(FuelGrade.Diesel, 1.649),
                                            FuelPriceEntry(FuelGrade.Petrol95, 1.789),
                                        ),
                                ),
                            ),
                        ),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(stationA, stationB), "overpass")
                }
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea) = listOf("fr")

                    override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("fr")

                    override suspend fun loadCountries(countries: List<String>) = FuelCountriesAnswer(fuelCountries)

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }
            var vehicleFuel: String? = "fuel:octane_95"
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            fuelPrices = fuelLookup,
                            io = dispatcher,
                            preferredFuel = { vehicleFuel },
                        ),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )

            // Fuel tile adopts My vehicle's fuel (Petrol 95) instead of Diesel.
            controller.pickTile(AlongRouteTile.Fuel, directions)
            advanceUntilIdle()
            assertEquals(FuelGrade.Petrol95, controller.state.value.activeFuelGrade)

            // Explicit fuel query overrides My vehicle.
            controller.searchText("lpg", directions)
            advanceUntilIdle()
            assertEquals(FuelGrade.Lpg, controller.state.value.activeFuelGrade)

            // Re-open Fuel tile and toggle Cheapest, then switch My vehicle to Diesel and unsupported Hydrogen.
            controller.pickTile(AlongRouteTile.Fuel, directions)
            advanceUntilIdle()
            controller.toggleCheapestFuel()
            assertEquals(FuelGrade.Petrol95, controller.state.value.activeFuelGrade)
            assertEquals(
                "Station Beta",
                controller.state.value.results
                    .first()
                    .result.place.name,
            )

            vehicleFuel = "fuel:diesel"
            controller.onVehicleChanged()
            assertEquals(FuelGrade.Diesel, controller.state.value.activeFuelGrade)
            assertEquals(
                "Station Alpha",
                controller.state.value.results
                    .first()
                    .result.place.name,
            )

            vehicleFuel = "fuel:hydrogen"
            controller.onVehicleChanged()
            assertNull(controller.state.value.activeFuelGrade)
            assertFalse(controller.state.value.sortByCheapest)
            controller.toggleCheapestFuel()
            assertTrue(controller.state.value.sortByCheapest)
            assertEquals(FuelGrade.Diesel, controller.state.value.activeFuelGrade)

            // Once the user explicitly picks a grade from the dropdown, My vehicle changes keep it.
            controller.setFuelGrade(FuelGrade.Lpg)
            vehicleFuel = "fuel:diesel"
            controller.onVehicleChanged()
            assertEquals(FuelGrade.Lpg, controller.state.value.activeFuelGrade)

            // Rerouting (preserveFuelFilter = true) keeps the manual grade when present on the new corridor.
            controller.pickTile(AlongRouteTile.Fuel, directions, preserveFuelFilter = true)
            advanceUntilIdle()
            assertEquals(FuelGrade.Lpg, controller.state.value.activeFuelGrade)
            vehicleFuel = "fuel:octane_95"
            controller.onVehicleChanged()
            assertEquals(FuelGrade.Lpg, controller.state.value.activeFuelGrade)

            // When the manually picked grade is absent from the new corridor, reroute falls back to My vehicle
            // and resumes tracking My vehicle changes.
            fuelCountries =
                mapOf(
                    "fr" to
                        LoadedFuelCountry(
                            meta = frMeta,
                            stations =
                                listOf(
                                    FuelStation(
                                        id = "s-a",
                                        country = "fr",
                                        lat = mid.lat,
                                        lon = mid.lon,
                                        brand = "Alpha",
                                        prices =
                                            listOf(
                                                FuelPriceEntry(FuelGrade.Diesel, 1.599),
                                                FuelPriceEntry(FuelGrade.Petrol95, 1.799),
                                            ),
                                    ),
                                    FuelStation(
                                        id = "s-b",
                                        country = "fr",
                                        lat = 48.8584,
                                        lon = 2.3522,
                                        brand = "Beta",
                                        prices =
                                            listOf(
                                                FuelPriceEntry(FuelGrade.Diesel, 1.699),
                                                FuelPriceEntry(FuelGrade.Petrol95, 1.749),
                                            ),
                                    ),
                                ),
                        ),
                )
            controller.pickTile(AlongRouteTile.Fuel, directions, preserveFuelFilter = true)
            advanceUntilIdle()
            assertEquals(FuelGrade.Petrol95, controller.state.value.activeFuelGrade)
            vehicleFuel = "fuel:diesel"
            controller.onVehicleChanged()
            assertEquals(FuelGrade.Diesel, controller.state.value.activeFuelGrade)
        }

    @Test
    fun alongRoutePinLabelWithoutClockRejectsCountryMax() {
        val luMeta =
            FuelCountryMeta(
                country = "lu",
                sourceName = "STATEC",
                sourceUrl = "https://statistiques.public.lu/",
                rhythmHours = 24,
                priceRhythmHours = 720,
                fetchedAt = 1_798_500_000L,
                file = "lu.json.gz",
            )
        val countryMax =
            FuelStationPrices(
                station =
                    FuelStation(
                        id = "lu-max",
                        country = "lu",
                        lat = 49.6116,
                        lon = 6.1319,
                        prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.745)),
                    ),
                meta = luMeta,
                isCountryMax = true,
            )
        val result =
            SearchResult(
                place = PlaceRef("osm:node/4001", "Esso", GeoPoint(49.6116, 6.1319), null, PlaceSource.Map),
                kind = PlaceKind.Fuel,
                fuelPrices = countryMax,
            )
        val detourStop =
            AlongRoutePlace(result, detourMeters = 120.0, alongMeters = 1_000.0, detourSeconds = 120.0, fuelPrices = countryMax)
        val onRouteStop = AlongRoutePlace(result, detourMeters = 10.0, alongMeters = 500.0, detourSeconds = 10.0, fuelPrices = countryMax)
        assertEquals("+2 min", alongRoutePinLabel(detourStop, FuelGrade.Diesel))
        assertEquals("On route", alongRoutePinLabel(onRouteStop, FuelGrade.Diesel))

        val twMeta =
            FuelCountryMeta(
                country = "tw",
                sourceName = "CPC Corporation, Taiwan",
                sourceUrl = "https://www.cpc.com.tw/",
                currency = "TWD",
                rhythmHours = 24,
                priceRhythmHours = 192,
                fetchedAt = 1_798_934_400L,
                file = "tw.json.gz",
            )
        val countryList =
            FuelStationPrices(
                station =
                    FuelStation(
                        id = "list:tw",
                        country = "tw",
                        lat = 25.0330,
                        lon = 121.5654,
                        prices = listOf(FuelPriceEntry(FuelGrade.Petrol92, 31.2, currency = "TWD")),
                    ),
                meta = twMeta,
                isCountryList = true,
            )
        val twDetour = AlongRoutePlace(result.copy(fuelPrices = countryList), 120.0, 1_000.0, 120.0, fuelPrices = countryList)
        val twOnRoute = AlongRoutePlace(result.copy(fuelPrices = countryList), 10.0, 500.0, 10.0, fuelPrices = countryList)
        assertEquals("+2 min", alongRoutePinLabel(twDetour, FuelGrade.Petrol92))
        assertEquals("On route", alongRoutePinLabel(twOnRoute, FuelGrade.Petrol92))
    }

    @Test
    fun rerouteKeepsCheapestWhenVehicleFuelAbsentAndLengthChangeKeepsFuelChoice() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val start = GeoPoint(48.8566, 2.3522)
            val mid = GeoPoint(48.8580, 2.3522)
            val end = GeoPoint(48.8600, 2.3522)
            val route = Route(listOf(start, mid, end), meters = 400.0, seconds = 60.0, steps = emptyList())
            val directions =
                Directions(
                    placeUri = "osm:node/901",
                    place = end,
                    mode = TravelMode.Car,
                    position = start,
                    status = RouteStatus.Found(route, "https://valhalla.example"),
                )
            val stationA =
                OfflinePlace("Station Alpha", OsmId(OsmType.Node, 6601), "amenity", "fuel", "Petrol station", mid)
            val stationB =
                OfflinePlace("Station Beta", OsmId(OsmType.Node, 6602), "amenity", "fuel", "Petrol station", GeoPoint(48.8584, 2.3522))
            val frMeta =
                FuelCountryMeta(
                    country = "fr",
                    sourceName = "Ministry of Economy",
                    sourceUrl = "https://www.prix-carburants.gouv.fr/",
                    rhythmHours = 24,
                    priceRhythmHours = 720,
                    fetchedAt = 1_796_996_400L,
                    file = "fr.json.gz",
                )
            var fuelCountries =
                mapOf(
                    "fr" to
                        LoadedFuelCountry(
                            frMeta,
                            listOf(
                                FuelStation(
                                    "fr1",
                                    "fr",
                                    mid.lat,
                                    mid.lon,
                                    name = "Station Alpha",
                                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.599), FuelPriceEntry(FuelGrade.Petrol95, 1.849)),
                                ),
                                FuelStation(
                                    "fr2",
                                    "fr",
                                    48.8584,
                                    2.3522,
                                    name = "Station Beta",
                                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.649), FuelPriceEntry(FuelGrade.Petrol95, 1.789)),
                                ),
                            ),
                        ),
                )
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea) = listOf("fr")

                    override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("fr")

                    override suspend fun loadCountries(countries: List<String>) = FuelCountriesAnswer(fuelCountries)

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }
            var vehicleLength = 6.0
            val vehicleFuel = "fuel:hydrogen"
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            corridorSearch(listOf(stationA, stationB)),
                            fuelPrices = fuelLookup,
                            io = dispatcher,
                            vehicleLengthMeters = { vehicleLength },
                            preferredFuel = { vehicleFuel },
                        ),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Fuel, directions)
            advanceUntilIdle()
            assertNull(controller.state.value.activeFuelGrade)
            assertFalse(controller.state.value.sortByCheapest)

            controller.toggleCheapestFuel()
            assertTrue(controller.state.value.sortByCheapest)
            assertEquals(FuelGrade.Diesel, controller.state.value.activeFuelGrade)

            // Changing vehicle length alone must keep Cheapest and the active fuel grade untouched.
            vehicleLength = 8.5
            controller.onVehicleChanged()
            assertTrue(controller.state.value.sortByCheapest)
            assertEquals(FuelGrade.Diesel, controller.state.value.activeFuelGrade)

            // Rerouting keeps Cheapest and the grade when still available in the corridor.
            controller.pickTile(AlongRouteTile.Fuel, directions, preserveFuelFilter = true)
            advanceUntilIdle()
            assertTrue(controller.state.value.sortByCheapest)
            assertEquals(FuelGrade.Diesel, controller.state.value.activeFuelGrade)

            // When that grade is missing on the new corridor, reroute falls back to the first corridor grade and keeps Cheapest.
            fuelCountries =
                mapOf(
                    "fr" to
                        LoadedFuelCountry(
                            frMeta,
                            listOf(
                                FuelStation(
                                    "fr1",
                                    "fr",
                                    mid.lat,
                                    mid.lon,
                                    name = "Station Alpha",
                                    prices = listOf(FuelPriceEntry(FuelGrade.Petrol95, 1.849)),
                                ),
                                FuelStation(
                                    "fr2",
                                    "fr",
                                    48.8584,
                                    2.3522,
                                    name = "Station Beta",
                                    prices = listOf(FuelPriceEntry(FuelGrade.Petrol95, 1.789)),
                                ),
                            ),
                        ),
                )
            controller.pickTile(AlongRouteTile.Fuel, directions, preserveFuelFilter = true)
            advanceUntilIdle()
            assertTrue(controller.state.value.sortByCheapest)
            assertEquals(FuelGrade.Petrol95, controller.state.value.activeFuelGrade)
        }

    @Test
    fun alongRouteOvernightFiltersFilterLocallyRequestMissingDetoursAndKeepAcrossReroute() =
        runTest {
            val winterClock = PlaceClock(LocalDateTime(2026, 1, 15, 12, 0).toInstant(TimeZone.UTC), TimeZone.UTC)
            var overpassCalls = 0
            var detourCalls = 0
            val p1 =
                OfflinePlace(
                    name = "Paid Camp Closed Winter",
                    osm = OsmId(OsmType.Node, 6601),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(47.3720, 8.5401),
                    facts = mapOf("tourism" to "camp_site", "fee" to "yes", "seasonal" to "summer"),
                )
            val p2 =
                OfflinePlace(
                    name = "Free Dump Stellplatz",
                    osm = OsmId(OsmType.Node, 6602),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.3740, 8.5402),
                    facts =
                        mapOf(
                            "tourism" to "caravan_site",
                            "fee" to "no",
                            "power_supply" to "yes",
                            "water_point" to "yes",
                            "sanitary_dump_station" to "yes",
                            "opening_hours" to "24/7",
                        ),
                )
            val p3 =
                OfflinePlace(
                    name = "Free No-Dump Parking",
                    osm = OsmId(OsmType.Node, 6603),
                    key = "amenity",
                    value = "parking",
                    category = "Parking",
                    point = GeoPoint(47.3760, 8.5403),
                    facts = mapOf("amenity" to "parking", "motorhome" to "yes", "fee" to "no"),
                )
            val extraSites =
                (4..10).map { i ->
                    OfflinePlace(
                        name = "Paid Site $i",
                        osm = OsmId(OsmType.Node, 6600L + i),
                        key = "tourism",
                        value = "caravan_site",
                        category = "Caravan site",
                        point = GeoPoint(47.3710 + i * 0.0005, 8.5400),
                        facts = mapOf("tourism" to "caravan_site", "fee" to "yes"),
                    )
                }
            val allPlaces = listOf(p1, p2) + extraSites + listOf(p3)
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> {
                        overpassCalls++
                        return SourceAnswer.Answered(allPlaces, "overpass")
                    }
                }
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            clock = { winterClock },
                        ),
                    detourSeconds = { pts ->
                        detourCalls++
                        pts.map { pt -> if (pt == p3.point) 30.0 else 180.0 }
                    },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, fuelDirections)
            advanceUntilIdle()
            assertEquals(1, overpassCalls)
            assertEquals(1, detourCalls)
            assertTrue(controller.state.value.offersOvernightFilter)
            assertTrue(controller.state.value.offersNoCampsitesFilter)
            // p3 was 10th (> MAX_ALONG_RESULTS = 8) initially, so it has no detourSeconds yet.
            assertFalse(
                controller.state.value.results
                    .any { it.result.place.name == p3.name },
            )

            // Filtering by Free surfaces p3 into the shown list, triggers missing detour fetch, and orders 30s before 180s.
            controller.toggleOvernightFilter(OvernightFilter.Free)
            advanceUntilIdle()
            assertEquals(1, overpassCalls)
            assertEquals(2, detourCalls)
            assertEquals(
                listOf("Free No-Dump Parking", "Free Dump Stellplatz"),
                controller.state.value.results
                    .map { it.result.place.title },
            )

            // Filtering further by Dump, Power, Water, OpenNow, and NoCampsites leaves only p2.
            controller.toggleOvernightFilter(OvernightFilter.Dump)
            controller.toggleOvernightFilter(OvernightFilter.Power)
            controller.toggleOvernightFilter(OvernightFilter.Water)
            controller.toggleOvernightFilter(OvernightFilter.OpenNow)
            controller.toggleOvernightFilter(OvernightFilter.NoCampsites)
            advanceUntilIdle()
            assertEquals(
                listOf("Free Dump Stellplatz"),
                controller.state.value.results
                    .map { it.result.place.title },
            )

            // Reroute with preserveFuelFilter keeps active overnight filters.
            controller.pickTile(AlongRouteTile.Overnight, fuelDirections, preserveFuelFilter = true)
            advanceUntilIdle()
            assertTrue(controller.state.value.overnightFilters.free)
            assertTrue(controller.state.value.overnightFilters.dump)
            assertEquals(
                listOf("Free Dump Stellplatz"),
                controller.state.value.results
                    .map { it.result.place.title },
            )

            // Switching to another tile clears overnight filters, and campsite-only text search omits No campsites.
            controller.pickTile(AlongRouteTile.Fuel, fuelDirections)
            advanceUntilIdle()
            assertFalse(controller.state.value.overnightFilters.active)

            controller.searchText("campsite", fuelDirections)
            advanceUntilIdle()
            assertTrue(controller.state.value.offersOvernightFilter)
            assertFalse(controller.state.value.offersNoCampsitesFilter)
        }

    @Test
    fun alongRouteTextSearchWhoseSitesUseSemicolonTourismOffersChipsSummaryAndNoCampsites() =
        runTest {
            val mixedSite =
                OfflinePlace(
                    name = "River Camping Mixte",
                    osm = OsmId(OsmType.Way, 6751),
                    key = "tourism",
                    value = "caravan_site;camp_site",
                    category = categoryOf("tourism", "caravan_site;camp_site", null),
                    point = GeoPoint(47.3750, 8.5410),
                    facts = mapOf("tourism" to "caravan_site;camp_site", "fee" to "no", "power_supply" to "yes"),
                )
            val caravanSite =
                OfflinePlace(
                    name = "River Stellplatz Süd",
                    osm = OsmId(OsmType.Way, 6752),
                    key = "tourism",
                    value = "caravan_site;picnic_site",
                    category = categoryOf("tourism", "caravan_site;picnic_site", null),
                    point = GeoPoint(47.3760, 8.5415),
                    facts = mapOf("tourism" to "caravan_site;picnic_site", "fee" to "no"),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")
                }
            val offlineSearch =
                OfflinePlaceSearch { _, _ ->
                    listOf(mixedSite, caravanSite)
                }
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(fakeSearch, offline = offlineSearch, io = StandardTestDispatcher(testScheduler)),
                    detourSeconds = { points -> List(points.size) { 60.0 } },
                    scope = this,
                )

            controller.searchText("River", directions)
            advanceUntilIdle()

            assertTrue(controller.state.value.offersOvernightFilter)
            assertTrue(controller.state.value.offersNoCampsitesFilter)
            val mixedResult =
                assertNotNull(
                    controller.state.value.results
                        .firstOrNull { it.result.place.title == "River Camping Mixte" }
                        ?.result,
                )
            assertEquals(PlaceKind.CaravanSite, mixedResult.kind)
            assertEquals("Caravan site", mixedResult.place.category)
            assertEquals(
                OvernightRowSummary(priceText = "Free", hasPower = true, hasWater = false, hasDump = false),
                mixedResult.overnightSummary(),
            )

            controller.toggleOvernightFilter(OvernightFilter.Free)
            advanceUntilIdle()
            assertEquals(
                setOf("River Camping Mixte", "River Stellplatz Süd"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )

            controller.toggleOvernightFilter(OvernightFilter.NoCampsites)
            advanceUntilIdle()
            assertEquals(
                listOf("River Stellplatz Süd"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
        }

    @Test
    fun overnightAlongRouteEnforcesSemicolonTagRulesOnPinakesCardsAndExcludesUnderNoCampsites() =
        runTest {
            val refusedOsm = OsmId(OsmType.Way, 6761)
            val admittedOsm = OsmId(OsmType.Way, 6762)
            val refusedCard =
                PinakesPlace(
                    uri = "https://pubky.example/p/route-mix-refused",
                    name = "Refused Mixed Camp",
                    point = GeoPoint(47.3745, 8.5408),
                    type = "RVPark",
                    osm = refusedOsm,
                    collections = 1,
                    rank = 0,
                    typePath = listOf("Thing", "Place", "LodgingBusiness", "RVPark"),
                )
            val admittedCard =
                PinakesPlace(
                    uri = "https://pubky.example/p/route-mix-ok",
                    name = "Open Mixed Camp",
                    point = GeoPoint(47.3755, 8.5412),
                    type = "RVPark",
                    osm = admittedOsm,
                    collections = 1,
                    rank = 1,
                    typePath = listOf("Thing", "Place", "LodgingBusiness", "RVPark"),
                )
            val refusedParkingDump =
                OfflinePlace(
                    name = "Day Parking Dump",
                    osm = OsmId(OsmType.Way, 6764),
                    key = "amenity",
                    value = "parking;sanitary_dump_station",
                    category = "Parking",
                    point = GeoPoint(47.3760, 8.5413),
                    facts = mapOf("amenity" to "parking;sanitary_dump_station"),
                )
            val caravanOnly =
                OfflinePlace(
                    name = "Pure Caravan Route",
                    osm = OsmId(OsmType.Way, 6763),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.3765, 8.5415),
                    facts = mapOf("tourism" to "caravan_site"),
                )
            val keptByOsm =
                mapOf(
                    refusedOsm to mapOf("tourism" to "caravan_site;camp_site", "caravans" to "no"),
                    admittedOsm to mapOf("tourism" to "caravan_site;camp_site", "fee" to "no"),
                )
            val keptHours =
                object : KeptOpeningHours {
                    override suspend fun hoursOf(elements: Collection<OsmId>): Map<OsmId, String> = emptyMap()

                    override suspend fun factsOf(elements: Collection<OsmId>): Map<OsmId, Map<String, String>> =
                        elements.mapNotNull { id -> keptByOsm[id]?.let { id to it } }.toMap()
                }
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(listOf(refusedCard, admittedCard)), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(caravanOnly, refusedParkingDump), "overpass")
                }
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            hours = keptHours,
                            io = StandardTestDispatcher(testScheduler),
                        ),
                    detourSeconds = { points -> List(points.size) { 60.0 } },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, directions)
            advanceUntilIdle()
            assertEquals(
                setOf("Open Mixed Camp", "Pure Caravan Route"),
                controller.state.value.results
                    .map { it.result.place.title }
                    .toSet(),
            )

            controller.toggleOvernightFilter(OvernightFilter.NoCampsites)
            advanceUntilIdle()
            assertEquals(
                listOf("Pure Caravan Route"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
        }

    @Test
    fun alongRouteOvernightToggleDuringInitialDetoursTriggersMissingDetourFetch() =
        runTest {
            val initialGate = kotlinx.coroutines.CompletableDeferred<Unit>()
            var detourCalls = 0
            val p1 =
                OfflinePlace(
                    name = "Paid Camp 1",
                    osm = OsmId(OsmType.Node, 6701),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(47.3720, 8.5401),
                    facts = mapOf("tourism" to "camp_site", "fee" to "yes"),
                )
            val extras =
                (2..9).map { i ->
                    OfflinePlace(
                        name = "Paid Site $i",
                        osm = OsmId(OsmType.Node, 6700L + i),
                        key = "tourism",
                        value = "caravan_site",
                        category = "Caravan site",
                        point = GeoPoint(47.3720 + i * 0.0004, 8.5400),
                        facts = mapOf("tourism" to "caravan_site", "fee" to "yes"),
                    )
                }
            val freeLate =
                OfflinePlace(
                    name = "Late Free Stellplatz",
                    osm = OsmId(OsmType.Node, 6799),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.3770, 8.5405),
                    facts = mapOf("tourism" to "caravan_site", "fee" to "no"),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(p1) + extras + listOf(freeLate), "overpass")
                }
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(fakeSearch, io = StandardTestDispatcher(testScheduler)),
                    detourSeconds = { pts ->
                        detourCalls++
                        if (detourCalls == 1) initialGate.await()
                        pts.map { pt -> if (pt == freeLate.point) 45.0 else 120.0 }
                    },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, fuelDirections)
            advanceUntilIdle()
            assertTrue(controller.state.value.computingDetours)
            assertEquals(1, detourCalls)

            // Toggle Free while initial detours are still in flight.
            controller.toggleOvernightFilter(OvernightFilter.Free)
            assertEquals(
                listOf("Late Free Stellplatz"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
            assertEquals(
                null,
                controller.state.value.results
                    .single()
                    .detourSeconds,
            )

            // Completing initial detours now triggers a follow-up fetch for the surfaced Free stop.
            initialGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(2, detourCalls)
            assertEquals(
                45.0,
                controller.state.value.results
                    .single()
                    .detourSeconds,
            )
        }

    @Test
    fun alongRouteOffersOvernightOnlyForOvernightTileCategoryOrAllOvernightTextResults() =
        runTest {
            val camp =
                OfflinePlace(
                    name = "Incidental Camp",
                    osm = OsmId(OsmType.Node, 6801),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(47.3740, 8.5402),
                    facts = mapOf("tourism" to "camp_site", "fee" to "no"),
                )
            val restaurant =
                OfflinePlace(
                    name = "Bistro",
                    osm = OsmId(OsmType.Node, 6802),
                    key = "amenity",
                    value = "restaurant",
                    category = "Restaurant",
                    point = GeoPoint(47.3745, 8.5403),
                    facts = mapOf("amenity" to "restaurant"),
                )
            val parkPhoton =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 6803),
                    name = "Donau Park",
                    point = GeoPoint(47.3750, 8.5404),
                    osmKey = "leisure",
                    osmValue = "park",
                    type = "park",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Zurich",
                    state = null,
                    country = "Switzerland",
                    rank = 0,
                )
            val campPhoton =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 6801),
                    name = "Donau Camp",
                    point = GeoPoint(47.3740, 8.5402),
                    osmKey = "tourism",
                    osmValue = "camp_site",
                    type = "camp_site",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Zurich",
                    state = null,
                    country = "Switzerland",
                    rank = 1,
                )
            var photonHits: List<PhotonPlace> = emptyList()
            var overpassHits: List<OfflinePlace> = listOf(restaurant, camp)
            val fakeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(photonHits, "photon")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(overpassHits, "overpass")
                }
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(fakeSearch, io = StandardTestDispatcher(testScheduler)),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )

            // Non-overnight tile (Food) with an incidental campsite must NOT offer overnight chips.
            controller.pickTile(AlongRouteTile.Food, fuelDirections)
            advanceUntilIdle()
            assertFalse(controller.state.value.offersOvernightFilter)

            // Non-overnight category text search ("restaurant") must NOT offer overnight chips.
            controller.searchText("restaurant", fuelDirections)
            advanceUntilIdle()
            assertFalse(controller.state.value.offersOvernightFilter)

            // Free-text search with mixed (non-overnight + campsite) shown hits must NOT offer overnight chips.
            photonHits = listOf(parkPhoton, campPhoton)
            controller.searchText("Donau", fuelDirections)
            advanceUntilIdle()
            assertFalse(controller.state.value.offersOvernightFilter)

            // Free-text search whose shown hits are ALL overnight sites DOES offer overnight chips.
            photonHits = listOf(campPhoton)
            controller.searchText("Donau Camp", fuelDirections)
            advanceUntilIdle()
            assertTrue(controller.state.value.offersOvernightFilter)
        }

    @Test
    fun alongRouteOpenNowLoadsTimeZonesAndReFiltersResults() =
        runTest {
            val tokyo = GeoPoint(35.6762, 139.6503)
            val tokyoDirections =
                Directions(
                    placeUri = "osm:node/6810",
                    place = GeoPoint(35.6600, 139.6503),
                    mode = TravelMode.Car,
                    position = tokyo,
                    status =
                        RouteStatus.Found(
                            Route(
                                listOf(tokyo, GeoPoint(35.6700, 139.6503), GeoPoint(35.6600, 139.6503)),
                                seconds = 420.0,
                                meters = 2_400.0,
                            ),
                            "https://valhalla.test",
                        ),
                    guiding = true,
                )
            val tokyoSite =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 6811),
                    name = "Tokyo RV Stop",
                    point = GeoPoint(35.6700, 139.6503),
                    osmKey = "tourism",
                    osmValue = "caravan_site",
                    type = "caravan_site",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Tokyo",
                    state = null,
                    country = "Japan",
                    rank = 0,
                )
            val fakeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(listOf(tokyoSite), "photon")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")
                }
            val fakeHours =
                object : KeptOpeningHours {
                    override suspend fun hoursOf(elements: Collection<OsmId>) = mapOf(OsmId(OsmType.Node, 6811) to "Mo-Fr 09:00-17:00")
                }
            val zurichZone = TimeZone.of("Europe/Zurich")
            val tokyoZone = TimeZone.of("Asia/Tokyo")
            val instant = LocalDateTime(2026, 1, 12, 14, 0).toInstant(zurichZone)
            val fakeZonesVersion = MutableStateFlow(0)
            val ensureGate = CompletableDeferred<Unit>()
            var ensureCalls = 0
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            placeSearch = fakeSearch,
                            hours = fakeHours,
                            io = StandardTestDispatcher(testScheduler),
                            clock = {
                                PlaceClock(instant, zurichZone, zonesVersion = fakeZonesVersion.value).apply {
                                    zoneLookup = { if (fakeZonesVersion.value == 0) null else tokyoZone }
                                }
                            },
                            zonesVersion = fakeZonesVersion,
                            ensureTimeZonesLoaded = {
                                ensureCalls++
                                ensureGate.await()
                                fakeZonesVersion.value = 1
                            },
                        ),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )

            controller.searchText("Tokyo RV Stop", tokyoDirections)
            advanceUntilIdle()
            assertEquals(0, ensureCalls)
            assertTrue(controller.state.value.offersOvernightFilter)

            controller.toggleOvernightFilter(OvernightFilter.OpenNow)
            runCurrent()
            assertEquals(1, ensureCalls)
            assertEquals(
                listOf("Tokyo RV Stop"),
                controller.state.value.results
                    .map { it.result.place.title },
            )

            ensureGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(emptyList(), controller.state.value.results)
        }

    @Test
    fun alongRouteAsksDetourSecondsOncePerStopEvenWhenRoutingReturnsNull() =
        runTest {
            var detourCalls = 0
            val p1 =
                OfflinePlace(
                    name = "Paid Camp 1",
                    osm = OsmId(OsmType.Node, 6821),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(47.3720, 8.5401),
                    facts = mapOf("tourism" to "camp_site", "fee" to "yes"),
                )
            val extras =
                (2..8).map { i ->
                    OfflinePlace(
                        name = "Paid Site $i",
                        osm = OsmId(OsmType.Node, 6820L + i),
                        key = "tourism",
                        value = "caravan_site",
                        category = "Caravan site",
                        point = GeoPoint(47.3720 + i * 0.0004, 8.5400),
                        facts = mapOf("tourism" to "caravan_site", "fee" to "yes"),
                    )
                }
            val unroutableFree =
                OfflinePlace(
                    name = "Unroutable Free Site",
                    osm = OsmId(OsmType.Node, 6899),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.3770, 8.5405),
                    facts = mapOf("tourism" to "caravan_site", "fee" to "no", "power_supply" to "yes"),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(p1) + extras + listOf(unroutableFree), "overpass")
                }
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(fakeSearch, io = StandardTestDispatcher(testScheduler)),
                    detourSeconds = { pts ->
                        detourCalls++
                        pts.map { pt -> if (pt == unroutableFree.point) null else 120.0 }
                    },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, fuelDirections)
            advanceUntilIdle()
            assertEquals(1, detourCalls)

            // First toggle asks routing for unroutableFree once (gets null).
            controller.toggleOvernightFilter(OvernightFilter.Free)
            advanceUntilIdle()
            assertEquals(2, detourCalls)

            // Subsequent filter toggles in the same search do NOT re-ask for unroutableFree.
            controller.toggleOvernightFilter(OvernightFilter.Power)
            advanceUntilIdle()
            controller.toggleOvernightFilter(OvernightFilter.Power)
            advanceUntilIdle()
            assertEquals(2, detourCalls)
        }

    @Test
    fun alongRouteRetriesDetourSecondsAfterFailedRequestInRunSearchAndFilterRefresh() =
        runTest {
            var detourCalls = 0
            var failDetours = true
            val p1 =
                OfflinePlace(
                    name = "Free Site 1",
                    osm = OsmId(OsmType.Node, 6901),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.3720, 8.5401),
                    facts = mapOf("tourism" to "caravan_site", "fee" to "no", "power_supply" to "yes"),
                )
            val p2 =
                OfflinePlace(
                    name = "Free Site 2",
                    osm = OsmId(OsmType.Node, 6902),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.3740, 8.5402),
                    facts = mapOf("tourism" to "caravan_site", "fee" to "no"),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(p1, p2), "overpass")
                }
            val controller =
                AlongRouteController(
                    sources = AlongRouteSearch(fakeSearch, io = StandardTestDispatcher(testScheduler)),
                    detourSeconds = { pts ->
                        detourCalls++
                        if (failDetours) error("network error")
                        pts.map { 90.0 }
                    },
                    scope = this,
                )

            // Initial runSearch detour call fails: stops must NOT be marked as attempted.
            controller.pickTile(AlongRouteTile.Overnight, fuelDirections)
            advanceUntilIdle()
            assertEquals(1, detourCalls)
            assertTrue(
                controller.state.value.results
                    .all { it.detourSeconds == null },
            )

            // Subsequent filter toggle while still failing retries and fails again, still leaving them un-marked.
            controller.toggleOvernightFilter(OvernightFilter.Free)
            advanceUntilIdle()
            assertEquals(2, detourCalls)
            assertTrue(
                controller.state.value.results
                    .all { it.detourSeconds == null },
            )

            // Once routing recovers, the next filter toggle asks again and populates detourSeconds.
            failDetours = false
            controller.toggleOvernightFilter(OvernightFilter.Power)
            advanceUntilIdle()
            assertEquals(3, detourCalls)
            assertEquals(
                listOf(90.0),
                controller.state.value.results
                    .map { it.detourSeconds },
            )
        }

    @Test
    fun alongRouteOnVehicleChangedKeepsOvernightFilterAcrossLengthAndFuelChanges() =
        runTest {
            val shortFree =
                OfflinePlace(
                    name = "Short Free Site",
                    osm = OsmId(OsmType.Node, 6911),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.3720, 8.5401),
                    facts = mapOf("tourism" to "caravan_site", "fee" to "no", "maxlength" to "6"),
                )
            val longFree =
                OfflinePlace(
                    name = "Long Free Site",
                    osm = OsmId(OsmType.Node, 6912),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.3740, 8.5402),
                    facts = mapOf("tourism" to "caravan_site", "fee" to "no", "maxlength" to "10"),
                )
            val longPaid =
                OfflinePlace(
                    name = "Long Paid Site",
                    osm = OsmId(OsmType.Node, 6913),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.3760, 8.5403),
                    facts = mapOf("tourism" to "caravan_site", "fee" to "yes", "maxlength" to "10"),
                )
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(shortFree, longFree, longPaid), "overpass")
                }
            var vehicleLength = 5.0
            var vehicleFuel = "fuel:diesel"
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            vehicleLengthMeters = { vehicleLength },
                            preferredFuel = { vehicleFuel },
                        ),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, fuelDirections)
            advanceUntilIdle()
            controller.toggleOvernightFilter(OvernightFilter.Free)
            advanceUntilIdle()
            assertEquals(
                listOf("Short Free Site", "Long Free Site"),
                controller.state.value.results
                    .map { it.result.place.title },
            )

            // Changing vehicle length alone keeps the overnight filter active and hides too-short sites.
            vehicleLength = 8.0
            controller.onVehicleChanged()
            assertTrue(controller.state.value.overnightFilters.free)
            assertEquals(1, controller.state.value.hiddenTooShortCount)
            assertEquals(
                listOf("Long Free Site"),
                controller.state.value.results
                    .map { it.result.place.title },
            )

            // Changing fuel alone keeps the overnight filter intact.
            vehicleFuel = "fuel:octane_95"
            controller.onVehicleChanged()
            assertTrue(controller.state.value.overnightFilters.free)
            assertEquals(
                listOf("Long Free Site"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
        }

    @Test
    fun runSearchAndToggleNearEveningUseRealPositionAndProgressWhileEstimating() =
        runTest {
            val longPoints = List(21) { i -> GeoPoint(47.0 + i * 0.09, 8.5) } // ~200 km north (~10 km/step)
            val longRoute = Route(points = longPoints, seconds = 18_000.0, meters = 200_000.0)
            val realPos = longPoints[1] // ~10 km along
            val estPos = longPoints[18] // ~180 km along (overshot estimate; only 20 km left -> no evening window!)
            val realProgress = routeProgress(longRoute, realPos)
            val estProgress = routeProgress(longRoute, estPos)
            val estimatedDirections =
                directions.copy(
                    place = longPoints.last(),
                    position = estPos,
                    realPosition = realPos,
                    realProgress = realProgress,
                    positionEstimated = true,
                    status = RouteStatus.Found(longRoute, "https://valhalla.test"),
                    progress = estProgress,
                )

            val askedCorridors = mutableListOf<List<CorridorBand>>()
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> {
                        askedCorridors += bands
                        return SourceAnswer.Answered(
                            listOf(
                                OfflinePlace(
                                    name = "Stellplatz Real",
                                    osm = OsmId(OsmType.Node, 777L),
                                    key = "tourism",
                                    value = "caravan_site",
                                    category = null,
                                    point = GeoPoint(realPos.lat + 0.02, realPos.lon),
                                ),
                            ),
                            "overpass",
                        )
                    }
                }
            val nowAt1700 = LocalDateTime(2026, 12, 30, 17, 0).toInstant(TimeZone.of("Europe/Zurich"))
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            clock = { PlaceClock(nowAt1700, TimeZone.of("Europe/Zurich")) },
                            ensureTimeZonesLoaded = {},
                        ),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                    detourSecondsFrom = { pts, _ -> pts.map { 60.0 } },
                )

            controller.pickTile(AlongRouteTile.Overnight, estimatedDirections)
            advanceUntilIdle()

            // Corridor must start near realPos (lat ~47.09), not estPos (lat ~48.62).
            val firstBandStart =
                askedCorridors
                    .first()
                    .first()
                    .points
                    .first()
            assertEquals(realPos.lat, firstBandStart.lat, 0.05)

            // Evening window at 20:00 (3 h ahead) exists from realProgress (~4h45m left), whereas estProgress only has ~30 min left!
            assertNotNull(controller.state.value.eveningWindow, "Evening window must use real progress, not estimated progress")
            controller.toggleNearEvening(estimatedDirections)
            advanceUntilIdle()
            assertTrue(controller.state.value.nearEvening)
        }

    @Test
    fun alongRouteOvernightNatureFiltersBackcountrySites() =
        runTest {
            val points = listOf(GeoPoint(47.05, 8.30), GeoPoint(47.15, 8.30))
            val route = Route(points = points, seconds = 600.0, meters = 10_000.0)
            val campDirections =
                directions.copy(
                    place = points.last(),
                    position = points.first(),
                    status = RouteStatus.Found(route, "https://valhalla.test"),
                    progress = routeProgress(route, points.first()),
                )
            val backcountryOsm = OsmId(OsmType.Node, 881L)
            val regularOsm = OsmId(OsmType.Node, 882L)
            val fakeSearch =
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(
                        listOf(
                            OfflinePlace(
                                name = "Wild Camp",
                                osm = backcountryOsm,
                                key = "tourism",
                                value = "camp_site",
                                category = "Campsite",
                                point = GeoPoint(47.08, 8.30),
                                facts = mapOf("tourism" to "camp_site", "backcountry" to "yes"),
                            ),
                            OfflinePlace(
                                name = "Town Camp",
                                osm = regularOsm,
                                key = "tourism",
                                value = "camp_site",
                                category = "Campsite",
                                point = GeoPoint(47.09, 8.30),
                                facts = mapOf("tourism" to "camp_site"),
                            ),
                        ),
                        "overpass",
                    )
                }
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            ensureTimeZonesLoaded = {},
                        ),
                    detourSeconds = { pts -> pts.map { 60.0 } },
                    scope = this,
                    detourSecondsFrom = { pts, _ -> pts.map { 60.0 } },
                )
            controller.pickTile(AlongRouteTile.Overnight, campDirections)
            advanceUntilIdle()
            assertEquals(2, controller.state.value.results.size)

            controller.toggleOvernightFilter(OvernightFilter.Nature)
            advanceUntilIdle()
            assertEquals(
                listOf(backcountryOsm.url),
                controller.state.value.results
                    .map { it.result.place.uri },
            )
        }
}
